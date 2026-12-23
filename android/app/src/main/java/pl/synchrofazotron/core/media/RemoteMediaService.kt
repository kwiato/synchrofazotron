package pl.synchrofazotron.core.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import pl.synchrofazotron.MainActivity
import pl.synchrofazotron.R
import pl.synchrofazotron.core.REMOTE_SOURCES
import pl.synchrofazotron.core.VOLUME_STEP
import pl.synchrofazotron.core.net.PanelClient
import pl.synchrofazotron.core.net.Source
import pl.synchrofazotron.core.net.StatusResponse
import pl.synchrofazotron.core.prefs.DeviceStore
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.max

/**
 * Android media controls (notification, lock screen, headset buttons) and the
 * volume keys for music that plays on the device, not on this phone. The
 * WebView app has the same service (web/app/android, RemoteMediaService.java).
 *
 * The phone is only a remote: the MediaSession is declared as *remote*
 * playback, so Android sends the volume keys to our VolumeProvider — also with
 * the screen locked. The service polls the panel itself, because the UI's poll
 * stops when the app leaves the screen.
 *
 * It is started by the UI when something starts playing and ends on its own:
 * after a few minutes of silence, when the device is gone, or when the sound
 * comes from a source outside [REMOTE_SOURCES].
 *
 * All state is touched only on the main thread.
 */
class RemoteMediaService : Service() {

