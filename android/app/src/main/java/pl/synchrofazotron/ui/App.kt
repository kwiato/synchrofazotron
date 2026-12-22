package pl.synchrofazotron.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import pl.synchrofazotron.MainActivity
import pl.synchrofazotron.R
import pl.synchrofazotron.core.Notice
import pl.synchrofazotron.core.PanelSession
import pl.synchrofazotron.core.REMOTE_SOURCES
import pl.synchrofazotron.core.media.RemoteMediaService
import pl.synchrofazotron.core.net.SETUP_BASE_URL
import pl.synchrofazotron.core.net.SetupModeDetector
import pl.synchrofazotron.core.prefs.DeviceStore
import pl.synchrofazotron.ui.components.Droplet
import pl.synchrofazotron.ui.components.Header
import pl.synchrofazotron.ui.components.PlayerBar
import pl.synchrofazotron.ui.components.primarySource
import pl.synchrofazotron.ui.connect.ConnectScreen
import pl.synchrofazotron.ui.library.Libraries
import pl.synchrofazotron.ui.panel.PanelScreen
import pl.synchrofazotron.ui.settings.SettingsScreen
import pl.synchrofazotron.ui.settings.SetupWifiScreen
import pl.synchrofazotron.ui.studio.StudioScreen
import pl.synchrofazotron.ui.theme.Spacing
import pl.synchrofazotron.ui.theme.SynchrofazotronTheme

/** Root: applies the user's theme preference, then hosts the app. */
@Composable
fun AppRoot() {
    val context = LocalContext.current
    val store = remember { DeviceStore(context) }
    // Read before the first frame, not after it: when the theme and the saved
    // device arrived while that frame was being composed, a cold start sometimes
    // stayed blank. A few milliseconds, once.
    val saved = remember { runBlocking { store.snapshot() } }
    val theme by store.theme.collectAsStateWithLifecycle(initialValue = saved.theme)
    SynchrofazotronTheme(pref = theme) { App(saved.baseUrl) }
}

