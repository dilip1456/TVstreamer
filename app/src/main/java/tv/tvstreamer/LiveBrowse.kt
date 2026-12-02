@file:OptIn(ExperimentalFoundationApi::class)

package tv.tvstreamer

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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

/**
 * Live TV for TV screens (2.0): a slim category rail that collapses once a category is picked, a lean channel list of
 * the picked category only, and a preview pane with what is on now and next. Only the picked category is ever laid
 * out, so opening is instant whatever the size of the portal list. Phones keep the classic [Live] screen.
 */
@Composable
fun LiveBrowse(repo: Repo, play: (List<Item>, Int) -> Unit, go: (Screen) -> Unit, onSearch: () -> Unit) {
    DisposableEffect(Unit) { repo.liveOpen = true; onDispose { repo.liveOpen = false } }
    LaunchedEffect(repo.rawChannels, repo.liveCats) { repo.liveIndex.ensure(repo.rawChannels, repo.liveCats) }
    val recentKey = repo.nowPlaying
    val book = remember(repo.rawChannels, repo.liveCats, repo.liveOrder, repo.hidden, repo.showAdult, repo.liveLangs,
        repo.liveIndex.info, repo.folders, recentKey) {
        LiveBook.build(repo.rawChannels, repo.liveCats, repo.liveOrder, repo.hidden, repo.showAdult, repo.liveLangs,
            repo.liveIndex.info, repo.folders, repo.store.list("recent"))
    }
    var sel by remember { mutableStateOf(repo.store.cacheRead("live_last_cat.txt")?.trim()?.takeIf { it.isNotEmpty() }) }
    val entry = book.find(sel) ?: LiveBook.start(book, sel)
    val chans = remember(entry?.id, book) { entry?.let { book.channelsOf(it.id) }.orEmpty() }
    var railHasFocus by remember { mutableStateOf(false) }
    var top by remember { mutableStateOf(false) }
    val listFr = remember { FocusRequester() }
    val railFr = remember { FocusRequester() }
    val state = rememberLazyListState()
    var focused by remember { mutableStateOf<Item?>(null) }
    var menu by remember { mutableStateOf<Item?>(null) }

    // First open: favourites (or the last category) is preselected, focus goes to its first channel
    LaunchedEffect(entry?.id) { if (chans.isNotEmpty()) { delay(60); runCatching { listFr.requestFocus() } } }

    // Guide only for the rows on screen, a few ahead
    LaunchedEffect(entry?.id, chans.size) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.map { it.index } }.collect { vis ->
            if (vis.isEmpty() || chans.isEmpty()) return@collect
            val ids = Epg.ahead(vis, chans.size).mapNotNull { chans.getOrNull(it)?.id }.filter { it.isNotBlank() }
            if (ids.isNotEmpty()) repo.epg.want(ids)
        }
    }

    fun pick(e: LiveBook.Entry) {
        sel = e.id
        repo.store.cacheWrite("live_last_cat.txt", e.id)
    }

    fun playAt(ch: Item) {
        val i = chans.indexOfFirst { it.key == ch.key }.takeIf { it >= 0 } ?: return
        val err = repo.gate(ch.locked)
        if (err != null) { repo.status = err; return }
        repo.liveSpans = LiveOverlay.spans(listOf((entry?.title ?: "") to chans.size))
        repo.liveSpanKeys = LiveOverlay.keysOf(chans)
        play(chans, i)
    }

    val railW by animateDpAsState(if (railHasFocus) 250.dp else 64.dp, Motion.spec(), label = "railW")
    val listStart = 64.dp

    Box(Modifier.fillMaxSize()) {
        TopNavBar("live", topTabs(go, onSearch), { SideMenu.open() }, { AppUi.accountMenu = true },
            Modifier.align(Alignment.TopStart).fillMaxWidth().zIndex(4f).onFocusChanged { top = it.hasFocus },
            onDown = { runCatching { listFr.requestFocus() } })
        Row(Modifier.fillMaxSize().padding(top = Layout.floatTop(true), start = Layout.TV_SIDE, end = Layout.TV_SIDE, bottom = 16.dp)) {
            Box(Modifier.width(listStart))   // the rail floats over the list when it opens, nothing shifts
            Column(Modifier.weight(1f).padding(end = 18.dp)) {
                Label(entry?.title ?: "Live TV", Ts.TITLE, Pal.Text)
                Label(if (entry == null) "" else "${entry.count} channels", Ts.SECONDARY, Pal.Dim)
                Spacer(Modifier.height(8.dp))
                when {
                    entry == null -> Label(if (repo.status.isNotBlank()) repo.status else "Loading channels…", Ts.ROW, Pal.Dim)
                    else -> LazyColumn(state, Modifier.fillMaxSize().focusRequester(listFr), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(chans, key = { _, c -> c.key }) { i, ch ->
                            BrowseRow(repo, ch, playing = repo.nowPlaying == ch.key,
                                onFocus = { focused = ch }, onOk = { playAt(ch) }, onMenu = { menu = ch })
                        }
                    }
                }
            }
            PreviewPane(repo, focused ?: chans.firstOrNull())
        }
        Rail(book, entry?.id, railW, railHasFocus, Modifier.align(Alignment.TopStart)
            .padding(top = Layout.floatTop(true), start = Layout.TV_SIDE, bottom = 16.dp).zIndex(3f)
            .onFocusChanged { railHasFocus = it.hasFocus }) { e -> pick(e); railHasFocus = false; runCatching { listFr.requestFocus() } }
    }

    menu?.let { ch ->
        val fav = repo.isFav(ch)
        ChoiceDialog(ch.name, listOf((if (fav) "Remove from favourites" else "Add to favourites") to { repo.toggleFav(ch); menu = null },
            "Organize channels" to { menu = null; go(Screen.LiveOrganize) }), onClose = { menu = null })
    }
}

