@file:OptIn(ExperimentalFoundationApi::class)

package tv.tvstreamer

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.focusable

/**
 * Live TV for TV screens (2.0): a slim category rail that collapses once a category is picked, a lean channel list of
 * the picked category only, and a preview pane with what is on now and next. Only the picked category is ever laid
 * out, so opening is instant whatever the size of the portal list. Phones keep the classic [Live] screen.
 */
@Composable
fun LiveBrowse(repo: Repo, play: (List<Item>, Int) -> Unit, go: (Screen) -> Unit, onSearch: () -> Unit) {
    val loadStatus = rememberLoadStatus(repo)
    // Phones use the same screen in a compact form: category chips on top, language tabs, one full-width channel list
    val compact = AppUi.phoneNav || !rememberIsTv()
    DisposableEffect(Unit) { repo.liveOpen = true; repo.liveIndex.ensure(repo.rawChannels, repo.liveCats); onDispose { repo.liveOpen = false } }
    LaunchedEffect(repo.rawChannels, repo.liveCats) { repo.liveIndex.ensure(repo.rawChannels, repo.liveCats) }
    // The normal list is always Only active; All and Only hidden exist only inside channel selector mode
    val view = if (repo.selectorMode) repo.selectorView else "active"
    val book = remember(repo.rawChannels, repo.liveCats, repo.liveOrder, repo.hidden, repo.showAdult, repo.liveLangs,
        repo.liveIndex.info, repo.folders, repo.adultVer, view, repo.liveCountries, repo.liveTypeOrder) {
        val cm = if (repo.liveCountries.isEmpty()) emptyMap() else repo.countryMap()
        val byCountry = if (cm.isEmpty()) repo.rawChannels else repo.rawChannels.filter { Countries.ok(cm[it.key].orEmpty(), repo.liveCountries) }
        val src = if (view == "hidden") byCountry.filter { "ch:${it.key}" in repo.hidden } else byCountry
        LiveBook.build(src, repo.liveCats, repo.liveOrder, if (view == "active") repo.hidden else emptySet(), repo.showAdult, repo.liveLangs,
            repo.liveIndex.info, repo.folders, repo.liveTypeOrder, showHiddenTypes = view != "active")
    }
    var sel by remember { mutableStateOf(repo.store.cacheRead("live_last_cat.txt")?.trim()?.takeIf { it.isNotEmpty() }) }
    val entry = book.find(sel) ?: LiveBook.start(book, sel)
    val base = remember(entry?.id, book) { entry?.let { book.channelsOf(it.id) }.orEmpty() }
    // Each category is split into tabs by language, in every mode (switch with Rewind / Fast forward)
    val chInfo = repo.liveIndex.info
    fun langOf(c: Item) = chInfo[c.key]?.lang?.takeIf { it.isNotBlank() } ?: "Other"
    val langTabs = remember(base, chInfo) {
        base.groupingBy { langOf(it) }.eachCount().entries.sortedByDescending { it.value }.map { it.key to it.value }
    }
    var tab by remember(entry?.id) { mutableStateOf("All") }
    val tabNow = if (tab == "All" || langTabs.any { it.first == tab }) tab else "All"
    val chans = remember(base, tabNow, chInfo) { if (tabNow == "All" || langTabs.isEmpty()) base else base.filter { langOf(it) == tabNow } }
    var railHasFocus by remember { mutableStateOf(false) }
    var railFocusId by remember { mutableStateOf("") }
    var details by remember { mutableStateOf<Item?>(null) }
    val selPillFr = remember { FocusRequester() }
    val navFr = remember { FocusRequester() }
    var sound by remember { mutableStateOf(repo.store.previewSound) }
    fun toggleSound() { sound = !sound; repo.store.previewSound = sound }
    // Category menu (Menu key or hold OK on a category): hide / show, reorder
    var catMenu by remember { mutableStateOf<LiveBook.Entry?>(null) }
    var reorder by remember { mutableStateOf<String?>(null) }
    val railReqs = remember { mutableMapOf<String, FocusRequester>() }
    var orderBefore by remember { mutableStateOf<List<String>?>(null) }
    fun moveType(step: Int) {
        val id = reorder ?: return
        val names = book.entries.filter { it.kind == LiveBook.Kind.CATEGORY }.map { it.title }
        val me = book.entries.firstOrNull { it.id == id }?.title ?: return
        val i = names.indexOf(me); val j = i + step
        if (i < 0 || j !in names.indices) return
        val n = names.toMutableList(); n[i] = n[j]; n[j] = me
        repo.saveLiveTypeOrder(n)
    }
    BackHandler(enabled = reorder != null) { orderBefore?.let { repo.saveLiveTypeOrder(it) }; reorder = null }
    var top by remember { mutableStateOf(false) }
    var listHasFocus by remember { mutableStateOf(false) }
    val targetFr = remember { FocusRequester() }
    val railSelFr = remember { FocusRequester() }
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf<Item?>(null) }
    var menu by remember { mutableStateOf<Item?>(null) }
    var focusKey by remember { mutableStateOf<String?>(null) }
    var lastIdx by remember { mutableIntStateOf(0) }
    var jump by remember { mutableStateOf("") }

    /** The row focus goes to: the remembered channel, else the one at the same position, else the first. */
    fun targetOf(): String? = chans.firstOrNull { it.key == focusKey }?.key ?: chans.getOrNull(lastIdx.coerceIn(0, (chans.size - 1).coerceAtLeast(0)))?.key
    val targetKey = targetOf()

    suspend fun focusTarget() {
        if (compact) return   // touch: no cursor to place
        val want = targetOf()
        val i = chans.indexOfFirst { it.key == want }
        if (i < 0) return
        if (i < state.firstVisibleItemIndex || i > state.firstVisibleItemIndex + state.layoutInfo.visibleItemsInfo.size - 1) state.scrollToItem((i - 2).coerceAtLeast(0))
        delay(50)
        runCatching { targetFr.requestFocus() }
    }

    // A category opens on the channel being watched (when it is in it), else the first channel
    LaunchedEffect(entry?.id) {
        focused = null
        val playing = chans.firstOrNull { it.key == repo.nowPlaying }
        focusKey = (playing ?: chans.firstOrNull())?.key
        lastIdx = chans.indexOfFirst { it.key == focusKey }.coerceAtLeast(0)
        if (chans.isNotEmpty()) { delay(60); focusTarget() }
    }

    // Switching language keeps the cursor: the same channel when it is in the new tab, else the nearest position
    var tabSeen by remember { mutableStateOf(entry?.id to tabNow) }
    LaunchedEffect(tabNow, entry?.id) {
        val (e0, t0) = tabSeen
        tabSeen = entry?.id to tabNow
        if (e0 != entry?.id || t0 == tabNow || chans.isEmpty()) return@LaunchedEffect
        val same = chans.indexOfFirst { it.key == focusKey }
        lastIdx = if (same >= 0) same else lastIdx.coerceIn(0, chans.lastIndex)
        focusKey = chans[lastIdx].key
        focused = null
        delay(60); focusTarget()
    }

    // Back: list to the top (first channel), then the top menu (App-level), then "Exit?"
    BackHandler(enabled = !compact && !top && !railHasFocus && reorder == null && catMenu == null && menu == null && state.firstVisibleItemIndex > 0) {
        scope.launch {
            runCatching { state.animateScrollToItem(0) }
            focusKey = chans.firstOrNull()?.key; lastIdx = 0
            delay(60); focusTarget()
        }
    }
    MainBackSync(
        isTv = !compact, railFocused = false, topMenuFocused = top, listState = state, closeRail = {},
        focusTop = { scope.launch { runCatching { state.animateScrollToItem(0) }; delay(40); runCatching { navFr.requestFocus() } } }
    )

    // Closing a menu puts focus back where it was: the channel row, or the category the menu was opened on
    var prevMenu by remember { mutableStateOf<Item?>(null) }
    LaunchedEffect(menu) {
        if (menu == null && prevMenu != null) { delay(60); focusTarget() }
        prevMenu = menu
    }
    var prevCat by remember { mutableStateOf<LiveBook.Entry?>(null) }
    LaunchedEffect(catMenu) {
        val was = prevCat
        if (catMenu == null && was != null) { delay(60); runCatching { railReqs[was.id]?.requestFocus() } }
        prevCat = catMenu
    }

    // The focused row left the list (removed from favourites, hidden) and nothing else holds focus: take it back
    LaunchedEffect(chans.size, menu) {
        if (menu == null && chans.isNotEmpty() && !listHasFocus && !railHasFocus && !top) { delay(80); if (!listHasFocus && !railHasFocus && !top) focusTarget() }
    }

    // Guide data only for the channel the cursor rests on (shown on the right); nothing plays until it is clicked
    LaunchedEffect(focused?.key) {
        val id = focused?.id?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        delay(150)
        repo.epg.want(listOf(id))
    }

    // Typing a channel number jumps to it
    LaunchedEffect(jump) {
        if (jump.isEmpty()) return@LaunchedEffect
        delay(1200)
        val n = jump.toIntOrNull(); jump = ""
        if (n == null) return@LaunchedEffect
        val hit = chans.firstOrNull { it.num == n } ?: chans.firstOrNull { it.num > 0 && it.num.toString().startsWith(n.toString()) }
        if (hit != null) { focusKey = hit.key; lastIdx = chans.indexOf(hit); delay(30); focusTarget() }
    }

    fun pick(e: LiveBook.Entry) {
        val same = e.id == entry?.id
        sel = e.id
        repo.store.cacheWrite("live_last_cat.txt", e.id)
        railHasFocus = false
        if (same) scope.launch { focusTarget() }
    }

    fun playAt(ch: Item) {
        val i = chans.indexOfFirst { it.key == ch.key }.takeIf { it >= 0 } ?: return
        val err = repo.gate(ch.locked)
        if (err != null) { repo.status = err; return }
        focusKey = ch.key; lastIdx = i
        repo.liveSpans = LiveOverlay.spans(listOf((entry?.title ?: "") to chans.size))
        repo.liveSpanKeys = LiveOverlay.keysOf(chans)
        play(chans, i)
    }

    // One OK plays, a quick second OK hides or shows the channel (both modes) and moves to the next one
    var pendingPlay by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var lastOk by remember { mutableStateOf(0L to "") }
    fun toggleHere(ch: Item) {
        val i = chans.indexOfFirst { it.key == ch.key }
        val nb = chans.getOrNull(i + 1) ?: chans.getOrNull(i - 1)
        // After the channel leaves the list the next one sits at the same index (or the previous one, at the end)
        // The preview and the mini player switch to the next channel at once, not after the focus catches up
        if (nb != null) { focusKey = nb.key; lastIdx = if (i + 1 < chans.size) i else i - 1; focused = nb }
        // Hiding the channel that is playing switches playback to the next one
        if (nb != null && repo.chOn(ch) && repo.nowPlaying == ch.key) playAt(nb)
        repo.toggleCh(ch)
        // Retry until the list has updated and the next channel really holds the cursor
        scope.launch { repeat(6) { delay(90); if (listHasFocus && focused?.key == focusKey) return@launch; focusTarget() } }
    }
    fun selectorOk(ch: Item) {
        val now = System.currentTimeMillis()
        if (lastOk.second == ch.key && now - lastOk.first < 280) { pendingPlay?.cancel(); lastOk = 0L to ""; toggleHere(ch) }
        else { lastOk = now to ch.key; pendingPlay?.cancel(); pendingPlay = scope.launch { delay(280); playAt(ch) } }
    }

    // Autorun Selector: steps through the (active-view) list on its own, giving each channel a
    // few seconds in the preview to prove it starts. One that doesn't is hidden - same as a manual
    // hide, so the next channel slides into the same spot - and the scan carries on; what is left
    // once it reaches the end is only the channels that actually loaded.
    LaunchedEffect(repo.autorunSelector) {
        if (!repo.autorunSelector || compact) return@LaunchedEffect
        var i = chans.indexOfFirst { it.key == focusKey }.coerceAtLeast(0)
        while (repo.autorunSelector) {
            val ch = chans.getOrNull(i)
            if (ch == null) { repo.autorunSelector = false; break }
            if (focusKey != ch.key) { focusKey = ch.key; focused = ch; lastIdx = i; focusTarget() }
            LivePreviewHub.resultKey = null
            val ok = kotlinx.coroutines.withTimeoutOrNull(6_000) {
                while (LivePreviewHub.resultKey != ch.key) delay(150)
                LivePreviewHub.resultOk
            }
            if (!repo.autorunSelector) break
            if (ok == false) repo.toggleCh(ch) else i++
        }
    }

    // Back from the list opens the categories; from there Back behaves as on the other tabs (top bar, then exit)

    // No width animation: re-measuring the category list on every frame is what made the rail feel slow
    val railW = if (railHasFocus) 190.dp else 52.dp

    val body: @Composable ColumnScope.() -> Unit = {
                Label(if (entry == null) "Live TV" else "${entry.title}  ·  ${entry.count} channels", Ts.HEAD, Pal.Text, maxLines = 1)
                // Channel selector: the exit button and the view choice, only while the mode is on (entered from the menu)
                if (repo.selectorMode) Spacer(Modifier.height(4.dp))
                if (repo.selectorMode) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (e.key) {
                            Key.DirectionUp -> { runCatching { navFr.requestFocus() }; true }
                            Key.DirectionDown -> { if (chans.isNotEmpty()) scope.launch { focusTarget() }; true }
                            else -> false
                        }
                    }, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SelPill("Exit channel selector", false, Modifier.focusRequester(selPillFr)) { repo.setSelector(false) }
                    listOf("active" to "Only active", "hidden" to "Only hidden", "all" to "All").forEach { (k, t) ->
                        SelPill(t, repo.selectorView == k, Modifier) { repo.selectorView = k }
                    }
                    SelPill(if (repo.autorunSelector) "Stop autorun" else "Autorun selector", repo.autorunSelector, Modifier) {
                        repo.autorunSelector = !repo.autorunSelector
                        if (repo.autorunSelector) repo.selectorView = "active"   // so a hidden channel drops out as we go, not re-visited
                    }
                }
                
                if (langTabs.size > 1) {
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        (listOf("All" to base.size) + langTabs).forEach { (n, c) ->
                            val on = n == tabNow
                            Label("$n  $c", Ts.CAPTION, if (on) Pal.OnFocusPill else Pal.Dim,
                                Modifier.clip(RoundedCornerShape(50)).background(if (on) Pal.Accent else tint(n).copy(alpha = 0.16f)).clickable { tab = n }
                                    .padding(horizontal = if (compact) 12.dp else 12.dp, vertical = if (compact) 6.dp else 4.dp))
                        }
                        if (!compact) Label("Rewind / Fast forward", Ts.CAPTION, Pal.Dim)
                    }
                }
                Spacer(Modifier.height(6.dp))
                if (entry == null) {
                    Label(if (repo.status.isNotBlank()) repo.status else "Loading channels…", Ts.ROW, Pal.Dim)
                } else {
                    LazyColumn(Modifier.fillMaxSize().onFocusChanged { listHasFocus = it.hasFocus }
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            if (e.key == Key.DirectionLeft) { runCatching { railSelFr.requestFocus() }; return@onPreviewKeyEvent true }
                            if (e.key == Key.DirectionUp && focused?.key == chans.firstOrNull()?.key) { runCatching { (if (repo.selectorMode) selPillFr else navFr).requestFocus() }; return@onPreviewKeyEvent true }
                            val code = e.nativeKeyEvent.keyCode
                            val d = when (code) { in 7..16 -> code - 7; in 144..153 -> code - 144; else -> -1 }
                            if (d >= 0 && jump.length < 4) { jump += d; true } else false
                        },
                        state = state, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        itemsIndexed(chans, key = { _, c -> c.key }) { i, ch ->
                            BrowseRow(ch, compact, playing = repo.nowPlaying == ch.key, selector = repo.selectorMode, off = repo.selectorMode && !repo.chOn(ch), fav = repo.isFav(ch),
                                modifier = if (ch.key == targetKey) Modifier.focusRequester(targetFr) else Modifier,
                                onFocus = { focused = ch; focusKey = ch.key; lastIdx = i }, onOk = { selectorOk(ch) }, onMenu = { menu = ch },
                                onHold = { val was = repo.isFav(ch); repo.toggleFav(ch); Notice.show(if (was) "Removed from favourites" else "Added to favourites") })
                        }
                    }
                }
                }

    Box(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
        val fwd = e.key == Key.MediaFastForward || e.key == Key.MediaNext
        if (e.type == KeyEventType.KeyDown && menu == null && catMenu == null && langTabs.size > 1 && (fwd || e.key == Key.MediaRewind || e.key == Key.MediaPrevious)) {
            val names = listOf("All") + langTabs.map { it.first }
            tab = names[Math.floorMod(names.indexOf(tabNow) + (if (fwd) 1 else -1), names.size)]; true
        } else false
    }) {
        TopNavBar("live", topTabs(go, onSearch), if (compact) null else ({ SideMenu.open() }), { AppUi.accountMenu = true },
            Modifier.align(Alignment.TopStart).fillMaxWidth().zIndex(4f).onFocusChanged { top = it.hasFocus },
            chips = repo.liveLangs.orEmpty().sorted().map { langChip(it) }, pill = loadStatus,
            onDown = { if (chans.isNotEmpty()) scope.launch { focusTarget() } else runCatching { railSelFr.requestFocus() } }) { k ->
            if (k == "live") Modifier.focusRequester(navFr) else Modifier
        }
        if (compact) Column(Modifier.fillMaxSize().padding(top = Layout.floatTop(false), start = Layout.PHONE_SIDE, end = Layout.PHONE_SIDE)) {
            LazyRow(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(book.entries, key = { it.id }) { e ->
                    CatChip(e, e.id == entry?.id, onClick = { pick(e) }, onLong = { if (e.kind == LiveBook.Kind.CATEGORY) catMenu = e })
                }
            }
            body()
        } else Row(Modifier.fillMaxSize().padding(top = Layout.floatTop(true), start = Layout.TV_SIDE, end = Layout.TV_SIDE, bottom = 16.dp)) {
            Box(Modifier.width(52.dp))   // the rail floats over the list when it opens, nothing shifts
            Column(Modifier.weight(1f).padding(end = 18.dp)) { body() }
            Box(Modifier) { PreviewPane(repo, focused ?: chans.firstOrNull(), jump, true, sound) }
        }
        if (!compact) Rail(book, entry?.id, railW, railHasFocus, railSelFr, railReqs, reorder, { e -> if (e.kind == LiveBook.Kind.CATEGORY) catMenu = e }, { railFocusId = it }, Modifier.align(Alignment.TopStart)
            .padding(top = Layout.floatTop(true), start = Layout.TV_SIDE, bottom = 16.dp).zIndex(3f)
            .onFocusChanged { railHasFocus = it.hasFocus }
            .onPreviewKeyEvent { e ->
                if (reorder != null) {
                    // Reordering: Up / Down move the category, OK keeps it where it is
                    if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionUp) { moveType(-1); return@onPreviewKeyEvent true }
                    if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown) { moveType(1); return@onPreviewKeyEvent true }
                    if (e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter) {
                        if (e.type == KeyEventType.KeyUp) { reorder = null; orderBefore = null }
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent e.key == Key.DirectionLeft || e.key == Key.DirectionRight
                }
                // Left from the categories opens the main menu (same as the other tabs)
                if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionLeft) { SideMenu.open(); true }
                // Right goes back to the channel you were on, not the row beside the category
                else if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionRight && chans.isNotEmpty()) { scope.launch { focusTarget() }; true }
                else if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionUp && book.entries.firstOrNull()?.let { railFocusId == it.id } == true) { runCatching { navFr.requestFocus() }; true }
                else if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown && book.entries.lastOrNull()?.let { railFocusId == it.id } == true) true
                else false
            }) { e -> pick(e) }
    }

    catMenu?.let { e ->
        ChoiceDialog(e.title, hint = if (compact) "Move it earlier or later in the category bar" else "Reorder: Up and Down move it, OK saves the place", opts = listOf(
            (if (e.off) "Show category" else "Hide category") to { catMenu = null; repo.toggleLiveType(e.title) },
            *(if (compact) arrayOf<Pair<String, () -> Unit>>(
                "Move earlier" to { catMenu = null; reorder = e.id; moveType(-1); reorder = null },
                "Move later" to { catMenu = null; reorder = e.id; moveType(1); reorder = null })
            else arrayOf<Pair<String, () -> Unit>>("Reorder category" to { catMenu = null; orderBefore = repo.liveTypeOrder; reorder = e.id }))),
            focusKey = "cat-menu", onClose = { catMenu = null })
    }
    menu?.let { ch ->
        if (repo.selectorMode) {
            // Channel selector mode: the menu is only about what the list shows
            val v = repo.selectorView
            fun mark(k: String, t: String) = (if (v == k) "✓  " else "     ") + t
            ChoiceDialog("Channel selector mode", hint = if (compact) "Tap: play\nDouble tap: show or hide\nHold: favourite" else "OK: play\nDouble OK: show or hide\nHold OK: favourite\nRewind, Fast forward: language tab\nLeft: categories", opts = listOf(
                mark("active", "Only active") to { repo.selectorView = "active"; menu = null },
                mark("hidden", "Only inactive") to { repo.selectorView = "hidden"; menu = null },
                mark("all", "Show all") to { repo.selectorView = "all"; menu = null },
                (if (sound) "Mute mini player" else "Unmute mini player") to { toggleSound(); menu = null },
                "Channel details" to { menu = null; details = ch },
                "Catalog Selector" to { menu = null; go(Screen.Categories) },
                "Exit channel selector mode" to { repo.setSelector(false); menu = null }),
                focusKey = "selector-menu", onClose = { menu = null })
        } else {
            val fav = repo.isFav(ch)
            ChoiceDialog(ch.name, hint = if (compact) "Tap: play\nDouble tap: hide channel\nHold: add or remove favourite" else "OK: play\nDouble OK: hide channel\nHold OK: add or remove favourite\nRewind, Fast forward: language tab\nLeft: categories", opts = listOf("Channel selector mode" to { menu = null; repo.selectorView = "all"; repo.selectorMode = true },
                "Channel details" to { menu = null; details = ch },
                (if (fav) "Remove from favourites" else "Add to favourites") to { repo.toggleFav(ch); menu = null },
                "Hide channel" to { menu = null; toggleHere(ch) },
                (if (sound) "Mute mini player" else "Unmute mini player") to { toggleSound(); menu = null },
                "Catalog Selector" to { menu = null; go(Screen.Categories) }), onClose = { menu = null })
        }
    }
    details?.let { ch -> ChannelDetails(repo, ch, langOf(ch), chInfo[ch.key]?.type.orEmpty(), entry?.title.orEmpty(), repo.isFav(ch), !repo.chOn(ch)) {
        details = null; scope.launch { delay(60); focusTarget() }
    } }
    if (repo.selectorMode) {
        Box(Modifier.fillMaxSize()) {
            Label(if (compact) "Tap: play    Double tap: show or hide    Hold: favourite" else "OK: play     Double OK: show or hide     Hold OK: favourite     Menu: options", Ts.CAPTION, Pal.Text,
                Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).clip(RoundedCornerShape(50)).background(Pal.Surface.copy(alpha = 0.92f)).padding(horizontal = 14.dp, vertical = 5.dp))
        }
    }
}

