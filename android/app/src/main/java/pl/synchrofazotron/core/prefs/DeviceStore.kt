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

private val Context.dataStore by preferencesDataStore(name = "synchrofazotron")

private const val PHONE = "phone"

/** A station to play here; [home] = copied from the device. */
@Serializable
data class PhoneFavorite(val url: String, val title: String, val icon: String = "", val home: Boolean = false)

/** A device the app has successfully talked to; url is the dedupe key. */
@Serializable
data class KnownDevice(val name: String, val url: String)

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

    class Saved(val baseUrl: String?, val theme: String, val tab: String, val onPhone: Boolean)

    /** What the first frame needs, in one read. */
    suspend fun snapshot(): Saved =
        context.dataStore.data.first().let {
            Saved(it[baseKey], it[themeKey] ?: "system", it[tabKey] ?: "radio", it[targetKey] == PHONE)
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

    // --- favorite stations, for playing without a device --------------------
    // The ones kept by the device are copied each time its list is read; the
    // ones added here are ours. LMS stays the owner of its own.

    val favorites: Flow<List<PhoneFavorite>> = context.dataStore.data.map(::favs)

    private fun favs(prefs: Preferences): List<PhoneFavorite> =
        prefs[favoritesKey]?.let {
            runCatching { json.decodeFromString<List<PhoneFavorite>>(it) }.getOrNull()
        } ?: emptyList()

    suspend fun mirrorFavorites(home: List<PhoneFavorite>) = editFavorites { old ->
        home + old.filter { f -> !f.home && home.none { it.url == f.url } }
    }

    suspend fun addFavorite(f: PhoneFavorite) = editFavorites { old -> old.filter { it.url != f.url } + f }

    suspend fun removeFavorite(url: String) = editFavorites { old -> old.filter { it.url != url } }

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

    suspend fun rememberDevice(name: String, url: String) {
        context.dataStore.edit { prefs ->
            val next = (listOf(KnownDevice(name, url)) + decode(prefs).filter { it.url != url })
                .take(6)
            prefs[knownKey] = json.encodeToString(next)
        }
    }

    suspend fun forgetDevice(url: String) {
        context.dataStore.edit { prefs ->
            prefs[knownKey] = json.encodeToString(decode(prefs).filter { it.url != url })
        }
    }
}
