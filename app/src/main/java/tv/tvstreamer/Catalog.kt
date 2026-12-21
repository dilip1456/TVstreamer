@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)

package tv.tvstreamer

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import androidx.compose.foundation.gestures.animateScrollBy
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One horizontal row on a catalog screen. */
private data class Shelf(
    val key: String,
    val title: String,
    val items: List<Item>,
    val kind: String,          // "vod" (posters) or "itv" (channel tiles)
    val cat: Cat? = null,      // portal category (can be moved / hidden, has See all)
    val progress: Map<String, Float> = emptyMap(),
    val loading: Boolean = false,
    val error: String = "",
    val versions: Map<String, Int> = emptyMap(),   // item key -> number of versions (CAM / 4K / Dub ...)
    val pool: Screen.Pool? = null                  // language / genre row: its See all
)

/** A single episode (plays directly rather than opening details). */
fun Item.isEpisode(): Boolean = kind == "vod" && num != -1 && (series > 0 || season.isNotEmpty() || pid.isNotEmpty())

/** Episode-like entry in Continue watching (real episode or a loose "Show S01E02" title). */
fun Item.isEpisodeLike(): Boolean = isEpisode() || (kind == "vod" && !isSeries && Tags.hasEpisodeMarker(name))

private const val ROW_LIMIT = 40

/** After a hide / remove in a row or grid, focus this shelf-or-screen key and item key once layout has committed. */
object ListFocus {
    var pending by mutableStateOf<Pair<String, String>?>(null)

    /** True when this row or grid should request [pending] now (the target key is already composed). */
    fun shouldRequest(row: String, pending: Pair<String, String>?, keys: List<String>): Boolean {
        val p = pending ?: return false
        return p.first == row && FocusStay.readyToFocus(keys, p.second)
    }
}
/** Last rows / hero slides per tab, shown at once when the tab opens again while fresh ones are worked out. */
private val shelfMemo = java.util.concurrent.ConcurrentHashMap<String, List<Shelf>>()
private val heroMemo = java.util.concurrent.ConcurrentHashMap<String, List<HeroPick>>()

/**
 * 2.12: the built rows of each tab are saved, so a cold start shows the last Home at once (no empty screen, no waiting for the
 * portal) while fresh rows are worked out and swapped in. Only category rows and Continue watching, a few titles each.
 */
private object ShelfSnap {
    private const val PER_ROW = 24
    private val savedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun file(mode: String) = "shelves_$mode.json"

    fun save(repo: Repo, mode: String, shelves: List<Shelf>) {
        val now = System.currentTimeMillis()
        if (now - (savedAt[mode] ?: 0L) < 20_000L) return
        val keep = shelves.filter { it.pool == null && it.kind == "vod" && it.items.isNotEmpty() && (it.key == "cont" || it.key.startsWith("vod:")) }
        if (keep.isEmpty()) return
        savedAt[mode] = now
        runCatching {
            val rows = org.json.JSONArray()
            keep.forEach { sh ->
                val o = org.json.JSONObject().put("k", sh.key).put("t", sh.title)
                sh.cat?.let { o.put("ci", it.id).put("ct", it.title).put("cl", it.locked) }
                val its = sh.items.take(PER_ROW)
                o.put("it", itemsJson(its))
                if (sh.progress.isNotEmpty()) o.put("pg", org.json.JSONObject().also { pj -> its.forEach { i -> sh.progress[i.key]?.let { pj.put(i.key, it.toDouble()) } } })
                rows.put(o)
            }
            repo.store.cacheWriteSafe(file(mode), org.json.JSONObject().put("adult", repo.showAdult).put("rows", rows).toString())
        }
    }

    fun load(repo: Repo, mode: String): List<Shelf> = runCatching {
        val o = org.json.JSONObject(repo.store.cacheRead(file(mode)) ?: return emptyList())
        if (o.optBoolean("adult") != repo.showAdult) return emptyList()
        val a = o.getJSONArray("rows")
        (0 until a.length()).map { n ->
            val r = a.getJSONObject(n)
            val cat = if (r.has("ci")) Cat(r.getString("ci"), r.optString("ct"), r.optBoolean("cl")) else null
            val pg = r.optJSONObject("pg")
            val prog = pg?.keys()?.asSequence()?.associateWith { k -> pg.optDouble(k).toFloat() } ?: emptyMap()
            Shelf(r.getString("k"), r.optString("t"), r.getJSONArray("it").toItems(), "vod", cat, prog)
        }.filter { it.items.isNotEmpty() }
    }.getOrDefault(emptyList())
}
private const val GENRE_ROWS = 10

/** Poster width: fixed on TV, from the screen width on phones (about 3.3 posters visible). */
@Composable
fun posterWidth(isTv: Boolean): Dp {
    val w = LocalConfiguration.current.screenWidthDp
    return if (isTv) 112.dp else ((w - 28 - 30) / 3.9f).coerceIn(80f, 120f).dp
}

/** Requests focus on this element when it was the last one focused on the screen. */
@Composable
private fun RestoreFocus(repo: Repo, screen: String, key: String, fr: FocusRequester) {
    LaunchedEffect(Unit) {
        if (repo.lastFocus[screen] == key) { delay(80); runCatching { fr.requestFocus() } }
    }
    // The screen lost all focus (a menu changed the list): the card focused last takes it back
    LaunchedEffect(AppUi.restoreTick) {
        if (AppUi.restoreTick > 0 && repo.lastFocus[screen] == key) { delay(40); runCatching { fr.requestFocus() } }
    }
    // Search closed (Back): back to the poster / channel focused before Search opened (1.55)
    LaunchedEffect(AppUi.searchClosed) {
        if (AppUi.searchClosed > 0 && SearchReturn.target(repo.lastFocus, screen) == key) { delay(80); runCatching { fr.requestFocus() } }
    }
}

/** The series an episode in Continue watching belongs to (for "See All Episodes"). */
fun parentSeries(repo: Repo, ep: Item): Item? {
    repo.store.parentOf(ep)?.let { return it }
    if (ep.pid.isNotEmpty()) return Item("vod", ep.pid, ep.parsed.title, ep.pcmd, ep.cat, -1, ep.locked, img = ep.img, desc = ep.desc)
    if (Tags.hasEpisodeMarker(ep.name)) return repo.lib.syntheticSeries(listOf(ep))
    return null
}

/** The hero banner: what it shows ([show], e.g. the series), what Play starts ([play], e.g. the episode) and the button text. */
class HeroPick(val show: Item, val play: Item, val pos: Long, val dur: Long, val subtitle: String = "") {
    val label: String get() = when {
        pos > 0 && play.isEpisode() -> "Resume ${episodeTag(play)}· ${fmt(pos)}".replace("  · ", " · ")
        pos > 0 -> "Resume · ${fmt(pos)}"
        play.isSeries -> "Episodes"
        else -> ""
    }
}

private fun episodeTag(ep: Item): String {
    val m = Regex("""(?i)\bS(\d{1,2})\s*[ .:_-]?\s*E(\d{1,3})\b""").find(ep.name) ?: return ""
    return "S${m.groupValues[1].toInt()} E${m.groupValues[2].toInt()} "
}

private inline fun <T> safely(f: () -> T): T? = runCatching(f).getOrNull()

/**
 * Most recently watched title for the tab (Home: any movie or episode). In progress: Play resumes it. Watched to the end:
 * movies start again, episodes open their series (which continues with the next episode).
 */
fun heroFromHistory(repo: Repo, mode: String): HeroPick? {
    val last = repo.store.history().firstOrNull { it.kind == "vod" && repo.shown(it) && repo.lib.wantItem(it, mode) } ?: return null
    return heroPickFor(repo, last)
}

/** Hero for one movie / episode / series: resume it when in progress (episodes show their series). */
fun heroPickFor(repo: Repo, last: Item): HeroPick {
    val (p, d) = repo.store.resumeInfo(last)
    val inProgress = p > 30000 && (d <= 0 || p < d * 0.95)
    if (last.isEpisode()) {
        val parent = parentSeries(repo, last)
        val show = parent?.takeIf { it.img.isNotEmpty() || last.img.isEmpty() } ?: last
        return if (inProgress || parent == null) HeroPick(show, last, if (inProgress) p else 0L, d) else HeroPick(show, parent, 0L, 0L)
    }
    return HeroPick(last, last, if (inProgress) p else 0L, d)
}

/**
 * Hero slides for a tab: new / recently added movies and series (portal added dates), mixed on Home,
 * skipping hidden / adult-locked titles and anything in watch history. Empty when none match
 * (the caller falls back to a featured title that is not Continue watching). Runs off the main thread.
 */
fun heroPicks(repo: Repo, mode: String): List<HeroPick> {
    // No history → no hero recommendations
    if (repo.store.history().isEmpty() && repo.store.continueList().isEmpty()) return emptyList()
    fun ok(i: Item) = i.kind == "vod" && !i.isEpisode() && !i.isEpisodeLike() &&
        repo.shown(i) && repo.lib.wantItem(i, mode) && repo.lib.langOk(i, mode) &&
        "vod:${i.cat}" !in repo.hidden && "title:${i.key}" !in repo.hidden && !PrivateSeen.seen(repo.store, i)
    val exclude = HeroOrder.historyKeys(repo.store.history() + repo.store.continueList().map { it.first })
    return HeroOrder.newest(repo.lib.everything(), { it.addedMs }, { HeroOrder.showKey(it) }, exclude, ::ok)
        .map { HeroPick(it, it, 0L, 0L) }
}

/** Curated streaming-app rows for Movies / Series, computed off the main thread (never raw source category dumps). */
private suspend fun languageShelves(repo: Repo, tab: String, langs: Set<String>?, sort: String): List<Shelf> = withContext(Dispatchers.Default) {
    val lib = repo.lib
    val pool = lib.pool(tab, langs?.takeIf { it.isNotEmpty() })
    if (pool.isEmpty()) return@withContext emptyList()
    val compact = langs.isNullOrEmpty()
    val noun = if (tab == "series") "shows" else "movies"
    val nounCap = if (tab == "series") "Shows" else "Movies"
    val byLang = pool.groupBy { lib.itemLang(it) }
    val order = byLang.keys.sortedWith(compareBy<String> { it == Tags.OTHER }.thenByDescending { byLang[it]?.size ?: 0 })
    val out = mutableListOf<Shelf>()
    // Catalogs the user saved (a language plus filter conditions), first
    run {
        for (sc in SavedCatalogs.load(repo.store).filter { it.tab == tab }) {
            val src = lib.cards(lib.pool(tab, if (sc.lang == "*") null else setOf(sc.lang)))
            val g = src.filter { TitleFilters.keep(lib, it, sc.filter) }
            if (g.isNotEmpty()) out += Shelf("saved:${sc.id}", sc.name, lib.sort(g, sc.sort).take(ROW_LIMIT).map { it.best }, "vod",
                versions = g.associate { it.best.key to it.items.size }, pool = Screen.Pool(tab, sc.lang, "saved:${sc.id}", sc.name, sc.sort, Screen.Home))
        }
    }
    // Daily and hourly: what the portal added in the last hour and the last 24 hours (rows only when something is new)
    run {
        val nowMs = System.currentTimeMillis()
        fun recent(id: String, title: String, since: Long) {
            val g = lib.cards(pool.filter { it.addedMs >= since })
            if (g.isNotEmpty()) out += Shelf("$id:$tab", title, lib.sort(g, Sorts.ADDED).take(ROW_LIMIT).map { it.best }, "vod", versions = g.associate { it.best.key to it.items.size })
        }
        recent("new-hour", "Added in the last hour", nowMs - 3_600_000L)
        recent("new-day", "Added in the last 24 hours", nowMs - 86_400_000L)
    }
    // Top row: what the portal added since the last visit, newest first, across the followed languages; no row when nothing is new
    run {
        val cut = repo.store.newCut(tab, System.currentTimeMillis())
        val fresh = lib.cards(pool.filter { it.addedMs > cut })
        if (fresh.isNotEmpty()) {
            val vc = fresh.associate { it.best.key to it.items.size }
            out += Shelf("new-since:$tab", "New since your last visit", lib.sort(fresh, Sorts.ADDED).take(ROW_LIMIT).map { it.best }, "vod", versions = vc)
        }
    }
    if (compact) {
        // Default curated browse view (no language filter picked): organized by recency, releases, ratings, 4K, genres, then languages
        val allGroups = lib.cards(pool)
        val vcount = allGroups.associate { it.best.key to it.items.size }
        fun topShelf(id: String, title: String, gs: List<Group>, genre: String, s: String) {
            if (gs.isEmpty()) return
            out += Shelf("cur:$tab:$id", title, gs.take(ROW_LIMIT).map { it.best }, "vod", versions = vcount,
                pool = Screen.Pool(tab, "*", genre, title, s, Screen.Home))
        }
        topShelf("added", "Recently added $noun", lib.sort(allGroups, Sorts.ADDED), "", Sorts.ADDED)
        topShelf("new", "New releases", lib.sort(allGroups, Sorts.YEAR).filter { lib.releaseOf(it.best) > 0 }, "", Sorts.YEAR)
        topShelf("rated", "Top rated $noun", lib.sort(allGroups, Sorts.RATING).filter { lib.ratingOf(it.best) > 0 }, "", Sorts.RATING)
        val k4 = lib.sort(allGroups.filter { it.best.parsed.rank >= 6 }, Sorts.YEAR).filter { lib.releaseOf(it.best) > 0 }
        if (k4.size >= 3) topShelf("k4", "4K & Ultra HD", k4, "q:4k", Sorts.YEAR)
        val genres = allGroups.flatMap { lib.genresOf(it.best) }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.filter { it.value >= 3 }.take(GENRE_ROWS).map { it.key }
        for (g in genres) {
            topShelf("g:$g", "$g $noun", lib.sort(allGroups.filter { g in lib.genresOf(it.best) }, sort), g, sort)
        }
        // Clean language rows (instead of raw provider source categories)
        val minLangSize = if (order.size <= 3) 1 else 3
        for (lang in order.take(10)) {
            val lg = lib.cards(byLang[lang] ?: continue)
            if (lg.size < minLangSize) continue
            val lvc = lg.associate { it.best.key to it.items.size }
            val title = if (lang == Tags.OTHER) "More $noun" else "$lang $nounCap"
            out += Shelf("lang:$tab:$lang:all", title, lib.sort(lg, Sorts.ADDED).take(ROW_LIMIT).map { it.best }, "vod",
                versions = lvc, pool = Screen.Pool(tab, lang, "", title, Sorts.ADDED, Screen.Home))
        }
        return@withContext out
    }
    for (lang in order) {
        val groups = lib.cards(byLang[lang] ?: continue)
        if (groups.isEmpty()) continue
        val vcount = groups.associate { it.best.key to it.items.size }
        fun shelf(id: String, title: String, gs: List<Group>, genre: String, s: String) {
            if (gs.isEmpty()) return
            out += Shelf("lang:$tab:$lang:$id", title, gs.take(ROW_LIMIT).map { it.best }, "vod", versions = vcount,
                pool = Screen.Pool(tab, lang, genre, title, s, Screen.Home))
        }
        val p = if (order.size > 1 || (langs?.size ?: 0) > 1) "$lang · " else ""
        // The whole language first (See all opens every title, sortable and filterable), then the curated rows
        val byAdded = lib.sort(groups, Sorts.ADDED)
        shelf("all", "All $lang $noun", byAdded, "", Sorts.ADDED)
        // Most watched: what you watched most often, from your history (no row until something was watched)
        run {
            val seen = repo.store.history().groupingBy { lib.groupKey(it) }.eachCount()
            val mine = groups.filter { (seen[lib.groupKey(it.best)] ?: 0) > 0 }.sortedByDescending { seen[lib.groupKey(it.best)] ?: 0 }
            if (mine.isNotEmpty()) out += Shelf("lang:$tab:$lang:watched", "${p}Most watched", mine.take(ROW_LIMIT).map { it.best }, "vod", versions = vcount)
        }
        shelf("added", "${p}Latest added", byAdded, "", Sorts.ADDED)
        shelf("rated", "${p}Top IMDb rated", lib.sort(groups, Sorts.RATING).filter { lib.ratingOf(it.best) > 0 }, "", Sorts.RATING)
        shelf("new", "${p}Latest releases", lib.sort(groups, Sorts.YEAR).filter { lib.releaseOf(it.best) > 0 }, "", Sorts.YEAR)
        shelf("hd", "${p}Latest releases in HD", lib.sort(groups.filter { it.best.parsed.rank >= 4 }, Sorts.YEAR).filter { lib.releaseOf(it.best) > 0 }, "q:hd", Sorts.YEAR)
        shelf("k4", "${p}Latest in 4K", lib.sort(groups.filter { it.best.parsed.rank >= 6 }, Sorts.YEAR).filter { lib.releaseOf(it.best) > 0 }, "q:4k", Sorts.YEAR)
        val genres = groups.flatMap { lib.genresOf(it.best) }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.filter { it.value >= 3 }.take(GENRE_ROWS).map { it.key }
        // Private mode: a row per age rating (TV-MA, R, NC-17 ...) inside each language, filled in as ratings are found
        if (repo.showAdult) {
            val rated = groups.map { Certs.certOf(it.best) }.filter { Certs.isAdultCert(it) }.groupingBy { it }.eachCount()
                .entries.sortedByDescending { it.value }.map { it.key }
            for (c in rated) shelf("cert:$c", "${p}Rated $c", lib.sort(groups.filter { Certs.certOf(it.best) == c }, sort), "cert:$c", sort)
        }
        for (g in genres) shelf("g:$g", "$p$g", lib.sort(groups.filter { g in lib.genresOf(it.best) }, sort), g, sort)
    }
    out
}

