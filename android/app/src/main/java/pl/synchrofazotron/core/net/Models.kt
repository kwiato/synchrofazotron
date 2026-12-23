package pl.synchrofazotron.core.net

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Subset of GET /api/status we render in Slice 0. Unknown keys are ignored by
 * the Json config, so the full payload deserializes fine as this grows.
 */
@Serializable
data class StatusResponse(
    @SerialName("device_name") val deviceName: String = "",
    val lang: String = "en",
    @SerialName("wifi_ssid") val wifiSsid: String = "",
    @SerialName("pair_seconds_left") val pairSecondsLeft: Int = 0,
    @SerialName("bt_powered") val btPowered: Boolean = false,
    @SerialName("lms_playerid") val lmsPlayerId: String = "",
    val connected: List<ConnectedDevice> = emptyList(),
    val sources: List<Source> = emptyList(),
    @SerialName("playing_count") val playingCount: Int = 0,
    // Tab visibility: TIDAL needs a connected account, the visualizer hides
    // while it is switched off (its switch stays in the settings).
    @SerialName("tidal_tab") val tidalTab: Boolean = false,
    @SerialName("viz_tab") val vizTab: Boolean = true,
)

@Serializable
data class ConnectedDevice(val mac: String = "", val name: String = "")

@Serializable
data class Source(
    val name: String = "",
    val playing: Boolean = false,
    val state: String = "",
    val detail: String = "",
    val artist: String = "",
    val id: String = "",
    val controllable: Boolean = false,
    // LMS only; duration 0 = a live stream
    val position: Double = 0.0,
    val duration: Double = 0.0,
    @SerialName("can_seek") val canSeek: Boolean = false,
    val tidal: String = "",     // the TIDAL track id, when that is what plays
    val list: ListMark? = null, // there is something before or after it
)

/** Where the current entry is on the device's list; a new [id] = a new list. */
@Serializable
data class ListMark(val id: String = "", val index: Int = 0, val count: Int = 0)

/** GET /api/list: a part of the list, from number [first] on. */
@Serializable
data class DeviceList(
    val id: String = "",
    val index: Int = 0,
    val count: Int = 0,
    val first: Int = 0,
    val items: List<Entry> = emptyList(),
) {
    /** [art]: an address, or a path on the device. */
    @Serializable
    data class Entry(
        val key: String = "",
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val art: String = "",
    )
}

/** GET /api/volume — per-source 0..100; a key is absent when not controllable. */
@Serializable
data class VolumeState(
    val volumes: Map<String, Int> = emptyMap(),
)

/** Reply to POST /api/volume; [value] = the level after the change. */
@Serializable
data class VolumeResult(val ok: Boolean = false, val value: Int? = null)

/** Sliver of GET /api/i18n: the display name (the picker labels a freshly
 *  connected device with it) plus the few facts the settings show. The strings
 *  in it are not used, the app has its own. */
@Serializable
data class I18nInfo(
    val device: String = "",
    val version: String = "",
    val player: String = "",
    @SerialName("lms_port") val lmsPort: Int = 9000,
)

/**
 * Reply to POST /api/control: whether the source was seen doing it, and the
 * state read back afterwards. Panels before 0.71 send only [ok].
 */
@Serializable
data class ControlResult(
    val ok: Boolean = false,
    val confirmed: Boolean? = null,
    val sources: List<Source>? = null,
)

@Serializable
data class ControlRequest(val source: String, val action: String)

@Serializable
data class VolumeRequest(
    val source: String,
    val value: Int? = null,
    val delta: Int? = null,
)

/** Generic mutating-endpoint envelope. Branch on [ok]; [message] is device-
 *  localized display text, used only as a detail line. */
@Serializable
data class OkMessage(val ok: Boolean = false, val message: String = "")

// --- Wi-Fi ---------------------------------------------------------------
@Serializable
data class WifiInfo(
    val iface: String = "",
    val current: WifiCurrent? = null,
    val saved: List<WifiSaved> = emptyList(),
    @SerialName("free_slots") val freeSlots: Int = 0,
    val hostname: String = "",
    @SerialName("tailscale_ip") val tailscaleIp: String = "",
)

@Serializable
data class WifiCurrent(val ssid: String = "", val signal: Int? = null, val ip: String = "")

@Serializable
data class WifiSaved(val slot: Int = 0, val ssid: String = "", val keymgr: String = "")

@Serializable
data class WifiScan(val networks: List<WifiNetwork> = emptyList())

@Serializable
data class WifiNetwork(val ssid: String = "", val signal: Int = 0)