/** One icon per Live category. */
private fun catIcon(e: LiveBook.Entry): androidx.compose.ui.graphics.vector.ImageVector = if (e.kind == LiveBook.Kind.FOLDER) Ic.Star else when (e.title) {
    LiveKind.NEWS -> Ic.News
    LiveKind.SPORTS -> Ic.Trophy
    LiveKind.ENT -> Ic.Play
    LiveKind.MOVIES -> Ic.Movie
    LiveKind.KIDS -> Ic.Face
    LiveKind.MUSIC -> Ic.Audio
    LiveKind.DOCS -> Ic.Info
    LiveKind.RELIGIOUS -> Ic.Heart
    LiveKind.REGIONAL -> Ic.Globe
    LiveKind.ADULT -> Ic.Lock
    else -> Ic.Channels
}

/** "Channel details": logo, number, category, language, status, then now, next and what follows. */
@Composable
private fun ChannelDetails(repo: Repo, ch: Item, lang: String, type: String, category: String, fav: Boolean, hidden: Boolean, onClose: () -> Unit) {
    val fr = remember { FocusRequester() }
    val minute = rememberMinute()
    LaunchedEffect(Unit) { delay(60); runCatching { fr.requestFocus() } }
    LaunchedEffect(ch.key) { if (ch.id.isNotBlank()) repo.epg.want(listOf(ch.id)) }
    val progs = repo.epg.guide[ch.id]?.progs
    val now = Epg.now(progs, minute)
    val next = Epg.next(progs, minute)
    val later = progs.orEmpty().filter { it.start > (next?.start ?: now?.stop ?: Long.MAX_VALUE) }.take(4)
    PopupFrame(onClose) {
        Column(Modifier.widthIn(min = 360.dp, max = 640.dp).glassSurface(RoundedCornerShape(Radii.panel))
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(tint(category).copy(alpha = 0.14f), androidx.compose.ui.graphics.Color.Transparent)))
            .padding(22.dp).focusRequester(fr).focusable().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(72.dp).clip(RoundedCornerShape(Radii.card)).background(Pal.Card), contentAlignment = Alignment.Center) {
                    if (ch.img.isNotEmpty()) Poster(ch.img, ch.name, Modifier.fillMaxSize().padding(10.dp), ContentScale.Fit, initialsSize = 22)
                    else Label(ChannelTitle.initials(ch.name), Ts.TITLE, Pal.PrimaryText)
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Label(ChannelTitle.pretty(ch.name, false), Ts.TITLE, Pal.Text, maxLines = 2)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOfNotNull(
                            if (ch.num > 0) "CH ${ch.num}" else null,
                            category.takeIf { it.isNotBlank() },
                            lang.takeIf { it != "Other" },
                            type.takeIf { it.isNotBlank() && !it.equals(category, true) },
                            if (fav) "★ Favourite" else null,
                            if (hidden) "Hidden" else null
                        ).forEach { t ->
                            Label(t, Ts.CAPTION, Pal.Text2, Modifier.clip(RoundedCornerShape(50)).background(tint(t).copy(alpha = 0.22f)).padding(horizontal = 9.dp, vertical = 3.dp))
                        }
                    }
                }
            }
            if (now != null) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.card)).background(Pal.Accent.copy(alpha = 0.14f)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Label("NOW  ·  ${hhmm(now.start)} to ${hhmm(now.stop)}", Ts.CAPTION, Pal.PrimaryText)
                    Label(now.title.ifBlank { "No title" }, Ts.HEAD, Pal.Text, maxLines = 2)
                    ProgressLine(now.progress(minute), Modifier.fillMaxWidth())
                    if (now.desc.isNotBlank()) Label(now.desc, Ts.SECONDARY, Pal.Dim, maxLines = 5)
                }
            } else Label("No guide information for this channel yet", Ts.SECONDARY, Pal.Dim)
            if (next != null) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.card)).background(Pal.Soft).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Label("NEXT  ·  ${hhmm(next.start)} to ${hhmm(next.stop)}", Ts.CAPTION, Pal.Dim)
                Label(next.title.ifBlank { "No title" }, Ts.ROW, Pal.Text, maxLines = 2)
                if (next.desc.isNotBlank()) Label(next.desc, Ts.SECONDARY, Pal.Dim, maxLines = 3)
            }
            if (later.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Label("LATER", Ts.CAPTION, Pal.Dim)
                later.forEach { Label("${hhmm(it.start)}   ${it.title}", Ts.SECONDARY, Pal.Text2) }
            }
            Label("Back to close", Ts.CAPTION, Pal.Dim)
        }
    }
}