/** Curated cross-catalog Home shelves (Movies + Series by recency, releases, ratings, and top genres instead of raw source categories). */
private suspend fun homeShelves(repo: Repo, homeLangs: Set<String>?): List<Shelf> = withContext(Dispatchers.Default) {
    val lib = repo.lib
    if (!lib.hasData) return@withContext emptyList()
    val eff = homeLangs?.takeIf { it.isNotEmpty() }
    val mvGroups = lib.cards(lib.pool("movies", eff))
    val tvGroups = lib.cards(lib.pool("series", eff))
    if (mvGroups.isEmpty() && tvGroups.isEmpty()) return@withContext emptyList()
    val out = mutableListOf<Shelf>()
    fun addRow(key: String, tab: String, title: String, gs: List<Group>, genre: String, s: String) {
        if (gs.isEmpty()) return
        val vc = gs.take(ROW_LIMIT).associate { it.best.key to it.items.size }
        out += Shelf("home:$key", title, gs.take(ROW_LIMIT).map { it.best }, "vod", versions = vc,
            pool = Screen.Pool(tab, "*", genre, title, s, Screen.Home))
    }
    if (mvGroups.isNotEmpty()) addRow("mv-added", "movies", "Recently added movies", lib.sort(mvGroups, Sorts.ADDED), "", Sorts.ADDED)
    if (tvGroups.isNotEmpty()) addRow("tv-added", "series", "Recently added shows", lib.sort(tvGroups, Sorts.ADDED), "", Sorts.ADDED)
    if (mvGroups.isNotEmpty()) addRow("mv-new", "movies", "New movie releases", lib.sort(mvGroups, Sorts.YEAR).filter { lib.releaseOf(it.best) > 0 }, "", Sorts.YEAR)
    if (mvGroups.isNotEmpty()) addRow("mv-rated", "movies", "Top rated movies", lib.sort(mvGroups, Sorts.RATING).filter { lib.ratingOf(it.best) > 0 }, "", Sorts.RATING)
    if (tvGroups.isNotEmpty()) addRow("tv-rated", "series", "Top rated shows", lib.sort(tvGroups, Sorts.RATING).filter { lib.ratingOf(it.best) > 0 }, "", Sorts.RATING)
    val mvGenres = mvGroups.flatMap { lib.genresOf(it.best) }.groupingBy { it }.eachCount()
        .entries.sortedByDescending { it.value }.filter { it.value >= 3 }.take(4).map { it.key }
    for (g in mvGenres) addRow("mv-g:$g", "movies", "$g movies", lib.sort(mvGroups.filter { g in lib.genresOf(it.best) }, Sorts.ADDED), g, Sorts.ADDED)
    val tvGenres = tvGroups.flatMap { lib.genresOf(it.best) }.groupingBy { it }.eachCount()
        .entries.sortedByDescending { it.value }.filter { it.value >= 3 }.take(2).map { it.key }
    for (g in tvGenres) addRow("tv-g:$g", "series", "$g shows", lib.sort(tvGroups.filter { g in lib.genresOf(it.best) }, Sorts.ADDED), g, Sorts.ADDED)
    out
}

/** Sentinel for the Home menu's "Manage Watchlists…" (WatchlistPicker without a title). */
private val WATCHLIST_MANAGER = Item("vod", "__watchlists__", "", "", "", 0, false)

/**
 * Home: what is on right now on the favourite (then recent) channels, as text only (channels have no artwork).
 * One line each: channel, programme, time left. Tap plays the channel. Shows nothing until the guide has arrived.
 */
