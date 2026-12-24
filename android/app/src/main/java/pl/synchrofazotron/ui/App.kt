package pl.synchrofazotron.ui

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import pl.synchrofazotron.MainActivity
import pl.synchrofazotron.R
import pl.synchrofazotron.core.Notice
import pl.synchrofazotron.core.PanelSession
import pl.synchrofazotron.core.REMOTE_SOURCES
import pl.synchrofazotron.core.Tone
import pl.synchrofazotron.core.jellyfin.Jellyfin
import pl.synchrofazotron.core.media.RemoteMediaService
import pl.synchrofazotron.core.net.Found
import pl.synchrofazotron.core.net.PanelClient
import pl.synchrofazotron.core.net.SETUP_BASE_URL
import pl.synchrofazotron.core.net.SetupModeDetector
import pl.synchrofazotron.core.play.Deck
import pl.synchrofazotron.core.play.Origin
import pl.synchrofazotron.core.play.PhonePlayer
import pl.synchrofazotron.core.play.Tidal
import pl.synchrofazotron.core.play.primarySource
import pl.synchrofazotron.core.prefs.DeviceStore
import pl.synchrofazotron.core.prefs.phoneId
import pl.synchrofazotron.ui.components.BottomNav
import pl.synchrofazotron.ui.components.Droplet
import pl.synchrofazotron.ui.components.Header
import pl.synchrofazotron.ui.components.LINE_BAND
import pl.synchrofazotron.ui.components.MINI_HEIGHT
import pl.synchrofazotron.ui.components.MiniPlayer
import pl.synchrofazotron.ui.components.NAV_HEIGHT
import pl.synchrofazotron.ui.components.NavItem
import pl.synchrofazotron.ui.components.NowCard
import pl.synchrofazotron.ui.components.NowCardState
import pl.synchrofazotron.ui.components.NowTop
import pl.synchrofazotron.ui.components.PairButton
import pl.synchrofazotron.ui.components.PlaceSheet
import pl.synchrofazotron.ui.components.ProgressLine
import pl.synchrofazotron.ui.connect.ConnectScreen
import pl.synchrofazotron.ui.library.DeviceLibraries
import pl.synchrofazotron.ui.library.EmptyState
import pl.synchrofazotron.ui.library.JELLYFIN
import pl.synchrofazotron.ui.library.JellyfinTab
import pl.synchrofazotron.ui.library.PhoneJellyfinTab
import pl.synchrofazotron.ui.library.PhoneLibraries
import pl.synchrofazotron.ui.library.RadioTab
import pl.synchrofazotron.ui.library.TidalTab
import pl.synchrofazotron.ui.library.LocalDeviceUrl
import pl.synchrofazotron.ui.panel.DeviceNowExtra
import pl.synchrofazotron.ui.panel.NowPlaying
import pl.synchrofazotron.ui.panel.TabPager
import pl.synchrofazotron.ui.panel.VizTab
import pl.synchrofazotron.ui.settings.PhoneSettings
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
    SynchrofazotronTheme(pref = theme) { App(saved) }
}

