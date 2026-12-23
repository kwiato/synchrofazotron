package pl.synchrofazotron.core.prefs

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import pl.synchrofazotron.core.net.Found
import pl.synchrofazotron.core.net.Hello
import pl.synchrofazotron.core.net.findDevice
import pl.synchrofazotron.core.net.stationKey

private val Context.dataStore by preferencesDataStore(name = "synchrofazotron")

private const val PHONE = "phone"

/** A station this person likes; kept on the phone, whatever plays it. */
@Serializable
data class PhoneFavorite(val url: String, val title: String, val icon: String = "")

/**
 * A device the app has successfully talked to. [url] is the address it was added
 * with and its key here; where it answers now can be another one, see [routes].
 */
@Serializable
data class KnownDevice(
    val name: String,
    val url: String,
    /** The device's own id; empty until a panel 0.72+ tells it. */
    val id: String = "",
    val lan: String = "",
    val tailscale: String = "",
    /** Where it answered last. */
    val last: String = "",
) {
    val address: String get() = last.ifEmpty { url }

    /** The home network first: Tailscale is a detour there. */
    val routes: List<String> get() = listOf(lan, tailscale, url).filter { it.isNotEmpty() }.distinct()

    suspend fun find(): Found? = findDevice(routes, id)

    fun with(h: Hello?, address: String) =
        if (h == null) copy(last = address)
        else copy(name = h.name.ifEmpty { name }, id = h.id, lan = h.lan, tailscale = h.tailscale, last = address)
}

/**
 * Local, per-app persistence: the selected device base URL plus the
 * known-devices list the picker shows (most recent first, capped small —
 * mirrors the SPA's `knownDevices` in localStorage). Language and theme
 * join in later slices.
 */
class DeviceStore(private val context: Context) {

    private val baseKey = stringPreferencesKey("base_url")
    private val themeKey = stringPreferencesKey("theme")
    private val tabKey = stringPreferencesKey("panel_tab")
    private val targetKey = stringPreferencesKey("target")
    private val favoritesKey = stringPreferencesKey("phone_favorites")
    private val knownKey = stringPreferencesKey("known_devices")
    private val json = Json { ignoreUnknownKeys = true }

    val baseUrl: Flow<String?> = context.dataStore.data.map { it[baseKey] }

    /** "system" | "mono-light" | "mono-dark" | "neon". */
    val theme: Flow<String> = context.dataStore.data.map { it[themeKey] ?: "system" }

    /** The main tab used last, reopened on the next start. */
    val panelTab: Flow<String> = context.dataStore.data.map { it[tabKey] ?: "radio" }

    suspend fun setPanelTab(id: String) {
        context.dataStore.edit { it[tabKey] = id }
    }

    class Saved(
        val baseUrl: String?,
        val theme: String,
        val tab: String,
        val onPhone: Boolean,
        val known: List<KnownDevice>,
    )

    /** What the first frame needs, in one read. */
    suspend fun snapshot(): Saved =
        context.dataStore.data.first().let {
            Saved(it[baseKey], it[themeKey] ?: "system", it[tabKey] ?: "radio", it[targetKey] == PHONE, decode(it))
        }

    /** Plays on this phone; the device chosen before stays remembered. */
    val onPhone: Flow<Boolean> = context.dataStore.data.map { it[targetKey] == PHONE }

    suspend fun playOnPhone() {
        context.dataStore.edit { it[targetKey] = PHONE }
    }

    /** Plays on the device at [url]. */
    suspend fun setBaseUrl(url: String) {
        context.dataStore.edit { it[baseKey] = url; it.remove(targetKey) }
    }

    // --- favorite stations ---------------------------------------------------
    // These belong to the person with the phone. A device keeps a list of its
    // own, shared by the household: a star given there lands on both, but the
    // device's list is not copied here, or a guest would leave with it.

    val favorites: Flow<List<PhoneFavorite>> = context.dataStore.data.map(::favs)

    private fun favs(prefs: Preferences): List<PhoneFavorite> =
        prefs[favoritesKey]?.let {
            runCatching { json.decodeFromString<List<PhoneFavorite>>(it) }.getOrNull()
        } ?: emptyList()

    suspend fun addFavorite(f: PhoneFavorite) = editFavorites { old -> old.without(f.url) + f }

    suspend fun removeFavorite(url: String) = editFavorites { it.without(url) }

    private fun List<PhoneFavorite>.without(url: String) = stationKey(url).let { k -> filter { stationKey(it.url) != k } }

    private suspend fun editFavorites(change: (List<PhoneFavorite>) -> List<PhoneFavorite>) {
        context.dataStore.edit { it[favoritesKey] = json.encodeToString(change(favs(it))) }
    }

    suspend fun setTheme(value: String) {
        context.dataStore.edit { it[themeKey] = value }
    }

    suspend fun clear() {
        context.dataStore.edit { it.remove(baseKey) }
    }

    // --- known devices ----------------------------------------------------
    private fun decode(prefs: Preferences): List<KnownDevice> =
        prefs[knownKey]?.let {
            runCatching { json.decodeFromString<List<KnownDevice>>(it) }.getOrNull()
        } ?: emptyList()

    val knownDevices: Flow<List<KnownDevice>> = context.dataStore.data.map(::decode)

    /** Saves a device that has just answered at [url]. Returns its key: the same
     *  device may be known already, under another address. */
    suspend fun rememberDevice(name: String, url: String, hello: Hello? = null): String {
        var key = url
        editDevices { old ->
            val same = old.firstOrNull { (hello != null && it.id == hello.id) || it.url == url }
            val now = (same ?: KnownDevice(name, url)).copy(name = name).with(hello, url)
            key = now.url
            listOf(now) + old.filter { it.url != now.url }
        }
        return key
    }

    /** What the device at [key] said about itself, and where it said it. */
    suspend fun learn(key: String, found: Found) = editDevices { old ->
        val now = (old.firstOrNull { it.url == key } ?: KnownDevice(found.hello?.name ?: key, key))
            .with(found.hello, found.address)
        // saved twice, by its local and its Tailscale address: one is enough
        val rest = old.filter { it.url == key || now.id.isEmpty() || it.id != now.id }
        if (rest.any { it.url == key }) rest.map { if (it.url == key) now else it } else listOf(now) + rest
    }

    suspend fun device(key: String): KnownDevice =
        decode(context.dataStore.data.first()).firstOrNull { it.url == key } ?: KnownDevice(key, key)

    private suspend fun editDevices(change: (List<KnownDevice>) -> List<KnownDevice>) {
        context.dataStore.edit { it[knownKey] = json.encodeToString(change(decode(it)).take(6)) }
    }

    suspend fun forgetDevice(url: String) {
        editDevices { old -> old.filter { it.url != url } }
    }
}