@Composable
private fun OnNowStrip(repo: Repo, chans: List<Item>, hPad: androidx.compose.ui.unit.Dp, onPlay: (Int) -> Unit) {
    val minute = rememberMinute()
    LaunchedEffect(chans.map { it.id }) { repo.epg.want(chans.map { it.id }.filter { it.isNotBlank() }) }
    val rows = chans.mapIndexedNotNull { i, c ->
        val now = Epg.now(repo.epg.guide[c.id]?.progs, minute)?.takeIf { it.title.isNotBlank() } ?: return@mapIndexedNotNull null
        Triple(i, c, now)
    }
    if (rows.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(horizontal = hPad, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("On now", color = Pal.Text, fontSize = Ts.HEAD.sp, fontWeight = FontWeight.SemiBold)
        rows.forEach { (i, c, now) ->
            val left = ((now.stop - minute) / 60_000L).coerceAtLeast(0)
            Row(Modifier.fillMaxWidth().focusCard({ onPlay(i) }, scale = 1.02f, shape = RoundedCornerShape(10.dp)).background(Pal.Surface.copy(alpha = 0.55f))
                .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FitText(ChannelTitle.pretty(c.name, false), color = Pal.Text, fontSize = Ts.ROW.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.widthIn(max = 220.dp))
                FitText(now.title, color = Pal.Text2, fontSize = Ts.ROW.sp, modifier = Modifier.weight(1f))
                Text(if (left >= 60) "${left / 60} h ${left % 60} min left" else "$left min left", color = Pal.Dim, fontSize = Ts.CAPTION.sp, maxLines = 1)
            }
        }
    }
}



/** Home / Movies / Series: hero banner, Continue watching, My List, then language rows (Movies / Series) or category rows. */
@Composable
fun Catalog(repo: Repo, mode: String, go: (Screen) -> Unit, open: (Item) -> Unit, play: (List<Item>, Int) -> Unit, tick: Int) {
    val ctx = LocalContext.current
    val isTv = rememberIsTv()
    val scope = rememberCoroutineScope()
    val showAdult = repo.showAdult
    val lib = repo.lib
    var contVer by remember { mutableIntStateOf(0) }
    val cont = remember(tick, contVer) { repo.store.continueList() }
    val recent = remember(tick) { repo.store.list("recent").filter { repo.shown(it) }.map(repo::named) }
    var menu by remember { mutableStateOf<Pair<Shelf, Item?>?>(null) }
    var listPick by remember { mutableStateOf<Item?>(null) }
    var listPickBefore by remember { mutableStateOf<List<String>?>(null) }
    var clearHist by remember { mutableStateOf(false) }
    var pageMenu by remember { mutableStateOf(false) }
    var updateMsg by remember { mutableStateOf("") }
    val tabbed = mode == "movies" || mode == "series"
    var langVer by remember { mutableIntStateOf(0) }
    val langs = remember(mode, tick, langVer) { if (tabbed) lib.selected(mode) else null }
    // Home: hide categories of languages that were not picked on either tab
    val homeLangs = remember(tick) {
        val a = lib.selected("movies"); val b = lib.selected("series")
        if (a == null && b == null) null else (a ?: emptySet()) + (b ?: emptySet())
    }
    var sort by remember(mode) { mutableStateOf(repo.store.sort("tab:$mode", Sorts.ADDED)) }

    // Movies / Series with languages picked: load those categories in the background
    LaunchedEffect(mode, langs, repo.vodCats.size, repo.showAdult) { if (tabbed) lib.ensure(mode, if (repo.showAdult) (langs ?: emptySet()) else (langs ?: emptySet())) }
    val langShelves by produceState(emptyList<Shelf>(), mode, langs, homeLangs, sort, lib.version, Tmdb.version / 40, repo.vodCats.size, SavedCatalogs.ver, repo.showAdult) {
        // Wait a moment first: version bumps arrive in bursts (posters, ratings, background catalog) and each restart cancels this one
        delay(350)
        value = when {
            tabbed && (!repo.showAdult || !langs.isNullOrEmpty()) -> languageShelves(repo, mode, langs, sort)
            mode == "home" && !repo.showAdult -> homeShelves(repo, homeLangs)
            else -> emptyList()
        }
    }
    // Few titles for the picked languages: fetch a few more pages (limited; never for unselected languages)
    LaunchedEffect(mode, langs, lib.version, lib.loading) {
        if (!tabbed || langs.isNullOrEmpty() || lib.loading) return@LaunchedEffect
        delay(1500)
        val n = withContext(Dispatchers.Default) { lib.cards(lib.pool(mode, langs)).size }
        lib.fewResults(mode, langs, n)
    }

    fun wantItem(i: Item): Boolean = lib.wantItem(i, mode) && !PrivateSeen.seen(repo.store, i)
    fun buildShelves(): List<Shelf> = buildList {
        val sensitive = repo.showAdult
        // Always show category rows so series/movies can be clicked and loaded on demand
        // 2.15.11: the picked languages rule every tab, Home included (Home uses the languages of both tabs)
        val eff = if (sensitive) null else (langs ?: homeLangs)?.takeIf { it.isNotEmpty() }
        fun langOk(i: Item) = eff == null || lib.itemLang(i) in eff
        val cats = repo.visibleVod().filter {
            repo.listOk(it.locked) && lib.catForTab(it, mode) &&
            (eff == null || lib.catLangs(it).any { l -> l in eff })
        }
        if (cats.isEmpty() && tabbed) {
            add(Shelf("empty", if (sensitive) "No password-controlled categories" else "No categories for this tab", emptyList(), "vod"))
        }
        // Continue watching lives on Home only (Movies and TV Shows open on their own rows)
        val c = if (mode == "home") cont.filter { repo.shown(it.first) && wantItem(it.first) } else emptyList()   // history stays whatever the language
        if (c.isNotEmpty()) {
            val prog = c.associate { (i, p) ->
                val d = repo.store.resumeInfo(i).second
                i.key to (if (d > 0) (p.toFloat() / d).coerceIn(0f, 1f) else 0f)
            }
            add(Shelf("cont", "Continue watching", c.map { it.first }.distinctBy { if (it.isEpisode()) showTitle(it).lowercase() else it.key }, "vod", progress = prog))
        }
        // Suggested for you is spliced on in composition (like My List) so a Like / Already Watched
        // does not rebuild every Home row.
        if (mode == "home") {
            if (recent.isNotEmpty()) add(Shelf("recent", "Recent channels", recent, "itv"))
        }
        // Private mode: catalogs by rating and recency over everything under parental guide in this tab (locked categories,
        // marked titles, NC-17 / X, R and TV-MA titles the AI check rates moderate or explicit, adult sounding names),
        // whatever languages are picked
        if (tabbed && sensitive) {
            val g = lib.cards(lib.pool(mode, null)).filter { !PrivateSeen.seen(repo.store, it.best) }
            if (g.isNotEmpty()) {
                fun poolRow(key: String, title: String, list: List<Group>, sort: String, genre: String) {
                    if (list.isEmpty()) return
                    add(Shelf("priv:$mode:$key", title, list.take(ROW_LIMIT).map { it.best }, "vod",
                        versions = list.take(ROW_LIMIT).associate { it.best.key to it.items.size },
                        pool = Screen.Pool(mode, "*", genre, title, sort, Screen.Home)))
                }
                val byKey = HashMap<String, Group>().also { m -> g.forEach { gr -> gr.items.forEach { m[it.key] = gr } } }
                val picked = PrivateAi.keys(mode).mapNotNull { byKey[it] }.distinctBy { it.best.key }
                if (picked.isNotEmpty()) add(Shelf("priv:$mode:picks", "Picked for you", picked.take(ROW_LIMIT).map { it.best }, "vod",
                    versions = picked.take(ROW_LIMIT).associate { it.best.key to it.items.size }))
                poolRow("all", "Parental guide", lib.sort(g, Sorts.ADDED), Sorts.ADDED, "")
                poolRow("rated", "Top IMDb rated", lib.sort(g, Sorts.RATING).filter { lib.ratingOf(it.best) > 0 }, Sorts.RATING, "")
                poolRow("new", "Latest releases", lib.sort(g, Sorts.YEAR).filter { lib.releaseOf(it.best) > 0 }, Sorts.YEAR, "")
                listOf("NC-17", "X", "R", "TV-MA", "MA").forEach { cert ->
                    poolRow("cert:$cert", "Rated $cert", lib.sort(g.filter { Certs.certOf(it.best) == cert }, Sorts.ADDED), Sorts.ADDED, "cert:$cert")
                }
                val mine = lib.sort(g.filter { gr -> gr.items.any { it.key in AdultContent.marks } }, Sorts.ADDED)
                if (mine.isNotEmpty()) add(Shelf("priv:$mode:marked", "Marked by you", mine.take(ROW_LIMIT).map { it.best }, "vod",
                    versions = mine.take(ROW_LIMIT).associate { it.best.key to it.items.size }))
            }
        }
        // Curated shelves for Home, Movies, and Series: organized by recency, releases, ratings, genres, and languages
        // instead of dumping raw provider source categories (categories remain reachable via "Open category" and Catalog Selector)
        val merged = !sensitive && langShelves.isNotEmpty()
        if (merged) addAll(langShelves)
        (if (merged) emptyList() else cats).forEach { cat ->
            val raw = lib.inCat(cat.id).takeIf { it.isNotEmpty() }?.take(ROW_LIMIT * 2)
            val items = raw?.filter { wantItem(it) && langOk(it) }
            add(Shelf("vod:${cat.id}", GroupTitle.display(cat.title, if (mode == "series") "Series" else "Movies"), items ?: emptyList(), "vod", cat,
                loading = raw == null, error = repo.rowErrors[cat.id] ?: ""))
        }
    }


    // Gemini "Suggested for you": load the cache at once; auto-refresh only when the cache is older than 12 h
    // or missing (not on each Like / Already Watched / library page). Quiet without a key.
    LaunchedEffect(Gemini.key) { Ai.loadCache(repo) }
    LaunchedEffect(Gemini.key, lib.hasData) {
        if (!Gemini.enabled) return@LaunchedEffect
        delay(1500)
        Ai.refreshSuggested(repo)
    }
    // Private mode: scene check of R / TV-MA titles and the "Picked for you" row (own Gemini key; both are quiet without one)
    LaunchedEffect(showAdult, Gemini.key, lib.hasData, Certs.version) {
        if (!showAdult || !Gemini.enabled || !lib.hasData) return@LaunchedEffect
        delay(8000); PrivateScan.run(repo)
    }
    LaunchedEffect(showAdult, Gemini.key, lib.hasData, mode) {
        if (!showAdult || !Gemini.enabled || !lib.hasData || (mode != "movies" && mode != "series")) return@LaunchedEffect
        delay(5000); PrivateAi.ensure(repo, mode)
    }
    // Portal notes ("the portal asked to slow down", load stopped ...) float for a few seconds instead of sitting on the page
    LaunchedEffect(lib.note) { if (lib.note.isNotEmpty() && !langs.isNullOrEmpty()) Notice.show(lib.note) }
    // Every suggestion was reviewed: quietly ask for more
    LaunchedEffect(Ai.feedback, Ai.suggested, repo.favs, Gemini.key) {
        if (!Gemini.enabled) return@LaunchedEffect
        delay(2500)
        Ai.refill(repo)
    }

    // Rows are worked out off the main thread (category filters, language checks) and remembered per tab, so
    // returning to a tab shows its rows at once and D-pad moves never wait for this
    val rowErrs = repo.rowErrors.toMap()
    val memoKey = "${System.identityHashCode(repo)}|$mode"
    val snapShelves = remember(mode, showAdult) { shelfMemo[memoKey] ?: ShelfSnap.load(repo, mode).also { if (it.isNotEmpty()) shelfMemo[memoKey] = it } }
    var shelvesReady by remember(mode) { mutableStateOf(snapShelves.isNotEmpty()) }
    // Channel hide keys (ch:) must not rebuild movie/series rows; only group / VOD hides change the catalog.
    val catalogHideSig = remember(repo.hidden) { repo.hidden.filter { it.startsWith("vod:") || it.startsWith("grp:") }.toSet() }
    val coreShelves by produceState(snapShelves, mode, PrivateAi.ver, PrivateSeen.ver,  cont, recent, langShelves, lib.version, catalogHideSig,
        repo.vodCats, repo.vodOrder, repo.favs, repo.userLists, Gemini.enabled, showAdult, homeLangs, langs, rowErrs, repo.liveMode, repo.folders) {
        val built = withContext(Dispatchers.Default) { runCatching { buildShelves() }.getOrNull() }
        if (built != null) {
            // Nothing built yet (portal still loading) must not wipe the saved rows that are on screen
            if (built.any { it.items.isNotEmpty() } || value.isEmpty()) { value = built; shelfMemo[memoKey] = built }
            withContext(Dispatchers.IO) { ShelfSnap.save(repo, mode, built) }
        }
        shelvesReady = true
    }
    // Splice Suggested for you here so feedback only updates that row (stable key "ai"), not every shelf.
    val aiShelf = remember(Ai.suggested, Ai.feedback, Ai.hadAny, repo.favs, repo.userLists, showAdult, mode, Gemini.enabled) {
        if (!Gemini.enabled) null
        else {
            // 12 shown from a reserve of up to 40: reviewing a title refills the row at once; nothing left means no row
            val left = Ai.visibleFor(repo).filter { repo.inScope(it) && wantItem(it) }.take(12)
            if (left.isNotEmpty()) Shelf("ai", "Suggested for you", left, "vod") else null
        }
    }
    val shelves = remember(coreShelves, repo.favs, repo.userLists, repo.myListName, showAdult, mode, aiShelf) {
        val favVod = repo.favs.filter { repo.shown(it) && it.kind == "vod" && lib.wantItem(it, mode) }
        // 1.97: each watchlist the user made is its own row, right after My List
        val userRows = repo.userLists.mapNotNull { l ->
            l.items.filter { repo.shown(it) && lib.wantItem(it, mode) }.takeIf { it.isNotEmpty() }?.let { Shelf("wl:${l.id}", l.name, it, "vod") }
        }
        val skip = setOf("fav", "favc")
        val headIds = setOf("cont", "ai", "recent")
        buildList {
            coreShelves.filter { it.key == "cont" }.forEach { add(it) }
            if (favVod.isNotEmpty()) add(Shelf("fav", repo.myListName, favVod, "vod"))
            addAll(userRows)
            aiShelf?.let { add(it) }
            addAll(coreShelves.filter { it.key !in skip && it.key !in headIds })
        }
    }
    // Posters a screen ahead: the first titles of the first rows, then (after a pause) the next rows, into the disk cache
    LaunchedEffect(coreShelves) {
        val rows = coreShelves.filter { it.kind == "vod" }
        delay(400)
        Images.prefetch(ctx, rows.take(4).flatMap { r -> r.items.take(10).map { it.img } })
        delay(2500)
        Images.prefetch(ctx, rows.drop(4).take(6).flatMap { r -> r.items.take(8).map { it.img } })
    }
    // Home opens on a large hero of the title last watched (Resume), then Continue watching and the rest of the rows.
    // Movies and Series open straight on their rows.
    // The hero rotates between what you are watching now and titles from your watchlists.
    val slides: List<HeroPick> = remember(mode, cont, repo.favs, repo.userLists) {
        if (mode != "home") emptyList() else {
            val now = heroFromHistory(repo, mode)
            val seen = HashSet<String>().also { s -> now?.let { s += HeroOrder.showKey(it.show) } }
            val listed = repo.watchLists.flatMap { it.items }.filter { it.kind == "vod" && repo.shown(it) && repo.lib.wantItem(it, mode) }
                .filter { seen.add(HeroOrder.showKey(it)) }.take(6).map { heroPickFor(repo, it) }
            listOfNotNull(now) + listed
        }
    }
    var heroIx by remember(mode) { mutableIntStateOf(0) }
    var heroTouched by remember { mutableLongStateOf(0L) }
    LaunchedEffect(slides.size) {
        while (slides.size > 1) {
            delay(HeroOrder.ROTATE_MS)
            if (HeroOrder.shouldRotate(slides.size, System.currentTimeMillis(), heroTouched)) heroIx = (heroIx + 1) % slides.size
        }
    }
    val heroPick = slides.getOrNull(heroIx.coerceIn(0, (slides.size - 1).coerceAtLeast(0)))
    val hero = heroPick?.show

    // Rows hidden with the row menu stay out; restore in Catalog Selector or Settings > Hidden
    val shelvesShown = remember(shelves, repo.hidden) {
        val off = HomeHide.ids(repo.hidden)
        shelves.distinctBy { it.key }.filter { "${HomeHide.PREFIX}$mode|${it.key}" !in off }
    }
    val screenKey = "cat:$mode"
    val heroFr = remember { FocusRequester() }
    val navFr = remember { FocusRequester() }
    val placeholderFr = remember { FocusRequester() }
    val firstRowFr = remember { FocusRequester() }
    val rowFrMap = remember { HashMap<String, FocusRequester>() }
    fun rowFr(rowIdx: Int, key: String): FocusRequester = if (rowIdx == 0) firstRowFr else rowFrMap.getOrPut(key) { FocusRequester() }
    var placeholderFocused by remember { mutableStateOf(false) }
    var topBarFocused by remember { mutableStateOf(false) }
    var rootFocus by remember { mutableStateOf(true) }
    // True for the brief window a row-to-row Up/Down transition is scrolling and re-requesting focus.
    // The root Box genuinely has no focused child for part of that window (the old row's focus is
    // released before the new row is composed and can accept it) - that is expected, not "stuck".
    var navBusy by remember { mutableStateOf(false) }
    val loadStatus = rememberLoadStatus(repo)
    // Loaded counts used to sit in the top bar permanently; now they only show up, as a bottom
    // popup, while titles are actually still loading (the "⟳" lead marker rememberLoadStatus adds).
    LaunchedEffect(loadStatus) { if (loadStatus.startsWith("⟳")) Notice.show(loadStatus.replace('\n', ' ').replace("  ", " ")) }
    // TV side menu: Left on a row's first card (or the hero's Play button) opens the overlay menu
    val railOn = !AppUi.phoneNav
    val heroPlayFr = remember { FocusRequester() }
    SideEffect { SideMenu.fallback = if (hero != null) heroPlayFr else navFr }
    val searchFr = remember { FocusRequester() }
    // Search closed (Back): focus returns to the Search tab it was opened from
    LaunchedEffect(AppUi.searchClosed) {
        // The item focused before Search takes focus itself (RestoreFocus); the Search tab only when there is none
        // or it is scrolled away (then nothing has claimed focus after a moment)
        if (isTv && AppUi.searchClosed > 0 && repo.lastFocus[screenKey] == "search") {
            delay(250); if (repo.lastFocus[screenKey] == "search") runCatching { searchFr.requestFocus() }
        }
    }
    // Focus content (hero, first row, or the loading placeholder), not the top bar, so Down is never trapped.
    // When real content appears, move from the placeholder only if it still has focus.
    LaunchedEffect(hero != null, shelvesShown.isNotEmpty()) {
        if (!isTv) return@LaunchedEffect
        val lf = repo.lastFocus[screenKey]
        if (lf == "nav" || lf == "search" || topBarFocused) return@LaunchedEffect
        if (DownFocus.shouldMoveToContent(placeholderFocused, topBarFocused)) {
            when (DownFocus.target(hero != null, shelvesShown.isNotEmpty())) {
                DownFocus.Target.HERO -> runCatching { heroFr.requestFocus() }.onFailure { runCatching { heroPlayFr.requestFocus() } }
                DownFocus.Target.FIRST_ROW -> runCatching { firstRowFr.requestFocus() }
                DownFocus.Target.PLACEHOLDER -> {}
            }
            return@LaunchedEffect
        }
        if (lf == null || lf == "hero") {
            when (DownFocus.target(hero != null, shelvesShown.isNotEmpty())) {
                DownFocus.Target.HERO -> runCatching { heroFr.requestFocus() }.onFailure { runCatching { placeholderFr.requestFocus() } }
                DownFocus.Target.FIRST_ROW -> runCatching { firstRowFr.requestFocus() }
                DownFocus.Target.PLACEHOLDER -> runCatching { placeholderFr.requestFocus() }
            }
        }
    }

    fun playOrGate(i: Item) { val e = repo.gate(i.locked); if (e == null) play(listOf(i), 0) else repo.status = e }

    val hPad = if (isTv) 48.dp else 14.dp
    val state = remember(mode) { repo.listStates.getOrPut(screenKey) { LazyListState() } }
    val railOnTv = isTv && railOn
    val firstLoad = FirstLoad.of(
        FirstLoad.Kind.HOME,
        hasPortal = repo.store.portal.isNotBlank() && repo.store.mac.isNotBlank(),
        hasChannels = repo.channels.isNotEmpty(),
        hasCatalog = lib.hasData,
        localReading = repo.localReading,
        liveFetching = repo.liveFetching,
        liveStatus = repo.status,
        channelCount = repo.channels.size,
        catalogLoading = lib.loading,
        catalogDone = lib.done,
        catalogTotal = lib.total,
        catalogSize = lib.size,
        catalogStopped = lib.stopped,
    )
    LaunchedEffect(repo.status, firstLoad.visible) { if (repo.status.isNotEmpty() && !firstLoad.visible) Notice.show(repo.status) }
    val loadDetail = buildList {
        if (lib.loading) {
            if (lib.total > 0) add("Page %,d of %,d".format(lib.done, lib.total))
            if (lib.size > 0) add("%,d titles".format(lib.size))
            if (lib.loadingCat.isNotEmpty()) add(lib.loadingCat)
        }
        if (repo.liveFetching) {
            add(repo.liveStep.ifEmpty { "Downloading channel list" }.replaceFirstChar { it.uppercase() })
            if (repo.channels.isNotEmpty()) add("%,d channels".format(repo.channels.size))
            else if (repo.liveCats.isNotEmpty()) add("%,d categories".format(repo.liveCats.size))
        }
        if (isEmpty() && firstLoad.detail.isNotEmpty()) add(firstLoad.detail)
    }.joinToString(" · ")
    val load = LoadProgress.of(
        emptyList = shelvesShown.isEmpty() && hero == null,
        loading = LoadProgress.inFlight(repo.liveFetching, lib.loading),
        stopped = (lib.stopped && !lib.loading) || (repo.liveStopped && !repo.liveFetching),
        title = firstLoad.title.ifEmpty { if (lib.loading) FirstLoad.TITLE_LIBRARY else FirstLoad.TITLE_CHANNELS },
        message = firstLoad.message.ifEmpty { FirstLoad.FIRST_LOAD_HINT },
        detail = loadDetail,
        fraction = firstLoad.fraction,
        mode = AppUi.loadMode,
    )
    val stopLoad: () -> Unit = { repo.stopLoading() }
    val backgroundLoad: () -> Unit = { repo.backgroundLoading() }
    val resumeLoad: () -> Unit = { repo.resumeLoading() }
    // Focus the first thing on the page. When it has scrolled out of composition (the page was scrolled down), go to the top first.
    fun focusContent() {
        val order = when (DownFocus.target(hero != null, shelvesShown.isNotEmpty())) {
            DownFocus.Target.HERO -> listOf(heroFr, heroPlayFr, firstRowFr)
            DownFocus.Target.FIRST_ROW -> listOf(firstRowFr)
            DownFocus.Target.PLACEHOLDER -> listOf(placeholderFr)
        }
        // Counts only when the request really took (it may return false, or throw when the target is scrolled out)
        fun tryAll() = order.any { r -> runCatching { r.requestFocus() }.map { (it as? Boolean) ?: true }.getOrDefault(false) }
        if (!tryAll()) scope.launch { runCatching { state.scrollToItem(0) }; delay(80); tryAll() }
        // Down from the bar, back up and Down again: if focus is still on the bar a moment later, scroll to the top and ask again
        else scope.launch { delay(180); if (topBarFocused) { runCatching { state.scrollToItem(0) }; delay(80); tryAll() } }
    }
    // Nothing on the page holds focus (a context menu changed the list, or the focused card went away): take it back,
    // so the arrow keys never end up dead. Waits while a menu, search or the profile menu is open.
    LaunchedEffect(rootFocus, Popups.any, AppUi.searchOpen, AppUi.accountMenu, navBusy) {
        // navBusy in the key list means a deliberate row transition starting or finishing resets this
        // wait, so it never races the transition's own requestFocus with a scroll-to-top reset.
        if (!isTv || rootFocus || Popups.any || AppUi.searchOpen || AppUi.accountMenu || navBusy) return@LaunchedEffect
        delay(500)
        if (!rootFocus && !Popups.any && !AppUi.searchOpen && !AppUi.accountMenu && !navBusy) {
            AppUi.restoreTick++
            delay(250)
            if (!rootFocus && !navBusy) focusContent()
        }
    }
    // Back: close the rail if it has focus, else scroll to the top and focus this tab's menu item, then ask before exit.
    var pendingTop by remember { mutableStateOf(false) }
    val focusTop: () -> Unit = {
        pendingTop = true
        scope.launch { runCatching { state.animateScrollToItem(0) } }
    }
    LaunchedEffect(pendingTop) {
        if (!pendingTop) return@LaunchedEffect
        delay(40)
        if (isTv && railOn) runCatching { navFr.requestFocus() }
        pendingTop = false
    }
    LaunchedEffect(AppChrome.topFocusTick) {
        if (AppChrome.topFocusTick == 0) return@LaunchedEffect
        focusTop()
    }
    MainBackSync(
        isTv = railOnTv,
        railFocused = SideMenu.open,
        topMenuFocused = topBarFocused,
        listState = state,
        closeRail = { SideMenu.close() },
        focusTop = focusTop,
    )
    Box(Modifier.fillMaxSize().background(Pal.Bg).onFocusChanged { rootFocus = it.hasFocus }.onKeyEvent { e ->
        // Options / Menu on the remote: page context menu (languages, sort). Cards that handle Menu keep their own.
        if (isTv && e.type == KeyEventType.KeyUp && e.key == Key.Menu && menu == null && !pageMenu) {
            pageMenu = true; true
        } else false
    }) {
        // Soft cinematic wash at the top (static gradient, no blur — cheap on Fire TV). Not a second copy of the hero art.
        CinematicWash()
        androidx.activity.compose.BackHandler(enabled = !Popups.any && state.firstVisibleItemIndex > 0) {
            // First Back: up to the top of the page (focus on its first item). The next Back reaches the top menu.
            scope.launch { runCatching { state.animateScrollToItem(0) }; delay(60); focusContent() }
        }
        Column(Modifier.fillMaxSize()) {
            if (AppUi.phoneNav) Spacer(Modifier.height(Layout.floatTop(false)))
        LazyColumn(state = state, modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(top = if (!AppUi.phoneNav && hero == null) Layout.floatTop(isTv) else 0.dp, bottom = 48.dp)) {
            item(key = "nav") {
                Column(Modifier.padding(horizontal = hPad)) {
                    if (tabbed) {
                        Spacer(Modifier.height(8.dp))
                        // TV: languages live in the Options / Menu context menu, not a second control on the page
                        if (AppUi.phoneNav || !isTv) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 4.dp), modifier = Modifier.focusRestorer()) {
                                item(key = "langs") {
                                    val label = when {
                                        langs.isNullOrEmpty() -> "Pick languages"
                                        else -> langs.sorted().joinToString(", ")
                                    }
                                    PillButton(label, { go(Screen.Languages(mode, Screen.Home)) }, size = Ts.HEAD, primary = langs.isNullOrEmpty())
                                }
                            }
                        }
                        // TV: the picked languages are always listed at the top (change them from the Menu key)
                        // A fixed-height strip: the loading note comes and goes without moving the rows below it
                        if (!langs.isNullOrEmpty()) Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.CenterStart) {
                            if (lib.loading) Column {
                                Text("Loading more… " + (if (lib.total > 0) "${lib.done} of ${lib.total} pages · " else "") + "%,d titles saved".format(lib.size),
                                    color = Pal.Dim, fontSize = Ts.SECONDARY.sp, maxLines = 1)
                                if (lib.total > 0) LinearProgressIndicator(progress = { (lib.done.toFloat() / lib.total).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(if (isTv) 0.4f else 1f).height(3.dp), color = Pal.Primary, trackColor = Pal.Dim.copy(alpha = 0.3f))
                            }
                        }
                        if (langs.isNullOrEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text(if (isTv && !AppUi.phoneNav)
                                "Press Options on the remote to choose the languages you watch. Their CAM / HD / 4K / Dub categories are merged into one set of rows."
                                else "Pick the languages you watch: their CAM / HD / 4K / Dub categories are merged into one set of rows.",
                                color = Pal.Dim, fontSize = Ts.SECONDARY.sp)
                        }
                    }
                    if (updateMsg.isNotEmpty()) { Spacer(Modifier.height(6.dp)); Text(updateMsg, color = Pal.Warn, fontSize = Ts.HEAD.sp, maxLines = 4) }
                }
            }
            if (heroPick != null && hero != null) item(key = "hero") {
                val h = heroPick
                Hero(repo, hero, isTv, hPad, "Play",
                    onPlay = { if (h.play.isSeries) open(h.play) else playOrGate(h.play) },
                    onInfo = { open(hero) },
                    playModifier = Modifier.focusRequester(heroPlayFr).onFocusChanged {
                        if (it.isFocused) { repo.lastFocus[screenKey] = "hero"; SideMenu.rememberContent(heroPlayFr) }
                    },
                    fillViewport = isTv,
                    heroModifier = (if (isTv) Modifier.fillParentMaxHeight() else Modifier).focusRequester(heroFr).onFocusChanged { if (it.isFocused) repo.lastFocus[screenKey] = "hero" }
                        .focusProperties { up = navFr; down = heroPlayFr },
                    slide = heroIx, slides = slides.size, onTouch = { heroTouched = System.currentTimeMillis() },
                    onStep = { d -> heroTouched = System.currentTimeMillis(); heroIx = (heroIx + d).mod(slides.size.coerceAtLeast(1)) },
                    onUp = { runCatching { navFr.requestFocus() }.onFailure { focusTop() } },
                    onDown = {
                        // Page down: the rows fill the screen, the banner is gone. Items: nav, hero, then the rows.
                        scope.launch {
                            runCatching { state.animateScrollToItem(2) }
                            delay(80)
                            if (runCatching { firstRowFr.requestFocus() }.isFailure) { delay(120); runCatching { firstRowFr.requestFocus() } }
                        }
                    },
                    billFr = heroFr,
                    onOpenMenu = if (railOnTv) ({ SideMenu.open(heroPlayFr) }) else null)
            }
            // A focusable target so Down from the top bar always has somewhere to go, even while rows are building.
            if (hero == null) item(key = "content-anchor") {
                val anchor = Modifier.focusRequester(placeholderFr).focusable()
                    .onFocusChanged { placeholderFocused = it.isFocused }
                    .onKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionUp) { focusTop(); true } else false
                    }
                when {
                    load.panel || firstLoad.visible -> FirstLoadPanel(firstLoad, stopLoad, Modifier.padding(hPad).then(anchor),
                        onResume = resumeLoad, onBackground = backgroundLoad, progress = load)
                    shelvesShown.isEmpty() && (lib.loading || !shelvesReady || repo.liveFetching) -> {
                        Column(anchor.padding(hPad)) {
                            repeat(2) {
                                Box(Modifier.fillMaxWidth().height(if (isTv) 140.dp else 100.dp).padding(bottom = 12.dp)
                                    .clip(RoundedCornerShape(Radii.poster)).shimmer())
                            }
                        }
                    }
                    shelvesShown.isEmpty() && repo.status.isEmpty() && !(lib.hasData && !shelvesReady) -> {
                        val emptyMsg = when {
                            tabbed && !langs.isNullOrEmpty() -> "Nothing found for these languages yet. Try Refresh or pick more languages."
                            else -> "Open Catalog Selector from Options or Settings to choose what to show."
                        }
                        EmptyState("Nothing here yet", emptyMsg, Modifier.padding(horizontal = hPad).then(anchor))
                    }
                    else -> Box(anchor.fillMaxWidth().height(1.dp))
                }
            }
            itemsIndexed(shelvesShown, key = { _, it -> it.key }) { rowIdx, shelf ->
                if (shelf.key == "onnow") { OnNowStrip(repo, shelf.items, hPad) { i -> play(shelf.items, i) }; return@itemsIndexed }
                // Lazy: a category's items are requested only when its row is composed (scrolled into view)
                if (shelf.cat != null && shelf.loading) LaunchedEffect(shelf.key) { repo.loadRow(shelf.cat) }
                Column {
                if (hero != null && isTv && rowIdx == 0)
                    Spacer(Modifier.height((LocalConfiguration.current.screenHeightDp * 0.13f).dp.coerceAtLeast(Layout.floatTop(true) + 8.dp)))
                Box(Modifier) {
                ShelfRow(repo, screenKey, shelf, isTv, hPad,
                    onLeftEdge = if (railOnTv) ({ SideMenu.open() }) else null,
                    onCardFocus = { SideMenu.rememberContent(it) },
                    listViewport = { state.layoutInfo.viewportSize.height },
                    listState = state,
                    onOpen = { it ->
                        when {
                            it.kind == "itv" -> play(shelf.items, shelf.items.indexOfFirst { x -> x.key == it.key }.coerceAtLeast(0))
                            shelf.key == "cont" || it.isEpisode() -> playOrGate(it)
                            else -> open(it)
                        }
                    },
                    onMenu = { menu = shelf to it },
                    onRefresh = if (shelf.key == "ai") ({ scope.launch { Ai.refreshSuggested(repo, force = true) } }) else null,
                    onSeeAll = shelf.cat?.let { c -> { go(Screen.Grid(c, Screen.Home)) } } ?: shelf.pool?.let { p -> { go(p) } },
                    // Every row (not just the first) gets its own requester and explicit scroll-then-focus
                    // handling for Up/Down. A LazyColumn only composes what's near the viewport, so the
                    // default focus search silently fails - navigation just "stops" - whenever the
                    // neighbouring row hasn't been composed yet; scrolling to it first is what actually works.
                    leadFr = rowFr(rowIdx, shelf.key),
                    onUp = if (rowIdx == 0) ({
                        scope.launch {
                            navBusy = true
                            try {
                                runCatching { state.animateScrollToItem(0) }
                                delay(40)
                                if (hero != null) runCatching { heroPlayFr.requestFocus() }.onFailure { runCatching { navFr.requestFocus() } }
                                else runCatching { navFr.requestFocus() }
                            } finally { navBusy = false }
                        }
                    }) else ({
                        scope.launch {
                            navBusy = true
                            try {
                                val prev = shelvesShown[rowIdx - 1]
                                runCatching { state.animateScrollToItem((rowIdx - 1 + 2).coerceAtLeast(0)) }
                                delay(70)
                                if (runCatching { rowFr(rowIdx - 1, prev.key).requestFocus() }.isFailure) { delay(130); runCatching { rowFr(rowIdx - 1, prev.key).requestFocus() } }
                            } finally { navBusy = false }
                        }
                    }),
                    onDown = if (rowIdx == shelvesShown.lastIndex) null else ({
                        scope.launch {
                            navBusy = true
                            try {
                                val next = shelvesShown[rowIdx + 1]
                                runCatching { state.animateScrollToItem(rowIdx + 1 + 2) }
                                delay(70)
                                if (runCatching { rowFr(rowIdx + 1, next.key).requestFocus() }.isFailure) { delay(130); runCatching { rowFr(rowIdx + 1, next.key).requestFocus() } }
                            } finally { navBusy = false }
                        }
                    })
                )
                }
                }
            }
        }
        }
        if (AppUi.phoneNav) {
            Row(
                Modifier.align(Alignment.TopStart).fillMaxWidth().zIndex(4f).chromeBar()
                    .padding(start = hPad, end = hPad, top = Layout.PHONE_TOP, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BlueyMark(size = Layout.LOGO_PHONE)
                FitText(loadStatus.replace("\n", "  ·  "), color = Pal.Dim, fontSize = Ts.CAPTION.sp, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                AvatarButton { AppUi.accountMenu = true }
            }
        } else {
            TopNavBar(
                mode, topTabs(go) { go(Screen.Search) },
                if (railOnTv) ({ SideMenu.open() }) else null,
                { AppUi.accountMenu = true },
                Modifier.align(Alignment.TopStart).fillMaxWidth().zIndex(4f)
                    .onFocusChanged { topBarFocused = it.hasFocus },
                pill = loadStatus,
                onDown = { focusContent() },
                chips = (if (mode == "home") homeLangs else langs).orEmpty().sorted().map { langChip(it) }
            ) { k ->
                when (k) {
                    mode -> Modifier.focusRequester(navFr).onFocusChanged { if (it.isFocused) repo.lastFocus[screenKey] = "nav" }
                    "search" -> Modifier.focusRequester(searchFr).onFocusChanged { if (it.isFocused) repo.lastFocus[screenKey] = "search" }
                    else -> Modifier
                }
            }
        }

        menu?.let { (shelf, item) ->
            val opts = buildList<Pair<String, () -> Unit>> {
                if (item != null) {
                    if (shelf.key == "cont") {
                        val (p, _) = repo.store.resumeInfo(item)
                        add("Resume from ${fmt(p)}" to { menu = null; playOrGate(item) })
                        add("Start Over" to { menu = null; repo.store.removeResume(item.key); contVer++; playOrGate(item) })
                        if (item.isEpisodeLike()) parentSeries(repo, item)?.let { ps ->
                            add("See All Episodes" to { menu = null; go(Screen.Detail(ps, Screen.Home, item.key)) })
                        }
                    }
                    if (shelf.key == "ai") {
                        // Suggestions: Already Watched, Like, Dislike, Add to Watchlist. Each removes this one card
                        // in place and moves focus; none of them asks Gemini or rebuilds Home.
                        add(AiSuggest.WATCHED to { Ai.markWatched(repo, item, moveFocus = true); contVer++; menu = null; toast(ctx, "Marked as watched") })
                        AiFeedback.menuItems(Ai.voteOf(item)).forEach { (label, vote) ->
                            add(label to { Ai.toggleVote(repo, item, vote, moveFocus = true); menu = null })
                        }
                        val aiBefore = Ai.visibleFor(repo)
                        addAll(watchlistOptions(repo, item, ctx, { Ai.noteRemoval(aiBefore, item); Ai.drop(repo, item); menu = null }) { menu = null; listPickBefore = aiBefore.map { it.key }; listPick = item })
                    } else {
                        if (item.kind == "itv") add((if (repo.isFav(item)) "Remove from My Channels" else "Add to My Channels") to { repo.toggleFav(item); menu = null })
                        else addAll(watchlistOptions(repo, item, ctx, { menu = null }) { menu = null; listPick = item })
                        if (item.kind == "vod" && !item.isEpisode()) {
                            AiFeedback.menuItems(Ai.voteOf(item)).forEach { (label, vote) ->
                                add(label to { Ai.toggleVote(repo, item, vote); menu = null })
                            }
                        }
                    }
                    if (item.kind == "vod" && !item.isSeries && shelf.key != "ai") add((if (repo.isWatched(item)) "Mark as Unwatched" else "Mark as Watched") to { repo.setWatched(item, !repo.isWatched(item)); contVer++; menu = null })
                    if (item.kind == "vod" && (shelf.versions[item.key] ?: 0) > 1) add("Versions: ${shelf.versions[item.key]}" to { menu = null; open(item) })
                    if (item.kind == "vod" && !item.isEpisode()) add(repo.guideLabel(item) to { repo.toggleAdult(item); menu = null })
                    if (shelf.key == "cont") add("Remove from History" to {
                        val keys = shelf.items.distinctBy { it.key }.take(ROW_LIMIT).map { it.key }
                        FocusStay.afterRemove(keys, item.key)?.let { n ->
                            repo.focusItem(screenKey, "${shelf.key}|$n"); ListFocus.pending = shelf.key to n
                        }
                        repo.store.removeResume(item.key); menu = null; contVer++
                    })
                    if (item.kind == "itv" && repo.selectorMode) add("Hide Channel" to {
                        val keys = shelf.items.distinctBy { it.key }.take(ROW_LIMIT).map { it.key }
                        FocusStay.afterRemove(keys, item.key)?.let { n ->
                            repo.focusItem(screenKey, "${shelf.key}|$n"); ListFocus.pending = shelf.key to n
                        }
                        repo.toggleHideChannel(item); menu = null
                    })
                }
                // The title's own category, whichever row it sits in (language rows mix categories)
                if (item != null && item.kind == "vod") repo.vodCats.firstOrNull { it.id == item.cat }?.let { c ->
                    add("Open category: ${c.title}" to { menu = null; go(Screen.Grid(c, Screen.Home)) })
                }
                if (shelf.key.startsWith("saved:")) add("Remove saved catalog" to { menu = null; SavedCatalogs.remove(repo.store, shelf.key.removePrefix("saved:")) })
                if (shelf.key == "cont") add("Clear All History" to { menu = null; clearHist = true })
                if (shelf.key == "ai") add(AiSuggest.REFRESH to { menu = null; scope.launch { Ai.refreshSuggested(repo, force = true) } })
                if (shelf.key == "fav" || shelf.key.startsWith("wl:")) add("Manage Watchlists" to { menu = null; listPick = WATCHLIST_MANAGER })
                shelf.pool?.let { p -> add("See All: ${shelf.title}" to { menu = null; go(p) }) }
                shelf.cat?.let { c ->
                    add("See All in ${shelf.title}" to { menu = null; go(Screen.Grid(c, Screen.Home)) })
                    add("Move Row Up" to { repo.moveCat("vod", c.id, -1) })
                    add("Move Row Down" to { repo.moveCat("vod", c.id, 1) })
                    add("Move Row to Top" to { repo.moveCatTo("vod", c.id, true); menu = null })
                    val gKey = "vod:${c.id}"
                    val gOn = repo.groupOn(gKey)
                    add((if (gOn) "Hide" else "Show") to {
                        repo.setGroupsOn(listOf(gKey to shelf.title), !gOn); menu = null
                        repo.status = "\"${shelf.title}\" " + (if (gOn) "hidden" else "shown") + ". Change this in Catalog Selector."
                    })
                    add("Show All" to { repo.setGroupsOn(listOf(gKey to shelf.title), true); menu = null })
                    add("Hide All" to {
                        repo.setGroupsOn(listOf(gKey to shelf.title), false); menu = null
                        repo.status = "\"${shelf.title}\" hidden. Show it again in Catalog Selector."
                    })
                    if (shelf.error.isNotEmpty()) add("Retry Loading" to { repo.retryRow(c); menu = null })
                }
                if (shelf.cat == null) add("Hide This Category" to {
                    val nextShelf = FocusStay.afterRemove(shelvesShown.map { it.key }, shelf.key)
                    val hop = shelvesShown.firstOrNull { it.key == nextShelf }?.items?.firstOrNull()
                    if (hop != null && nextShelf != null) {
                        repo.focusItem(screenKey, "$nextShelf|${hop.key}"); ListFocus.pending = nextShelf to hop.key
                    }
                    repo.hideRow(mode, shelf.key, shelf.title); menu = null
                    repo.status = "\"${shelf.title}\" hidden. Show it again in Catalog Selector."
                })
                if (tabbed) add("Languages" to { menu = null; go(Screen.Languages(mode, Screen.Home)) })
                add("Catalog Selector" to { menu = null; go(Screen.Categories) })
            }
            val title = item?.let { (if (it.season.isNotEmpty()) "${it.season} · " else "") + Names.title(it.name) } ?: shelf.cat?.let { c ->
                val pos = repo.visibleVod().indexOfFirst { it.id == c.id }
                "${shelf.title}  ·  Row ${pos + 1}"
            } ?: shelf.title
            ChoiceDialog(title, opts, focusKey = shelf.key + (item?.key ?: "")) { menu = null }
        }
        listPick?.let { li -> WatchlistPicker(repo, li.takeIf { it !== WATCHLIST_MANAGER }) {
            val rec = listPickBefore
            listPick = null; listPickBefore = null
            if (li !== WATCHLIST_MANAGER && rec != null && repo.listedKeys().contains(li.key)) {
                Ai.pendingFocus = AiSuggest.focusAfterRemoval(rec, li.key); Ai.drop(repo, li)
            }
        } }
        if (clearHist) {
            ChoiceDialog("Clear All Watch History?", listOf(
                "Clear All History" to { repo.store.clearHistory(); heroMemo.clear(); HeroCache.clear(repo.store); clearHist = false; contVer++; toast(ctx, "Watch history cleared") },
                "Cancel" to { clearHist = false }
            ), focusKey = "clear-hist") { clearHist = false }
        }
        if (pageMenu) {
            ChoiceDialog("Options", buildList {
                add(AppChrome.GO_HOME to { pageMenu = false; AppChrome.goHome() })
                if (tabbed) add("Languages" to { pageMenu = false; go(Screen.Languages(mode, Screen.Home)) })
                add("Catalog Selector" to { pageMenu = false; go(Screen.Categories) })
                add("Load more titles in background" to { pageMenu = false; Notice.show(repo.loadMoreInBackground()) })
                add("Exit ${ctx.getString(R.string.app_name)}" to { pageMenu = false; exitApp(ctx) })
            }, focusKey = "page-menu") { pageMenu = false }
        }
    }
}