/** Category names kept short so they never clip: no country / quality tags, at most 14 characters. */
fun shortCat(t: String): String {
    val c = t.replace(Regex("^[|\\[(][^|\\])]{1,6}[|\\])]\\s*"), "").replace(Regex("\\s+"), " ").trim().ifEmpty { t }
    return if (c.length > 14) c.take(13).trimEnd() + "…" else c
}

/** A small switch / choice pill (focusable with the remote, tap on touch). */
@Composable
private fun SelPill(text: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    Label(text, Ts.CAPTION, if (f || on) Pal.OnFocusPill else Pal.Text2,
        modifier.clip(RoundedCornerShape(50)).onFocusChanged { f = it.isFocused }
            .background(if (f) Pal.FocusBg else if (on) Pal.Accent else Pal.Soft)
            .clickable { onClick() }.padding(horizontal = 12.dp, vertical = 4.dp))
}

/** A calm, stable colour per name (category, language): soft hue, never harsh. */
fun tint(name: String): androidx.compose.ui.graphics.Color {
    val h = (Math.floorMod(name.lowercase().hashCode(), 360)).toFloat()
    return androidx.compose.ui.graphics.Color.hsv(h, 0.42f, 0.95f)
}

@Composable
private fun Rail(book: LiveBook.Book, selId: String?, width: androidx.compose.ui.unit.Dp, open: Boolean, selFr: FocusRequester, reqs: MutableMap<String, FocusRequester>, moving: String?, onMenu: (LiveBook.Entry) -> Unit, onRailFocus: (String) -> Unit, modifier: Modifier, onPick: (LiveBook.Entry) -> Unit) {
    Column(modifier.width(width).fillMaxHeight().clip(RoundedCornerShape(Radii.panel))
        .background(if (open) Pal.Surface.copy(alpha = 0.97f) else Pal.Surface.copy(alpha = 0.55f)).padding(vertical = 4.dp)) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            itemsIndexed(book.entries, key = { _, e -> e.id }) { _, e ->
                var f by remember { mutableStateOf(false) }
                val on = e.id == selId
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp).clip(RoundedCornerShape(Radii.row))
                    .focusRequester(reqs.getOrPut(e.id) { FocusRequester() })
                    .then(if (on) Modifier.focusRequester(selFr) else Modifier)
                    .onFocusChanged { f = it.isFocused; if (it.isFocused) onRailFocus(e.id) }
                    .onKeyEvent { k -> if (k.type == KeyEventType.KeyUp && k.key == Key.Menu) { onMenu(e); true } else false }
                    .background(if (moving == e.id) Pal.Accent else if (f) Pal.FocusBg else if (on) Pal.Soft else androidx.compose.ui.graphics.Color.Transparent)
                    .combinedClickable(onClick = { if (moving == null) onPick(e) }, onLongClick = { if (moving == null) onMenu(e) })
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(Modifier.size(20.dp).clip(RoundedCornerShape(7.dp)).background(tint(e.title).copy(alpha = 0.22f)), contentAlignment = Alignment.Center) {
                        androidx.compose.material3.Icon(catIcon(e), e.title, tint = if (f || moving == e.id) Pal.OnFocusPill else tint(e.title), modifier = Modifier.size(14.dp))
                    }
                    if (open) {
                        Label((if (moving == e.id) "↕ " else "") + shortCat(e.title) + (if (e.off) " ·" else ""), Ts.SECONDARY,
                            if (moving == e.id || f) Pal.OnFocusPill else if (e.off) Pal.Dim.copy(alpha = 0.55f) else Pal.Text, Modifier.weight(1f))
                        Label("${e.count}", Ts.CAPTION, if (f) Pal.OnFocusPill else Pal.Dim)
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowseRow(ch: Item, compact: Boolean, playing: Boolean, selector: Boolean, off: Boolean, fav: Boolean, modifier: Modifier, onFocus: () -> Unit, onOk: () -> Unit, onMenu: () -> Unit, onHold: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    val name = remember(ch.name) { ChannelTitle.pretty(ch.name, false) }
    Row(modifier.fillMaxWidth().height(if (compact) 46.dp else 30.dp).clip(RoundedCornerShape(Radii.row))
        .onFocusChanged { f = it.isFocused; if (it.isFocused) { onFocus(); Keys.focused = ch } }
        .onKeyEvent { e -> if (e.type == KeyEventType.KeyUp && e.key == Key.Menu) { onMenu(); true } else false }
        .onPreviewKeyEvent { e ->
            if (e.key != Key.DirectionCenter && e.key != Key.Enter && e.key != Key.NumPadEnter) return@onPreviewKeyEvent false
            when (e.type) {
                KeyEventType.KeyDown -> { val rc = e.nativeKeyEvent.repeatCount; if (rc == 0) held = false else if (!held && rc >= 8) { held = true; onHold() } }
                KeyEventType.KeyUp -> if (!held) onOk() else held = false
            }
            true
        }
        .background(if (f) androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Pal.FocusBg, Pal.Accent.copy(alpha = 0.55f))) else if (playing) androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Pal.Accent.copy(alpha = 0.22f), Pal.Surface.copy(alpha = 0.4f))) else androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Pal.Surface.copy(alpha = 0.7f), Pal.Surface.copy(alpha = 0.4f))))
        .combinedClickable(onClick = onOk, onLongClick = if (compact) onMenu else onHold).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.widthIn(min = 30.dp), contentAlignment = Alignment.CenterEnd) {
            if (ch.num > 0) Label("${ch.num}", Ts.CAPTION, if (f) Pal.OnFocusPill else tint(ch.cat).copy(alpha = 0.9f))
        }
        Label(name, if (compact) Ts.ROW else Ts.SECONDARY, if (f) Pal.OnFocusPill else if (off) Pal.Dim.copy(alpha = 0.55f) else Pal.Text, Modifier.weight(1f))
        if (fav) Label("★", Ts.CAPTION, if (f) Pal.OnFocusPill else Pal.PrimaryText)
        if (selector) androidx.compose.material3.Icon(if (off) Ic.EyeOff else Ic.Eye, if (off) "Hidden" else "Shown",
            tint = if (f) Pal.OnFocusPill else if (off) Pal.Dim.copy(alpha = 0.55f) else Pal.PrimaryText, modifier = Modifier.size(18.dp))
        if (playing) Label("Playing", Ts.CAPTION, if (f) Pal.OnFocusPill else Pal.PrimaryText)
        if (compact) Box(Modifier.size(40.dp).clip(RoundedCornerShape(50)).clickable { onMenu() }, contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(Ic.More, "Options", tint = Pal.Dim, modifier = Modifier.size(20.dp))
        }
    }
}

