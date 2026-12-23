package pl.synchrofazotron.core.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * What makes a station the same one: TuneIn's links carry extra parameters that
 * depend on who made them (this app, LMS), only the id counts.
 */
fun stationKey(url: String): String {
    if ("radiotime.com/" !in url) return url
    val id = url.substringAfter('?', "").split('&').firstOrNull { it.startsWith("id=") }
    return if (id == null) url else "tunein:" + id.removePrefix("id=")
}

/**
 * TuneIn's directory straight from the phone (port of the web app's tunein.js):
 * lists open faster and the Pi stays out of the browsing, which once starved it
 * of memory. The device only gets "play this URL". When TuneIn cannot be
 * reached the radio tab falls back to browsing through LMS.
 */
object TuneIn {
    private const val BROWSE = "https://opml.radiotime.com/Browse.ashx"
    private const val SEARCH = "https://opml.radiotime.com/Search.ashx"
    private const val TTL_MS = 10 * 60_000L

    private val http by lazy {
        HttpClient(OkHttp) {
            install(HttpTimeout) { requestTimeoutMillis = 8_000; connectTimeoutMillis = 4_000 }
        }
    }

    // makes going back instant, and does not hammer TuneIn
    private val cache = HashMap<String, Pair<Long, List<LmsItem>>>()

    /** Null = TuneIn did not answer. */
    suspend fun root(): LmsList? = load(BROWSE)
    suspend fun browse(url: String): LmsList? = load(url)
    suspend fun search(q: String): LmsList? = load("$SEARCH?query=${q.encodeURLParameter()}")

    private suspend fun load(url: String): LmsList? {
        val full = when {
            "render=json" in url -> url
            '?' in url -> "$url&render=json"
            else -> "$url?render=json"
        }
        val now = System.currentTimeMillis()
        synchronized(cache) { cache[full] }?.let { (at, items) ->
            if (now - at < TTL_MS) return LmsList(items = items)
        }
        return try {
            val response = http.get(full)
            if (response.status.value != 200) return null
            val items = parse(response.bodyAsText())
            synchronized(cache) {
                if (cache.size > 60) cache.clear()
                cache[full] = now to items
            }
            LmsList(items = items)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * The addresses a player can open for a station, best first; empty = none.
     * TuneIn hands out a link to a list of streams, some stations a playlist file.
     */
    suspend fun streams(url: String): List<String> {
        val id = Regex("[?&]id=([st]\\d+)").find(url)?.groupValues?.get(1)
        if (id == null || "radiotime.com" !in url) return expand(url)
        val body = text("https://opml.radiotime.com/Tune.ashx?render=json&formats=aac,ogg,mp3,hls&id=$id") ?: return emptyList()
        return parseStreams(body).take(4).flatMap { expand(it) }.distinct()
    }

    internal fun parseStreams(body: String): List<String> {
        val list = runCatching { (Json.parseToJsonElement(body) as? JsonObject)?.get("body") as? JsonArray }.getOrNull()
        return list.orEmpty().filterIsInstance<JsonObject>()
            .filter { it.str("element") == "audio" && it.str("url").startsWith("http") }
            // direct station addresses first, otherwise TuneIn's order
            .sortedWith(compareBy({ it.str("is_direct") != "true" }, { it.str("position").toIntOrNull() ?: 0 }))
            .map { it.str("url") }
    }

    /** .pls / .m3u -> the streams listed inside; anything else as it is. */
    private suspend fun expand(url: String): List<String> {
        val path = url.substringBefore('?').lowercase()
        if (!path.endsWith(".pls") && !path.endsWith(".m3u")) return listOf(url)
        return parsePlaylist(text(url).orEmpty())
    }

    internal fun parsePlaylist(text: String): List<String> =
        Regex("https?://\\S+").findAll(text).map { it.value }.take(4).toList()

    private suspend fun text(url: String): String? = try {
        http.get(url).let { r -> if (r.status.value == 200) r.bodyAsText().take(64_000) else null }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    internal fun parse(text: String): List<LmsItem> =
        outlines((Json.parseToJsonElement(text) as? JsonObject)?.get("body") as? JsonArray)

    /** Groups ("Stations", "Shows") become a header row plus their children. */
    private fun outlines(list: JsonArray?): List<LmsItem> = buildList {
        list?.forEach { el ->
            val o = el as? JsonObject ?: return@forEach
            val title = o.str("text")
            val children = o["children"] as? JsonArray
            if (children != null) {
                if (title.isNotEmpty()) add(LmsItem(title = title, header = true))
                addAll(outlines(children))
                return@forEach
            }
            val url = o.str("URL")
            val type = o.str("type")
            if (o.str("element") != "outline" || url.isEmpty()) return@forEach
            if (type != "audio" && type != "link") return@forEach
            val audio = type == "audio"
            val icon = o.str("image")
            add(
                LmsItem(
                    title = title,
                    subtitle = o.str("subtext"),
                    icon = icon,
                    playable = audio,
                    browsable = !audio,
                    url = url,
                    fav = if (audio) LmsFav(url, title, icon) else null,
                ),
            )
        }
    }
}
