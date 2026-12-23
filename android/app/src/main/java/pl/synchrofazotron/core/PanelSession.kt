package pl.synchrofazotron.core

import android.os.SystemClock
import androidx.annotation.StringRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import pl.synchrofazotron.R
import pl.synchrofazotron.core.net.DeviceList
import pl.synchrofazotron.core.net.Found
import pl.synchrofazotron.core.net.Hello
import pl.synchrofazotron.core.net.I18nInfo
import pl.synchrofazotron.core.net.LmsList
import pl.synchrofazotron.core.net.OkMessage
import pl.synchrofazotron.core.net.OkResp
import pl.synchrofazotron.core.net.PanelClient
import pl.synchrofazotron.core.net.PluginsState
import pl.synchrofazotron.core.net.QueueRequest
import pl.synchrofazotron.core.net.Source
import pl.synchrofazotron.core.net.StatusResponse
import pl.synchrofazotron.core.net.VizNorm
import pl.synchrofazotron.core.net.flag
import pl.synchrofazotron.core.play.Deck
import pl.synchrofazotron.core.play.DeckQueue
import pl.synchrofazotron.core.play.Track
import pl.synchrofazotron.core.play.primarySource
import pl.synchrofazotron.core.play.srcSub
import pl.synchrofazotron.core.prefs.KnownDevice
import java.net.URLEncoder
import pl.synchrofazotron.core.net.stationKey

enum class Tone { Neutral, Good, Warn, Danger }

/** One line of feedback for the Droplet: the device's own [text] or our [res]. */
data class Notice(
    val text: String = "",
    @StringRes val res: Int? = null,
    val arg: String = "",
    val tone: Tone = Tone.Neutral,
)

/** The sources whose volume and transport the phone takes over. Not Bluetooth:
 *  that is usually this very phone, which already controls its own playback. */
val REMOTE_SOURCES = setOf("lms", "airplay")
const val VOLUME_STEP = 5
/** This close to the end of the part we have, the next one is read. */
private const val LIST_MARGIN = 15

/**
 * Central live state for one connected device: polls /api/status + /api/volume,
 * and exposes control / volume actions. Shared by the UI and the Activity's
 * hardware-volume-key handler, so both read the same snapshot.
 */