/** Category pill for the phone layout. */
@Composable
private fun CatChip(e: LiveBook.Entry, on: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(50)).background(if (on) Pal.Accent else Pal.Soft).combinedClickable(onClick = onClick, onLongClick = onLong)
        .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        androidx.compose.material3.Icon(catIcon(e), e.title, tint = if (on) Pal.OnFocusPill else Pal.PrimaryText, modifier = Modifier.size(16.dp))
        Label(shortCat(e.title) + (if (e.off) " ·" else ""), Ts.SECONDARY, if (on) Pal.OnFocusPill else if (e.off) Pal.Dim else Pal.Text, maxLines = 1)
    }
}

@Composable
private fun PreviewPane(repo: Repo, ch: Item?, jump: String, video: Boolean, sound: Boolean) {
    val minute = rememberMinute()
    // Selector mode: the channel plays in a mini player once the cursor rests on it
    var rest by remember { mutableStateOf<Item?>(null) }
    LaunchedEffect(ch?.key, video) { rest = null; if (video) { delay(250); rest = ch } }
    Column(Modifier.width(340.dp).fillMaxHeight().clip(RoundedCornerShape(Radii.panel)).background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Pal.Accent.copy(alpha = 0.16f), Pal.Surface.copy(alpha = 0.6f), Pal.Surface.copy(alpha = 0.45f)))).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (jump.isNotEmpty()) Label("Go to channel $jump", Ts.ROW, Pal.PrimaryText)
        if (ch == null) return@Column
        val progs = repo.epg.guide[ch.id]?.progs
        val now = Epg.now(progs, minute)
        val next = Epg.next(progs, minute)
        Box(Modifier.fillMaxWidth().height(if (video) 170.dp else 90.dp).clip(RoundedCornerShape(Radii.card)).background(Pal.Card), contentAlignment = Alignment.Center) {
            var shown by remember(rest?.key) { mutableStateOf(false) }
            var note by remember(rest?.key) { mutableStateOf("") }
            if (!shown) {
                if (ch.img.isNotEmpty()) Poster(ch.img, ch.name, Modifier.fillMaxSize().padding(24.dp), ContentScale.Fit, initialsSize = 28)
                else Label(ChannelTitle.initials(ch.name), Ts.TITLE, Pal.PrimaryText)
            }
            rest?.takeIf { video && it.key == ch.key }?.let { r -> key(r.key) { MiniVideo(repo, r, sound, { note = it }) { shown = it } } }
            if (video && !shown && note.isNotEmpty()) Label(note, Ts.CAPTION, Pal.Dim, Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp))
        }
        Label(ChannelTitle.pretty(ch.name, false), Ts.ROW, Pal.Text)
        Label(if (now != null) "NOW  ${hhmm(now.start)} to ${hhmm(now.stop)}" else "NOW", Ts.CAPTION, Pal.Dim)
        Label(now?.title?.takeIf { it.isNotBlank() } ?: "No guide info", Ts.ROW, Pal.Text, maxLines = 2)
        if (now != null) ProgressLine(now.progress(minute), Modifier.fillMaxWidth())
        if (next != null && next.title.isNotBlank()) {
            Label("NEXT  ${hhmm(next.start)} to ${hhmm(next.stop)}", Ts.CAPTION, Pal.Dim)
            Label(next.title, Ts.SECONDARY, Pal.Text, maxLines = 2)
        }
        val d = now?.desc.orEmpty()
        if (d.isNotBlank()) Label(d, Ts.SECONDARY, Pal.Dim, maxLines = 5)
    }
}


