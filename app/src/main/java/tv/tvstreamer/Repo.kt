package tv.tvstreamer

import kotlinx.coroutines.sync.withLock

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.json.JSONObject

private val MOVIE_W = setOf("movie", "movies", "film", "films")
private val LIVE_W = setOf("channel", "channels", "live", "tv")
private val STOP = MOVIE_W + LIVE_W + setOf("show", "shows", "watch", "play", "open", "search", "for", "the", "of")
private val LANGS = setOf("hindi", "english", "tamil", "telugu", "malayalam", "kannada", "punjabi",
    "bengali", "marathi", "gujarati", "urdu", "arabic", "spanish", "french", "korean")
private val YEAR = Regex("(19|20)\\d\\d")
private val SERIES_CAT = Regex("(?i)(series|serie|séries|tv ?shows?|\\bshows?\\b|seasons?|episod|dramas?|novelas?|sitcom|anime|docuseries|k-?drama)")


class Repo(private val ctx: Context, val profile: String = ProfileIds.MAIN) {
    val store = Store(ctx, profile)
    val api = Stalker(store)
    /** 2.15.13: a second source type (Xtream Codes API: server + user + pass, no MAC). Only used when store.sourceType == "xtream". */
    val xt = Xtream(store)
    /** Lets Library (same package) feed Xtream's channel list through the normal Live TV pipeline. */
    fun ingestLive(cats: List<Cat>, items: List<Item>) = setLive(cats, items)
    /** Stream headers for ExoPlayer playback, matching the active source type. */
    fun streamHeaders(): Map<String, String> = if (store.sourceType == "xtream") xt.streamHeaders() else api.streamHeaders()
    /** Recent network/API replies for Settings > Portal Replies / Stream log. */
    fun debugLog(): String = if (store.sourceType == "xtream") xt.debugLog() else api.debugLog()
    /** Resets all in-memory state, disk caches, image/HTTP caches for Clear & reload / provider switch. */
    fun resetForWipe() {
        api.reset(); xt.reset()
        live.clear(); epg.clear(); seasons.clear()
        LiveLinkCache.clear()
        Images.clear(ctx)
        runCatching { Net.portal.connectionPool.evictAll() }
        vodCats = emptyList(); liveCats = emptyList(); channels = emptyList(); rawChannels = emptyList()
        rawByKey = emptyMap(); rawSource = null; liveModels.clear(); liveModelLast = LiveModel.EMPTY
        clearRows(); searchCache.clear()
        fetchedAt = 0L; listsAt = 0L; localShown = false
        hidden = emptySet(); favs = emptyList(); chNames = emptyMap(); folders = FolderSet()
        vodOrder = emptyList(); liveOrder = emptyList()
    }
    /** Movies / series of the selected languages, loaded in the background (see Library). */
    val lib = Library(this)
    /** Series seasons / episodes, saved on disk per series and season and fetched one season at a time. */
    val seasons = Seasons(api, store.cacheDir("seasons"), xt = xt, isXtream = { store.sourceType == "xtream" })

    // 1.72: lib.preload() moved to the end of the constructor (it started a background job that read fields not set yet)
    init { AdultContent.marks = store.adultMarks; AdultContent.off = store.adultOff; Tmdb.init(ctx, store.tmdbKey, store.omdbKey, profile); Gemini.useKey(store.geminiKey) }

    var liveCats by mutableStateOf(emptyList<Cat>())
    var vodCats by mutableStateOf(emptyList<Cat>())
    /** Channels with the user's display names (what every screen shows); [rawChannels] has the portal's names. */
    var channels by mutableStateOf(emptyList<Item>())
    var rawChannels by mutableStateOf(emptyList<Item>())
        private set
    private var rawByKey: Map<String, Item> = emptyMap()
    var chNames by mutableStateOf(store.chNames())
        private set
    var status by mutableStateOf("")
    var hidden by mutableStateOf(store.hidden)
    /** Favourites: movies / series from the saved list, channels from the My Channels folders (see FolderSet). */
    var favs by mutableStateOf(store.list("fav"))
    var lastLiveCat by mutableStateOf("")
    var lastLiveIndex by mutableStateOf(0)
    var lastLiveCatId by mutableStateOf("")
    var folders by mutableStateOf(FolderSet())
        private set
    var vodOrder by mutableStateOf(store.catOrder("vod"))
    var liveOrder by mutableStateOf(store.catOrder("itv"))

    /** First page of each VOD category (Home rows, category samples). Loaded only when a row scrolls into view. */
    val rows = mutableStateMapOf<String, List<Item>>()
    val rowMore = mutableStateMapOf<String, Boolean>()
    val rowErrors = mutableStateMapOf<String, String>()
    private val rowGate = Semaphore(3)
    /** Scroll positions and last focused card per screen, so Back returns to the same place. */
    val listStates = mutableMapOf<String, LazyListState>()
    val gridStates = mutableMapOf<String, LazyGridState>()
    val lastFocus = mutableMapOf<String, String>()
    /** An item (poster / channel tile) got focus on [screen]: remembered separately so closing Search returns to it. */
    fun focusItem(screen: String, key: String) { lastFocus[screen] = key; lastFocus[SearchReturn.itemKey(screen)] = key }
    var catFilter by mutableStateOf("")

    /** 1.73: display names / saved-sort time of the last [setLive] (start-up log). */
    private var lastNamesMs = 0L
    private var lastIndexMs = 0L
    private var lastSortedFromDisk = false

    private fun setLive(lc: List<Cat>, ch: List<Item>) {
        val t0 = System.nanoTime()
        val lockedIds = lc.filter { it.locked }.map { it.id }.toSet()
        val cats = LiveCatalog.withMissingCats(lc, ch)
        val groups = cats.associate { it.id to it.title }
        // Readable names (also for channels cached by older versions); number-only names become "Channel N · Group"
        val raw = ch.map { it.copy(locked = it.locked || it.cat in lockedIds, name = ChannelTitle.display(it.name, it.num, groups[it.cat].orEmpty())) }
        val t1 = System.nanoTime()
        // 1.73: the saved sort is read before the channels are published (the first layout is the final one), and
        // with the same category list Live TV uses (1.72 sorted with the portal's list here and the completed list on
        // the Live TV screen: two keys, so the saved sort missed and channels were sorted again and again).
        lastSortedFromDisk = liveIndex.loadSavedNow(raw, cats)
        lastNamesMs = (t1 - t0) / 1_000_000; lastIndexMs = (System.nanoTime() - t1) / 1_000_000
        liveCats = cats
        rawChannels = raw
        rawByKey = raw.associateBy { it.key }
        applyNames()
        // 2.0: nothing heavy on launch. The Live screens call ensure() / prewarm when they open.
        if (liveOpen) { liveIndex.ensure(raw, cats); prewarmLive() }
        bg.launch { refreshLiveGroupKeys() }
    }

    /** Type and language of every channel (worked out off the main thread, saved on disk). */
    val liveIndex = LiveIndex(store).also { it.onReady = { if (liveOpen) prewarmLive() } }

    /** When channels and categories were last read from the portal (from live.json). */
    var listsAt by mutableStateOf(0L)
        private set

