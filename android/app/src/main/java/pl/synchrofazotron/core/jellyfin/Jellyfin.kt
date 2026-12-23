package pl.synchrofazotron.core.jellyfin

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import pl.synchrofazotron.core.net.LmsItem
import pl.synchrofazotron.core.net.LmsList
import pl.synchrofazotron.core.net.QueueItem
import pl.synchrofazotron.core.net.QueueRequest
import pl.synchrofazotron.core.net.str
import java.io.File
import java.util.UUID

/** [quality]: auto (original on Wi-Fi, MP3 on mobile data), original, mp3. */
@Serializable
data class JellyfinAccount(
    val server: String,
    val token: String,
    val userId: String,
    val user: String,
    val quality: String = "auto",
    /** The server's own id: a device may know the same one by another address. */
    val serverId: String = "",
)

class JellyfinTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val seconds: Double,
    val art: String,
    val ext: String = "",
)

/**
 * The phone's own connection to a Jellyfin server, for playing here. (A device
 * at home uses its plugin and its own login; web/plugins/jellyfin/plugin.py is
 * the model for this one: same lists, same nodes, same message keys.)
 *
 * Only the access token is kept, never the password, in a file that Android's
 * cloud backup leaves alone.
 */
class Jellyfin private constructor(private val app: Context) {

    companion object {
        @SuppressLint("StaticFieldLeak") // the application context
        private var instance: Jellyfin? = null

        fun get(context: Context): Jellyfin =
            instance ?: Jellyfin(context.applicationContext).also { instance = it }

        private const val PAGE = 200
        private const val MAX_TRACKS = 300
        private const val IDS_AT_ONCE = 100             // they travel in the address
        private const val FIELDS = "PrimaryImageAspectRatio,ProductionYear"
        private const val MP3_BITRATE = 192_000
        private val NODE = Regex("^(artist|album|playlist|track):([0-9a-fA-F]{32})$")

        /** 'nas:8096', 'http://nas:8096/' -> 'http://nas:8096', or '' when it is no address. */
        internal fun normalize(raw: String): String {
            val s = raw.trim().trimEnd('/')
            if (s.isEmpty()) return ""
            val full = if ("://" in s) s else "http://$s"
            val uri = runCatching { java.net.URI(full) }.getOrNull() ?: return ""
            return if (uri.scheme in setOf("http", "https") && !uri.host.isNullOrEmpty()) full else ""
        }
    }

    private class HttpError(val code: Int) : Exception("HTTP $code")

    private val file = File(app.noBackupFilesDir, "jellyfin.json")
    private val deviceFile = File(app.noBackupFilesDir, "jellyfin-device")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val http by lazy {
        HttpClient(OkHttp) {
            install(HttpTimeout) { requestTimeoutMillis = 12_000; connectTimeoutMillis = 5_000 }
        }
    }

    private val _account = MutableStateFlow(
        runCatching { json.decodeFromString<JellyfinAccount>(file.readText()) }.getOrNull(),
    )
    val account: StateFlow<JellyfinAccount?> = _account.asStateFlow()

    private val deviceId: String by lazy {
        runCatching { deviceFile.readText().trim() }.getOrNull()?.ifEmpty { null }
            ?: UUID.randomUUID().toString().replace("-", "").also { id -> runCatching { deviceFile.writeText(id) } }
    }

    // --- account ---------------------------------------------------------------