@Composable
private fun Hero(repo: Repo, raw: Item, isTv: Boolean, hPad: Dp, playLabel: String, onPlay: () -> Unit, onInfo: () -> Unit, playModifier: Modifier,
                 heroModifier: Modifier = Modifier, slide: Int = 0, slides: Int = 1, onTouch: () -> Unit = {}, onStep: (Int) -> Unit = {},
                 onUp: (() -> Unit)? = null, onOpenMenu: (() -> Unit)? = null, onDown: (() -> Unit)? = null, billFr: FocusRequester? = null, fillViewport: Boolean = false) {
    val meta = rememberMeta(raw)
    val item = raw.withMeta(meta)
    var fav by remember(item.key) { mutableStateOf(repo.isFav(item)) }
    val name = HeroTitle.display(item.name, meta?.title?.ifEmpty { null }, episode = item.isEpisode() || item.isEpisodeLike())
    val screenH = LocalConfiguration.current.screenHeightDp
    val heroH = if (isTv) (screenH * 0.74f).dp.coerceAtLeast(340.dp) else 280.dp
    // A real backdrop is shown full size and sharp; with only a poster, the poster is shown crisp beside the text instead of stretched
    val backdrop = BackdropArt.distinct(meta?.backdrop, item.img)?.let { HeroArt.sharpUrl(it) }?.ifEmpty { null }
    // Full-bleed billboard on TV. Up goes to the top menu, Down reaches Play.
    // Left on a hero button moves to the previous button; Left on Play (or on the first
    // slide, when the billboard itself is focused) opens the side menu. Right / Left on
    // the billboard page the carousel when not at that end.
    var billboardFocused by remember { mutableStateOf(false) }
    // Order matters: focus observers and key handlers sit above focusable(), or they never see the banner's own focus
    Box(Modifier.fillMaxWidth().then(if (fillViewport) Modifier else Modifier.height(heroH))
        .then(heroModifier)
        .onFocusChanged { billboardFocused = it.isFocused }
        .onKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
            onTouch()
            when (e.key) {
                // Left / Right on the banner page through the slides (wrapping around)
                Key.DirectionLeft -> if (billboardFocused && slides > 1) { onStep(-1); true } else false
                Key.DirectionRight -> if (billboardFocused && slides > 1) { onStep(1); true } else false
                Key.DirectionUp -> { onUp?.invoke(); onUp != null }
                // Handled here, not left to focusProperties' down = heroPlayFr: that redirect only
                // moves focus onto the Play button (no visible change on a full-bleed banner), so the
                // page-down-to-rows action needed a second press once focus landed there. One press now.
                Key.DirectionDown -> { onDown?.invoke(); onDown != null }
                else -> false
            }
        }
        .focusable()) {
        if (backdrop != null) {
            androidx.compose.animation.Crossfade(backdrop, animationSpec = androidx.compose.animation.core.tween(Motion.MS), label = "hero") { url ->
                Poster(url, name, Modifier.fillMaxSize(), ContentScale.Crop, initialsSize = 1, decode = if (isTv) 1600 else 1000)
            }
        } else {
            Box(Modifier.fillMaxSize().background(
                Brush.linearGradient(listOf(Color(0xFF0B1826), Color(0xFF12304F), Color(0xFF071018)))))
        }
        if (backdrop == null && isTv && item.img.isNotEmpty()) Poster(item.img, name,
            Modifier.align(Alignment.CenterEnd).padding(end = 72.dp, top = 48.dp, bottom = 48.dp).fillMaxHeight().aspectRatio(2f / 3f).clip(RoundedCornerShape(Radii.poster)),
            ContentScale.Crop, initialsSize = 1, decode = 900)
        // Light dimming only on the text side so the picture stays clear
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Pal.Bg.copy(alpha = 0.90f), 0.45f to Pal.Bg.copy(alpha = 0.40f), 0.75f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Pal.Bg)))
        Row(Modifier.fillMaxSize().padding(start = if (isTv) 56.dp else hPad, end = if (isTv) 56.dp else hPad,
            top = if (isTv) Layout.floatTop(true) + 8.dp else 18.dp, bottom = if (isTv) 36.dp else 18.dp), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (isTv) 12.dp else 8.dp)) {
                Text(name, color = Pal.Text, fontSize = if (isTv) 42.sp else Ts.TITLE.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.6).sp, maxLines = 2, overflow = TextOverflow.Clip)
                MetaLine(item, meta)
                if (item.desc.isNotEmpty()) Text(item.desc, color = Pal.Desc, fontSize = if (isTv) Ts.ROW.sp else Ts.SECONDARY.sp,
                    maxLines = if (isTv) 3 else 2, overflow = TextOverflow.Clip, modifier = Modifier.fillMaxWidth(if (isTv) 0.46f else 1f))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val heroBtnKeys: (Int) -> Modifier = { pos ->
                        Modifier.onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (e.key) {
                                // Left on Play / Right on Watchlist: the previous / next slide
                                Key.DirectionLeft -> if (pos == 0 && slides > 1) { onStep(-1); true } else if (pos == 0 && onOpenMenu != null) { onOpenMenu.invoke(); true } else false
                                Key.DirectionRight -> if (pos == 2 && slides > 1) { onStep(1); true } else false
                                Key.DirectionUp -> if (billFr != null && runCatching { billFr.requestFocus() }.isSuccess) true else if (onUp != null) { onUp.invoke(); true } else false
                                Key.DirectionDown -> if (onDown != null) { onDown.invoke(); true } else false
                                else -> false
                            }
                        }
                    }
                    PillButton(playLabel.ifEmpty { "Play" }, onPlay, playModifier.onFocusChanged { if (it.isFocused) Keys.focused = raw }.then(heroBtnKeys(0)), primary = true, icon = Ic.Play)
                    PillButton("More info", onInfo, heroBtnKeys(1))
                    PillButton("Watchlist", { repo.toggleFav(raw); fav = repo.isFav(raw) }, heroBtnKeys(2), icon = if (fav) Ic.Check else Ic.Add)
                    if (slides > 1) {
                        Spacer(Modifier.width(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            repeat(slides) { i ->
                                Box(Modifier.size(if (i == slide) 10.dp else 7.dp).clip(RoundedCornerShape(50))
                                    .background(if (i == slide) Pal.Primary else Pal.Dim.copy(alpha = 0.6f)))
                            }
                        }
                    }
                }
            }
            if (!isTv && item.img.isNotEmpty()) {
                Spacer(Modifier.width(16.dp))
                Poster(item.img, name, Modifier.width(110.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(Radii.poster)))
            }
        }
    }
}

