package pl.synchrofazotron.ui.components

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pl.synchrofazotron.R
import pl.synchrofazotron.core.play.DeckQueue
import kotlin.math.abs
import kotlin.math.roundToInt

/** The height of the whole thing, reflection included, in covers. */
const val COVER_FLOW_HEIGHT = 1.24f

private const val AROUND = 6            // covers on each side that exist at all
private const val SLOTS = 2 * AROUND + 1
private const val AHEAD = 8             // further ones whose pictures are fetched
private const val GAP = 0.58f           // the middle one to its neighbour, in covers
private const val STEP = 0.12f          // between the ones further out
private const val ANGLE = 64f
private const val EYE = 2.6f            // how far away one stands, in covers
private const val FINGER = 0.5f         // a finger's way for one cover, in covers
private const val SHADE = 0.34f         // how dark the neighbour of the middle one is
private const val DEEPER = 0.08f        // and each one further out
private const val RETURN_AFTER = 6_000L
private const val START_LIMIT = 10_000L

/**
 * Where the row of covers stands. [position] is a number from the list with a
 * fraction; it is read only while placing the covers, so a movement composes
 * nothing but the one cover that comes in at the edge.
 */
@Stable
class CoverFlowState internal constructor(start: Int) {
    var position by mutableFloatStateOf(start.toFloat())
        private set
    val centre: Int by derivedStateOf { position.roundToInt() }

    /** Away from what plays, by hand. */
    internal var looking by mutableStateOf(false)

    /** Chosen, and not playing yet. */
    internal var wanted by mutableStateOf<Int?>(null)

    internal var numbers = start..start
    internal var pxPerCover = 1f

    internal val scrollable = ScrollableState { px ->
        val before = position
        position = (before + px / pxPerCover).coerceIn(numbers.first.toFloat(), numbers.last.toFloat())
        (position - before) * pxPerCover
    }

    /** Back to what plays. */
    fun follow() { looking = false; wanted = null }

    internal fun jump(number: Int) { position = number.toFloat() }

    internal suspend fun show(number: Int) = scrollable.scroll { settle(number, 0f) }

    private suspend fun ScrollScope.settle(number: Int, velocity: Float) {
        AnimationState(position, velocity).animateTo(number.toFloat(), spring(stiffness = Spring.StiffnessMediumLow)) {
            scrollBy((value - position) * pxPerCover)
        }
    }

    /** Rolls on by itself and stops exactly on a cover. */
    internal val fling = object : FlingBehavior {
        private val decay = exponentialDecay<Float>(frictionMultiplier = 0.65f)

        override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
            val v = initialVelocity / pxPerCover
            val natural = decay.calculateTargetValue(position, v)
            val end = natural.roundToInt().coerceIn(numbers)
            val way = end - position
            var left = v
            // a slightly different push takes it to the cover, not next to it
            if (natural.roundToInt() == end && abs(way) > 0.5f && way * v > 0) {
                AnimationState(position, v * way / (natural - position)).animateDecay(decay) {
                    scrollBy((value - position) * pxPerCover)
                    left = velocity
                }
            }
            settle(end, left)
            return 0f
        }
    }
}

/** Follows the queue, unless somebody is looking through it. */
@Composable
fun rememberCoverFlow(queue: DeckQueue?): CoverFlowState {
    val state = remember { CoverFlowState(queue?.index ?: 0) }
    if (queue == null) return state
    // another list: nothing in between to roll past
    val list = queue[queue.index]?.key
    val shown = remember { arrayOf<DeckQueue?>(null) }
    val before = shown[0]
    if (before !== queue) {
        shown[0] = queue
        state.numbers = queue.numbers
        val at = state.centre
        if (before == null || (before[at]?.key != queue[at]?.key && before[before.index]?.key != queue[before.index]?.key)) {
            state.follow()
            state.jump(queue.index)
        }
    }
    LaunchedEffect(queue.index, list) { if (state.wanted == queue.index) state.wanted = null }
    LaunchedEffect(state.wanted) {
        if (state.wanted != null) { delay(START_LIMIT); state.wanted = null }
    }
    val target = state.wanted ?: queue.index
    LaunchedEffect(target, state.looking) { if (!state.looking && state.position != target.toFloat()) state.show(target) }
    return state
}

