package pl.synchrofazotron.core.play

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.metadata.icy.IcyInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import pl.synchrofazotron.R
import pl.synchrofazotron.core.Notice
import pl.synchrofazotron.core.Tone
import pl.synchrofazotron.core.jellyfin.Jellyfin
import pl.synchrofazotron.core.jellyfin.JellyfinTrack
import pl.synchrofazotron.core.net.TuneIn

/** What was asked for, so that it can be started again somewhere else. */
sealed interface Origin {
    data class Station(val url: String, val title: String) : Origin
    data class Music(val node: String) : Origin
}

/**
 * Plays on this phone, without any device at home: radio straight from the
 * station, Jellyfin straight from the server.
 *
 * One per process: the screens read it, PlaybackService puts it in the
 * notification and keeps it alive in the background. Main thread only.
 */
@OptIn(UnstableApi::class)
class PhonePlayer private constructor(private val app: Context) : Deck {

    companion object {
        @SuppressLint("StaticFieldLeak") // the application context
        private var instance: PhonePlayer? = null

        fun get(context: Context): PhonePlayer =
            instance ?: PhonePlayer(context.applicationContext).also { instance = it }

        /** The player if it was ever used; does not create one. */
        val existing: PhonePlayer? get() = instance

        private const val JELLYFIN_SCHEME = "jellyfin"
        private const val RECONNECTS = 5
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jellyfin = Jellyfin.get(app)

    private val _track = MutableStateFlow<Track?>(null)
    override val track: StateFlow<Track?> = _track.asStateFlow()
    private val _pending = MutableStateFlow(false)
    override val pending: StateFlow<Boolean> = _pending.asStateFlow()
    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice.asStateFlow()

    var origin: Origin? = null
        private set
    /** The id of the Jellyfin track playing now, to go on from it elsewhere. */
    val trackId: String get() = player.currentMediaItem?.mediaId.orEmpty()
    val positionSeconds: Double get() = player.currentPosition / 1000.0

    private var starting: Job? = null
    private var noticeJob: Job? = null

    // A station can have several streams; the next one is tried when one fails.
    private var streams: List<String> = emptyList()
    private var reconnects = 0

    val player: ExoPlayer = ExoPlayer.Builder(app)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(
                // Jellyfin's address with its token is put together only when it
                // is needed: it never sits in the queue, and follows the network
                // (Wi-Fi or mobile data) track by track.
                ResolvingDataSource.Factory(
                    DefaultDataSource.Factory(
                        app,
                        DefaultHttpDataSource.Factory()
                            .setUserAgent("Synchrofazotron")
                            .setAllowCrossProtocolRedirects(true),
                    ),
                ) { spec ->
                    if (spec.uri.scheme != JELLYFIN_SCHEME) spec
                    else spec.withUri(Uri.parse(jellyfin.streamUrl(spec.uri.schemeSpecificPart)))
                },
            ),
        )
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            true,                                       // stops for calls and other players
        )
        .setHandleAudioBecomingNoisy(true)              // headphones pulled out
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()
        .apply { addListener(Watcher()) }

    // --- starting --------------------------------------------------------------

    fun playStation(url: String, title: String, icon: String) {
        if (!url.startsWith("http")) {
            // an LMS favorite of another kind (a TIDAL album, a file on the Pi)
            show(Notice(res = R.string.phone_only_home, tone = Tone.Warn))
            return
        }
        begin {
            val found = TuneIn.streams(url)
            if (found.isEmpty()) {
                show(Notice(res = R.string.radio_unreachable, tone = Tone.Danger))
                return@begin
            }
            origin = Origin.Station(url, title)
            streams = found
            reconnects = 0
            playStream(title, icon)
        }
    }

    private fun playStream(title: String, icon: String) {
        val url = streams.first()
        val hls = Uri.parse(url).path.orEmpty().endsWith(".m3u8")
        val item = MediaItem.Builder()
            .setUri(url)
            .setMimeType(if (hls) MimeTypes.APPLICATION_M3U8 else null)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setStation(title)
                    .setTitle(title)
                    .setArtworkUri(icon.takeIf { it.startsWith("http") }?.let(Uri::parse))
                    .build(),
            )
            .build()
        start(listOf(item), 0)
    }

    /** [node]: album:ID, playlist:ID, artist:ID or track:ID; [from] = track to start at. */
    fun playMusic(node: String, from: String = "") = begin {
        val tracks = jellyfin.tracks(node)
        if (tracks.isNullOrEmpty()) {
            show(Notice(res = if (tracks == null) R.string.jf_unreachable else R.string.play_failed, tone = Tone.Danger))
            return@begin
        }
        origin = Origin.Music(node)
        streams = emptyList()
        start(tracks.map(::item), tracks.indexOfFirst { it.id == from }.coerceAtLeast(0))
    }

    private fun item(t: JellyfinTrack) = MediaItem.Builder()
        .setMediaId(t.id)
        .setUri(Uri.fromParts(JELLYFIN_SCHEME, t.id, null))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album)
                .setDurationMs((t.seconds * 1000).toLong())
                .setArtworkUri(t.art.takeIf { it.isNotEmpty() }?.let(Uri::parse))
                .build(),
        )
        .build()

    /** One start at a time: a second tap replaces the first. */
    private fun begin(block: suspend () -> Unit) {
        starting?.cancel()
        _pending.value = true
        starting = scope.launch {
            block()
            starting = null
            publish()
        }
    }

    private fun start(items: List<MediaItem>, index: Int) {
        player.setMediaItems(items, index, C.TIME_UNSET)
        player.prepare()
        player.play()
        startService()
    }

    /** The notification and the background: only possible from the open app. */
    private fun startService() {
        runCatching { app.startService(Intent(app, PlaybackService::class.java)) }
    }

    // --- transport ---------------------------------------------------------------

    override fun toggle() {
        when {
            player.mediaItemCount == 0 -> Unit
            player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playerError == null -> player.pause()
            else -> {
                if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition(0)
                // a station resumes live, not where it was paused an hour ago
                if (streams.isNotEmpty()) { reconnects = 0; player.stop(); player.seekToDefaultPosition() }
                player.prepare()
                player.play()
                startService()
            }
        }
    }

    override fun next() = player.seekToNext()
    override fun previous() = player.seekToPrevious()
    override fun seek(seconds: Double) = player.seekTo((seconds * 1000).toLong())
    fun pause() = player.pause()

    /** Nothing to go back to: the notification goes away with it. */
    fun stop() {
        starting?.cancel()
        player.stop()
        player.clearMediaItems()
        origin = null
        publish()
        app.stopService(Intent(app, PlaybackService::class.java))
    }

    fun show(n: Notice) {
        _notice.value = n
        noticeJob?.cancel()
        noticeJob = scope.launch { delay(3_500); _notice.value = null }
    }

    // --- state ---------------------------------------------------------------------

    private inner class Watcher : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (player.isPlaying && streams.isNotEmpty()) reconnects = 0
            publish()
        }

        /**
         * A station says what it plays. What the queue entry says would win over
         * it, so it goes into the entry: song as the title, station below. The
         * notification shows the same.
         */
        override fun onMetadata(metadata: Metadata) {
            val item = player.currentMediaItem ?: return
            val station = item.mediaMetadata.station?.toString() ?: return
            val song = (0 until metadata.length()).firstNotNullOfOrNull { (metadata[it] as? IcyInfo)?.title }
                ?.trim() ?: return
            val known = song.isNotEmpty() && song != "-" && !song.equals(station, ignoreCase = true)
            val m = item.mediaMetadata.buildUpon()
                .setTitle(if (known) song else station)
                .setArtist(if (known) station else null)
                .build()
            if (m != item.mediaMetadata) {
                // the address stays the same: playback does not notice
                player.replaceMediaItem(player.currentMediaItemIndex, item.buildUpon().setMediaMetadata(m).build())
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (streams.isEmpty()) {
                show(Notice(res = R.string.play_failed, tone = Tone.Danger))
                return
            }
            val m = player.currentMediaItem?.mediaMetadata ?: return
            val title = m.station?.toString().orEmpty()
            val icon = m.artworkUri?.toString().orEmpty()
            when {
                streams.size > 1 -> { streams = streams.drop(1); playStream(title, icon) }
                // a train tunnel, Wi-Fi to mobile data: the station is still there
                reconnects++ < RECONNECTS -> scope.launch {
                    delay(2_000L * reconnects)
                    if (player.playerError != null && player.playWhenReady) player.prepare()
                }
                else -> {
                    player.pause()
                    show(Notice(res = R.string.radio_unreachable, tone = Tone.Danger))
                }
            }
        }
    }

    private fun publish() {
        val item = player.currentMediaItem
        val waiting = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING
        _pending.value = starting?.isActive == true || waiting
        if (item == null) { _track.value = null; return }
        val m = player.mediaMetadata
        val station = item.mediaMetadata.station?.toString().orEmpty()
        val title = m.title?.toString().orEmpty().ifBlank { station }
        val duration = when {
            station.isNotEmpty() -> 0.0
            player.duration != C.TIME_UNSET -> player.duration / 1000.0
            else -> (item.mediaMetadata.durationMs ?: 0) / 1000.0
        }
        _track.value = Track(
            title = title,
            // on a station the title is the song; say which station it is
            subtitle = if (station.isNotEmpty()) station.takeIf { it != title }.orEmpty()
            else listOfNotNull(m.artist, m.albumTitle).filter { it.isNotBlank() }.joinToString(" · "),
            playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED,
            moving = player.isPlaying,
            position = player.currentPosition / 1000.0,
            at = if (player.isPlaying) SystemClock.elapsedRealtime() else 0,
            duration = duration,
            canSeek = duration > 0 && player.isCurrentMediaItemSeekable,
            art = item.mediaMetadata.artworkUri?.toString(),
            canSkip = station.isEmpty(),
        )
    }
}