@Composable
fun MetaLine(item: Item, meta: Meta? = null) {
    val parts = listOfNotNull(
        item.year.ifEmpty { null },
        meta?.imdbRating?.ifEmpty { null }?.let { "IMDb $it" }
            ?: item.rating.ifEmpty { null }?.takeIf { it != "0" && it != "0.0" }?.let { "★ $it" },
        meta?.rating?.ifEmpty { null }?.takeIf { meta.imdbRating.isEmpty() && it != item.rating }?.let { "TMDB $it" },
        meta?.runtime?.ifEmpty { null } ?: item.length.ifEmpty { null },
        if (item.isSeries) "Series" else null,
        meta?.genres?.ifEmpty { null } ?: item.genre.ifEmpty { null }
    )
    if (parts.isNotEmpty()) FitText(parts.joinToString("   ·   "), color = Pal.Dim, fontSize = Ts.HEAD.sp)
}

@Composable
private fun ShelfRow(repo: Repo, screen: String, shelf: Shelf, isTv: Boolean, hPad: Dp, onOpen: (Item) -> Unit, onMenu: (Item?) -> Unit, onSeeAll: (() -> Unit)?,
                     onLeftEdge: (() -> Unit)? = null, onCardFocus: (FocusRequester) -> Unit = {}, listViewport: () -> Int = { 0 },
                     listState: LazyListState? = null, onRefresh: (() -> Unit)? = null, leadFr: FocusRequester? = null, onUp: (() -> Unit)? = null, onDown: (() -> Unit)? = null) {
    // Reaching the end of a row fetches a little more (that row's category, or the row's language)
    val onEnd: () -> Unit = {
        shelf.cat?.let { repo.lib.moreInCat(it.id) } ?: shelf.pool?.let { p -> repo.lib.more(p.tab, setOf(p.lang)) }
    }
    val state = remember(shelf.key) { repo.listStates.getOrPut("$screen|${shelf.key}") { LazyListState() } }
    val posterW = posterWidth(isTv)
    val tileW = if (isTv) 168.dp else 128.dp
    val shown = remember(shelf.items) { shelf.items.distinctBy { it.key }.take(ROW_LIMIT) }
    // Focused card in this row (-1: none) and how many cards there are, so the row's ends never hand focus to another row
    var focusIx by remember(shelf.key) { mutableIntStateOf(-1) }
    val frs = remember(shelf.key) { mutableMapOf<String, FocusRequester>() }
    fun frOf(k: String) = frs.getOrPut(k) { FocusRequester() }
    fun cardPivot(i: Int) = if (isTv) Modifier.pivotInList(vertical = false, state = state, index = { i }) else Modifier
    val hasSeeAll = onSeeAll != null && shelf.items.isNotEmpty()
    val cardCount = shown.size + (if (hasSeeAll) 1 else 0) + (if (onRefresh != null) 1 else 0)
    // TV: the focused card stays ~12 % in from the left; the focused row stays ~12 % down from the top
    val pivot = if (isTv && listState != null) Modifier.pivotInList(vertical = true, state = listState, key = shelf.key) else Modifier
    // After a suggestion is reviewed, move focus to the next (or previous) card, or the Refresh tile
    LaunchedEffect(shown.map { it.key }, onRefresh != null, Ai.pendingFocus, ListFocus.pending) {
        val pending = ListFocus.pending
        val readyKeys = shown.map { it.key } +
            listOfNotNull("__seeall__".takeIf { hasSeeAll }, "__refresh__".takeIf { onRefresh != null })
        if (ListFocus.shouldRequest(shelf.key, pending, readyKeys)) {
            kotlinx.coroutines.delay(16)
            runCatching { frOf(pending!!.second).requestFocus() }
            ListFocus.pending = null
            return@LaunchedEffect
        }
        if (pending != null && pending.first == shelf.key) return@LaunchedEffect
        if (shelf.key != "ai") return@LaunchedEffect
        val target = Ai.pendingFocus ?: return@LaunchedEffect
        Ai.pendingFocus = null
        kotlinx.coroutines.delay(16)
        when (target) {
            is AiSuggest.FocusAfter.Item -> runCatching { frOf(target.key).requestFocus() }
            AiSuggest.FocusAfter.Refresh -> runCatching { frOf("__refresh__").requestFocus() }
            AiSuggest.FocusAfter.None -> {}
        }
    }
    Column(Modifier.then(pivot).padding(top = if (isTv) 22.dp else 12.dp)) {
        Row(Modifier.padding(horizontal = hPad), verticalAlignment = Alignment.CenterVertically) {
            // Touch: tapping the row title opens the whole category. TV: the "See all" tile at the row's end does
            // (the title is not a focus stop, so Up / Down between rows needs no extra press)
            val titleTap = if (AppUi.phoneNav && hasSeeAll) Modifier.clip(RoundedCornerShape(Radii.row)).clickable { onSeeAll?.invoke() } else Modifier
            FitText(shelf.title + (if (AppUi.phoneNav && hasSeeAll) "  ›" else ""), color = Pal.Text, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false).then(titleTap))
            if (shelf.cat?.locked == true) Text("  🔒", fontSize = Ts.HEAD.sp)
            if (!isTv) {
                // Phones: "⋮" next to the title opens the row menu (move / hide). TV: Menu (or long-press OK) on any card in
                // the row opens the same menu, so Up / Down between rows needs no extra stop
                Spacer(Modifier.width(6.dp))
                Box(Modifier.focusCard({ onMenu(null) }, shape = RoundedCornerShape(Radii.row)).padding(horizontal = 10.dp, vertical = 2.dp)) {
                    Text("⋮", color = Pal.Dim, fontSize = Ts.ROW.sp)
                }
            }
        }
        if (shelf.error.isNotEmpty() && shelf.items.isEmpty()) {
            Row(Modifier.padding(horizontal = hPad, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Couldn't load: ${shelf.error}", color = Pal.Warn, fontSize = Ts.SECONDARY.sp, maxLines = 2, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(10.dp))
                PillButton("Retry", { shelf.cat?.let { repo.retryRow(it) } }, size = Ts.SECONDARY)
            }
            return@Column
        }
        Spacer(Modifier.height(6.dp))
        LazyRow(
            state = state,
            horizontalArrangement = Arrangement.spacedBy(if (isTv) 16.dp else 10.dp),
            contentPadding = PaddingValues(horizontal = hPad, vertical = if (isTv) 10.dp else 8.dp),
            modifier = Modifier.focusRestorer()
                .onFocusChanged { if (!it.hasFocus) focusIx = -1 }
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    if (e.key == Key.DirectionUp && onUp != null) { onUp(); return@onPreviewKeyEvent true }
                    if (e.key == Key.DirectionDown && onDown != null) { onDown(); return@onPreviewKeyEvent true }
                    when (RowNav.onKey(focusIx, cardCount, when (e.key) { Key.DirectionLeft -> TabNav.Dir.LEFT; Key.DirectionRight -> TabNav.Dir.RIGHT; else -> TabNav.Dir.OTHER }, onLeftEdge != null)) {
                        RowNav.Action.NONE -> false
                        RowNav.Action.STAY -> true
                        RowNav.Action.TO_MENU -> { onLeftEdge?.invoke(); true }
                    }
                }
        ) {
            if (shelf.loading && shelf.items.isEmpty()) {
                items(7) { si ->
                    Column(Modifier.width(posterW).then(if (si == 0 && leadFr != null) Modifier.focusRequester(leadFr).focusable() else Modifier)) {
                        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(Radii.poster)).shimmer())
                        Spacer(Modifier.height(6.dp))
                        Box(Modifier.fillMaxWidth(0.7f).height(12.dp).clip(RoundedCornerShape(4.dp)).shimmer())
                    }
                }
            }
            itemsIndexed(shown, key = { _, it -> it.key }) { i, it ->
                val k = "${shelf.key}|${it.key}"
                val fr = frOf(it.key)
                RestoreFocus(repo, screen, k, fr)
                // 2.15.8: ask for more 8 cards before the end, so the next titles are ready when the row gets there
                if (onSeeAll != null && i >= shown.size - 8) LaunchedEffect(shelf.key, shown.size) { onEnd() }
                val track = cardPivot(i).then(if (isTv) Modifier.animateItemPlacement() else Modifier)
                    .then(if (i == 0 && leadFr != null) Modifier.focusRequester(leadFr) else Modifier).focusRequester(fr).onFocusChanged { f -> if (f.hasFocus) { focusIx = i; onCardFocus(fr) } }
                if (shelf.kind == "itv") {
                    ChannelTile(it, tileW, repo.isFav(it), track, { onOpen(it) }, { onMenu(it) }) { repo.focusItem(screen, k); Keys.focused = it }
                } else {
                    PosterCard(it, posterW, shelf.progress[it.key], track, { onOpen(it) }, { onMenu(it) },
                        fav = repo.isFav(it), versions = shelf.versions[it.key] ?: 0, showOnly = shelf.key == "cont") { repo.focusItem(screen, k); Keys.focused = it }
                }
            }
            if (onSeeAll != null && shelf.items.isNotEmpty()) {
                item(key = "seeall") {
                    LaunchedEffect(shelf.key) { onEnd() }
                    val sfr = frOf("__seeall__")
                    Box(
                        cardPivot(shown.size).then(if (isTv) Modifier.animateItemPlacement() else Modifier)
                            .width(if (shelf.kind == "itv") tileW else posterW).aspectRatio(if (shelf.kind == "itv") 16f / 9f else 2f / 3f).focusRequester(sfr)
                            .onFocusChanged { f -> if (f.hasFocus) { focusIx = shown.size; onCardFocus(sfr) } }
                            .focusCard(onSeeAll, scale = if (isTv) FocusPivot.CARD_SCALE else 1.06f).background(Pal.Card),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("See all  ›", color = Pal.Text, fontSize = Ts.ROW.sp, fontWeight = FontWeight.SemiBold)
                            Text(shelf.title, color = Pal.Dim, fontSize = Ts.CAPTION.sp, maxLines = 2, overflow = TextOverflow.Clip,
                                modifier = Modifier.padding(horizontal = 8.dp))
                        }
                    }
                }
            }
            if (onRefresh != null) {
                // Suggested for you (1.97): Refresh Suggestions at the row's end; when every suggestion was reviewed
                // (watched, added to a list or disliked) it is the only, wider tile with a short note
                item(key = "refresh") {
                    val rfr = frOf("__refresh__")
                    val all = shown.isEmpty()
                    val busy = Ai.refreshing
                    Box(
                        cardPivot(shown.size + (if (hasSeeAll) 1 else 0))
                            .width(if (all) posterW * 2 + 16.dp else posterW).aspectRatio(if (all) 4f / 3f else 2f / 3f).focusRequester(rfr)
                            .onFocusChanged { f -> if (f.hasFocus) { focusIx = shown.size + (if (hasSeeAll) 1 else 0); onCardFocus(rfr) } }
                            .focusCard({ if (!busy) onRefresh() }, scale = if (isTv) FocusPivot.CARD_SCALE else 1.06f).background(if (all) Pal.Accent.copy(alpha = 0.22f) else Pal.Card),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 12.dp)) {
                            Text("↻", color = Pal.Text, fontSize = Ts.TITLE.sp)
                            Text(if (busy) "Finding new picks…" else AiSuggest.REFRESH, color = Pal.Text, fontSize = Ts.ROW.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 2, overflow = TextOverflow.Clip, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            val note = when {
                                Ai.lastError.isNotEmpty() && !busy -> Ai.lastError
                                all -> "You have reviewed every suggestion"
                                else -> ""
                            }
                            if (note.isNotEmpty()) Text(note, color = Pal.Dim, fontSize = Ts.CAPTION.sp, maxLines = 3, overflow = TextOverflow.Clip,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
}

private val EP_TAIL = Regex("""(?i)\s*[-–:·]?\s*\bS\d{1,2}\s*[ .:_-]?\s*E\d{1,3}\b.*$""")
private val SEASON_TAIL = Regex("""(?i)\s*[-–:·]?\s*\bseason\s*\d+\b.*$""")

/** The show's own name for an episode: no season or episode number ("Show S02 E05" becomes "Show"). */
fun showTitle(item: Item): String {
    val n = Names.title(item.name)
    return n.replace(EP_TAIL, "").replace(SEASON_TAIL, "").trim().ifEmpty { n }
}

@Composable
fun PosterCard(raw: Item, width: Dp, progress: Float?, modifier: Modifier, onClick: () -> Unit, onMenu: () -> Unit,
               fav: Boolean = false, versions: Int = 0, showOnly: Boolean = false, onFocused: () -> Unit = {}) {
    // TMDB / OMDb details are looked up only for cards that are on screen
    val meta = rememberMeta(raw)
    val item = raw.withMeta(meta)
    val name = meta?.title?.ifEmpty { null } ?: Names.title(item.name)
    val q = raw.parsed.quality
    val tv = !AppUi.phoneNav
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.width(width)) {
        Box(modifier.fillMaxWidth().aspectRatio(2f / 3f).onFocusChanged { focused = it.hasFocus }
            .focusCard(onClick, onMenu, onFocused, scale = if (tv) FocusPivot.CARD_SCALE else 1.06f,
                onDoubleTap = if (tv || raw.kind != "vod" || raw.isEpisode()) null else ({ AppUi.quickFav(raw) }))) {
            Poster(item.img, name, Modifier.fillMaxSize())
            val tag = when {
                item.isSeries -> "SERIES"
                versions > 1 -> "$versions VERSIONS"
                q == "CAM" || q == "TS" -> q
                else -> ""
            }
            if (tag.isNotEmpty()) {
                Text(tag, color = Color.White, fontSize = Ts.CAPTION.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp).background(if (tag == "CAM" || tag == "TS") Color(0xFF8D6E00) else Pal.Accent, RoundedCornerShape(3.dp)).padding(horizontal = 4.dp, vertical = 1.dp))
            }
            if (fav) Text("★", color = Pal.Highlight, fontSize = 16.sp,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).background(Color(0x99000000), RoundedCornerShape(10.dp)).padding(horizontal = 5.dp))
            if (item.locked) Text("🔒", fontSize = Ts.HEAD.sp, modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp))
            if (progress != null && progress > 0f) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0x88FFFFFF)))
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(progress).height(4.dp).background(Pal.Accent))
            }
        }
        Spacer(Modifier.height(if (tv) 8.dp else 6.dp))
        // Year and rating (IMDb when known)
        val r = meta?.imdbRating?.ifEmpty { null } ?: item.rating.takeIf { item.ratingNum > 0 }
        val y = item.year.ifEmpty { raw.parsed.year }
        val sub = listOfNotNull(y.ifEmpty { null }, r?.let { "★ $it" }).joinToString("  ·  ")
        // Continue watching names the show only: no season or episode number
        val title = when {
            showOnly && raw.isEpisode() -> showTitle(raw)
            showOnly -> name
            item.season.isNotEmpty() -> "${item.season} · $name"
            else -> name
        }
        if (tv) {
            // TV (1.92, less clutter): one quiet title line; year / rating only on the focused card. Fixed height, so
            // moving focus never re-lays out the row.
            // 1.97: the box used to be 36 dp while Material's default 24 sp line height made the two lines ~48 dp, so the
            // year / rating line was cut off. Explicit line heights, and the box sized in sp so the font scale fits too.
            Column(Modifier.fillMaxWidth().height(CardCaption.tvHeight())) {
                Text(title, color = if (focused) Pal.Text else Pal.Dim, fontSize = Ts.SECONDARY.sp, lineHeight = CardCaption.TITLE_LH.sp,
                    fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Normal, minLines = 2, maxLines = 2, overflow = TextOverflow.Clip)
                if (focused && sub.isNotEmpty()) Text(sub, color = Pal.Dim, fontSize = Ts.CAPTION.sp, lineHeight = CardCaption.SUB_LH.sp, maxLines = 1)
            }
        } else {
            Text(title, color = Pal.Text2, fontSize = Ts.SECONDARY.sp, lineHeight = CardCaption.TITLE_LH.sp, minLines = 2, maxLines = 2, overflow = TextOverflow.Clip)
            if (sub.isNotEmpty()) Text(sub, color = Pal.Dim, fontSize = Ts.CAPTION.sp, lineHeight = CardCaption.SUB_LH.sp, maxLines = 1)
            Spacer(Modifier.height(2.dp))
        }
    }
}

