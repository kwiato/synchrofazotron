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
