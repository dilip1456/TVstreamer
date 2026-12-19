package tv.tvstreamer

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Pure, unit-testable Xtream Codes API parser and URL builder.
 * Handles real-world panel quirks defensively: missing URL scheme, pasted player_api.php / get.php URLs,
 * JSON nulls that org.json turns into "null", numbers returned as strings and vice versa, empty {} or
 * object-keyed maps instead of JSON arrays, and Base64-encoded EPG titles/descriptions.
 */
object XtreamParser {
    /** Prefix for Xtream series category IDs and series item IDs so they never collide with VOD movie IDs. */
    const val SERIES_PREFIX = "s:"
    /** Prefix for Xtream episode item IDs so they never collide with VOD movie or series IDs. */
    const val EPISODE_PREFIX = "ep:"

    data class AccountInfo(
        val status: String,
        val expDateSec: Long?,
        val activeCons: Int,
        val maxConnections: Int,
        val serverUrl: String,
        val serverPort: String,
        val serverProtocol: String,
        val allowedOutputFormats: List<String> = emptyList()
    ) {
        fun summary(): String {
            val parts = mutableListOf(status.ifBlank { "Active" })
            expDateSec?.takeIf { it > 0 }?.let { sec ->
                val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                parts += "expires ${fmt.format(Date(sec * 1000L))}"
            }
            if (maxConnections > 0) parts += "$activeCons/$maxConnections conn"
            return parts.joinToString(" · ")
        }
    }

    data class VodDetails(
        val desc: String,
        val cast: String,
        val director: String,
        val genre: String,
        val year: String,
        val rating: String,
        val length: String,
        val img: String,
        val containerExtension: String
    )

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    /** RFC 3986 path-segment encoding (spaces as %20, not +). */
    fun encPath(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /**
     * Normalizes user-entered Xtream server URLs:
     * - trims whitespace
     * - prepends http:// when scheme is omitted
     * - strips /player_api.php, /get.php, /xmltv.php, query strings, fragments, and trailing slashes
     */
    fun normalizeServerUrl(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
            s = "http://$s"
        }
        val qIdx = s.indexOf('?')
        if (qIdx >= 0) s = s.substring(0, qIdx)
        val hIdx = s.indexOf('#')
        if (hIdx >= 0) s = s.substring(0, hIdx)
        s = s.trimEnd('/')
        for (suffix in listOf("/player_api.php", "/get.php", "/xmltv.php", "/panel_api.php")) {
            if (s.endsWith(suffix, ignoreCase = true)) {
                s = s.substring(0, s.length - suffix.length).trimEnd('/')
                break
            }
        }
        return s
    }

    fun buildApiUrl(base: String, user: String, pass: String, action: String = "", extra: String = ""): String {
        val norm = normalizeServerUrl(base)
        val act = if (action.isBlank()) "" else "&action=$action"
        return "$norm/player_api.php?username=${enc(user.trim())}&password=${enc(pass.trim())}$act$extra"
    }

    fun buildLiveUrl(base: String, user: String, pass: String, streamId: String, ext: String = "ts"): String {
        val norm = normalizeServerUrl(base)
        val u = encPath(user.trim()); val p = encPath(pass.trim())
        val e = ext.trim().trimStart('.')
        if (e.isEmpty()) return "$norm/$u/$p/$streamId"
        val safeExt = cleanExt(e, "ts")
        return "$norm/live/$u/$p/$streamId.$safeExt"
    }

    /**
     * Ordered playable URL candidates for an Xtream live channel:
     * returns list of (url, formatTag) pairs, deduplicated by URL.
     * - Honors [preferredFormat] (learned working format in this session) first.
     * - Honors [allowedOutputFormats] from player_api.php; when HLS (m3u8) is allowed or formats
     *   are unknown, prefers .m3u8 first because ExoPlayer's HlsMediaSource handles playlists,
     *   CDN redirects, and discontinuities without ProgressiveMediaSource container errors.
     * - Falls back through .ts, bare /{user}/{pass}/{id}, and /{user}/{pass}/{id}.m3u8.
     */
    fun liveUrlCandidates(
        base: String,
        user: String,
        pass: String,
        streamId: String,
        allowedOutputFormats: List<String> = emptyList(),
        preferredFormat: String = "",
        itemCmd: String = ""
    ): List<Pair<String, String>> {
        val norm = normalizeServerUrl(base)
        val u = encPath(user.trim()); val p = encPath(pass.trim())
        val allowed = allowedOutputFormats
            .map { it.trim().trimStart('.').lowercase(Locale.US) }
            .filter { it == "m3u8" || it == "ts" }
        val urlFor: (String) -> String = { tag ->
            when (tag) {
                "m3u8" -> "$norm/live/$u/$p/$streamId.m3u8"
                "ts" -> "$norm/live/$u/$p/$streamId.ts"
                "bare" -> "$norm/$u/$p/$streamId"
                "bare_m3u8" -> "$norm/$u/$p/$streamId.m3u8"
                "bare_ts" -> "$norm/$u/$p/$streamId.ts"
                else -> buildLiveUrl(base, user, pass, streamId, "m3u8")
            }
        }
        val order = ArrayList<String>(6)
        val pref = preferredFormat.trim().lowercase(Locale.US)
        if (pref in setOf("m3u8", "ts", "bare", "bare_m3u8", "bare_ts")) order += pref
        if (allowed.isNotEmpty() && "m3u8" !in allowed && "ts" in allowed) {
            order += "ts"; order += "m3u8"
        } else {
            order += "m3u8"; order += "ts"
        }
        order += "bare"
        order += "bare_m3u8"
        order += "bare_ts"

        val out = ArrayList<Pair<String, String>>(5)
        val seen = HashSet<String>()
        for (tag in order) {
            val url = urlFor(tag)
            if (seen.add(url)) out += url to tag
        }
        if (itemCmd.isNotBlank() && seen.add(itemCmd)) {
            out += itemCmd to "cmd"
        }
        return out
    }

