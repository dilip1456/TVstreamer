package tv.tvstreamer

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Xtream Codes API client (player_api.php). A second source type alongside the Stalker
 * portal (Stalker.kt): no MAC, no create_link step. Stream URLs are built directly from
 * the server, username, password and stream id.
 *
 * Item.cmd here holds the finished, playable stream URL. Item.kind is "itv" for live and
 * "vod" for both movies and series episodes (series/season/episode numbering reuses the
 * same fields Stalker episodes use: series = episode number, sid = season, pid = series id).
 */
class Xtream(private val store: Store) {

    private fun base(): String = store.xtUrl.trim().trimEnd('/')
    private fun user(): String = store.xtUser.trim()
    private fun pass(): String = store.xtPass.trim()

    private fun api(action: String, extra: String = ""): String =
        "${base()}/player_api.php?username=${enc(user())}&password=${enc(pass())}&action=$action$extra"

    private fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")

    /** True once a server, username and password are all set. */
    fun configured(): Boolean = base().isNotBlank() && user().isNotBlank() && pass().isNotBlank()

    /** Item.cmd is already the finished, playable URL for an Xtream item: nothing to resolve, no retries to offer. */
    fun link(i: Item, from: Int = 0): Pair<String, Int> = i.cmd to 0
    fun linkTries(i: Item): Int = 1

    private fun fetch(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = TimeUnit.SECONDS.toMillis(12).toInt()
        c.readTimeout = TimeUnit.SECONDS.toMillis(20).toInt()
        c.setRequestProperty("User-Agent", "TVstreamer")
        return try {
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
            if (code !in 200..299) throw XtreamError("Server said $code")
            body
        } finally { c.disconnect() }
    }

    class XtreamError(msg: String) : Exception(msg)

    /** Checks the account itself (user_info.auth == 1, not expired) before anything else. */
    fun checkAccount(): Result<String> = runCatching {
        val j = JSONObject(fetch(api("")))
        val ui = j.optJSONObject("user_info") ?: throw XtreamError("No account info in reply")
        when {
            ui.optInt("auth", 0) != 1 -> throw XtreamError("Login refused: check username and password")
            ui.optString("status") == "Expired" -> throw XtreamError("Account expired")
            else -> ui.optString("status", "Active")
        }
    }

    fun liveCats(): List<Cat> = arr(fetch(api("get_live_categories"))).map { toCat(it) }
    fun vodCats(): List<Cat> = arr(fetch(api("get_vod_categories"))).map { toCat(it) }
    fun seriesCats(): List<Cat> = arr(fetch(api("get_series_categories"))).map { toCat(it) }

    private fun toCat(o: JSONObject) = Cat(o.optString("category_id"), o.optString("category_name"), false)

    fun liveStreams(catId: String): List<Item> =
        arr(fetch(api("get_live_streams", "&category_id=$catId"))).map { o ->
            val id = o.optString("stream_id")
            Item(
                kind = "itv", id = id, name = o.optString("name"),
                cmd = "${base()}/live/${enc(user())}/${enc(pass())}/$id.ts",
                cat = o.optString("category_id"), num = o.optInt("num", -1), locked = false,
                img = o.optString("stream_icon")
            )
        }

    fun vodStreams(catId: String): List<Item> =
        arr(fetch(api("get_vod_streams", "&category_id=$catId"))).map { o ->
            val id = o.optString("stream_id")
            val ext = o.optString("container_extension", "mp4")
            Item(
                kind = "vod", id = id, name = o.optString("name"),
                cmd = "${base()}/movie/${enc(user())}/${enc(pass())}/$id.$ext",
                cat = o.optString("category_id"), num = 0, locked = false,   // num=0: an ordinary movie, not -1 (series)
                img = o.optString("stream_icon"), rating = o.optString("rating"),
                added = o.optString("added")
            )
        }

