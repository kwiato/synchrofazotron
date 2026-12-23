package pl.synchrofazotron.ui.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import pl.synchrofazotron.R
import pl.synchrofazotron.core.Notice
import pl.synchrofazotron.core.PanelSession
import pl.synchrofazotron.core.Tone
import pl.synchrofazotron.core.jellyfin.Jellyfin
import pl.synchrofazotron.core.net.LmsItem
import pl.synchrofazotron.core.net.LmsList
import pl.synchrofazotron.core.net.PluginInfo
import pl.synchrofazotron.core.net.TuneIn
import pl.synchrofazotron.core.net.flag
import pl.synchrofazotron.core.net.stationKey
import pl.synchrofazotron.core.net.str
import pl.synchrofazotron.core.play.PhonePlayer
import pl.synchrofazotron.core.prefs.DeviceStore
import pl.synchrofazotron.core.prefs.PhoneFavorite
import pl.synchrofazotron.ui.components.SegTabs
import pl.synchrofazotron.ui.theme.Spacing

const val JELLYFIN = "jellyfin"

/** Where the device answers now, for the pictures it serves ("/…" in a list). */
val LocalDeviceUrl = compositionLocalOf { "" }

/** The app's language, for strings that travel with a plugin. */
@Composable
fun appLang(): String = if (LocalConfiguration.current.locales[0].language == "pl") "pl" else "en"

/** A plugin's reply -> what to say: its message key in its own words. */
fun PluginInfo.reply(lang: String, r: JsonObject?, fallback: String = "conn_error"): Pair<String, Tone> {
    val key = r?.str("message").orEmpty().ifEmpty { fallback }
    val tone = when {
        r?.flag("ok") == true -> Tone.Good
        key == "sandbox" -> Tone.Warn       // a test panel: nothing was really sent
        else -> Tone.Danger
    }
    return text(lang, key) to tone
}

/**
 * What can be browsed for one place to play. Lives above the screens, so a trip
 * to the settings and back finds each list where it was left.
 */
abstract class Libraries {
    var radioMode by mutableStateOf("browse")
    abstract val radio: Library
    abstract val radioSearch: Library
    abstract val favorites: Library
    abstract val radioActions: RowActions
    abstract val favoriteActions: RowActions
    abstract val jellyfin: Library

    /** What is in the favorites ([stationKey]s), for the hearts in the lists. */
    protected var hearts by mutableStateOf(emptySet<String>())
    protected fun hearted(item: LmsItem) = item.fav?.let { stationKey(it.url) in hearts } == true

    /** Keeps the hearts right while a list with them is on screen. */
    abstract suspend fun watchHearts()

    /** Signed in or out: what was read belongs to somebody else. */
    open fun forgetJellyfin() {
        jellyfin.browse.clear()
        jellyfin.search("")
    }
}

/** Playing here: TuneIn, stations kept on the phone, Jellyfin with its own login. */
class PhoneLibraries(
    private val phone: PhonePlayer,
    private val jellyfinClient: Jellyfin,
    private val store: DeviceStore,
    private val scope: CoroutineScope,
) : Libraries() {

    override val radio = Library(scope, browse = { path, _ -> level(path) { TuneIn.root() } })
    override val radioSearch = Library(
        scope,
        browse = { _, _ -> LmsList() },
        find = { q, path -> level(path) { TuneIn.search(q) } },
    )
    override val favorites = Library(
        scope,
        browse = { _, _ ->
            LmsList(
                items = store.favorites.first().map {
                    LmsItem(title = it.title, icon = it.icon, url = it.url, id = it.url, playable = true)
                },
            )
        },
    )

    private suspend fun level(path: List<LmsItem>, root: suspend () -> LmsList?): LmsList? {
        val top = path.lastOrNull() ?: return root()
        return TuneIn.browse(top.url)
    }

    override val radioActions = RowActions(
        onPlay = { phone.playStation(it.url, it.title, it.icon) },
        hearted = ::hearted,
        onHeart = { item ->
            item.fav?.let { f ->
                val remove = hearted(item)
                scope.launch {
                    if (remove) store.removeFavorite(f.url) else store.addFavorite(PhoneFavorite(f.url, f.title, f.icon))
                    favorites.browse.clear()
                    said(remove)
                }
            }
        },
    )
    override val favoriteActions = RowActions(
        onPlay = { phone.playStation(it.url, it.title, it.icon) },
        hearted = { true },
        onHeart = {
            scope.launch {
                store.removeFavorite(it.url)
                favorites.browse.refresh()
                said(removed = true)
            }
        },
    )

    private fun said(removed: Boolean) =
        phone.show(Notice(res = if (removed) R.string.radio_fav_removed else R.string.radio_fav_added, tone = Tone.Good))

    override suspend fun watchHearts() = store.favorites.collect { l -> hearts = l.map { stationKey(it.url) }.toSet() }

    override val jellyfin = ownJellyfin(jellyfinClient, scope)
}