@Composable
fun App(saved: DeviceStore.Saved) {
    val context = LocalContext.current
    val store = remember { DeviceStore(context) }
    val scope = rememberCoroutineScope()
    val baseUrl by store.baseUrl.collectAsStateWithLifecycle(initialValue = saved.baseUrl)
    val onPhone by store.onPhone.collectAsStateWithLifecycle(initialValue = saved.onPhone)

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

    // Where the user is. Above the choice of place, so that switching between
    // the phone and a device keeps the tab; saveable for a language change.
    val nav = rememberNav(saved.tab) { scope.launch { store.setPanelTab(it) } }
    // Not read here: a device that says its address on every start would redraw the
    // whole app just when its own screen is waiting to be drawn.
    val known = store.knownDevices.collectAsStateWithLifecycle(initialValue = saved.known)
    var choosing by remember { mutableStateOf(false) }      // "where should it play?"
    var connecting by remember { mutableStateOf(false) }    // looking for a new device
    // the music playing here was sent to the device just picked
    var handover by remember { mutableStateOf(false) }

    // [url] is the device's key; where it answers now may be another address
    fun addressOf(url: String) = known.value.firstOrNull { it.url == url }?.address ?: url
    // Both ways: what plays, plays on, whoever started it: somebody may be
    // listening. It comes along only when asked for ([take]).
    fun playOn(url: String, take: Boolean = false) {
        // the notification still controls the previous device
        if (url != baseUrl) RemoteMediaService.stop(context)
        val phone = PhonePlayer.existing
        val playing = phone?.track?.value?.playing == true
        if (playing) handover = take else if (onPhone) phone?.stop()
        scope.launch { store.setBaseUrl(url) }
        choosing = false
        connecting = false
    }
    fun playHere(take: Boolean = false) {
        RemoteMediaService.stop(context)
        val from = baseUrl
        if (take && !onPhone && from != null) PhonePlayer.get(context).takeOver(addressOf(from))
        scope.launch { store.playOnPhone() }
        choosing = false
        connecting = false
    }

    val url = baseUrl
    if (connecting || (url == null && !onPhone)) {
        val first = url == null && !onPhone
        BackHandler(enabled = !first) { connecting = false }
        ConnectScreen(
            store = store,
            onConnected = ::playOn,
            onCancel = if (first) null else ({ connecting = false }),
            onPhone = if (first) ({ playHere() }) else null,
        )
        return
    }

    val address = remember(url, onPhone) { url?.let { Snapshot.withoutReadObservation { addressOf(it) } } }
    if (onPhone || url == null) {
        PhoneHome(nav, store, lastDevice = address, onPickPlace = { choosing = true })
    } else {
        DeviceHome(
            url, address ?: url, nav, store,
            handover = handover, onHandedOver = { handover = false },
            onPickPlace = { choosing = true }, onChangeDevice = { connecting = true },
        )
    }
    if (choosing) {
        PlaceSheet(
            known = known,
            current = url.takeIf { !onPhone },
            onPhone = ::playHere,
            onTidal = { track, from ->
                choosing = false
                // The app stays with the device: coming back, one can go on there.
                if (Tidal.openTrack(context, track)) scope.launch(Dispatchers.IO) {
                    val c = PanelClient(from)
                    try { runCatching { c.control("lms", "pause") } } finally { c.close() }
                }
            },
            onDevice = { d, take -> playOn(d.url, take) },
            onAdd = { choosing = false; connecting = true },
            onDismiss = { choosing = false },
        )
    }
}

/** Screen (panel | settings | studio), settings section and main tab. */
class Nav(
    screen: MutableState<String>,
    section: MutableState<String>,
    tab: MutableState<String>,
    private val studioFrom: MutableState<String>,
    private val scope: CoroutineScope,
    private val onTab: (String) -> Unit,
) {
    var screen by screen
    var section by section
    private var tabState by tab
    val tab: String get() = tabState

    /** Opens a main tab from anywhere, also from under the pulled-out player. */
    fun open(id: String) {
        screen = "panel"
        hideNow()
        if (id != tabState) { tabState = id; onTab(id) }
    }

    /** The player pulled out into "now playing"; above the screens, like the tab. */
    val card = NowCardState()
    fun showNow() { scope.launch { card.show() } }
    fun hideNow() { scope.launch { card.hide() } }

    fun openStudio() { studioFrom.value = screen; screen = "studio" }
    fun back() { screen = if (screen == "studio") studioFrom.value else "panel" }
}

@Composable
private fun rememberNav(savedTab: String, onTab: (String) -> Unit): Nav {
    val screen = rememberSaveable { mutableStateOf("panel") }
    val section = rememberSaveable { mutableStateOf("customize") }
    val tab = rememberSaveable { mutableStateOf(savedTab) }
    val studioFrom = rememberSaveable { mutableStateOf("settings") }
    val scope = rememberCoroutineScope()
    return remember { Nav(screen, section, tab, studioFrom, scope, onTab) }
}