@Composable
fun ChannelTile(item: Item, width: Dp, fav: Boolean, modifier: Modifier, onClick: () -> Unit, onMenu: () -> Unit, onFocused: () -> Unit = {}) {
    Column(Modifier.width(width)) {
        Box(modifier.fillMaxWidth().aspectRatio(16f / 9f).focusCard(onClick, onMenu, onFocused, scale = if (!AppUi.phoneNav) FocusPivot.CARD_SCALE else 1.06f).background(Pal.Card)) {
            Poster(item.img, item.name, Modifier.fillMaxSize().padding(if (item.img.isNotEmpty()) 10.dp else 0.dp), ContentScale.Fit)
            if (item.num > 0) Text("${item.num}", color = Color.White, fontSize = Ts.CAPTION.sp,
                modifier = Modifier.align(Alignment.BottomStart).padding(5.dp).background(Color(0xAA000000), RoundedCornerShape(3.dp)).padding(horizontal = 4.dp))
            if (fav) Text("★", color = Pal.Highlight, fontSize = 15.sp, modifier = Modifier.align(Alignment.TopEnd).padding(5.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(if (item.kind == "itv") ChannelTitle.pretty(item.name) else item.name, color = Pal.Text2, fontSize = Ts.SECONDARY.sp, lineHeight = CardCaption.TITLE_LH.sp, minLines = 2, maxLines = 2, overflow = TextOverflow.Clip)
    }
}

private fun seasonNo(e: Item): Int = EpisodeOrder.seasonNo(e)
private fun episodeNo(e: Item): Int = EpisodeOrder.episodeNo(e)

/** "4K · Hindi" / "CAM · Hindi · Dub" for the Versions selector. */
private fun versionLabel(repo: Repo, v: Item): String {
    val p = v.parsed
    val cat = repo.vodCats.firstOrNull { it.id == v.cat }
    val q = p.quality.ifEmpty { cat?.let { Tags.quality(it.title).first } ?: "" }.ifEmpty { "Standard" }
    val dub = p.dub || (cat != null && Tags.isDub(cat.title))
    val season = Tags.episodeOf(v.name).first.takeIf { it > 0 && v.isSeries }?.let { "Season $it" }
    return listOfNotNull(q, repo.lib.itemLang(v).takeIf { it != Tags.OTHER }, if (dub) "Dub" else null, season).joinToString(" · ")
}

/** Movie / series page: backdrop, poster, info (TMDB / IMDb when keys are set), Versions, Play / Resume, seasons and episodes. */
@Composable
fun DetailScreen(repo: Repo, item: Item, play: (List<Item>, Int) -> Unit, onBack: () -> Unit, tick: Int,
                 focusEp: String? = null, go: (Screen) -> Unit = {}) {
    val isTv = rememberIsTv()
    val scope = rememberCoroutineScope()
    val versions = remember(item.key, repo.lib.version) { if (item.id.startsWith("grp:")) listOf(item) else repo.lib.versionsOf(item) }
    val verPref = remember(versions) { VersionPick.prefKey(versions, item) }
    // Selected version: the one played last, else one in Continue watching, else the best
    var cur by remember(item.key, versions) {
        val inProgress = repo.store.continueList().map { it.first.key }.toSet()
        mutableStateOf(if (versions.size > 1) VersionPick.default(versions, repo.store.sort(verPref, ""), inProgress) ?: item else item)
    }
    val meta = rememberMeta(cur)
    val xtVodInfo by produceState<XtreamParser.VodDetails?>(null, cur.key) {
        if (repo.store.sourceType == "xtream" && !cur.isSeries && cur.kind == "vod") {
            value = withContext(Dispatchers.IO) { repo.xt.vodInfo(cur) }
        }
    }
    val enrichedCur = remember(cur, xtVodInfo) {
        val v = xtVodInfo ?: return@remember cur
        cur.copy(
            desc = cur.desc.ifBlank { v.desc },
            cast = cur.cast.ifBlank { v.cast },
            director = cur.director.ifBlank { v.director },
            genre = cur.genre.ifBlank { v.genre },
            year = cur.year.ifBlank { v.year },
            rating = cur.rating.ifBlank { v.rating },
            length = cur.length.ifBlank { v.length },
            img = cur.img.ifBlank { v.img }
        )
    }
    val shownItem = enrichedCur.withMeta(meta)
    val name = HeroTitle.display(cur.name, meta?.title?.ifEmpty { null }, episode = cur.isEpisode() || cur.isEpisodeLike())
    // Seasons first (saved list = instant chips), then only the season being looked at (saved per season on disk)
    var refs by remember(cur.key) { mutableStateOf(if (cur.isSeries && !cur.id.startsWith("grp:")) repo.seasons.cached(cur).orEmpty() else emptyList()) }
    val loaded = remember(cur.key) { mutableStateMapOf<String, List<Item>>().also { m -> refs.forEach { r -> repo.seasons.cachedEpisodes(cur, r)?.let { m[r.id] = it } } } }
    val seasonBusy = remember(cur.key) { mutableStateMapOf<String, Boolean>() }
    var listLoading by remember(cur.key) { mutableStateOf(cur.isSeries && refs.isEmpty()) }
    var msg by remember(cur.key) { mutableStateOf("") }
    var fav by remember(cur.key) { mutableStateOf(repo.isFav(cur)) }
    var reload by remember { mutableIntStateOf(0) }
    var more by remember { mutableStateOf(false) }
    var simMenu by remember { mutableStateOf<Item?>(null) }
    var detailPick by remember { mutableStateOf(false) }
    var similar2 by remember { mutableStateOf<List<Item>?>(null) }
    var similarBusy by remember { mutableStateOf(false) }
    LaunchedEffect(cur.key) { Keys.focused = cur }
    LaunchedEffect(cur.key, reload) {
        if (!cur.isSeries) return@LaunchedEffect
        msg = ""
        if (refs.isEmpty()) listLoading = true
        val r = runCatching {
            if (cur.id.startsWith("grp:")) {
                // Loose "Show S01E02" entries: all local, one chip per season
                val all = EpisodeOrder.sort(withContext(Dispatchers.IO) { repo.lib.syntheticEpisodes(cur) })
                EpisodeOrder.seasons(all).map { n -> SeasonRef(n, "", "", all.filter { it.season == n }) }
            } else repo.seasons.list(cur, force = reload > 0)
        }
        r.getOrNull()?.let { l -> refs = l; l.forEach { s -> s.eps?.let { loaded[s.id] = it } } }
        if (refs.isEmpty()) msg = r.exceptionOrNull()?.message ?: "No episodes found for this series"
        listLoading = false
    }
    // Episodes of the seasons loaded so far, seasons ascending, episodes 1..N (next-episode logic uses this order too)
    val eps = remember(refs, loaded.toMap()) { EpisodeOrder.sort(refs.flatMap { loaded[it.id].orEmpty() }) }
    val seasons = remember(refs) { refs.map { it.name } }
    // Display names without the show's name ("Koffee With Karan Season 1" -> "Season 1"); raw names stay for requests
    val shows = listOfNotNull(cur.name, item.name, meta?.title?.ifEmpty { null })
    fun seasonName(s: String) = if (s.isEmpty()) "Episodes" else Names.seasonLabel(s, shows)
    var season by remember(cur.key) { mutableStateOf<String?>(null) }
    val cont = remember(tick) { repo.store.continueList().associate { it.first.key to it.second } }
    val target = focusEp?.let { k -> eps.indexOfFirst { it.key == k } } ?: -1
    // Where to open: the episode asked for, else the last one played (the next one if it was finished),
    // else one in Continue watching, else the first episode of the first season
    val lastIdx = remember(eps, tick, cont) {
        ResumeEpisode.index(eps, repo.store.lastEp(cur.key), cont.keys)
    }
    val resumeEp = when {
        target >= 0 -> target
        else -> lastIdx
    }
    val focusKey = focusEp ?: eps.getOrNull(resumeEp)?.key
    // The season chosen, else the last one played (remembered, so it loads first), else the first
    val lastSeason = remember(cur.key, tick) { repo.store.sort("season_${cur.key}", "").ifEmpty { null } }
    val curRef = SeasonPlan.first(refs, season ?: eps.getOrNull(resumeEp)?.season, lastSeason)
    val curSeason = curRef?.name ?: ""
    // Fetch the shown season (one request, or none when saved); other seasons only when their chip is chosen
    LaunchedEffect(cur.key, curRef?.id, reload) {
        val ref = curRef ?: return@LaunchedEffect
        if (cur.id.startsWith("grp:") || (loaded.containsKey(ref.id) && reload == 0)) return@LaunchedEffect
        seasonBusy[ref.id] = true
        runCatching { repo.seasons.episodes(cur, ref, force = reload > 0) }
            .onSuccess { loaded[ref.id] = it; if (it.isEmpty() && refs.size <= 1) msg = "No episodes found for this series" }
            .onFailure { if (it !is kotlinx.coroutines.CancellationException) msg = it.message ?: "Could not load ${seasonName(ref.name)}" }
        seasonBusy.remove(ref.id)
    }
    val seasonLoading = curRef != null && curRef.id !in loaded
    val loading = cur.isSeries && (listLoading || seasonLoading)
    val shown = if (seasons.size > 1) eps.filter { it.season == curSeason } else eps
    // TMDB names / stills / overviews mapped onto the portal's episodes by season + episode number
    val epMeta by produceState(emptyMap<String, EpMeta>(), eps, meta?.tmdbId) {
        val m = meta
        if (m == null || m.type != "tv" || m.tmdbId == 0 || eps.isEmpty()) { value = emptyMap(); return@produceState }
        val bySeason = eps.groupBy { seasonNo(it).coerceAtLeast(1) }
        val out = mutableMapOf<String, EpMeta>()
        for ((sn, list) in bySeason) {
            val sm = Tmdb.season(m.tmdbId, sn)
            list.forEach { e -> sm[episodeNo(e)]?.let { out[e.key] = it } }
            value = out.toMap()
        }
    }
    val (rp, rd) = remember(tick, cur.key) { repo.store.resumeInfo(cur) }
    val canResume = !cur.isSeries && rp > 30_000 && (rd <= 0 || rp < rd * 0.95)

    fun start(list: List<Item>, i: Int) {
        val e = repo.gate(cur.locked)
        if (e != null) { msg = e; return }
        if (cur.isSeries) {
            repo.store.saveParent(cur, eps)
            list.getOrNull(i)?.let { repo.store.saveSort("season_${cur.key}", it.season) }
        }
        if (versions.size > 1) repo.store.saveSort(verPref, cur.key)
        play(list, i)
    }

    val playFr = remember { FocusRequester() }
    val epFr = remember { FocusRequester() }
    val listState = rememberLazyListState()
    LaunchedEffect(cur.key, loading) {
        if (loading) return@LaunchedEffect
        delay(100)
        val i = shown.indexOfFirst { it.key == focusKey }
        if (focusKey != null && i >= 0) {
            // header (+ versions) (+ seasons row) + count line come before the episodes
            listState.scrollToItem(1 + (if (versions.size > 1) 1 else 0) + (if (seasons.size > 1) 1 else 0) + 1 + i)
            delay(80)
            runCatching { epFr.requestFocus() }
        } else if (isTv) runCatching { playFr.requestFocus() }
    }
    val hPad = if (isTv) 48.dp else 16.dp
    val epW = if (isTv) 180.dp else 124.dp

    Box(Modifier.fillMaxSize().background(Pal.Bg).onKeyEvent { e ->
        // Menu on the details page (nothing else used it): more options incl. Fix match
        if (e.type == KeyEventType.KeyUp && e.key == Key.Menu) { more = true; true } else false
    }) {
        BackdropArt.distinct(meta?.backdrop, shownItem.img)?.let { url ->
            Poster(url, name, Modifier.fillMaxWidth().fillMaxHeight(if (isTv) 0.82f else 0.62f), ContentScale.Crop, initialsSize = 1)
        } ?: Box(Modifier.fillMaxWidth().fillMaxHeight(if (isTv) 0.82f else 0.62f).background(
            Brush.verticalGradient(listOf(Color(0xFF0E2238), Pal.Bg))))
        Box(Modifier.fillMaxSize().background(Color(0x4D000000)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.15f to Pal.Bg.copy(alpha = 0.35f), 0.7f to Pal.Bg)))
        val similar = remember(cur.key, cur.cat, repo.lib.version) {
            if (!repo.lib.hasData || cur.cat.isEmpty()) emptyList()
            else repo.lib.everything().asSequence()
                .filter { it.kind == "vod" && !it.isEpisode() && it.key != cur.key && it.cat == cur.cat && repo.inScope(it) }
                .distinctBy { it.key }.take(12).toList()
        }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(horizontal = hPad, vertical = if (isTv) 40.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(if (isTv) 28.dp else 14.dp), verticalAlignment = Alignment.Bottom) {
                    if (!isTv) Poster(shownItem.img, name, Modifier.width(116.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(Radii.poster)))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (isTv) 12.dp else 8.dp)) {
                        Text(name, color = Pal.Text, fontSize = if (isTv) 42.sp else Ts.TITLE.sp, fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.6).sp, maxLines = 3, overflow = TextOverflow.Clip)
                        MetaLine(shownItem, meta)
                        if (shownItem.desc.isNotEmpty()) Text(shownItem.desc, color = Pal.Desc, fontSize = if (isTv) Ts.ROW.sp else Ts.SECONDARY.sp,
                            maxLines = if (isTv) 5 else 8, overflow = TextOverflow.Clip, modifier = Modifier.fillMaxWidth(if (isTv) 0.7f else 1f))
                        meta?.cast?.takeIf { it.isNotEmpty() }?.let { Text("Cast: $it", color = Pal.Dim, fontSize = Ts.SECONDARY.sp, maxLines = 2, overflow = TextOverflow.Clip) }
                        if (msg.isNotEmpty()) Text(msg, color = Pal.Warn, fontSize = Ts.HEAD.sp, maxLines = 4)
                        Spacer(Modifier.height(4.dp))
                        FlowRowCompat {
                            val pm = Modifier.focusRequester(playFr)
                            when {
                                cur.isSeries && eps.isNotEmpty() -> {
                                    val i = if (resumeEp >= 0) resumeEp else 0
                                    PillButton(ResumeEpisode.playLabel(eps, i), { start(eps, i) }, pm, primary = true, onMenu = { more = true }, icon = Ic.Play)
                                    PillButton("Episodes", {
                                        scope.launch {
                                            val header = 1 + (if (versions.size > 1) 1 else 0) + (if (seasons.size > 1) 1 else 0)
                                            runCatching { listState.animateScrollToItem(header) }
                                            delay(80)
                                            runCatching { epFr.requestFocus() }
                                        }
                                    }, onMenu = { more = true })
                                }
                                cur.isSeries && loading -> PillButton("Loading episodes…", {}, pm)
                                cur.isSeries -> PillButton("Retry", { reload++ }, pm)
                                canResume -> {
                                    PillButton(ResumeEpisode.movieLabel(true) + " · ${fmt(rp)}", { start(listOf(cur), 0) }, pm, primary = true, onMenu = { more = true }, icon = Ic.Play)
                                    PillButton("Start Over", { repo.store.removeResume(cur.key); start(listOf(cur), 0) }, icon = Ic.Restart)
                                }
                                else -> PillButton(ResumeEpisode.movieLabel(false), { start(listOf(cur), 0) }, pm, primary = true, onMenu = { more = true }, icon = Ic.Play)
                            }
                            PillButton("Watchlist", { repo.toggleFav(cur); fav = repo.isFav(cur) }, onMenu = { more = true }, icon = if (fav) Ic.Check else Ic.Add)
                        }
                    }
                }
            }
            if (versions.size > 1) item {
                val labels = remember(versions) { VersionPick.labels(versions.map { versionLabel(repo, it) }) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Versions", color = Pal.Text, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 4.dp), modifier = Modifier.focusRestorer()) {
                        itemsIndexed(versions, key = { _, v -> v.key }) { i, v ->
                            val sel = v.key == cur.key
                            val pct = cont[v.key]?.let { p -> repo.store.resumeInfo(v).second.takeIf { it > 0 }?.let { d -> (p * 100 / d).toInt().coerceIn(0, 100) } }
                            // OK / tap: a movie version plays at once (resuming where it was left); a series version opens its seasons
                            PillButton((if (sel) "✓  " else "") + labels[i] + (pct?.let { "  ·  $it%" } ?: ""),
                                { cur = v; repo.store.saveSort(verPref, v.key); if (!v.isSeries) start(listOf(v), 0) },
                                selected = sel, primary = sel, size = Ts.HEAD, onMenu = { more = true })
                        }
                    }
                }
            }
            if (cur.isSeries && listLoading && refs.isEmpty()) item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                    repeat(4) { Box(Modifier.width(96.dp).height(36.dp).clip(RoundedCornerShape(18.dp)).shimmer()) }
                }
            }
            if (seasons.size > 1) item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 6.dp), modifier = Modifier.focusRestorer()) {
                    items(refs, key = { it.id }) { r ->
                        val n = loaded[r.id]?.size
                        val tag = when { seasonBusy[r.id] == true -> "  …"; n != null -> "  $n"; else -> "" }
                        PillButton(seasonName(r.name) + tag, { season = r.name }, selected = r.name == curSeason, size = Ts.ROW)
                    }
                }
            }
            if (cur.isSeries && seasonLoading && !listLoading) {
                items(4) {
                    Row(Modifier.fillMaxWidth().background(Pal.Soft).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Box(Modifier.width(epW).aspectRatio(16f / 9f).clip(RoundedCornerShape(Radii.card)).shimmer())
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.fillMaxWidth(0.6f).height(16.dp).clip(RoundedCornerShape(4.dp)).shimmer())
                            Box(Modifier.fillMaxWidth(0.9f).height(12.dp).clip(RoundedCornerShape(4.dp)).shimmer())
                        }
                    }
                }
            }
            if (shown.isNotEmpty()) item {
                Text(if (seasons.size > 1) "${seasonName(curSeason)} · ${shown.size} episodes" else "${shown.size} episodes",
                    color = Pal.Text, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
            }
            itemsIndexed(shown, key = { i, e -> "$i|${e.key}" }) { _, e ->
                val all = eps.indexOf(e)
                val p = cont[e.key]
                val d = if (p != null) repo.store.resumeInfo(e).second else 0L
                val em = epMeta[e.key]
                val title = em?.name?.takeIf { it.isNotEmpty() }?.let { n -> episodeNo(e).takeIf { it > 0 }?.let { "$it. $n" } ?: n } ?: Names.episodeLabel(e.name, shows, episodeNo(e))
                Row(
                    Modifier.fillMaxWidth().then(if (e.key == focusKey) Modifier.focusRequester(epFr) else Modifier)
                        .focusCard({ start(eps, all) }, scale = 1.02f).background(Pal.Soft).padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.width(epW).aspectRatio(16f / 9f).clip(RoundedCornerShape(Radii.card))) {
                        Poster(em?.still?.ifEmpty { null } ?: e.img.ifEmpty { shownItem.img }, title, Modifier.fillMaxSize(), initialsSize = 18)
                        Box(Modifier.fillMaxSize().background(Color(0x33000000)))
                        androidx.compose.material3.Icon(Ic.Play, null, tint = Color.White, modifier = Modifier.size(26.dp).align(Alignment.Center))
                        if (p != null && d > 0) {
                            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x88FFFFFF)))
                            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth((p.toFloat() / d).coerceIn(0f, 1f)).height(3.dp).background(Pal.Accent))
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(title, color = Pal.Text, fontSize = Ts.ROW.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Clip)
                        val sub = listOfNotNull(e.length.ifEmpty { null }, em?.airDate?.ifEmpty { null }).joinToString("  ·  ")
                        if (sub.isNotEmpty()) Text(sub, color = Pal.Dim, fontSize = Ts.CAPTION.sp)
                        val ov = em?.overview?.ifEmpty { null } ?: e.desc.takeIf { it.isNotEmpty() && it != cur.desc }
                        if (ov != null) Text(ov, color = Pal.Dim, fontSize = Ts.SECONDARY.sp, maxLines = 2, overflow = TextOverflow.Clip)
                    }
                }
            }
        if (similar.isNotEmpty()) item {
            Text("More like this", color = Pal.Text, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
        }
        if (similar.isNotEmpty()) item {
            val posterW = posterWidth(isTv)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(if (isTv) 14.dp else 10.dp), contentPadding = PaddingValues(vertical = 8.dp), modifier = Modifier.focusRestorer()) {
                itemsIndexed(similar, key = { _, it -> it.key }) { _, it ->
                    PosterCard(it, posterW, null, Modifier, { go(Screen.Detail(it, Screen.Detail(item, Screen.Home))) }, { simMenu = it }, fav = repo.isFav(it))
                }
            }
        }
        }
        simMenu?.let { m -> TitleMenu(repo, m, 0, { go(Screen.Detail(it, Screen.Detail(item, Screen.Home))) }, null) { simMenu = null } }
        if (more) {
            ChoiceDialog(name, focusKey = "more", opts = buildList {
                add(AppChrome.GO_HOME to { more = false; AppChrome.goHome() })
                if (Tmdb.enabled) add("Look Up Details Again" to { more = false; scope.launch { Tmdb.clearFor(cur) } })
                if (cur.kind == "vod" && !cur.isEpisode()) {
                    add((if (repo.isFav(cur)) WatchLists.REMOVE else WatchLists.ADD) to { repo.toggleFav(cur); fav = repo.isFav(cur); more = false })
                    add(WatchLists.OTHER to { more = false; detailPick = true })
                }
                add(repo.guideLabel(cur) to {
                    more = false; repo.toggleAdult(cur); AppChrome.goHome() })
                if (repo.showAdult && Gemini.enabled && cur.kind == "vod") add((if (similarBusy) "Finding similar…" else "Find similar with AI") to {
                    more = false; similarBusy = true
                    scope.launch {
                        val o = Ai.ask(repo, "Titles similar to \"${cur.name}\"")
                        similar2 = (o as? AiOutcome.Suggest)?.items?.filter { it.key != cur.key }.orEmpty()
                        similarBusy = false
                    }
                })
                if (canResume) add("Remove from Continue Watching" to { repo.store.removeResume(cur.key); more = false })
            }) { more = false }
        }
        if (detailPick) WatchlistPicker(repo, cur) { detailPick = false; fav = repo.isFav(cur) }
        similar2?.let { list ->
            @Suppress("UNUSED_VARIABLE") val ver = repo.adultVer
            if (list.isEmpty()) ChoiceDialog("No similar titles found in your library", listOf("OK" to { similar2 = null }), focusKey = "sim-none") { similar2 = null }
            else ChoiceDialog("Similar titles. Pick one to add to Private mode", list.take(12).map { t ->
                ((if (repo.isPrivateTitle(t)) "✓  " else "＋  ") + t.name) to { if (!repo.isPrivateTitle(t)) repo.toggleAdult(t); similar2 = list }
            } + listOf("Done" to { similar2 = null }), focusKey = "sim-list") { similar2 = null }
        }
    }
}