/** The library of the person with the phone, wherever it is going to play. */
private fun ownJellyfin(client: Jellyfin, scope: CoroutineScope) = Library(
    scope,
    browse = { path, start -> client.browse(path.lastOrNull()?.itemId ?: "root", start) },
    find = { q, path ->
        val top = path.lastOrNull()
        if (top == null) client.search(q) else client.browse(top.itemId, 0)
    },
)

/**
 * Playing on a device at home: radio, TIDAL and the household's Jellyfin go
 * through its panel; one's own Jellyfin is read from the phone.
 */
class DeviceLibraries(
    private val session: PanelSession,
    private val scope: CoroutineScope,
    jellyfinClient: Jellyfin,
    private val store: DeviceStore,
) : Libraries() {

    /** Whose Jellyfin is on screen: own | home. */
    var jellyfinMode by mutableStateOf("own")
    override val jellyfin = ownJellyfin(jellyfinClient, scope)

    // --- radio: TuneIn from the phone, or through LMS when it is out of reach.
    // An item knows where it came from: a TuneIn one has a URL, an LMS one an id.
    override val radio = Library(scope, browse = { path, _ -> radioLevel(path) { TuneIn.root() ?: session.lmsRadio() } })
    override val radioSearch = Library(
        scope,
        browse = { _, _ -> LmsList() },
        find = { q, path ->
            radioLevel(path, verb = "search") { TuneIn.search(q) ?: session.lmsRadioSearch(q) }
        },
    )
    override val favorites = Library(
        scope,
        browse = { path, _ -> session.lmsFavorites(path.lastOrNull()?.id.orEmpty()) },
    )

    private suspend fun radioLevel(path: List<LmsItem>, verb: String = "", root: suspend () -> LmsList?): LmsList? {
        val top = path.lastOrNull() ?: return root()?.let { it.copy(items = it.items.map { i -> i.withVerb(it.verb) }) }
        if (top.url.isNotEmpty()) return TuneIn.browse(top.url)
        // deeper folders inherit the verb of the one they were opened from
        val v = top.verb.ifEmpty { verb }
        return session.lmsRadioBrowse(v, top.itemId)?.let { l -> l.copy(items = l.items.map { it.withVerb(v) }) }
    }

    private fun LmsItem.withVerb(v: String) = if (verb.isEmpty() && v.isNotEmpty()) copy(verb = v) else this

    override val radioActions = RowActions(
        onPlay = { if (it.url.isNotEmpty()) session.playUrl(it.url, it.title) else session.playRadio(it.verb, it.itemId) },
        hearted = ::hearted,
        onHeart = ::heart,
    )
    override val favoriteActions = RowActions(
        onPlay = { session.playFavorite(it.id, it.url, it.title) },
        hearted = { true },
        onHeart = { scope.launch { remove(it.url, it.id); favorites.browse.refresh() } },
    )

    override suspend fun watchHearts() {
        val before = hearts
        val l = session.lmsFavorites()?.takeIf { it.error.isEmpty() } ?: return
        // tapped while the list was on its way: the tap knows better
        if (hearts === before) hearts = l.items.filter { it.url.isNotEmpty() }.map { stationKey(it.url) }.toSet()
    }

    /** The heart changes under the finger; it goes back if the device refused. */
    private fun heart(item: LmsItem) {
        val f = item.fav ?: return
        val key = stationKey(f.url)
        val remove = key in hearts
        hearts = if (remove) hearts - key else hearts + key
        scope.launch {
            if (remove) {
                if (!remove(f.url)) hearts = hearts + key
            } else if (session.lmsFavAdd(f.url, f.title, f.icon)) {
                // a station is also this person's, to have it away from home
                if (f.url.startsWith("http")) {
                    store.addFavorite(PhoneFavorite(f.url, f.title, f.icon.takeIf { it.startsWith("http") }.orEmpty()))
                }
            } else hearts = hearts - key
            favorites.browse.clear()        // read again on the next visit
        }
    }

    /** Out of the device's list and out of this person's, as it went in. */
    private suspend fun remove(url: String, id: String = ""): Boolean {
        val ok = session.lmsFavRemove(url, id)
        if (ok) { store.removeFavorite(url); hearts = hearts - stationKey(url) }
        return ok
    }

    // --- TIDAL: one tree inside LMS. Its search is a node of the root menu,
    // hidden from the list and used by the box on top.
    private var tidalSearchId = ""

    val tidal = Library(
        scope,
        browse = { path, _ -> tidalLevel(path.lastOrNull()?.itemId.orEmpty()) },
        find = { q, path ->
            val top = path.lastOrNull()
            if (top != null) tidalLevel(top.itemId) else {
                // typing can outrun the first look at the root menu
                if (tidalSearchId.isEmpty()) tidalLevel("")
                if (tidalSearchId.isEmpty()) null else session.tidalBrowse(tidalSearchId, q)
            }
        },
    )
    val tidalActions = RowActions(
        onPlay = { session.playTidal(it.itemId) },
        onPlayAll = { session.playTidal(it.itemId) },
        hearted = ::hearted,
        onHeart = ::heart,
    )

    private suspend fun tidalLevel(itemId: String): LmsList? {
        val l = session.tidalBrowse(itemId) ?: return null
        if (itemId.isEmpty()) l.items.firstOrNull { it.searchable }?.let { tidalSearchId = it.itemId }
        return l.copy(items = l.items.filterNot { it.searchable })
    }

    // --- the household's Jellyfin (plugin)
    val homeJellyfin = Library(
        scope,
        browse = { path, start ->
            val node = path.lastOrNull()?.itemId ?: "root"
            jellyfinItems(session.pluginList(JELLYFIN, "/browse", mapOf("node" to node, "start" to "$start")))
        },
        find = { q, path ->
            val top = path.lastOrNull()
            jellyfinItems(
                if (top == null) session.pluginList(JELLYFIN, "/search", mapOf("q" to q))
                else session.pluginList(JELLYFIN, "/browse", mapOf("node" to top.itemId, "start" to "0")),
            )
        },
    )

    override fun forgetJellyfin() {
        super.forgetJellyfin()
        homeJellyfin.browse.clear()
        homeJellyfin.search("")
    }

    private fun jellyfinItems(l: LmsList?) = l?.copy(
        items = l.items.map {
            it.copy(
                // "Album · Artist · 1997" reads better on two lines
                title = it.title.substringBefore(" · "),
                subtitle = it.title.substringAfter(" · ", ""),
                icon = if (it.art.isEmpty()) "" else "/api/p/$JELLYFIN/art?id=${it.art}",
            )
        },
    )
}