private val NAV_ICONS = mapOf(
    "radio" to Icons.Filled.Radio, "tidal" to Icons.Filled.Waves,
    JELLYFIN to Icons.Filled.LibraryMusic, "viz" to Icons.Filled.Equalizer,
)

private fun item(id: String, label: String) = NavItem(id, label, NAV_ICONS.getValue(id))

/** Plays on this phone: no device needed. */
@Composable
private fun PhoneHome(nav: Nav, store: DeviceStore, lastDevice: String?, onPickPlace: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val phone = remember { PhonePlayer.get(context) }
    val jellyfin = remember { Jellyfin.get(context) }
    val libraries = remember { PhoneLibraries(phone, jellyfin, store, scope) }
    val hasTidal = remember { Tidal.installed(context) }
    val notice by phone.notice.collectAsStateWithLifecycle()
    val openAccounts = { nav.screen = "settings" }

    Shell(
        deck = phone,
        nav = nav,
        items = buildList {
            add(item("radio", stringResource(R.string.tab_radio)))
            if (hasTidal) add(item("tidal", stringResource(R.string.tidal_head)))
            add(item(JELLYFIN, stringResource(R.string.jf_head)))
        },
        aside = null,
        complete = true,
        nothing = stringResource(R.string.phone_nothing),
        place = stringResource(R.string.place_phone),
        onPickPlace = onPickPlace,
        header = {
            Header(
                place = stringResource(R.string.place_phone), onPhone = true, offline = false,
                onHome = nav::showNow, onPickPlace = onPickPlace,
                onToggleSettings = { nav.screen = if (nav.screen == "settings") "panel" else "settings" },
                isSettings = nav.screen == "settings",
            )
        },
        droplet = { Droplet(notice = notice, modifier = it) },
        settings = { PhoneSettings(phone, jellyfin, libraries, lastDevice) },
    ) { id, active ->
        when (id) {
            "radio" -> RadioTab(libraries, active)
            "tidal" -> EmptyState(
                Icons.Filled.Waves,
                stringResource(R.string.tidal_phone_title), stringResource(R.string.tidal_phone_sub),
            ) {
                Button(onClick = { Tidal.open(context) }) { Text(stringResource(R.string.tidal_phone_open)) }
            }
            else -> PhoneJellyfinTab(phone, libraries, active, openAccounts)
        }
    }
}

/** Plays on a device: the app is its remote control. [address] = where it
 *  answered last; from there on the session finds its own way. */