@Serializable
data class WifiAddRequest(val ssid: String, val key: String)

@Serializable
data class SlotRequest(val slot: Int)

// --- Bluetooth -----------------------------------------------------------
@Serializable
data class BtInfo(
    val paired: List<BtDevice> = emptyList(),
    val reconnect: BtReconnect = BtReconnect(),
)

@Serializable
data class BtDevice(val mac: String = "", val name: String = "", val connected: Boolean = false)

@Serializable
data class BtReconnect(val enabled: Boolean = false, val interval: Int = 45)

@Serializable
data class MacRequest(val mac: String)

@Serializable
data class PairResponse(val ok: Boolean = false, val seconds: Int = 0)

// --- Sources (services behind Bluetooth / AirPlay / LMS / Spotify) --------
@Serializable
data class SourcesState(val sources: List<SourceGroup> = emptyList())

@Serializable
data class SourceGroup(
    val id: String = "",
    val label: String = "",
    val installed: Boolean = false,
    val enabled: Boolean = false,
    val services: List<ServiceState> = emptyList(),
)

@Serializable
data class ServiceState(val name: String = "", val active: Boolean = false)

// --- Plugins -------------------------------------------------------------
/** GET /api/plugins. [dev] = sandbox panel: nothing can be installed. */
@Serializable
data class PluginsState(val plugins: List<PluginInfo> = emptyList(), val dev: Boolean = false)

@Serializable
data class PluginCatalog(val ok: Boolean = false, val plugins: List<PluginInfo> = emptyList())

@Serializable
data class PluginJob(val running: Boolean = false, val failed: Boolean = false)

/**
 * A plugin's manifest. Its strings travel with it (i18n -> language -> key), so
 * a plugin screen here says exactly what the web one does. Both text blocks are
 * raw JSON: one odd third-party manifest must not break the whole list.
 */
@Serializable
data class PluginInfo(
    val id: String = "",
    val name: String = "",
    val version: String = "",
    val description: JsonObject = JsonObject(emptyMap()),
    val i18n: JsonObject = JsonObject(emptyMap()),
    val ui: PluginUi = PluginUi(),
    val error: String = "",
) {
    /** Plugin string in [lang], English filling the holes, else the key. */
    fun text(lang: String, key: String): String =
        (i18n[lang] as? JsonObject)?.str(key)?.ifEmpty { null }
            ?: (i18n["en"] as? JsonObject)?.str(key)?.ifEmpty { null }
            ?: key

    fun about(lang: String): String = description.str(lang).ifEmpty { description.str("en") }
}

@Serializable
data class PluginUi(val settings: Boolean = false, val tab: Boolean = false)

// Reading a plugin's free-form JSON answers.
fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
fun JsonObject.flag(key: String): Boolean? = str(key).toBooleanStrictOrNull()

// --- Audio ---------------------------------------------------------------
@Serializable
data class AudioState(
    val output: String = "",
    val running: String = "",
    val overlay: String = "",
    val cards: Map<String, Boolean> = emptyMap(),
    @SerialName("hdmi_connected") val hdmiConnected: Boolean = false,
    @SerialName("bridge_active") val bridgeActive: Boolean = false,
    @SerialName("reboot_required") val rebootRequired: Boolean = false,
)

@Serializable
data class OutputRequest(val output: String)

// --- System / Tailscale / updates ---------------------------------------
@Serializable
data class TailscaleState(val installed: Boolean = false, val active: Boolean = false, val ip: String = "")

@Serializable
data class UpdateState(val running: Boolean = false, val failed: Boolean = false)

@Serializable
data class UpdateCheck(
    val ok: Boolean = false,
    @SerialName("update_available") val updateAvailable: Boolean = false,
)

@Serializable
data class NameRequest(val name: String)

@Serializable
data class UpRequest(val up: Boolean)

// --- Visualizer ----------------------------------------------------------
@Serializable
data class VizState(
    val installed: Boolean = false,
    val active: Boolean = false,
    val enabled: Boolean = false,
    @SerialName("hdmi_connected") val hdmiConnected: Boolean = true,
    val preset: String = "",
    val engine: String = "cava",
    val shader: String = "",
    val scale: String = "",
    val scales: List<String> = emptyList(),
    @SerialName("glsl_available") val glslAvailable: Boolean = false,
    @SerialName("glsl_error") val glslError: String = "",
    val presets: List<VizPreset> = emptyList(),
    val shaders: List<VizShader> = emptyList(),
    val norm: VizNorm? = null,
)

