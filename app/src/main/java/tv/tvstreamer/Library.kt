package tv.tvstreamer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Sort orders for rows and See-all grids. */
object Sorts {
    const val ADDED = "added"
    const val YEAR = "year"
    const val RATING = "rating"
    const val AZ = "az"
    val all = listOf(ADDED, YEAR, RATING, AZ)
    fun label(s: String) = when (s) {
        ADDED -> "Recently added"
        YEAR -> "Release year"
        RATING -> "Rating"
        AZ -> "A–Z"
        else -> s
    }
}

/** Same title (normalized) + year from different categories (CAM / 4K / Dub ...). items[0] is the best version. */
data class Group(val key: String, val items: List<Item>) {
    val best: Item get() = items.first()
}

/**
 * The movie / series catalog, fetched gently and kept on the device (catalog.jsonl):
 *  - only categories whose language (from the category name, refined by the titles found in it) is selected on
 *    the Movies / Series tabs; unselected languages are never fetched ("Other" only when selected);
 *  - first the newest page of each such category, then more pages only on demand (end of a row / grid,
 *    few titles for the picked languages, a sort that needs older titles, a category grid);
 *  - pages already fetched are kept and never fetched again; a silent refresh re-reads only page 1 when it is
 *    the first launch of the day, more than N hours old (default 6), or the user refreshes by hand;
 *  - new pages are appended (deduped by id); per-category and sort indexes are built off the main thread and
 *    updated incrementally, so the whole catalog is not rewritten on every page;
 *  - one request at a time with a short random gap, at most [SESSION_PAGES] pages per app session, a Stop button,
 *    and a pause when the portal says "slow down" (see Gentle.kt).
 * Stream links are fetched on Play only.
 */
class Library(private val repo: Repo) {
    companion object {
        const val MORE_PAGES = 3             // each "load more"
        const val INDEX_BUMP_MS = 300_000L    // 1.72: while indexing, screens re-read the catalog at most once a minute
        const val FEW = 40                   // fewer cards than this for the picked languages: fetch a little more
        const val FEW_BUDGET = 9             // ... at most this many extra pages per language choice, per session
        const val SWEEP_PAGES = 4            // 1.69: each search sweep (search opened / few results): this many older pages
        const val SWEEP_BUDGET = 40          // ... at most this many pages per app session for search
        const val SWEEP_GAP = 2L * 60 * 1000 // ... and at most one sweep every 2 minutes
        const val SESSION_PAGES = 150        // hard cap of catalog pages per app session
        const val WINDOW = 100               // newest titles per category held in memory (the rest stays in the database)
        const val FIRST_CATS = 12            // categories whose latest page loads on open
        const val FIRST_PARALLEL = 2
        const val WEEK_MS = 7L * 24 * 3600 * 1000      // the database keeps every title added in this window for the picked categories
        const val MEM_PER_CAT = 150                   // titles per category held in memory while the background crawl runs
        const val WEEK_PAGES_PER_CAT = 12
        const val WEEK_PAGES_MAX = 160
        const val WEEK_EVERY_MS = 30L * 60 * 1000
        const val BODY_RESET_BYTES = 6_000_000L  // a saved catalog bigger than this (old full crawls) is dropped: the latest pages reload in seconds
        const val FAST_PAGES = 1500          // the cap while the person asked to load more / count the catalog
        const val MAX_AGE = 6L * 3600 * 1000   // default; the user's setting wins (see refreshMs)
        const val FILE = "catalog.jsonl"       // v2 single-file format, still read on upgrade
        const val META = "catalog.meta.json"
        const val BODY = "catalog.body.jsonl"
        const val INDEX = "catalog-index.json"
        const val FAIL_LIMIT = 4
        const val FAIL_WINDOW = 15L * 60 * 1000
    }

    private val scope = CoroutineScope(SupervisorJob() + BgPool.dispatcher)
    private val work = Mutex()
    @Volatile private var all: List<Item> = emptyList()
    @Volatile private var byCat: Map<String, List<Item>> = emptyMap()
    /** Languages actually seen in each category's titles (refines the name-based guess). */
    @Volatile private var catMix: Map<String, Set<String>> = emptyMap()
    @Volatile private var diskLoaded = false
    @Volatile private var owner = ""
    // 2.15.15: Xtream accounts leave portal/mac blank, so every Xtream provider hashed to the same "owner" and a
    // switch between them (or from Stalker to Xtream) never cleared the old catalog. The source type and whichever
    // credentials are actually in use now both feed the hash.
    private fun account() = if (repo.store.sourceType == "xtream")
        ("xtream|" + repo.store.xtUrl.trim().trimEnd('/') + "|" + repo.store.xtUser.trim()).hashCode().toString()
    else (repo.store.portal.trim().trimEnd('/') + "|" + repo.store.mac.trim().uppercase()).hashCode().toString()

    /** Settings: wipe this account's saved catalog and reload from scratch (same provider, or right after switching
     * provider / source type). Use when a portal looks stuck, half-loaded, or mixed with an old provider's titles. */
    private fun isXtream(): Boolean = repo.store.sourceType == "xtream"

    fun clearAndReload() {
        current?.cancel(); indexJob?.cancel(); loading = false; indexing = false; note = ""; loadingCat = ""
        owner = ""   // forces the next account() check to look like a change, even if the provider is unchanged
        all = emptyList(); byCat = emptyMap(); catMix = emptyMap(); knownKeys.clear(); indexes = CatalogIndexes()
        poolMemo.clear(); cardMemo.clear(); catNext.clear(); catEnd.clear(); catTotal.clear(); fewSpent.clear()
        emptyPages.clear(); queued.clear(); catRefreshedAt.clear()
        diskLoaded = false; refreshedAt = 0; complete = false; stopped = false; sessionPages = 0; version++
        runCatching { db().clear() }
        repo.store.wipeCaches()
        // Favourites, history, hidden, saved catalogs, Swipe state, marks, sort/language picks: all point at the old
        // catalog, so a real "start over with a new provider" clears those too, not just the titles.
        repo.store.wipePersonalData()
        AdultContent.marks = emptySet(); PrivateSeen.clear(repo.store)
        repo.resetForWipe()
        scope.launch { repo.load(force = true) }
    }
    private val knownKeys = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    @Volatile private var indexes = CatalogIndexes()
    private val poolMemo = java.util.concurrent.ConcurrentHashMap<String, List<Item>>()
    private val cardMemo = java.util.concurrent.ConcurrentHashMap<String, List<Group>>()
    fun refreshMs(): Long = CatalogStale.intervalMs(repo.store.catalogRefreshHours)
    private fun tzOffset(now: Long = System.currentTimeMillis()): Long =
        java.util.TimeZone.getDefault().getOffset(now).toLong()
    fun isFresh(now: Long = System.currentTimeMillis()): Boolean =
        hasData && !CatalogStale.due(now, refreshedAt, refreshMs(), tzOffset(now))
    private val failures = FailureWindow(FAIL_LIMIT, FAIL_WINDOW, 0)
    private val policy: RefreshPolicy by lazy { RefreshPolicy.from(repo.store.refreshPolicy) }
    private fun savePolicy() { repo.store.refreshPolicy = policy.toJson() }