    fun buildMovieUrl(base: String, user: String, pass: String, streamId: String, ext: String = "mp4"): String {
        val norm = normalizeServerUrl(base)
        val safeExt = cleanExt(ext, "mp4")
        return "$norm/movie/${encPath(user.trim())}/${encPath(pass.trim())}/$streamId.$safeExt"
    }

    fun buildSeriesUrl(base: String, user: String, pass: String, episodeId: String, ext: String = "mp4"): String {
        val norm = normalizeServerUrl(base)
        val safeExt = cleanExt(ext, "mp4")
        return "$norm/series/${encPath(user.trim())}/${encPath(pass.trim())}/$episodeId.$safeExt"
    }

    /** Masks username/password in Xtream URLs before showing them in error dialogs. */
    fun maskUrl(url: String, user: String, pass: String): String {
        var out = url
        if (pass.isNotBlank()) {
            out = out.replace(encPath(pass), "***").replace(enc(pass), "***").replace(pass, "***")
        }
        if (user.isNotBlank()) {
            out = out.replace(encPath(user), "<user>").replace(enc(user), "<user>")
        }
        return out
    }

    fun buildXmltvUrl(base: String, user: String, pass: String): String {
        val norm = normalizeServerUrl(base)
        return "$norm/xmltv.php?username=${enc(user.trim())}&password=${enc(pass.trim())}"
    }

    fun cleanExt(raw: String?, fallback: String = "mp4"): String {
        val s = raw?.trim()?.trimStart('.')?.lowercase(Locale.US).orEmpty()
        return if (s.isEmpty() || s == "null" || s.any { !it.isLetterOrDigit() }) fallback else s
    }

    /** Safe string read: treats JSON null and literal "null" as empty/fallback. */
    fun str(o: JSONObject?, key: String, fallback: String = ""): String {
        if (o == null || !o.has(key) || o.isNull(key)) return fallback
        val v = o.opt(key) ?: return fallback
        if (v === JSONObject.NULL) return fallback
        val s = v.toString().trim()
        return if (s.isEmpty() || s.equals("null", ignoreCase = true)) fallback else s
    }

    fun intOf(o: JSONObject?, key: String, fallback: Int = 0): Int {
        val s = str(o, key)
        if (s.isEmpty()) return fallback
        return s.toIntOrNull() ?: s.toDoubleOrNull()?.toInt() ?: fallback
    }

    fun longOf(o: JSONObject?, key: String): Long? {
        val s = str(o, key)
        if (s.isEmpty()) return null
        return s.toLongOrNull() ?: s.toDoubleOrNull()?.toLong()
    }