@Composable
private fun Rail(book: LiveBook.Book, selId: String?, width: androidx.compose.ui.unit.Dp, open: Boolean, modifier: Modifier, onPick: (LiveBook.Entry) -> Unit) {
    Column(modifier.width(width).fillMaxHeight().clip(RoundedCornerShape(Radii.panel))
        .background(if (open) Pal.Surface.copy(alpha = 0.97f) else Pal.Surface.copy(alpha = 0.55f)).padding(vertical = 8.dp)) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(book.entries, key = { _, e -> e.id }) { _, e ->
                var f by remember { mutableStateOf(false) }
                val on = e.id == selId
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp).clip(RoundedCornerShape(Radii.row))
                    .onFocusChanged { f = it.isFocused }
                    .background(if (f) Pal.FocusBg else if (on) Pal.Soft else androidx.compose.ui.graphics.Color.Transparent)
                    .combinedClickable(onClick = { onPick(e) })
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)).background(Pal.Card), contentAlignment = Alignment.Center) {
                        Label(if (e.kind == LiveBook.Kind.FOLDER) "★" else e.title.take(1).uppercase(), Ts.SECONDARY, if (f) Pal.OnFocusPill else Pal.PrimaryText)
                    }
                    if (open) {
                        Label(e.title, Ts.ROW, if (f) Pal.OnFocusPill else Pal.Text, Modifier.weight(1f))
                        Label("${e.count}", Ts.CAPTION, if (f) Pal.OnFocusPill else Pal.Dim)
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowseRow(repo: Repo, ch: Item, playing: Boolean, onFocus: () -> Unit, onOk: () -> Unit, onMenu: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    val minute = rememberMinute()
    val name = remember(ch.name) { ChannelTitle.pretty(ch.name, false) }
    val progs = repo.epg.guide[ch.id]?.progs
    val now = Epg.now(progs, minute)?.title?.takeIf { it.isNotBlank() }
    Row(Modifier.fillMaxWidth().height(60.dp).clip(RoundedCornerShape(Radii.row))
        .onFocusChanged { f = it.isFocused; if (it.isFocused) { onFocus(); Keys.focused = ch } }
        .onKeyEvent { e -> if (e.type == KeyEventType.KeyUp && e.key == Key.Menu) { onMenu(); true } else false }
        .onPreviewKeyEvent { e ->
            if (e.key != Key.DirectionCenter && e.key != Key.Enter && e.key != Key.NumPadEnter) return@onPreviewKeyEvent false
            when (e.type) {
                KeyEventType.KeyDown -> { val rc = e.nativeKeyEvent.repeatCount; if (rc == 0) held = false else if (!held && rc >= 8) { held = true; onMenu() } }
                KeyEventType.KeyUp -> if (!held) onOk() else held = false
            }
            true
        }
        .background(if (f) Pal.FocusBg else if (playing) Pal.Soft else Pal.Surface.copy(alpha = 0.55f))
        .combinedClickable(onClick = onOk, onLongClick = onMenu).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.widthIn(min = 34.dp), contentAlignment = Alignment.CenterEnd) {
            if (ch.num > 0) Label("${ch.num}", Ts.SECONDARY, if (f) Pal.OnFocusPill else Pal.Dim)
        }
        Box(Modifier.size(58.dp, 34.dp).clip(RoundedCornerShape(8.dp)).background(Pal.Card), contentAlignment = Alignment.Center) {
            if (ch.img.isNotEmpty()) Poster(ch.img, name, Modifier.fillMaxSize().padding(5.dp), ContentScale.Fit, initialsSize = 12)
            else Label(ChannelTitle.initials(name), Ts.CAPTION, Pal.PrimaryText)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Label(name, Ts.ROW, if (f) Pal.OnFocusPill else Pal.Text)
            Label(now ?: when (repo.epg.line(ch.id)) { Line.LOADING -> "Loading…"; Line.NONE -> "No guide info"; else -> " " },
                Ts.SECONDARY, if (f) Pal.OnFocusPill else Pal.Dim)
        }
        if (playing) Label("Playing", Ts.CAPTION, if (f) Pal.OnFocusPill else Pal.PrimaryText)
    }
}

