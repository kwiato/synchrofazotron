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
import pl.synchrofazotron.core.net.str
import pl.synchrofazotron.core.play.PhonePlayer
import pl.synchrofazotron.core.prefs.DeviceStore
import pl.synchrofazotron.core.prefs.PhoneFavorite
import pl.synchrofazotron.ui.components.SegTabs
import pl.synchrofazotron.ui.theme.Spacing

const val JELLYFIN = "jellyfin"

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

    /** Signed in or out: what was read belongs to somebody else. */
    fun forgetJellyfin() {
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
        onStar = { item ->
            item.fav?.let { f ->
                scope.launch {
                    store.addFavorite(PhoneFavorite(f.url, f.title, f.icon))
                    favorites.browse.clear()
                    phone.show(Notice(res = R.string.radio_fav_added, tone = Tone.Good))
                }
            }
        },
    )
    override val favoriteActions = RowActions(
        onPlay = { phone.playStation(it.url, it.title, it.icon) },
        onRemove = {
            scope.launch {
                store.removeFavorite(it.url)
                favorites.browse.refresh()
                phone.show(Notice(res = R.string.radio_fav_removed, tone = Tone.Good))
            }
        },
    )

    override val jellyfin = Library(
        scope,
        browse = { path, start -> jellyfinClient.browse(path.lastOrNull()?.itemId ?: "root", start) },
        find = { q, path ->
            val top = path.lastOrNull()
            if (top == null) jellyfinClient.search(q) else jellyfinClient.browse(top.itemId, 0)
        },
    )
}

/** Playing on a device at home: everything goes through its panel. */
class DeviceLibraries(
    private val session: PanelSession,
    private val scope: CoroutineScope,
    private val onFavorites: suspend (List<PhoneFavorite>) -> Unit,
) : Libraries() {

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
        browse = { path, _ ->
            session.lmsFavorites(path.lastOrNull()?.id.orEmpty()).also { l ->
                // a copy for the phone, to have the same stations away from home
                if (path.isEmpty() && l != null && l.error.isEmpty()) {
                    onFavorites(
                        l.items.filter { it.playable && it.url.startsWith("http") }
                            .map { PhoneFavorite(it.url, it.title, it.icon, home = true) },
                    )
                }
            }
        },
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
        onStar = ::star,
    )
    override val favoriteActions = RowActions(
        onPlay = { session.playFavorite(it.id, it.url, it.title) },
        onRemove = { scope.launch { session.lmsFavRemove(it.id); favorites.browse.refresh() } },
    )

    private fun star(item: LmsItem) {
        val f = item.fav ?: return
        scope.launch {
            session.lmsFavAdd(f.url, f.title, f.icon)
            favorites.browse.clear()        // read again on the next visit
        }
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
        onStar = ::star,
    )

    private suspend fun tidalLevel(itemId: String): LmsList? {
        val l = session.tidalBrowse(itemId) ?: return null
        if (itemId.isEmpty()) l.items.firstOrNull { it.searchable }?.let { tidalSearchId = it.itemId }
        return l.copy(items = l.items.filterNot { it.searchable })
    }

    // --- Jellyfin (plugin)
    override val jellyfin = Library(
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

    private fun jellyfinItems(l: LmsList?) = l?.copy(
        items = l.items.map {
            it.copy(
                // "Album · Artist · 1997" reads better on two lines
                title = it.title.substringBefore(" · "),
                subtitle = it.title.substringAfter(" · ", ""),
                icon = if (it.art.isEmpty()) "" else "${session.baseUrl}/api/p/$JELLYFIN/art?id=${it.art}",
            )
        },
    )
}

@Composable
fun RadioTab(lib: Libraries, active: Boolean) {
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
fun TidalTab(lib: DeviceLibraries, active: Boolean) = LibraryPane(
    lib.tidal, active, stringResource(R.string.tidal_head), lib.tidalActions,
    searchHint = stringResource(R.string.tidal_search_hint),
)

/** Jellyfin on a device: its plugin's words, its plugin plays. */
@Composable
fun JellyfinTab(
    session: PanelSession,
    lib: Libraries,
    plugin: PluginInfo,
    active: Boolean,
    onOpenSettings: () -> Unit,
) {
    val lang = appLang()
    JellyfinPane(lib.jellyfin, active, { plugin.text(lang, it) }, onOpenSettings) { node, from ->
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
