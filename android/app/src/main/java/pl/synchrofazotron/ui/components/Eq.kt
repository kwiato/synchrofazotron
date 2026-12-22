package pl.synchrofazotron.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/**
 * Tiny animated equalizer glyph — the "is playing" indicator.
 *
 * The bar heights are read only while drawing. Read any earlier, they would
 * make Compose recompose and lay out the screen around them on every frame.
 */
@Composable
fun Eq(on: Boolean, modifier: Modifier = Modifier, bars: Int = 3, color: Color = LocalContentColor.current) {
    val heights: List<State<Float>>? = if (!on) null else {
        val transition = rememberInfiniteTransition(label = "eq")
        List(bars) { i ->
            transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 500 + i * 120, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "bar$i",
            )
        }
    }
    Spacer(
        modifier.size(width = (bars * 5 - 2).dp, height = 14.dp).graphicsLayer().drawBehind {
            // 3 wide bars with gaps of 2, scaled to whatever size the caller set
            val unit = size.width / (bars * 5 - 2)
            repeat(bars) { i ->
                val h = size.height * (heights?.get(i)?.value ?: 0.2f)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(i * 5 * unit, size.height - h),
                    size = Size(3 * unit, h),
                    cornerRadius = CornerRadius(unit, unit),
                )
            }
        },
    )
}