    /**
     * Shows the saved channel list, categories and movie / series catalog at once; asks the portal again only when
     * they are a day old, there is nothing saved, or [force] (Settings > Refresh library, repeated link failures).
     */
    suspend fun load(force: Boolean = false) = withContext(Dispatchers.IO) { loadLock.withLock { loadNow(force) } }

    /** One list refresh at a time: start-up, sign-in sync, Settings and the daily refresh used to overlap (3 requests each). */
    private val loadLock = kotlinx.coroutines.sync.Mutex()
    @Volatile private var fetchedAt = 0L

    private suspend fun loadNow(force: Boolean) = withContext(Dispatchers.IO) {
        if (store.sourceType == "xtream") {
            if (!xt.configured()) { status = "Open Settings and enter the Xtream server, username and password"; return@withContext }
            openLocal()
            lib.start()
            lib.ensureDiskLoaded()   // so hasData reflects the real cache, not "nothing read yet"
            val due = live.due()
            val needLive = force || channels.isEmpty() || due
            val needVod = force || vodCats.isEmpty() || !lib.hasData || due
            if (!needLive && !needVod) return@withContext
            if (channels.isEmpty()) status = "Connecting to Xtream provider…"
            runCatching {
                val acct = xt.checkAccount().getOrThrow()
                if (needLive) {
                    liveFetching = true
                    liveStep = LiveSource.Step.CATEGORIES.label
                    val s = try {
                        live.fetch(
                            step = { step -> liveStep = step.label; if (channels.isEmpty()) status = "Downloading channel list… (${step.label})" },
                            onCats = { cats -> if (cats.isNotEmpty()) liveCats = cats }
                        )
                    } finally { liveFetching = false; liveStep = "" }
                    rawSource = s.items
                    setLive(s.cats, s.items)
                    listsAt = s.at
                    bg.launch { kotlinx.coroutines.delay(2500); runCatching { epg.want(channels.take(80).map { it.id }.filter { it.isNotBlank() }) } }
                }
                if (needVod) lib.ingestXtream(force = force)
                fetchedAt = System.currentTimeMillis()
                status = acct.summary()
                bg.launch { kotlinx.coroutines.delay(4000); if (status == acct.summary()) status = "" }
            }.onFailure { e -> status = "Could not load from the provider: ${e.message ?: e.javaClass.simpleName}" }
            return@withContext
        }
        if (store.portal.isBlank() || store.mac.isBlank()) {
            status = "Open Settings and enter the portal URL and MAC"
            return@withContext
        }
        openLocal()
        lib.start()       // the saved catalog appears now; a stale one refreshes in the background
        lib.ensureDiskLoaded()   // same race as the Xtream branch above: don't decide needVod before the cache is actually read
        // 1.70: channels / categories are asked again only once a day (or first run / forced), silently in the background.
        // 1.72: the channel list and the movie / series categories are refreshed separately (a missing vod.json no
        // longer re-asks the whole channel list on every start).
        val due = live.due()
        val needLive = force || channels.isEmpty() || due
        val needVod = force || vodCats.isEmpty() || due
        if (!needLive && !needVod) return@withContext
        // A second forced refresh right after one finished (e.g. start-up then sign-in sync) would just repeat it
        if (!due && channels.isNotEmpty() && vodCats.isNotEmpty() && api.token.isNotEmpty() &&
            System.currentTimeMillis() - fetchedAt < 60_000) return@withContext   // api.reset() (new login) clears the token
        if (channels.isEmpty()) status = "Downloading channel list…"
        if (force) liveStopped = false
        if (needLive && !liveStopped) try {
            // 1.72: the channel list first (the title indexer waits meanwhile), shown and saved before anything else;
            // a refresh swaps in silently (the list on screen stays until the new one is ready, an unchanged answer
            // changes nothing, an empty answer keeps the saved list)
            val before = rawSource
            liveFetching = true
            liveStep = LiveSource.Step.CATEGORIES.label
            val tf = System.nanoTime()
            val s = try { fetchLive() } finally { liveFetching = false; liveStep = "" }
            LiveTiming.fetched((System.nanoTime() - tf) / 1_000_000, s.items.size)
            if (s.items !== before) { rawSource = s.items; setLive(s.cats, s.items) }
            listsAt = s.at
            fetchedAt = s.at
            status = ""
            lib.indexKick()   // the channel list is saved: the title index may continue (it waited for this)
            // The guide for every channel comes in one bulk request shortly after start, so rows are filled when Live TV opens
            bg.launch { kotlinx.coroutines.delay(25_000); lib.certKick() }
            bg.launch { kotlinx.coroutines.delay(3000); runCatching { epg.want(channels.take(80).map { it.id }.filter { it.isNotBlank() }) } }
            StartupTiming.log("live-fetched", "${s.items.size} channels")
        } catch (e: LiveStoppedException) {
            status = ""   // Stop: the request finishes in the background and is saved; Resume joins it
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Portal refresh failed but the saved list is on screen; stay quiet instead of saying Offline
            status = if (channels.isEmpty()) LiveStatus.FAILED + (e.message ?: e.javaClass.simpleName) else ""
            // Nothing saved and the one big request failed: read the channels category by category instead
            if (channels.isEmpty() && liveCats.isNotEmpty() && !liveStopped) loadLiveByCategory()
        }
        if (needVod && !liveStopped) try {
            val vc = api.vodCats()
            if (vc.isNotEmpty() || vodCats.isEmpty()) {
                if (vc != vodCats) { clearRows(); lib.version++ }
                vodCats = vc
                store.cacheWrite("vod.json", catsJson(vc).toString())
            }
            lib.start()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
        }
    }

    /**
     * get_genres + get_all_channels with hard time limits (1.73): the portal login and categories may take
     * [LiveFetch.STEP_MS], the channel list [LiveFetch.LIST_MS]; then the request is abandoned with an error (and, when
     * nothing is saved, a Retry button) instead of an endless wait. Each step is named on screen while nothing is saved.
     */
    private suspend fun fetchLive(): LiveSource.Snapshot = LiveFetch.run(live, stop = { liveStopped }, onCats = { cats ->
        if (liveCats.isEmpty() && cats.isNotEmpty()) {
            liveCats = cats
            StartupTiming.log("live-cats", "${cats.size} categories")
        }
    }) { step ->
        liveStep = step.label
        if (channels.isEmpty()) status = "Downloading channel list… (${step.label})"
    }

