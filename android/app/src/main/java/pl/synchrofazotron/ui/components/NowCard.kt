package pl.synchrofazotron.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.launch
import pl.synchrofazotron.ui.theme.Spacing

val MINI_HEIGHT = 68.dp

/** How far the card is pulled out: 0 = the small bar, 1 = up to the top. */
@Stable
class NowCardState {
    internal val progress = Animatable(0f)

    /** More open than not; changes once per opening, not with every frame. */
    val open: Boolean by derivedStateOf { progress.value > 0.5f }
    /** The same as a number, for things that move along; read it while drawing. */
    val fraction: Float get() = progress.value
    internal val visible: Boolean by derivedStateOf { progress.value > 0f }

    suspend fun show() = settle(1f)
    suspend fun hide() = settle(0f)
    internal suspend fun settle(target: Float) {
        progress.animateTo(target, spring(stiffness = Spring.StiffnessMediumLow))
    }
}

/**
 * The player: a small bar floating above the navigation, which grows into "now
 * playing" when pulled up or tapped. One surface that changes its size, so the
 * finger always holds the thing it moves. It grows only upwards: [below], the
 * height of the navigation under it, stays free and usable.
 *
 * Lies over the whole screen.
 * The progress is read only while laying out and drawing: a drag recomposes
 * nothing.
 */
@Composable
fun NowCard(
    state: NowCardState,
    below: Dp,
    mini: @Composable () -> Unit,
    full: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    BackHandler(enabled = state.open) { scope.launch { state.hide() } }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screenW = constraints.maxWidth
        val screenH = constraints.maxHeight
        val density = LocalDensity.current
        val miniH = with(density) { MINI_HEIGHT.roundToPx() }
        val cardH = screenH - with(density) { below.roundToPx() }      // pulled out
        val restTop = cardH - miniH
        val side = with(density) { Spacing.xs.roundToPx() }
        val scheme = MaterialTheme.colorScheme

        val drag = rememberDraggableState { dy ->
            scope.launch { state.progress.snapTo((state.progress.value - dy / restTop).coerceIn(0f, 1f)) }
        }
        Box(
            Modifier
                .layout { measurable, _ ->
                    val p = state.progress.value
                    val pad = lerp(side, 0, p)
                    val card = measurable.measure(Constraints.fixed(screenW - 2 * pad, lerp(miniH, cardH, p)))
                    layout(screenW, screenH) { card.place(pad, lerp(restTop, 0, p)) }
                }
                .graphicsLayer {
                    shape = RoundedCornerShape(lerp(28.dp.toPx(), 0f, state.progress.value))
                    clip = true
                    shadowElevation = 8.dp.toPx()
                }
                .drawBehind {
                    // The bar's color is gone before the content shows (halfway
                    // between black and white nothing is readable); then a shade
                    // off the page, so the card has an edge, until it is the page.
                    val p = state.progress.value
                    drawRect(
                        if (p < 0.25f) lerp(scheme.inverseSurface, scheme.surfaceContainer, p / 0.25f)
                        else lerp(scheme.surfaceContainer, scheme.background, (p - 0.25f) / 0.75f),
                    )
                }
                .draggable(
                    drag, Orientation.Vertical,
                    onDragStopped = { velocity ->
                        // a flick decides by its direction, a slow drag by where it ended
                        val flick = 400 * density.density
                        val target = when {
                            velocity < -flick -> 1f
                            velocity > flick -> 0f
                            else -> if (state.open) 1f else 0f
                        }
                        // not in the drag's own scope: the next touch would cancel it halfway
                        scope.launch { state.settle(target) }
                    },
                ),
        ) {
            if (state.visible) {
                Box(
                    Modifier
                        .graphicsLayer { alpha = ((state.progress.value - 0.25f) / 0.5f).coerceIn(0f, 1f) }
                        // Laid out at full size from the start and only
                        // uncovered: nothing in it moves about while the card grows.
                        .layout { measurable, c ->
                            val content = measurable.measure(Constraints.fixed(screenW, cardH))
                            layout(c.maxWidth, c.maxHeight) { content.place((c.maxWidth - screenW) / 2, 0) }
                        },
                ) {
                    CompositionLocalProvider(LocalContentColor provides scheme.onSurface) { full() }
                }
            }
            if (!state.open) {
                Box(
                    Modifier.fillMaxWidth().height(MINI_HEIGHT)
                        .graphicsLayer { alpha = (1f - state.progress.value / 0.25f).coerceIn(0f, 1f) },
                ) {
                    CompositionLocalProvider(LocalContentColor provides scheme.inverseOnSurface) { mini() }
                }
            }
        }
    }
}
