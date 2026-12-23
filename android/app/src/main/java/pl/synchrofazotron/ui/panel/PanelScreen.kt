package pl.synchrofazotron.ui.panel

import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DesktopAccessDisabled
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import pl.synchrofazotron.R
import pl.synchrofazotron.core.PanelSession
import pl.synchrofazotron.core.play.Deck
import pl.synchrofazotron.core.play.primarySource
import pl.synchrofazotron.ui.components.COVER_FLOW_HEIGHT
import pl.synchrofazotron.ui.components.CoverFlow
import pl.synchrofazotron.ui.components.Eq
import pl.synchrofazotron.ui.components.GlanceRow
import pl.synchrofazotron.ui.components.LINE_RISE
import pl.synchrofazotron.ui.components.PlayButton
import pl.synchrofazotron.ui.components.SegTabs
import pl.synchrofazotron.ui.components.SheetRow
import pl.synchrofazotron.ui.components.VolumeRow
import pl.synchrofazotron.ui.components.rememberCoverFlow
import pl.synchrofazotron.ui.library.EmptyState
import pl.synchrofazotron.ui.settings.RemotePlaceholder
import pl.synchrofazotron.ui.settings.rememberRemote
import pl.synchrofazotron.ui.theme.Spacing

/**
 * The main tabs side by side; [ids] can change while the app runs. [tab] is the
 * one asked for: it may appear only later (the device has to answer first), and
 * when [complete] says it will not, the first one takes over.
 */
@Composable
fun TabPager(
    ids: List<String>,
    tab: String,
    complete: Boolean,
    onTab: (String) -> Unit,
    page: @Composable (id: String, active: Boolean) -> Unit,
) {
    val pager = rememberPagerState(
        initialPage = ids.indexOf(tab).coerceAtLeast(0),
        pageCount = { ids.size },
    )
    LaunchedEffect(tab, ids, complete) {
        val i = ids.indexOf(tab)
        if (i < 0) { if (complete) onTab(ids.first()) }
        else if (i != pager.currentPage) pager.animateScrollToPage(i)
    }
    // Only a swipe changes the tab from here; a page that moves because another
    // one appeared next to it must not.
    val dragged by pager.interactionSource.collectIsDraggedAsState()
    var swiped by remember { mutableStateOf(false) }
    LaunchedEffect(dragged) { if (dragged) swiped = true }
    LaunchedEffect(pager.isScrollInProgress) {
        if (!pager.isScrollInProgress && swiped) {
            swiped = false
            ids.getOrNull(pager.currentPage)?.let(onTab)
        }
    }
    // keyed: a tab that appears in the middle does not move you to another
    HorizontalPager(state = pager, key = { ids[it] }, modifier = Modifier.fillMaxSize()) { i ->
        page(ids[i], pager.currentPage == i)
    }
}

/**
 * "Now playing", the pulled-out player: [top] is its header (way back, where it
 * plays), [extra] the deck's own part under the controls (volume, other sources).
 */