class PanelSession(
    address: String,
    /** Finds the device at its other addresses; null = only this one (setup AP). */
    private val route: Route? = null,
    /** This phone, see phoneId(). */
    private val owner: String = "",
) : Deck {
    interface Route {
        suspend fun device(): KnownDevice
        suspend fun learned(found: Found)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val client = PanelClient(address)

    private val _address = MutableStateFlow(address)

    /** Where the device answers now. */
    val address: StateFlow<String> = _address.asStateFlow()
    val baseUrl: String get() = client.baseUrl

    private val _hello = MutableStateFlow<Hello?>(null)

    /** Null = not asked yet, or a panel too old to have a queue. */
    val hello: StateFlow<Hello?> = _hello.asStateFlow()

    private val _located = MutableStateFlow(route == null)

    /** [hello] has been asked for: null means an old panel or no answer. */
    val located: StateFlow<Boolean> = _located.asStateFlow()

    private val _status = MutableStateFlow<StatusResponse?>(null)
    val status: StateFlow<StatusResponse?> = _status.asStateFlow()

    private val _volumes = MutableStateFlow<Map<String, Int>>(emptyMap())
    val volumes: StateFlow<Map<String, Int>> = _volumes.asStateFlow()

    private val _plugins = MutableStateFlow<PluginsState?>(null)
    val plugins: StateFlow<PluginsState?> = _plugins.asStateFlow()

    private val _info = MutableStateFlow<I18nInfo?>(null)
    val info: StateFlow<I18nInfo?> = _info.asStateFlow()

    private val _reconnecting = MutableStateFlow(false)
    val reconnecting: StateFlow<Boolean> = _reconnecting.asStateFlow()

    /** A transient 0..100 value to show in the volume overlay (null = hide). */
    private val _volumeHud = MutableStateFlow<Int?>(null)
    val volumeHud: StateFlow<Int?> = _volumeHud.asStateFlow()

    /** Transient feedback (the Droplet). */
    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice.asStateFlow()
    private var noticeJob: Job? = null

    /** A long job on the device (update, reboot): what to say while it runs. */
    private val _work = MutableStateFlow<Notice?>(null)
    val work: StateFlow<Notice?> = _work.asStateFlow()

    fun postNotice(msg: String?, tone: Tone = Tone.Neutral) {
        if (!msg.isNullOrBlank()) show(Notice(text = msg, tone = tone))
    }

    fun postNotice(@StringRes res: Int, tone: Tone = Tone.Neutral, arg: String = "") =
        show(Notice(res = res, arg = arg, tone = tone))

    fun show(n: Notice) {
        _notice.value = n
        noticeJob?.cancel()
        noticeJob = scope.launch { delay(3500); _notice.value = null }
    }

    private var pollJob: Job? = null

    /**
     * The status poll runs only while the app is on screen: in the background
     * it kept the phone's radio and the Pi busy every 3 s for nobody. Turning
     * it back on polls at once, so the screen is fresh when it reappears.
     */
    @Synchronized
    fun setActive(on: Boolean) {
        if (on) {
            if (pollJob?.isActive != true) pollJob = scope.launch { pollLoop() }
        } else {
            pollJob?.cancel()
            pollJob = null
        }
    }

    // --- the way to the device ----------------------------------------------
    // At home the local address, elsewhere Tailscale. Looked for when the app
    // appears, when the phone changes networks and when the device goes silent.

    private val locating = Mutex()

    /** Another device answers at the address we have; its state is not ours. */
    @Volatile private var stranger = false

    private suspend fun locate() {
        if (route == null) return
        val before = client.baseUrl
        locating.withLock {
            val device = route.device()
            val found = device.find()
            if (found != null) {
                stranger = false
                client.baseUrl = found.address
                _address.value = found.address
                _hello.value = found.hello
                route.learned(found)
            } else if (device.id.isNotEmpty() && client.hello()?.let { it.id != device.id } == true) {
                stranger = true
                _status.value = null
                _reconnecting.value = true
            }
        }
        _located.value = true
        if (client.baseUrl != before) refreshStatus()
    }

    /** The phone has changed networks. */
    fun networkChanged() {
        if (pollJob?.isActive == true) scope.launch { locate() }
    }

    private suspend fun pollLoop() {
        var tick = 0
        while (true) {
            if (tick == 0) scope.launch { locate() }
            var answered = refreshStatus()
            if (!answered && tick > 0) { locate(); answered = refreshStatus() }
            val back = answered && _reconnecting.value
            if (_status.value != null && _info.value == null) {
                io { client.info() }?.let { _info.value = it }
                if (tick > 0) locate()                  // just updated: it may know more now
            }
            // plugins change rarely: on entry, after a lost connection, once a minute
            if (_plugins.value == null || back || tick % 20 == 0) loadPlugins()
            if (tick == 0) resumeUpdate()
            if (back) _reconnecting.value = false
            refreshVolumes()
            tick++
            delay(3_000)
        }
    }

    private suspend fun refreshStatus(): Boolean {
        val s = if (stranger) null else io { client.status() }
        if (stranger) return false
        if (s == null) {
            if (_status.value != null) _reconnecting.value = true
            return false
        }
        _status.value = s
        if (_pending.value && signature(s) != pendingFrom) endPending()
        return true
    }

    private suspend fun refreshVolumes() {
        val asked = System.nanoTime()
        val v = io { client.volume() } ?: return
        // an answer older than the last change here would make the slider jump back
        if (!volumeBusy && asked > volumeChangedAt) _volumes.value = v.volumes
    }

    // --- transport ---------------------------------------------------------

    /** True between a tap (play, next, a station) and the device reacting. */
    private val _pending = MutableStateFlow(false)
    override val pending: StateFlow<Boolean> = _pending.asStateFlow()
    private var pendingFrom = ""
    private var pendingJob: Job? = null

    private fun signature(s: StatusResponse?): String {
        val p = s?.sources?.let { list -> list.firstOrNull { it.playing } ?: list.firstOrNull() }
        return if (p == null) "" else "${p.id}|${p.playing}|${p.detail}"
    }

    @Synchronized
    private fun beginPending() {
        pendingFrom = signature(_status.value)
        _pending.value = true
        pendingJob?.cancel()
        pendingJob = scope.launch {
            // look more often than the usual poll; give up after 12 s
            repeat(12) { delay(if (it == 0) 500 else 1_000); refreshStatus() }
            _pending.value = false
        }
    }

    @Synchronized
    private fun endPending() {
        _pending.value = false
        pendingJob?.cancel()
    }

    /**
     * Sends a command and shows the state the device reads back after it. Nothing
     * is assumed in between: until the answer the button only shows "working".
     */
    fun control(source: String, action: String) {
        beginPending()
        scope.launch {
            val r = io { client.control(source, action) }
            val sources = r?.sources
            if (sources != null) {
                _status.update { s ->
                    s?.copy(sources = sources, playingCount = sources.count { it.playing })
                }
            }
            when {
                r == null -> { endPending(); postNotice(R.string.load_failed, Tone.Danger) }
                !r.ok || r.confirmed == false -> { endPending(); postNotice(R.string.control_failed, Tone.Danger) }
                // the new track may take a moment more: next / prev keep waiting
                r.confirmed == true && action in setOf("play", "pause") -> endPending()
            }
        }
    }

    /** Says what is meant, going by what the screen showed: a "toggle" could do
     *  the opposite when somebody else was quicker. */
    fun toggle(source: Source) {
        control(source.id, if (source.playing) "pause" else "play")
    }

    // --- Deck: the source the player follows ----------------------------------

    override val track: StateFlow<Track?> = _status.map(::toTrack).stateIn(scope, SharingStarted.Eagerly, null)

    private fun toTrack(s: StatusResponse?): Track? {
        val p = primarySource(s) ?: return null
        // the cover stays while paused, otherwise the square looks empty
        val cover = p.id == "lms" && p.detail.isNotBlank() && s?.lmsPlayerId?.isNotBlank() == true
        return Track(
            title = p.detail.ifBlank { p.name },
            subtitle = srcSub(p),
            playing = p.playing,
            position = p.position,
            at = if (p.playing) SystemClock.elapsedRealtime() else 0,
            duration = if (p.id == "lms") p.duration else 0.0,
            canSeek = p.canSeek,
            art = if (cover) coverUrl(s!!.lmsPlayerId, p.detail) else null,
            controllable = p.controllable && p.id.isNotBlank(),
        )
    }

    private var list: DeviceList? = null

    /** Read when the list changes, not with every poll: it costs the device up
     *  to a second. A long one comes in parts, the next one in good time. */
    @OptIn(ExperimentalCoroutinesApi::class)
    override val queue: StateFlow<DeckQueue?> = combine(
        _status.map { s -> primarySource(s)?.takeIf { it.id == "lms" }?.list },
        _address,
    ) { mark, base -> mark to base }.distinctUntilChanged().transformLatest { (mark, base) ->
        if (mark == null) { emit(null); return@transformLatest }
        fun DeviceList.fits(): Boolean {
            val at = mark.index - first
            return id == mark.id && at in items.indices &&
                (at >= LIST_MARGIN || first == 0) &&
                (items.size - at > LIST_MARGIN || first + items.size >= mark.count)
        }
        suspend fun show(l: DeviceList) = emit(
            DeckQueue(
                mark.index,
                l.items.map { DeckQueue.Entry(it.key, it.title, under(it), it.art.ifEmpty { null }?.let { a -> if (a.startsWith("/")) base + a else a }) },
                l.first,
            ),
        )
        list?.takeIf { it.id == mark.id && mark.index - it.first in it.items.indices }?.let { show(it) }
        if (list?.fits() == true) return@transformLatest
        repeat(3) {
            val l = io { client.list() }
            if (l != null && mark.index - l.first in l.items.indices) {
                list = l
                show(l)
                return@transformLatest
            }
            delay(2_000)
        }
        emit(null)
    }.stateIn(scope, SharingStarted.Eagerly, null)

    private fun under(e: DeviceList.Entry) = listOf(e.artist, e.album).filter { it.isNotBlank() }.joinToString(" · ")

    override fun go(number: Int) {
        val key = queue.value?.get(number)?.key ?: return
        play { client.listGo(number, key) }
    }

    private fun follow(action: (Source) -> Unit) {
        primarySource(_status.value)?.takeIf { it.controllable && it.id.isNotBlank() }?.let(action)
    }

    override fun toggle() = follow(::toggle)
    override fun next() = follow { control(it.id, "next") }
    override fun previous() = follow { control(it.id, "prev") }

    override fun seek(seconds: Double) {
        _status.update { s ->
            s?.copy(sources = s.sources.map { if (it.id == "lms") it.copy(position = seconds) else it })
        }
        scope.launch {
            io { client.seek(seconds) }
            delay(500)
            refreshStatus()
        }
    }

    /** Starts something from a list, saying so when it goes nowhere. */
    private fun play(onDone: (Boolean) -> Unit = {}, request: suspend () -> OkResp) {
        beginPending()
        scope.launch {
            val r = io(request)
            onDone(r?.ok == true)
            if (r?.ok == true) return@launch
            endPending()
            postNotice(
                when {
                    r == null -> R.string.load_failed
                    r.error == "unreachable" -> R.string.radio_unreachable
                    else -> R.string.play_failed
                },
                Tone.Danger,
            )
        }
    }

    /** Has the device play tracks it knows nothing about, with the access they
     *  bring along. [make] = null when the list itself could not be read. */
    fun playQueue(onDone: (Boolean) -> Unit = {}, make: suspend () -> QueueRequest?) {
        beginPending()
        scope.launch {
            val q = make()
            val r = if (q == null) null else io { client.playQueue(q.copy(owner = owner)) }
            onDone(r?.ok == true)
            if (r?.ok == true) return@launch
            endPending()
            postNotice(
                when {
                    q == null -> R.string.jf_unreachable
                    r == null -> R.string.load_failed
                    r.error == "unreachable" -> R.string.place_no_reach
                    else -> R.string.play_failed
                },
                Tone.Danger,
            )
        }
    }

    fun playUrl(url: String, title: String, onDone: (Boolean) -> Unit = {}) =
        play(onDone) { client.lmsPlayUrl(url, title, owner) }
    fun playRadio(verb: String, itemId: String) = play { client.lmsRadioPlay(verb, itemId) }
    fun playFavorite(id: String, url: String, title: String) = play { client.lmsFavPlay(id, url, title, owner) }
    fun playTidal(itemId: String) = play { client.tidalPlay(itemId) }

    /** Plays through a plugin; [explain] turns its message key into text. */
    fun playPlugin(
        id: String,
        body: JsonObject,
        onDone: (Boolean) -> Unit = {},
        explain: (JsonObject?) -> Pair<String, Tone>,
    ) {
        beginPending()
        scope.launch {
            val r = io { client.pluginPost(id, "/play", JsonObject(body + ("owner" to JsonPrimitive(owner)))) }
            onDone(r?.flag("ok") == true)
            if (r?.flag("ok") == true) return@launch
            endPending()
            val (text, tone) = explain(r)
            postNotice(text, tone)
        }
    }

    // --- volume ------------------------------------------------------------
    // Holding a key or dragging a slider makes a stream of changes. One request
    // is out at a time; what piles up meanwhile goes in the next one.

    private val volumeLock = Any()
    private var pendingValue: Pair<String, Int>? = null
    private var pendingDelta: Pair<String, Int>? = null
    @Volatile private var volumeBusy = false
    @Volatile private var volumeChangedAt = 0L
    private var hudJob: Job? = null

    /**
     * Hardware-key nudge. False = not ours (nothing to control, or Bluetooth is
     * playing), so the key moves the phone's own volume. Sent as a delta: right
     * even when the level known here is old.
     */
    fun nudgeVolume(delta: Int): Boolean {
        val target = volumeTarget() ?: return false
        val shown = ((_volumes.value[target] ?: 50) + delta).coerceIn(0, 100)
        synchronized(volumeLock) {
            val v = pendingValue
            if (v != null && v.first == target) {
                pendingValue = target to (v.second + delta).coerceIn(0, 100)
            } else {
                pendingDelta = target to (pendingDelta?.takeIf { it.first == target }?.second ?: 0) + delta
            }
        }
        showVolume(target, shown)
        showHud(shown)
        flushVolume()
        return true
    }

    fun setVolume(source: String, value: Int) {
        val v = value.coerceIn(0, 100)
        synchronized(volumeLock) { pendingValue = source to v; pendingDelta = null }
        showVolume(source, v)
        flushVolume()
    }

    private fun showVolume(source: String, value: Int) {
        volumeChangedAt = System.nanoTime()
        _volumes.update { it + (source to value) }
    }

    private fun showHud(value: Int) {
        _volumeHud.value = value
        hudJob?.cancel()
        hudJob = scope.launch { delay(1_500); _volumeHud.value = null }
    }

    private fun flushVolume() {
        val (source, value, delta) = synchronized(volumeLock) {
            if (volumeBusy) return
            val v = pendingValue
            val d = pendingDelta
            pendingValue = null
            pendingDelta = null
            when {
                v != null -> Triple(v.first, v.second, null)
                d != null -> Triple(d.first, null, d.second)
                else -> return
            }.also { volumeBusy = true }
        }
        scope.launch {
            val r = io { client.setVolume(source, value, delta) }
            val more = synchronized(volumeLock) {
                volumeBusy = false
                pendingValue != null || pendingDelta != null
            }
            if (!more && r?.value != null) {
                showVolume(source, r.value)
                if (_volumeHud.value != null) showHud(r.value)
            }
            flushVolume()
        }
    }

    /** The source the volume keys act on: the one the player bar follows. */
    private fun volumeTarget(): String? {
        val list = _status.value?.sources ?: return null
        val p = list.firstOrNull { it.playing } ?: list.firstOrNull() ?: return null
        return p.id.takeIf { p.controllable && it in REMOTE_SOURCES }
    }

    // --- long jobs: update, reboot, plugins ---------------------------------

    /** Updates the device; survives leaving the settings screen. */
    fun runUpdate() {
        if (_work.value != null) return
        _work.value = Notice(res = R.string.update_running)
        scope.launch {
            val r = io { client.updateRun() }
            if (r?.ok != true) {
                _work.value = null
                if (r == null) postNotice(R.string.load_failed, Tone.Danger)
                else postNotice(r.message, Tone.Danger)
                return@launch
            }
            delay(3_000)
            watchUpdate()
        }
    }

    /** Picks up an update started before the app was opened, or elsewhere. */
    private fun resumeUpdate() {
        scope.launch {
            if (_work.value != null || io { client.updateStatus() }?.running != true) return@launch
            _work.value = Notice(res = R.string.update_running)
            watchUpdate()
        }
    }

    private suspend fun watchUpdate() {
        // the panel restarts midway, so no answer just means "keep waiting"
        repeat(300) {
            val st = io { client.updateStatus() }
            if (st != null && !st.running) {
                _work.value = null
                _info.value = null                  // the version has changed
                if (st.failed) postNotice(R.string.update_failed, Tone.Danger)
                else postNotice(R.string.update_done, Tone.Good)
                return
            }
            delay(3_000)
        }
        _work.value = null
        postNotice(R.string.update_failed, Tone.Danger)
    }

    fun reboot() {
        if (_work.value != null) return
        _work.value = Notice(res = R.string.device_rebooting)
        scope.launch {
            io { client.reboot() }
            var wentDown = false
            val deadline = System.nanoTime() + 4 * 60_000_000_000L
            while (System.nanoTime() < deadline) {
                delay(2_000)
                val up = client.health()
                if (!up) wentDown = true
                if (up && wentDown) {
                    _work.value = null
                    postNotice(R.string.device_rebooted, Tone.Good)
                    return@launch
                }
            }
            _work.value = null
            postNotice(R.string.device_reboot_lost, Tone.Danger)
        }
    }

    suspend fun loadPlugins() {
        io { client.plugins() }?.let { _plugins.value = it }
    }

    /** [action] = install | uninstall. Done when the device's list has changed. */
    fun runPluginJob(action: String, id: String, name: String) {
        if (_work.value != null) return
        val install = action == "install"
        _work.value = Notice(res = if (install) R.string.plugins_installing else R.string.plugins_removing, arg = name)
        scope.launch {
            fun ids(p: PluginsState?) = p?.plugins?.map { it.id }?.toSet()
            val before = ids(_plugins.value)
            val r = io { client.pluginRun(action, id) }
            var ok = false
            if (r?.ok == true) {
                for (i in 0 until 90) {             // three minutes
                    delay(2_000)
                    val job = io { client.pluginJob() }     // null: the panel is restarting
                    if (job?.running == true) continue
                    if (job?.failed == true) break
                    val now = io { client.plugins() } ?: continue
                    if (ids(now) != before) { _plugins.value = now; ok = true; break }
                }
            }
            _work.value = null
            when {
                ok -> postNotice(if (install) R.string.plugins_installed else R.string.plugins_removed, Tone.Good, name)
                r != null && !r.ok -> postNotice(r.message, Tone.Danger)
                else -> postNotice(R.string.plugins_failed, Tone.Danger)
            }
        }
    }

    suspend fun pluginCatalog() = io { client.pluginCatalog() }
    suspend fun pluginGet(id: String, path: String) = io { client.pluginGet(id, path) }
    suspend fun pluginPost(id: String, path: String, body: JsonObject = JsonObject(emptyMap())) =
        io { client.pluginPost(id, path, body) }
    suspend fun pluginList(id: String, path: String, params: Map<String, String>) =
        io { client.pluginList(id, path, params) }

    // --- on-demand data (not part of the poll) ------------------------------
    /** Simplest liveness check; true = the panel answered. */
    suspend fun ping() = io { client.health() }
    suspend fun fetchWifi() = io { client.wifi() }
    suspend fun scanWifi() = io { client.wifiScan() }
    /** Null result = no answer: saving a network can move the device off ours. */
    suspend fun addWifi(ssid: String, key: String) = notify(quiet = true) { client.wifiAdd(ssid, key) }
    suspend fun removeWifi(slot: Int) = notify { client.wifiRemove(slot) }
    /** Null result = no answer — the device most likely left our network. */
    suspend fun switchWifi(slot: Int) = notify(quiet = true) { client.wifiConnect(slot) }
    suspend fun fetchBt() = io { client.bt() }
    suspend fun pair() {
        // a silent failure looks exactly like "the Pi is not visible"
        if (io { client.pair() }?.ok != true) postNotice(R.string.bt_pair_failed, Tone.Danger)
        refreshStatus()
    }
    suspend fun btConnect(mac: String) = notify { client.btConnect(mac) }
    suspend fun btDisconnect(mac: String) = notify { client.btDisconnect(mac) }
    suspend fun btForget(mac: String) = notify { client.btForget(mac) }
    suspend fun btReconnect(enabled: Boolean, interval: Int) = notify { client.btReconnect(enabled, interval) }
    suspend fun fetchSources() = io { client.sources() }
    suspend fun toggleSource(id: String, enable: Boolean) = notify { client.sourceToggle(id, enable) }
    suspend fun fetchAudio() = io { client.audio() }
    suspend fun setAudio(output: String) = notify { client.audioSet(output) }
    suspend fun testAudio() = notify { client.audioTest() }
    suspend fun setName(name: String) = notify { client.setName(name) }.also { refreshStatus() }
    suspend fun fetchTailscale() = io { client.tailscale() }
    suspend fun setTailscale(up: Boolean) = notify { client.tailscaleSet(up) }
    suspend fun updateCheck() = io { client.updateCheck() }
    suspend fun fetchViz() = io { client.viz() }
    suspend fun vizToggle() = notify { client.vizToggle() }.also {
        delay(600)                                  // the service takes a beat
        refreshStatus()                             // the tab follows the switch
    }
    suspend fun vizEngine(engine: String, shader: String = "") = notify { client.vizEngine(engine, shader) }
    suspend fun vizPreset(name: String) = notify { client.vizPreset(name) }
    suspend fun vizScale(scale: String) = notify { client.vizScale(scale) }
    suspend fun vizNormalize(norm: VizNorm) = notify { client.vizNormalize(norm) }

    suspend fun lmsRadio() = list { client.lmsRadio() }
    suspend fun lmsRadioBrowse(verb: String, itemId: String) = list { client.lmsRadioBrowse(verb, itemId) }
    suspend fun lmsRadioSearch(q: String) = list { client.lmsRadioSearch(q) }
    suspend fun lmsFavorites(itemId: String = "") = list { client.lmsFavorites(itemId) }
    suspend fun tidalBrowse(itemId: String, search: String = "") = list { client.tidalBrowse(itemId, search) }
    suspend fun lmsFavAdd(url: String, title: String, icon: String): Boolean {
        val ok = io { client.lmsFavAdd(url, title, icon) }?.ok == true
        if (ok) postNotice(R.string.radio_fav_added, Tone.Good) else postNotice(R.string.load_failed, Tone.Danger)
        return ok
    }

    /**
     * LMS removes by position, so the list is read again first: somebody else may
     * have changed it in the meantime. [id] is for what sits deeper, in a folder.
     */
    suspend fun lmsFavRemove(url: String, id: String = ""): Boolean {
        val same = lmsFavorites()?.takeIf { it.error.isEmpty() }?.items
            ?.filter { it.url.isNotEmpty() && stationKey(it.url) == stationKey(url) }?.map { it.id }
        val ids = same?.ifEmpty { listOf(id).filter { it.isNotEmpty() } }
        // from the end: the positions before it stay as they were
        val ok = ids != null && ids.reversed().all { i -> io { client.lmsFavRemove(i) }?.ok == true }
        if (ok) postNotice(R.string.radio_fav_removed, Tone.Good) else postNotice(R.string.load_failed, Tone.Danger)
        return ok
    }

    suspend fun tidal() = io { client.tidal() }
    suspend fun tidalInstall() = io { client.tidalInstall() }
    suspend fun tidalAuthStart() = io { client.tidalAuthStart() }
    suspend fun tidalAuthStatus(code: String) = io { client.tidalAuthStatus(code) }
    suspend fun tidalShow(show: Boolean) = io { client.tidalShow(show) }.also { refreshStatus() }
    suspend fun tidalForget(id: String) = io { client.tidalForget(id) }.also { refreshStatus() }

    /** LMS artwork through the panel: LMS's own port is often out of reach. A path
     *  on the device: lists outlive the address they were read from. */
    private fun artPath(path: String): String =
        if (path.isBlank()) "" else "/api/lms/art?path=" + URLEncoder.encode(path, "UTF-8")

    /** The cover of the current LMS track; [title] only makes the URL change with it. */
    fun coverUrl(playerId: String, title: String): String = baseUrl + artPath(
        "/music/current/cover.jpg?player=" + URLEncoder.encode(playerId, "UTF-8") +
            "&_t=" + URLEncoder.encode(title, "UTF-8"),
    )

    private suspend fun list(block: suspend () -> LmsList): LmsList? =
        io(block)?.let { l -> l.copy(items = l.items.map { it.copy(icon = artPath(it.icon)) }) }

    private suspend fun <T> io(block: suspend () -> T): T? =
        withContext(Dispatchers.IO) { runCatching { block() }.getOrNull() }

    /** io() that also shows the reply's localized message, or that there was none. */
    private suspend fun notify(quiet: Boolean = false, block: suspend () -> OkMessage): OkMessage? {
        val r = io(block)
        if (r != null) postNotice(r.message, if (r.ok) Tone.Good else Tone.Danger)
        else if (!quiet) postNotice(R.string.load_failed, Tone.Danger)
        return r
    }

    fun close() {
        client.close()
        scope.cancel()
    }

    // Last: the work starts on another thread at once and uses the fields above.
    init {
        setActive(true)
    }
}
