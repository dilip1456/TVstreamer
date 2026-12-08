package tv.tvstreamer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private fun cleanJson(t: String) = t.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()

/**
 * Private mode: asks Gemini (the user's own key) how much sexual content the R / TV-MA titles have, 20 at a time, and
 * keeps the answers on the device. Only moderate and explicit ones are listed in Private mode. Runs in the background,
 * never while something plays; "Refresh Private list" in Settings runs it again from scratch.
 */
object PrivateScan {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile var running = false
    var done by mutableIntStateOf(0); private set
    var total by mutableIntStateOf(0); private set
    private val LEVELS = setOf("none", "mild", "moderate", "explicit", "unknown")

    fun start(repo: Repo, redo: Boolean = false) { scope.launch { run(repo, redo) } }

    suspend fun run(repo: Repo, redo: Boolean = false) {
        if (running || !Gemini.enabled) return
        running = true
        try {
            if (redo) { Certs.clearVerdicts(); repo.lib.privateChanged() }
            val cands = repo.lib.everything().asSequence()
                .filter { it.kind == "vod" && !it.isEpisode() && Certs.mature(it) && !Certs.verdictKnown(it) &&
                    !AdultContent.hard(it, false) && it.key !in AdultContent.off && it.key !in AdultContent.marks }
                .distinctBy { Tmdb.cacheKey(it) }.toList()
            total = cands.size; done = 0
            for (batch in cands.chunked(20)) {
                if (repo.playing) break
                val list = batch.mapIndexed { n, i -> "${n + 1}. ${i.name}" + (i.year.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") + (if (i.isSeries) " [series]" else "") }.joinToString("\n")
                val prompt = "For each title, how much sex and nudity does it contain, from what you know about it? " +
                    "Levels: none, mild (kissing, brief), moderate (sex scenes or nudity, not the main point), explicit (erotic, sex is central), unknown (you do not know the title).\n" +
                    "Reply as JSON {\"1\":\"level\",\"2\":\"level\"} with one entry per number.\n" + list
                val o = JSONObject(cleanJson(withContext(Dispatchers.IO) { Gemini.generate(prompt) }))
                val res = HashMap<String, String>()
                batch.forEachIndexed { n, it -> val lv = o.optString("${n + 1}").lowercase().trim(); if (lv in LEVELS) res[Tmdb.cacheKey(it)] = lv }
                Certs.setVerdicts(res); repo.lib.privateChanged()
                done += batch.size
                delay(2500)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (_: Exception) { /* quota or network: tried again later */
        } finally { running = false }
    }
}

/**
 * Private mode "Picked for you": Gemini chooses from the titles the Private lists already hold, using your Private favourites
 * and what you liked or passed in Swipe. It picks by number from a list we send, so every pick is a real title.
 */
object PrivateAi {
    private const val TTL_MS = 12L * 3600 * 1000
    var ver by mutableIntStateOf(0); private set
    private val picks = HashMap<String, List<String>>()      // tab -> keys
    private val asked = HashMap<String, Long>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun keys(tab: String): List<String> = picks[tab].orEmpty()

    private fun file(tab: String) = "private_ai_$tab.json"

    fun taste(store: Store): Pair<List<String>, List<String>> = runCatching {
        val o = JSONObject(store.swipeTasteJson.ifEmpty { "{}" })
        fun l(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        l("likes") to l("dislikes")
    }.getOrDefault(emptyList<String>() to emptyList())

    fun remember(store: Store, name: String, like: Boolean) {
        val (lk, dl) = taste(store)
        val l2 = if (like) (lk.filter { it != name } + name).takeLast(80) else lk
        val d2 = if (!like) (dl.filter { it != name } + name).takeLast(80) else dl
        store.swipeTasteJson = JSONObject().put("likes", JSONArray(l2)).put("dislikes", JSONArray(d2)).toString()
    }

    fun ensure(repo: Repo, tab: String, force: Boolean = false) { scope.launch { run(repo, tab, force) } }

    private suspend fun run(repo: Repo, tab: String, force: Boolean) {
        if (!Gemini.enabled || !repo.showAdult) return
        if (picks[tab] == null) {
            repo.store.cacheRead(file(tab))?.let { t -> runCatching {
                val o = JSONObject(t); asked[tab] = o.optLong("t")
                o.optJSONArray("keys")?.let { a -> picks[tab] = (0 until a.length()).map { a.getString(it) } }
            } }
            ver++
        }
        val now = System.currentTimeMillis()
        if (!force && picks[tab].orEmpty().isNotEmpty() && now - (asked[tab] ?: 0L) < TTL_MS) return
        val lib = repo.lib
        val groups = lib.cards(lib.pool(tab, null))
        if (groups.size < 12) return
        val cand = (lib.sort(groups, Sorts.RATING).take(90) + lib.sort(groups, Sorts.ADDED).take(70)).distinctBy { it.best.key }
        val (likes, dislikes) = taste(repo.store)
        val favs = repo.favs.filter { it.kind == "vod" && (if (tab == "series") it.isSeries else !it.isSeries) }.map { it.name }.take(40)
        val list = cand.mapIndexed { n, g -> "${n + 1}. ${g.best.name}" + (g.best.year.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") +
            (lib.genresOf(g.best).take(2).joinToString("/").takeIf { it.isNotBlank() }?.let { " [$it]" } ?: "") }.joinToString("\n")
        val prompt = "Pick the 30 titles from the numbered list that best match this person's taste, best match first.\n" +
            "Liked: ${(favs + likes).distinct().take(60).joinToString("; ").ifEmpty { "(nothing yet: choose well regarded, popular ones)" }}\n" +
            "Passed on: ${dislikes.takeLast(40).joinToString("; ").ifEmpty { "(none)" }}\n" +
            "Reply as JSON {\"picks\":[numbers from the list]} and use only numbers from the list.\n" + list
        try {
            val o = JSONObject(cleanJson(withContext(Dispatchers.IO) { Gemini.generate(prompt) }))
            val a = o.optJSONArray("picks") ?: return
            val skip = AdultContent.off + (repo.listedKeys())
            val keys = (0 until a.length()).mapNotNull { cand.getOrNull(a.optInt(it) - 1)?.best?.key }.filter { it !in skip }.distinct()
            if (keys.isEmpty()) return
            picks[tab] = keys; asked[tab] = now
            repo.store.cacheWriteSafe(file(tab), JSONObject().put("t", now).put("keys", JSONArray(keys)).toString())
            ver++
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (_: Exception) { asked[tab] = now - TTL_MS + 600_000L }   // quota or network: try again in 10 minutes
    }
}

/**
 * Private mode leaves no watch history, but a title you already played there is quietly kept out of the Private catalogs
 * (you bookmark what you liked). Stored only on this device; Settings can turn it off or clear it.
 */
object PrivateSeen {
    @Volatile private var set: LinkedHashSet<String>? = null
    var ver by mutableIntStateOf(0); private set
    private const val CAP = 20_000

    private fun load(store: Store): LinkedHashSet<String> = set ?: synchronized(this) {
        set ?: LinkedHashSet<String>().also { s ->
            runCatching { val a = JSONArray(store.privateSeenJson.ifEmpty { "[]" }); for (n in 0 until a.length()) s.add(a.getString(n)) }
            set = s
        }
    }
    private fun keyOf(i: Item) = if (Tmdb.applies(i)) Tmdb.cacheKey(i) else i.key

    /** True in Private mode for a title already played there (all its versions), when hiding is on. */
    fun seen(store: Store, i: Item): Boolean {
        if (store.profile != ProfileIds.ADULT || !store.hideSeen) return false
        val s = load(store)
        return keyOf(i) in s || i.key in s
    }

    fun add(store: Store, i: Item) {
        val s = load(store); val k = keyOf(i)
        if (!s.add(k)) return
        while (s.size > CAP) s.remove(s.first())
        store.privateSeenJson = JSONArray(s.toList()).toString()
        ver++
    }

    fun clearTick() { ver++ }
    fun clear(store: Store) { load(store).clear(); store.privateSeenJson = "[]"; ver++ }
    fun count(store: Store): Int = load(store).size
}
