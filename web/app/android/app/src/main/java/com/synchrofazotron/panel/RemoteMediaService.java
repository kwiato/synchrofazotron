package com.synchrofazotron.panel;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.VolumeProvider;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Android media controls (notification, lock screen, headset buttons) and the
// volume keys for music that plays on the device, not on this phone.
//
// The phone is only a remote: the MediaSession is declared as *remote*
// playback, so Android sends the volume keys to our VolumeProvider — also with
// the screen locked — and we pass them on to the panel's /api/volume. The
// service talks to the panel itself, because timers in the WebView are
// throttled as soon as the app leaves the screen.
//
// It is started by the UI (RemoteMediaPlugin) when something starts playing and
// ends on its own: after a few minutes of silence, when the device is gone, or
// when the sound comes from a source we must not cover (Bluetooth is usually
// this very phone, whose player already has its own media controls).
//
// Threads: every field below is touched only on the main thread; the executors
// do nothing but HTTP and post their results back.
public class RemoteMediaService extends Service {

    static final String ACTION_START = "com.synchrofazotron.panel.media.START";
    private static final String ACTION_PLAY = "com.synchrofazotron.panel.media.PLAY";
    private static final String ACTION_PAUSE = "com.synchrofazotron.panel.media.PAUSE";
    private static final String ACTION_NEXT = "com.synchrofazotron.panel.media.NEXT";
    private static final String ACTION_PREV = "com.synchrofazotron.panel.media.PREV";
    private static final String ACTION_CLOSE = "com.synchrofazotron.panel.media.CLOSE";
    static final String EXTRA_BASE = "base";
    static final String EXTRA_SOURCE = "source";
    static final String EXTRA_TITLE = "title";
    static final String EXTRA_ARTIST = "artist";

    private static final String CHANNEL = "playback";
    private static final int NOTIFICATION_ID = 8787;

    private static final int VOLUME_STEP = 5;               // same as the native app
    private static final long POLL_SCREEN_ON = 3_000;
    private static final long POLL_SCREEN_OFF = 15_000;
    private static final long PAUSED_LIMIT = 5 * 60_000;    // silence before we leave
    private static final long OFFLINE_LIMIT = 60_000;       // device gone before we leave
    private static final long SETTLE = 400;                 // player needs this to react
    private static final int ART_SIZE = 640;
    private static final int ART_MAX_BYTES = 8 * 1024 * 1024;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pollIo = Executors.newSingleThreadExecutor();
    private final ExecutorService artIo = Executors.newSingleThreadExecutor();
    private final ExecutorService commandIo = Executors.newSingleThreadExecutor();
    private final Runnable pollTick = this::poll;

    private MediaSession session;
    private VolumeProvider volumeProvider;
    private PowerManager power;
    private PowerManager.WakeLock commandLock;
    private boolean destroyed;
    private boolean closing;                // finish() called, onDestroy() still to come

    private String base = "";
    private int generation;                 // bumped on device change; stale replies are dropped
    private String source = "";
    private String title = "";
    private String artist = "";
    private boolean playing;
    private long positionMs;
    private long durationMs;
    private boolean canSeek;
    private String artKey = "";
    private Bitmap art;

    private boolean polling;
    private long lastCommandAt;
    private long lastPlayingAt;
    private long offlineSince;

    private int pendingDelta;
    private int pendingValue = -1;
    private boolean volumeBusy;
    private long lastVolumeAt;

