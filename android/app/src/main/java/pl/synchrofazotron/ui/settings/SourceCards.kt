package pl.synchrofazotron.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Airplay
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import pl.synchrofazotron.R
import pl.synchrofazotron.core.PanelSession
import pl.synchrofazotron.core.net.BtReconnect
import pl.synchrofazotron.core.net.SourceGroup
import pl.synchrofazotron.core.net.VizNorm
import pl.synchrofazotron.ui.components.SegTabs
import pl.synchrofazotron.ui.components.StatusDanger
import pl.synchrofazotron.ui.components.StatusGood
import pl.synchrofazotron.ui.components.StatusNeutral
import java.net.URI
import kotlin.math.roundToInt

/** Bluetooth, AirPlay, LMS and Spotify: the sources that can be switched off. */
@Composable
internal fun ConnectionCards(session: PanelSession) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val remote = rememberRemote(session, everyMs = 10_000) { session.fetchSources() }
    val status by session.status.collectAsStateWithLifecycle()
    val info by session.info.collectAsStateWithLifecycle()
    var turnOff by remember { mutableStateOf<SourceGroup?>(null) }

    fun group(id: String) = remote.value?.sources?.firstOrNull { it.id == id }
    fun set(g: SourceGroup, on: Boolean) = scope.launch { session.toggleSource(g.id, on); remote.reload() }
    val toggle = { g: SourceGroup?, on: Boolean ->
        if (g != null) { if (on) set(g, true) else turnOff = g }
    }

    BluetoothCard(session, group("bluetooth")) { toggle(group("bluetooth"), it) }

    SourceCard(Icons.Filled.Airplay, "AirPlay", group("airplay"), toggle) {
        CardNote(stringResource(R.string.airplay_note, status?.deviceName.orEmpty()))
    }
    SourceCard(Icons.Filled.LibraryMusic, "Lyrion Music Server", group("lms"), toggle) {
        CardNote(stringResource(R.string.lms_note, info?.player.orEmpty()))
        val host = runCatching { URI(session.baseUrl).host }.getOrNull()
        val port = info?.lmsPort
        if (host != null && port != null) {
            OutlinedButton(onClick = { openUrl(context, "http://$host:$port/material") }) {
                Text(stringResource(R.string.lms_open))
            }
        }
    }
    // only devices that have it list it
    group("spotify")?.let { g ->
        SourceCard(Icons.Filled.MusicNote, "Spotify", g, toggle) {
            CardNote(stringResource(R.string.spotify_note, status?.deviceName.orEmpty()))
        }
    }

    turnOff?.let { g ->
        ConfirmDialog(
            title = stringResource(R.string.source_off_title, g.label),
            text = stringResource(R.string.source_off_body),
            confirm = stringResource(R.string.source_off_btn),
            onConfirm = { turnOff = null; set(g, false) },
            onDismiss = { turnOff = null },
        )
    }
}

@Composable
private fun SourceCard(
    icon: ImageVector,
    title: String,
    group: SourceGroup?,
    onToggle: (SourceGroup?, Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    SectionCard(icon, title, trailing = { SourceSwitch(group) { onToggle(group, it) } }) {
        content()
        SourceState(group)
    }
}

@Composable
internal fun SourceSwitch(group: SourceGroup?, onToggle: (Boolean) -> Unit) {
    Switch(
        checked = group?.enabled == true,
        enabled = group?.installed == true,
        onCheckedChange = onToggle,
    )
}

/** Which services stand behind the source and whether they run. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SourceState(group: SourceGroup?) {
    if (group == null) return
    if (!group.installed) { CardHint(stringResource(R.string.source_not_installed)); return }
    if (!group.enabled) CardHint(stringResource(R.string.source_disabled))
    FlowRow(
        Modifier.padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        group.services.forEach { s ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                val dot = if (s.active) StatusGood else if (group.enabled) StatusDanger else StatusNeutral
                Box(Modifier.size(7.dp).background(dot, CircleShape))
                Text(s.name, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 5.dp))
            }
        }
    }
}

/** Whether the device keeps calling paired phones, and how often. */
@Composable
internal fun ReconnectSettings(session: PanelSession, saved: BtReconnect) {
    val scope = rememberCoroutineScope()
    // seeded once: a background reload must not move a slider being dragged
    var enabled by remember { mutableStateOf(saved.enabled) }
    var interval by remember { mutableFloatStateOf(saved.interval.toFloat()) }
    fun save() = scope.launch { session.btReconnect(enabled, interval.roundToInt()) }

    SwitchRow(stringResource(R.string.bt_reconnect), stringResource(R.string.bt_reconnect_note), enabled) {
        enabled = it
        save()
    }
    if (enabled) {
        ValueSlider(
            stringResource(R.string.bt_reconnect_interval, interval.roundToInt()),
            interval, 10f..300f, step = 5f, onChange = { interval = it }, onDone = { save() },
        )
    }
}

@Composable
internal fun SwitchRow(title: String, note: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (note.isNotEmpty()) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = onChange)
    }
}

