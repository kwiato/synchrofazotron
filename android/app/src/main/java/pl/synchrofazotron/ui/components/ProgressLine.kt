package pl.synchrofazotron.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import kotlinx.coroutines.delay
import pl.synchrofazotron.R
import pl.synchrofazotron.core.play.Track
import pl.synchrofazotron.ui.theme.Spacing

/** The strip the line lives in, between the player and the navigation. */
val LINE_BAND = 30.dp
/** How much it rises with the pulled-out card; the times appear in its place. */
val LINE_RISE = 23.dp

private val TOUCH = 36.dp
private val DASH = 6.dp
private val GAP = 4.dp

/**
 * Where the track is: a dashed line between the player and the sources, made of
 * the same rectangular segments as the ring in the logo, with a dot at the
 * place one is at. There is one for the whole app. With the card pulled out ([open], 0..1, read only while drawing) it
 * lifts a little and shows the times.
 *
 * Drag it anywhere to seek; a tap seeks only with the card open, because closed
 * it lies between two things one aims at.
 */
@Composable
fun ProgressLine(track: Track, open: () -> Float, isOpen: Boolean, onSeek: (Double) -> Unit, modifier: Modifier = Modifier) {
    val duration = track.duration.toFloat()
    var position by remember { mutableFloatStateOf(track.positionAt(SystemClock.elapsedRealtime()).toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(track, dragging) {
        while (!dragging) {
            position = track.positionAt(SystemClock.elapsedRealtime()).toFloat()
            if (!track.moving) break
            delay(250)
        }
    }
    val seek by rememberUpdatedState(onSeek)
    val length by rememberUpdatedState(duration)
    fun at(x: Float, width: Int) = (x / width).coerceIn(0f, 1f) * length

    val label = stringResource(R.string.progress_label)
    val gestures = if (!track.canSeek) Modifier else Modifier
        .pointerInput(Unit) {
            detectHorizontalDragGestures(
                onDragStart = { dragging = true; position = at(it.x, size.width) },
                onDragEnd = { seek(position.toDouble()); dragging = false },
                onDragCancel = { dragging = false },
            ) { change, _ ->
                change.consume()
                position = at(change.position.x, size.width)
            }
        }
        .pointerInput(isOpen) {
            if (isOpen) detectTapGestures { position = at(it.x, size.width); seek(position.toDouble()) }
        }
        .semantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(position, 0f..length)
            setProgress { seek(it.toDouble()); true }
        }

    val ink = MaterialTheme.colorScheme.onSurface
    val grip = animateFloatAsState(if (dragging) 1f else 0f, label = "grip")
    Box(modifier.fillMaxWidth().height(LINE_BAND)) {
        // the times, where the line was
        val elapsed by remember { derivedStateOf { clock(position.toDouble()) } }
        Row(
            Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(bottom = 6.dp)
                .graphicsLayer { alpha = ((open() - 0.6f) / 0.4f).coerceIn(0f, 1f) },
        ) {
            Text(elapsed, style = MaterialTheme.typography.labelSmall, color = ink, modifier = Modifier.weight(1f))
            Text(clock(track.duration), style = MaterialTheme.typography.labelSmall, color = ink)
        }
        Box(
            Modifier.fillMaxWidth()
                .align(Alignment.Center)
                .graphicsLayer { translationY = -LINE_RISE.toPx() * open() }
                // easier to hit than to see: the touch area is taller than the band
                .layout { measurable, c ->
                    val h = TOUCH.roundToPx()
                    val p = measurable.measure(c.copy(minHeight = h, maxHeight = h))
                    layout(p.width, LINE_BAND.roundToPx()) { p.place(0, (LINE_BAND.roundToPx() - h) / 2) }
                }
                .then(gestures),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                // whole segments only, spread to the full width
                val step = DASH.toPx() + GAP.toPx()
                val count = ((size.width + GAP.toPx()) / step).toInt().coerceAtLeast(2)
                val pitch = (size.width + GAP.toPx()) / count
                val dash = pitch - GAP.toPx()
                val part = if (length > 0) (position / length).coerceIn(0f, 1f) else 0f
                val head = part * count
                val h = lerp(4.dp, 5.dp, open()).toPx()
                // The dot: where one is, and the thing to grab. Under a finger it
                // grows and takes the color of the ring's shimmer.
                val rest = lerp(5.dp, 7.dp, open())
                val radius = lerp(rest, 10.dp, grip.value).toPx()
                val x = (part * size.width).coerceIn(radius, size.width - radius)
                val air = radius + 3.dp.toPx()
                for (i in 0 until count) {
                    // the dashes stop short of the dot, or it would look like one of them
                    val left = i * pitch
                    val right = left + dash
                    val from = if (left > x - air && left < x + air) x + air else left
                    val to = if (right > x - air && right < x + air) x - air else right
                    if (to - from < 1f) continue
                    val filled = (head - i).coerceIn(0f, 1f)
                    drawRoundRect(
                        color = ink.copy(alpha = 0.22f + 0.78f * filled),
                        topLeft = Offset(from, (size.height - h) / 2),
                        size = Size(to - from, h),
                        cornerRadius = CornerRadius(h * 0.3f),
                    )
                }
                drawCircle(
                    color = lerp(ink, lerp(ShimmerCyan, ShimmerMagenta, part), grip.value),
                    radius = radius,
                    center = Offset(x, size.height / 2),
                )
            }
            if (dragging) {
                // above the finger, which hides everything else
                Surface(
                    // the dot's color: readable over the bar in either theme
                    color = lerp(ShimmerCyan, ShimmerMagenta, if (length > 0) position / length else 0f),
                    contentColor = Color(0xFF0B0B0C),
                    shape = RoundedCornerShape(10.dp),
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .layout { measurable, c ->
                            val p = measurable.measure(c.copy(minWidth = 0, minHeight = 0))
                            val x = c.maxWidth * (if (length > 0) position / length else 0f) - p.width / 2
                            layout(c.maxWidth, 0) { p.place(x.toInt().coerceIn(0, c.maxWidth - p.width), 0) }
                        }
                        .offset(y = (-34).dp),
                ) {
                    Text(
                        elapsed,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = Spacing.xs2, vertical = Spacing.xs3),
                    )
                }
            }
        }
    }
}