    private val catNext = ConcurrentHashMap<String, Int>()      // next page to fetch per category
    private val catEnd = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())  // every page fetched
    private val fewSpent = ConcurrentHashMap<String, Int>()
    private val emptyPages = ConcurrentHashMap<String, Int>()  // pages in a row that brought nothing new, per category
    private val queued = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    @Volatile private var sessionPages = 0
    @Volatile private var current: Job? = null

    var version by mutableIntStateOf(0)
    /** Fetching in the background ("Loading more…"); never blocks the screen. */
    var loading by mutableStateOf(false)
    var done by mutableIntStateOf(0)
    var total by mutableIntStateOf(0)
    var note by mutableStateOf("")
    /** Category currently being fetched, for the progress line. */
    var loadingCat by mutableStateOf("")
    /** Stop pressed: nothing is fetched in the background until Resume / Refresh. */
    var stopped by mutableStateOf(false)
        private set
    var refreshedAt by mutableStateOf(0L)
        private set
    /** Every page of every selected category is saved. */
    var complete by mutableStateOf(false)
        private set

    val hasData: Boolean get() = all.isNotEmpty()
    // ---- What the portal has, against what is saved here ----
    /** The portal's own total_items per category, noted from every page fetched and from "Count the catalog". */
    private val catTotal = ConcurrentHashMap<String, Int>()
    private var totalsRead = false
    var totalsVer by mutableIntStateOf(0)
        private set
    /** "Counting 12 of 340" while the count runs (empty otherwise). */
    var counting by mutableStateOf("")
        private set

    class CatalogStatus(val movies: Int, val series: Int, val moviesTotal: Int, val seriesTotal: Int, val counted: Int, val cats: Int)

    private fun readTotals() {
        if (totalsRead) return
        totalsRead = true
        runCatching {
            val o = org.json.JSONObject(repo.store.cacheRead("cat_totals.json") ?: return@runCatching)
            o.keys().forEach { k -> catTotal.putIfAbsent(k, o.optInt(k)) }
        }
    }
    private fun writeTotals() { runCatching { repo.store.cacheWrite("cat_totals.json", org.json.JSONObject(catTotal.toMap()).toString()) } }

    fun status(): CatalogStatus {
        readTotals()
        val (m, s) = kindCounts()
        val cats = repo.vodCats.filter { "vod:${it.id}" !in repo.hidden }   // hidden categories are not counted
        fun sum(tab: String) = cats.filter { catForTab(it, tab) }.sumOf { catTotal[it.id] ?: 0 }
        return CatalogStatus(m, s, sum("movies"), sum("series"), cats.count { catTotal.containsKey(it.id) }, cats.size)
    }

    /** Page 1 of every category not counted yet, gently (same gaps and pause as all fetching): fills in the portal's totals. */
    /** Set when the person asks to load more or count the catalog: shorter gaps and a higher cap. One request at a time and the portal pause still apply. */
    @Volatile var fast = false
    private fun gap(): Long = if (fast) 100L + kotlin.random.Random.nextLong(151) else pageGap()

    fun countCatalog(): String {
        if (isXtream()) return "Xtream catalog is already counted"
        fast = true
        if (counting.isNotEmpty()) return "Already counting"
        if (stopped) return "Loading is stopped. Resume it first"
        readTotals()
        val todo = repo.vodCats.filter { "vod:${it.id}" !in repo.hidden && !catTotal.containsKey(it.id) }
        if (todo.isEmpty()) return "Every category is counted"
        scope.launch {
            var n = 0
            try {
                for (c in todo) {
                    if (stopped) break
                    while (repo.api.limiter.paused && !stopped) delay(1000)
                    delay(gap())
                    counting = "Counting ${++n} of ${todo.size}"
                    try {
                        val pg = repo.api.vodPage(c.id, 1, allowBig = false)
                        if (pg.total > 0 || pg.items.isEmpty()) { catTotal[c.id] = pg.total; totalsVer++ }
                    } catch (e: CancellationException) { throw e } catch (e: Exception) { /* skip this one */ }
                }
            } finally { counting = ""; totalsVer++; writeTotals() }
        }
        return "Counting the catalog in the background"
    }

    private var kindMemo: Triple<Int, Int, Int>? = null
    /** Titles saved so far: movies and series (counted once per catalog size, call off the main thread). */
    fun kindCounts(): Pair<Int, Int> {
        val list = all
        kindMemo?.let { if (it.first == list.size) return it.second to it.third }
        var s = 0
        for (i in list) if (i.isSeries) s++
        kindMemo = Triple(list.size, list.size - s, s)
        return (list.size - s) to s
    }
    val size: Int get() = all.size

    // ---- Languages ----

    private var catIndex: Pair<List<Cat>, Map<String, Cat>> = emptyList<Cat>() to emptyMap()
    private fun catOf(id: String): Cat? {
        val cats = repo.vodCats
        if (catIndex.first !== cats) catIndex = cats to cats.associateBy { it.id }
        return catIndex.second[id]
    }

    private val catLangMemo = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Language of a category name (memoized: it is asked for every title when grouping). */
    fun catLang(c: Cat): String = catLangMemo.getOrPut(c.title) { Tags.languageOrOther(c.title) }
    /** Languages a category belongs to: its name's language plus any language found among its titles. */
    fun catLangs(c: Cat): Set<String> = setOf(catLang(c)) + (catMix[c.id] ?: emptySet())
    /** The title's own tag ("[Hindi]", "|TA|", "Hindi Dubbed") wins; else its category's language; else Other. */
    fun itemLang(i: Item): String = i.parsed.lang.ifEmpty { catOf(i.cat)?.let { catLang(it) } ?: Tags.OTHER }

    /** Does a category belong on this tab? Name-based guess, used for category rows. */
    fun catForTab(c: Cat, tab: String): Boolean = when {
        tab != "series" && tab != "movies" -> true
        !repo.hasSeriesCats() -> true
        tab == "series" -> repo.isSeriesCat(c)
        else -> !repo.isSeriesCat(c)
    }

    /** Series: marked / named as a series, or listed in a series category ("TV SHOWS", "HINDI WEB SERIES"). */
    fun seriesItem(i: Item): Boolean = i.seriesLike || (i.kind == "vod" && catOf(i.cat)?.let { repo.isSeriesCat(it) } == true)

    fun wantItem(i: Item, tab: String): Boolean = when (tab) {
        "movies" -> !seriesItem(i)
        "series" -> seriesItem(i)
        else -> true
    }

    fun catLocked(i: Item): Boolean = catOf(i.cat)?.locked == true

    private fun visible(i: Item, showAdult: Boolean): Boolean {
        val cl = catLocked(i)
        return "vod:${i.cat}" !in repo.hidden && "title:${i.key}" !in repo.hidden &&
            if (showAdult) AdultContent.priv(i, cl) else !AdultContent.hard(i, cl)
    }

    /** Language -> count for the tab's picker: titles in the local catalog, or categories before it has loaded. */
    fun languages(tab: String): List<Pair<String, Int>> {
        val showAdult = repo.showAdult
        // Private mode lists the languages of every category (the picked ones decide what is loaded and searched for adult titles)
        val counts = if (hasData && !showAdult)
            all.filter { wantItem(it, tab) && visible(it, showAdult) }.groupingBy { itemLang(it) }.eachCount()
        else repo.vodCats.filter { (showAdult || repo.listOk(it.locked)) && catForTab(it, tab) }.groupingBy { catLang(it) }.eachCount()
        return counts.toList().sortedWith(compareBy<Pair<String, Int>> { it.first == Tags.OTHER }.thenByDescending { it.second })
    }
    /** What [languages] counts: "title" (local catalog) or "category". */
    val countUnit: String get() = if (hasData && !repo.showAdult) "title" else "category"

    fun selected(tab: String): Set<String>? = repo.store.langs(tab)
    /** True when [i] is in a language picked for [tab] (Home: either tab's); everything passes when none is picked or in Private mode. */
    fun langOk(i: Item, tab: String): Boolean {
        if (repo.showAdult) return true
        val l = (if (tab == "movies" || tab == "series") selected(tab) else (selected("movies").orEmpty() + selected("series").orEmpty()))
        return l.isNullOrEmpty() || itemLang(i) in l
    }

    fun cats(tab: String, langs: Set<String>?): List<Cat> {
        return repo.visibleVod().filter { repo.listOk(it.locked) && catForTab(it, tab) && (langs == null || catLang(it) in langs) }
    }

    /** A category's titles from the local catalog (portal order). */
    fun inCat(id: String): List<Item> = byCat[id] ?: emptyList()

    // ---- Loading (gentle, selected languages only) ----

    private fun langsAll(): Set<String> =
        if (repo.showAdult) {
            // Private mode follows the languages you picked; with none picked it looks through every language
            val sel = (selected("movies") ?: emptySet()) + (selected("series") ?: emptySet())
            if (sel.isNotEmpty()) sel else repo.vodCats.flatMap { catLangs(it) }.toSet()
        }
        else (selected("movies") ?: emptySet()) + (selected("series") ?: emptySet())

    /** Categories worth fetching for [langs]: name language selected, or titles of a selected language found in it. */
    fun wantedCats(langs: Set<String>, tab: String = ""): List<Cat> {
        if (langs.isEmpty()) return emptyList()
        return repo.visibleVod().filter { c ->
            // Private mode: adult (locked) categories always, other categories by the picked languages (adult titles are found inside them)
            (repo.showAdult || repo.listOk(c.locked)) && (tab.isEmpty() || catForTab(c, tab)) &&
                ((repo.showAdult && c.locked) || catLang(c) in langs || catMix[c.id]?.any { it in langs } == true)
        }
    }

    /** A language choice: fetch the newest page of the newly selected languages' categories (cached data is kept). */
    fun ensure(tab: String = "", langs: Set<String>? = null, @Suppress("UNUSED_PARAMETER") force: Boolean = false) {
        start()
        if (isXtream()) return
        indexKick()
        loadMarked()
        weekKick()
        // Private mode: its categories may never have been fetched (the saved catalog came from normal mode), so they come first
        val missing = repo.showAdult && wantedCats(langsAll()).any { !catNext.containsKey(it.id) }
        // A newly picked language: its categories' latest pages load now (only those), not the whole catalog
        if (all.isNotEmpty() && !langs.isNullOrEmpty() && wantedCats(langs).any { !catNext.containsKey(it.id) }) job("pick") { firstPages(langs) }
        // Don't bulk-request if we already have content for this tab
        if (all.isNotEmpty() && !force && !missing) return
        if ((!langs.isNullOrEmpty() || repo.showAdult) && (!isFresh() || missing)) job("first") { firstPages(langsAll()) }
    }

    /** Shows the saved copy at once; the portal is contacted only when the cache is missing or stale. */
    fun start() {
        val xtMode = isXtream()
        if (xtMode) { if (!repo.xt.configured()) return } else { if (repo.store.portal.isBlank()) return }
        val who = account()
        if (owner != who) {
            all = emptyList(); byCat = emptyMap(); catMix = emptyMap(); complete = false; refreshedAt = 0; diskLoaded = false
            catNext.clear(); catEnd.clear(); catTotal.clear(); fewSpent.clear(); knownKeys.clear(); indexes = CatalogIndexes()
            poolMemo.clear(); cardMemo.clear(); owner = who; version++
        }
        job("start") {
            if (!diskLoaded) runCatching { readDisk() }.onFailure { android.util.Log.w("TVstreamer", "catalog cache read failed", it) }
            if (xtMode) {
                if (hasData) repo.vodCats.forEach { catEnd += it.id }
                return@job
            }
            if (repo.vodCats.isEmpty()) return@job
            val now = System.currentTimeMillis()
            if (hasData && isFresh(now)) { indexKick(); weekKick(); return@job }   // zero portal calls on open (the indexer starts later, gently)
            if (hasData) { policy.recordAuto(now); savePolicy(); newest() }
            firstPages(langsAll())
            indexKick(); weekKick()
        }
    }

    /** Begin reading the on-disk catalog as soon as the app starts, without waiting for Repo.load(). */
    fun preload() { if ((isXtream() && repo.xt.configured()) || (!isXtream() && repo.store.portal.isNotBlank())) start() }

    /** Older titles for the tab's languages: next pages of the categories whose fetched titles are the newest. */
    fun more(tab: String = "", langs: Set<String>? = null, pages: Int = MORE_PAGES) {
        if (isXtream()) return
        val l = langs ?: langsAll()
        if (l.isEmpty()) return
        job("more") { morePages(l, tab, pages) }
    }

    fun fewResults(tab: String, langs: Set<String>, cards: Int) {
        if (isXtream() || cards >= FEW || stopped) return
        val k = tab + "|" + langs.sorted().joinToString(",")
        val spent = fewSpent[k] ?: 0
        if (spent >= FEW_BUDGET) return
        fewSpent[k] = spent + MORE_PAGES
        job("few") { if (wantedCats(langs, tab).any { !catNext.containsKey(it.id) }) firstPages(langs) else morePages(langs, tab, MORE_PAGES) }
    }

    @Volatile private var sweepSpent = 0
    @Volatile private var sweepAt = 0L
    /** Whether every category of the picked languages is fully saved (search then needs no portal at all). */
    fun fullySaved(): Boolean = if (isXtream()) hasData else { val l = langsAll(); l.isNotEmpty() && wantedCats(l).all { it.id in catEnd } }

    /**
     * 1.69 search sweep: a few more pages of the picked-language categories in the background, so the saved catalog
     * (what search looks in, offline) grows toward the whole catalog. Gentle: [SWEEP_PAGES] pages per sweep, one sweep
     * every [SWEEP_GAP], [SWEEP_BUDGET] pages per session, the same limiter / gaps / pause / Stop as every other fetch,
     * and nothing once those categories are complete. Resumes where it left off (catNext is saved).
     */
    fun searchSweep() {
        val now = System.currentTimeMillis()
        if (stopped || sweepSpent >= SWEEP_BUDGET || now - sweepAt < SWEEP_GAP || repo.api.limiter.paused) return
        val l = langsAll()
        if (l.isEmpty() || fullySaved()) return
        sweepAt = now; sweepSpent += SWEEP_PAGES
        job("sweep") { morePages(l, "", SWEEP_PAGES) }   // categories never fetched come first (see morePages)
    }

    // ---- Full title index (1.71, see CatalogIndexer) ----

    private val indexer by lazy {
        CatalogIndexer(catNext, catEnd, emptyPages).also { it.decodeDay(repo.store.sort("index_day", "")) }
    }
    @Volatile private var indexJob: Job? = null
    /** The background indexer is fetching pages now. */
    var indexing by mutableStateOf(false)
        private set
    /** Why the indexer last stopped ("" while running or never run). */
    var indexState by mutableStateOf("")
        private set
    private var indexPages = 0

    private val indexBumps = BumpThrottle(INDEX_BUMP_MS)

    private fun indexMayRun(): Boolean = IndexGate.canRun(stopped, repo.playing, repo.api.limiter.paused,
        repo.live.hasSaved(), repo.liveFetching, repo.liveOpen)

    // The picked languages and categories first, then every other category: the saved catalog grows toward the whole portal
    private fun indexWanted(): List<String> = wantedCats(langsAll()).map { it.id }

    /** Wanted categories fully indexed / all wanted categories (selected languages and categories). */
    fun indexProgress(): Pair<Int, Int> = indexer.progress(indexWanted())

    /**
     * Starts (or continues) indexing every page of the selected categories in the background. Gentle: one page at a
     * time with a pause, the portal limiter, the session cap and [CatalogIndexer.DAY_PAGES] a day; pauses while a
     * video plays or a stream link is being made, and on Stop. Resumes from the saved per-category cursor.
     */
    private var certJob: kotlinx.coroutines.Job? = null
    /** Background: looks up the age rating (R, TV-MA ...) of every title on TMDB, a few per second, while nothing plays. Kept on the device. */
    /** Progress of the rating scan, shown inside Private only. */
    var certDone by androidx.compose.runtime.mutableIntStateOf(0)
        private set
    var certTotal by androidx.compose.runtime.mutableIntStateOf(0)
        private set
    @Volatile private var certFast = false
    /** Private lists changed (AI verdicts, taste picks): build them again. */
    fun privateChanged() { poolMemo.clear(); version++ }

    /** "Scan now": starts the pass at once and without the slow pace (it still waits while something plays). */
    fun certScanNow() { certFast = true; certJob?.cancel(); certJob = null; certKick() }

    fun certKick() {
        if (certJob?.isActive == true) return
        certJob = scope.launch {
            var sinceBump = 0
            while (isActive && !stopped) {
                if (Tmdb.key.isBlank() || repo.playing || all.isEmpty()) { delay(15_000); continue }
                val cands = all.asSequence().filter { Tmdb.applies(it) }.distinctBy { Tmdb.cacheKey(it) }.toList()
                val unknown = cands.filter { !Certs.known(Tmdb.cacheKey(it)) }
                certTotal = cands.size; certDone = cands.size - unknown.size
                val todo = unknown.take(if (certFast) 120 else 30)
                if (todo.isEmpty()) {
                    if (sinceBump > 0) { Certs.save(); Certs.publish(); poolMemo.clear(); version++; sinceBump = 0 }
                    certFast = false
                    delay(600_000); continue
                }
                for (t in todo) {
                    if (repo.playing || stopped) break
                    Certs.lookup(t); sinceBump++; certDone++
                    delay(if (certFast) 40 else 150)
                }
                Certs.save()
                if (sinceBump >= 50) { Certs.publish(); poolMemo.clear(); version++; sinceBump = 0 }
            }
        }
    }

    private var weekJob: kotlinx.coroutines.Job? = null
    @Volatile private var weekAt = 0L
    /**
     * Keeps the last 7 days of the picked categories in the database: from page 1 (newest first) until a page reaches
     * titles older than a week. Gentle (the portal limiter, a pause between pages, nothing while a video plays or Live TV
     * loads, a page cap per category and per run) and at most every 30 minutes.
     */
    fun weekKick() {
        val now0 = System.currentTimeMillis()
        if (stopped || repo.store.portal.isBlank() || weekJob?.isActive == true || now0 - weekAt < WEEK_EVERY_MS) return
        weekJob = scope.launch {
            delay(6_000)
            if (!diskLoaded || repo.vodCats.isEmpty() || langsAll().isEmpty()) return@launch
            weekAt = System.currentTimeMillis()
            val cutoff = System.currentTimeMillis() - WEEK_MS
            var spent = 0
            for (id in indexWanted()) {
                var p = 1
                while (p <= WEEK_PAGES_PER_CAT && spent < WEEK_PAGES_MAX) {
                    if (!indexMayRun()) return@launch
                    val pg = work.withLock { if (stopped || repo.playing) null else page(id, p) } ?: return@launch
                    spent++
                    work.withLock {
                        val (next, add) = CatalogDisk.merge(all, pg.items, front = p == 1)
                        if (add.isNotEmpty()) { publish(next, add, bump = indexBumps.changed()); appendDisk(add) }
                        if (!catNext.containsKey(id) || (catNext[id] ?: 1) <= p) catNext[id] = p + 1
                    }
                    val oldest = pg.items.minOfOrNull { it.addedMs } ?: 0L
                    if (pg.items.isEmpty() || p >= pg.pages || oldest in 1 until cutoff || oldest == 0L) break
                    p++
                    delay(500L + kotlin.random.Random.nextLong(500))
                }
            }
            if (indexBumps.flush()) version++
            work.withLock { writeMeta() }
        }
    }

    fun indexKick() {
        // Light mode: nothing is crawled on its own. Only the pages the person opens, the latest ones of the picked
        // categories, and the explicit "Load more titles in background" / "Count the whole catalog" actions load more.
        // 2.13.4: the saved catalog grows quietly in the background (idle only: nothing plays, Live TV not open or loading,
        // a page every 1.5 to 3.5 s, 400 pages a day), so filters and rows have a large list to work from
        if (isXtream() || stopped || repo.store.portal.isBlank() || indexJob?.isActive == true) return
        indexJob = scope.launch {
            delay(20_000)   // let start-up and the first screen settle (a TV box is slow while it draws the first screens)
            if (!diskLoaded || repo.vodCats.isEmpty() || langsAll().isEmpty()) return@launch
            indexing = true; indexState = ""
            val stop = try {
                indexer.run(
                    wanted = ::indexWanted,
                    // 1.72: Live TV first: no index pages until the channel list is saved, while it is fetched, while
                    // Live TV is on screen or a video plays
                    canRun = ::indexMayRun,
                    fetch = { c, p -> work.withLock { if (stopped || repo.playing) null else page(c, p) } },
                    save = { _, items ->
                        work.withLock {
                            // Memory keeps a window per category plus the last week; the rest of what is crawled goes to the database only
                            val cutoff = System.currentTimeMillis() - WEEK_MS
                            val (inMem, dbOnly) = items.partition { (byCat[it.cat]?.size ?: 0) < MEM_PER_CAT || it.addedMs >= cutoff }
                            val saved = if (dbOnly.isEmpty()) 0 else runCatching { db().insert(dbOnly.filter { it.key !in knownKeys }, ::searchWords) }.getOrDefault(0)
                            val (next, add) = CatalogDisk.merge(all, inMem, front = false)
                            // 1.72: screens are told at most once a minute while indexing (each page used to rebuild
                            // every Home / Movies / Series shelf over the whole catalog, starving Live TV)
                            if (add.isNotEmpty()) { publish(next, add, bump = indexBumps.changed()); appendDisk(add) }
                            add.size + saved
                        }
                    },
                    persist = {
                        repo.store.saveSort("index_day", indexer.encodeDay())
                        if (++indexPages % 10 == 0) work.tryLock().let { ok -> if (ok) try { writeMeta() } finally { work.unlock() } }
                    },
                    gap = { delay(CatalogIndexer.GAP_MIN + kotlin.random.Random.nextLong(CatalogIndexer.GAP_MAX - CatalogIndexer.GAP_MIN) + (if (repo.playing) 1_500L else 0L)) }
                )
            } catch (e: CancellationException) { CatalogIndexer.Stop.PAUSED
            } finally { indexing = false; if (indexBumps.flush()) version++ }
            repo.store.saveSort("index_day", indexer.encodeDay())
            indexState = when (stop) {
                CatalogIndexer.Stop.DONE -> "done"
                CatalogIndexer.Stop.DAY_LIMIT -> "day"
                CatalogIndexer.Stop.PAUSED -> if (stopped) "stopped" else if (repo.playing) "playing"
                    else if (repo.liveOpen || repo.liveFetching || !repo.live.hasSaved()) "live" else "busy"
                CatalogIndexer.Stop.FAILED -> "later"
            }
            work.withLock { complete = wantedCats(langsAll()).all { it.id in catEnd }; writeMeta() }
        }
    }

    /** One line for Settings: how far the full title index is. */
    fun indexText(): String {
        val (doneCats, all) = indexProgress()
        if (all == 0) return "Pick languages on Movies / Series to index their titles"
        val base = "Title index: $doneCats of $all categories complete"
        return base + when {
            indexing -> " · indexing in the background"
            doneCats == all -> " · full list saved"
            indexState == "day" -> " · daily limit reached, continues tomorrow"
            indexState == "playing" -> " · paused while playing"
            indexState == "live" -> " · paused while Live TV is open or loading"
            indexState == "stopped" || stopped -> " · stopped"
            indexState == "later" || indexState == "busy" -> " · continues later"
            else -> ""
        }
    }

    /** A category grid / row ran out of saved titles: its next page. */
    fun moreInCat(id: String) {
        job("cat:$id") {
            // 2.12: the saved titles come first (instant, from the database); the portal is asked only when they run out
            var offset = byCat[id]?.size ?: 0
            repeat(4) {
                val rows = runCatching { db().page(id, offset, WINDOW) }.getOrDefault(emptyList())
                if (rows.isEmpty()) return@repeat
                offset += rows.size
                val fresh = rows.filter { it.key !in knownKeys }
                if (fresh.isNotEmpty()) {
                    val (next, add) = CatalogDisk.merge(all, fresh, front = false)
                    if (add.isNotEmpty()) publish(next, add)
                    return@job
                }
            }
            if (isXtream()) return@job
            // 2.15.8: three pages in one go, so a load-more adds about 3x the titles per wait
            repeat(MORE_PAGES) { if (id !in catEnd) { if (!fetchCat(id, front = false)) return@job } }
        }
    }
    fun catHasMore(id: String): Boolean = id !in catEnd

    /** Category page Refresh (1.97): when each category was last refreshed, so repeated presses never pull the portal again. */
    private val catRefreshedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    fun catRefreshWait(id: String, now: Long = System.currentTimeMillis()): Long = CatRefresh.wait(catRefreshedAt[id] ?: 0L, now)

    /**
     * Refresh on a category page: page 1 of that one category (new titles go in front), queued behind any running
     * library job and paced like every other page (gap between pages, session cap, portal pause). Once per
     * category every 10 minutes. The saved titles stay on screen meanwhile.
     */
    fun refreshCat(id: String): String {
        if (isXtream()) { ingestXtream(force = true); return "Refreshing Xtream catalog…" }
        val now = System.currentTimeMillis()
        val wait = catRefreshWait(id, now)
        if (wait > 0) return "Refreshed a moment ago. To keep your provider happy, try again in ${(wait + 59_999) / 60_000} min."
        if (repo.api.limiter.paused) return busyText(repo.api.limiter.pauseLeft())
        if (stopped) return "Loading is stopped. Resume it in Settings first."
        catRefreshedAt[id] = now
        job("refresh:$id") {
            val pg = page(id, 1) ?: return@job
            val (next, add) = CatalogDisk.merge(all, pg.items, front = true)
            if (add.isNotEmpty()) { publish(next, add); appendDisk(add) }
            if (!catNext.containsKey(id)) catNext[id] = 2
            if (pg.pages > 1 && id in catEnd && add.isNotEmpty()) catEnd -= id
            note = if (add.isEmpty()) "No new titles in this category" else "${add.size} new ${if (add.size == 1) "title" else "titles"} added"
            writeMeta()
        }
        return "Checking this category for new titles…"
    }

    /** Titles found by a portal search: kept with the rest. */
    fun merge(items: List<Item>) {
        val add = items.filter { it.kind == "vod" }
        if (add.isEmpty()) return
        val (next, fresh) = CatalogDisk.merge(all, add)
        if (fresh.isEmpty()) return
        publish(next, fresh); scope.launch { work.withLock { appendDisk(fresh); writeMeta() } }
    }

    /** Stop button: cancels the running fetch; nothing more is fetched in the background until [resume]. */
    fun stop() {
        stopped = true; current?.cancel(); indexJob?.cancel(); loading = false
        note = "Loading stopped. Saved titles still work; Settings > Refresh library or Resume continues."
    }
    fun resume() { stopped = false; note = ""; sessionPages = 0; start() }

    /** Settings > Refresh library: re-reads page 1 of the selected categories, at most once every 10 minutes. */
    fun requestManual(): String {
        if (isXtream()) {
            stopped = false
            repo.refreshLists { ingestXtream(force = true) }
            return "Refreshing Xtream catalog in the background"
        }
        val now = System.currentTimeMillis()
        val wait = policy.manualWait(now)
        if (wait > 0) return "Refreshed a moment ago. To keep your provider happy, the next refresh is possible in ${(wait + 59_999) / 60_000} min."
        if (repo.api.limiter.paused) return busyText(repo.api.limiter.pauseLeft())
        policy.recordManual(now); savePolicy()
        stopped = false; sessionPages = 0
        repo.refreshLists { job("manual") { newest(); firstPages(langsAll()) } }
        return "Checking the portal for new titles in the background"
    }
    fun manualWait(): Long = policy.manualWait(System.currentTimeMillis())

    /** Several stream failures in a short time: re-read page 1, at most twice a day and 4 h apart. */
    fun reportFailure() {
        val now = System.currentTimeMillis()
        if (!failures.hit(now, 0) || stopped || !policy.earlyAllowed(now)) return
        policy.recordEarly(now); savePolicy()
        repo.refreshLists { job("early") { newest() } }
    }

    /** Runs [f] after the current library job (one at a time); the same request is not queued twice. */
    private fun job(key: String, f: suspend () -> Unit) {
        if (stopped || !queued.add(key)) return
        scope.launch {
            try {
                work.withLock {
                    queued.remove(key)
                    if (stopped) return@withLock
                    coroutineScope { current = launch { f() }; current?.join() }
                }
            } finally { queued.remove(key); loading = false; loadingCat = "" }
        }
    }

    private fun publish(items: List<Item>, added: List<Item>? = null, bump: Boolean = true) {
        // Pages of an index run arrive already merged without duplicates: no full-catalog pass per page
        val l = if (added != null) items else items.distinctBy { it.key }
        all = l
        if (added != null && knownKeys.isNotEmpty()) knownKeys.addAll(added.map { it.key }) else { knownKeys.clear(); knownKeys.addAll(l.map { it.key }) }
        val incremental = added != null && added.isNotEmpty() && indexes.byCat.isNotEmpty()
        runCatching {
            if (incremental) {
                val bc = byCat.toMutableMap()
                for (i in added!!) bc[i.cat] = (bc[i.cat] ?: emptyList()) + i
                byCat = bc
                val mix = catMix.toMutableMap()
                for (i in added) if (i.parsed.lang.isNotEmpty()) mix[i.cat] = (mix[i.cat] ?: emptySet()) + i.parsed.lang
                catMix = mix
                indexes = CatalogIndexes.append(indexes, added, { if (seriesItem(it)) "series" else "movies" }, { itemLang(it) })
            } else {
                val bc = l.groupBy { it.cat }
                byCat = bc
                catMix = bc.mapValues { (_, v) -> v.asSequence().filter { it.parsed.lang.isNotEmpty() }.map { it.parsed.lang }.toSet() }
                indexes = CatalogIndexes.build(l, { if (seriesItem(it)) "series" else "movies" }, { itemLang(it) })
            }
        }.onFailure {
            android.util.Log.w("TVstreamer", "catalog index failed", it)
            val bc = l.groupBy { it.cat }
            byCat = bc
            catMix = bc.mapValues { (_, v) -> v.asSequence().filter { it.parsed.lang.isNotEmpty() }.map { it.parsed.lang }.toSet() }
        }
        // Screens only re-read (and drop their memos) when told: at most once per INDEX_BUMP_MS while indexing
        if (bump) { poolMemo.clear(); cardMemo.clear(); version++ }
    }

    /** One page, gently: a random gap first, at most one calm retry; null = stop (busy, not answering, cap, stopped). */
    private suspend fun page(cat: String, p: Int, refresh: Boolean = false): Stalker.VodPage? {
        if (stopped) return null
        if (sessionPages >= (if (fast) FAST_PAGES else SESSION_PAGES)) { note = "Loaded enough for now ($sessionPages pages this session). More loads next time you open the app."; return null }
        if (repo.api.limiter.paused) { note = busyText(repo.api.limiter.pauseLeft()); return null }
        delay(gap())
        // 1.70: a channel / title being started goes first (its create_link is not queued behind catalog pages)
        var waited = 0
        while ((repo.api.linkBusy.get() > 0 || System.currentTimeMillis() - repo.api.lastLinkAt < 20_000) && waited < 60) { delay(500); waited++ }
        repeat(2) { attempt ->
            try {
                sessionPages++
                return repo.api.vodPage(cat, p, fresh = p == 1 && !catNext.containsKey(cat), allowBig = !refresh).also {
                    if (note.startsWith("The portal")) note = ""
                    if (cat != "*" && it.total > 0) { catTotal[cat] = it.total; totalsVer++ }
                }
            } catch (e: CancellationException) { throw e
            } catch (e: PortalBusyException) { note = e.message ?: ""; return null
            } catch (e: Exception) {
                if (attempt == 0) delay(5_000L + pageGap())
                else note = "The portal is not answering right now; saved titles still work. It will try again later."
            }
        }
        return null
    }

    /** Returns false when fetching should stop. */
    private suspend fun fetchCat(id: String, front: Boolean): Boolean {
        if (id in catEnd) return true
        loading = true
        loadingCat = catOf(id)?.title.orEmpty()
        val p = catNext[id] ?: 1
        val pg = page(id, p) ?: return false
        applyPage(id, p, pg, front)
        return true
    }

    /** Merges one fetched page into the catalog (callers that fetch in parallel apply under [applyLock]). */
    private fun applyPage(id: String, p: Int, pg: Stalker.VodPage, front: Boolean) {
        val (next, add) = CatalogDisk.merge(all, pg.items, front = front)
        if (add.isNotEmpty()) { publish(next, add); appendDisk(add) }
        catNext[id] = p + 1
        // A page with nothing new twice in a row = the portal repeats itself (answers page 1 again): stop paging
        val empty = if (add.isEmpty()) (emptyPages[id] ?: 0) + 1 else 0
        emptyPages[id] = empty
        if (pg.items.isEmpty() || p >= pg.pages || Paging.endAfterEmpty(empty)) catEnd += id
    }

    private val applyLock = Mutex()

    /** Page 1 of each selected-language category not fetched yet. */
    private suspend fun firstPages(langs: Set<String>) {
        // Latest page of the first few categories now; the rest as they are opened (see fewResults / morePages)
        val todo = wantedCats(langs).filter { !catNext.containsKey(it.id) }.take(FIRST_CATS)
        if (todo.isEmpty()) return
        done = 0; total = todo.size
        try {
            // 2.12: three categories at a time (the portal limiter still spaces the requests; this overlaps the waiting)
            val gate = kotlinx.coroutines.sync.Semaphore(FIRST_PARALLEL)
            loading = true
            coroutineScope {
                todo.map { c ->
                    launch {
                        gate.acquire()
                        try {
                            if (c.id in catEnd || repo.api.limiter.paused) return@launch
                            val p = catNext[c.id] ?: 1
                            val pg = page(c.id, p) ?: return@launch
                            applyLock.withLock { applyPage(c.id, p, pg, front = false); done++ }
                        } finally { gate.release() }
                    }
                }.forEach { it.join() }
            }
        } finally { finishBatch(langs) }
    }

    /** Next pages, newest first across categories: the category whose oldest fetched title is the most recent goes next. */
    private suspend fun morePages(langs: Set<String>, tab: String, n: Int) {
        done = 0; total = n
        try {
            repeat(n) {
                val c = wantedCats(langs, tab).filter { it.id !in catEnd }
                    .maxByOrNull { c -> byCat[c.id]?.minOfOrNull { it.addedMs } ?: Long.MAX_VALUE } ?: return
                if (!fetchCat(c.id, front = false)) return
                done++
            }
        } finally { finishBatch(langs) }
    }

    /** Daily / manual refresh: page 1 of the selected categories already fetched; new titles go in front. */
    private suspend fun newest() {
        val cats = wantedCats(langsAll()).filter { catNext.containsKey(it.id) }.take(FIRST_CATS)
        if (cats.isEmpty()) return
        done = 0; total = cats.size
        var ok = false
        try {
            for (c in cats) {
                val pg = page(c.id, 1, refresh = true) ?: break
                ok = true; done++
                val (next, add) = CatalogDisk.merge(all, pg.items, front = true)
                if (add.isNotEmpty()) { publish(next, add); appendDisk(add) }
                if (pg.pages > 1 && c.id in catEnd && add.isNotEmpty()) catEnd -= c.id
            }
            if (ok) refreshedAt = System.currentTimeMillis()
        } finally { finishBatch(langsAll()) }
    }

    private fun finishBatch(langs: Set<String>) {
        loading = false
        complete = wantedCats(langs).all { it.id in catEnd }
        if (refreshedAt == 0L && hasData) refreshedAt = System.currentTimeMillis()
        writeMeta()
    }

    // ---- Disk: meta JSON + append-only item file; indexes in a third file ----

    private fun applyMeta(h: CatalogMeta) {
        refreshedAt = h.refreshedAt
        catNext.clear(); catNext.putAll(h.catNext)
        catEnd.clear(); catEnd.addAll(h.catEnd)
        if (h.version < 2) {
            all.map { it.cat }.distinct().forEach { catNext[it] = 2; catEnd += it }
        }
    }

    /**
     * 2.15.13: one-shot bulk load for an Xtream Codes account (Shamel-style providers): movie and series categories
     * and their titles arrive in full, no paging engine, no MAC. Series episodes are fetched when a series is opened
     * (Seasons / Stalker.episodes has no Xtream counterpart yet; opening a series from this source shows no episodes
     * until that is wired).
     */
    fun ingestXtream(force: Boolean = false) {
        if (repo.store.sourceType != "xtream" || !repo.xt.configured()) return
        job("xtream") {
            loading = true
            loadingCat = "Xtream catalog"
            try {
                val vc = runCatching { repo.xt.vodCats() }.getOrDefault(emptyList())
                val sc = runCatching { repo.xt.seriesCats() }.getOrDefault(emptyList())
                val vodItems = runCatching { repo.xt.allVodStreams(vc) }.getOrDefault(emptyList())
                val seriesItems = runCatching { repo.xt.allSeries(sc) }.getOrDefault(emptyList())
                // Clean the reseller panel's category names and fold duplicates/near-duplicates into one
                // shelf each, instead of showing them in whatever messy, random order the panel returns.
                val (cats, catRemap) = XtreamCatClean.clean((vc + sc).distinctBy { it.id })
                repo.vodCats = cats
                runCatching { repo.store.cacheWrite("vod.json", catsJson(cats).toString()) }
                val items = (vodItems + seriesItems)
                    .map { if (it.cat in catRemap) it.copy(cat = catRemap.getValue(it.cat)) else it }
                    .distinctBy { it.key }
                val d = db()
                if (force) runCatching { d.clear() }
                runCatching { d.insert(items, ::searchWords) }
                owner = account()
                refreshedAt = System.currentTimeMillis()
                complete = true
                diskLoaded = true
                catEnd.clear()
                cats.forEach { catEnd += it.id }
                catTotal.clear()
                items.groupingBy { it.cat }.eachCount().forEach { (k, n) -> if (k.isNotEmpty()) catTotal[k] = n }
                totalsVer++
                writeTotals()
                writeMeta()
                publish(items)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("TVstreamer", "xtream catalog load failed", e)
            } finally {
                loading = false
                loadingCat = ""
            }
        }
    }

    /**
     * start() reads the on-disk catalog inside its own fire-and-forget job() - fine for the indexing
     * work that follows, but Repo.loadNow() was checking hasData/vodCats right after calling start()
     * to decide whether a network refresh is even needed, before that job had gotten a chance to run.
     * hasData was therefore false on every cold start regardless of what was actually cached, forcing
     * a full reload every single launch. This does the disk read (or nothing, if already done) and
     * returns once it's actually in memory, so that decision is made on real data.
     */
    fun ensureDiskLoaded() { if (!diskLoaded) runCatching { readDisk() }.onFailure { android.util.Log.w("TVstreamer", "catalog cache read failed", it) } }

    private fun readDisk() {
        diskLoaded = true
        runCatching {
            val metaF = repo.store.cacheFile(META)
            val bodyF = repo.store.cacheFile(BODY)
            val legacy = repo.store.cacheFile(FILE)
            var h: CatalogMeta? = CatalogDisk.readMeta(metaF)
            if (h != null && h.account.isNotEmpty() && h.account != owner) return
            val d = db()
            // One-time move of the old catalog files into the database. A huge one (old full crawls) is dropped instead:
            // the latest pages of the picked categories reload in seconds.
            if (bodyF.exists() || legacy.exists()) {
                if (bodyF.exists() && bodyF.length() > BODY_RESET_BYTES) {
                    android.util.Log.w("TVstreamer", "old catalog too big (${bodyF.length()} bytes): starting light")
                    h = null; repo.store.cacheDelete(META)
                } else if (d.count() == 0L) {
                    var old: List<Item> = emptyList()
                    if (bodyF.exists()) old = CatalogDisk.readBody(bodyF)
                    else CatalogDisk.readLegacy(legacy, owner)?.let { h = it.first; old = it.second }
                    d.insert(old, ::searchWords)
                }
                repo.store.cacheDelete(BODY); repo.store.cacheDelete(FILE); repo.store.cacheDelete(INDEX)
            }
            // The newest titles of every category, plus everything added in the last week (so filters and rows cover the week)
            val items = (d.load(WINDOW) + d.since(System.currentTimeMillis() - WEEK_MS).take(4000)).distinctBy { it.key }
            if (items.isEmpty()) { if (h == null) readOldCache(); return }
            val meta = h
            if (meta != null) applyMeta(meta)
            // A category with more saved titles than the window: its pages load again from page 2 (duplicates are ignored)
            // as you scroll, so nothing is skipped
            val saved = d.counts()
            val inMem = items.groupingBy { it.cat }.eachCount()
            for ((cat, n) in saved) if (n > (inMem[cat] ?: 0)) catEnd -= cat   // more saved than held: moreInCat reads them from the database first
            publish(items)
        }.onFailure { android.util.Log.w("TVstreamer", "catalog cache read failed", it) }
    }

    @Volatile private var dbOwner = ""
    @Volatile private var dbRef: CatalogDb? = null
    /** The account's saved catalog (a database file per account). */
    private fun db(): CatalogDb = synchronized(this) {
        if (dbRef == null || dbOwner != owner) {
            dbRef?.close()
            dbRef = CatalogDb(repo.store.cacheFile("catalog-" + Integer.toHexString(owner.hashCode()) + ".db"))
            dbOwner = owner
        }
        dbRef!!
    }

    private fun searchWords(i: Item): String =
        (SearchIndex.words(i.name) + SearchIndex.words(itemLang(i)) + SearchIndex.words(i.cast) + SearchIndex.words(i.director) +
            SearchIndex.words(i.year) + (catOf(i.cat)?.let { SearchIndex.words(it.title) } ?: emptyList())).distinct().joinToString(" ")

    @Volatile private var markedLoaded = -1
    /** Private mode: every title marked "Parental guide" is brought into memory, wherever it was saved, so Movies and Shows list them all. */
    fun loadMarked() {
        val marks = AdultContent.marks.filter { it.startsWith("vod:") }
        if (!repo.showAdult || marks.isEmpty() || markedLoaded == marks.size) return
        job("marked") {
            val missing = marks.filter { it !in knownKeys }
            val items = if (missing.isEmpty()) emptyList() else runCatching { db().byKeys(missing) }.getOrDefault(emptyList())
            markedLoaded = marks.size
            // job() already holds the library lock: taking it again here would wait on itself and freeze every later load
            if (items.isNotEmpty()) {
                val (next, add) = CatalogDisk.merge(all, items, front = false)
                if (add.isNotEmpty()) publish(next, add)
            }
        }
    }

    /** Saved titles matching every word, including those not held in memory (search uses the whole saved catalog). */
    fun dbSearch(words: List<String>): List<Item> =
        runCatching { db().search(words).filter { it.key !in knownKeys } }.getOrDefault(emptyList())

    private fun readOldCache() {
        runCatching {
            val o = JSONObject(repo.store.cacheRead("lib.json") ?: return)
            val cats = o.optJSONObject("c") ?: return
            val items = ArrayList<Item>()
            cats.keys().forEach { id -> items += cats.getJSONArray(id).toItems() }
            if (items.isNotEmpty()) publish(items)
        }
    }

    private fun appendDisk(add: List<Item>) {
        if (add.isEmpty()) return
        runCatching { db().insert(add, ::searchWords) }
            .onFailure { android.util.Log.w("TVstreamer", "catalog save failed", it) }
    }

    private fun writeMeta() {
        runCatching {
            val meta = CatalogMeta(3, owner, refreshedAt, all.size, catNext.toMap(), catEnd.toSet())
            CatalogDisk.writeMeta(repo.store.cacheFile(META), meta)
            repo.store.cacheDelete("lib.json")
        }.onFailure { android.util.Log.w("TVstreamer", "catalog meta write failed", it) }
    }

    /** Everything for the tab: not hidden / locked, language-filtered per title, classified per title (movie vs series), unique. */
    fun pool(tab: String, langs: Set<String>?): List<Item> {
        val showAdult = repo.showAdult
        val k = CatalogIndexes.poolKey(tab, langs) + "|" + showAdult + "|" + repo.hidden.size + "|" + repo.mode() + "|" + Certs.version
        poolMemo[k]?.let { return it }
        val keys = when {
            langs.isNullOrEmpty() -> indexes.pools["$tab|*"]
            langs.size == 1 -> indexes.pools[CatalogIndexes.poolKey(tab, langs)]
            else -> null
        }
        val src = if (keys != null && knownKeys.isNotEmpty()) {
            val byKey = all.associateBy { it.key }
            keys.mapNotNull { byKey[it] }
        } else all.filter { wantItem(it, tab) }
        val out = src.filter { visible(it, showAdult) && (langs == null || itemLang(it) in langs) }
        poolMemo[k] = out
        return out
    }

    /** All loaded items (any language), for "Versions". */
    fun everything(): List<Item> = if (hasData) all else repo.rows.values.flatten().distinctBy { it.key }

    // ---- Versions ----

    /** A row's filter: a genre, or "cert:R" for an age rating (Private mode). */
    fun matchesGenre(g: Group, genre: String): Boolean =
        when {
            genre.startsWith("cert:") -> Certs.certOf(g.best) == genre.removePrefix("cert:")
            genre == "q:hd" -> g.best.parsed.rank >= 4     // WEB-DL, 720p, 1080p, 4K: no CAM, TS or SD prints
            genre == "q:4k" -> g.best.parsed.rank >= 6
            else -> genre in genresOf(g.best)
        }

    fun groupKey(i: Item): String = "${if (seriesItem(i)) "tv" else "mv"}|${Tags.norm(i.parsed.title)}"

    /** Best version first: quality rank, then not dubbed, then has poster. CAM is rank 0 so it is last. */
    private val bestFirst = compareByDescending<Item> { it.parsed.rank }.thenBy { it.parsed.dub }.thenByDescending { it.img.isNotEmpty() }

    /**
     * Group same title + year. Versions without a year join the biggest group with that title;
     * different years (remakes) stay apart. Standalone episode entries are grouped into their show.
     */
    fun groups(items: List<Item>): List<Group> {
        val out = mutableListOf<Group>()
        val order = LinkedHashMap<String, MutableList<Item>>()
        items.forEach { order.getOrPut(groupKey(it)) { mutableListOf() } += it }
        for ((k, list) in order) {
            val byYear = list.groupBy { it.yearNum }
            val years = byYear.keys.filter { it > 0 }
            if (years.size <= 1) out += Group("$k|${years.firstOrNull() ?: ""}", list.sortedWith(bestFirst))
            else {
                val main = years.maxBy { byYear[it]!!.size }
                years.forEach { y ->
                    val l = byYear[y]!! + (if (y == main) byYear[0] ?: emptyList() else emptyList())
                    out += Group("$k|$y", l.sortedWith(bestFirst))
                }
            }
        }
        // Keep the incoming (portal / sorted) order of the first item of each group
        val pos = items.withIndex().associate { it.value.key to it.index }
        return out.sortedBy { g -> g.items.minOf { pos[it.key] ?: Int.MAX_VALUE } }
    }

    fun versionsOf(item: Item): List<Item> {
        val k = groupKey(item)
        val y = item.yearNum
        val same = everything().filter { groupKey(it) == k && (y == 0 || it.yearNum == 0 || it.yearNum == y) && !it.isEpisode() }
        return (same + item).distinctBy { it.key }.sortedWith(bestFirst)
    }

    /** A show made of loose "Show S01E02" entries: one card that opens a season / episode list. */
    fun syntheticSeries(eps: List<Item>): Item {
        val first = eps.first()
        val t = first.parsed.title
        return Item("vod", "grp:" + Tags.norm(t).replace(' ', '_'), t, "", first.cat, -1, first.locked,
            img = eps.firstOrNull { it.img.isNotEmpty() }?.img ?: "", desc = first.desc, year = first.year,
            rating = first.rating, genre = first.genre, added = eps.maxByOrNull { it.addedMs }?.added ?: "")
    }

    /** Episodes of a synthetic show, numbered from their names. */
    fun syntheticEpisodes(series: Item): List<Item> {
        val norm = series.id.removePrefix("grp:").replace('_', ' ')
        return everything().filter { !it.isSeries && it.kind == "vod" && Tags.hasEpisodeMarker(it.name) && Tags.norm(it.parsed.title) == norm }
            .map { e -> val (s, _) = Tags.episodeOf(e.name); e.copy(season = if (s > 0) "Season $s" else "Season 1", length = e.length) }
            .let { EpisodeOrder.sort(it) }.distinctBy { it.key }
    }

    /** Groups for display: loose episode entries collapse into one synthetic show per title. */
    fun cards(items: List<Item>): List<Group> {
        val k = items.size.toString() + ":" + (items.firstOrNull()?.key ?: "") + ":" + (items.lastOrNull()?.key ?: "")
        if (items.size > 20) cardMemo[k]?.let { return it }
        val (loose, rest) = items.partition { !it.isSeries && !it.isEpisode() && Tags.hasEpisodeMarker(it.name) }
        val shows = loose.groupBy { Tags.norm(it.parsed.title) }.values.map { syntheticSeries(it) }
        return groups(rest + shows).also { if (items.size > 20) cardMemo[k] = it }
    }

    // ---- Sorting (missing values always sort last) ----

    private fun metaOf(i: Item) = Tmdb.cached(i)?.takeIf { it.found }

    /** IMDb (OMDb) rating, else the portal's rating (rating_imdb first), else TMDB's vote. 0 = missing. */
    fun ratingOf(i: Item): Double {
        val m = metaOf(i)
        return m?.imdbRating?.toDoubleOrNull() ?: i.ratingNum.takeIf { it > 0 } ?: m?.rating?.toDoubleOrNull() ?: 0.0
    }

    /** Release as yyyymmdd: TMDB release date, else the year from the portal or the title. 0 = missing. */
    fun releaseOf(i: Item): Int {
        metaOf(i)?.released?.takeIf { it.length >= 10 }?.let { d -> d.replace("-", "").take(8).toIntOrNull()?.let { return it } }
        val y = i.yearNum.takeIf { it > 0 } ?: metaOf(i)?.year?.toIntOrNull() ?: 0
        return if (y > 0) y * 10000 + 1231 else 0
    }

    /**
     * Sort groups. Items with the field missing (no "added" date, no year, no rating) go LAST,
     * in their original order; the others are ordered newest / highest first (A–Z ascending).
     */
    fun sort(groups: List<Group>, mode: String): List<Group> {
        // Keys are read once per group: the metadata cache fills in the background, and a key that changes
        // while the sort runs breaks its ordering rules (the crash on opening a profile)
        return when (mode) {
            Sorts.ADDED -> groups.map { g -> g to g.items.maxOf { x -> x.addedMs } }
                .sortedWith(compareBy<Pair<Group, Long>> { if (it.second > 0) 0 else 1 }.thenByDescending { it.second }).map { it.first }
            Sorts.YEAR -> groups.map { g -> g to releaseOf(g.best) }
                .sortedWith(compareBy<Pair<Group, Int>> { if (it.second > 0) 0 else 1 }.thenByDescending { it.second }).map { it.first }
            Sorts.RATING -> groups.map { g -> g to ratingOf(g.best) }
                .sortedWith(compareBy<Pair<Group, Double>> { if (it.second > 0) 0 else 1 }.thenByDescending { it.second }).map { it.first }
            Sorts.AZ -> groups.map { g -> g to Tags.norm(g.best.parsed.title).ifEmpty { "\uFFFF" } }.sortedBy { it.second }.map { it.first }
            else -> groups
        }
    }

    fun genresOf(i: Item): List<String> =
        (metaOf(i)?.genres?.takeIf { it.isNotEmpty() } ?: i.genre).split(',', '/', '|').map { it.trim() }.filter { it.length > 1 }
}

/**
 * Counts stream failures in a sliding window: true (and the count starts over) when [limit] happened within [window] ms
 * and the last refresh is at least [minGap] ms old.
 */
class FailureWindow(private val limit: Int, private val window: Long, private val minGap: Long) {
    private val times = ArrayDeque<Long>()
    @Synchronized fun hit(now: Long, lastRefresh: Long): Boolean {
        times.addLast(now)
        while (times.isNotEmpty() && now - times.first() > window) times.removeFirst()
        if (times.size < limit || now - lastRefresh < minGap) return false
        times.clear()
        return true
    }
    @get:Synchronized val count: Int get() = times.size
}