/** Slider that rounds to [step] and commits on release. */
@Composable
private fun ValueSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    onChange: (Float) -> Unit,
    onDone: () -> Unit,
) {
    Column(Modifier.padding(top = 8.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Slider(
            value = value,
            onValueChange = { onChange(((it / step).roundToInt() * step).coerceIn(range)) },
            onValueChangeFinished = onDone,
            valueRange = range,
        )
    }
}

/** How the visualizer evens out loud and quiet music (experimental on the web too). */
@Composable
internal fun NormalizeCard(session: PanelSession) {
    val scope = rememberCoroutineScope()
    val remote = rememberRemote(session) { session.fetchViz() }
    val viz = remote.value ?: return
    if (!viz.installed) return
    var norm by remember { mutableStateOf(viz.norm) }
    LaunchedEffect(viz.norm) { if (norm == null) norm = viz.norm }
    val n = norm ?: return                  // an older panel does not have it
    var engine by remember { mutableStateOf("cava") }
    // every save restarts the visualizer, hence only on release
    fun save(v: VizNorm) { norm = v; scope.launch { session.vizNormalize(v) } }

    SectionCard(Icons.Filled.GraphicEq, stringResource(R.string.norm_head)) {
        SwitchRow(stringResource(R.string.norm_custom), stringResource(R.string.norm_note), n.custom) {
            save(n.copy(custom = it))
        }
        if (!n.custom) return@SectionCard
        SegTabs(
            items = listOf(
                "cava" to stringResource(R.string.viz_engine_cava),
                "glsl" to stringResource(R.string.viz_engine_glsl),
            ),
            active = engine, onChange = { engine = it }, compact = true, modifier = Modifier.padding(top = 12.dp),
        )
        if (engine == "cava") {
            SwitchRow(stringResource(R.string.norm_autosens), "", n.cava.autosens) {
                save(n.copy(cava = n.cava.copy(autosens = it)))
            }
            if (!n.cava.autosens) {
                ValueSlider(
                    stringResource(R.string.norm_sensitivity, n.cava.sensitivity.roundToInt()),
                    n.cava.sensitivity.toFloat(), 10f..500f, 10f,
                    onChange = { norm = n.copy(cava = n.cava.copy(sensitivity = it.toDouble())) },
                    onDone = { norm?.let(::save) },
                )
            }
        } else {
            ValueSlider(
                stringResource(R.string.norm_boost, n.glsl.maxBoost.roundToInt()),
                n.glsl.maxBoost.toFloat(), 1f..100f, 1f,
                onChange = { norm = n.copy(glsl = n.glsl.copy(maxBoost = it.toDouble())) },
                onDone = { norm?.let(::save) },
            )
            ValueSlider(
                stringResource(R.string.norm_target, (n.glsl.target * 100).roundToInt()),
                n.glsl.target.toFloat(), 0.1f..1f, 0.05f,
                onChange = { norm = n.copy(glsl = n.glsl.copy(target = it.toDouble())) },
                onDone = { norm?.let(::save) },
            )
        }
    }
}