/**
 * The queue as a row of covers, the way iTunes once had it: the one in the
 * middle faces you, the others stand turned aside. Swiping only looks around;
 * a tap on the middle cover plays it, a tap on another brings it to the middle.
 * Left alone, the row goes back to what plays.
 */
@Composable
fun CoverFlow(
    state: CoverFlowState,
    queue: DeckQueue,
    cover: Dp,
    onPlay: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val side = with(density) { cover.roundToPx() }
    state.pxPerCover = side * FINGER
    val now by rememberUpdatedState(queue)
    val touch = remember { MutableInteractionSource() }
    val held by touch.collectIsDraggedAsState()
    val centre = state.centre

    LaunchedEffect(held) { if (held) { state.wanted = null; state.looking = true } }
    LaunchedEffect(held, centre, state.looking) {
        if (!held && state.looking) { delay(RETURN_AFTER); state.looking = false }
    }

    fun play() {
        val n = state.centre
        if (n == now.index) return
        state.wanted = n
        state.looking = false
        onPlay(n)
    }
    fun look(number: Int): Boolean {
        if (number !in now.numbers) return false
        state.wanted = null
        state.looking = true
        scope.launch { state.show(number) }
        return true
    }

    // The pictures a swipe will need, before it needs them.
    val context = LocalContext.current
    LaunchedEffect(centre, queue.items, side) {
        delay(120)                                      // not for every cover flying past
        for (d in AROUND + 1..AROUND + AHEAD) for (n in listOf(centre + d, centre - d)) {
            queue[n]?.art?.let { context.imageLoader.enqueue(request(context, it, side)) }
        }
    }

    val entry = queue[centre]
    val playLabel = stringResource(R.string.flow_play)
    val nextLabel = stringResource(R.string.flow_next)
    val prevLabel = stringResource(R.string.flow_prev)
    val height = cover * COVER_FLOW_HEIGHT
    Box(
        modifier.fillMaxWidth().height(height)
            .semantics {
                contentDescription = listOfNotNull(entry?.title, entry?.subtitle).joinToString(", ")
                if (centre != queue.index) onClick(playLabel) { play(); true }
                customActions = listOf(
                    CustomAccessibilityAction(nextLabel) { look(state.centre + 1) },
                    CustomAccessibilityAction(prevLabel) { look(state.centre - 1) },
                )
            }
            .scrollable(
                state.scrollable, Orientation.Horizontal, reverseDirection = true,
                flingBehavior = state.fling, interactionSource = touch,
            )
            .pointerInput(side) {
                detectTapGestures { at ->
                    val d = coverAt((at.x - size.width / 2f) / side)
                    if (d == 0) play() else look(state.centre + d)
                }
            },
    ) {
        Layout(
            content = {
                // A slot keeps its place and takes on another cover: one step
                // changes one slot, nothing is thrown away.
                repeat(SLOTS) { slot ->
                    val number = centre - AROUND + (slot - (centre - AROUND)).mod(SLOTS)
                    Cover(queue[number], side) { abs(number - state.position) }
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) { slots, c ->
            val h = (side * COVER_FLOW_HEIGHT).roundToInt()
            val placeables = slots.map { it.measure(Constraints.fixed(side, h)) }
            layout(c.maxWidth, c.maxHeight) {
                val at = state.position
                placeables.forEachIndexed { slot, p ->
                    val number = centre - AROUND + (slot - (centre - AROUND)).mod(SLOTS)
                    val d = number - at
                    val turned = d.coerceIn(-1f, 1f)
                    val x = (c.maxWidth - side) / 2f + side * (turned * GAP + (d - turned) * STEP)
                    p.placeWithLayer(IntOffset.Zero, zIndex = -abs(d)) {
                        translationX = x
                        rotationY = -turned * ANGLE
                        val s = 1f - 0.16f * abs(turned)
                        scaleX = s
                        scaleY = s
                        cameraDistance = EYE * side / 72        // a layer counts it in 72 pixels
                        transformOrigin = TransformOrigin(0.5f, 0.5f / COVER_FLOW_HEIGHT)
                    }
                }
            }
        }
        // on a cover that is not the one playing: a tap plays it
        val offer by animateFloatAsState(if (state.looking && !held && centre != queue.index) 1f else 0f, label = "offer")
        Box(
            Modifier.align(Alignment.TopCenter).offset(y = (cover - 64.dp) / 2).size(64.dp)
                .graphicsLayer { alpha = offer }
                .background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.85f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.PlayArrow, contentDescription = null,
                tint = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.size(36.dp),
            )
        }
    }
}

/** Which cover lies [x] covers off the middle: 0, or how many further. */
private fun coverAt(x: Float): Int {
    val a = abs(x)
    if (a <= 0.5f) return 0
    // turned aside a cover is about half as wide; its outer edge is what shows
    val n = 1 + ((a - GAP - 0.22f) / STEP).coerceAtLeast(0f).let { kotlin.math.ceil(it).toInt() }
    return if (x < 0) -n else n
}

private fun request(context: android.content.Context, art: String, side: Int) =
    ImageRequest.Builder(context).data(art).size(side).build()

/**
 * One cover and its reflection, going into the shadow with its distance from the
 * middle ([away], in covers). Drawn once, the shadow too: a movement changes only
 * how their layers are put on the screen.
 */
@Composable
private fun Cover(entry: DeckQueue.Entry?, side: Int, away: () -> Float) {
    if (entry == null) { Spacer(Modifier); return }
    Box {
        Picture(entry, side)
        Spacer(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    val d = away()
                    alpha = SHADE * d.coerceAtMost(1f) + DEEPER * (d - 1f).coerceIn(0f, AROUND - 1f)
                    compositingStrategy = CompositingStrategy.ModulateAlpha     // no buffer of its own
                }
                .drawBehind {
                    val w = size.width
                    val top = w + 2.dp.toPx()
                    drawRect(Color.Black, size = Size(w, w))
                    // the reflection as much as it shows
                    drawRect(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.38f), 1f to Color.Transparent, startY = top, endY = size.height,
                        ),
                        topLeft = Offset(0f, top), size = Size(w, size.height - top),
                    )
                },
        )
    }
}

