package pl.synchrofazotron.ui.components

import androidx.compose.ui.graphics.Color

// Status colors: the same in every theme, like the web app's dots.
val StatusGood = Color(0xFF34D399)
val StatusWarn = Color(0xFFFBBF24)
val StatusDanger = Color(0xFFF87171)
val StatusNeutral = Color(0xFF9AA1AB)

/** 0:07, 4:33, 1:02:05 */
fun clock(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    val h = s / 3600
    val m = s % 3600 / 60
    val rest = "%02d".format(s % 60)
    return if (h > 0) "$h:${"%02d".format(m)}:$rest" else "$m:$rest"
}
