package pl.synchrofazotron.ui.components

import androidx.compose.ui.graphics.Color
import pl.synchrofazotron.core.net.Source
import pl.synchrofazotron.core.net.StatusResponse

// Status colors: the same in every theme, like the web app's dots.
val StatusGood = Color(0xFF34D399)
val StatusWarn = Color(0xFFFBBF24)
val StatusDanger = Color(0xFFF87171)
val StatusNeutral = Color(0xFF9AA1AB)

/** The source the player bar and Now tab follow: first playing, else first known. */
fun primarySource(status: StatusResponse?): Source? =
    status?.sources?.firstOrNull { it.playing } ?: status?.sources?.firstOrNull()

/** Subtitle under the track name: artist (LMS) · "name — state" or just state. */
fun srcSub(p: Source): String {
    val bits = mutableListOf<String>()
    if (p.artist.isNotBlank()) bits.add(p.artist)
    bits.add(if (p.detail.isNotBlank()) "${p.name} — ${p.state}" else p.state)
    return bits.joinToString(" · ")
}

/** 0:07, 4:33, 1:02:05 */
fun clock(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    val h = s / 3600
    val m = s % 3600 / 60
    val rest = "%02d".format(s % 60)
    return if (h > 0) "$h:${"%02d".format(m)}:$rest" else "$m:$rest"
}