    /** Null = signed in, else a message key: bad_server, auth_fail, unreachable, server_error. */
    suspend fun login(server: String, user: String, password: String): String? {
        val base = normalize(server)
        if (base.isEmpty()) return "bad_server"
        return attempt {
            val r = http.post("$base/Users/AuthenticateByName") {
                auth(token = "")
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject { put("Username", user.trim()); put("Pw", password) }.toString())
            }.json()
            val u = r["User"] as? JsonObject
            val token = r.str("AccessToken")
            if (token.isEmpty() || u == null) throw HttpError(401)
            save(JellyfinAccount(base, token, u.str("Id"), u.str("Name"), _account.value?.quality ?: "auto"))
        }.second
    }

    suspend fun logout() {
        val a = _account.value ?: return
        save(null)
        // tell the server too; forgotten here either way
        attempt { http.post("${a.server}/Sessions/Logout") { auth(a.token) } }
    }

    suspend fun setQuality(q: String) {
        _account.value?.let { save(it.copy(quality = q)) }
    }

    private suspend fun save(a: JellyfinAccount?) {
        withContext(Dispatchers.IO) {
            if (a == null) file.delete() else file.writeText(json.encodeToString(a))
        }
        _account.value = a
    }

    // --- lists --------------------------------------------------------------------

    /** The same nodes as the plugin: root, latest, artists, albums, playlists, kind:ID. */
    suspend fun browse(node: String, start: Int): LmsList {
        if (_account.value == null) return LmsList(ok = false, message = "not_configured")
        if (node == "root") {
            return LmsList(
                items = listOf("latest", "artists", "albums", "playlists")
                    .map { LmsItem(title = it, itemId = it, browsable = true, root = true) },
            )
        }
        return list {
            val base = mapOf(
                "Recursive" to "true", "StartIndex" to "$start", "Limit" to "$PAGE",
                "SortBy" to "SortName", "SortOrder" to "Ascending",
            )
            val (kind, id) = NODE.matchEntire(node)?.destructured ?: return@list when (node) {
                "latest" -> page(get("/Items/Latest", mapOf("IncludeItemTypes" to "MusicAlbum", "Limit" to "60")))
                "artists" -> page(get("/Artists/AlbumArtists", base - "Recursive"))
                "albums" -> page(get("/Items", base + ("IncludeItemTypes" to "MusicAlbum")))
                "playlists" -> page(get("/Items", base + ("IncludeItemTypes" to "Playlist") + ("MediaTypes" to "Audio")))
                else -> LmsList()
            }
            when (kind) {
                "artist" -> page(
                    get(
                        "/Items",
                        base + mapOf(
                            "IncludeItemTypes" to "MusicAlbum", "AlbumArtistIds" to id,
                            "SortBy" to "ProductionYear,SortName", "SortOrder" to "Descending",
                        ),
                    ),
                )
                "album" -> page(get("/Items", base + albumTracks(id)), node)
                "playlist" -> page(get("/Playlists/$id/Items", mapOf("StartIndex" to "$start", "Limit" to "$PAGE")), node)
                else -> LmsList()
            }
        }
    }

    /** Artists, albums and tracks, each under a header (a string key, as in the plugin). */
    suspend fun search(q: String): LmsList = list {
        val found = items(
            get(
                "/Items",
                mapOf(
                    "searchTerm" to q, "Recursive" to "true", "Limit" to "80",
                    "IncludeItemTypes" to "MusicArtist,MusicAlbum,Audio",
                ),
            ),
        )
        LmsList(
            items = listOf("MusicArtist" to "h_artists", "MusicAlbum" to "h_albums", "Audio" to "h_tracks")
                .flatMap { (type, title) ->
                    val group = found.filter { it.str("Type") == type }.mapNotNull { row(it, "") }
                    if (group.isEmpty()) group else listOf(LmsItem(title = title, header = true)) + group
                },
        )
    }

    /** The queue for an album, playlist, artist or a single track; null = no answer. */
    suspend fun tracks(node: String): List<JellyfinTrack>? {
        val (kind, id) = NODE.matchEntire(node)?.destructured ?: return emptyList()
        val limit = mapOf("Limit" to "$MAX_TRACKS")
        return attempt {
            val r = when (kind) {
                "track" -> get("/Items", mapOf("Ids" to id))
                "album" -> get("/Items", limit + albumTracks(id))
                "artist" -> get(
                    "/Items",
                    limit + mapOf(
                        "ArtistIds" to id, "IncludeItemTypes" to "Audio", "Recursive" to "true",
                        "SortBy" to "ProductionYear,Album,ParentIndexNumber,IndexNumber",
                    ),
                )
                else -> get("/Playlists/$id/Items", limit)
            }
            items(r).mapNotNull(::track)
        }.first
    }

    /** The tracks with these ids, in this order, without the ones this account
     *  cannot see; null = no answer. */
    suspend fun byIds(ids: List<String>): List<JellyfinTrack>? = attempt {
        val found = ids.distinct().chunked(IDS_AT_ONCE).flatMap { some ->
            items(get("/Items", mapOf("Ids" to some.joinToString(",")))).mapNotNull(::track)
        }.associateBy { it.id }
        ids.mapNotNull { found[it] }
    }.first

    private fun track(it: JsonObject): JellyfinTrack? {
        if (it.str("Type") != "Audio") return null
        return JellyfinTrack(
            id = it.str("Id"),
            title = it.str("Name"),
            artist = artist(it),
            album = it.str("Album"),
            // ticks of 100 ns
            seconds = (it.str("RunTimeTicks").toDoubleOrNull() ?: 0.0) / 10_000_000,
            art = art(it, 640),
            ext = it.str("Container").substringBefore(',').trim(),
        )
    }

    /**
     * Tracks for a device to play with this account's access: it needs no login of
     * its own, and keeps the addresses in memory for as long as they play.
     */
    suspend fun forDevice(tracks: List<JellyfinTrack>, index: Int, position: Double = 0.0): QueueRequest? {
        val a = _account.value ?: return null
        if (tracks.isEmpty()) return null
        val mp3 = a.quality == "mp3"
        return QueueRequest(
            items = tracks.map {
                QueueItem(
                    source = "jellyfin", id = it.id, title = it.title, artist = it.artist, album = it.album,
                    duration = it.seconds, url = streamUrl(a, it.id, mp3), ext = if (mp3) "mp3" else it.ext, art = it.art,
                )
            },
            index = index,
            position = position,
            server = serverId(),
        )
    }

    /** Asked once and kept with the account; empty = no answer. */
    suspend fun serverId(): String {
        val a = _account.value ?: return ""
        if (a.serverId.isNotEmpty()) return a.serverId
        val id = attempt { http.get("${a.server}/System/Info/Public").json().str("Id") }.first.orEmpty()
        if (id.isNotEmpty() && _account.value == a) save(a.copy(serverId = id))
        return id
    }

    private fun albumTracks(id: String) = mapOf(
        "ParentId" to id, "IncludeItemTypes" to "Audio", "Recursive" to "true",
        "SortBy" to "ParentIndexNumber,IndexNumber,SortName", "SortOrder" to "Ascending",
    )

    /** Called by the player when it opens a track, on its loading thread. */
    fun streamUrl(id: String): String {
        val a = _account.value ?: return ""
        val metered = app.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true
        return streamUrl(a, id, mp3 = a.quality == "mp3" || (a.quality == "auto" && metered))
    }

    private fun streamUrl(a: JellyfinAccount, id: String, mp3: Boolean): String {
        val key = "api_key=${a.token}&deviceId=$deviceId"
        return if (mp3) {
            "${a.server}/Audio/$id/stream.mp3?audioCodec=mp3&audioBitRate=$MP3_BITRATE&container=mp3&$key"
        } else {
            "${a.server}/Audio/$id/stream?static=true&$key"
        }
    }

    // --- shaping -------------------------------------------------------------------

    private fun items(r: JsonElement): List<JsonObject> {
        val a = r as? JsonArray ?: (r as? JsonObject)?.get("Items") as? JsonArray
        return a.orEmpty().filterIsInstance<JsonObject>()
    }

    private fun page(r: JsonElement, ctx: String = ""): LmsList {
        val rows = items(r)
        val total = (r as? JsonObject)?.str("TotalRecordCount")?.toIntOrNull() ?: rows.size
        return LmsList(items = rows.mapNotNull { row(it, ctx) }, total = total)
    }

    private fun artist(it: JsonObject): String = it.str("AlbumArtist").ifEmpty {
        (it["Artists"] as? JsonArray).orEmpty().joinToString(", ") { a -> a.toString().trim('"') }
    }

    /** Covers need no sign-in on Jellyfin, so no token goes with them. */
    private fun art(it: JsonObject, size: Int): String {
        val own = (it["ImageTags"] as? JsonObject)?.str("Primary").orEmpty()
        val id = when {
            own.isNotEmpty() -> it.str("Id")
            it.str("AlbumPrimaryImageTag").isNotEmpty() -> it.str("AlbumId")
            else -> ""
        }
        val server = _account.value?.server
        if (id.isEmpty() || server == null) return ""
        return "$server/Items/$id/Images/Primary?fillHeight=$size&fillWidth=$size&quality=85"
    }

    private fun row(it: JsonObject, ctx: String): LmsItem? {
        val id = it.str("Id")
        val name = it.str("Name").ifEmpty { "?" }
        val cover = art(it, 160)
        return when (it.str("Type")) {
            "MusicArtist" -> LmsItem(title = name, icon = cover, itemId = "artist:$id", browsable = true, playall = true)
            "MusicAlbum" -> LmsItem(
                title = name,
                subtitle = listOf(artist(it), it.str("ProductionYear")).filter { s -> s.isNotEmpty() }.joinToString(" · "),
                icon = cover, itemId = "album:$id", browsable = true, playall = true,
            )
            "Playlist" -> LmsItem(title = name, icon = cover, itemId = "playlist:$id", browsable = true, playall = true)
            "Audio" -> {
                val n = it.str("IndexNumber")
                val inAlbum = ctx.startsWith("album:")
                LmsItem(
                    title = if (inAlbum && n.isNotEmpty()) "$n. $name" else name,
                    subtitle = if (inAlbum) "" else artist(it),
                    icon = cover, itemId = "track:$id", playable = true, ctx = ctx,
                )
            }
            else -> null
        }
    }

    // --- HTTP ------------------------------------------------------------------------

    private fun io.ktor.client.request.HttpRequestBuilder.auth(token: String) {
        var h = "MediaBrowser Client=\"Synchrofazotron\", Device=\"Android\", DeviceId=\"$deviceId\", Version=\"1\""
        if (token.isNotEmpty()) h += ", Token=\"$token\""
        header("Authorization", h)
        header("X-Emby-Authorization", h)               // servers before 10.9
    }

    private suspend fun HttpResponse.json(): JsonObject = element() as? JsonObject ?: JsonObject(emptyMap())

    private suspend fun HttpResponse.element(): JsonElement {
        if (status.value !in 200..299) throw HttpError(status.value)
        return Json.parseToJsonElement(bodyAsText().ifBlank { "{}" })
    }

    private suspend fun get(path: String, params: Map<String, String>): JsonElement {
        val a = _account.value ?: throw HttpError(401)
        suspend fun ask(p: String, user: Boolean) = http.get(a.server + p) {
            auth(a.token)
            params.forEach { (k, v) -> parameter(k, v) }
            parameter("Fields", FIELDS)
            if (user) parameter("userId", a.userId)
        }.element()
        return try {
            ask(path, true)
        } catch (e: HttpError) {
            // older servers know items only under the user's own path
            if (e.code !in setOf(400, 404) || !path.startsWith("/Items")) throw e
            ask("/Users/${a.userId}$path", false)
        }
    }

    private suspend fun list(block: suspend () -> LmsList): LmsList {
        val (r, message) = attempt(block)
        return r ?: LmsList(ok = false, message = message.orEmpty())
    }

    /** (result, null) or (null, message key). */
    private suspend fun <T> attempt(block: suspend () -> T): Pair<T?, String?> = withContext(Dispatchers.IO) {
        try {
            block() to null
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpError) {
            null to if (e.code == 401 || e.code == 403) "auth_fail" else "server_error"
        } catch (_: Exception) {
            null to "unreachable"
        }
    }
}
