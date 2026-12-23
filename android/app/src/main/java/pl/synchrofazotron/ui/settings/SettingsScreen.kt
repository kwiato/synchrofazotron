package pl.synchrofazotron.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import android.os.SystemClock
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pl.synchrofazotron.BuildConfig
import pl.synchrofazotron.R
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.VolumeUp
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import pl.synchrofazotron.core.PanelSession
import pl.synchrofazotron.core.jellyfin.Jellyfin
import pl.synchrofazotron.core.Tone
import pl.synchrofazotron.core.prefs.DeviceStore
import pl.synchrofazotron.core.update.AppUpdater
import pl.synchrofazotron.ui.components.RingMark
import pl.synchrofazotron.ui.components.SegTabs
import pl.synchrofazotron.ui.components.StatusDanger
import pl.synchrofazotron.ui.components.StatusGood
import pl.synchrofazotron.ui.components.StatusWarn
import pl.synchrofazotron.ui.library.Libraries
import pl.synchrofazotron.ui.theme.Spacing
import pl.synchrofazotron.core.net.BtDevice
import pl.synchrofazotron.core.net.SourceGroup
import pl.synchrofazotron.core.net.TidalAccount
import pl.synchrofazotron.core.net.WifiNetwork
import pl.synchrofazotron.core.net.WifiSaved

@Composable
fun SettingsScreen(
    session: PanelSession,
    libraries: Libraries,
    section: String,
    onSection: (String) -> Unit,
    onOpenStudio: () -> Unit,
    onChangeDevice: () -> Unit,
) {
    val sections = listOf(
        "customize" to stringResource(R.string.nav_customize),
        "connections" to stringResource(R.string.nav_connections),
        "config" to stringResource(R.string.nav_config),
        "plugins" to stringResource(R.string.nav_plugins),
        "about" to stringResource(R.string.nav_about),
    )
    val pager = rememberPagerState(
        initialPage = sections.indexOfFirst { it.first == section }.coerceAtLeast(0),
        pageCount = { sections.size },
    )
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(pager.settledPage) { onSection(sections[pager.settledPage].first) }

    Column(Modifier.fillMaxSize()) {
        SegTabs(
            items = sections,
            active = sections[pager.targetPage].first,
            onChange = { id ->
                val idx = sections.indexOfFirst { it.first == id }
                if (idx >= 0) scope.launch { pager.animateScrollToPage(idx) }
            },
            modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.xs2),
        )
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.xs),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                when (page) {
                    0 -> {
                        AppearanceCard()
                        VizCard(session, onOpenStudio)
                        VolumeCard(session)
                        AudioCard(session)
                    }
                    1 -> {
                        WifiCard(session)
                        ConnectionCards(session)
                        OwnJellyfinCard(remember { Jellyfin.get(context) }, libraries, session.baseUrl, session::show)
                        TidalCard(session)
                    }
                    2 -> {
                        DeviceCard(session, onChangeDevice)
                        TailscaleCard(session)
                        UpdateCard(session)
                        AppUpdateCard()
                        NormalizeCard(session)
                    }
                    3 -> PluginsSection(session, libraries)
                    else -> {
                        val info by session.info.collectAsStateWithLifecycle()
                        AboutCard(info?.version.orEmpty())
                    }
                }
                Column(Modifier.padding(bottom = 24.dp)) {}
            }
        }
    }
}

@Composable
internal fun SectionCard(
    icon: ImageVector,
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(Spacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).padding(start = Spacing.xs2),
                )
                trailing?.invoke()
            }
            Column(Modifier.padding(top = Spacing.xs)) { content() }
        }
    }
}

/**
 * One card's data from the device. A failed refresh keeps the last good value
 * and raises [failed] — a card must not show "nothing saved" / "not installed"
 * when in truth the device did not answer.
 */
internal class Remote<T>(private val fetch: suspend () -> T?) {
    var value by mutableStateOf<T?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    suspend fun reload() {
        val r = fetch()
        if (r != null) value = r
        failed = r == null
    }
}

/** Loads on entry, again when the connection comes back, when [refreshKey]
 *  changes, and every [everyMs] while on screen (0 = no polling). */
@Composable
internal fun <T> rememberRemote(
    session: PanelSession,
    refreshKey: Any? = null,
    everyMs: Long = 0,
    fetch: suspend () -> T?,
): Remote<T> {
    val remote = remember(session) { Remote(fetch) }
    val reconnecting by session.reconnecting.collectAsStateWithLifecycle()
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(remote, reconnecting, refreshKey, everyMs) {
        if (everyMs <= 0) { remote.reload(); return@LaunchedEffect }
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { remote.reload(); delay(everyMs) }
        }
    }
    return remote
}

