package tv.tvstreamer

import org.json.JSONArray
import org.json.JSONObject

/**
 * Last hero slides, kept on disk so the banner can appear on the next start without
 * waiting for the catalog scan or a network call (1.99.8).
 */
object HeroCache {
    fun file(mode: String) = "hero-$mode.json"

    fun load(store: Store, mode: String): List<HeroPick> =
        runCatching { decode(store.cacheRead(file(mode)) ?: return emptyList()) }.getOrDefault(emptyList())

    fun save(store: Store, mode: String, picks: List<HeroPick>) {
        if (picks.isEmpty()) {
            runCatching { store.cacheFile(file(mode)).delete() }
            return
        }
        store.cacheWrite(file(mode), encode(picks))
    }

    fun clear(store: Store, modes: Iterable<String> = listOf("home", "movies", "series")) {
        for (m in modes) runCatching { store.cacheFile(file(m)).delete() }
    }

    fun encode(picks: List<HeroPick>): String {
        val a = JSONArray()
        for (p in picks) a.put(JSONObject().put("item", p.show.toJson()))
        return JSONObject().put("v", 1).put("items", a).toString()
    }

    fun decode(text: String): List<HeroPick> {
        val a = JSONObject(text).optJSONArray("items") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val item = Item.from(o.optJSONObject("item") ?: o)
            if (item.key.isEmpty()) null else HeroPick(item, item, 0L, 0L)
        }
    }
}
