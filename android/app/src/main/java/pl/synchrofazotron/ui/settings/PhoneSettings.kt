package pl.synchrofazotron.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.synchrofazotron.R
import pl.synchrofazotron.core.Notice
import pl.synchrofazotron.core.Tone
import pl.synchrofazotron.core.jellyfin.Jellyfin
import pl.synchrofazotron.core.net.PanelClient
import pl.synchrofazotron.core.net.str
import pl.synchrofazotron.core.play.PhonePlayer
import pl.synchrofazotron.ui.library.JELLYFIN
import pl.synchrofazotron.ui.library.Libraries
import pl.synchrofazotron.ui.library.jellyfinTexts
import pl.synchrofazotron.ui.theme.Spacing

/** Settings while playing here: the app itself and the phone's own accounts. */
@Composable
fun PhoneSettings(phone: PhonePlayer, jellyfin: Jellyfin, libraries: Libraries, lastDevice: String?) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.xs).padding(bottom = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        OwnJellyfinCard(jellyfin, libraries, lastDevice, phone::show)
        AppearanceCard()
        AppUpdateCard()
        AboutCard(deviceVersion = null)
    }
}

/** One's own account, for playing here and on any device. */
@Composable
internal fun OwnJellyfinCard(jellyfin: Jellyfin, libraries: Libraries, lastDevice: String?, say: (Notice) -> Unit) {
    val scope = rememberCoroutineScope()
    val texts = jellyfinTexts()
    val account by jellyfin.account.collectAsStateWithLifecycle()
    var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    // the device at home already knows the server: less to type
    LaunchedEffect(lastDevice, account == null) {
        if (account != null || lastDevice == null) return@LaunchedEffect
        val st = withContext(Dispatchers.IO) {
            val c = PanelClient(lastDevice)
            try { runCatching { c.pluginGet(JELLYFIN, "/state") }.getOrNull() } finally { c.close() }
        } ?: return@LaunchedEffect
        if (server.isEmpty()) server = st.str("server")
        if (user.isEmpty()) user = st.str("user")
    }

    fun login() {
        scope.launch {
            busy = true
            val error = jellyfin.login(server, user, password)
            busy = false
            if (error == null) {
                password = ""
                libraries.forgetJellyfin()
                say(Notice(res = R.string.jf_signed_in_now, tone = Tone.Good))
            } else {
                say(Notice(text = texts[error] ?: error, tone = Tone.Danger))
            }
        }
    }

    SectionCard(Icons.Filled.LibraryMusic, stringResource(R.string.jf_phone_head)) {
        val a = account
        if (a != null) {
            Text(stringResource(R.string.jf_signed_in, a.user), style = MaterialTheme.typography.bodyMedium)
            CardNote(a.server)
            Text(stringResource(R.string.jf_quality), style = MaterialTheme.typography.labelLarge)
            listOf(
                "auto" to R.string.jf_q_auto, "original" to R.string.jf_q_original, "mp3" to R.string.jf_q_mp3,
            ).forEach { (id, label) ->
                Choice(stringResource(label), selected = a.quality == id, enabled = !busy) {
                    scope.launch { jellyfin.setQuality(id) }
                }
            }
            CardHint(stringResource(R.string.jf_quality_note))
            OutlinedButton(
                enabled = !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        PhonePlayer.existing?.stop()    // its queue belongs to the account
                        jellyfin.logout()
                        libraries.forgetJellyfin()
                        busy = false
                    }
                },
                modifier = Modifier.padding(top = 8.dp),
            ) { Text(stringResource(R.string.jf_logout)) }
            return@SectionCard
        }
        CardNote(stringResource(R.string.jf_phone_note))
        Field(server, stringResource(R.string.jf_server), KeyboardType.Uri) { server = it }
        CardHint(stringResource(R.string.jf_server_hint))
        Field(user, stringResource(R.string.jf_user)) { user = it }
        OutlinedTextField(
            value = password, onValueChange = { password = it }, singleLine = true,
            label = { Text(stringResource(R.string.jf_password)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (server.isNotBlank() && user.isNotBlank()) login() }),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        Button(
            enabled = !busy && server.isNotBlank() && user.isNotBlank(),
            onClick = ::login,
            modifier = Modifier.padding(top = 8.dp),
        ) { Text(stringResource(if (busy) R.string.jf_logging_in else R.string.jf_login)) }
    }
}