@Composable
private fun Picture(entry: DeckQueue.Entry, side: Int) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val note = rememberVectorPainter(Icons.Rounded.MusicNote)
    val art = entry.art?.let { rememberAsyncImagePainter(remember(it, side) { request(context, it, side) }) }
    val page = scheme.background
    Spacer(
        Modifier.fillMaxSize().drawBehind {
            val w = size.width
            val gap = 2.dp.toPx()
            fun DrawScope.face() {
                if (art?.state is AsyncImagePainter.State.Success) picture(art, w)
                else {
                    drawRect(scheme.surfaceContainerHigh, size = Size(w, w))
                    translate(w * 0.35f, w * 0.35f) {
                        with(note) { draw(Size(w * 0.3f, w * 0.3f), colorFilter = ColorFilter.tint(scheme.outline)) }
                    }
                }
                drawRect(scheme.outline.copy(alpha = 0.4f), size = Size(w, w), style = Stroke(1.dp.toPx()))
            }
            // Covers behind must not show through, so the reflection fades by
            // being painted over in the color of the page.
            val hair = 1.dp.toPx()                      // or the edges leave a thin line
            clipRect(0f, w + gap, w, size.height - hair) {
                withTransform({ translate(top = 2 * w + gap); scale(1f, -1f, Offset.Zero) }) { face() }
            }
            drawRect(page, topLeft = Offset(0f, w), size = Size(w, gap))
            drawRect(
                Brush.verticalGradient(
                    0f to page.copy(alpha = 0.62f), 1f to page, startY = w + gap, endY = size.height - 2 * hair,
                ),
                topLeft = Offset(-hair, w + gap), size = Size(w + 2 * hair, size.height - w - gap),
            )
            face()
        },
    )
}

/** Fills the square, cutting what sticks out. */
private fun DrawScope.picture(p: Painter, side: Float) {
    val own = p.intrinsicSize
    val scale = side / minOf(own.width, own.height)
    val w = own.width * scale
    val h = own.height * scale
    clipRect(0f, 0f, side, side) {
        translate((side - w) / 2, (side - h) / 2) { with(p) { draw(Size(w, h)) } }
    }
}