/** Simple wrapping row for buttons. */
@Composable
private fun FlowRowCompat(content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content) { measurables, constraints ->
        val gap = 10.dp.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(loose) }
        var x = 0; var y = 0; var rowH = 0
        val pos = placeables.map { p ->
            if (x > 0 && x + p.width > constraints.maxWidth) { x = 0; y += rowH + gap; rowH = 0 }
            val at = x to y
            x += p.width + gap
            rowH = maxOf(rowH, p.height)
            at
        }
        layout(constraints.maxWidth, y + rowH) { placeables.forEachIndexed { i, p -> p.place(pos[i].first, pos[i].second) } }
    }
}

/** "See all": every title in one category as a poster grid, loading more pages as you scroll. */
@Composable
fun GridScreen(repo: Repo, cat: Cat, open: (Item) -> Unit, play: (List<Item>, Int) -> Unit) {
    val isTv = rememberIsTv()
    val scope = rememberCoroutineScope()
    // The category's saved titles; its next page is fetched (gently, queued) when the grid's end comes into view
    val lib = repo.lib
    val items = remember(cat.id, lib.version) { lib.inCat(cat.id) }
    val more = remember(cat.id, lib.version) { lib.catHasMore(cat.id) }
    val busy = lib.loading
    var msg by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf<Item?>(null) }
    var sort by remember { mutableStateOf(repo.store.sort("grid", Sorts.ADDED)) }
    var sortMenu by remember { mutableStateOf(false) }
    var refreshMsg by remember(cat.id) { mutableStateOf("") }
    val screenKey = "grid:${cat.id}"
    // Same title in several qualities shows once (best version first); sorted on what is loaded so far
    // Stable: titles already on screen keep their place when a page arrives (no jump back / repeats, see Paging)
    val order = remember(cat.id, sort) { arrayOf(emptyList<String>()) }
    val allCards = remember(items, sort, Tmdb.version, PrivateSeen.ver) {
        Paging.stable(order[0], repo.lib.sort(repo.lib.cards(items.filter { !PrivateSeen.seen(repo.store, it) }), sort)) { it.best.key }.also { c -> order[0] = c.map { it.best.key } }
    }
    var filter by remember(cat.id) { mutableStateOf(TitleFilter()) }
    var filterOpen by remember { mutableStateOf(false) }
    val cards = remember(allCards, filter) { if (!filter.active) allCards else allCards.filter { TitleFilters.keep(repo.lib, it, filter) } }
    val vcount = remember(cards) { cards.associate { it.best.key to it.items.size } }
    val shownItems = remember(cards) { cards.map { it.best } }

    fun next() { if (more && !busy) lib.moreInCat(cat.id) }
    LaunchedEffect(cat.id) { if (items.isEmpty()) next() }
    // Paging: once per list size, when the last few posters come into view
    var askedAt by remember(cat.id) { mutableIntStateOf(-1) }

    val posterW = posterWidth(isTv)
    val hPad = if (isTv) 48.dp else 14.dp
    val state = remember(cat.id) { repo.gridStates.getOrPut(screenKey) { LazyGridState() } }
    val wrap = remember(cat.id) { GridFocus() }
    LaunchedEffect(state, shownItems.size, more, busy) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            // grid index 0 is the header
            if (Paging.shouldLoad(last - 1, shownItems.size, more, busy, askedAt)) { askedAt = shownItems.size; next() }
        }
    }
    val firstFr = remember { FocusRequester() }
    val gridFrs = remember(screenKey) { mutableMapOf<String, FocusRequester>() }
    fun gridFr(k: String) = gridFrs.getOrPut(k) { FocusRequester() }
    LaunchedEffect(items.isNotEmpty()) { if (isTv && items.isNotEmpty() && repo.lastFocus[screenKey] == null) { delay(100); runCatching { firstFr.requestFocus() } } }
    LaunchedEffect(ListFocus.pending, shownItems.map { it.key }) {
        val p = ListFocus.pending ?: return@LaunchedEffect
        if (!ListFocus.shouldRequest(screenKey, p, shownItems.map { it.key })) return@LaunchedEffect
        delay(16)
        runCatching { gridFrs[p.second]?.requestFocus() }
        ListFocus.pending = null
    }

    val backScope = rememberCoroutineScope()
    androidx.activity.compose.BackHandler(enabled = !Popups.any && state.firstVisibleItemIndex > 0) {
        backScope.launch { runCatching { state.animateScrollToItem(0) } }
        if (isTv) runCatching { firstFr.requestFocus() }
    }
    Box(Modifier.fillMaxSize().background(Pal.Bg)) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(posterW),
            state = state,
            contentPadding = PaddingValues(horizontal = hPad, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(if (isTv) 16.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (isTv) 18.dp else 12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Text(GroupTitle.display(cat.title), color = Pal.Text, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold)
                    Text(if (more) "${items.size}+ titles" else "${items.size} titles", color = Pal.Dim, fontSize = Ts.SECONDARY.sp)
                    if (more) {
                        androidx.compose.material3.TextButton(onClick = { next() }, enabled = !busy) {
                            Text(if (busy) "Loading…" else "Load more", color = Pal.Accent)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        PillButton("Sort: " + Sorts.label(sort), { sortMenu = true }, size = Ts.HEAD)
                        PillButton("Filter" + (if (filter.active) ": " + filter.label() else ""), { filterOpen = true }, size = Ts.HEAD)
                        PillButton("Swipe", { Swipe.deck = SwipeDeck(cat.title, cards.map { it.best }); AppChrome.navigate?.invoke(Screen.Swipe(cat.title, Screen.Home)) }, size = Ts.HEAD)
                        // 1.97: Refresh re-reads this category's newest page (once per 10 min, paced like all paging)
                        PillButton("Refresh", { refreshMsg = lib.refreshCat(cat.id) }, size = Ts.HEAD)
                    }
                    val rNote = if (refreshMsg.startsWith("Checking") && !busy && lib.note.isNotEmpty()) lib.note else refreshMsg
                    if (rNote.isNotEmpty()) Text(rNote, color = Pal.Dim, fontSize = Ts.SECONDARY.sp, maxLines = 2)
                    if (msg.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(msg, color = Pal.Warn, fontSize = Ts.SECONDARY.sp, maxLines = 2, modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(8.dp))
                        PillButton("Retry", { next() }, size = Ts.SECONDARY)
                    }
                }
            }
            gridItemsIndexed(shownItems, key = { _, it -> it.key }) { i, it ->
                val k = it.key
                val fr = gridFr(k)
                RestoreFocus(repo, screenKey, k, fr)
                PosterCard(it, posterW, null, Modifier.then(if (i == 0) Modifier.focusRequester(firstFr) else Modifier).focusRequester(fr)
                    .then(if (isTv) Modifier.gridWrap(i, shownItems.size, state, wrap) else Modifier),
                    { if (it.isEpisode()) play(listOf(it), 0) else open(it) }, { menu = it }, fav = repo.isFav(it), versions = vcount[it.key] ?: 0) { repo.focusItem(screenKey, k); Keys.focused = it }
            }
            if (busy && more) items(if (items.isEmpty()) 12 else 6) { _ ->
                Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(Radii.poster)).shimmer())
            }
        }
        menu?.let { m -> TitleMenu(repo, m, vcount[m.key] ?: 0, open, { play(listOf(it), 0) }, shownItems.map { it.key }, screenKey, { menu = null; filterOpen = true }, filter.label()) { menu = null } }
        if (filterOpen) FilterDialog(allCards, repo.lib, filter, { filter = it }) { filterOpen = false }
        if (sortMenu) SortDialog(sort, { sort = it; repo.store.saveSort("grid", it); sortMenu = false }) { sortMenu = false }
    }
}

