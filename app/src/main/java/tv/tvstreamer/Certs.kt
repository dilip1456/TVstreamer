package tv.tvstreamer

import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Age rating per title (R, NC-17, TV-MA ...), looked up on TMDB in the background and kept on the device.
 * Most portals do not send ratings in their lists, so this is what puts R and TV-MA titles in Private mode
 * and keeps them out of the normal profiles. Shared by all profiles.
 */
object Certs {
    private val map = ConcurrentHashMap<String, String>()   // Tmdb.cacheKey -> certification ("" = none found)
    @Volatile private var adultKeys: Set<String> = emptySet()
    @Volatile private var file: File? = null
    @Volatile private var dirty = false
    /** Bumped when the adult set changed, so lists are built again. */
    @Volatile var version = 0

    fun init(f: File) {
        if (file != null) return
        file = f
        vfile = File(f.parentFile, "scene_verdicts.json")
        runCatching { vfile?.let { v -> if (v.exists()) JSONObject(v.readText()).let { o -> o.keys().forEach { k -> verdicts[k] = o.getString(k) } } } }
        runCatching { if (f.exists()) JSONObject(f.readText()).let { o -> o.keys().forEach { k -> map[k] = o.getString(k) } } }
        rebuild()
    }

    /** What the AI said about the sexual content of R / TV-MA titles: none, mild, moderate, explicit or unknown (Tmdb.cacheKey -> level). */
    private val verdicts = ConcurrentHashMap<String, String>()
    @Volatile private var vfile: File? = null

    /**
     * 2.15.0: Private mode lists clearly adult ratings (NC-17, X, 18+) and R / TV-MA titles only when the AI check says the
     * sexual content is moderate or explicit. Plain R / TV-MA alone used to put every action movie in Private.
     */
    private fun rebuild() {
        adultKeys = map.filterValues { isStrong(it) }.keys + verdicts.filterValues { it == "moderate" || it == "explicit" }.keys
    }

    fun isAdultCert(c: String): Boolean = c.isNotEmpty() && AdultContent.ageAdult(c)
    /** An adult rating that needs no second opinion. */
    fun isStrong(c: String): Boolean {
        val a = c.trim().uppercase().replace(" ", "")
        if (a in setOf("NC-17", "NC17", "X", "XXX", "18+", "+18", "NR-18")) return true
        return a.removeSuffix("+").removePrefix("+").toIntOrNull()?.let { it >= 18 } ?: false
    }
    /** R / TV-MA: mature, but only some of these belong in Private. */
    fun mature(item: Item): Boolean = Tmdb.applies(item) && certOf(item).let { isAdultCert(it) && !isStrong(it) }
    fun verdictKnown(item: Item): Boolean = Tmdb.applies(item) && verdicts.containsKey(Tmdb.cacheKey(item))
    fun verdictCount(): Int = verdicts.size

    fun setVerdicts(m: Map<String, String>) {
        if (m.isEmpty()) return
        verdicts.putAll(m)
        runCatching { vfile?.writeText(JSONObject(verdicts as Map<*, *>).toString()) }
        rebuild(); version++
    }
    fun clearVerdicts() { verdicts.clear(); runCatching { vfile?.delete() }; rebuild(); version++ }

    fun known(key: String): Boolean = map.containsKey(key)
    fun count(): Int = map.size
    /** The rating found for a title ("" when unknown). */
    fun certOf(item: Item): String = if (Tmdb.applies(item)) map[Tmdb.cacheKey(item)].orEmpty() else ""
    fun adult(item: Item): Boolean = adultKeys.isNotEmpty() && Tmdb.applies(item) && Tmdb.cacheKey(item) in adultKeys

    fun save() {
        val f = file ?: return
        if (!dirty) return
        runCatching { f.writeText(JSONObject(map as Map<*, *>).toString()); dirty = false }
    }

    /** Call after a batch: makes new results count in lists. */
    fun publish() { rebuild(); version++ }

    /** One title: match it on TMDB (cached with the poster data), then read its US certification. */
    suspend fun lookup(item: Item) {
        val k = Tmdb.cacheKey(item)
        val m = Tmdb.get(item) ?: return   // network or key trouble: try again later
        val cert = if (!m.found || m.tmdbId <= 0) "" else runCatching { fetch(m) }.getOrNull() ?: return
        map[k] = cert; dirty = true
    }

    private fun fetch(m: Meta): String {
        if (m.type == "tv") {
            val a = Tmdb.get("/tv/${m.tmdbId}/content_ratings").optJSONArray("results") ?: return ""
            return pickTv(a)
        }
        val a = Tmdb.get("/movie/${m.tmdbId}/release_dates").optJSONArray("results") ?: return ""
        return pickMovie(a)
    }

    fun pickTv(a: org.json.JSONArray): String {
        var any = ""
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val r = o.optString("rating")
            if (r.isEmpty()) continue
            if (o.optString("iso_3166_1") == "US") return r
            if (any.isEmpty()) any = r
        }
        return any
    }

    fun pickMovie(a: org.json.JSONArray): String {
        var any = ""
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val dates = o.optJSONArray("release_dates") ?: continue
            for (j in 0 until dates.length()) {
                val c = dates.optJSONObject(j)?.optString("certification").orEmpty()
                if (c.isEmpty()) continue
                if (o.optString("iso_3166_1") == "US") return c
                if (any.isEmpty()) any = c
            }
        }
        return any
    }
}