    fun boolOf(o: JSONObject?, key: String): Boolean {
        if (o == null || !o.has(key) || o.isNull(key)) return false
        val v = o.opt(key) ?: return false
        return when (v) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            else -> v.toString().trim().let { it == "1" || it.equals("true", ignoreCase = true) }
        }
    }

    /**
     * Parses a JSON array of objects, tolerating Xtream quirks:
     * - empty body or "{}" -> emptyList()
     * - object-keyed map {"0": {...}, "1": {...}} -> list of object values
     */
    fun parseObjectList(body: String): List<JSONObject> {
        val trimmed = body.trim()
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "{}" || trimmed == "[]") return emptyList()
        if (trimmed.startsWith("[")) {
            val a = JSONArray(trimmed)
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        }
        if (trimmed.startsWith("{")) {
            val o = JSONObject(trimmed)
            val out = ArrayList<JSONObject>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                o.optJSONObject(k)?.let { out += it }
            }
            return out
        }
        throw Xtream.XtreamError("Unexpected reply from server")
    }

    fun parseAccount(body: String, nowSec: Long = System.currentTimeMillis() / 1000L): AccountInfo {
        val j = runCatching { JSONObject(body.trim()) }.getOrElse {
            throw Xtream.XtreamError("Server did not return valid Xtream account JSON")
        }
        val ui = j.optJSONObject("user_info") ?: throw Xtream.XtreamError("No account info in reply")
        if (!boolOf(ui, "auth")) {
            val msg = str(ui, "message").ifBlank { "Login refused: check username and password" }
            throw Xtream.XtreamError(msg)
        }
        val status = str(ui, "status", "Active")
        when (status.lowercase(Locale.US)) {
            "expired" -> throw Xtream.XtreamError("Account expired")
            "disabled", "banned" -> throw Xtream.XtreamError("Account $status")
        }
        val exp = longOf(ui, "exp_date")?.takeIf { it > 0 }
        if (exp != null && exp < nowSec) throw Xtream.XtreamError("Account expired")
        val formats = ArrayList<String>()
        ui.optJSONArray("allowed_output_formats")?.let { arr ->
            for (i in 0 until arr.length()) {
                val f = arr.optString(i, "").trim().trimStart('.').lowercase(Locale.US)
                if (f.isNotEmpty() && f != "null" && f !in formats) formats += f
            }
        }
        val si = j.optJSONObject("server_info")
        return AccountInfo(
            status = status,
            expDateSec = exp,
            activeCons = intOf(ui, "active_cons", 0),
            maxConnections = intOf(ui, "max_connections", 0),
            serverUrl = str(si, "url"),
            serverPort = str(si, "port"),
            serverProtocol = str(si, "server_protocol"),
            allowedOutputFormats = formats
        )
    }

    fun parseCategories(body: String, idPrefix: String = ""): List<Cat> =
        parseObjectList(body).mapNotNull { o ->
            val id = str(o, "category_id")
            val name = str(o, "category_name")
            if (id.isEmpty() || name.isEmpty()) null else Cat(idPrefix + id, name, false)
        }

    private fun firstCatId(o: JSONObject): String {
        val direct = str(o, "category_id")
        if (direct.isNotEmpty()) return direct
        val arr = o.optJSONArray("category_ids") ?: return ""
        for (i in 0 until arr.length()) {
            val v = arr.opt(i)?.toString()?.trim().orEmpty()
            if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) return v
        }
        return ""
    }

    private fun formatAdded(raw: String): String {
        val sec = raw.trim().toLongOrNull() ?: return raw.trim()
        if (sec <= 0) return ""
        val ms = if (sec > 100_000_000_000L) sec else sec * 1000L
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return fmt.format(Date(ms))
    }

    fun parseLiveStreams(body: String, base: String, user: String, pass: String): List<Item> =
        parseObjectList(body).mapNotNull { o ->
            val id = str(o, "stream_id")
            val name = str(o, "name")
            if (id.isEmpty()) return@mapNotNull null
            val adult = boolOf(o, "is_adult")
            Item(
                kind = "itv",
                id = id,
                name = name.ifEmpty { "Channel $id" },
                cmd = buildLiveUrl(base, user, pass, id, "ts"),
                cat = firstCatId(o),
                num = intOf(o, "num", 0),
                locked = false,
                img = str(o, "stream_icon"),
                added = formatAdded(str(o, "added")),
                adult = adult
            )
        }

    private val GENRE_RULES: List<Pair<Regex, String>> = listOf(
        Regex("(?i)(?<![\\p{L}])action(?![\\p{L}])") to "Action",
        Regex("(?i)(?<![\\p{L}])adventure(?![\\p{L}])") to "Adventure",
        Regex("(?i)(?<![\\p{L}])(?:sci[\\s-]*fi|science[\\s-]*fiction)(?![\\p{L}])") to "Sci-Fi",
        Regex("(?i)(?<![\\p{L}])(?:comedy|comedies|stand[\\s-]*up)(?![\\p{L}])") to "Comedy",
        Regex("(?i)(?<![\\p{L}])drama(?![\\p{L}])") to "Drama",
        Regex("(?i)(?<![\\p{L}])(?:thriller|suspense)(?![\\p{L}])") to "Thriller",
        Regex("(?i)(?<![\\p{L}])horror(?![\\p{L}])") to "Horror",
        Regex("(?i)(?<![\\p{L}])(?:romance|romantic|rom[\\s-]*com)(?![\\p{L}])") to "Romance",
        Regex("(?i)(?<![\\p{L}])(?:crime|gangster|mafia)(?![\\p{L}])") to "Crime",
        Regex("(?i)(?<![\\p{L}])mystery(?![\\p{L}])") to "Mystery",
        Regex("(?i)(?<![\\p{L}])fantasy(?![\\p{L}])") to "Fantasy",
        Regex("(?i)(?<![\\p{L}])(?:animation|animated|cartoon)(?![\\p{L}])") to "Animation",
        Regex("(?i)(?<![\\p{L}])anime(?![\\p{L}])") to "Anime",
        Regex("(?i)(?<![\\p{L}])(?:kids|children|disney|pixar)(?![\\p{L}])") to "Kids",
        Regex("(?i)(?<![\\p{L}])family(?![\\p{L}])") to "Family",
        Regex("(?i)(?<![\\p{L}])(?:documentary|documentaries|docu)(?![\\p{L}])") to "Documentary",
        Regex("(?i)(?<![\\p{L}])(?:history|historical)(?![\\p{L}])") to "History",
        Regex("(?i)(?<![\\p{L}])war(?![\\p{L}])") to "War",
        Regex("(?i)(?<![\\p{L}])western(?![\\p{L}])") to "Western",
        Regex("(?i)(?<![\\p{L}])(?:music|musical|concert)(?![\\p{L}])") to "Music",
        Regex("(?i)(?<![\\p{L}])(?:biography|biopic)(?![\\p{L}])") to "Biography",
        Regex("(?i)(?<![\\p{L}])(?:sport|sports|wwe|ufc)(?![\\p{L}])") to "Sports",
        Regex("(?i)(?<![\\p{L}])reality(?![\\p{L}])") to "Reality"
    )

    /** Extracts clean canonical genres from a noisy Xtream category name (e.g. "EN | 4K ACTION & SCI-FI" -> "Action, Sci-Fi"). */
    fun genresFromCategory(catTitle: String): String {
        if (catTitle.isBlank()) return ""
        val found = LinkedHashSet<String>()
        for ((re, label) in GENRE_RULES) {
            if (re.containsMatchIn(catTitle)) found += label
        }
        return found.joinToString(", ")
    }

    /** Normalizes a raw genre string ("Action & Adventure, Sci-Fi & Fantasy") into clean canonical genres. */
    fun normalizeGenres(raw: String): String {
        if (raw.isBlank()) return ""
        val canonical = LinkedHashSet<String>()
        for ((re, label) in GENRE_RULES) {
            if (re.containsMatchIn(raw)) canonical += label
        }
        if (canonical.isNotEmpty()) return canonical.joinToString(", ")
        return raw.split(',', '/', '|', '&')
            .map { it.trim() }
            .filter { it.length > 1 }
            .distinct()
            .joinToString(", ")
    }

    /** Normalizes Xtream rating to a 10-point scale (converting rating_5based * 2 when 10-point rating is absent). */
    fun normalizeRating(rating: String, rating5: String): String {
        val r10 = rating.replace(',', '.').toDoubleOrNull()
        if (r10 != null && r10 > 0.0) return String.format(Locale.US, "%.1f", r10.coerceAtMost(10.0))
        val r5 = rating5.replace(',', '.').toDoubleOrNull()
        if (r5 != null && r5 > 0.0) {
            val scaled = if (r5 <= 5.0) r5 * 2.0 else r5.coerceAtMost(10.0)
            return String.format(Locale.US, "%.1f", scaled)
        }
        return ""
    }

    fun parseVodStreams(
        body: String,
        base: String,
        user: String,
        pass: String,
        catTitles: Map<String, String> = emptyMap()
    ): List<Item> =
        parseObjectList(body).mapNotNull { o ->
            val id = str(o, "stream_id")
            val name = str(o, "name")
            if (id.isEmpty() || name.isEmpty()) return@mapNotNull null
            val ext = cleanExt(str(o, "container_extension"), "mp4")
            val adult = boolOf(o, "is_adult")
            val catId = firstCatId(o)
            val year = str(o, "year").take(4).takeIf { it.length == 4 && it.all(Char::isDigit) }
                ?: str(o, "releaseDate").ifEmpty { str(o, "release_date") }.take(4).takeIf { it.length == 4 && it.all(Char::isDigit) }
                ?: Tags.parse(name).year
            val genre = normalizeGenres(str(o, "genre"))
                .ifEmpty { genresFromCategory(catTitles[catId].orEmpty()) }
            Item(
                kind = "vod",
                id = id,
                name = name,
                cmd = buildMovieUrl(base, user, pass, id, ext),
                cat = catId,
                num = 0,
                locked = false,
                img = str(o, "stream_icon"),
                year = year,
                rating = normalizeRating(str(o, "rating"), str(o, "rating_5based")),
                genre = genre,
                added = formatAdded(str(o, "added")),
                adult = adult
            )
        }

    fun parseSeries(
        body: String,
        catPrefix: String = SERIES_PREFIX,
        catTitles: Map<String, String> = emptyMap()
    ): List<Item> =
        parseObjectList(body).mapNotNull { o ->
            val rawId = str(o, "series_id")
            val name = str(o, "name")
            if (rawId.isEmpty() || name.isEmpty()) return@mapNotNull null
            val rawCat = firstCatId(o)
            val catId = if (rawCat.isNotEmpty()) catPrefix + rawCat else ""
            val year = str(o, "releaseDate").ifEmpty { str(o, "release_date") }.take(4).takeIf { it.length == 4 && it.all(Char::isDigit) }
                ?: str(o, "year").take(4).takeIf { it.length == 4 && it.all(Char::isDigit) }
                ?: Tags.parse(name).year
            val catTitle = catTitles[catId] ?: catTitles[rawCat].orEmpty()
            val genre = normalizeGenres(str(o, "genre"))
                .ifEmpty { genresFromCategory(catTitle) }
            Item(
                kind = "vod",
                id = SERIES_PREFIX + rawId,
                name = name,
                cmd = "",
                cat = catId,
                num = -1,
                locked = false,
                img = str(o, "cover"),
                desc = str(o, "plot"),
                year = year,
                rating = normalizeRating(str(o, "rating"), str(o, "rating_5based")),
                genre = genre,
                pid = rawId,
                added = formatAdded(str(o, "last_modified")),
                cast = str(o, "cast"),
                director = str(o, "director")
            )
        }

    /**
     * Parses get_series_info into [SeasonRef]s with episodes populated inline.
     * Supports both standard object-keyed "episodes": {"1": [...], "2": [...]} and array-shaped "episodes".
     */
    fun parseSeriesInfo(body: String, rawSeriesId: String, base: String, user: String, pass: String): List<SeasonRef> {
        val j = runCatching { JSONObject(body.trim()) }.getOrNull() ?: return emptyList()
        val seriesInfo = j.optJSONObject("info")
        val seriesPlot = str(seriesInfo, "plot")
        val seriesCover = str(seriesInfo, "cover")
        val seriesKeyId = SERIES_PREFIX + rawSeriesId

        val seasonNames = mutableMapOf<String, String>()
        val seasonCovers = mutableMapOf<String, String>()
        j.optJSONArray("seasons")?.let { sa ->
            for (i in 0 until sa.length()) {
                val so = sa.optJSONObject(i) ?: continue
                val num = str(so, "season_number")
                if (num.isNotEmpty()) {
                    str(so, "name").takeIf { it.isNotEmpty() }?.let { seasonNames[num] = it }
                    str(so, "cover").ifEmpty { str(so, "cover_big") }.takeIf { it.isNotEmpty() }?.let { seasonCovers[num] = it }
                }
            }
        }

        val bySeason = linkedMapOf<String, MutableList<JSONObject>>()
        when (val epsNode = j.opt("episodes")) {
            is JSONObject -> {
                val keys = epsNode.keys()
                while (keys.hasNext()) {
                    val seasonKey = keys.next()
                    val arr = epsNode.optJSONArray(seasonKey) ?: continue
                    val list = bySeason.getOrPut(seasonKey) { mutableListOf() }
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { list += it }
                }
            }
            is JSONArray -> {
                for (i in 0 until epsNode.length()) {
                    when (val el = epsNode.opt(i)) {
                        is JSONArray -> {
                            for (k in 0 until el.length()) {
                                val eo = el.optJSONObject(k) ?: continue
                                val sn = str(eo, "season").ifEmpty { (i + 1).toString() }
                                bySeason.getOrPut(sn) { mutableListOf() } += eo
                            }
                        }
                        is JSONObject -> {
                            val sn = str(el, "season").ifEmpty { "1" }
                            bySeason.getOrPut(sn) { mutableListOf() } += el
                        }
                    }
                }
            }
        }

        val out = ArrayList<SeasonRef>()
        for ((seasonKey, rawEps) in bySeason) {
            val seasonLabel = seasonNames[seasonKey] ?: if (seasonKey.all(Char::isDigit)) "Season $seasonKey" else seasonKey
            val eps = rawEps.mapIndexedNotNull { idx, e ->
                val epId = str(e, "id")
                if (epId.isEmpty()) return@mapIndexedNotNull null
                val epInfo = e.optJSONObject("info")
                val ext = cleanExt(str(epInfo, "container_extension").ifEmpty { str(e, "container_extension") }, "mp4")
                val epNum = intOf(e, "episode_num", idx + 1)
                val title = str(e, "title").ifEmpty { "Episode $epNum" }
                val img = str(epInfo, "movie_image").ifEmpty { str(epInfo, "cover_big") }.ifEmpty { seasonCovers[seasonKey] ?: seriesCover }
                val plot = str(epInfo, "plot").ifEmpty { str(epInfo, "overview") }.ifEmpty { seriesPlot }
                val duration = str(epInfo, "duration")
                Item(
                    kind = "vod",
                    id = EPISODE_PREFIX + epId,
                    name = title,
                    cmd = buildSeriesUrl(base, user, pass, epId, ext),
                    cat = "",
                    num = epNum,
                    locked = false,
                    img = img,
                    desc = plot,
                    rating = str(epInfo, "rating"),
                    series = epNum,
                    season = seasonLabel,
                    length = duration,
                    pid = seriesKeyId,
                    sid = seasonKey,
                    added = formatAdded(str(e, "added"))
                )
            }
            if (eps.isNotEmpty()) {
                out += SeasonRef(
                    name = seasonLabel,
                    sid = seasonKey,
                    cmd = "",
                    eps = EpisodeOrder.sort(eps),
                    img = seasonCovers[seasonKey].orEmpty()
                )
            }
        }
        return SeasonPlan.order(out)
    }

    fun parseVodInfo(body: String): VodDetails? {
        val j = runCatching { JSONObject(body.trim()) }.getOrNull() ?: return null
        val info = j.optJSONObject("info") ?: return null
        val movieData = j.optJSONObject("movie_data")
        val year = str(info, "releasedate").ifEmpty { str(info, "release_date") }.take(4)
            .takeIf { it.length == 4 && it.all(Char::isDigit) }.orEmpty()
        return VodDetails(
            desc = str(info, "plot").ifEmpty { str(info, "description") },
            cast = str(info, "cast").ifEmpty { str(info, "actors") },
            director = str(info, "director"),
            genre = str(info, "genre"),
            year = year,
            rating = str(info, "rating"),
            length = str(info, "duration"),
            img = str(info, "movie_image").ifEmpty { str(info, "cover_big") },
            containerExtension = cleanExt(str(movieData, "container_extension"), "mp4")
        )
    }

    /**
     * Parses get_short_epg or get_simple_data_table JSON into channelId -> List<Prog>.
     * Decodes Base64 titles and descriptions (with plain-text fallback for servers that do not Base64-encode).
     */
    fun parseEpg(body: String, channelId: String, tz: TimeZone = TimeZone.getDefault()): Map<String, List<Prog>> {
        val j = runCatching { JSONObject(body.trim()) }.getOrNull() ?: return emptyMap()
        val arr = j.optJSONArray("epg_listings") ?: return emptyMap()
        val list = ArrayList<Prog>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val rawTitle = str(o, "title")
            val title = decodeBase64Text(rawTitle).trim()
            if (title.isEmpty()) continue
            val rawDesc = str(o, "description")
            val desc = if (rawDesc.isNotEmpty()) decodeBase64Text(rawDesc).trim() else ""
            val start = parseTimestamp(o, "start_timestamp", "start", tz)
            val stop = parseTimestamp(o, "stop_timestamp", "end", tz)
            if (start > 0 && stop > start) {
                list += Prog(title, start, stop, desc)
            }
        }
        return if (list.isEmpty()) emptyMap() else mapOf(channelId to list.sortedBy { it.start })
    }

    private val EPG_DT = Regex("^(\\d{4})-(\\d{2})-(\\d{2})[ T](\\d{2}):(\\d{2})(?::(\\d{2}))?")

    private fun parseTimestamp(o: JSONObject, tsKey: String, dateKey: String, tz: TimeZone): Long {
        longOf(o, tsKey)?.takeIf { it > 0 }?.let { n ->
            return if (n > 100_000_000_000L) n else n * 1000L
        }
        val ds = str(o, dateKey)
        val m = EPG_DT.find(ds) ?: return 0L
        val g = m.groupValues
        val c = java.util.Calendar.getInstance(tz)
        c.clear()
        c.set(g[1].toInt(), g[2].toInt() - 1, g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].ifEmpty { "0" }.toInt())
        return c.timeInMillis
    }

    /**
     * Pure-Kotlin Base64 decoder (works on Android API 23+ and JVM unit tests).
     * If [raw] is not valid Base64 or decodes to control garbage, returns [raw] unchanged.
     */
    fun decodeBase64Text(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        if (s.any { it.isWhitespace() && it != '\n' && it != '\r' }) return s
        val clean = s.replace("\r", "").replace("\n", "")
        if (clean.length < 4) return s
        val bytes = decodeBase64Bytes(clean) ?: return s
        val decoded = String(bytes, Charsets.UTF_8)
        if (decoded.contains('\uFFFD') || decoded.any { it.code < 0x20 && it != '\n' && it != '\r' && it != '\t' }) {
            return s
        }
        return decoded
    }

    private fun decodeBase64Bytes(input: String): ByteArray? {
        val pad = when (input.length % 4) {
            0 -> input
            2 -> "$input=="
            3 -> "$input="
            else -> return null
        }
        val out = ByteArray((pad.length / 4) * 3)
        var outPos = 0
        var i = 0
        while (i < pad.length) {
            val c0 = b64Val(pad[i++]); val c1 = b64Val(pad[i++])
            val p2 = pad[i++]; val p3 = pad[i++]
            if (c0 < 0 || c1 < 0) return null
            val c2 = if (p2 == '=') -2 else b64Val(p2)
            val c3 = if (p3 == '=') -2 else b64Val(p3)
            if (c2 == -1 || c3 == -1) return null
            val n = (c0 shl 18) or (c1 shl 12) or ((if (c2 < 0) 0 else c2) shl 6) or (if (c3 < 0) 0 else c3)
            out[outPos++] = ((n ushr 16) and 0xFF).toByte()
            if (c2 >= 0) out[outPos++] = ((n ushr 8) and 0xFF).toByte()
            if (c3 >= 0) out[outPos++] = (n and 0xFF).toByte()
        }
        return out.copyOf(outPos)
    }

    private fun b64Val(c: Char): Int = when (c) {
        in 'A'..'Z' -> c.code - 'A'.code
        in 'a'..'z' -> c.code - 'a'.code + 26
        in '0'..'9' -> c.code - '0'.code + 52
        '+', '-' -> 62
        '/', '_' -> 63
        else -> -1
    }
}

