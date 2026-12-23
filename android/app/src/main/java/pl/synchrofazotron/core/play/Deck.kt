package pl.synchrofazotron.core.play

import kotlinx.coroutines.flow.StateFlow
import pl.synchrofazotron.core.net.Source
import pl.synchrofazotron.core.net.StatusResponse

/** What a player shows about the music, whichever deck it comes from. */
data class Track(
    val title: String,
    val subtitle: String,
    val playing: Boolean,
    /** The position runs (playing, and not waiting for data). */
    val moving: Boolean = playing,
    val position: Double = 0.0,
    /** When [position] was right (elapsedRealtime); 0 while it stands still. */
    val at: Long = 0,
    /** 0 = a live stream. */
    val duration: Double = 0.0,
    val canSeek: Boolean = false,
    val art: String? = null,
    val controllable: Boolean = true,
    /** There is a previous / next to go to; not on a station played here. */
    val canSkip: Boolean = true,
) {
    /** The position now: the player reports it only now and then. */
    fun positionAt(now: Long): Double {
        val p = if (moving && at > 0) position + (now - at) / 1000.0 else position
        return if (duration > 0) p.coerceIn(0.0, duration) else p
    }
}

/**
 * Where the music plays: a device at home (PanelSession) or this phone
 * (PhonePlayer). The screens talk to this and do not care which one it is.
 */
interface Deck {
    val track: StateFlow<Track?>

    /** Between a tap and the player doing something about it. */
    val pending: StateFlow<Boolean>
    fun toggle()
    fun next()
    fun previous()
    fun seek(seconds: Double)
}

/** The source a device's player follows: first playing, else first known. */
fun primarySource(status: StatusResponse?): Source? =
    status?.sources?.firstOrNull { it.playing } ?: status?.sources?.firstOrNull()

/** Subtitle under the track name: artist (LMS) · "name — state" or just state. */
fun srcSub(p: Source): String {
    val bits = mutableListOf<String>()
    if (p.artist.isNotBlank()) bits.add(p.artist)
    bits.add(if (p.detail.isNotBlank()) "${p.name} — ${p.state}" else p.state)
    return bits.joinToString(" · ")
}
