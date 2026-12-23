package pl.synchrofazotron.core.net

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Typed client for the Synchrofazotron panel (http://<host>:8787). The panel
 * is unauthenticated (it lives behind Tailscale/LAN).
 */
class PanelClient(address: String) {

    /** Changes when the phone goes from the home network to Tailscale or back. */
    @Volatile
    var baseUrl: String = address

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val http = HttpClient(OkHttp) {
        expectSuccess = false
        install(ContentNegotiation) { json(json) }
        install(HttpTimeout) {
            requestTimeoutMillis = 6_000
            connectTimeoutMillis = 4_000
            socketTimeoutMillis = 6_000
        }
    }

    /** Liveness probe — returns true when the panel answers "ok". */
    suspend fun health(): Boolean = runCatching {
        http.get("$baseUrl/healthz").bodyAsText().trim() == "ok"
    }.getOrDefault(false)

    /** Who answers here; null = nobody, or a panel older than 0.72. */
    suspend fun hello(): Hello? = runCatching {
        http.get("$baseUrl/api/hello").body<Hello>().takeIf { it.id.isNotEmpty() }
    }.getOrNull()

    suspend fun queue(): QueueInfo = http.get("$baseUrl/api/queue").body()

    suspend fun playQueue(q: QueueRequest): OkResp =
        http.post("$baseUrl/api/queue") {
            contentType(ContentType.Application.Json)
            setBody(q)
            slow(25_000)                    // the device first tries the track itself
        }.body()

    /** What plays before and after the current track. */
    suspend fun list(): DeviceList = http.get("$baseUrl/api/list") { slow(10_000) }.body()

    suspend fun listGo(index: Int, key: String): OkResp =
        http.post("$baseUrl/api/list/go") {
            json(buildJsonObject { put("index", index); put("key", key) })
            slow(15_000)                    // may have to start the list anew
        }.body()

    /** The device's display name (from /api/i18n), or null when unreachable. */
    suspend fun deviceName(): String? = runCatching {
        http.get("$baseUrl/api/i18n").body<I18nInfo>().device.ifBlank { null }
    }.getOrNull()

    suspend fun info(): I18nInfo = http.get("$baseUrl/api/i18n").body()

    /** GET /api/status — the main poll. */
    suspend fun status(): StatusResponse = http.get("$baseUrl/api/status").body()

    /** GET /api/volume — per-source current volume. */
    suspend fun volume(): VolumeState = http.get("$baseUrl/api/volume").body()

    /** POST /api/control — play/pause/next/prev a source. */
    suspend fun control(source: String, action: String): ControlResult =
        http.post("$baseUrl/api/control") {
            contentType(ContentType.Application.Json)
            setBody(ControlRequest(source, action))
            slow(10_000)                    // switching sources waits for the output
        }.body()

    /** POST /api/volume — absolute value or signed delta on a source. */
    suspend fun setVolume(source: String, value: Int? = null, delta: Int? = null): VolumeResult =
        http.post("$baseUrl/api/volume") {
            contentType(ContentType.Application.Json)
            setBody(VolumeRequest(source, value, delta))
        }.body()

    suspend fun seek(seconds: Double): OkResp =
        http.post("$baseUrl/api/lms/seek") { json(buildJsonObject { put("seconds", seconds) }) }.body()

    // --- Sources ---------------------------------------------------------
    suspend fun sources(): SourcesState = http.get("$baseUrl/api/sources").body()

    /** Starts / stops the services behind a source; can take a while. */
    suspend fun sourceToggle(source: String, enable: Boolean): OkMessage =
        http.post("$baseUrl/api/source/toggle") {
            json(buildJsonObject { put("source", source); put("enable", enable) })
            slow(40_000)
        }.body()

    // --- Plugins ---------------------------------------------------------
    suspend fun plugins(): PluginsState = http.get("$baseUrl/api/plugins").body()

    suspend fun pluginCatalog(): PluginCatalog =
        http.get("$baseUrl/api/plugins/catalog") { slow(15_000) }.body()

    /** [action] = install | uninstall; runs on the device, see [pluginJob]. */
    suspend fun pluginRun(action: String, id: String): OkMessage =
        http.post("$baseUrl/api/plugins/$action") {
            json(buildJsonObject { put("id", id) })
            slow(25_000)
        }.body()

    suspend fun pluginJob(): PluginJob = http.get("$baseUrl/api/plugins/job").body()

    /** GET /api/p/<id><path> — a plugin's own API, free-form JSON. */
    suspend fun pluginGet(id: String, path: String): JsonObject =
        http.get("$baseUrl/api/p/$id$path") { slow(15_000) }.body()

    suspend fun pluginPost(id: String, path: String, body: JsonObject): JsonObject =
        http.post("$baseUrl/api/p/$id$path") { json(body); slow(25_000) }.body()

    /** A plugin endpoint that answers with a list in the radio/TIDAL shape. */
    suspend fun pluginList(id: String, path: String, params: Map<String, String>): LmsList =
        http.get("$baseUrl/api/p/$id$path") {
            params.forEach { (k, v) -> parameter(k, v) }
            slow(15_000)
        }.body()

    private fun HttpRequestBuilder.json(body: JsonObject) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private fun HttpRequestBuilder.slow(ms: Long) {
        timeout { requestTimeoutMillis = ms; socketTimeoutMillis = ms }
    }

    // --- Wi-Fi -----------------------------------------------------------
    suspend fun wifi(): WifiInfo = http.get("$baseUrl/api/wifi").body()

    /** GET /api/wifi/scan — blocks up to ~25 s server-side. */
    suspend fun wifiScan(): WifiScan = http.get("$baseUrl/api/wifi/scan") {
        timeout { requestTimeoutMillis = 35_000; socketTimeoutMillis = 35_000 }
    }.body()

    suspend fun wifiAdd(ssid: String, key: String): OkMessage =
        http.post("$baseUrl/api/wifi/add") {
            contentType(ContentType.Application.Json)
            setBody(WifiAddRequest(ssid, key))
        }.body()

    suspend fun wifiRemove(slot: Int): OkMessage =
        http.post("$baseUrl/api/wifi/remove") {
            contentType(ContentType.Application.Json)
            setBody(SlotRequest(slot))
        }.body()

    /** POST /api/wifi/connect — force-switch to a saved network. The panel
     *  blocks up to ~40 s and rolls back to the previous network on failure;
     *  no answer at all usually means the switch SUCCEEDED and this client
     *  lost the device (it left our network). */
    suspend fun wifiConnect(slot: Int): OkMessage =
        http.post("$baseUrl/api/wifi/connect") {
            contentType(ContentType.Application.Json)
            setBody(SlotRequest(slot))
            timeout { requestTimeoutMillis = 60_000; socketTimeoutMillis = 60_000 }
        }.body()

    // --- Bluetooth -------------------------------------------------------
    suspend fun bt(): BtInfo = http.get("$baseUrl/api/bt").body()

    suspend fun pair(): PairResponse = http.post("$baseUrl/api/pair").body()

    /** POST /api/bt/connect — blocks up to ~25 s server-side. */
    suspend fun btConnect(mac: String): OkMessage =
        http.post("$baseUrl/api/bt/connect") {
            contentType(ContentType.Application.Json)
            setBody(MacRequest(mac))
            timeout { requestTimeoutMillis = 35_000; socketTimeoutMillis = 35_000 }
        }.body()

    suspend fun btDisconnect(mac: String): OkMessage =
        http.post("$baseUrl/api/bt/disconnect") {
            contentType(ContentType.Application.Json)
            setBody(MacRequest(mac))
        }.body()

    suspend fun btForget(mac: String): OkMessage =
        http.post("$baseUrl/api/bt/forget") {
            contentType(ContentType.Application.Json)
            setBody(MacRequest(mac))
        }.body()

    suspend fun btReconnect(enabled: Boolean, interval: Int): OkMessage =
        http.post("$baseUrl/api/bt/reconnect") {
            json(buildJsonObject { put("enabled", enabled); put("interval", interval) })
        }.body()

    // --- Audio -----------------------------------------------------------
    suspend fun audio(): AudioState = http.get("$baseUrl/api/audio").body()

    suspend fun audioSet(output: String): OkMessage =
        http.post("$baseUrl/api/audio/set") {
            contentType(ContentType.Application.Json)
            setBody(OutputRequest(output))
        }.body()

    /** POST /api/audio/test — plays a test tone, blocks up to ~15 s. */
    suspend fun audioTest(): OkMessage =
        http.post("$baseUrl/api/audio/test") {
            timeout { requestTimeoutMillis = 25_000; socketTimeoutMillis = 25_000 }
        }.body()

    // --- System ----------------------------------------------------------
    suspend fun setName(name: String): OkMessage =
        http.post("$baseUrl/api/name") {
            contentType(ContentType.Application.Json)
            setBody(NameRequest(name))
        }.body()

    suspend fun tailscale(): TailscaleState = http.get("$baseUrl/api/tailscale").body()

    suspend fun tailscaleSet(up: Boolean): OkMessage =
        http.post("$baseUrl/api/tailscale/set") {
            contentType(ContentType.Application.Json)
            setBody(UpRequest(up))
        }.body()

    suspend fun updateStatus(): UpdateState = http.get("$baseUrl/api/update").body()

    /** GET /api/update/check — compares against GitHub, blocks up to ~15 s. */
    suspend fun updateCheck(): UpdateCheck = http.get("$baseUrl/api/update/check") {
        timeout { requestTimeoutMillis = 25_000; socketTimeoutMillis = 25_000 }
    }.body()

    suspend fun updateRun(): OkMessage = http.post("$baseUrl/api/update/run").body()

    suspend fun reboot() {
        http.post("$baseUrl/api/reboot")
    }

    // --- Visualizer ------------------------------------------------------
    suspend fun viz(): VizState = http.get("$baseUrl/api/viz").body()

    suspend fun vizToggle(): OkMessage = http.post("$baseUrl/api/viz/toggle").body()

    suspend fun vizEngine(engine: String, shader: String = ""): OkMessage =
        http.post("$baseUrl/api/viz/engine") {
            contentType(ContentType.Application.Json)
            setBody(VizEngineRequest(engine, shader))
        }.body()

    suspend fun vizPreset(name: String): OkMessage =
        http.post("$baseUrl/api/viz/preset") {
            contentType(ContentType.Application.Json)
            setBody(VizPresetRequest(name))
        }.body()

    suspend fun vizScale(scale: String): OkMessage =
        http.post("$baseUrl/api/viz/scale") {
            contentType(ContentType.Application.Json)
            setBody(VizScaleRequest(scale))
        }.body()

    suspend fun vizNormalize(norm: VizNorm): OkMessage =
        http.post("$baseUrl/api/viz/normalize") {
            contentType(ContentType.Application.Json)
            setBody(norm)
        }.body()

    // --- LMS radio / favorites -------------------------------------------
    suspend fun lmsRadio(): LmsList = http.get("$baseUrl/api/lms/radio").body()

    suspend fun lmsRadioBrowse(verb: String, itemId: String): LmsList =
        http.get("$baseUrl/api/lms/radio/browse") {
            parameter("verb", verb)
            parameter("item_id", itemId)
        }.body()

    suspend fun lmsRadioSearch(q: String): LmsList =
        http.get("$baseUrl/api/lms/radio/search") { parameter("q", q) }.body()

    suspend fun lmsFavorites(itemId: String = ""): LmsList =
        http.get("$baseUrl/api/lms/favorites") { parameter("item_id", itemId) }.body()

    suspend fun lmsRadioPlay(verb: String, itemId: String, add: Boolean = false): OkResp =
        http.post("$baseUrl/api/lms/radio/play") {
            contentType(ContentType.Application.Json)
            setBody(RadioPlayRequest(verb, itemId, add))
        }.body()

    suspend fun lmsPlayUrl(url: String, title: String, owner: String): OkResp =
        http.post("$baseUrl/api/lms/playurl") {
            contentType(ContentType.Application.Json)
            setBody(PlayUrlRequest(url, title, owner))
            slow(20_000)                    // the panel checks that the stream answers
        }.body()

    suspend fun lmsFavPlay(id: String, url: String, title: String, owner: String): OkResp =
        http.post("$baseUrl/api/lms/favorites/play") {
            contentType(ContentType.Application.Json)
            setBody(FavPlayRequest(id, url, title, owner))
            slow(20_000)
        }.body()

    suspend fun lmsFavAdd(url: String, title: String, icon: String): OkResp =
        http.post("$baseUrl/api/lms/favorites/add") {
            contentType(ContentType.Application.Json)
            setBody(FavAddRequest(url, title, icon))
        }.body()

    suspend fun lmsFavRemove(id: String): OkResp =
        http.post("$baseUrl/api/lms/favorites/remove") {
            contentType(ContentType.Application.Json)
            setBody(IdRequest(id))
        }.body()

    // --- TIDAL -----------------------------------------------------------
    suspend fun tidalBrowse(itemId: String, search: String = ""): LmsList =
        http.get("$baseUrl/api/lms/tidal/browse") {
            parameter("item_id", itemId)
            if (search.isNotBlank()) parameter("search", search)
            slow(15_000)
        }.body()

    suspend fun tidalPlay(itemId: String): OkResp =
        http.post("$baseUrl/api/lms/tidal/play") {
            json(buildJsonObject { put("item_id", itemId) })
            slow(15_000)
        }.body()

    suspend fun tidal(): TidalState = http.get("$baseUrl/api/tidal").body()

    suspend fun tidalInstall(): OkResp = http.post("$baseUrl/api/tidal/install").body()

    suspend fun tidalAuthStart(): TidalAuthStart = http.post("$baseUrl/api/tidal/auth/start").body()

    suspend fun tidalAuthStatus(code: String): TidalAuthStatus =
        http.get("$baseUrl/api/tidal/auth/status") { parameter("code", code) }.body()

    suspend fun tidalShow(show: Boolean): OkResp =
        http.post("$baseUrl/api/tidal/show") {
            contentType(ContentType.Application.Json)
            setBody(ShowRequest(show))
        }.body()

    suspend fun tidalForget(id: String): OkResp =
        http.post("$baseUrl/api/tidal/forget") {
            contentType(ContentType.Application.Json)
            setBody(IdRequest(id))
        }.body()

    fun close() = http.close()
}

/**
 * Normalises whatever the user typed (host, host:port, ip, full URL) into a
 * canonical base URL: adds http://, defaults the port to 8787, trims slashes.
 */
fun normalizeBaseUrl(input: String): String {
    var h = input.trim()
    if (h.isEmpty()) return h
    if (!h.startsWith("http://") && !h.startsWith("https://")) h = "http://$h"
    h = h.trimEnd('/')
    val afterScheme = h.substringAfter("://")
    // add the default panel port when the host part carries none
    if (!afterScheme.substringBefore('/').contains(':')) h = "$h:8787"
    return h
}
