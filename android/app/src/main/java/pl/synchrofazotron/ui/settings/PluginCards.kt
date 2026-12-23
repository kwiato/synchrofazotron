package pl.synchrofazotron.ui.settings

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import pl.synchrofazotron.R
import pl.synchrofazotron.core.PanelSession
import pl.synchrofazotron.core.net.PluginCatalog
import pl.synchrofazotron.core.net.PluginInfo
import pl.synchrofazotron.core.net.flag
import pl.synchrofazotron.core.net.str
import pl.synchrofazotron.ui.components.StatusDanger
import pl.synchrofazotron.ui.components.StatusGood
import pl.synchrofazotron.ui.library.JELLYFIN
import pl.synchrofazotron.ui.library.Libraries
import pl.synchrofazotron.ui.library.appLang
import pl.synchrofazotron.ui.library.reply
import java.util.Date

private const val PC = "pc"
private const val KEYBOARD = "remote-keyboard"

/**
 * One card per installed plugin, then the card that installs and removes them.
 * A plugin's own UI is a web module, so the ones we know have a native card
 * here (with the plugin's own strings) and any other opens in the web panel.
 */
@Composable
internal fun PluginsSection(session: PanelSession, libraries: Libraries) {
    val state by session.plugins.collectAsStateWithLifecycle()
    LaunchedEffect(session) { session.loadPlugins() }
    val installed = state?.plugins.orEmpty()

    installed.forEach { p ->
        when {
            p.error.isNotEmpty() -> SectionCard(Icons.Filled.Extension, p.name.ifEmpty { p.id }) {
                CardNote(stringResource(R.string.plugins_broken))
                Text(p.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            p.id == JELLYFIN -> JellyfinCard(session, p, libraries)
            p.id == PC -> PcCard(session, p, hasKeyboard = installed.any { it.id == KEYBOARD && it.error.isEmpty() })
            p.id == KEYBOARD -> KeyboardCard(session, p)
            p.ui.settings || p.ui.tab -> OtherCard(session, p)
        }
    }
    ManageCard(session, installed, loaded = state != null, dev = state?.dev == true)
}

/** Talks to one plugin and shows its replies in the plugin's own words. */
private class PluginLink(val session: PanelSession, val plugin: PluginInfo, val lang: String) {
    fun t(key: String) = plugin.text(lang, key)
    suspend fun post(path: String, body: JsonObject = JsonObject(emptyMap()), quietOk: Boolean = false): JsonObject? {
        val r = session.pluginPost(plugin.id, path, body)
        if (quietOk && r?.flag("ok") == true) return r
        val (text, tone) = plugin.reply(lang, r)
        session.postNotice(text, tone)
        return r
    }
}

@Composable
private fun rememberLink(session: PanelSession, plugin: PluginInfo): PluginLink {
    val lang = appLang()
    return remember(session, plugin, lang) { PluginLink(session, plugin, lang) }
}

@Composable
private fun StatePill(text: String, good: Boolean) {
    Surface(
        color = (if (good) StatusGood else StatusDanger).copy(alpha = 0.22f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.large,
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

// --- Jellyfin -----------------------------------------------------------------

@Composable
private fun JellyfinCard(session: PanelSession, plugin: PluginInfo, libraries: Libraries) {
    val scope = rememberCoroutineScope()
    val link = rememberLink(session, plugin)
    val remote = rememberRemote(session) { session.pluginGet(JELLYFIN, "/state") }
    val st = remote.value
    var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var logout by remember { mutableStateOf(false) }
    LaunchedEffect(st) { if (server.isEmpty()) server = st?.str("server").orEmpty() }

    fun run(block: suspend () -> Unit) = scope.launch { busy = true; block(); remote.reload(); busy = false }
    fun login() {
        run {
            val r = link.post("/login", buildJsonObject {
                put("server", server.trim()); put("username", user.trim()); put("password", password)
            })
            if (r?.flag("ok") == true) {
                password = ""
                libraries.forgetJellyfin()              // another server, other albums
            }
        }
    }

    SectionCard(
        Icons.Filled.LibraryMusic, link.t("head"),
        trailing = st?.flag("reachable")?.let { up -> { StatePill(link.t(if (up) "online" else "offline"), up) } },
    ) {
        if (st == null) { RemotePlaceholder(remote); return@SectionCard }
        if (st.flag("configured") == true) {
            Text(link.t("signed_in") + " " + st.str("user"), style = MaterialTheme.typography.bodyMedium)
            CardNote(st.str("server_name").ifEmpty { st.str("server") })
            Text(link.t("quality"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
            listOf("original" to "q_original", "mp3" to "q_mp3").forEach { (id, key) ->
                Choice(link.t(key), selected = st.str("quality") == id, enabled = !busy) {
                    run { link.post("/config", buildJsonObject { put("quality", id) }) }
                }
            }
            CardHint(link.t("quality_hint"))
            // a plugin before 0.2 has no such switch
            st.flag("shared")?.let { shared ->
                SwitchRow(link.t("shared"), link.t("shared_hint"), checked = shared, enabled = !busy) { on ->
                    run { link.post("/config", buildJsonObject { put("shared", on) }); libraries.forgetJellyfin() }
                }
            }
            OutlinedButton(enabled = !busy, onClick = { logout = true }, modifier = Modifier.padding(top = 8.dp)) {
                Text(link.t("logout"))
            }
        } else {
            CardNote(link.t("note"))
            Field(server, link.t("server"), KeyboardType.Uri) { server = it }
            CardHint(link.t("server_hint"))
            Field(user, link.t("username")) { user = it }
            OutlinedTextField(
                value = password, onValueChange = { password = it }, singleLine = true,
                label = { Text(link.t("password")) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (server.isNotBlank() && user.isNotBlank()) login() }),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            CardHint(link.t("password_hint"))
            Button(
                enabled = !busy && server.isNotBlank() && user.isNotBlank(),
                onClick = ::login,
                modifier = Modifier.padding(top = 8.dp),
            ) { Text(link.t(if (busy) "logging_in" else "login")) }
        }
    }
    if (logout) {
        ConfirmDialog(
            title = link.t("head"),
            text = link.t("logout_confirm"),
            confirm = link.t("logout"),
            onConfirm = {
                logout = false
                run { link.post("/logout"); libraries.forgetJellyfin() }
            },
            onDismiss = { logout = false },
        )
    }
}

// --- PC: wake over the network, sleep and shut down as USB keyboard keys --------

@Composable
private fun PcCard(session: PanelSession, plugin: PluginInfo, hasKeyboard: Boolean) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val link = rememberLink(session, plugin)
    val remote = rememberRemote(session, everyMs = 5_000) { session.pluginGet(PC, "/state") }
    val keyboard = rememberRemote(session, refreshKey = hasKeyboard, everyMs = 5_000) {
        if (hasKeyboard) session.pluginGet(KEYBOARD, "/state") else JsonObject(emptyMap())
    }
    val st = remote.value
    var busy by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<String?>(null) }
    var edit by remember { mutableStateOf(false) }
    var mac by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    // the form follows the device until somebody opens it
    LaunchedEffect(st, edit) {
        if (st != null && !edit) { mac = st.str("mac"); host = st.str("host") }
    }
    fun run(block: suspend () -> Unit) = scope.launch { busy = true; block(); remote.reload(); busy = false }

    val kb = keyboard.value
    val kbStatus = kb?.str("status").orEmpty()
    val kbReady = hasKeyboard && kb?.flag("power") == true && (kbStatus == "ready" || kbStatus == "sandbox")
    val hint = when {
        !hasKeyboard -> link.t("power_needs_kb")
        kbStatus.isEmpty() || kbReady -> ""
        kb?.flag("power") != true -> link.t("no_power_dev")
        else -> link.t(kbStatus)
    }

    SectionCard(
        Icons.Filled.Computer, link.t("head"),
        trailing = st?.flag("online")?.let { up -> { StatePill(link.t(if (up) "online" else "offline"), up) } },
    ) {
        if (st == null) { RemotePlaceholder(remote); return@SectionCard }
        CardNote(link.t("note"))
        val hasMac = st.str("mac").isNotEmpty()
        Button(enabled = !busy && hasMac, onClick = { run { link.post("/wake") } }, modifier = Modifier.fillMaxWidth()) {
            Text(link.t("wake"))
        }
        if (!hasMac) CardHint(link.t("no_mac"))
        if (hasKeyboard) {
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("sleep", "poweroff").forEach { action ->
                    OutlinedButton(enabled = !busy && kbReady, onClick = { ask = action }, modifier = Modifier.weight(1f)) {
                        Text(link.t(action))
                    }
                }
            }
        }
        if (hint.isNotEmpty()) CardHint(hint)
        st.str("last_wake").toDoubleOrNull()?.takeIf { it > 0 }?.let {
            CardHint(link.t("last_wake") + ": " + DateFormat.getTimeFormat(context).format(Date((it * 1000).toLong())))
        }
        Fold(st.str("mac").ifEmpty { link.t("mac") }, edit, { edit = !edit }) {
            Field(mac, link.t("mac")) { mac = it }
            CardHint(link.t("mac_hint"))
            Field(host, link.t("host"), KeyboardType.Uri) { host = it }
            CardHint(link.t("host_hint"))
            Button(
                enabled = !busy,
                onClick = {
                    run {
                        val r = link.post("/config", buildJsonObject { put("mac", mac.trim()); put("host", host.trim()) })
                        if (r?.flag("ok") == true) edit = false
                    }
                },
                modifier = Modifier.padding(top = 8.dp),
            ) { Text(link.t("save")) }
        }
    }
    ask?.let { action ->
        ConfirmDialog(
            title = link.t("confirm_$action"),
            text = link.t("power_note"),
            confirm = link.t(action),
            onConfirm = {
                ask = null
                run {
                    // the key goes out through the other plugin, the words are ours
                    val r = session.pluginPost(KEYBOARD, "/power", buildJsonObject { put("action", action) })
                    val (text, tone) = plugin.reply(link.lang, r)
                    session.postNotice(text, tone)
                }
            },
            onDismiss = { ask = null },
        )
    }
}

// --- Remote keyboard ------------------------------------------------------------

@Composable
private fun KeyboardCard(session: PanelSession, plugin: PluginInfo) {
    val scope = rememberCoroutineScope()
    val link = rememberLink(session, plugin)
    val remote = rememberRemote(session, everyMs = 5_000) { session.pluginGet(KEYBOARD, "/state") }
    val st = remote.value
    val status = st?.str("status").orEmpty()
    val usable = st != null && status != "reboot" && status != "no_gadget"
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf(false) }

    fun send() {
        if (text.isEmpty() || busy) return
        scope.launch {
            busy = true
            val r = session.pluginPost(KEYBOARD, "/type", buildJsonObject { put("text", text) })
            val skipped = r?.str("skipped")?.toIntOrNull() ?: 0
            if (r?.flag("ok") == true) {
                text = ""
                if (skipped > 0) session.postNotice(link.t("skipped").replace("%s", "$skipped"), pl.synchrofazotron.core.Tone.Warn)
                else session.postNotice(link.t("typed"), pl.synchrofazotron.core.Tone.Good)
            } else {
                val (msg, tone) = plugin.reply(link.lang, r)
                session.postNotice(msg, tone)
            }
            busy = false
        }
    }
    fun key(name: String) {
        scope.launch { link.post("/key", buildJsonObject { put("key", name) }, quietOk = true) }
    }

    SectionCard(
        Icons.Filled.Keyboard, link.t("head"),
        trailing = if (status.isEmpty() || status == "sandbox") null else {
            { StatePill(link.t(status), status == "ready") }
        },
    ) {
        if (st == null) { RemotePlaceholder(remote); return@SectionCard }
        CardNote(link.t("note"))
        if (status != "ready" && status != "sandbox") {
            CardHint(link.t("hint_$status"), MaterialTheme.colorScheme.error)
        }
        OutlinedTextField(
            value = text, onValueChange = { text = it }, enabled = usable,
            placeholder = { Text(link.t("placeholder")) },
            singleLine = true,
            // what is typed here goes out letter by letter: no phone corrections
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Send,
            ),
            keyboardActions = KeyboardActions(onSend = { send() }),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(enabled = usable && !busy && text.isNotEmpty(), onClick = ::send, modifier = Modifier.weight(1f)) {
                Text(link.t(if (busy) "sending" else "send"))
            }
            KeyButton(Icons.AutoMirrored.Outlined.Backspace, link.t("backspace"), usable) { key("backspace") }
            KeyButton(Icons.AutoMirrored.Filled.KeyboardReturn, link.t("enter"), usable) { key("enter") }
        }
        TextButton(enabled = usable, onClick = { more = true }) { Text(link.t("more")) }
        Fold(link.t("settings"), edit, { edit = !edit }) {
            Text(link.t("layout"), style = MaterialTheme.typography.labelLarge)
            listOf("pl", "us").forEach { id ->
                Choice(link.t("layout_$id"), selected = st.str("layout") == id, enabled = !busy) {
                    scope.launch { link.post("/config", buildJsonObject { put("layout", id) }); remote.reload() }
                }
            }
            CardHint(link.t("layout_hint"))
        }
    }
    if (more) {
        AlertDialog(
            onDismissRequest = { more = false },
            title = { Text(link.t("more_head")) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CardNote(link.t("more_note"))
                    listOf(
                        listOf("esc" to link.t("esc"), "up" to "↑", "delete" to link.t("delete")),
                        listOf("left" to "←", "down" to "↓", "right" to "→"),
                    ).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { (id, label) ->
                                OutlinedButton(onClick = { key(id) }, modifier = Modifier.weight(1f)) { Text(label) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { more = false }) { Text(link.t("close")) } },
        )
    }
}

@Composable
private fun KeyButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(enabled = enabled, onClick = onClick) { Icon(icon, label) }
}

// --- any other plugin -------------------------------------------------------------

@Composable
private fun OtherCard(session: PanelSession, plugin: PluginInfo) {
    val context = LocalContext.current
    SectionCard(Icons.Filled.Extension, plugin.name.ifEmpty { plugin.id }) {
        plugin.about(appLang()).takeIf { it.isNotEmpty() }?.let { CardNote(it) }
        CardNote(stringResource(R.string.plugins_web_only))
        OutlinedButton(onClick = { openUrl(context, "${session.baseUrl}/#/settings") }) {
            Text(stringResource(R.string.plugins_open_web))
        }
    }
}

// --- install / remove ---------------------------------------------------------------

@Composable
private fun ManageCard(session: PanelSession, installed: List<PluginInfo>, loaded: Boolean, dev: Boolean) {
    val lang = appLang()
    val work by session.work.collectAsStateWithLifecycle()
    var picker by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<PluginInfo?>(null) }
    val free = work == null && !dev

    SectionCard(Icons.Filled.Extension, stringResource(R.string.plugins_head)) {
        CardNote(stringResource(R.string.plugins_note))
        if (loaded && installed.isEmpty()) CardNote(stringResource(R.string.plugins_none_installed))
        installed.forEachIndexed { i, p ->
            if (i > 0) HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                PluginText(p, lang, Modifier.weight(1f))
                IconButton(enabled = free, onClick = { remove = p }) {
                    Icon(Icons.Filled.Delete, stringResource(R.string.plugins_remove))
                }
            }
        }
        Button(enabled = free && loaded, onClick = { picker = true }, modifier = Modifier.padding(top = 8.dp)) {
            Text(stringResource(R.string.plugins_add))
        }
        if (dev) CardHint(stringResource(R.string.plugins_dev))
    }

    remove?.let { p ->
        ConfirmDialog(
            title = stringResource(R.string.plugins_remove_title, p.name.ifEmpty { p.id }),
            text = stringResource(R.string.plugins_remove_body),
            confirm = stringResource(R.string.plugins_remove),
            onConfirm = { remove = null; session.runPluginJob("uninstall", p.id, p.name.ifEmpty { p.id }) },
            onDismiss = { remove = null },
        )
    }
    if (picker) {
        val remote = remember { Remote<PluginCatalog> { session.pluginCatalog() } }
        LaunchedEffect(remote) { remote.reload() }
        val catalog = remote.value
        val available = catalog?.plugins.orEmpty().filter { c -> installed.none { it.id == c.id } }
        AlertDialog(
            onDismissRequest = { picker = false },
            title = { Text(stringResource(R.string.plugins_add)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when {
                        catalog == null -> RemotePlaceholder(remote)
                        !catalog.ok -> Text(stringResource(R.string.plugins_catalog_failed))
                        available.isEmpty() -> Text(stringResource(R.string.plugins_all_installed))
                        else -> available.forEach { c ->
                            OutlinedCard(
                                onClick = { picker = false; session.runPluginJob("install", c.id, c.name.ifEmpty { c.id }) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { PluginText(c, lang, Modifier.padding(12.dp)) }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picker = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun PluginText(p: PluginInfo, lang: String, modifier: Modifier) {
    Column(modifier) {
        Text(
            p.name.ifEmpty { p.id } + if (p.version.isEmpty()) "" else "  v${p.version}",
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
        )
        val about = p.about(lang)
        if (about.isNotEmpty()) {
            Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// --- small form pieces ----------------------------------------------------------------

@Composable
internal fun Field(value: String, label: String, type: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, singleLine = true, label = { Text(label) },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
            keyboardType = type, imeAction = ImeAction.Next,
        ),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
}

@Composable
internal fun Choice(label: String, selected: Boolean, enabled: Boolean, onPick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, enabled = enabled, onClick = { if (!selected) onPick() })
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Fold(label: String, open: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit) {
    TextButton(onClick = onToggle) {
        Text(label)
        Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null)
    }
    if (open) Column { content() }
}