    /**
     * Fallback when the whole channel list could not be read in one request and nothing is saved: category by category,
     * in the portal's order, gently (the portal limiter spaces the requests). Channels appear as they arrive, so the
     * list fills in instead of waiting; Stop ends it. What was read is kept (the next start asks for the full list again).
     */
    private suspend fun loadLiveByCategory() {
        val cats = liveCats
        val acc = ArrayList<Item>()
        val seen = HashSet<String>()
        var lastShown = 0L
        fun show() { val l = acc.toList(); rawSource = l; setLive(cats, l); if (status.startsWith(LiveStatus.FAILED)) status = "" }
        liveFetching = true
        try {
            for ((ci, c) in cats.withIndex()) {
                liveStep = "reading channels, category ${ci + 1} of ${cats.size}"
                var p = 1
                var pages = 1
                while (p <= pages && p <= 400) {
                    if (liveStopped) return
                    val pg = try { api.liveCatPage(c.id, p) }
                        catch (e: PortalBusyException) { return }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) { break }
                    pages = pg.pages
                    if (pg.items.isEmpty()) break
                    for (i in pg.items) if (seen.add(i.key)) acc += i
                    p++
                    val now = System.currentTimeMillis()
                    if (now - lastShown > 2_500) { lastShown = now; show() }
                }
            }
        } finally {
            liveFetching = false; liveStep = ""
            if (acc.isNotEmpty()) { show(); live.savePartial(cats, acc.toList()) }
        }
    }

    /** Stop waiting for the channel list. The request is not cut off: it finishes, is saved, and Resume picks it up. */
    fun stopLive() {
        liveStopped = true
        if (channels.isEmpty()) status = ""
    }

    fun resumeLive() {
        liveStopped = false
        if (channels.isEmpty() && !liveFetching) bg.launch { load() }
    }

    /** One place for the three Stop / Background / Resume switches (catalog, channel list, panel mode). */
    fun stopLoading() { AppUi.loadMode = LoadProgress.Mode.STOPPED; lib.stop(); stopLive() }
    fun backgroundLoading() { AppUi.loadMode = LoadProgress.Mode.BACKGROUND }
    fun resumeLoading() { AppUi.loadMode = LoadProgress.Mode.AUTO; lib.resume(); resumeLive() }
    /** More titles for the picked languages while you watch or browse: no panel, the counts in the top bar keep growing. */
    fun loadMoreInBackground(): String {
        AppUi.loadMode = LoadProgress.Mode.BACKGROUND
        lib.fast = true
        if (lib.stopped) lib.resume() else lib.more("", null, 400)
        return "Loading more titles in the background"
    }

    /** The channel list on the device (live.json): read once, kept in memory; get_genres / get_all_channels only via [fetch]. */
    val live = LiveSource(
        object : LivePortal {
            @Volatile private var lastXtCats: List<Cat> = emptyList()
            override fun liveCats(): List<Cat> = if (store.sourceType == "xtream") xt.liveCats().also { lastXtCats = it } else api.liveCats()
            override fun channels(): List<Item> = if (store.sourceType == "xtream") xt.allLiveStreams(lastXtCats) else api.channels()
        },
        object : LiveDisk {
            override fun read() = store.cacheRead("live.json") ?: store.mirrorRead("live.json")
            override fun write(text: String) { store.cacheWriteSafe("live.json", text); store.mirrorWrite("live.json", text) }
            override fun readBackup() = store.cacheReadBackup("live.json") ?: store.mirrorReadBackup("live.json")
        })
    private val localLock = Any()
    @Volatile private var localShown = false
    /** The channel list the screens show came from this list object (an unchanged refresh keeps it: no re-layout). */
    @Volatile private var rawSource: List<Item>? = null
    /** get_genres / get_all_channels running now (the title indexer waits). Observable so the UI can show progress. */
    var liveFetching by mutableStateOf(false)
        private set
    /** Current live-list step, e.g. "reading the channel list". */
    var liveStep by mutableStateOf("")
        private set
    /** User pressed Stop during a channel download: keep what is already saved; a finishing request is still written to disk. */
    var liveStopped by mutableStateOf(false)
        private set
    /** Live TV is on screen (the title indexer waits, so nothing competes with the list). */
    @Volatile var liveOpen = false
    /** The saved channel list is still being read from the device (a moment after start). */
    var localReading by mutableStateOf(true)
        private set

    /** Shows the saved channels, categories and movie / series categories (no portal). Runs once, off the main thread. */
    fun openLocal() {
        if (localShown) return
        synchronized(localLock) {
            if (localShown) return
            val t0 = System.nanoTime()
            runCatching {
                live.local()?.let { rawSource = it.items; setLive(it.cats, it.items); listsAt = it.at }
            }
            localShown = true
            localReading = false
            LiveTiming.startup(live.readMs, live.parseMs, lastNamesMs, lastIndexMs, (System.nanoTime() - t0) / 1_000_000,
                channels.size, lastSortedFromDisk)
            // Movie / series categories after the channels are on screen (not in Live TV's way)
            runCatching { if (vodCats.isEmpty()) store.cacheRead("vod.json")?.let { vodCats = org.json.JSONArray(it).toCats() } }
        }
    }

    // ---- Live TV list model (1.70): built off the main thread, last one kept ----
    @Volatile var liveModelLast: LiveModel = LiveModel.EMPTY
        private set
    /** 1.73: every mode / view laid out for the current channel list, so switching modes is a look-up. */
    private val liveModels = LiveModelCache()
    fun liveInputs(view: LiveModes.View, mode: String = mode()) = LiveInputs(channels, liveCats, liveOrder, hidden, showAdult, liveLangs,
        liveIndex.info, mode, folders, view)
    fun liveModelCached(i: LiveInputs): LiveModel? = liveModelLast.takeIf { i.same(it.inputs) } ?: liveModels.get(i)
    suspend fun liveModel(i: LiveInputs, why: String = "open"): LiveModel = withContext(LiveWork.dispatcher) {   // 1.72: Live TV's own thread
        liveModelCached(i) ?: run {
            val t0 = System.nanoTime()
            LiveModel.build(i, liveModels.base(i) ?: liveModelLast).also {
                LiveTiming.layout((System.nanoTime() - t0) / 1_000_000, i.mode, i.view.name, it.flat.size, why)
            }
        }.also { liveModelLast = it; liveModels.put(it) }
    }
    /**
     * Lays the Live TV list out in the background (start-up, refresh, sorting done), so opening it is instant; then
     * (1.73) every other mode and view, one at a time, so a mode switch shows its list in the same frame.
     */
    fun prewarmLive() {
        if (channels.isEmpty()) return
        bg.launch {
            runCatching {
                val view = liveView.view
                liveModel(liveInputs(view), "start-up")
                for (m in listOf(LiveModes.DEFAULT) + folders.names) for (v in LiveModes.View.values()) {
                    // One layout at a time, never while a stream plays, with a breather so the UI thread stays free
                    if (playing) return@runCatching
                    kotlinx.coroutines.delay(250)
                    val i = liveInputs(v, m)
                    if (liveModelCached(i) == null) withContext(LiveWork.dispatcher) {
                        if (liveModelCached(i) == null) {
                            val t0 = System.nanoTime()
                            val built = LiveModel.build(i, liveModels.base(i) ?: liveModelLast)
                            LiveTiming.layout((System.nanoTime() - t0) / 1_000_000, m, v.name, built.flat.size, "pre-built")
                            liveModels.put(built)
                        }
                    }
                    kotlinx.coroutines.yield()   // a list the user asks for meanwhile goes first
                }
            }
        }
    }

    private val bg = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + BgPool.dispatcher)

    /** Pull channels, categories and the whole movie / series catalog again (in the background). */
    fun refreshAll() { bg.launch { load(force = true) } }

    /** Re-read channels and categories (one request each), then run [then] (the library's gentle refresh). */
    fun refreshLists(then: () -> Unit) { bg.launch { runCatching { load(force = true) }; then() } }

    /** Categories in the user's order; categories never arranged keep the portal order after them. */
    fun ordered(kind: String): List<Cat> {
        val cats = (if (kind == "itv") liveCats else vodCats).distinctBy { it.id }
        val order = if (kind == "itv") liveOrder else vodOrder
        if (order.isEmpty()) return cats
        val pos = order.withIndex().associate { it.value to it.index }
        return cats.filter { it.id in pos }.sortedBy { pos[it.id] } + cats.filter { it.id !in pos }
    }

    fun visibleLive() = ordered("itv").filter { "itv:${it.id}" !in hidden }
    fun visibleVod() = ordered("vod").filter { groupOn("vod:${it.id}") }

    private fun saveOrder(kind: String, ids: List<String>) {
        if (kind == "itv") liveOrder = ids else vodOrder = ids
        store.saveCatOrder(kind, ids)
    }

    /** Move a category one visible step up (-1) or down (+1); hidden categories are jumped over. */
    fun moveCat(kind: String, id: String, delta: Int) {
        val ids = ordered(kind).map { it.id }.toMutableList()
        val i = ids.indexOf(id)
        if (i < 0 || delta == 0) return
        val step = if (delta < 0) -1 else 1
        var n = i + step
        if ("$kind:$id" !in hidden) while (n in ids.indices && "$kind:${ids[n]}" in hidden) n += step
        if (n !in ids.indices) return
        ids.removeAt(i)
        ids.add(n, id)
        saveOrder(kind, ids)
    }

    fun moveCatTo(kind: String, id: String, top: Boolean) {
        val ids = ordered(kind).map { it.id }.toMutableList()
        if (!ids.remove(id)) return
        if (top) ids.add(0, id) else ids.add(id)
        saveOrder(kind, ids)
    }


    fun isHidden(kind: String, id: String) = if (kind == "vod") !groupOn("vod:$id") else "$kind:$id" in hidden

    /** Best guess from the category name: does this VOD category hold series? */
    private val seriesCatMemo = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    @Volatile private var seriesCatsAny: Pair<List<Cat>, Boolean> = emptyList<Cat>() to false
    fun isSeriesCat(c: Cat) = c.id.startsWith(XtreamParser.SERIES_PREFIX) || seriesCatMemo.getOrPut(c.title) { SERIES_CAT.containsMatchIn(c.title) }
    fun hasSeriesCats(): Boolean {
        val cats = vodCats
        seriesCatsAny.let { (l, v) -> if (l === cats) return v }
        return cats.any { isSeriesCat(it) }.also { seriesCatsAny = cats to it }
    }

    /** Load the first page of a VOD category (at most 3 requests at a time). */
    suspend fun loadRow(cat: Cat) {
        if (rows.containsKey(cat.id)) return
        // Rows come from the saved catalog; a category with nothing saved yet asks for its newest page (gently, queued)
        if (lib.inCat(cat.id).isEmpty()) lib.moreInCat(cat.id)
        return
        @Suppress("UNREACHABLE_CODE")
        withContext(Dispatchers.IO) {
            rowGate.withPermit {
                if (rows.containsKey(cat.id)) return@withPermit
                try {
                    val r = api.vod(cat.id, 1)
                    rows[cat.id] = r.first.distinctBy { it.key }
                    rowMore[cat.id] = r.second
                    rowErrors.remove(cat.id)
                } catch (e: Exception) {
                    rowErrors[cat.id] = e.message ?: "Load failed"
                }
            }
        }
    }

    fun retryRow(cat: Cat) { rowErrors.remove(cat.id); rows.remove(cat.id) }
    fun clearRows() { rows.clear(); rowMore.clear(); rowErrors.clear() }

    fun toggleHideChannel(i: Item) {
        val k = "ch:${i.key}"
        hidden = if (k in hidden) hidden - k else hidden + k
        store.hidden = hidden
    }

    /** Hides one title everywhere (Show again: Settings, hidden titles). */
    fun hideTitle(i: Item) { hidden = hidden + "title:${i.key}"; store.hidden = hidden; lib.version++ }
    fun hiddenTitleCount() = hidden.count { it.startsWith("title:") }
    fun unhideAllTitles() { hidden = hidden.filterNot { it.startsWith("title:") }.toSet(); store.hidden = hidden; lib.version++ }
    /** Watched = played to the end (kept in the resume list at 100 %, so it leaves Continue watching). */
    fun isWatched(i: Item): Boolean { val (p, d) = store.resumeInfo(i); return d > 0 && p >= d * 0.95 }
    fun setWatched(i: Item, on: Boolean, bumpLibrary: Boolean = true) {
        if (on) { val d = store.resumeInfo(i).second.takeIf { it > 0 } ?: 1L; store.saveResume(i, d, d, force = true) } else store.removeResume(i.key)
        // Suggestions use bumpLibrary = false so Already Watched does not rebuild every Home row.
        if (bumpLibrary) lib.version++
    }
    fun hiddenChannelCount() = hidden.count { it.startsWith("ch:") }
    fun unhideAllChannels() { hidden = hidden.filterNot { it.startsWith("ch:") }.toSet(); store.hidden = hidden }
    fun toggleHide(kind: String, id: String) {
        if (kind == "vod") {
            val c = ordered(kind).find { it.id == id }
            toggleGroupKey("vod:$id", c?.let { Names.cat(it.title) } ?: id)
            return
        }
        val k = "$kind:$id"
        hidden = if (k in hidden) hidden - k else hidden + k
        store.hidden = hidden
    }

    /** Hide a Home / Movies / Series row (synced with the hidden set, like hidden categories). */
    fun hideRow(tab: String, rowKey: String, title: String) {
        if (HomeHide.isHidden(hidden, tab, rowKey)) return
        hidden = hidden + HomeHide.entry(tab, rowKey, title); store.hidden = hidden
    }

    fun unhideRow(entry: String) { hidden = hidden.filterNot { HomeHide.id(it) == HomeHide.id(entry) }.toSet(); store.hidden = hidden }

    /** Every hidden Home row and hidden Movies / Series category shown again (hidden channels stay hidden). */
    fun unhideAllRows() { hidden = hidden.filterNot { it.startsWith(HomeHide.PREFIX) || it.startsWith("vod:") }.toSet(); store.hidden = hidden }

    /** Re-reads everything cloud sync may have changed. */
    fun reloadSynced() {
        hidden = store.hidden
        chNames = store.chNames()
        loadFavs()
        loadLists()
        applyNames()
        vodOrder = store.catOrder("vod")
        liveOrder = store.catOrder("itv")
        Theme.mode = store.theme
        liveLangs = store.langs("live")?.takeIf { it.isNotEmpty() }
        liveTypeOrder = store.liveTypeOrder
        showAdult = store.showAdult
        syncTick++
    }
    /** Bumped after a cloud sync changed local data. */
    var syncTick by mutableStateOf(0)

    init { loadFavs() }

    /** Reads folders + the saved list; old-style favourite channels move into a "Favorites" folder. */
    private fun loadFavs() {
        var f = store.folders()
        val saved = store.list("fav")
        // Also catches channel favourites synced from an older app version
        if (!store.favChannelsMigrated || saved.any { it.kind == "itv" }) {
            f = FolderSet.migrate(f, saved.filter { it.kind == "itv" })
            store.saveFolders(f)
            store.saveList("fav", saved.filter { it.kind != "itv" })
            store.favChannelsMigrated = true
        }
        folders = f
        favs = saved.filter { it.kind != "itv" } + f.channels()
    }

    private fun applyFolders(f: FolderSet) {
        val named = f.mapItems(::named)
        folders = named
        favs = favs.filter { it.kind != "itv" } + named.channels()
        persistFolders(named)
    }

    private fun persistFolders(f: FolderSet) { bg.launch { store.saveFolders(f) } }
    private fun persistFavs(list: List<Item>) { bg.launch { store.saveList("fav", list) } }
    private fun persistHidden(h: Set<String>) { bg.launch { store.hidden = h } }

    /** Channels: in a My Channels folder. Movies / series: in any watchlist. */
    fun isFav(i: Item) = if (i.kind == "itv") folders.contains(i.key) else isListed(i)
    /**
     * Quick toggle (remote Favourite key, player star, search): a channel goes into the last used folder, or out of
     * every folder; a movie / series goes into the default watchlist, or out of every watchlist.
     */
    fun toggleFav(i: Item) {
        if (i.kind == "itv") {
            if (isFav(i)) removeFromFavorites(listOf(i))
            else addToFolder(store.sort("last_folder", "").takeIf { it in folders.folders } ?: folders.names.firstOrNull() ?: FolderSet.DEFAULT, listOf(i))
            return
        }
        if (isListed(i)) removeFromAllLists(i) else addToList(defaultListId, i)
    }
    /** Toast text after [toggleFav]. */
    fun favMessage(i: Item): String = when {
        i.kind == "itv" -> if (isFav(i)) "Added to My Channels" else "Removed from My Channels"
        isListed(i) -> "Added to ${defaultList().name}"
        else -> "Removed from watchlists"
    }

    // ---- Watchlists (1.97): My List (the synced "fav" list) plus the user's own lists ----
    var userLists by mutableStateOf(WatchLists.fromJson(store.watchlistsJson))
        private set
    var myListName by mutableStateOf(WatchLists.clean(store.myListName).ifEmpty { WatchLists.MY_NAME })
        private set
    var defaultListId by mutableStateOf(store.watchlistDefault.ifEmpty { WatchLists.MY })
        private set
    /** Every watchlist, My List first. */
    val watchLists: List<WatchList>
        get() = listOf(WatchList(WatchLists.MY, myListName, favs.filter { it.kind == "vod" })) + userLists
    fun defaultList(): WatchList { val all = watchLists; val id = WatchLists.defaultId(defaultListId, all); return all.first { it.id == id } }
    fun isListed(i: Item): Boolean = favs.any { it.kind == "vod" && it.key == i.key } || WatchLists.contains(userLists, i.key)
    fun isInList(id: String, i: Item): Boolean = watchLists.firstOrNull { it.id == id }?.items?.any { it.key == i.key } == true
    fun listedKeys(): Set<String> = WatchLists.keys(watchLists)

    private val listsLock = Any()
    /** Saved off the main thread; each write stores the latest lists, so quick changes never land out of order. */
    private fun saveUserLists(l: List<WatchList>) { userLists = l; bg.launch { synchronized(listsLock) { store.watchlistsJson = WatchLists.toJson(userLists) } } }

    fun addToList(id: String, i: Item) {
        if (i.kind != "vod") return
        val target = WatchLists.defaultId(id, watchLists)
        if (target == WatchLists.MY) {
            if (favs.none { it.key == i.key }) { favs = favs + i; persistFavs(favs.filter { it.kind != "itv" }) }
        } else saveUserLists(WatchLists.add(userLists, target, i))
    }
    fun removeFromList(id: String, i: Item) {
        if (id == WatchLists.MY) {
            if (favs.any { it.kind == "vod" && it.key == i.key }) { favs = favs.filter { it.kind == "itv" || it.key != i.key }; persistFavs(favs.filter { it.kind != "itv" }) }
        } else saveUserLists(WatchLists.remove(userLists, id, i.key))
    }
    fun removeFromAllLists(i: Item) {
        removeFromList(WatchLists.MY, i)
        if (WatchLists.contains(userLists, i.key)) saveUserLists(WatchLists.removeEverywhere(userLists, i.key))
    }
    /** New list; returns its id (null for an empty name). */
    fun createList(name: String): String? {
        val (l, id) = WatchLists.create(watchLists, name)
        if (id == null) return null
        saveUserLists(l.filter { it.id != WatchLists.MY })
        return id
    }
    fun renameList(id: String, name: String) {
        if (id == WatchLists.MY) {
            val n = WatchLists.uniqueName(name, watchLists, exceptId = WatchLists.MY)
            if (n.isEmpty()) return
            myListName = n; bg.launch { store.myListName = if (n == WatchLists.MY_NAME) "" else n }
        } else saveUserLists(WatchLists.rename(watchLists, id, name).filter { it.id != WatchLists.MY })
    }
    /** My List can not be deleted; deleting the default makes My List the default again. */
    fun deleteList(id: String) {
        if (id == WatchLists.MY) return
        saveUserLists(WatchLists.delete(userLists, id))
        if (defaultListId == id) setDefaultList(WatchLists.MY)
    }
    fun setDefaultList(id: String) {
        val d = WatchLists.defaultId(id, watchLists)
        defaultListId = d; bg.launch { store.watchlistDefault = if (d == WatchLists.MY) "" else d }
    }
    private fun loadLists() {
        userLists = WatchLists.fromJson(store.watchlistsJson)
        myListName = WatchLists.clean(store.myListName).ifEmpty { WatchLists.MY_NAME }
        defaultListId = store.watchlistDefault.ifEmpty { WatchLists.MY }
    }

    // ---- My Channels folders ----
    fun createFolder(name: String): String? {
        val n = FolderSet.clean(name)
        if (n.isEmpty()) return null
        applyFolders(folders.create(n)); return n
    }
    fun renameFolder(old: String, new: String) = applyFolders(folders.rename(old, new))
    fun deleteFolder(name: String) = applyFolders(folders.delete(name))

    fun addToFolder(name: String, chans: List<Item>) {
        applyFolders(folders.add(name, chans.map { c -> named(rawByKey[c.key] ?: c) }))
        store.saveSort("last_folder", FolderSet.clean(name))
    }
    fun removeFromFolder(name: String, chans: List<Item>) = applyFolders(folders.remove(name, chans.map { it.key }.toSet()))
    fun removeFromFavorites(chans: List<Item>) = applyFolders(folders.removeEverywhere(chans.map { it.key }.toSet()))


    // ---- Channel names ----
    /** [i] with the user's name for it (channels only). */
    fun named(i: Item): Item = ChannelNames.apply(i, chNames, rawByKey)
    fun isRenamed(i: Item) = i.key in chNames
    /**
     * A channel as the portal lists it now (current cmd / stream id) with its custom name, for playing. Folders,
     * Recently watched and synced favourites keep copies that can be old; a stale cmd makes create_link fail.
     */
    fun fresh(i: Item): Item = if (i.kind != "itv") i else rawByKey[i.key]?.let { named(it) } ?: i

    fun portalName(i: Item): String = rawByKey[i.key]?.name ?: i.name
    /** Sets (or with null / blank, resets) a channel's display name; used in lists, folders, the player and search. */
    fun renameChannel(i: Item, name: String?) {
        chNames = ChannelNames.set(chNames, i.key, name)
        store.saveChNames(chNames)
        applyNames()
        store.saveList("recent", store.list("recent").map(::named))
    }
    private fun applyNames() {
        channels = rawChannels.map(::named)
        val f = folders.mapItems(::named)
        if (f != folders) { folders = f; store.saveFolders(f) }
        favs = favs.filter { it.kind != "itv" } + folders.channels()
    }

    /** A video is on screen (1.71: the title indexer pauses meanwhile). */
    @Volatile var playing = false

    /** Key of the channel playing now (Live TV marks it). */
    var nowPlaying by mutableStateOf("")
    /** Sections of the Live TV list last handed to the player (Left panel mirrors them). */
    var liveSpans: List<LiveOverlay.Span> = emptyList()
    var liveSpanKeys = 0
    fun markPlayed(i: Item) { if (i.kind == "itv") { store.addRecent(i); nowPlaying = i.key } }

    /** Returns an error message, or null when access is allowed. Playing locked items still requires this. */
    fun gate(locked: Boolean): String? {
        if (!locked) return null
        val pw = store.password
        if (pw.isEmpty()) return "Locked. Save the password in Settings first"
        val pp = api.parentPassword
        if (pp != null && pp != pw) return "Saved password was rejected. Update it in Settings"
        return null
    }

    /** Show locked / adult portal groups in lists. Default on; the user can turn it off. */
    private var showAdultState by mutableStateOf(store.showAdult)
    var showAdult: Boolean
        get() = showAdultState
        set(v) {
        showAdultState = v
        store.showAdult = v
        lib.version++
        liveModels.clear()
        liveModelLast = LiveModel.EMPTY
    }
    /** Whether a locked title or category is listed (play still goes through [gate]). */
    fun listOk(locked: Boolean): Boolean = AdultContent.listOk(locked, showAdult)

    var adultVer by androidx.compose.runtime.mutableIntStateOf(0)

    /** Moves a title or channel to adult mode (or back). Lists refresh on the next open. */
    /** Show or hide a title in Private mode. Channels use the simple mark; titles keep an explicit "removed" list too. */
    fun toggleAdult(i: Item) {
        val m = store.adultMarks
        if (i.kind == "vod") {
            if (isPrivateTitle(i)) { store.adultOff = store.adultOff + i.key; store.adultMarks = m - i.key }
            else { store.adultMarks = m + i.key; store.adultOff = store.adultOff - i.key }
            adultVer++; runCatching { lib.indexKick(); lib.loadMarked() }
            return
        }
        store.adultMarks = if (i.key in m) m - i.key else m + i.key
        adultVer++
        runCatching { lib.indexKick() }
    }

    /** Personal lists (history, Continue watching, My List, watchlists, recents): everything in Private, the open items elsewhere. */
    fun shown(i: Item): Boolean = showAdult || !AdultContent.hard(i, lib.catLocked(i))
    /** Browse and suggestion lists: only Private titles in Private mode, only open titles elsewhere. */
    fun inScope(i: Item): Boolean = if (showAdult) (i.kind == "itv" || isPrivateTitle(i)) else !AdultContent.hard(i, lib.catLocked(i))
    /** The "Parental guide" checkbox: ticked when the title or channel is marked (it then lives in Private only). */
    fun guideOn(i: Item): Boolean = if (i.kind == "vod") isPrivateTitle(i) else i.isAdult
    fun guideLabel(i: Item): String = (if (guideOn(i)) "☑ " else "☐ ") + "Parental guide"
    /** Whether Private mode lists this title now. */
    fun isPrivateTitle(i: Item): Boolean = AdultContent.priv(i, lib.catLocked(i))
    /** Search in Private mode: only Private titles, or every title when the owner switches to "All titles" to find ones to add. */
    var searchAll by mutableStateOf(false)

    private val searchCache = TtlCache<String, List<Item>>(40, 10 * 60_000)

    /** Live channels matching the query, from the saved channel list (offline, instant). A number finds that channel. */
    fun searchLive(q: String): List<Item> {
        val toks = q.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        val core = toks.filter { it !in STOP }.ifEmpty { toks.filter { it !in LIVE_W } }
        if (core.isEmpty()) return emptyList()
        val hid = hidden
        if (core.size == 1 && core[0].all { it.isDigit() })
            return channels.filter { "itv:${it.cat}" !in hid && listOk(it.locked) && it.num.toString() == core[0] }
        val query = SearchIndex.query(core.joinToString(" "))
        val titles = liveCats.associate { it.id to it.title }
        return channels.asSequence()
            .filter { "itv:${it.cat}" !in hid && listOk(it.locked) }
            .mapNotNull { c ->
                val pretty = ChannelTitle.pretty(c.name)
                val extra = listOf(c.name, if (c.key in chNames) portalName(c) else "", titles[c.cat] ?: "")
                val sc = SearchIndex.score(query, pretty, extra)
                if (sc > 0) c to sc else null
            }
            .sortedByDescending { it.second }
            .map { it.first }.take(100).toList()
    }

    /**
     * The portal's own search, used only when the saved catalog has few matches (1.69). Gentle: at most [pages] pages
     * (one request at a time through the portal limiter), cached 10 min per query, nothing while the portal asked us
     * to slow down. Results are kept in the saved catalog, so the next search finds them offline.
     */
    fun portalSearch(q: String, pages: Int = 3, onPage: ((Int, List<Item>) -> Unit)? = null): List<Item> {
        if (store.sourceType == "xtream") return emptyList()
        val toks = q.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        val core = toks.filter { it !in STOP }
        if (core.isEmpty()) return emptyList()
        // Language / year words narrow the local match; the portal is asked for the title words
        val hard = core.filter { it !in LANGS && !it.matches(YEAR) }
        val sq = (hard.ifEmpty { core }).joinToString(" ")
        val ck = sq.lowercase()
        searchCache[ck]?.let { return it }
        if (api.limiter.paused) return emptyList()
        val out = mutableListOf<Item>()
        // Some portals answer the all-categories search only for category "*", others only for "0"; a long phrase can also miss
        // where its longest word does not, so the phrase is tried first, then category 0, then the longest word (filtered here)
        fun ask(cat: String, s: String, onFirst: Boolean): List<Item> {
            val got = mutableListOf<Item>()
            for (p in 1..pages) {
                val pg = runCatching { api.vodPage(cat, p, s) }.getOrNull() ?: break
                got += pg.items
                // The first page is saved and reported at once, so results show while the rest still load
                if (onFirst && p == 1 && pg.items.isNotEmpty()) { lib.merge(pg.items); onPage?.invoke(p, (out + got).distinctBy { it.key }) }
                if (pg.items.isEmpty() || p >= pg.pages) break
            }
            return got
        }
        out += ask("*", sq, true)
        if (out.isEmpty()) out += ask("0", sq, true)
        if (out.isEmpty() && hard.size > 1) {
            val longest = hard.maxByOrNull { it.length }!!
            out += ask("*", longest, false).filter { i -> val t = i.name.lowercase(); hard.all { it in t } }
        }
        val res = out.distinctBy { it.key }
        searchCache[ck] = res
        if (res.isNotEmpty()) lib.merge(res)
        return res
    }

    // ---- Live TV guide, modes, languages, reminders (v1.52) ----

    /** Now / next, loaded only for the channels on screen (see EpgLoader). */
    // Guide: cached on disk and shown at once, refreshed in the background (1.53)
    val epg = EpgLoader(
        { id -> if (store.sourceType == "xtream") xt.shortEpg(id) else api.shortEpg(id) },
        { store.sourceType != "xtream" && api.linkBusy.get() > 0 },
        fetchDay = { id -> if (store.sourceType == "xtream") xt.dayEpg(id) else api.dayEpg(id) },
        fetchBulk = { if (store.sourceType == "xtream") emptyMap() else api.bulkEpg() },
        load = { store.cacheRead("epg.json") },
        save = { store.cacheWrite("epg.json", it) })

    /** Current Live TV mode: "" = Default (every channel not hidden), else a custom mode's name. */
    var liveMode by mutableStateOf(LiveModes.DEFAULT)
        private set
    fun selectMode(name: String) {
        liveMode = LiveModes.DEFAULT   // modes are gone: the profile itself holds the selection (hidden, favourites)
    }
    var liveCountries by mutableStateOf(store.liveCountries)
        private set
    fun chooseCountries(v: Set<String>) { liveCountries = v; store.liveCountries = v }
    @Volatile private var countryCache: Pair<Any, Map<String, String>>? = null
    /** Country per channel key (portal category or channel name; "" when unknown). */
    fun countryMap(): Map<String, String> {
        val src = rawChannels
        countryCache?.takeIf { it.first === src }?.let { return it.second }
        val t = liveCats.associate { it.id to it.title }
        val m = src.associate { it.key to Countries.of(t[it.cat].orEmpty(), it.name) }
        countryCache = src to m
        return m
    }
    /** Channel selector mode: a clean-up mode for Live TV. Never saved: the normal list is always Only active. */
    var selectorMode by mutableStateOf(false)
    /** The list view used inside the mode: active, hidden or all. */
    var selectorView by mutableStateOf("active")
    fun setSelector(on: Boolean) { selectorMode = on; if (!on) selectorView = "active"; if (!on) autorunSelector = false }
    /** Autorun Selector: steps through every channel on its own, hiding any that fails to load. */
    var autorunSelector by mutableStateOf(false)
    /** Live TV list view (All channels, scroll, focused channel), kept across the player and restarts (1.53). */
    var liveView by mutableStateOf(LiveView.decode(store.sort("live_view", "")))
        private set
    fun saveLiveView(v: LiveView) { if (v != liveView) { liveView = v; store.saveSort("live_view", v.encode()) } }
    /** The mode actually used ("" when the saved one was deleted, e.g. on another device). */
    fun mode(): String = LiveModes.DEFAULT
    val modes: List<String> get() = emptyList()

    fun createMode(name: String, current: List<Item>?): String? {
        val n = FolderSet.clean(name)
        if (n.isEmpty()) return null
        val chans = current?.map { named(rawByKey[it.key] ?: it) }?.filter { it.kind == "itv" }
        var f = LiveModes.create(folders, n, chans)
        // "What's visible now" also copies currently shown movie / series / Live groups so one mode
        // drives every tab. "Everything hidden" (current == null) starts empty.
        if (current != null) f = f.add(n, groupStubs())
        applyFolders(f)
        selectMode(n); return n
    }
    fun renameMode(old: String, new: String) {
        val n = FolderSet.clean(new); if (n.isEmpty()) return
        renameFolder(old, n); if (liveMode == old) selectMode(n)
    }
    fun deleteMode(name: String) { deleteFolder(name); if (liveMode == name) selectMode(LiveModes.DEFAULT) }

    /** Category title used to resolve a live channel's type / sub / region. */
    private fun catTitleOf(ch: Item): String = liveCats.firstOrNull { it.id == ch.cat }?.title.orEmpty()

    /** Effective visibility in the current mode (group hides included, unless this channel was shown over them). */
    fun isOn(ch: Item): Boolean {
        val raw = named(rawByKey[ch.key] ?: ch)
        val (type, sub, region) = LiveModes.groups(raw, catTitleOf(raw), liveIndex.info)
        return LiveModes.isVisible(raw, mode(), folders, hidden, type, sub, region)
    }
    /** A channel is on when it is not hidden: the same rule the Live list uses, so the eye always matches what the list shows. */
    fun chOn(ch: Item): Boolean = "ch:${ch.key}" !in hidden
    fun toggleCh(ch: Item) {
        val k = "ch:${ch.key}"
        hidden = if (k in hidden) hidden - k else hidden + k
        persistHidden(hidden)
    }
    /** Hide / show [ch] in the current mode (Default: hide / unhide). Works even when a category group is what hid it. */
    fun toggleOn(ch: Item) {
        val raw = named(rawByKey[ch.key] ?: ch)
        val (type, sub, region) = LiveModes.groups(raw, catTitleOf(raw), liveIndex.info)
        val want = !LiveModes.isVisible(raw, mode(), folders, hidden, type, sub, region)
        val (f, h) = LiveModes.setOn(raw, want, mode(), folders, hidden, type, sub, region)
        if (f != folders) applyFolders(f)
        if (h != hidden) { hidden = h; persistHidden(h) }
    }
    /** Select mode: show (true) or hide every channel in [chs] in the current mode, in one save. */
    fun setOn(chs: List<Item>, on: Boolean) {
        val namedChs = chs.map { named(rawByKey[it.key] ?: it) }
        val (f, h) = LiveSelect.apply(namedChs, on, mode(), folders, hidden)
        if (f != folders) applyFolders(f)
        if (h != hidden) { hidden = h; persistHidden(h) }
    }
    /** Select mode using list rows, so Show also works for channels hidden only by a group. */
    fun setOnRows(rows: List<LiveModes.Row>, on: Boolean) {
        val sel = rows.map { it.ch.key }.toSet()
        val namedRows = rows.map { r ->
            val raw = named(rawByKey[r.ch.key] ?: r.ch)
            if (raw === r.ch) r else r.copy(ch = raw)
        }
        val (f, h) = LiveSelect.applyRows(namedRows, sel, on, mode(), folders, hidden)
        if (f != folders) applyFolders(f)
        if (h != hidden) { hidden = h; persistHidden(h) }
    }
    /** Hold on a left-nav category / sub-category / region: hide it, or show it again (synced like channel hides). */
    fun toggleGroup(key: String) = toggleGroupKey(key, Taxonomy.label(key))

    /** Whether a movie / series / Live group is shown in the current catalog mode. */
    fun groupOn(key: String): Boolean = CatalogGroups.groupOn(key, mode(), folders, hidden)

    @Volatile private var cachedLiveGroupKeys: List<String> = emptyList()

    fun groupStubs(family: String? = null): List<Item> {
        val wantVod = family == null || family == CatalogGroups.VOD
        val wantLive = family == null || family == CatalogGroups.GRP
        val vod = if (wantVod) ordered("vod").filter { groupOn("vod:${it.id}") }.map { CatalogGroups.stub("vod:${it.id}", Names.cat(it.title)) } else emptyList()
        val live = if (wantLive) cachedLiveGroupKeys.ifEmpty { computeLiveGroupKeys() }.mapNotNull { k -> k.takeIf { groupOn(it) }?.let { CatalogGroups.stub(it, Taxonomy.label(it)) } } else emptyList()
        return vod + live
    }

    private fun computeLiveGroupKeys(): List<String> {
        val catTitle = liveCats.associate { it.id to it.title }
        val rows = LiveModes.rows(channels, LiveModes.DEFAULT, FolderSet(), emptySet(), LiveModes.View.ALL, null, liveIndex.info, catTitle)
        return CatalogGroups.liveGroups(LiveModes.tree(rows, emptySet(), LiveModes.View.ALL)).map { it.key }
    }

    private fun refreshLiveGroupKeys() { cachedLiveGroupKeys = computeLiveGroupKeys() }

    private fun needsGroupSeed(): Boolean {
        val m = mode()
        return m != LiveModes.DEFAULT && m in folders.folders && folders.items(m).isNotEmpty()
    }

    private fun applyGroupChange(family: String?, block: (List<Item>) -> Pair<FolderSet, Set<String>>) {
        fun apply(seed: List<Item>) {
            val (f, h) = block(seed)
            if (f != folders) applyFolders(f)
            if (h != hidden) { hidden = h; persistHidden(h) }
        }
        if (!needsGroupSeed()) { apply(emptyList()); return }
        val needLive = family == null || family == CatalogGroups.GRP
        if (needLive && cachedLiveGroupKeys.isEmpty()) {
            bg.launch {
                refreshLiveGroupKeys()
                val seed = groupStubs(family)
                withContext(Dispatchers.Main) { apply(seed) }
            }
        } else apply(groupStubs(family))
    }

    /** Hide / show a group in the current mode (Default: hidden set; custom: mode folder). Syncs with existing modes. */
    fun toggleGroupKey(key: String, title: String) {
        applyGroupChange(CatalogGroups.family(key)) { seed ->
            CatalogGroups.toggle(key, title, mode(), folders, hidden, seed)
        }
    }

    fun setGroupsOn(keys: List<Pair<String, String>>, on: Boolean) {
        if (keys.isEmpty()) return
        val fams = keys.map { CatalogGroups.family(it.first) }.toSet()
        val family = fams.singleOrNull()
        applyGroupChange(family) { seed ->
            val s = if (family != null) seed else fams.flatMap { groupStubs(it) }
            CatalogGroups.setOn(keys, on, mode(), folders, hidden, s)
        }
    }


    /** Live TV languages: null = all; else only these are listed (synced with the other language choices). */
    var liveLangs by mutableStateOf(store.langs("live"))
        private set
    /** Live TV categories: hidden ones are kept in the hidden set ("ltype:News"), the order is saved per profile. */
    var liveTypeOrder by mutableStateOf(store.liveTypeOrder)
        private set
    fun saveLiveTypeOrder(v: List<String>) { liveTypeOrder = v; store.liveTypeOrder = v }
    fun toggleLiveType(t: String) {
        val k = "ltype:$t"
        hidden = if (k in hidden) hidden - k else hidden + k
        persistHidden(hidden)
    }
    var liveCollapsed by mutableStateOf(LiveCollapse.decode(store.liveCollapsed))
        private set

    fun setCollapsed(keys: Set<String>) { liveCollapsed = keys; store.liveCollapsed = LiveCollapse.encode(keys) }
    var catalogFolded by mutableStateOf(LiveCollapse.decode(store.catalogFolded))
        private set

    var liveNavType by mutableStateOf(store.liveNavType)
        private set

    fun chooseLiveLangs(v: Set<String>?) { liveLangs = v?.takeIf { it.isNotEmpty() }; store.saveLangs("live", liveLangs) }

    /** Reminders for upcoming programmes (on this device): a toast at the start time. */
    data class Reminder(val chKey: String, val chName: String, val title: String, val start: Long)
    /** A reminder whose programme is about to start: the app asks whether to switch to the channel. */
    var dueReminder by mutableStateOf<Reminder?>(null)
    val reminders = mutableStateListOf<Reminder>().apply {
        runCatching {
            val a = org.json.JSONArray(store.cacheRead("reminders.json") ?: "[]")
            for (i in 0 until a.length()) a.getJSONObject(i).let { o ->
                add(Reminder(o.getString("k"), o.getString("c"), o.getString("t"), o.getLong("s")))
            }
        }
    }
    private fun saveReminders() {
        val a = org.json.JSONArray()
        reminders.forEach { a.put(JSONObject().put("k", it.chKey).put("c", it.chName).put("t", it.title).put("s", it.start)) }
        store.cacheWrite("reminders.json", a.toString())
    }
    fun hasReminder(ch: Item, p: Prog) = reminders.any { it.chKey == ch.key && it.start == p.start }
    /** Sets (or, when set already, removes) a reminder; returns true when one is set now. */
    fun toggleReminder(ch: Item, p: Prog): Boolean {
        val r = reminders.firstOrNull { it.chKey == ch.key && it.start == p.start }
        if (r != null) { reminders.remove(r); saveReminders(); return false }
        reminders.add(Reminder(ch.key, ChannelTitle.pretty(ch.name), p.title, p.start)); saveReminders()
        startReminderTicker(); return true
    }
    private var ticker: kotlinx.coroutines.Job? = null
    @Synchronized fun startReminderTicker() {
        if (ticker?.isActive == true || reminders.isEmpty()) return
        ticker = bg.launch {
            while (reminders.isNotEmpty()) {
                val now = System.currentTimeMillis()
                val due = reminders.filter { it.start <= now + 60_000 }
                if (due.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        reminders.removeAll(due); saveReminders()
                        due.filter { now - it.start < 30 * 60_000 }.lastOrNull()?.let { dueReminder = it }
                    }
                }
                kotlinx.coroutines.delay(15_000)
            }
        }
    }

    // 1.70: read the saved channel list as soon as the app starts (off the main thread), before any screen asks
    // 1.72: on Live TV's own thread, so it never waits behind catalog work; then the catalog preload
    init {
        bg.launch { withContext(LiveWork.dispatcher) { if (store.portal.isNotBlank() && store.mac.isNotBlank()) openLocal() else localReading = false } }
        lib.preload()
    }

}
