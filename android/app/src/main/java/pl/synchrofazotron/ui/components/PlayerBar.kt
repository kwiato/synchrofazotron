package pl.synchrofazotron.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.em
import pl.synchrofazotron.ui.theme.Spacing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import android.os.SystemClock
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pl.synchrofazotron.R
import pl.synchrofazotron.core.PanelSession
import pl.synchrofazotron.core.net.Source
import pl.synchrofazotron.core.net.StatusResponse

@Composable
fun PlayerBar(session: PanelSession, onHome: () -> Unit, modifier: Modifier = Modifier) {
    val status by session.status.collectAsStateWithLifecycle()
    val pending by session.pending.collectAsStateWithLifecycle()

    val p = primarySource(status)
    val ctrlOff = !(p?.controllable == true && p.id.isNotBlank())

    // Drag-follow sheet: progress 0(closed)..1(open) tracks the finger, snaps on release.
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var contentH by remember { mutableIntStateOf(0) }
    var netDrag by remember { mutableFloatStateOf(0f) } // per-gesture: <0 up (open), >0 down (close)
    val density = LocalDensity.current
    val fallbackPx = with(density) { 280.dp.toPx() }
    fun dragSpan() = if (contentH > 0) contentH.toFloat() else fallbackPx
    // Settle by drag direction so a downward drag always collapses (not just when
    // it crosses a fixed fraction); a near-zero net drag snaps to the nearest end.
    fun settle() {
        val target = when {
            netDrag < 0f -> 1f
            netDrag > 0f -> 0f
            else -> if (progress.value > 0.5f) 1f else 0f
        }
        scope.launch { progress.animateTo(target) }
    }
    // derived: following the finger must not recompose the whole bar
    val open by remember { derivedStateOf { progress.value > 0.5f } }
    val showSheet by remember { derivedStateOf { progress.value > 0f } }

    // Same drag-to-follow gesture, reused on both the bottom handle and the
    // expanded sheet body, so you can drag the sheet itself down to collapse it.
    val dragHandle = Modifier.pointerInput(Unit) {
        detectVerticalDragGestures(
            onDragStart = { netDrag = 0f },
            onDragEnd = { settle() },
            onDragCancel = { settle() },
        ) { change, dy ->
            change.consume()
            netDrag += dy
            scope.launch { progress.snapTo((progress.value - dy / dragSpan()).coerceIn(0f, 1f)) }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shape = RoundedCornerShape(18.dp),
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        // the progress is read here, in the layout phase
                        val sheet = measurable.measure(constraints.copy(minHeight = 0))
                        layout(sheet.width, (contentH * progress.value).toInt()) { sheet.place(0, 0) }
                    }
                    .then(dragHandle),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .wrapContentHeight(align = Alignment.Top, unbounded = true)
                        // stays known after closing, for the next drag
                        .onSizeChanged { if (it.height > 0) contentH = it.height },
                ) {
                    if (showSheet) SourcesSheet(status = status, session = session)
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(dragHandle)
                    .padding(horizontal = Spacing.xs, vertical = Spacing.xs2),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs3),
            ) {
                IconButton(onClick = { scope.launch { progress.animateTo(if (open) 0f else 1f) } }) {
                    Icon(
                        if (open) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.sheet_sources),
                    )
                }
                Eq(on = p?.playing == true)
                Column(
                    modifier = Modifier.weight(1f).padding(horizontal = Spacing.xs3).clickable(onClick = onHome),
                ) {
                    Text(
                        text = p?.let { it.detail.ifBlank { it.name } } ?: stringResource(R.string.now_nothing),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (p != null) {
                        Text(
                            text = srcSub(p),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(enabled = !ctrlOff, onClick = { p?.let { session.control(it.id, "prev") } }) {
                    Icon(Icons.Filled.SkipPrevious, stringResource(R.string.action_prev))
                }
                Box(contentAlignment = Alignment.Center) {
                    FilledIconButton(
                        enabled = !ctrlOff,
                        onClick = { p?.let { session.control(it.id, "toggle") } },
                        modifier = Modifier.size(52.dp),
                        colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.inverseOnSurface,
                            contentColor = MaterialTheme.colorScheme.inverseSurface,
                        ),
                    ) {
                        Icon(
                            if (p?.playing == true) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = stringResource(
                                if (p?.playing == true) R.string.action_pause else R.string.action_play,
                            ),
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    // between the tap and the device doing something about it
                    if (pending) {
                        CircularProgressIndicator(
                            strokeWidth = 2.5.dp,
                            color = StatusGood,
                            modifier = Modifier.size(52.dp),
                        )
                    }
                }
                IconButton(enabled = !ctrlOff, onClick = { p?.let { session.control(it.id, "next") } }) {
                    Icon(Icons.Filled.SkipNext, stringResource(R.string.action_next))
                }
            }
            if (p != null && p.id == "lms" && p.duration > 0) SeekRow(p, session)
        }
    }
}

/**
 * Track position. The device reports it with every poll; in between it runs on
 * locally. A drag in progress is never disturbed by a poll.
 */
@Composable
private fun SeekRow(p: Source, session: PanelSession) {
    var dragging by remember { mutableStateOf(false) }
    var position by remember { mutableFloatStateOf(p.position.toFloat()) }
    LaunchedEffect(p.position, p.playing, p.detail, dragging) {
        if (dragging) return@LaunchedEffect
        val from = SystemClock.elapsedRealtime()
        while (true) {
            val gone = if (p.playing) (SystemClock.elapsedRealtime() - from) / 1000.0 else 0.0
            position = (p.position + gone).coerceAtMost(p.duration).toFloat()
            if (!p.playing) break
            delay(500)
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(start = Spacing.sm, end = Spacing.sm, bottom = Spacing.xs3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(clock(position.toDouble()), style = MaterialTheme.typography.labelSmall)
        SlimSlider(
            value = position,
            max = p.duration.toFloat(),
            enabled = p.canSeek,
            onChange = { dragging = true; position = it },
            onDone = { session.seek(position.toDouble()); dragging = false },
            modifier = Modifier.weight(1f).padding(horizontal = Spacing.xs2),
        )
        Text(clock(p.duration), style = MaterialTheme.typography.labelSmall)
    }
}

/** Slider in the bar's own ink, with a small round thumb and a thin track. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SlimSlider(
    value: Float,
    max: Float,
    onChange: (Float) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val ink = LocalContentColor.current
    Slider(
        value = value.coerceIn(0f, max),
        onValueChange = onChange,
        onValueChangeFinished = onDone,
        valueRange = 0f..max,
        enabled = enabled,
        thumb = {
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                if (enabled) Box(Modifier.size(14.dp).clip(CircleShape).background(ink))
            }
        },
        track = {
            val part = if (max > 0) (value / max).coerceIn(0f, 1f) else 0f
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(ink.copy(alpha = 0.28f))) {
                Box(Modifier.fillMaxWidth(part).height(4.dp).background(ink))
            }
        },
        modifier = modifier.height(32.dp),
    )
}

@Composable
private fun SourcesSheet(status: StatusResponse?, session: PanelSession) {
    val volumes by session.volumes.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        // Wi-Fi + BT glance
        val ssid = status?.wifiSsid.orEmpty()
        val secs = status?.pairSecondsLeft ?: 0
        val btConn = status?.connected.orEmpty()
        val btText = when {
            secs > 0 -> stringResource(R.string.glance_bt_pairing, secs)
            btConn.isNotEmpty() -> btConn.joinToString { it.name }
            status?.btPowered == true -> stringResource(R.string.glance_bt_ready)
            else -> stringResource(R.string.glance_bt_off)
        }
        val btDot = when {
            secs > 0 -> StatusWarn
            btConn.isNotEmpty() -> StatusGood
            status?.btPowered == true -> StatusNeutral
            else -> StatusDanger
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            GlanceItem(
                icon = Icons.Filled.Wifi,
                dot = if (ssid.isNotBlank()) StatusGood else StatusDanger,
                text = ssid.ifBlank { stringResource(R.string.glance_wifi_off) },
                modifier = Modifier.weight(1f),
            )
            GlanceItem(
                icon = Icons.Filled.Bluetooth,
                dot = btDot,
                text = btText,
                modifier = Modifier.weight(1f),
            )
        }

        Text(
            stringResource(R.string.sheet_sources).uppercase(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.08.em,
            color = LocalContentColor.current.copy(alpha = 0.6f),
            modifier = Modifier.padding(top = Spacing.xs, bottom = Spacing.xs3),
        )
        val sources = status?.sources.orEmpty()
        val p = primarySource(status)
        if (sources.isEmpty()) {
            Text(stringResource(R.string.now_nothing), style = MaterialTheme.typography.bodySmall)
        } else {
            // Non-followed sources sit as plain rows; the followed one is boxed below.
            sources.filter { it.id != p?.id }.forEach { s ->
                SheetRow(s) { if (s.controllable && s.id.isNotBlank()) session.control(s.id, "toggle") }
            }
            if (p != null) {
                DacOwnerBox(state = p.state) {
                    SheetRow(p, emphasized = true) { if (p.controllable && p.id.isNotBlank()) session.control(p.id, "toggle") }
                    if (volumes.containsKey(p.id)) {
                        VolumeRow(sourceId = p.id, value = volumes[p.id] ?: 0, session = session)
                    }
                }
            }
        }
    }
}

/**
 * The followed source's row + volume inside a subtle outline, with its output
 * state sitting on the top border (fieldset-legend style, the web `.dac-owner`).
 */
@Composable
private fun DacOwnerBox(state: String, content: @Composable ColumnScope.() -> Unit) {
    val line = LocalContentColor.current.copy(alpha = 0.28f)
    Box(Modifier.padding(top = Spacing.xs)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, line, RoundedCornerShape(12.dp))
                .padding(horizontal = Spacing.xs2, vertical = Spacing.xs3),
            content = content,
        )
        Text(
            text = state,
            style = MaterialTheme.typography.labelSmall,
            color = LocalContentColor.current.copy(alpha = 0.6f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = (-12).dp, y = (-7).dp)
                .background(MaterialTheme.colorScheme.inverseSurface)
                .padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun VolumeRow(sourceId: String, value: Int, session: PanelSession) {
    Row(Modifier.fillMaxWidth().padding(top = Spacing.xs3), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.AutoMirrored.Filled.VolumeUp,
            contentDescription = stringResource(R.string.volume_label),
            modifier = Modifier.size(18.dp),
        )
        // heard while dragging: the session sends one change at a time
        SlimSlider(
            value = value.toFloat(),
            max = 100f,
            onChange = { session.setVolume(sourceId, it.toInt()) },
            onDone = {},
            modifier = Modifier.weight(1f).padding(horizontal = Spacing.xs2),
        )
        Text("$value%", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun SheetRow(source: Source, emphasized: Boolean = false, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = Spacing.xs3), verticalAlignment = Alignment.CenterVertically) {
        Eq(on = source.playing)
        Column(Modifier.weight(1f).padding(start = Spacing.xs2)) {
            Text("${source.name} — ${source.state}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (source.detail.isNotBlank()) {
                Text(source.detail, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (source.controllable && source.id.isNotBlank()) {
            val icon = if (source.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow
            if (emphasized) {
                // The followed source gets a solid white square button, like the web app.
                FilledIconButton(
                    onClick = onToggle,
                    shape = RoundedCornerShape(12.dp),
                    colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.inverseOnSurface,
                        contentColor = MaterialTheme.colorScheme.inverseSurface,
                    ),
                ) { Icon(icon, contentDescription = null) }
            } else {
                IconButton(onClick = onToggle) { Icon(icon, contentDescription = null) }
            }
        }
    }
}

@Composable
private fun GlanceItem(icon: ImageVector, dot: Color, text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Box(
            Modifier.padding(horizontal = 5.dp).size(7.dp).clip(CircleShape).background(dot),
        )
        Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