/** Small live picture of the focused channel (with sound unless turned off in Settings). Starts after the focus rests for a moment; one player, reused while browsing. */
@Composable
private fun MiniVideo(repo: Repo, ch: Item, sound: Boolean, onState: (String) -> Unit = {}, onShown: (Boolean) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val http = remember(repo.store.sourceType) {
        androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(streamHttp)
            .setUserAgent(if (repo.store.sourceType == "xtream") Xtream.PLAYER_UA else UA)
    }
    val dsFactory = remember(http) { androidx.media3.datasource.DefaultDataSource.Factory(ctx, http) }
    val exo = remember(http) {
        androidx.media3.exoplayer.ExoPlayer.Builder(ctx)
            // Start after half a second of data instead of the default 2.5 s: the small preview shows up sooner
            .setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder().setBufferDurationsMs(2000, 6000, 400, 800).build())
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dsFactory, liveExtractorsFactory()))
            .build().apply { volume = if (sound) 1f else 0f }
    }
    var tryIdx by remember(ch.key) { mutableIntStateOf(0) }
    var mimeTry by remember(ch.key) { mutableIntStateOf(0) }
    var curUrl by remember(ch.key) { mutableStateOf("") }
    var curUsed by remember(ch.key) { mutableIntStateOf(0) }
    val curCh by rememberUpdatedState(ch)
    LaunchedEffect(sound) { exo.volume = if (sound) 1f else 0f }
    DisposableEffect(exo) {
        val l = object : androidx.media3.common.Player.Listener {
            override fun onRenderedFirstFrame() {
                onShown(true)
                if (curUrl.isNotEmpty()) {
                    LiveLinkCache.put(curCh.key, curUrl to curUsed)
                    if (repo.store.sourceType == "xtream") repo.xt.rememberLiveTry(curCh, curUsed)
                }
                LivePreviewHub.reportResult(curCh.key, true)
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                onShown(false)
                val isXt = repo.store.sourceType == "xtream"
                val parse = error.cause is androidx.media3.exoplayer.source.UnrecognizedInputFormatException ||
                    error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                    error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                if (parse && mimeTry == 0 && curUrl.isNotEmpty() && !isHlsUrl(curUrl)) {
                    mimeTry = 2
                    exo.setMediaSource(liveMediaSource(dsFactory, curUrl, 2)); exo.prepare(); exo.playWhenReady = true
                    return
                }
                if (isXt && curUsed + 1 < repo.xt.linkTries(curCh)) {
                    mimeTry = 0
                    tryIdx = curUsed + 1
                    return
                }
                if (parse && mimeTry != 1 && curUrl.isNotEmpty()) {
                    mimeTry = 1
                    exo.setMediaSource(liveMediaSource(dsFactory, curUrl, 1)); exo.prepare(); exo.playWhenReady = true
                    return
                }
                onState("Preview error: " + error.errorCodeName)
                LivePreviewHub.reportResult(curCh.key, false)
            }
        }
        exo.addListener(l)
        onDispose {
            exo.removeListener(l)
            // OK on a channel hands this running stream to the full-screen player; only release what nobody took
            if (LivePreviewHub.claimed !== exo) exo.release()
            LivePreviewHub.clear(exo)
        }
    }
    LaunchedEffect(ch.key, tryIdx) {
        onShown(false); LivePreviewHub.current = null; exo.stop()
        val got = runCatching {
            kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO) {
                if (repo.store.sourceType == "xtream") repo.xt.link(ch, tryIdx) else repo.api.link(ch, tryIdx)
            }
        }.getOrNull()
        val url = got?.first
        if (got == null || url.isNullOrEmpty()) {
            curUrl = ""
            onState("No stream link for this channel")
            LivePreviewHub.reportResult(ch.key, false)
        } else {
            curUrl = url; curUsed = got.second
            http.setDefaultRequestProperties(repo.streamHeaders())
            exo.setMediaSource(liveMediaSource(dsFactory, url, mimeTry)); exo.prepare(); exo.playWhenReady = true
            LivePreviewHub.current = LivePreviewHub.Live(exo, ch.key, url, got.second)
        }
    }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { c ->
            // A TextureView draws inside the rounded, clipped box; the default SurfaceView stayed black behind it
            (android.view.LayoutInflater.from(c).inflate(R.layout.mini_player_view, null) as androidx.media3.ui.PlayerView)
                .apply { isFocusable = false; isFocusableInTouchMode = false; player = exo }
        },
        modifier = Modifier.fillMaxSize()
    )
}