/**
 * Xtream Codes API client (player_api.php). A second source type alongside the Stalker
 * portal (Stalker.kt): no MAC, no create_link step. Stream URLs are built directly from
 * the server, username, password and stream id.
 *
 * Item.cmd holds the playable stream URL. Item.kind is "itv" for live and "vod" for movies,
 * series title cards (id = "s:<seriesId>", num = -1), and episodes (id = "ep:<episodeId>").
 */
class Xtream(private val store: Store) {
    companion object {
        /** Standard IPTV player User-Agent accepted by Xtream panels and CDNs (unlike Stalker MAG200 UA). */
        const val PLAYER_UA = "VLC/3.0.20 LibVLC/3.0.20"
    }

    private val http: OkHttpClient by lazy {
        Net.portal.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val log = ArrayDeque<String>()
    private val vodCache = ConcurrentHashMap<String, XtreamParser.VodDetails>()
    @Volatile private var allowedFormats: List<String> = emptyList()
    @Volatile private var preferredLiveFormat: String = ""

    private fun base(): String = XtreamParser.normalizeServerUrl(store.xtUrl)
    private fun user(): String = store.xtUser.trim()
    private fun pass(): String = store.xtPass.trim()

    private fun api(action: String = "", extra: String = ""): String =
        XtreamParser.buildApiUrl(base(), user(), pass(), action, extra)

    private fun note(msg: String) {
        synchronized(log) {
            val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            log.addLast("$t $msg")
            while (log.size > 40) log.removeFirst()
        }
    }

    fun debugLog(): String = synchronized(log) { log.joinToString("\n") }

    fun reset() {
        vodCache.clear()
        allowedFormats = emptyList()
        preferredLiveFormat = ""
        synchronized(log) { log.clear() }
    }

    /** True once a server, username and password are all set. */
    fun configured(): Boolean = base().isNotBlank() && user().isNotBlank() && pass().isNotBlank()

    /** Headers for ExoPlayer playback of Xtream streams (no Stalker MAG cookies or MAG200 UA). */
    fun streamHeaders(): Map<String, String> = mapOf("User-Agent" to PLAYER_UA, "Accept" to "*/*")

    fun mask(url: String): String = XtreamParser.maskUrl(url, user(), pass())

    private fun liveCandidates(i: Item): List<Pair<String, String>> =
        XtreamParser.liveUrlCandidates(
            base = base(),
            user = user(),
            pass = pass(),
            streamId = i.id,
            allowedOutputFormats = allowedFormats,
            preferredFormat = preferredLiveFormat,
            itemCmd = i.cmd
        )

    /**
     * Playable URL for an Xtream item with automatic format fallback:
     * - Live channels: ordered by learned working format, then player_api.php allowed_output_formats
     *   (preferring .m3u8 HLS when allowed, then .ts, bare /{user}/{pass}/{id}, and /{user}/{pass}/{id}.m3u8).
     * - VOD movies: try 0 = item.cmd (.ext from API), try 1 = alternate container (.mp4 <-> .mkv).
     */
    fun link(i: Item, from: Int = 0): Pair<String, Int> {
        if (i.kind == "itv") {
            val cands = liveCandidates(i)
            val idx = from.coerceIn(0, (cands.size - 1).coerceAtLeast(0))
            return cands[idx].first to idx
        }
        if (from == 1 && i.cmd.isNotBlank()) {
            val dot = i.cmd.lastIndexOf('.')
            if (dot > i.cmd.lastIndexOf('/')) {
                val curExt = i.cmd.substring(dot + 1).lowercase(Locale.US)
                val altExt = if (curExt == "mp4") "mkv" else "mp4"
                return (i.cmd.substring(0, dot + 1) + altExt) to 1
            }
        }
        return i.cmd to 0
    }

    fun linkTries(i: Item): Int = if (i.kind == "itv") liveCandidates(i).size else 2

    /** Remembers which live stream format worked on this Xtream server so subsequent channel zaps start on it. */
    fun rememberLiveTry(i: Item, used: Int) {
        if (i.kind != "itv") return
        val tag = liveCandidates(i).getOrNull(used)?.second ?: return
        if (tag in setOf("m3u8", "ts", "bare", "bare_m3u8", "bare_ts")) {
            preferredLiveFormat = tag
        }
    }

    /** Reads the first 2 KB of a live stream with Xtream player headers, following redirects. Never throws. */
    fun probe(url: String): Stalker.Probe = try {
        val req = Request.Builder().url(url).apply {
            streamHeaders().forEach { (k, v) -> header(k, v) }
        }.build()
        val c = http.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
        c.newCall(req).execute().use { r ->
            val bytes = r.body?.byteStream()?.use { s ->
                val b = ByteArray(2048); var n = 0
                while (n < b.size) {
                    val k = s.read(b, n, b.size - n)
                    if (k < 0) break
                    n += k
                }
                b.copyOf(n)
            }
            Stalker.Probe(r.code, r.header("Content-Type"), bytes, r.request.url.toString())
        }
    } catch (e: Exception) {
        Stalker.Probe(null, null, null, url, e.javaClass.simpleName)
    }

    /** XMLTV guide URL for external/bulk EPG consumers. */
    fun xmltvUrl(): String = XtreamParser.buildXmltvUrl(base(), user(), pass())

    private fun fetch(url: String, label: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", PLAYER_UA)
            .header("Accept", "application/json, */*")
            .build()
        return try {
            http.newCall(req).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) {
                    note("$label -> HTTP ${r.code}")
                    throw XtreamError("Server said ${r.code}")
                }
                note("$label -> OK (${body.length} bytes)")
                body
            }
        } catch (e: XtreamError) {
            throw e
        } catch (e: Exception) {
            note("$label -> ${e.javaClass.simpleName}: ${e.message}")
            throw XtreamError(e.message ?: e.javaClass.simpleName)
        }
    }

    class XtreamError(msg: String) : Exception(msg)

    /** Checks the account (user_info.auth == 1, active, not expired) before loading catalogs. */
    fun checkAccount(): Result<XtreamParser.AccountInfo> = runCatching {
        XtreamParser.parseAccount(fetch(api(), "auth")).also { info ->
            allowedFormats = info.allowedOutputFormats
            note("allowed_formats=" + info.allowedOutputFormats.joinToString(","))
        }
    }

    fun liveCats(): List<Cat> = XtreamParser.parseCategories(fetch(api("get_live_categories"), "live_cats"))
    fun vodCats(): List<Cat> = XtreamParser.parseCategories(fetch(api("get_vod_categories"), "vod_cats"))
    fun seriesCats(): List<Cat> =
        XtreamParser.parseCategories(fetch(api("get_series_categories"), "series_cats"), XtreamParser.SERIES_PREFIX)

    fun liveStreams(catId: String = ""): List<Item> {
        val extra = if (catId.isBlank()) "" else "&category_id=${XtreamParser.enc(catId)}"
        return XtreamParser.parseLiveStreams(fetch(api("get_live_streams", extra), "live_streams($catId)"), base(), user(), pass())
    }

    /** Bulk fetch all live channels in one request, falling back to per-category only if bulk returns empty. */
    fun allLiveStreams(cats: List<Cat>): List<Item> {
        val bulk = runCatching { liveStreams() }.getOrDefault(emptyList())
        if (bulk.isNotEmpty() || cats.isEmpty()) return bulk
        return cats.flatMap { c -> runCatching { liveStreams(c.id) }.getOrDefault(emptyList()) }.distinctBy { it.key }
    }

    fun vodStreams(catId: String = "", catTitles: Map<String, String> = emptyMap()): List<Item> {
        val extra = if (catId.isBlank()) "" else "&category_id=${XtreamParser.enc(catId)}"
        return XtreamParser.parseVodStreams(fetch(api("get_vod_streams", extra), "vod_streams($catId)"), base(), user(), pass(), catTitles)
    }

    /** Bulk fetch all VOD movies in one request, falling back to per-category only if bulk returns empty. */
    fun allVodStreams(cats: List<Cat>): List<Item> {
        val titles = cats.associate { it.id to it.title }
        val bulk = runCatching { vodStreams(catTitles = titles) }.getOrDefault(emptyList())
        if (bulk.isNotEmpty() || cats.isEmpty()) return bulk
        return cats.flatMap { c -> runCatching { vodStreams(c.id, titles) }.getOrDefault(emptyList()) }.distinctBy { it.key }
    }

    fun series(catId: String = "", catTitles: Map<String, String> = emptyMap()): List<Item> {
        val rawCat = catId.removePrefix(XtreamParser.SERIES_PREFIX)
        val extra = if (rawCat.isBlank()) "" else "&category_id=${XtreamParser.enc(rawCat)}"
        return XtreamParser.parseSeries(fetch(api("get_series", extra), "series($rawCat)"), catTitles = catTitles)
    }

    /** Bulk fetch all series in one request, falling back to per-category only if bulk returns empty. */
    fun allSeries(cats: List<Cat>): List<Item> {
        val titles = cats.associate { it.id to it.title }
        val bulk = runCatching { series(catTitles = titles) }.getOrDefault(emptyList())
        if (bulk.isNotEmpty() || cats.isEmpty()) return bulk
        return cats.flatMap { c -> runCatching { series(c.id, titles) }.getOrDefault(emptyList()) }.distinctBy { it.key }
    }

    /** Seasons and episodes for one series via get_series_info (episodes populated inline on each SeasonRef). */
    fun seriesSeasons(series: Item): List<SeasonRef> {
        val rawId = series.pid.ifBlank { series.id.removePrefix(XtreamParser.SERIES_PREFIX) }
        if (rawId.isBlank()) return emptyList()
        val body = fetch(api("get_series_info", "&series_id=${XtreamParser.enc(rawId)}"), "series_info($rawId)")
        return XtreamParser.parseSeriesInfo(body, rawId, base(), user(), pass())
    }

    /** Detailed metadata for one movie via get_vod_info (cached in memory). */
    fun vodInfo(item: Item): XtreamParser.VodDetails? {
        if (item.isSeries || item.kind != "vod") return null
        vodCache[item.id]?.let { return it }
        val body = runCatching {
            fetch(api("get_vod_info", "&vod_id=${XtreamParser.enc(item.id)}"), "vod_info(${item.id})")
        }.getOrNull() ?: return null
        return XtreamParser.parseVodInfo(body)?.also { vodCache[item.id] = it }
    }

    /** Short EPG (now/next) for one live channel via get_short_epg. */
    fun shortEpg(streamId: String, limit: Int = 10): Map<String, List<Prog>> {
        if (streamId.isBlank()) return emptyMap()
        val body = runCatching {
            fetch(api("get_short_epg", "&stream_id=${XtreamParser.enc(streamId)}&limit=$limit"), "short_epg($streamId)")
        }.getOrNull() ?: return emptyMap()
        return XtreamParser.parseEpg(body, streamId)
    }

    /** Full EPG table for one live channel via get_simple_data_table. */
    fun dayEpg(streamId: String): Map<String, List<Prog>> {
        if (streamId.isBlank()) return emptyMap()
        val body = runCatching {
            fetch(api("get_simple_data_table", "&stream_id=${XtreamParser.enc(streamId)}"), "day_epg($streamId)")
        }.getOrNull() ?: return emptyMap()
        return XtreamParser.parseEpg(body, streamId)
    }
}

/**
 * Reseller Xtream panels tend to name categories with decorative banner junk
 * ("══❤══ VIP ══❤══", "✦NEW✦", "01. USA", "||| SPORTS |||") and repeat the same
 * content under two or three near-identical names. This cleans the display name
 * and folds duplicates (by cleaned name) into one category, so Movies/Series
 * shelves don't show a messy, randomly-ordered wall of near-duplicate rows.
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

    /** Cleaned, de-duplicated, alphabetical categories + a map from every original category_id to the id that survived. */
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