    companion object {
        private const val PKG = "pl.synchrofazotron.media."
        const val ACTION_START = PKG + "START"
        private const val ACTION_PLAY = PKG + "PLAY"
        private const val ACTION_PAUSE = PKG + "PAUSE"
        private const val ACTION_NEXT = PKG + "NEXT"
        private const val ACTION_PREV = PKG + "PREV"
        private const val ACTION_CLOSE = PKG + "CLOSE"
        const val EXTRA_BASE = "base"
        const val EXTRA_DEVICE = "device"       // its key in DeviceStore
        const val EXTRA_SOURCE = "source"
        const val EXTRA_TITLE = "title"
        const val EXTRA_ARTIST = "artist"

        private const val CHANNEL = "playback"
        private const val NOTIFICATION_ID = 8787

        private const val POLL_SCREEN_ON = 3_000L
        private const val POLL_SCREEN_OFF = 15_000L
        private const val PAUSED_LIMIT = 5 * 60_000L    // silence before we leave
        private const val OFFLINE_LIMIT = 60_000L       // device gone before we leave
        private const val SETTLE = 400L                 // the player needs this to react
        private const val ART_SIZE = 640
        private const val ART_MAX_BYTES = 8 * 1024 * 1024

        /** Call only with the app on screen; Android refuses it otherwise. */
        fun start(context: Context, baseUrl: String, device: String, p: Source) {
            val intent = Intent(context, RemoteMediaService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_BASE, baseUrl)
                .putExtra(EXTRA_DEVICE, device)
                .putExtra(EXTRA_SOURCE, p.id)
                .putExtra(EXTRA_TITLE, p.detail.ifBlank { p.name })
                .putExtra(EXTRA_ARTIST, p.artist)
            // IllegalStateException: left the screen meanwhile; retried on return
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RemoteMediaService::class.java))
        }

        /**
         * The source the controls follow: a playing one we may control, else the
         * one followed so far (now paused). Null when something else plays, or
         * when the followed one is gone.
         */
        internal fun pick(sources: List<Source>, followed: String): Source? {
            fun ours(s: Source) = s.controllable && s.id in REMOTE_SOURCES
            sources.firstOrNull { it.playing && ours(it) }?.let { return it }
            if (sources.any { it.playing }) return null
            return sources.firstOrNull { ours(it) && it.id == followed }
        }

        private fun now() = SystemClock.elapsedRealtime()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Commands outlive the service: a "pause" just before the end must go out.
    private val commands = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inOrder = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private val store by lazy { DeviceStore(this) }
    private lateinit var session: MediaSession
    private lateinit var volume: VolumeProvider
    private lateinit var power: PowerManager
    private lateinit var commandLock: PowerManager.WakeLock
    private var closing = false             // finish() called, onDestroy() still to come

    private var base = ""
    private var device = ""
    private var client: PanelClient? = null
    private var pollJob: Job? = null
    private var source = ""
    private var title = ""
    private var artist = ""
    private var playing = false
    private var positionMs = 0L
    private var positionAt = 0L             // when positionMs was right
    private var durationMs = 0L
    private var canSeek = false
    private var artKey = ""
    private var art: Bitmap? = null
    private var artJob: Job? = null

    private var lastCommandAt = 0L
    private var lastPlayingAt = 0L
    private var offlineSince = 0L

    private var pendingDelta = 0
    private var pendingValue: Int? = null
    private var volumeBusy = false
    private var lastVolumeAt = 0L

    private val screenOn = object : BroadcastReceiver() {
        // the lock screen should not show an old track
        override fun onReceive(context: Context, intent: Intent) { wake.trySend(Unit) }
    }

    override fun onCreate() {
        super.onCreate()
        power = getSystemService(PowerManager::class.java)
        // lets a key pressed on a locked phone reach the device before the CPU sleeps
        commandLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "synchrofazotron:command")
        commandLock.setReferenceCounted(false)
        notifications().createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.media_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
        volume = object : VolumeProvider(VOLUME_CONTROL_ABSOLUTE, 100, 50) {
            override fun onAdjustVolume(direction: Int) {
                scope.launch { nudgeVolume(Integer.signum(direction) * VOLUME_STEP) }
            }
            override fun onSetVolumeTo(value: Int) {
                scope.launch { setVolume(value) }
            }
        }
        session = MediaSession(this, "synchrofazotron").apply {
            setCallback(Controls(), Handler(Looper.getMainLooper()))
            setSessionActivity(openApp())
            setPlaybackToRemote(volume)
        }
        registerReceiver(screenOn, IntentFilter(Intent.ACTION_SCREEN_ON))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (val action = intent?.action) {
            ACTION_START -> begin(intent)
            // a button of a notification that outlived us has no device to talk to
            else -> if (base.isEmpty()) stopSelf() else when (action) {
                ACTION_PLAY -> control("play")
                ACTION_PAUSE -> control("pause")
                ACTION_NEXT -> control("next")
                ACTION_PREV -> control("prev")
                ACTION_CLOSE -> finish()
            }
        }
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent) {
        val newBase = intent.getStringExtra(EXTRA_BASE).orEmpty()
        val newDevice = intent.getStringExtra(EXTRA_DEVICE).orEmpty()
        val same = client != null && newDevice.isNotEmpty() && newDevice == device
        device = newDevice
        if (same) {
            moveTo(newBase)
        } else if (newBase != base) {
            client?.let(::closeLater)
            base = newBase
            client = PanelClient(newBase)
            pendingDelta = 0
            pendingValue = null
            positionMs = 0
            durationMs = 0
            canSeek = false
            artJob?.cancel()
            artKey = ""
            art = null
        }
        source = intent.getStringExtra(EXTRA_SOURCE).orEmpty()
        title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        artist = intent.getStringExtra(EXTRA_ARTIST).orEmpty()
        playing = true
        closing = false
        lastPlayingAt = now()
        offlineSince = 0

        publishMetadata()
        publishState()
        session.isActive = true
        // Always, also on a repeated start: startForegroundService() demands it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
        pollJob?.cancel()
        pollJob = scope.launch { pollLoop() }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!playing) finish()              // swiped away in silence: nothing to control
    }

    private fun finish() {
        closing = true
        pollJob?.cancel()
        artJob?.cancel()
        session.isActive = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        closing = true
        scope.cancel()
        unregisterReceiver(screenOn)
        session.release()
        client?.let(::closeLater)
        super.onDestroy()
    }

    /** Closes the connection once the commands already on their way are done. */
    private fun closeLater(old: PanelClient) {
        val running = commands.coroutineContext.job.children.toList()
        commands.launch { running.joinAll(); old.close() }
    }

    /** The same device, another way to it. */
    private fun moveTo(address: String) {
        base = address
        client?.baseUrl = address
    }

    // ---- polling ----------------------------------------------------------

    private suspend fun pollLoop() {
        while (true) {
            poll()
            val pause = if (power.isInteractive) POLL_SCREEN_ON else POLL_SCREEN_OFF
            withTimeoutOrNull(pause) { wake.receive() }
        }
    }

    private suspend fun poll() {
        val c = client ?: return
        val askedAt = now()
        val lit = power.isInteractive       // nobody can see the level with the screen off
        val (status, volumes) = withContext(Dispatchers.IO) {
            val s = runCatching { c.status() }.getOrNull()
            s to (if (lit && s != null) runCatching { c.volume().volumes }.getOrNull() else null)
        }
        if (status == null) {
            // left home, or came back, with the phone in a pocket
            val found = if (device.isEmpty()) null else store.device(device).find()
            if (found != null && c === client) {
                moveTo(found.address)
                wake.trySend(Unit)
            }
            if (offlineSince == 0L) offlineSince = now()
            else if (now() - offlineSince > OFFLINE_LIMIT) finish()
            return
        }
        offlineSince = 0
        // Asked before the player could react to our last command: the answer
        // would flip the button back for a moment. Another poll is on its way.
        if (askedAt < lastCommandAt + SETTLE) return
        apply(status)
        val level = volumes?.get(source)
        if (level != null && !volumeBusy && askedAt > lastVolumeAt + SETTLE) showVolume(level)
    }

    private fun apply(status: StatusResponse) {
        val current = pick(status.sources, source)
        if (current == null && status.sources.any { it.playing }) { finish(); return }
        val before = listOf(title, artist, durationMs)
        val wasPlaying = playing
        if (current == null) {
            playing = false                 // AirPlay leaves the list when it stops
        } else {
            source = current.id
            playing = current.playing
            title = current.detail.ifBlank { current.name }
            artist = current.artist
            positionMs = (current.position * 1000).toLong()
            durationMs = (current.duration * 1000).toLong()
            canSeek = durationMs > 0 && current.canSeek
        }
        if (playing) lastPlayingAt = now()
        else if (now() - lastPlayingAt > PAUSED_LIMIT) { finish(); return }

        val artDropped = loadArt(status.lmsPlayerId)
        val changed = artDropped || before != listOf(title, artist, durationMs)
        if (changed) publishMetadata()
        publishState()
        if (changed || playing != wasPlaying) showNotification()
    }

    /** Fetches the cover when the track changed. True = the old one was dropped. */
    private fun loadArt(playerId: String): Boolean {
        val key = if (source == "lms" && playerId.isNotEmpty()) "$playerId\n$title\n$artist" else ""
        if (key == artKey) return false
        artKey = key
        artJob?.cancel()
        val dropped = art != null
        art = null
        if (key.isEmpty()) return dropped
        val inner = "/music/current/cover.jpg?player=" + enc(playerId) + "&_t=" + enc(title)
        val url = "$base/api/lms/art?path=" + enc(inner)
        artJob = scope.launch {
            val bitmap = withContext(Dispatchers.IO) { runCatching { fetchBitmap(url) }.getOrNull() }
            if (bitmap == null || key != artKey) return@launch
            art = bitmap
            publishMetadata()
            showNotification()
        }
        return dropped
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun fetchBitmap(url: String): Bitmap? {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5_000
            conn.readTimeout = 10_000
            if (conn.responseCode != 200) return null
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(16_384)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    if (out.size() > ART_MAX_BYTES) return null
                }
            }
            val data = out.toByteArray()
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, options)
            val size = max(options.outWidth, options.outHeight)
            options.inSampleSize = 1
            while (size / (options.inSampleSize * 2) >= ART_SIZE) options.inSampleSize *= 2
            options.inJustDecodeBounds = false
            return BitmapFactory.decodeByteArray(data, 0, data.size, options)
        } finally {
            conn.disconnect()
        }
    }

    // ---- commands ---------------------------------------------------------

    internal inner class Controls : MediaSession.Callback() {
        override fun onPlay() = control("play")
        override fun onPause() = control("pause")
        override fun onSkipToNext() = control("next")
        override fun onSkipToPrevious() = control("prev")
        override fun onSeekTo(pos: Long) = seek(pos)
        override fun onStop() {
            control("pause")
            finish()
        }
    }

    private fun control(action: String) {
        positionMs = position()
        if (action == "play") playing = true
        if (action == "pause") playing = false
        if (playing) lastPlayingAt = now()
        val target = source
        command { it.control(target, action) }
        publishState()
        showNotification()
    }

    private fun seek(pos: Long) {
        if (!canSeek) return
        positionMs = pos.coerceIn(0, durationMs)
        val seconds = positionMs / 1000.0
        command { it.seek(seconds) }
        publishState()
    }

    private fun command(request: suspend (PanelClient) -> Unit) {
        val c = client ?: return
        lastCommandAt = now()
        val sent = send(c, request)
        scope.launch {
            sent.join()
            lastCommandAt = now()
            delay(SETTLE + 100)
            wake.trySend(Unit)              // the poll shows the real state either way
        }
    }

    private fun send(c: PanelClient, request: suspend (PanelClient) -> Unit): Job {
        commandLock.acquire(10_000)
        return commands.launch { inOrder.withLock { runCatching { request(c) } } }
    }

    // Holding a key produces a stream of nudges. One request is out at a time;
    // what piles up meanwhile goes in the next one. Nudges travel as a delta, so
    // they are right even when the level shown here is old.
    private fun nudgeVolume(delta: Int) {
        if (delta == 0) return              // key released
        val v = pendingValue
        if (v != null) pendingValue = (v + delta).coerceIn(0, 100) else pendingDelta += delta
        showVolume(volume.currentVolume + delta)
        flushVolume()
    }

    private fun setVolume(value: Int) {
        pendingValue = value.coerceIn(0, 100)
        pendingDelta = 0
        showVolume(value)
        flushVolume()
    }

    private fun flushVolume() {
        val c = client ?: return
        val value = pendingValue
        val delta = pendingDelta.takeIf { value == null && it != 0 }
        if (volumeBusy || (value == null && delta == null)) return
        pendingValue = null
        pendingDelta = 0
        volumeBusy = true
        val target = source
        var confirmed: Int? = null
        val sent = send(c) { confirmed = it.setVolume(target, value, delta).value }
        scope.launch {
            sent.join()
            volumeBusy = false
            lastVolumeAt = now()
            if (pendingValue == null && pendingDelta == 0) confirmed?.let(::showVolume)
            flushVolume()
        }
    }

    private fun showVolume(value: Int) {
        val v = value.coerceIn(0, 100)
        if (v != volume.currentVolume) volume.currentVolume = v
    }

    // ---- what Android shows -----------------------------------------------

    /** The position now; between polls it runs on by itself. */
    private fun position(): Long {
        val p = positionMs + if (playing) now() - positionAt else 0
        return if (durationMs > 0) p.coerceAtMost(durationMs) else p
    }

    private fun publishState() {
        positionAt = now()
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (canSeek) actions = actions or PlaybackState.ACTION_SEEK_TO
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    positionMs, if (playing) 1f else 0f, positionAt,
                )
                .build(),
        )
    }

    private fun publishMetadata() {
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                // -1 = unknown: a live stream gets no progress bar
                .putLong(MediaMetadata.METADATA_KEY_DURATION, if (durationMs > 0) durationMs else -1)
                .apply { art?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
                .build(),
        )
    }

    private fun showNotification() {
        if (closing) return                 // would bring back the one just removed
        notifications().notify(NOTIFICATION_ID, notification())
    }

    private fun notification(): Notification {
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_media_ring)
            .setContentTitle(title)
            .setContentText(artist)
            .setLargeIcon(art)
            .setContentIntent(openApp())
            .setDeleteIntent(service(ACTION_CLOSE))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .addAction(button(android.R.drawable.ic_media_previous, R.string.action_prev, ACTION_PREV))
            .addAction(
                if (playing) button(android.R.drawable.ic_media_pause, R.string.action_pause, ACTION_PAUSE)
                else button(android.R.drawable.ic_media_play, R.string.action_play, ACTION_PLAY),
            )
            .addAction(button(android.R.drawable.ic_media_next, R.string.action_next, ACTION_NEXT))
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )
        // without this Android 12+ may hold the notification back for 10 s
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return b.build()
    }

    private fun button(icon: Int, label: Int, action: String) =
        Notification.Action.Builder(Icon.createWithResource(this, icon), getString(label), service(action)).build()

    private fun service(action: String): PendingIntent = PendingIntent.getService(
        this, 0, Intent(this, RemoteMediaService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun notifications() = getSystemService(NotificationManager::class.java)
}