@Composable
fun NowPlaying(deck: Deck, nothing: String, top: @Composable () -> Unit, extra: @Composable () -> Unit = {}) {
    val track by deck.track.collectAsStateWithLifecycle()
    val pending by deck.pending.collectAsStateWithLifecycle()
    val queue by deck.queue.collectAsStateWithLifecycle()
    val p = track
    val covers = queue?.takeIf { p != null && it.items.size > 1 && it[it.index] != null }
    val flow = rememberCoverFlow(covers)
    // looking through the covers: the text goes with the one in the middle
    val shown = covers?.let { it[flow.centre] ?: it[it.index] }
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize()) {
        top()
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // the cover gives way on a low screen, the controls do not
            val room = (maxHeight - 290.dp).coerceAtLeast(96.dp)
            val cover = minOf(maxWidth * 0.68f, room)
            val edge = maxWidth
            Column(
                modifier = Modifier.fillMaxSize()
                    // with nothing to scroll, a pull down belongs to the card
                    .verticalScroll(scroll, enabled = scroll.maxValue > 0)
                    .heightIn(min = maxHeight).padding(horizontal = Spacing.sm)
                        // the raised progress line reaches in here
                        .padding(bottom = if ((p?.duration ?: 0.0) > 0) LINE_RISE else 0.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (covers != null) {
                    CoverFlow(
                        flow, covers, minOf(edge * 0.52f, room / COVER_FLOW_HEIGHT),
                        onPlay = deck::go,
                        modifier = Modifier.requiredWidth(edge),      // past the padding
                    )
                } else Box(
                    modifier = Modifier
                        .size(cover)
                        .clip(RoundedCornerShape(22.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(22.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    // Placeholder underneath: animated EQ while playing, a calm music
                    // note when idle. Real art (when present) paints over it.
                    if (p?.playing == true) {
                        Eq(on = true, modifier = Modifier.fillMaxWidth(0.28f))
                    } else {
                        Icon(
                            Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.fillMaxWidth(0.3f).aspectRatio(1f),
                        )
                    }
                    if (p?.art != null) {
                        AsyncImage(
                            model = p.art,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Text(
                    text = shown?.title ?: p?.title ?: nothing,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    // one line with the covers: they must not move with the text
                    maxLines = if (covers != null) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = Spacing.sm),
                )
                if (covers != null || !p?.subtitle.isNullOrEmpty()) {
                    Text(
                        text = (if (shown != null) shown.subtitle else p?.subtitle).orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = if (covers != null) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = Spacing.xs3),
                    )
                }
                if (p != null) {
                    Row(
                        Modifier.padding(top = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    ) {
                        BigSkip(Icons.Filled.SkipPrevious, R.string.action_prev, p.controllable && p.canSkip, { flow.follow(); deck.previous() })
                        PlayButton(
                            p.playing, pending, enabled = p.controllable, onClick = deck::toggle, size = 72.dp,
                            container = MaterialTheme.colorScheme.onSurface, content = MaterialTheme.colorScheme.surface,
                        )
                        BigSkip(Icons.Filled.SkipNext, R.string.action_next, p.controllable && p.canSkip, { flow.follow(); deck.next() })
                    }
                }
                extra()
            }
        }
    }
}

@Composable
private fun BigSkip(icon: ImageVector, label: Int, enabled: Boolean, onClick: () -> Unit) {
    IconButton(enabled = enabled, onClick = onClick, modifier = Modifier.size(56.dp)) {
        Icon(icon, stringResource(label), Modifier.size(34.dp))
    }
}

/** A device's own part of "now playing": volume, and the other sources if any. */
@Composable
fun DeviceNowExtra(session: PanelSession) {
    val status by session.status.collectAsStateWithLifecycle()
    val volumes by session.volumes.collectAsStateWithLifecycle()
    val p = primarySource(status) ?: return
    Column(Modifier.fillMaxWidth().padding(top = Spacing.xs, start = Spacing.sm, end = Spacing.sm)) {
        volumes[p.id]?.let { VolumeRow(sourceId = p.id, value = it, session = session) }
        val others = status?.sources.orEmpty().filter { it.id != p.id }
        others.forEach { s ->
            SheetRow(s) { if (s.controllable && s.id.isNotBlank()) session.toggle(s) }
        }
        GlanceRow(status, Modifier.padding(top = Spacing.xs))
        if ((status?.playingCount ?: 0) >= 2) {
            Text(
                stringResource(R.string.now_multi_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VizTab(session: PanelSession, onOpenStudio: () -> Unit) {
    val scope = rememberCoroutineScope()
    val remote = rememberRemote(session) { session.fetchViz() }
    suspend fun reload() = remote.reload()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
    ) {
        val v = remote.value
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.tab_viz), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (v?.installed == true) {
                        // `enabled` is what the toggle flips on the device; `active`
                        // (service running) is off whenever HDMI is unplugged
                        Switch(checked = v.enabled, onCheckedChange = { scope.launch { session.vizToggle(); reload() } })
                    }
                }
                when {
                    v == null -> Column(Modifier.padding(top = 12.dp)) { RemotePlaceholder(remote) }
                    !v.installed -> Text(stringResource(R.string.viz_not_installed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp))
                    !v.hdmiConnected -> EmptyState(
                        Icons.Filled.DesktopAccessDisabled,
                        stringResource(R.string.viz_hdmi_off), stringResource(R.string.viz_hdmi_off_sub),
                    )
                    !v.enabled -> Text(stringResource(R.string.viz_off_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp))
                    else -> {
                        SegTabs(
                            items = listOf(
                                "cava" to stringResource(R.string.viz_engine_cava),
                                "glsl" to stringResource(R.string.viz_engine_glsl),
                            ),
                            active = v.engine,
                            onChange = { eng ->
                                scope.launch { session.vizEngine(eng, if (eng == "glsl") v.shader else ""); reload() }
                            },
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        if (v.engine == "glsl" && v.glslError.isNotBlank()) {
                            Text(v.glslError, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                        }
                        val items = if (v.engine == "glsl") v.shaders.map { it.id to it.label } else v.presets.map { it.id to it.label }
                        val current = if (v.engine == "glsl") v.shader else v.preset
                        FlowRow(
                            modifier = Modifier.padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items.forEach { (id, label) ->
                                FilterChip(
                                    selected = id == current,
                                    onClick = {
                                        scope.launch {
                                            if (v.engine == "glsl") session.vizEngine("glsl", id) else session.vizPreset(id)
                                            reload()
                                        }
                                    },
                                    label = { Text(label) },
                                )
                            }
                        }
                        OutlinedButton(onClick = onOpenStudio, modifier = Modifier.padding(top = 8.dp)) {
                            Text(stringResource(R.string.viz_studio))
                        }
                    }
                }
            }
        }
    }
}