    /** A series "title card" (num = -1); episodes come from [seriesEpisodes] once it's opened. */
    fun series(catId: String): List<Item> =
        arr(fetch(api("get_series", "&category_id=$catId"))).map { o ->
            Item(
                kind = "vod", id = o.optString("series_id"), name = o.optString("name"),
                cmd = "", cat = o.optString("category_id"), num = -1, locked = false,
                img = o.optString("cover"), rating = o.optString("rating"),
                genre = o.optString("genre"), desc = o.optString("plot"),
                cast = o.optString("cast"), director = o.optString("director"),
                added = o.optString("last_modified")
            )
        }

    /** Episodes of one series, flattened across seasons. */
    fun seriesEpisodes(seriesId: String): List<Item> {
        val j = JSONObject(fetch(api("get_series_info", "&series_id=$seriesId")))
        val info = j.optJSONObject("info")
        val seasons = j.optJSONObject("episodes") ?: return emptyList()
        val out = ArrayList<Item>()
        seasons.keys().forEach { seasonNo ->
            val eps = seasons.optJSONArray(seasonNo) ?: return@forEach
            for (i in 0 until eps.length()) {
                val e = eps.optJSONObject(i) ?: continue
                val id = e.optString("id")
                val ext = e.optJSONObject("info")?.optString("container_extension")?.takeIf { it.isNotBlank() }
                    ?: e.optString("container_extension", "mp4")
                out += Item(
                    kind = "vod", id = id, name = e.optString("title"),
                    cmd = "${base()}/series/${enc(user())}/${enc(pass())}/$id.$ext",
                    cat = "", num = e.optInt("episode_num", -1), locked = false,
                    series = e.optInt("episode_num", -1), season = seasonNo, pid = seriesId,
                    img = e.optJSONObject("info")?.optString("movie_image").orEmpty(),
                    desc = info?.optString("plot").orEmpty()
                )
            }
        }
        return out
    }

    private fun arr(body: String): List<JSONObject> {
        val a = runCatching { JSONArray(body) }.getOrElse {
            // Some panels return {} instead of [] for an empty / disabled category
            if (body.trim().startsWith("{")) return emptyList() else throw XtreamError("Bad reply from server")
        }
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }
}

/**
 * Reseller Xtream panels (Shamel-style) tend to name categories with decorative banner
 * junk ("══❤══ VIP ══❤══", "✦NEW✦", "01. USA", "||| SPORTS |||") and repeat the same
 * content under two or three near-identical names. This cleans the display name and
 * folds duplicates (by cleaned name) into one category, so rows don't show a messy,
 * randomly-ordered wall of near-duplicate shelves.
 */
object XtreamCatClean {
    private val junk = Regex("[\\u2000-\\u206F\\u2190-\\u2BFF\\u25A0-\\u25FF\\u2700-\\u27BF\\uD83C\\uDF00-\\uDFFF\\uD83D\\uDC00-\\uDE4F\\uD83D\\uDE80-\\uDEFF]")
    private val leadingNumber = Regex("^\\s*[\\[(]?\\d{1,3}[.):\\]-]\\s*")
    private val edges = Regex("^[^A-Za-z0-9]+|[^A-Za-z0-9]+$")
    private val spaces = Regex("\\s+")

    fun displayName(raw: String): String {
        var s = junk.replace(raw, " ")
        s = leadingNumber.replace(s, "")
        s = edges.replace(s, "")
        s = spaces.replace(s, " ").trim()
        return s.ifBlank { raw.trim() }
    }

    private fun key(name: String) = displayName(name).lowercase()

    /** Cleaned, de-duplicated categories (alphabetical) + a map from every original category_id to the id that survived. */
    fun clean(cats: List<Cat>): Pair<List<Cat>, Map<String, String>> {
        val byKey = LinkedHashMap<String, Cat>()
        val remap = HashMap<String, String>()
        for (c in cats) {
            val k = key(c.title)
            if (k.isEmpty()) { remap[c.id] = c.id; continue }   // pure-decoration name: leave it (still browsable), just unclean
            val kept = byKey[k]
            if (kept == null) byKey[k] = Cat(c.id, displayName(c.title), c.locked)
            remap[c.id] = (byKey[k] ?: c).id
        }
        return byKey.values.sortedBy { it.title.lowercase() } to remap
    }
}