/** Card body while there is nothing to show: a spinner, or the error with a retry. */
@Composable
internal fun RemotePlaceholder(remote: Remote<*>) {
    val scope = rememberCoroutineScope()
    if (!remote.failed) {
        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.load_failed),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { scope.launch { remote.reload() } }) {
            Text(stringResource(R.string.retry))
        }
    }
}

@Composable
internal fun CardNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = Spacing.xs2),
    )
}

@Composable
internal fun WifiCard(session: PanelSession) {
    val scope = rememberCoroutineScope()
    val wifi = rememberRemote(session) { session.fetchWifi() }
    val info = wifi.value
    var ssid by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var scanned by remember { mutableStateOf<List<WifiNetwork>>(emptyList()) }
    var confirmNet by remember { mutableStateOf<WifiSaved?>(null) }
    var removeNet by remember { mutableStateOf<WifiSaved?>(null) }
    var switching by remember { mutableStateOf(false) }
    var lost by remember { mutableStateOf(false) }

    suspend fun reload() = wifi.reload()

    SectionCard(Icons.Filled.Wifi, stringResource(R.string.wifi_head)) {
        CardNote(stringResource(R.string.note_wifi))
        if (info == null) { RemotePlaceholder(wifi); return@SectionCard }
        val cur = info.current
        Text(
            text = if (cur != null && cur.ssid.isNotBlank())
                stringResource(R.string.wifi_current, cur.ssid)
            else stringResource(R.string.wifi_not_connected),
            style = MaterialTheme.typography.bodyMedium,
        )
        val facts = listOfNotNull(
            cur?.ip?.ifBlank { null },
            cur?.signal?.let { "$it dBm" },
            info.tailscaleIp.ifBlank { null }?.let { "Tailscale $it" },
            info.hostname.ifBlank { null },
        )
        if (facts.isNotEmpty()) {
            Text(
                facts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Text(
            text = stringResource(R.string.wifi_saved),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
        )
        val saved = info.saved
        if (saved.isEmpty()) {
            Text(stringResource(R.string.wifi_no_saved), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            saved.forEach { net ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val isCurrent = cur?.ssid == net.ssid
                    // Tapping a non-current network asks "connect to X?" — the
                    // primary tint marks the name as tappable.
                    Text(
                        text = net.ssid,
                        color = if (isCurrent) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .weight(1f)
                            .let {
                                if (isCurrent || switching) it
                                else it.clickable { confirmNet = net }
                            },
                    )
                    if (!isCurrent) {
                        TextButton(
                            enabled = !busy && !switching,
                            onClick = { removeNet = net },
                        ) { Text(stringResource(R.string.wifi_remove)) }
                    }
                }
            }
        }
        if (switching) {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(end = 8.dp).size(16.dp))
                Text(stringResource(R.string.wifi_switching), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (lost) {
            Text(
                text = stringResource(R.string.wifi_switch_lost),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        Text(
            text = stringResource(R.string.wifi_add),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
        )
        OutlinedTextField(
            value = ssid, onValueChange = { ssid = it }, singleLine = true,
            label = { Text(stringResource(R.string.wifi_ssid)) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = key, onValueChange = { key = it }, singleLine = true,
            label = { Text(stringResource(R.string.wifi_key)) },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy && ssid.isNotBlank(),
                onClick = {
                    scope.launch {
                        busy = true
                        // keep what was typed unless the device accepted it —
                        // a failed save must not eat the password
                        if (session.addWifi(ssid.trim(), key)?.ok == true) { ssid = ""; key = "" }
                        reload()
                        busy = false
                    }
                },
            ) { Text(stringResource(R.string.wifi_save)) }
            OutlinedButton(
                enabled = !scanning,
                onClick = {
                    scope.launch {
                        scanning = true
                        scanned = session.scanWifi()?.networks.orEmpty()
                        scanning = false
                    }
                },
            ) {
                if (scanning) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(end = 8.dp).size(16.dp))
                    Text(stringResource(R.string.wifi_scanning))
                } else {
                    Icon(Icons.Filled.Search, null, Modifier.padding(end = 8.dp).size(18.dp))
                    Text(stringResource(R.string.wifi_scan))
                }
            }
        }
        scanned.forEach { net ->
            TextButton(onClick = { ssid = net.ssid }, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth()) {
                    Text(net.ssid, Modifier.weight(1f))
                    Text("${net.signal} dBm", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    removeNet?.let { net ->
        ConfirmDialog(
            title = stringResource(R.string.wifi_remove_title),
            text = stringResource(R.string.wifi_remove_body, net.ssid),
            confirm = stringResource(R.string.wifi_remove),
            onConfirm = {
                removeNet = null
                scope.launch { busy = true; session.removeWifi(net.slot); reload(); busy = false }
            },
            onDismiss = { removeNet = null },
        )
    }
    confirmNet?.let { net ->
        AlertDialog(
            onDismissRequest = { confirmNet = null },
            title = { Text(stringResource(R.string.wifi_switch_title)) },
            text = { Text(stringResource(R.string.wifi_switch_body, net.ssid)) },
            confirmButton = {
                TextButton(onClick = {
                    val slot = net.slot
                    confirmNet = null
                    scope.launch {
                        switching = true
                        lost = false
                        // null = no answer: the device most likely switched
                        // networks and left ours — say so instead of erroring
                        lost = session.switchWifi(slot) == null
                        reload()
                        switching = false
                    }
                }) { Text(stringResource(R.string.wifi_switch_btn)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmNet = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
internal fun BluetoothCard(session: PanelSession, group: SourceGroup?, onToggle: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val status by session.status.collectAsStateWithLifecycle()
    // The list follows the device: reloaded when a device connects or drops,
    // and every 3 s while pairing is open, so a phone that has just paired
    // shows up without leaving the screen.
    val pairing = (status?.pairSecondsLeft ?: 0) > 0
    val remote = rememberRemote(session, refreshKey = status?.connected?.map { it.mac }) { session.fetchBt() }
    val bt = remote.value
    var busyMac by remember { mutableStateOf<String?>(null) }
    var forget by remember { mutableStateOf<BtDevice?>(null) }

    suspend fun reload() = remote.reload()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(remote, pairing, lifecycleOwner) {
        if (!pairing) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { delay(3_000); reload() }
        }
    }
    // the window has just closed: one more look at the final state
    LaunchedEffect(remote, pairing) { if (!pairing && remote.value != null) reload() }

    SectionCard(
        Icons.Filled.Bluetooth, stringResource(R.string.bt_head),
        trailing = { SourceSwitch(group, onToggle) },
    ) {
        CardNote(stringResource(R.string.note_bt))
        val secs = status?.pairSecondsLeft ?: 0
        Button(
            onClick = { scope.launch { session.pair() } },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Filled.Bluetooth, null, Modifier.padding(end = 8.dp).size(18.dp))
            Text(stringResource(R.string.bt_pair))
        }
        if (secs > 0) {
            Text(
                text = stringResource(R.string.bt_pairing_active, secs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        val paired = bt?.paired.orEmpty()
        if (bt == null) {
            Column(Modifier.padding(top = 12.dp)) { RemotePlaceholder(remote) }
        } else if (paired.isEmpty()) {
            Text(
                stringResource(R.string.bt_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
        } else {
            paired.forEachIndexed { i, d ->
                if (i > 0) HorizontalDivider(Modifier.padding(vertical = 4.dp))
                BtRow(
                    device = d,
                    busy = busyMac == d.mac,
                    onConnect = { scope.launch { busyMac = d.mac; session.btConnect(d.mac); reload(); busyMac = null } },
                    onDisconnect = { scope.launch { busyMac = d.mac; session.btDisconnect(d.mac); reload(); busyMac = null } },
                    onForget = { forget = d },
                )
            }
        }
        bt?.reconnect?.let { ReconnectSettings(session, it) }
        SourceState(group)
    }
    forget?.let { d ->
        ConfirmDialog(
            title = stringResource(R.string.bt_forget_title),
            text = stringResource(R.string.bt_forget_body, d.name.ifBlank { d.mac }),
            confirm = stringResource(R.string.bt_forget),
            onConfirm = {
                forget = null
                scope.launch { busyMac = d.mac; session.btForget(d.mac); reload(); busyMac = null }
            },
            onDismiss = { forget = null },
        )
    }
}

@Composable
private fun BtRow(
    device: BtDevice,
    busy: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onForget: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(device.name.ifBlank { device.mac }, style = MaterialTheme.typography.bodyLarge)
            if (device.connected) {
                Text(stringResource(R.string.bt_connected), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary)
            }
        }
        if (busy) {
            CircularProgressIndicator(strokeWidth = 2.dp)
        } else if (device.connected) {
            TextButton(onClick = onDisconnect) { Text(stringResource(R.string.bt_disconnect)) }
        } else {
            TextButton(onClick = onForget) { Text(stringResource(R.string.bt_forget)) }
            Button(onClick = onConnect) { Text(stringResource(R.string.bt_connect)) }
        }
    }
}

internal fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

@Composable
private fun TidalCard(session: PanelSession) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val remote = rememberRemote(session) { session.tidal() }
    var busy by remember { mutableStateOf(false) }
    var authCode by remember { mutableStateOf<String?>(null) }
    var authLink by remember { mutableStateOf<String?>(null) }
    var awaiting by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf<TidalAccount?>(null) }

    suspend fun reload() = remote.reload()

    SectionCard(Icons.Filled.LibraryMusic, stringResource(R.string.tidal_head)) {
        CardNote(stringResource(R.string.note_tidal))
        val t = remote.value
        if (t == null) { RemotePlaceholder(remote); return@SectionCard }
        val enabled = t.pluginState == "enabled" || t.available

        if (!enabled) {
            if (t.installing) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp).padding(end = 8.dp))
                    Text(stringResource(R.string.tidal_installing))
                }
                LaunchedEffect(Unit) {
                    while (true) { delay(4_000); reload(); if (remote.value?.pluginState == "enabled") break }
                }
            } else {
                Button(
                    enabled = !busy,
                    onClick = { scope.launch { busy = true; session.tidalInstall(); reload(); busy = false } },
                ) { Text(stringResource(R.string.tidal_install)) }
            }
            if (t.installError.isNotBlank()) {
                Text(stringResource(R.string.tidal_install_error),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp))
            }
            return@SectionCard
        }

        if (t.accounts.isEmpty()) {
            Text(stringResource(R.string.tidal_no_accounts),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            t.accounts.forEach { a ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(a.name.ifBlank { a.id }, Modifier.weight(1f))
                    TextButton(onClick = { forget = a }) {
                        Text(stringResource(R.string.tidal_forget))
                    }
                }
            }
        }

        if (authCode != null) {
            Text(stringResource(R.string.tidal_code, authCode!!),
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            OutlinedButton(onClick = { authLink?.let { openUrl(context, it) } }, modifier = Modifier.padding(top = 4.dp)) {
                Text(stringResource(R.string.tidal_open_link))
            }
            if (awaiting) {
                Text(stringResource(R.string.tidal_await),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp))
            }
        } else {
            Button(
                enabled = !busy,
                modifier = Modifier.padding(top = 8.dp),
                onClick = {
                    scope.launch {
                        busy = true
                        val start = session.tidalAuthStart()
                        busy = false
                        if (start != null && start.ok && start.code.isNotBlank()) {
                            authCode = start.code
                            authLink = start.link
                            if (start.link.isNotBlank()) openUrl(context, start.link)
                            awaiting = true
                            val code = start.code
                            repeat(100) {
                                delay(3_000)
                                if (session.tidalAuthStatus(code)?.done == true) {
                                    awaiting = false; authCode = null; authLink = null
                                    val before = t.accounts.size
                                    reload()
                                    // "done" also means the code has expired
                                    if ((remote.value?.accounts?.size ?: 0) <= before) {
                                        session.postNotice(R.string.tidal_expired, Tone.Warn)
                                    }
                                    return@launch
                                }
                            }
                            awaiting = false; authCode = null; authLink = null
                            session.postNotice(R.string.tidal_expired, Tone.Warn)
                        } else session.postNotice(R.string.load_failed, Tone.Danger)
                    }
                },
            ) { Text(stringResource(R.string.tidal_connect)) }
        }

        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.tidal_show), Modifier.weight(1f))
            Switch(checked = t.show, onCheckedChange = { on -> scope.launch { session.tidalShow(on); reload() } })
        }
    }
    forget?.let { a ->
        ConfirmDialog(
            title = stringResource(R.string.tidal_forget_title),
            text = stringResource(R.string.tidal_forget_body),
            confirm = stringResource(R.string.tidal_disconnect),
            onConfirm = { forget = null; scope.launch { session.tidalForget(a.id); reload() } },
            onDismiss = { forget = null },
        )
    }
}

@Composable
private fun AudioCard(session: PanelSession) {
    val scope = rememberCoroutineScope()
    val remote = rememberRemote(session) { session.fetchAudio() }
    var busy by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var switchTo by remember { mutableStateOf<String?>(null) }
    var confirmReboot by remember { mutableStateOf(false) }

    SectionCard(Icons.Filled.Speaker, stringResource(R.string.audio_head)) {
        CardNote(stringResource(R.string.note_audio))
        val audio = remote.value
        if (audio == null) { RemotePlaceholder(remote); return@SectionCard }
        val out = audio.output
        val noDisplay = !audio.hdmiConnected
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutputButton(
                stringResource(R.string.audio_dac), out == "dac", busy,
                dot = if (audio.cards["dac"] == true) StatusGood else StatusDanger,
            ) { if (out != "dac") switchTo = "dac" }
            OutputButton(
                stringResource(R.string.audio_hdmi), out == "hdmi", busy,
                // the card exists without a monitor too, but plays into nothing
                dot = when {
                    audio.cards["hdmi"] != true -> StatusDanger
                    noDisplay -> StatusWarn
                    else -> StatusGood
                },
            ) { if (out != "hdmi") switchTo = "hdmi" }
        }
        if (out == "hdmi" && noDisplay) CardHint(stringResource(R.string.audio_hdmi_nodisplay))
        if (audio.rebootRequired) {
            CardHint(stringResource(R.string.audio_reboot_required), MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { confirmReboot = true }, modifier = Modifier.padding(top = 4.dp)) {
                Text(stringResource(R.string.device_reboot))
            }
        }
        OutlinedButton(
            enabled = !testing,
            onClick = { scope.launch { testing = true; session.testAudio(); testing = false } },
            modifier = Modifier.padding(top = 8.dp),
        ) {
            Icon(Icons.Filled.NotificationsActive, null, Modifier.padding(end = 8.dp).size(18.dp))
            Text(stringResource(if (testing) R.string.audio_testing else R.string.audio_test))
        }
    }
    switchTo?.let { target ->
        ConfirmDialog(
            title = stringResource(R.string.audio_switch_title),
            text = stringResource(R.string.audio_switch_body),
            onConfirm = {
                switchTo = null
                scope.launch { busy = true; session.setAudio(target); remote.reload(); busy = false }
            },
            onDismiss = { switchTo = null },
        )
    }
    if (confirmReboot) RebootDialog(session) { confirmReboot = false }
}

@Composable
private fun OutputButton(
    label: String,
    selected: Boolean,
    busy: Boolean,
    dot: Color? = null,
    onClick: () -> Unit,
) {
    val content: @Composable RowScope.() -> Unit = {
        if (dot != null) Box(Modifier.padding(end = 8.dp).size(8.dp).background(dot, CircleShape))
        Text(label)
    }
    if (selected) Button(onClick = onClick, enabled = !busy, content = content)
    else OutlinedButton(onClick = onClick, enabled = !busy, content = content)
}

/** Small print under a control. */
@Composable
internal fun CardHint(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun RebootDialog(session: PanelSession, onClose: () -> Unit) = ConfirmDialog(
    title = stringResource(R.string.device_reboot_title),
    text = stringResource(R.string.device_reboot_confirm),
    confirm = stringResource(R.string.device_reboot_btn),
    onConfirm = { onClose(); session.reboot() },
    onDismiss = onClose,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppearanceCard() {
    val context = LocalContext.current
    val store = remember { DeviceStore(context) }
    val scope = rememberCoroutineScope()
    val theme by store.theme.collectAsStateWithLifecycle(initialValue = "system")

    val themes = listOf(
        "system" to stringResource(R.string.theme_system),
        "mono-light" to stringResource(R.string.theme_mono_light),
        "mono-dark" to stringResource(R.string.theme_mono_dark),
        "neon" to stringResource(R.string.theme_neon),
    )
    val langs = listOf(
        "system" to stringResource(R.string.lang_system),
        "pl" to stringResource(R.string.lang_pl),
        "en" to stringResource(R.string.lang_en),
    )
    var lang by remember {
        mutableStateOf(AppCompatDelegate.getApplicationLocales().toLanguageTags().ifBlank { "system" }.take(2))
    }

    SectionCard(Icons.Filled.Palette, stringResource(R.string.appearance_head)) {
        Text(stringResource(R.string.theme_label), style = MaterialTheme.typography.labelLarge)
        FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            themes.forEach { (id, label) ->
                FilterChip(selected = theme == id, onClick = { scope.launch { store.setTheme(id) } },
                    label = { Text(label) })
            }
        }
        Text(stringResource(R.string.language_label), style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(top = 12.dp))
        FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            langs.forEach { (tag, label) ->
                FilterChip(
                    selected = lang == tag,
                    onClick = {
                        lang = tag
                        AppCompatDelegate.setApplicationLocales(
                            LocaleListCompat.forLanguageTags(if (tag == "system") "" else tag),
                        )
                    },
                    label = { Text(label) },
                )
            }
        }
    }
}

@Composable
private fun VolumeCard(session: PanelSession) {
    val volumes by session.volumes.collectAsStateWithLifecycle()
    SectionCard(Icons.Filled.VolumeUp, stringResource(R.string.volume_label)) {
        CardNote(stringResource(R.string.note_volume))
        val order = listOf("lms" to "LMS", "airplay" to "AirPlay", "bt" to "Bluetooth")
        val shown = order.filter { volumes.containsKey(it.first) }
        if (shown.isEmpty()) {
            Text(stringResource(R.string.now_nothing), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            shown.forEach { (id, label) ->
                VolumeRow(label, volumes[id] ?: 0) { session.setVolume(id, it) }
            }
        }
    }
}

@Composable
private fun VolumeRow(label: String, value: Int, onSet: (Int) -> Unit) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            // heard while dragging: the session sends one change at a time
            androidx.compose.material3.Slider(
                value = value.toFloat(),
                onValueChange = { onSet(it.toInt()) },
                valueRange = 0f..100f,
                modifier = Modifier.weight(1f),
            )
            Text("$value%", style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(start = 8.dp))
        }
    }
}

private val CREDITS = listOf(
    "cava" to "https://github.com/karlstav/cava",
    "glslViewer" to "https://github.com/patriciogonzalezvivo/glslViewer",
    "Lyrion Music Server" to "https://github.com/LMS-Community/slimserver",
    "Material Skin" to "https://github.com/CDrummond/lms-material",
    "squeezelite" to "https://github.com/ralph-irving/squeezelite",
    "Shairport Sync" to "https://github.com/mikebrady/shairport-sync",
    "BlueALSA" to "https://github.com/arkq/bluez-alsa",
    "bluez-tools" to "https://github.com/khvzak/bluez-tools",
    "DietPi" to "https://github.com/MichaIng/DietPi",
    "Tailscale" to "https://github.com/tailscale/tailscale",
    "NumPy" to "https://github.com/numpy/numpy",
    "Slimshader" to "https://github.com/ErikOostveen/Slimshader",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AboutCard(deviceVersion: String?) {
    val context = LocalContext.current
    SectionCard(Icons.Filled.Info, "Synchrofazotron") {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            RingMark(size = 72.dp, modifier = Modifier.padding(vertical = 8.dp))
        }
        Text(
            if (deviceVersion == null) {
                stringResource(R.string.about_app_version, BuildConfig.VERSION_NAME, AppUpdater.currentSha)
            } else {
                stringResource(R.string.about_versions, deviceVersion.ifBlank { "?" },
                    BuildConfig.VERSION_NAME, AppUpdater.currentSha)
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(
            onClick = { openUrl(context, "https://github.com/kwiato/synchrofazotron") },
            modifier = Modifier.padding(top = 8.dp),
        ) { Text("github.com/kwiato/synchrofazotron") }
        Text(
            stringResource(R.string.about_credits),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(top = 16.dp),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CREDITS.forEach { (name, url) ->
                AssistChip(onClick = { openUrl(context, url) }, label = { Text(name) })
            }
        }
    }
}

// Device: broadcast name with a pencil opening the rename dialog, then ping
// (simplest liveness probe, /healthz + latency) next to reboot.
@Composable
private fun DeviceCard(session: PanelSession, onChangeDevice: () -> Unit) {
    val scope = rememberCoroutineScope()
    val status by session.status.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf(false) }
    var confirmReboot by remember { mutableStateOf(false) }
    var pinging by remember { mutableStateOf(false) }
    var ping by remember { mutableStateOf<Pair<Boolean, Long>?>(null) }

    SectionCard(Icons.Filled.Tune, stringResource(R.string.device_head)) {
        CardNote(stringResource(R.string.note_device))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = status?.deviceName.orEmpty().ifBlank { "…" },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { renaming = true }) {
                Icon(Icons.Filled.Edit, stringResource(R.string.device_rename))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                enabled = !pinging,
                onClick = {
                    scope.launch {
                        pinging = true
                        val t0 = SystemClock.elapsedRealtime()
                        val ok = session.ping() == true
                        ping = ok to (SystemClock.elapsedRealtime() - t0)
                        pinging = false
                    }
                },
            ) {
                if (pinging) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(end = 8.dp).size(16.dp))
                }
                Text(stringResource(R.string.ping))
            }
            OutlinedButton(onClick = { confirmReboot = true }) {
                Icon(Icons.Filled.RestartAlt, null, Modifier.padding(end = 8.dp).size(18.dp))
                Text(stringResource(R.string.device_reboot))
            }
        }
        ping?.let { (ok, ms) ->
            Text(
                text = if (ok) stringResource(R.string.ping_ok, ms)
                       else stringResource(R.string.ping_fail),
                style = MaterialTheme.typography.bodySmall,
                color = if (ok) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        TextButton(onClick = onChangeDevice, modifier = Modifier.padding(top = 4.dp)) {
            Text(stringResource(R.string.now_change_device))
        }
    }

    if (renaming) {
        var newName by remember { mutableStateOf(status?.deviceName.orEmpty()) }
        var busy by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!busy) renaming = false },
            title = { Text(stringResource(R.string.device_rename)) },
            text = {
                Column {
                    CardNote(stringResource(R.string.note_device))
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it.take(32) },
                        singleLine = true,
                        enabled = !busy,
                        label = { Text(stringResource(R.string.device_name_label)) },
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && newName.isNotBlank(),
                    onClick = {
                        scope.launch {
                            busy = true
                            session.setName(newName.trim())   // result lands in the Droplet
                            busy = false
                            renaming = false
                        }
                    },
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { renaming = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (confirmReboot) RebootDialog(session) { confirmReboot = false }
}

@Composable
private fun TailscaleCard(session: PanelSession) {
    val scope = rememberCoroutineScope()
    val remote = rememberRemote(session) { session.fetchTailscale() }
    val ts = remote.value
    var busy by remember { mutableStateOf(false) }
    var confirmOff by remember { mutableStateOf(false) }
    fun set(on: Boolean) {
        scope.launch { busy = true; session.setTailscale(on); remote.reload(); busy = false }
    }

    SectionCard(Icons.Filled.Link, stringResource(R.string.tailscale_head)) {
        CardNote(stringResource(R.string.note_tailscale))
        if (ts == null) { RemotePlaceholder(remote); return@SectionCard }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val ip = ts.ip
                if (ip.isNotBlank()) {
                    Text(stringResource(R.string.tailscale_ip, ip), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Switch(
                checked = ts.active,
                enabled = !busy && ts.installed,
                onCheckedChange = { on -> if (on) set(true) else confirmOff = true },
            )
        }
        if (!ts.installed) CardHint(stringResource(R.string.source_not_installed))
    }
    if (confirmOff) {
        ConfirmDialog(
            title = stringResource(R.string.tailscale_off_title),
            text = stringResource(R.string.tailscale_off_body),
            confirm = stringResource(R.string.source_off_btn),
            onConfirm = { confirmOff = false; set(false) },
            onDismiss = { confirmOff = false },
        )
    }
}

@Composable
private fun UpdateCard(session: PanelSession) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var confirmUpdate by remember { mutableStateOf(false) }
    val work by session.work.collectAsStateWithLifecycle()
    val running = work != null

    SectionCard(Icons.Filled.SystemUpdate, stringResource(R.string.update_head)) {
        CardNote(stringResource(R.string.note_update))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                enabled = !checking,
                onClick = {
                    scope.launch {
                        checking = true
                        val c = session.updateCheck()
                        result = when {
                            c == null || !c.ok -> "fail"
                            c.updateAvailable -> "avail"
                            else -> "current"
                        }
                        checking = false
                    }
                },
            ) {
                if (checking) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(end = 8.dp).size(16.dp))
                }
                Text(stringResource(R.string.update_check))
            }
            Button(onClick = { confirmUpdate = true }, enabled = !running) {
                Icon(Icons.Filled.Download, null, Modifier.padding(end = 8.dp).size(18.dp))
                Text(stringResource(R.string.update_run))
            }
        }
        val msg = when (result) {
            "avail" -> stringResource(R.string.update_available)
            "current" -> stringResource(R.string.update_current)
            "fail" -> stringResource(R.string.update_checkfail)
            else -> null
        }
        // the run itself reports in the Droplet, on every screen
        if (msg != null && !running) {
            Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        }
    }

    if (confirmUpdate) {
        ConfirmDialog(
            title = stringResource(R.string.update_title),
            text = stringResource(R.string.update_confirm),
            confirm = stringResource(R.string.update_run),
            onConfirm = { confirmUpdate = false; result = null; session.runUpdate() },
            onDismiss = { confirmUpdate = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VizCard(session: PanelSession, onOpenStudio: () -> Unit) {
    val scope = rememberCoroutineScope()
    val remote = rememberRemote(session) { session.fetchViz() }
    suspend fun reload() = remote.reload()

    SectionCard(Icons.Filled.GraphicEq, stringResource(R.string.viz_head)) {
        val v = remote.value
        if (v == null) { RemotePlaceholder(remote); return@SectionCard }
        if (!v.installed) {
            Text(
                stringResource(R.string.viz_not_installed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@SectionCard
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.viz_enable), Modifier.weight(1f))
            Switch(
                // `enabled` is what the toggle flips on the device; `active`
                // (service running) is off whenever HDMI is unplugged
                checked = v.enabled,
                onCheckedChange = { scope.launch { session.vizToggle(); reload() } },
            )
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutputButton(stringResource(R.string.viz_engine_cava), v.engine == "cava", false) {
                scope.launch { session.vizEngine("cava"); reload() }
            }
            OutputButton(stringResource(R.string.viz_engine_glsl), v.engine == "glsl", !v.glslAvailable) {
                scope.launch { session.vizEngine("glsl", v.shader.ifBlank { v.shaders.firstOrNull()?.id ?: "" }); reload() }
            }
        }
        if (!v.hdmiConnected) CardHint(stringResource(R.string.viz_hdmi_off_sub))
        if (v.engine == "glsl" && v.glslError.isNotBlank()) CardHint(v.glslError, MaterialTheme.colorScheme.error)
        if (v.engine == "cava") {
            ChipRow(stringResource(R.string.viz_preset), v.presets.map { it.id to it.label }, v.preset) {
                scope.launch { session.vizPreset(it); reload() }
            }
        } else {
            ChipRow(stringResource(R.string.viz_shader), v.shaders.map { it.id to it.label }, v.shader) {
                scope.launch { session.vizEngine("glsl", it); reload() }
            }
        }
        if (v.scales.isNotEmpty()) {
            ChipRow(stringResource(R.string.viz_scale), v.scales.map { it to it }, v.scale) {
                scope.launch { session.vizScale(it); reload() }
            }
        }
        OutlinedButton(onClick = onOpenStudio, modifier = Modifier.padding(top = 8.dp)) {
            Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
            Text(stringResource(R.string.viz_studio))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipRow(label: String, options: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit) {
    Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (id, lbl) ->
            FilterChip(selected = id == selected, onClick = { onPick(id) }, label = { Text(lbl) })
        }
    }
}

@Composable
internal fun AppUpdateCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) } // avail|current|fail|perm
    var progress by remember { mutableStateOf<Int?>(null) }

    SectionCard(Icons.Filled.Android, stringResource(R.string.app_head)) {
        CardNote(stringResource(R.string.note_app))
        Text(
            stringResource(R.string.app_version, AppUpdater.currentSha),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                enabled = !checking && progress == null,
                onClick = {
                    scope.launch {
                        checking = true
                        status = when (AppUpdater.updateAvailable()) {
                            true -> "avail"; false -> "current"; null -> "fail"
                        }
                        checking = false
                    }
                },
            ) {
                if (checking) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(end = 8.dp).size(16.dp))
                }
                Text(stringResource(R.string.app_check))
            }
            if (status == "avail" || status == "perm") {
                Button(
                    enabled = progress == null,
                    onClick = {
                        scope.launch {
                            if (!AppUpdater.canInstall(context)) {
                                AppUpdater.openInstallSettings(context)
                                status = "perm"
                                return@launch
                            }
                            progress = 0
                            val file = AppUpdater.download(context) { progress = it }
                            progress = null
                            if (file != null) AppUpdater.install(context, file) else status = "fail"
                        }
                    },
                ) {
                    Icon(Icons.Filled.Download, null, Modifier.padding(end = 8.dp).size(18.dp))
                    Text(stringResource(R.string.app_download_install))
                }
            }
        }
        val p = progress
        if (p != null) {
            Text(stringResource(R.string.app_downloading, p), style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp))
            LinearProgressIndicator(progress = { p / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        } else {
            val msg = when (status) {
                "avail" -> stringResource(R.string.app_update_available)
                "current" -> stringResource(R.string.app_up_to_date)
                "fail" -> stringResource(R.string.app_check_fail)
                "perm" -> stringResource(R.string.app_allow_install)
                else -> null
            }
            if (msg != null) Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
internal fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String = stringResource(R.string.common_confirm),
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