@Composable
fun RadioTab(lib: Libraries, active: Boolean) {
    LaunchedEffect(lib, active) { if (active) lib.watchHearts() }
    Column(Modifier.fillMaxSize()) {
        SegTabs(
            items = listOf(
                "browse" to stringResource(R.string.radio_browse),
                "search" to stringResource(R.string.radio_search),
                "fav" to stringResource(R.string.radio_favorites),
            ),
            active = lib.radioMode,
            onChange = { lib.radioMode = it },
            compact = true,
            modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.xs3),
        )
        when (lib.radioMode) {
            "browse" -> LibraryPane(lib.radio, active, stringResource(R.string.radio_browse), lib.radioActions)
            "search" -> LibraryPane(
                lib.radioSearch, active, stringResource(R.string.radio_search), lib.radioActions,
                searchHint = stringResource(R.string.radio_search_hint),
                idle = { EmptyState(Icons.Filled.Search, stringResource(R.string.radio_search_start)) },
            )
            else -> LibraryPane(
                lib.favorites, active, stringResource(R.string.radio_favorites), lib.favoriteActions,
                emptyText = stringResource(R.string.radio_fav_empty),
            )
        }
    }
}

@Composable
fun TidalTab(lib: DeviceLibraries, active: Boolean) {
    LaunchedEffect(lib, active) { if (active) lib.watchHearts() }
    LibraryPane(
        lib.tidal, active, stringResource(R.string.tidal_head), lib.tidalActions,
        searchHint = stringResource(R.string.tidal_search_hint),
    )
}

/**
 * Jellyfin on a device. One's own library comes first: the phone reads it and
 * hands the device a queue. The household's one, signed in on the device, is the
 * second choice, or the only one for a guest without an account ([own] = false).
 */