@Composable
private fun DeviceHome(
    url: String,
    address: String,
    nav: Nav,
    store: DeviceStore,
    handover: Boolean,
    onHandedOver: () -> Unit,
    onPickPlace: () -> Unit,
    onChangeDevice: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session = remember(url) {
        PanelSession(address, object : PanelSession.Route {
            override suspend fun device() = store.device(url)
            override suspend fun learned(found: Found) = store.learn(url, found)
        }, phoneId(context))
    }
    DisposableEffect(session) { onDispose { session.close() } }
    PollWhileVisible(session)
    WatchNetwork(session)
    MediaControls(session, url)
    if (handover) Handover(session, onHandedOver)
    val client = remember { Jellyfin.get(context) }
    val libraries = remember(session) { DeviceLibraries(session, scope, client, store) }
    val account by client.account.collectAsStateWithLifecycle()
    val hello by session.hello.collectAsStateWithLifecycle()
    val current by session.address.collectAsStateWithLifecycle()
    val located by session.located.collectAsStateWithLifecycle()
    // an older panel cannot be handed a queue; until it says so, assume it can
    val own = account != null && (hello != null || !located)

    val activity = context as? MainActivity
    DisposableEffect(session, activity) {
        activity?.volumeKeyHandler = { delta -> session.nudgeVolume(delta) }
        onDispose { activity?.volumeKeyHandler = null }
    }

    val status = session.status.collectAsStateWithLifecycle()
    // the status changes with every poll (the position moves), these do not
    val ready by remember(session) { derivedStateOf { status.value != null } }
    val name by remember(session) { derivedStateOf { status.value?.deviceName.orEmpty() } }
    val tidalTab by remember(session) { derivedStateOf { status.value?.tidalTab == true } }
    val vizTab by remember(session) { derivedStateOf { status.value?.vizTab != false } }
    val plugins by session.plugins.collectAsStateWithLifecycle()
    val jellyfin = plugins?.plugins?.firstOrNull { it.id == JELLYFIN && it.error.isEmpty() && it.ui.tab }
    val offline by session.reconnecting.collectAsStateWithLifecycle()
    val notice by session.notice.collectAsStateWithLifecycle()
    val work by session.work.collectAsStateWithLifecycle()
    val volume by session.volumeHud.collectAsStateWithLifecycle()

    Shell(
        deck = session,
        nav = nav,
        items = buildList {
            add(item("radio", stringResource(R.string.tab_radio)))
            if (tidalTab) add(item("tidal", stringResource(R.string.tidal_head)))
            if (own || jellyfin != null) add(item(JELLYFIN, stringResource(R.string.jf_head)))
        },
        // not a source of music: a button of its own
        aside = if (vizTab) item("viz", stringResource(R.string.tab_viz)) else null,
        complete = ready && plugins != null && located,
        nothing = stringResource(R.string.now_nothing),
        place = name,
        onPickPlace = onPickPlace,
        header = {
            Header(
                place = name, onPhone = false, offline = offline,
                onHome = nav::showNow, onPickPlace = onPickPlace,
                onToggleSettings = { nav.screen = if (nav.screen == "settings") "panel" else "settings" },
                isSettings = nav.screen == "settings",
                actions = { PairButton(session) },
            )
        },
        nowExtra = { DeviceNowExtra(session) },
        droplet = {
            // the volume being changed right now wins over a message, a message
            // over the job running in the background
            Droplet(
                notice = volume?.let { v -> Notice(res = R.string.volume_hud, arg = "$v%") } ?: notice ?: work,
                busy = volume == null && notice == null && work != null,
                modifier = it,
            )
        },
        studio = { StudioScreen(current, onBack = nav::back) },
        settings = {
            SettingsScreen(
                session = session,
                libraries = libraries,
                section = nav.section,
                onSection = { nav.section = it },
                onOpenStudio = nav::openStudio,
                onChangeDevice = onChangeDevice,
            )
        },
    ) { id, active ->
        CompositionLocalProvider(LocalDeviceUrl provides current) {
            when (id) {
                "radio" -> RadioTab(libraries, active)
                "tidal" -> TidalTab(libraries, active)
                JELLYFIN -> JellyfinTab(session, libraries, client, own, jellyfin, active) {
                    nav.section = "plugins"; nav.screen = "settings"
                }
                else -> VizTab(session, onOpenStudio = nav::openStudio)
            }
        }
    }
}

/**
 * The frame around every screen: header, the page, the navigation, and over them
 * the player, which pulls out into "now playing".
 */