/** The preview's running stream. The full-screen player takes it over when it opens the same channel, so OK shows the same picture at once. */
object LivePreviewHub {
    class Live(val exo: androidx.media3.exoplayer.ExoPlayer, val key: String, val url: String, val used: Int)
    @Volatile var current: Live? = null
    @Volatile var claimed: androidx.media3.exoplayer.ExoPlayer? = null
    /** Not adopted any more: the full-screen player builds its own player (reusing the preview's one made the hand-over freeze). */
    @Suppress("UNUSED_PARAMETER")
    fun claim(key: String): Live? = null
    fun clear(exo: androidx.media3.exoplayer.ExoPlayer) {
        if (current?.exo === exo) current = null
        if (claimed === exo) claimed = null
    }
    /** Last preview's final outcome (key, did it ever show a frame). Read by Autorun Selector to decide hide-or-move-on. */
    @Volatile var resultKey: String? = null
    @Volatile var resultOk: Boolean = false
    fun reportResult(key: String, ok: Boolean) { resultKey = key; resultOk = ok }
}

/** The stream link the small preview already asked for, handed to the full-screen player so OK starts without a second wait. */
object LiveLinkCache {
    private const val TTL_MS = 45_000L
    private class Entry(val link: Pair<String, Int>, val at: Long)
    private val map = java.util.concurrent.ConcurrentHashMap<String, Entry>()
    fun clear() { map.clear() }
    /** Peek without consuming: lets a prefetcher skip a neighbour it (or someone else) already warmed. */
    fun has(key: String): Boolean {
        val e = map[key] ?: return false
        if (System.currentTimeMillis() - e.at < TTL_MS) return true
        map.remove(key); return false
    }
    fun put(key: String, link: Pair<String, Int>) {
        if (map.size > 8) map.clear()
        map[key] = Entry(link, System.currentTimeMillis())
    }
    /** Single use: a link that failed once must not come back. */
    fun take(key: String): Pair<String, Int>? {
        val e = map.remove(key) ?: return null
        return e.link.takeIf { System.currentTimeMillis() - e.at < TTL_MS }
    }
}
