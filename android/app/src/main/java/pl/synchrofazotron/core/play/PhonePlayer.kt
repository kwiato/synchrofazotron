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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import pl.synchrofazotron.R
import pl.synchrofazotron.core.Notice
import pl.synchrofazotron.core.Tone
import pl.synchrofazotron.core.jellyfin.Jellyfin
import pl.synchrofazotron.core.jellyfin.JellyfinTrack
import pl.synchrofazotron.core.net.PanelClient
import pl.synchrofazotron.core.net.QueueInfo
import pl.synchrofazotron.core.net.TuneIn
import pl.synchrofazotron.core.prefs.phoneId

/** What was asked for, so that it can be started again somewhere else. */
sealed interface Origin {
    data class Station(val url: String, val title: String) : Origin
    class Music(val tracks: List<JellyfinTrack>) : Origin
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
        private const val TAKE_OVER_LIMIT = 15_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jellyfin = Jellyfin.get(app)

    private val _track = MutableStateFlow<Track?>(null)
    override val track: StateFlow<Track?> = _track.asStateFlow()
    private val _queue = MutableStateFlow<DeckQueue?>(null)
    override val queue: StateFlow<DeckQueue?> = _queue.asStateFlow()
    private var entries: List<DeckQueue.Entry> = emptyList()
    private val _pending = MutableStateFlow(false)
    override val pending: StateFlow<Boolean> = _pending.asStateFlow()
    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice.asStateFlow()

    var origin: Origin? = null
        private set
    val index: Int get() = player.currentMediaItemIndex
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
        begin { station(url, title, icon) }
    }

    private suspend fun station(url: String, title: String, icon: String): Boolean {
        val found = TuneIn.streams(url)
        if (found.isEmpty()) {
            show(Notice(res = R.string.radio_unreachable, tone = Tone.Danger))
            return false
        }
        origin = Origin.Station(url, title)
        streams = found
        reconnects = 0
        playStream(title, icon)
        return true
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
        music(tracks, tracks.indexOfFirst { it.id == from }.coerceAtLeast(0))
    }

    private fun music(tracks: List<JellyfinTrack>, index: Int, position: Double = 0.0) {
        origin = Origin.Music(tracks)
        streams = emptyList()
        start(tracks.map(::item), index, position)
    }

    // --- taking over from a device ------------------------------------------------

    /** Can this phone go on with what a device plays? Jellyfin: only with an
     *  account of its own on the same server. */
    suspend fun canTake(q: QueueInfo): Boolean {
        val now = q.current ?: return false
        return when (now.source) {
            "radio" -> now.link.startsWith("http")
            "jellyfin" -> q.server.isNotEmpty() && jellyfin.account.value != null && q.server == jellyfin.serverId()
            else -> false
        }
    }

    /**
     * Goes on here with what the device at [address] plays, from the same moment.
     * The device pauses only once this phone really plays. [onlyOwn]: leave music
     * alone that somebody else started, without a word.
     */
    fun takeOver(address: String, onlyOwn: Boolean) = begin {
        val panel = PanelClient(address)
        try {
            val q = withContext(Dispatchers.IO) { runCatching { panel.queue() }.getOrNull() }
            val now = q?.current
            if (now == null || !q.playing || (onlyOwn && q.owner != phoneId(app))) return@begin
            val started = when {
                !canTake(q) -> false
                now.source == "radio" -> station(now.link, now.title, "")
                else -> {
                    val tracks = jellyfin.byIds(q.items.map { it.id }).orEmpty()
                    val index = tracks.indexOfFirst { it.id == now.id }
                    if (index >= 0) music(tracks, index, q.position)
                    index >= 0
                }
            }
            if (!started) {
                show(Notice(res = R.string.place_not_taken, tone = Tone.Warn))
                return@begin
            }
            if (withTimeoutOrNull(TAKE_OVER_LIMIT) { track.first { it?.moving == true } } != null) {
                withContext(Dispatchers.IO) { runCatching { panel.control("lms", "pause") } }
            }
        } finally {
            panel.close()
        }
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

    private fun start(items: List<MediaItem>, index: Int, position: Double = 0.0) {
        entries = items.map {
            val m = it.mediaMetadata
            DeckQueue.Entry(
                it.mediaId, m.title?.toString().orEmpty(), under(m.artist, m.albumTitle), m.artworkUri?.toString(),
            )
        }
        player.setMediaItems(items, index, if (position > 0) (position * 1000).toLong() else C.TIME_UNSET)
        player.prepare()
        player.play()
        startService()
        publish()                                       // not the previous track any more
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
    override fun go(number: Int) {
        if (number !in 0 until player.mediaItemCount) return
        player.seekToDefaultPosition(number)
        player.prepare()
        player.play()
        startService()
    }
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

    private fun under(artist: CharSequence?, album: CharSequence?): String =
        listOfNotNull(artist, album).filter { it.isNotBlank() }.joinToString(" · ")

    private fun publish() {
        val item = player.currentMediaItem
        val waiting = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING
        _pending.value = starting?.isActive == true || waiting
        _queue.value = if (item == null || entries.size < 2) null else DeckQueue(player.currentMediaItemIndex, entries)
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
            else under(m.artist, m.albumTitle),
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