@Composable
fun App(savedUrl: String?) {
    val context = LocalContext.current
    val store = remember { DeviceStore(context) }
    val scope = rememberCoroutineScope()
    val baseUrl by store.baseUrl.collectAsStateWithLifecycle(initialValue = savedUrl)

    // Setup-AP watch: when the phone is on Synchrofazotron-Setup (the device
    // lost its Wi-Fi and raised the fallback AP), take over with the Wi-Fi
    // setup screen — regardless of whether a device is saved, since that is
    // exactly the "took the device somewhere new" scenario.
    val detector = remember { SetupModeDetector(context) }
    DisposableEffect(detector) { onDispose { detector.close() } }
    var setupMode by remember { mutableStateOf(false) }
    var setupDismissed by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(detector, lifecycleOwner) {
        // only while the app is on screen — no probing from the background
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val found = detector.probe()
                if (!found) setupDismissed = false // next AP encounter surfaces again
                setupMode = found
                delay(3_000)
            }
        }
    }
    if (setupMode && !setupDismissed) {
        val session = remember { PanelSession(SETUP_BASE_URL) }
        DisposableEffect(session) {
            // The AP has no internet — without the bind, Android would keep
            // routing the panel calls over mobile data into the void.
            detector.bindToWifi()
            onDispose { detector.unbind(); session.close() }
        }
        PollWhileVisible(session)
        SetupWifiScreen(session = session, onDismiss = { setupDismissed = true })
        return
    }

    // "Change device" opens the picker over the current device instead of
    // clearing it, so cancel can drop right back — mirrors the SPA's
    // switchDevice/prevBase flow.
    var picking by remember { mutableStateOf(false) }

    when (val url = baseUrl) {
        null -> ConnectScreen(store = store, onConnected = { scope.launch { store.setBaseUrl(it) } })
        else -> {
            if (picking) {
                ConnectScreen(
                    store = store,
                    onConnected = {
                        // the notification still controls the previous device
                        if (it != url) RemoteMediaService.stop(context)
                        scope.launch { store.setBaseUrl(it) }
                        picking = false
                    },
                    onCancel = { picking = false },
                )
                return
            }
            val session = remember(url) { PanelSession(url) }
            DisposableEffect(session) { onDispose { session.close() } }
            PollWhileVisible(session)
            MediaControls(session)
            val libraries = remember(session) { Libraries(session, scope) }

            val activity = context as? MainActivity
            DisposableEffect(session, activity) {
                activity?.volumeKeyHandler = { delta -> session.nudgeVolume(delta) }
                onDispose { activity?.volumeKeyHandler = null }
            }

            // Persistent shell: header + a single view slot + bottom player bar.
            // Saveable so a locale change (which recreates the activity) keeps you
            // on the same screen instead of bouncing back to the panel.
            var screen by rememberSaveable { mutableStateOf("panel") } // panel | settings | studio
            var section by rememberSaveable { mutableStateOf("customize") }
            var studioFrom by rememberSaveable { mutableStateOf("settings") }
            var home by remember { mutableIntStateOf(0) }
            val goHome: () -> Unit = { screen = "panel"; home += 1 }
            BackHandler(enabled = screen != "panel") {
                screen = if (screen == "studio") studioFrom else "panel"
            }

            val notice by session.notice.collectAsStateWithLifecycle()
            val work by session.work.collectAsStateWithLifecycle()
            val volume by session.volumeHud.collectAsStateWithLifecycle()
            Scaffold(contentWindowInsets = WindowInsets.safeDrawing) { pad ->
                Box(Modifier.fillMaxSize().padding(pad)) {
                    Column(Modifier.fillMaxSize()) {
                        Header(
                            session = session,
                            onHome = goHome,
                            onToggleSettings = { screen = if (screen == "settings") "panel" else "settings" },
                            isSettings = screen == "settings",
                        )
                        Box(Modifier.weight(1f)) {
                            when (screen) {
                                "settings" -> SettingsScreen(
                                    session = session,
                                    libraries = libraries,
                                    section = section,
                                    onSection = { section = it },
                                    onOpenStudio = { studioFrom = "settings"; screen = "studio" },
                                    onChangeDevice = { picking = true },
                                )
                                "studio" -> StudioScreen(session.baseUrl, onBack = { screen = studioFrom })
                                else -> PanelScreen(
                                    session = session,
                                    libraries = libraries,
                                    home = home,
                                    onHomeDone = { home = 0 },
                                    onOpenStudio = { studioFrom = "panel"; screen = "studio" },
                                    onOpenPlugins = { section = "plugins"; screen = "settings" },
                                )
                            }
                        }
                        if (screen != "studio") {
                            PlayerBar(
                                session = session,
                                onHome = goHome,
                                modifier = Modifier.padding(
                                    start = Spacing.xs,
                                    end = Spacing.xs,
                                    top = Spacing.xs2,
                                    bottom = Spacing.xs,
                                ),
                            )
                        }
                    }
                    // the volume being changed right now wins over a message,
                    // a message over the job running in the background
                    Droplet(
                        notice = volume?.let { Notice(res = R.string.volume_hud, arg = "$it%") } ?: notice ?: work,
                        busy = volume == null && notice == null && work != null,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
                    )
                }
            }
        }
    }
}

/**
 * Starts the notification / lock-screen controls when something begins to play.
 * From then on the service follows the device by itself.
 */
@Composable
private fun MediaControls(session: PanelSession) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val status by session.status.collectAsStateWithLifecycle()
    val p = primarySource(status)
    val id = p?.takeIf { it.playing && it.controllable && it.id in REMOTE_SOURCES }?.id
    val latest by rememberUpdatedState(p)
    LaunchedEffect(session, id, owner) {
        if (id == null) return@LaunchedEffect
        // Android allows the start only while the app is on screen
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            latest?.let { RemoteMediaService.start(context, session.baseUrl, it) }
        }
    }
}

/** Stops the session's status poll while the app is in the background. */
@Composable
private fun PollWhileVisible(session: PanelSession) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(session, owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> session.setActive(true)
                Lifecycle.Event.ON_STOP -> session.setActive(false)
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}