@Composable
private fun Shell(
    deck: Deck,
    nav: Nav,
    items: List<NavItem>,
    aside: NavItem?,
    complete: Boolean,
    nothing: String,
    place: String,
    onPickPlace: () -> Unit,
    header: @Composable () -> Unit,
    droplet: @Composable (Modifier) -> Unit,
    settings: @Composable () -> Unit,
    studio: @Composable () -> Unit = {},
    nowExtra: @Composable () -> Unit = {},
    page: @Composable (id: String, active: Boolean) -> Unit,
) {
    BackHandler(enabled = nav.screen != "panel" && !nav.card.open, onBack = nav::back)
    val ids = (items + listOfNotNull(aside)).map { it.id }
    val withPlayer = nav.screen != "studio"
    // Only a track with a length has a line; a station plays without one. The
    // strip between player and navigation makes room for it.
    val track by deck.track.collectAsStateWithLifecycle()
    val timed = track?.takeIf { it.duration > 0 }
    val band by animateDpAsState(if (timed != null) LINE_BAND else Spacing.xs2, label = "band")
    Scaffold(contentWindowInsets = WindowInsets.safeDrawing) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            Column(Modifier.fillMaxSize()) {
                header()
                Box(Modifier.weight(1f)) {
                    when (nav.screen) {
                        "settings" -> settings()
                        "studio" -> studio()
                        // under the pulled-out player no page is the active one:
                        // "back" closes the player first
                        else -> TabPager(ids, nav.tab, complete, nav::open) { id, active ->
                            page(id, active && !nav.card.open)
                        }
                    }
                }
                if (withPlayer) {
                    Spacer(Modifier.height(Spacing.xs2 + MINI_HEIGHT + band))   // the small player lies here
                    BottomNav(
                        items = items,
                        aside = aside,
                        active = if (nav.screen == "panel") nav.tab else "",
                        onChange = nav::open,
                        modifier = Modifier.padding(horizontal = Spacing.xs).padding(bottom = Spacing.xs2),
                    )
                }
            }
            if (withPlayer) {
                NowCard(
                    state = nav.card,
                    below = band + NAV_HEIGHT + Spacing.xs2,
                    mini = { MiniPlayer(deck, onOpen = nav::showNow) },
                    full = {
                        NowPlaying(
                            deck, nothing,
                            top = { NowTop(place, onPickPlace, onClose = nav::hideNow) },
                            extra = nowExtra,
                        )
                    },
                )
            }
            if (withPlayer && timed != null) {
                ProgressLine(
                    timed, open = { nav.card.fraction }, isOpen = nav.card.open, onSeek = deck::seek,
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .padding(horizontal = Spacing.sm).padding(bottom = NAV_HEIGHT + Spacing.xs2),
                )
            }
            droplet(Modifier.align(Alignment.TopCenter).padding(top = 6.dp))
        }
    }
}

/**
 * Moves the music playing on this phone to the device just chosen, from the same
 * track and, where the device can seek, the same moment. The phone stops only
 * once the device has taken over.
 */
@Composable
private fun Handover(session: PanelSession, onDone: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(session) {
        val phone = PhonePlayer.existing
        val origin = phone?.origin
        val status = withTimeoutOrNull(10_000) { session.status.filterNotNull().first() }
        if (phone == null || origin == null || status == null) { onDone(); return@LaunchedEffect }

        val started = CompletableDeferred<Boolean>()
        when (origin) {
            is Origin.Station -> session.playUrl(origin.url, origin.title) { started.complete(it) }
            is Origin.Music -> {
                if (withTimeoutOrNull(5_000) { session.hello.filterNotNull().first() } == null) {
                    session.postNotice(R.string.place_update, Tone.Warn)
                    started.complete(false)
                } else {
                    val index = phone.index
                    val at = phone.positionSeconds
                    session.playQueue({ started.complete(it) }) {
                        Jellyfin.get(context).forDevice(origin.tracks, index, at)
                    }
                }
            }
        }
        if (started.await()) {
            withContext(Dispatchers.Main.immediate) { phone.stop() }     // the player knows only this thread
            session.postNotice(R.string.place_moved, Tone.Good, status.deviceName)
        }
        onDone()
    }
}

/**
 * Starts the notification / lock-screen controls when something begins to play.
 * From then on the service follows the device by itself.
 */
@Composable
private fun MediaControls(session: PanelSession, device: String) {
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
            latest?.let { RemoteMediaService.start(context, session.baseUrl, device, it) }
        }
    }
}

/** Wi-Fi to mobile data and back: another way to the device may be the right one. */
@Composable
private fun WatchNetwork(session: PanelSession) {
    val context = LocalContext.current
    DisposableEffect(session) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        // under a VPN the network stays the same and only what it runs over changes
        var last = manager.activeNetwork?.let { it to onWifi(manager.getNetworkCapabilities(it)) }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val now = network to onWifi(capabilities)
                if (now == last) return
                last = now
                session.networkChanged()
            }
        }
        val watching = runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
        onDispose { if (watching) manager.unregisterNetworkCallback(callback) }
    }
}

private fun onWifi(c: NetworkCapabilities?) = c?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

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
