package pl.synchrofazotron.ui.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DesktopAccessDisabled
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import pl.synchrofazotron.R
import pl.synchrofazotron.core.PanelSession
import pl.synchrofazotron.core.prefs.DeviceStore
import pl.synchrofazotron.ui.settings.RemotePlaceholder
import pl.synchrofazotron.ui.settings.rememberRemote
import pl.synchrofazotron.ui.components.Eq
import pl.synchrofazotron.ui.components.SegTabs
import pl.synchrofazotron.ui.components.primarySource
import pl.synchrofazotron.ui.components.srcSub
import pl.synchrofazotron.ui.library.EmptyState
import pl.synchrofazotron.ui.library.JELLYFIN
import pl.synchrofazotron.ui.library.JellyfinTab
import pl.synchrofazotron.ui.library.Libraries
import pl.synchrofazotron.ui.library.RadioTab
import pl.synchrofazotron.ui.library.TidalTab
import pl.synchrofazotron.ui.library.appLang
import pl.synchrofazotron.ui.theme.Spacing

/**
 * The main tabs. TIDAL, Jellyfin and the visualizer come and go with the device
 * (account connected, plugin installed, switched on). The last one used is
 * remembered; [home] > 0 = somebody asked for "Now playing".
 */
@Composable
fun PanelScreen(
    session: PanelSession,
    libraries: Libraries,
    home: Int,
    onHomeDone: () -> Unit,
    onOpenStudio: () -> Unit,
    onOpenPlugins: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { DeviceStore(context) }
    val status = session.status.collectAsStateWithLifecycle()
    // the status changes with every poll (the position moves), the tabs do not
    val ready by remember(session) { derivedStateOf { status.value != null } }
    val tidalTab by remember(session) { derivedStateOf { status.value?.tidalTab == true } }
    val vizTab by remember(session) { derivedStateOf { status.value?.vizTab != false } }
    val plugins by session.plugins.collectAsStateWithLifecycle()
    val jellyfin = plugins?.plugins?.firstOrNull { it.id == JELLYFIN && it.error.isEmpty() && it.ui.tab }

    val tabs = buildList {
        add("now" to stringResource(R.string.tab_now))
        add("radio" to stringResource(R.string.tab_radio))
        if (tidalTab) add("tidal" to stringResource(R.string.tidal_head))
        if (jellyfin != null) add(JELLYFIN to jellyfin.text(appLang(), "tab"))
        if (vizTab) add("viz" to stringResource(R.string.tab_viz))
    }
    val ids = tabs.map { it.first }
    val pager = rememberPagerState(pageCount = { tabs.size })
    val scope = rememberCoroutineScope()

    // Back to the last tab, once: it may need the status or the plugin list.
    var wanted by rememberSaveable { mutableStateOf<String?>("") }
    // taken here, not inside: the effect waits for the store, and by then the
    // live state may be newer than the list of tabs it was started with
    val complete = plugins != null && ready
    LaunchedEffect(ids, complete) {
        val w = wanted ?: return@LaunchedEffect
        val target = w.ifEmpty { store.panelTab.first() }
        wanted = target
        val i = ids.indexOf(target)
        if (i >= 0) pager.scrollToPage(i)
        if (i >= 0 || complete) wanted = null
    }
    val shown = ids.getOrNull(pager.settledPage)
    LaunchedEffect(shown, wanted) { if (wanted == null && shown != null) store.setPanelTab(shown) }
    LaunchedEffect(home) {
        if (home > 0) { wanted = null; pager.animateScrollToPage(0); onHomeDone() }
    }

    Column(Modifier.fillMaxSize()) {
        SegTabs(
            items = tabs,
            active = ids[pager.targetPage.coerceIn(ids.indices)],
            onChange = { id ->
                wanted = null
                scope.launch { pager.animateScrollToPage(ids.indexOf(id)) }
            },
            modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.xs2),
        )
        // keyed: a tab that appears in the middle does not move you to another
        HorizontalPager(state = pager, key = { ids[it] }, modifier = Modifier.weight(1f)) { page ->
            val active = pager.currentPage == page
            when (ids[page]) {
                "now" -> NowTab(session)
                "radio" -> RadioTab(libraries, active)
                "tidal" -> TidalTab(libraries, active)
                JELLYFIN -> jellyfin?.let { JellyfinTab(session, libraries, it, active, onOpenPlugins) }
                else -> VizTab(session, onOpenStudio)
            }
        }
    }
}

@Composable
private fun NowTab(session: PanelSession) {
    val status by session.status.collectAsStateWithLifecycle()
    val p = primarySource(status)
    val playing = p?.playing == true

    // Cover shows whenever LMS has a current track — playing OR paused/idle,
    // not only while playing (otherwise the square reads as an empty void).
    val hasTrack = p?.id == "lms" && p.detail.isNotBlank() && status?.lmsPlayerId?.isNotBlank() == true
    val artUrl = if (hasTrack) {
        session.coverUrl(status!!.lmsPlayerId, p!!.detail)
    } else null

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = Spacing.base),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if ((status?.playingCount ?: 0) >= 2) {
            Card(Modifier.fillMaxWidth().padding(bottom = Spacing.xs)) {
                Text(
                    stringResource(R.string.now_multi_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth(0.62f)
                .aspectRatio(1f)
                .clip(RoundedCornerShape(22.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(22.dp)),
            contentAlignment = Alignment.Center,
        ) {
            // Placeholder underneath: animated EQ while playing, a calm music
            // note when idle. Real art (when present) paints over it.
            if (playing) {
                Eq(on = true, modifier = Modifier.fillMaxWidth(0.28f))
            } else {
                Icon(
                    Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.fillMaxWidth(0.3f).aspectRatio(1f),
                )
            }
            if (artUrl != null) {
                AsyncImage(
                    model = artUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Text(
            text = p?.let { it.detail.ifBlank { it.name } } ?: stringResource(R.string.now_nothing),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = Spacing.sm),
        )
        if (p != null) {
            Text(
                text = srcSub(p),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = Spacing.xs3),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VizTab(session: PanelSession, onOpenStudio: () -> Unit) {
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