@Composable
private fun PreviewPane(repo: Repo, ch: Item?) {
    val minute = rememberMinute()
    Column(Modifier.width(340.dp).fillMaxHeight().clip(RoundedCornerShape(Radii.panel)).background(Pal.Surface.copy(alpha = 0.55f)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (ch == null) return@Column
        val progs = repo.epg.guide[ch.id]?.progs
        val now = Epg.now(progs, minute)
        val next = Epg.next(progs, minute)
        Box(Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(Radii.card)).background(Pal.Card), contentAlignment = Alignment.Center) {
            if (ch.img.isNotEmpty()) Poster(ch.img, ch.name, Modifier.fillMaxSize().padding(24.dp), ContentScale.Fit, initialsSize = 28)
            else Label(ChannelTitle.initials(ch.name), Ts.TITLE, Pal.PrimaryText)
        }
        Label(ChannelTitle.pretty(ch.name, false), Ts.ROW, Pal.Text)
        Label("NOW", Ts.CAPTION, Pal.Dim)
        Label(now?.title?.takeIf { it.isNotBlank() } ?: "No guide info", Ts.ROW, Pal.Text, maxLines = 2)
        if (now != null) ProgressLine(now.progress(minute), Modifier.fillMaxWidth())
        if (next != null && next.title.isNotBlank()) {
            Label("NEXT", Ts.CAPTION, Pal.Dim)
            Label(next.title, Ts.SECONDARY, Pal.Text, maxLines = 2)
        }
        val d = now?.desc.orEmpty()
        if (d.isNotBlank()) Label(d, Ts.SECONDARY, Pal.Dim, maxLines = 5)
    }
}