    private final BroadcastReceiver screenOn = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            poll();                         // the lock screen should not show an old track
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        power = (PowerManager) getSystemService(POWER_SERVICE);
        commandLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "synchrofazotron:command");
        commandLock.setReferenceCounted(false);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(CHANNEL,
                    getString(R.string.media_channel), NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            notifications().createNotificationChannel(channel);
        }

        session = new MediaSession(this, "synchrofazotron");
        session.setCallback(new Controls(), main);
        session.setSessionActivity(openApp());
        volumeProvider = new VolumeProvider(VolumeProvider.VOLUME_CONTROL_ABSOLUTE, 100, 50) {
            @Override
            public void onAdjustVolume(int direction) {
                main.post(() -> nudgeVolume(Integer.signum(direction) * VOLUME_STEP));
            }

            @Override
            public void onSetVolumeTo(int volume) {
                main.post(() -> setVolume(volume));
            }
        };
        session.setPlaybackToRemote(volumeProvider);
        registerReceiver(screenOn, new IntentFilter(Intent.ACTION_SCREEN_ON));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_START.equals(action)) {
            start(intent);
        } else if (base.isEmpty() || action == null) {
            stopSelf();                     // a button of a notification that outlived us
        } else {
            switch (action) {
                case ACTION_PLAY: control("play"); break;
                case ACTION_PAUSE: control("pause"); break;
                case ACTION_NEXT: control("next"); break;
                case ACTION_PREV: control("prev"); break;
                case ACTION_CLOSE: finish(); break;
                default: break;
            }
        }
        return START_NOT_STICKY;
    }

    private void start(Intent intent) {
        String newBase = text(intent.getStringExtra(EXTRA_BASE));
        if (!newBase.equals(base)) {
            base = newBase;
            generation++;
            polling = false;
            volumeBusy = false;
            pendingDelta = 0;
            pendingValue = -1;
            positionMs = 0;
            durationMs = 0;
            canSeek = false;
            artKey = "";
            art = null;
        }
        source = text(intent.getStringExtra(EXTRA_SOURCE));
        title = text(intent.getStringExtra(EXTRA_TITLE));
        artist = text(intent.getStringExtra(EXTRA_ARTIST));
        playing = true;
        closing = false;
        lastPlayingAt = now();
        offlineSince = 0;

        publishMetadata();
        publishState();
        session.setActive(true);
        // Always, also on a repeated start: startForegroundService() demands it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, notification());
        }
        poll();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (!playing) finish();             // app swiped away in silence: nothing to control
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void finish() {
        closing = true;
        main.removeCallbacks(pollTick);
        session.setActive(false);
        stopForeground(true);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        main.removeCallbacksAndMessages(null);
        unregisterReceiver(screenOn);
        session.release();
        pollIo.shutdownNow();
        artIo.shutdownNow();
        commandIo.shutdown();               // let a "pause" already queued go out
        super.onDestroy();
    }

    // ---- polling ----------------------------------------------------------

    private void poll() {
        main.removeCallbacks(pollTick);
        if (destroyed || closing || base.isEmpty()) return;
        boolean lit = power.isInteractive();
        main.postDelayed(pollTick, lit ? POLL_SCREEN_ON : POLL_SCREEN_OFF);
        if (polling) return;                // never stack requests behind a slow device
        polling = true;
        final String from = base;
        final int gen = generation;
        final long startedAt = now();
        pollIo.execute(() -> {
            JSONObject status = null;
            JSONObject volumes = null;
            try {
                status = new JSONObject(get(from + "/api/status"));
                // nobody can see the level with the screen off
                if (lit) volumes = new JSONObject(get(from + "/api/volume")).optJSONObject("volumes");
            } catch (IOException | JSONException ignored) {
                // null status = no answer
            }
            final JSONObject s = status;
            final JSONObject v = volumes;
            main.post(() -> {
                if (destroyed || gen != generation) return;
                polling = false;
                if (closing) return;
                if (s == null) onOffline();
                else onStatus(s, v, startedAt);
            });
        });
    }

    private void onOffline() {
        if (offlineSince == 0) offlineSince = now();
        else if (now() - offlineSince > OFFLINE_LIMIT) finish();
    }

    private void onStatus(JSONObject status, JSONObject volumes, long askedAt) {
        offlineSince = 0;
        // Asked before the player could react to our last command: the answer
        // would flip the button back for a moment. Another poll is on its way.
        if (askedAt < lastCommandAt + SETTLE) return;

        JSONArray sources = status.optJSONArray("sources");
        JSONObject current = pick(sources, source);
        if (current == null && somethingPlays(sources)) {
            finish();
            return;
        }
        boolean wasPlaying = playing;
        String oldTitle = title;
        String oldArtist = artist;
        long oldDuration = durationMs;
        if (current == null) {
            playing = false;                // AirPlay disappears from the list when it stops
        } else {
            source = current.optString("id");
            playing = current.optBoolean("playing");
            title = current.optString("detail");
            if (title.isEmpty()) title = current.optString("name");
            artist = current.optString("artist");
            positionMs = Math.round(current.optDouble("position", 0) * 1000);
            durationMs = Math.round(current.optDouble("duration", 0) * 1000);
            canSeek = durationMs > 0 && current.optBoolean("can_seek");
        }
        if (playing) {
            lastPlayingAt = now();
        } else if (now() - lastPlayingAt > PAUSED_LIMIT) {
            finish();
            return;
        }

        if (volumes != null && volumes.has(source) && !volumeBusy
                && askedAt > lastVolumeAt + SETTLE) {
            showVolume(volumes.optInt(source));
        }
        boolean newArt = loadArt(status.optString("lms_playerid"));
        boolean newTrack = !title.equals(oldTitle) || !artist.equals(oldArtist);
        if (newArt || newTrack || durationMs != oldDuration) publishMetadata();
        publishState();
        if (newArt || newTrack || playing != wasPlaying) showNotification();
    }

    /**
     * The source the controls follow: a playing one we may control, else the one
     * followed so far (now paused). Null when there is neither. Bluetooth never
     * qualifies, see the class comment.
     */
    static JSONObject pick(JSONArray sources, String followed) {
        JSONObject paused = null;
        boolean otherPlays = false;
        for (int i = 0; sources != null && i < sources.length(); i++) {
            JSONObject s = sources.optJSONObject(i);
            if (s == null) continue;
            String id = s.optString("id");
            boolean ours = s.optBoolean("controllable")
                    && (id.equals("lms") || id.equals("airplay"));
            if (s.optBoolean("playing")) {
                if (ours) return s;
                otherPlays = true;
            } else if (ours && id.equals(followed)) {
                paused = s;
            }
        }
        return otherPlays ? null : paused;
    }

    private static boolean somethingPlays(JSONArray sources) {
        for (int i = 0; sources != null && i < sources.length(); i++) {
            JSONObject s = sources.optJSONObject(i);
            if (s != null && s.optBoolean("playing")) return true;
        }
        return false;
    }

    /** Fetches the cover when the track changed. True = the old one was dropped. */
    private boolean loadArt(String playerId) {
        String key = source.equals("lms") && !playerId.isEmpty()
                ? playerId + '\n' + title + '\n' + artist : "";
        if (key.equals(artKey)) return false;
        artKey = key;
        boolean dropped = art != null;
        art = null;
        if (key.isEmpty()) return dropped;
        // the same address the web UI uses (views/Panel.jsx)
        final String url = base + "/api/lms/art?path="
                + encode("/music/current/cover.jpg?player=" + encode(playerId)) + "&_t=" + encode(title);
        artIo.execute(() -> {
            Bitmap bitmap = null;
            try {
                bitmap = decode(request("GET", url, null, ART_MAX_BYTES));
            } catch (IOException ignored) {
                // no cover — the controls work without one
            }
            final Bitmap loaded = bitmap;
            main.post(() -> {
                if (destroyed || loaded == null || !key.equals(artKey)) return;
                art = loaded;
                publishMetadata();
                showNotification();
            });
        });
        return dropped;
    }

    private static Bitmap decode(byte[] data) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, options);
        int size = Math.max(options.outWidth, options.outHeight);
        options.inSampleSize = 1;
        while (size / (options.inSampleSize * 2) >= ART_SIZE) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(data, 0, data.length, options);
    }

    // ---- commands ---------------------------------------------------------

    private class Controls extends MediaSession.Callback {
        @Override public void onPlay() { control("play"); }
        @Override public void onPause() { control("pause"); }
        @Override public void onSkipToNext() { control("next"); }
        @Override public void onSkipToPrevious() { control("prev"); }
        @Override public void onSeekTo(long pos) { seek(pos); }
        @Override public void onStop() {
            control("pause");
            finish();
        }
    }

    private void control(String action) {
        positionMs = position();
        if (action.equals("play")) playing = true;
        else if (action.equals("pause")) playing = false;
        if (playing) lastPlayingAt = now();
        command("/api/control", json("source", source, "action", action));
        publishState();
        showNotification();
    }

    private void seek(long pos) {
        if (!canSeek) return;
        positionMs = Math.max(0, Math.min(pos, durationMs));
        command("/api/lms/seek", json("seconds", positionMs / 1000));
        publishState();
    }

    private void command(String path, JSONObject body) {
        lastCommandAt = now();
        final String url = base + path;
        commandLock.acquire(10_000);
        commandIo.execute(() -> {
            try {
                post(url, body);
            } catch (IOException ignored) {
                // the poll below shows the real state either way
            }
            main.post(() -> {
                if (destroyed) return;
                lastCommandAt = now();
                main.removeCallbacks(pollTick);
                main.postDelayed(pollTick, SETTLE + 100);
            });
        });
    }

    // Holding a key produces a stream of nudges. One request is out at a time;
    // what piles up meanwhile goes in the next one. Nudges travel as a delta, so
    // they are right even when the level shown here is old.
    private void nudgeVolume(int delta) {
        if (delta == 0) return;             // key released
        if (pendingValue >= 0) pendingValue = clamp(pendingValue + delta);
        else pendingDelta += delta;
        showVolume(volumeProvider.getCurrentVolume() + delta);
        flushVolume();
    }

    private void setVolume(int value) {
        pendingValue = clamp(value);
        pendingDelta = 0;
        showVolume(value);
        flushVolume();
    }

    private void flushVolume() {
        if (destroyed || volumeBusy || (pendingValue < 0 && pendingDelta == 0)) return;
        final JSONObject body = pendingValue >= 0
                ? json("source", source, "value", pendingValue)
                : json("source", source, "delta", pendingDelta);
        pendingValue = -1;
        pendingDelta = 0;
        volumeBusy = true;
        final String url = base + "/api/volume";
        final int gen = generation;
        commandLock.acquire(10_000);
        commandIo.execute(() -> {
            int value = -1;
            try {
                value = new JSONObject(post(url, body)).optInt("value", -1);
            } catch (IOException | JSONException ignored) {
                // keep the level shown; the next poll corrects it
            }
            final int confirmed = value;
            main.post(() -> {
                if (destroyed || gen != generation) return;
                volumeBusy = false;
                lastVolumeAt = now();
                if (confirmed >= 0 && pendingValue < 0 && pendingDelta == 0) showVolume(confirmed);
                flushVolume();
            });
        });
    }

    private void showVolume(int value) {
        int v = clamp(value);
        if (v != volumeProvider.getCurrentVolume()) volumeProvider.setCurrentVolume(v);
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(100, v));
    }

    // ---- what Android shows -----------------------------------------------

    private long stateAt;                   // when positionMs was right

    /** The position now; between polls it runs on by itself. */
    private long position() {
        long p = positionMs + (playing ? now() - stateAt : 0);
        return durationMs > 0 ? Math.min(p, durationMs) : p;
    }

    private void publishState() {
        stateAt = now();
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        if (canSeek) actions |= PlaybackState.ACTION_SEEK_TO;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        positionMs, playing ? 1f : 0f, stateAt)
                .build());
    }

    private void publishMetadata() {
        MediaMetadata.Builder meta = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                // -1 = unknown: a live stream gets no progress bar
                .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs > 0 ? durationMs : -1);
        if (art != null) meta.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        session.setMetadata(meta.build());
    }

    private void showNotification() {
        if (closing) return;                // would bring back the one just removed
        notifications().notify(NOTIFICATION_ID, notification());
    }

    @SuppressWarnings("deprecation")
    private Notification notification() {
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_media_ring)
                .setContentTitle(title)
                .setContentText(artist)
                .setLargeIcon(art)
                .setContentIntent(openApp())
                .setDeleteIntent(service(ACTION_CLOSE))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setOngoing(playing)
                .addAction(button(android.R.drawable.ic_media_previous, R.string.media_prev, ACTION_PREV))
                .addAction(playing
                        ? button(android.R.drawable.ic_media_pause, R.string.media_pause, ACTION_PAUSE)
                        : button(android.R.drawable.ic_media_play, R.string.media_play, ACTION_PLAY))
                .addAction(button(android.R.drawable.ic_media_next, R.string.media_next, ACTION_NEXT))
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // without this Android 12+ may hold the notification back for 10 s
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    private Notification.Action button(int icon, int label, String action) {
        return new Notification.Action.Builder(Icon.createWithResource(this, icon),
                getString(label), service(action)).build();
    }

    private PendingIntent service(String action) {
        return PendingIntent.getService(this, 0,
                new Intent(this, RemoteMediaService.class).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent openApp() {
        return PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private NotificationManager notifications() {
        return (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
    }

    // ---- HTTP -------------------------------------------------------------

    private static String get(String url) throws IOException {
        return new String(request("GET", url, null, 1024 * 1024), StandardCharsets.UTF_8);
    }

    private static String post(String url, JSONObject body) throws IOException {
        return new String(request("POST", url, body.toString(), 1024 * 1024), StandardCharsets.UTF_8);
    }

    private static byte[] request(String method, String url, String body, int maxBytes)
            throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout(5_000);
            conn.setReadTimeout(10_000);
            conn.setUseCaches(false);
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + conn.getResponseCode());
            }
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > maxBytes) throw new IOException("response too large");
                }
                return out.toByteArray();
            }
        } finally {
            conn.disconnect();
        }
    }

    private static JSONObject json(Object... pairs) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]);
        } catch (JSONException e) {
            throw new IllegalArgumentException(e);
        }
        return o;
    }

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);     // UTF-8 is always there
        }
    }

    private static String text(String s) {
        return s == null ? "" : s;
    }

    private static long now() {
        return SystemClock.elapsedRealtime();
    }
}