@Composable
fun JellyfinTab(
    session: PanelSession,
    lib: DeviceLibraries,
    client: Jellyfin,
    own: Boolean,
    plugin: PluginInfo?,
    active: Boolean,
    onOpenSettings: () -> Unit,
) = Column(Modifier.fillMaxSize()) {
    if (own && plugin != null) {
        SegTabs(
            items = listOf(
                "own" to stringResource(R.string.jf_own),
                "home" to stringResource(R.string.jf_home),
            ),
            active = lib.jellyfinMode,
            onChange = { lib.jellyfinMode = it },
            compact = true,
            modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.xs3),
        )
    }
    if (own && (plugin == null || lib.jellyfinMode == "own")) {
        val texts = jellyfinTexts()
        JellyfinPane(lib.jellyfin, active, { texts[it] ?: it }, onOpenSettings) { node, from ->
            session.playQueue {
                val tracks = client.tracks(node).orEmpty()
                client.forDevice(tracks, tracks.indexOfFirst { it.id == from }.coerceAtLeast(0))
            }
        }
    } else if (plugin != null) {
        HomeJellyfin(session, lib, plugin, active, onOpenSettings)
    }
}

/** The plugin's words, the plugin plays. */
@Composable
private fun HomeJellyfin(
    session: PanelSession,
    lib: DeviceLibraries,
    plugin: PluginInfo,
    active: Boolean,
    onOpenSettings: () -> Unit,
) {
    val lang = appLang()
    JellyfinPane(lib.homeJellyfin, active, { plugin.text(lang, it) }, onOpenSettings) { node, from ->
        session.playPlugin(
            JELLYFIN,
            buildJsonObject { put("node", node); put("from", from) },
        ) { plugin.reply(lang, it, if (it == null) "conn_error" else "play_fail") }
    }
}

/** Jellyfin on this phone. */
@Composable
fun PhoneJellyfinTab(phone: PhonePlayer, lib: Libraries, active: Boolean, onOpenSettings: () -> Unit) {
    val texts = jellyfinTexts()
    JellyfinPane(lib.jellyfin, active, { texts[it] ?: it }, onOpenSettings, phone::playMusic)
}

/** The plugin's message keys in the app's own words. */
@Composable
fun jellyfinTexts(): Map<String, String> = mapOf(
    "tab" to stringResource(R.string.jf_head),
    "not_configured" to stringResource(R.string.jf_not_configured),
    "not_configured_sub" to stringResource(R.string.jf_not_configured_sub),
    "open_settings" to stringResource(R.string.jf_open_settings),
    "search_ph" to stringResource(R.string.jf_search_hint),
    "latest" to stringResource(R.string.jf_latest),
    "artists" to stringResource(R.string.jf_artists),
    "albums" to stringResource(R.string.jf_albums),
    "playlists" to stringResource(R.string.jf_playlists),
    "h_artists" to stringResource(R.string.jf_artists),
    "h_albums" to stringResource(R.string.jf_albums),
    "h_tracks" to stringResource(R.string.jf_tracks),
    "bad_server" to stringResource(R.string.jf_bad_server),
    "auth_fail" to stringResource(R.string.jf_auth_fail),
    "unreachable" to stringResource(R.string.jf_unreachable),
    "server_error" to stringResource(R.string.jf_server_error),
)

@Composable
private fun JellyfinPane(
    library: Library,
    active: Boolean,
    t: (String) -> String,
    onOpenSettings: () -> Unit,
    play: (node: String, from: String) -> Unit,
) {
    LaunchedEffect(active) { if (active) library.browse.ensureLoaded() }
    val level = library.current.top
    if (level?.failed == true && level.message == "not_configured") {
        EmptyState(Icons.Filled.LibraryMusic, t("not_configured"), t("not_configured_sub")) {
            Button(onClick = onOpenSettings) { Text(t("open_settings")) }
        }
        return
    }
    LibraryPane(
        library, active, t("tab"),
        RowActions(
            // a track plays from itself to the end of its album / playlist
            onPlay = { if (it.ctx.isEmpty()) play(it.itemId, "") else play(it.ctx, it.itemId.substringAfter(':')) },
            onPlayAll = { play(it.itemId, "") },
        ),
        searchHint = t("search_ph"),
        failedText = { if (it.isEmpty()) "" else t(it) },
        titleOf = { if (it.root || it.header) t(it.title) else it.title },
    )
}