/**
 * Movie / series menu: only valid options, Close last (ChoiceDialog). Play / Episodes, My List, Like / Dislike,
 * Mark watched, Versions (when there are several), Hide this title.
 */
@Composable
fun TitleMenu(repo: Repo, m: Item, versions: Int, open: (Item) -> Unit, play: ((Item) -> Unit)?,
              listKeys: List<String> = emptyList(), stayKey: String = "", onFilter: (() -> Unit)? = null, filterLabel: String = "", onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var pick by remember(m.key) { mutableStateOf(false) }
    if (pick) { WatchlistPicker(repo, m, onClose); return }
    ChoiceDialog(Names.title(m.name), buildList {
        when {
            m.isSeries -> add("Episodes" to { onClose(); open(m) })
            play != null -> add("Play" to { onClose(); play(m) })
        }
        addAll(watchlistOptions(repo, m, ctx, onClose) { pick = true })
        if (m.kind == "vod" && !m.isEpisode()) {
            AiFeedback.menuItems(Ai.voteOf(m)).forEach { (label, vote) ->
                add(label to { Ai.toggleVote(repo, m, vote); onClose() })
            }
        }
        if (!m.isSeries) add((if (repo.isWatched(m)) "Mark as Unwatched" else "Mark as Watched") to { repo.setWatched(m, !repo.isWatched(m)); onClose() })
        if (versions > 1) add("Versions: $versions" to { onClose(); open(m) })
        if (onFilter != null) add("Filter by…" + (if (filterLabel.isNotEmpty()) "  ($filterLabel)" else "") to { onClose(); onFilter() })
        if (m.kind == "vod" && !m.isEpisode()) add(repo.guideLabel(m) to { repo.toggleAdult(m); onClose() })
    }, focusKey = "title" + m.key, onClose = onClose)
}

@Composable
fun SortDialog(cur: String, pick: (String) -> Unit, onClose: () -> Unit) {
    ChoiceDialog("Sort by", Sorts.all.map { s -> ((if (s == cur) "✓  " else "") + Sorts.label(s)) to { pick(s) } } +
        listOf("(Titles without that information are listed last)" to onClose), focusKey = "sort", onClose = onClose)
}

/** See all for a language / genre row: every loaded title, versions merged, with a sort choice. */
@Composable
fun PoolScreen(repo: Repo, tab: String, lang: String, genre: String, title: String, sort0: String, open: (Item) -> Unit) {
    val isTv = rememberIsTv()
    val lib = repo.lib
    var sort by remember { mutableStateOf(repo.store.sort("pool:$title", sort0)) }
    var sortMenu by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<Item?>(null) }
    val order = remember(lang, genre, sort) { arrayOf(emptyList<String>()) }
    val allCards by produceState(emptyList<Group>(), lang, genre, sort, lib.version, Tmdb.version, PrivateSeen.ver) {
        value = withContext(Dispatchers.Default) {
            val g = lib.cards(lib.pool(tab, if (lang == "*") null else setOf(lang))).filter { !PrivateSeen.seen(repo.store, it.best) }
            // Stable order: new titles are appended, what is on screen stays put (see Paging)
            Paging.stable(order[0], lib.sort(if (genre.isEmpty() || genre.startsWith("saved:")) g else g.filter { lib.matchesGenre(it, genre) }, sort)) { it.key }
                .also { c -> order[0] = c.map { it.key } }
        }
    }
    var filter by remember(lang, genre) { mutableStateOf(if (genre.startsWith("saved:")) SavedCatalogs.find(repo.store, genre.removePrefix("saved:"))?.filter ?: TitleFilter() else TitleFilter()) }
    var filterOpen by remember { mutableStateOf(false) }
    val cards = remember(allCards, filter) { if (!filter.active) allCards else allCards.filter { TitleFilters.keep(lib, it, filter) } }
    var askedAt by remember(lang, genre) { mutableIntStateOf(-1) }
    val screenKey = "pool:$tab:$title"
    val posterW = posterWidth(isTv)
    val hPad = if (isTv) 48.dp else 14.dp
    val state = remember(screenKey) { repo.gridStates.getOrPut(screenKey) { LazyGridState() } }
    val wrap = remember(screenKey) { GridFocus() }
    val poolFrs = remember(screenKey) { mutableMapOf<String, FocusRequester>() }
    fun poolFr(k: String) = poolFrs.getOrPut(k) { FocusRequester() }
    LaunchedEffect(ListFocus.pending, cards.map { it.key }) {
        val p = ListFocus.pending ?: return@LaunchedEffect
        if (!ListFocus.shouldRequest(screenKey, p, cards.map { it.key })) return@LaunchedEffect
        delay(16)
        runCatching { poolFrs[p.second]?.requestFocus() }
        ListFocus.pending = null
    }
    LaunchedEffect(state, cards.size, lib.loading) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            if (Paging.shouldLoad(last - 1, cards.size, !lib.complete, lib.loading, askedAt)) { askedAt = cards.size; lib.more(tab, if (lang == "*") emptySet() else setOf(lang)) }
        }
    }
    val firstFr = remember { FocusRequester() }
    LaunchedEffect(cards.isNotEmpty()) { if (isTv && cards.isNotEmpty() && repo.lastFocus[screenKey] == null) { delay(100); runCatching { firstFr.requestFocus() } } }
    val backScope = rememberCoroutineScope()
    androidx.activity.compose.BackHandler(enabled = !Popups.any && state.firstVisibleItemIndex > 0) {
        backScope.launch { runCatching { state.animateScrollToItem(0) } }
        if (isTv) runCatching { firstFr.requestFocus() }
    }
    Box(Modifier.fillMaxSize().background(Pal.Bg)) {
        LazyVerticalGrid(columns = GridCells.Adaptive(posterW), state = state,
            contentPadding = PaddingValues(horizontal = hPad, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(if (isTv) 16.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (isTv) 18.dp else 12.dp), modifier = Modifier.fillMaxSize()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, color = Pal.Text, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold)
                    Text("${cards.size} titles" + (if (lib.loading) " · loading more…" else ""), color = Pal.Dim, fontSize = Ts.SECONDARY.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton("Sort: " + Sorts.label(sort), { sortMenu = true }, Modifier.focusRequester(firstFr), size = Ts.HEAD)
                        PillButton("Filter" + (if (filter.active) ": " + filter.label() else ""), { filterOpen = true }, size = Ts.HEAD)
                        PillButton("Swipe", { Swipe.deck = SwipeDeck(title, cards.map { it.best }); AppChrome.navigate?.invoke(Screen.Swipe(title, Screen.Home)) }, size = Ts.HEAD)
                    }
                }
            }
            gridItemsIndexed(cards, key = { _, g -> g.key }) { i, g ->
                val it = g.best
                val k = g.key
                val fr = poolFr(k)
                RestoreFocus(repo, screenKey, k, fr)
                PosterCard(it, posterW, null, Modifier.focusRequester(fr).then(if (isTv) Modifier.gridWrap(i, cards.size, state, wrap) else Modifier),
                    { open(it) }, { menu = it }, fav = repo.isFav(it), versions = g.items.size) { repo.focusItem(screenKey, k); Keys.focused = it }
            }
        }
        menu?.let { m -> TitleMenu(repo, m, cards.firstOrNull { it.best.key == m.key }?.items?.size ?: 0, open, null, cards.map { it.best.key }, screenKey, { menu = null; filterOpen = true }, filter.label()) { menu = null } }
        if (filterOpen) FilterDialog(allCards, lib, filter, { filter = it }, onSave = { f ->
            val noun = if (tab == "series") "shows" else "movies"
            val name = (if (lang == "*") "All $noun" else "$lang $noun") + " · " + f.label()
            SavedCatalogs.add(repo.store, SavedCatalog("c" + System.currentTimeMillis().toString(36), name, tab, lang, f, sort))
            Notice.show("Saved as \"$name\". It is a row in $noun now.")
        }) { filterOpen = false }
        if (sortMenu) SortDialog(sort, { sort = it; repo.store.saveSort("pool:$title", it); sortMenu = false; if (it != Sorts.ADDED) lib.more(tab, if (lang == "*") emptySet() else setOf(lang)) }) { sortMenu = false }
    }
}

/** Languages checklist for a tab, with category counts. Nothing ticked = no language filter (old category rows). */
@Composable
fun LanguagesScreen(repo: Repo, tab: String, onBack: () -> Unit) {
    val isTv = rememberIsTv()
    val lib = repo.lib
    val liveTab = tab == "live"
    val langs by produceState(
        if (liveTab) LiveModes.languages(repo.channels, repo.liveIndex.info) else lib.languages(tab),
        repo.vodCats.size, lib.version, repo.channels, repo.liveIndex.info
    ) { value = withContext(Dispatchers.Default) {
        if (liveTab) LiveModes.languages(repo.channels, repo.liveIndex.info) else lib.languages(tab)
    } }
    val unit = if (liveTab) "channel" else lib.countUnit
    var sel by remember { mutableStateOf((if (liveTab) repo.liveLangs else lib.selected(tab)) ?: emptySet()) }
    val firstFr = remember { FocusRequester() }
    var langFilter by remember { mutableIntStateOf(TickFilter.ALL) }
    var langKeep by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(Unit) { delay(120); runCatching { firstFr.requestFocus() } }
    fun save(v: Set<String>) {
        sel = v
        if (liveTab) repo.chooseLiveLangs(v.ifEmpty { null })
        else {
            repo.store.saveLangs(tab, v.ifEmpty { null })
            if (v.isNotEmpty()) lib.ensure(tab, v)    // only the newly picked languages are fetched
        }
    }
    val hPad = if (isTv) 48.dp else 16.dp
    val tabTitle = when (tab) { "series" -> "Series"; "live" -> "Live TV"; else -> "Movies" }
    val blurb = if (liveTab)
        "Tick the languages to show on Live TV. The language comes from the category and channel names. " +
            "Channels with no recognisable language are listed under \"Other\". Untick everything to show every language. " +
            "Your choices are saved on this device and with Google sync."
    else
        "Tick the languages to show. The language comes from the category and title names (e.g. \"HINDI 4K\", \"|EN|\", \"[Tamil]\"); " +
            "Dub / CAM / 4K are treated as versions, not languages; a dubbed title counts as the language it is dubbed in. " +
            "Titles with no recognisable language are listed under \"Other\". Untick everything to go back to plain category rows. " +
            "Other languages stay reachable through Search."
    Box(Modifier.fillMaxSize().background(Pal.Bg)) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = hPad, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Languages · $tabTitle", color = Pal.Text, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold)
                    Text(blurb, color = Pal.Dim, fontSize = Ts.SECONDARY.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton("Done", onBack, Modifier.focusRequester(firstFr), primary = true, size = Ts.HEAD)
                        PillButton("Select all", { save(langs.map { it.first }.toSet()) }, size = Ts.HEAD)
                        PillButton("Select none", { save(emptySet()) }, size = Ts.HEAD)
                    }
                    FilterChips(langFilter, { w -> langFilter = w; langKeep = TickFilter.keep(w, langs.map { it.first }) { it in sel } }, hiddenLabel = "Not selected")
                }
            }
            items(langs.filter { langKeep == null || it.first in langKeep!! }, key = { it.first }) { (l, n) ->
                val on = l in sel
                Row(Modifier.fillMaxWidth().focusCard({ save(if (on) sel - l else sel + l) }, scale = 1.02f)
                    .background(if (on) Pal.Primary.copy(alpha = 0.22f) else Pal.Soft).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(if (on) "☑" else "☐", color = Pal.Text, fontSize = Ts.TITLE.sp)
                    Spacer(Modifier.width(12.dp))
                    Text(l, color = Pal.Text, fontSize = Ts.ROW.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f))
                    Text("%,d ".format(n) + when {
                        unit == "title" -> if (n == 1) "title" else "titles"
                        unit == "channel" -> if (n == 1) "channel" else "channels"
                        else -> if (n == 1) "category" else "categories"
                    }, color = Pal.Dim, fontSize = Ts.SECONDARY.sp)
                }
            }
        }
    }
}

/** Catalog Selector: languages, then Movies / Series / Live categories, then the shown list. */
@Composable
fun CategoriesScreen(repo: Repo, go: (Screen) -> Unit) = CatalogSelectorScreen(repo, go)
