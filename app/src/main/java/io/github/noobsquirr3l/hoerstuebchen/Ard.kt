package io.github.noobsquirr3l.hoerstuebchen

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class Show(val id: String, val title: String, val count: Int, val image: String) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("count", count).put("image", image)

    companion object {
        fun fromJson(json: JSONObject) =
            Show(json.getString("id"), json.getString("title"), json.optInt("count"), json.optString("image"))
    }
}

data class Episode(
    val id: String, val title: String, val published: String, val minutes: Int, val image: String, val stream: String,
    val show: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("published", published)
        .put("minutes", minutes).put("image", image).put("stream", stream).put("show", show)

    companion object {
        fun fromJson(json: JSONObject) = Episode(json.getString("id"), json.getString("title"),
            json.optString("published"), json.optInt("minutes"), json.optString("image"), json.getString("stream"),
            json.optString("show"))
    }
}

/** Zugriff auf ARD Sounds. Alles hier wartet auf das Netz, also nie im Haupt-Thread aufrufen. */
object Ard {
    private const val API = "https://api.ardaudiothek.de/"
    private const val HOME_PAGE = "https://www.ardsounds.de/"
    private const val PAGE_SIZE = 100
    private const val RECOMMENDED_COUNT = 20
    private val link = Regex("urn:ard:(show|episode):[0-9a-f]+")
    private val homeData = Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)

    /** Für Tests austauschbar. */
    var fetch: (String) -> ByteArray = ::download

    private fun download(address: String): ByteArray {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (podcast client)")
        try {
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    private fun ask(path: String, vararg parameters: Pair<String, Any>): JSONObject {
        val query = parameters.joinToString("&") { (name, value) -> name + "=" + URLEncoder.encode("$value", "UTF-8") }
        return JSONObject(String(fetch("$API$path?$query"))).optJSONObject("data") ?: JSONObject()
    }

    /** optString macht aus einem JSON-null den Text "null"; hier wird es leer. */
    private fun JSONObject.text(name: String) = if (isNull(name)) "" else optString(name)

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun imageOf(node: JSONObject): String {
        val image = node.optJSONObject("image") ?: return ""
        return image.text("url1X1").ifEmpty { image.text("url") }
    }

    private fun asShow(node: JSONObject) =
        Show(node.getString("id"), node.text("title").ifEmpty { "Ohne Titel" }, node.optInt("numberOfElements"),
            imageOf(node))

    /** Sucht Sendungen; versteht auch eingefügte Links von ardsounds.de. */
    fun findShows(text: String): List<Show> {
        val decoded = try { URLDecoder.decode(text, "UTF-8") } catch (_: IllegalArgumentException) { text }
        val found = link.find(decoded)
        if (found != null) {
            val holder = if (found.groupValues[1] == "show") {
                ask("programsets/" + found.value, "order" to "desc", "offset" to 0, "limit" to 1)
            } else {
                ask("items/" + found.value).optJSONObject("item")
            }
            return listOfNotNull(holder?.optJSONObject("programSet")?.let(::asShow))
        }
        return ask("search/programsets", "query" to text, "offset" to 0, "limit" to 50)
            .optJSONObject("search")?.optJSONObject("programSets")?.optJSONArray("nodes").objects().map(::asShow)
    }

    /** Liest aus der Startseite, was dort beworben wird: große Bühne zuerst, dann Sendungen. */
    fun advertisedTargets(page: String): List<String> {
        val data = homeData.find(page) ?: return emptyList()
        val widgets = JSONObject(data.groupValues[1]).getJSONObject("props").getJSONObject("pageProps")
            .getJSONObject("initialData").optJSONArray("widgets").objects()
        val (stage, others) = widgets.partition { it.text("widgetType") == "stageTeaserWidget" }
        fun targets(from: List<JSONObject>) = from.flatMap { it.optJSONArray("teasers").objects() }
            .map { it.optJSONObject("target")?.text("pageId") ?: "" }
        return (targets(stage).filter { it.startsWith("urn:ard:show:") || it.startsWith("urn:ard:episode:") } +
            targets(others).filter { it.startsWith("urn:ard:show:") }).distinct()
    }

    /** Die beworbenen Sendungen. Baut die ARD ihre Seite um, bleibt die Liste einfach leer. */
    fun recommendedShows(): List<Show> {
        val page = String(fetch(HOME_PAGE))
        val targets = try { advertisedTargets(page) } catch (_: JSONException) { emptyList() }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val lookUps = targets.take(RECOMMENDED_COUNT + 5).map { target ->
                Callable { try { findShows(target) } catch (_: Exception) { emptyList() } }
            }
            return pool.invokeAll(lookUps).flatMap { it.get() }.filter { it.count > 0 }.distinctBy { it.id }
                .take(RECOMMENDED_COUNT)
        } finally {
            pool.shutdown()
        }
    }

    /** Eine Seite Folgen, neueste zuerst, und ob es weitere gibt. Folgen ohne Ton fehlen. */
    fun episodes(show: Show, page: Int): Pair<List<Episode>, Boolean> {
        val nodes = ask("programsets/" + show.id, "order" to "desc", "offset" to page * PAGE_SIZE,
            "limit" to PAGE_SIZE).optJSONObject("programSet")?.optJSONObject("items")?.optJSONArray("nodes").objects()
        val episodes = nodes.mapNotNull { node ->
            val audios = node.optJSONArray("audios").objects()
            val stream = audios.map { it.text("url") }.firstOrNull { it.startsWith("https://") }
                ?: audios.map { it.text("downloadUrl") }.firstOrNull { it.startsWith("https://") }
            stream?.let {
                Episode(node.getString("id"), node.text("title").ifEmpty { "Ohne Titel" },
                    node.text("publicationStartDateAndTime"), Math.round(node.optInt("duration") / 60f),
                    imageOf(node).ifEmpty { show.image }, it, show.title)
            }
        }
        return Pair(episodes, nodes.size == PAGE_SIZE)
    }

    fun coverUrl(image: String, width: Int) = image.replace("{width}", "$width")
}
