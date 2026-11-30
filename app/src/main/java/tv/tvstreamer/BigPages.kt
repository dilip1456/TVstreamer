package tv.tvstreamer

import org.json.JSONArray
import org.json.JSONObject

/**
 * Whether this portal answers get_ordered_list with more titles per page when asked (per_page / items_per_page).
 * Portals that do turn a 14-titles-per-request crawl into one request for a whole category; portals that ignore
 * it are noticed on the first category and never asked again. Remembered per portal on the device.
 *
 * A category is paged with ONE page size from start to end (page numbers mean different things at different sizes),
 * so the categories that were started big are remembered too.
 */
class BigPages(private val portal: () -> String, private val load: () -> String?, private val save: (String) -> Unit) {
    private var loaded = false
    private var forPortal = ""
    private var ok: Boolean? = null
    private val cats = HashSet<String>()

    @Synchronized private fun ensure() {
        val p = portal()
        if (loaded && p == forPortal) return
        loaded = true; forPortal = p; ok = null; cats.clear()
        runCatching {
            val o = JSONObject(load() ?: return@runCatching)
            if (o.optString("portal") != p) return@runCatching
            if (o.has("ok")) ok = o.optBoolean("ok")
            o.optJSONArray("cats")?.let { a -> for (i in 0 until a.length()) cats += a.getString(i) }
        }
    }

    /** True when this request should carry the big page size. [fresh] = page 1 of a category not started yet. */
    @Synchronized fun ask(cat: String, page: Int, fresh: Boolean, allowBig: Boolean = true): Boolean {
        ensure()
        return allowBig && ok != false && (cat in cats || (fresh && page == 1))
    }

    /** What came back for a request made with [ask] = true: [returned] titles, the portal's own page size [own], [total] titles. */
    @Synchronized fun learn(cat: String, returned: Int, own: Int, total: Int) {
        ensure()
        val honoured = returned > own && returned > NORMAL
        var changed = false
        if (honoured) {
            if (ok != true) { ok = true; changed = true }
            if (cats.add(cat)) changed = true
        } else if (ok == null && total > maxOf(own, NORMAL)) {
            ok = false; changed = true   // a category bigger than one page still came back as a normal page: ignored
        }
        if (changed) persist()
    }

    private fun persist() {
        runCatching {
            val o = JSONObject().put("portal", forPortal).put("cats", JSONArray(cats.toList()))
            ok?.let { o.put("ok", it) }
            save(o.toString())
        }
    }

    companion object { const val NORMAL = 14 }
}