// No defaults here: this goes back to the panel as a whole, and fields equal to
// their default are left out when encoding.
@Serializable
data class VizNorm(val custom: Boolean, val cava: NormCava, val glsl: NormGlsl)

@Serializable
data class NormCava(val autosens: Boolean, val sensitivity: Double)

@Serializable
data class NormGlsl(@SerialName("max_boost") val maxBoost: Double, val target: Double)

@Serializable
data class VizPreset(val id: String = "", val label: String = "")

@Serializable
data class VizShader(val id: String = "", val label: String = "")

@Serializable
data class VizPresetRequest(val name: String)

@Serializable
data class VizEngineRequest(val engine: String, val shader: String = "")

@Serializable
data class VizScaleRequest(val scale: String)

// --- LMS radio / favorites ----------------------------------------------
@Serializable
data class LmsList(
    val title: String = "",
    val items: List<LmsItem> = emptyList(),
    val verb: String = "",
    val error: String = "",
    // plugin lists: a refusal with a message key, and the full length when paged
    val ok: Boolean = true,
    val message: String = "",
    val total: Int = 0,
)

@Serializable
data class LmsItem(
    val title: String = "",
    val icon: String = "",
    val playable: Boolean = false,
    val browsable: Boolean = false,
    @SerialName("item_id") val itemId: String = "",
    val verb: String = "",
    val id: String = "",
    val url: String = "",
    val fav: LmsFav? = null,
    val header: Boolean = false,      // a group title, not an entry
    val searchable: Boolean = false,  // TIDAL's search node
    val playall: Boolean = false,     // an album / playlist: playable as a whole
    val root: Boolean = false,        // Jellyfin: the title is a string key
    val art: String = "",             // Jellyfin: cover id
    val ctx: String = "",             // Jellyfin: the album / playlist of a track
    val subtitle: String = "",        // filled in by the app
)

@Serializable
data class LmsFav(val url: String = "", val title: String = "", val icon: String = "")

@Serializable
data class OkResp(val ok: Boolean = false, val error: String = "", val message: String = "")

@Serializable
data class RadioPlayRequest(
    val verb: String,
    @SerialName("item_id") val itemId: String,
    val add: Boolean = false,
)

@Serializable
data class PlayUrlRequest(val url: String, val title: String = "", val owner: String = "")

@Serializable
data class FavPlayRequest(
    val id: String = "",
    val url: String = "",
    val title: String = "",
    val owner: String = "",
)

// --- Who the device is, what it plays (panel 0.72+) -----------------------
/** GET /api/hello: the [id] stays when the name or the address changes. */
@Serializable
data class Hello(
    val id: String = "",
    val name: String = "",
    val version: String = "",
    val lan: String = "",
    val tailscale: String = "",
)

/**
 * A track or a station in the device's queue. [url] (it may carry access to
 * somebody's server) only ever goes to the device; it never comes back.
 */
@Serializable
data class QueueItem(
    val source: String = "",
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val duration: Double = 0.0,
    val link: String = "",      // a station: the address it was started with
    val url: String = "",
    val ext: String = "",
    val art: String = "",
)

/** GET /api/queue; empty when the device plays something it knows nothing about. */
@Serializable
data class QueueInfo(
    val owner: String = "",
    val server: String = "",
    val index: Int = 0,
    val position: Double = 0.0,
    val playing: Boolean = false,
    val items: List<QueueItem> = emptyList(),
) {
    val current: QueueItem? get() = items.getOrNull(index)
}

@Serializable
data class QueueRequest(
    val items: List<QueueItem>,
    val index: Int = 0,
    val position: Double = 0.0,
    val owner: String = "",
    val server: String = "",
)

@Serializable
data class FavAddRequest(val url: String, val title: String = "", val icon: String = "")

@Serializable
data class IdRequest(val id: String)

// --- TIDAL ---------------------------------------------------------------
@Serializable
data class TidalState(
    val available: Boolean = false,
    @SerialName("plugin_state") val pluginState: String = "",
    val show: Boolean = false,
    val accounts: List<TidalAccount> = emptyList(),
    val installing: Boolean = false,
    @SerialName("install_error") val installError: String = "",
)

@Serializable
data class TidalAccount(val id: String = "", val name: String = "")

@Serializable
data class TidalAuthStart(val ok: Boolean = false, val link: String = "", val code: String = "")

@Serializable
data class TidalAuthStatus(val done: Boolean = false, val accounts: List<TidalAccount> = emptyList())

@Serializable
data class ShowRequest(val show: Boolean)
