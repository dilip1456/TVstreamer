package tv.tvstreamer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex

/** Bluey mark only (no wordmark): the top bar on Home / Movies / Series / Live TV. Not focusable. */
@Composable
fun BlueyMark(modifier: Modifier = Modifier, size: Dp = Layout.LOGO_TV) {
    Image(
        painterResource(R.drawable.ic_bluey),
        contentDescription = stringResource(R.string.app_name),
        modifier = modifier.size(size),
        contentScale = ContentScale.Fit
    )
}

/**
 * One spacing / layout scale (1.99). TV keeps content inside the title-safe area (about 5 % of a 1080p screen:
 * 48 dp at the sides, 27 dp at the top); phones use tighter margins.
 */
object Layout {
    val TV_SIDE = 48.dp
    val TV_TOP = 27.dp
    val PHONE_SIDE = 14.dp
    val PHONE_TOP = 10.dp
    /** Compact floating top bar (content height, not including title-safe padding). */
    val BAR = 40.dp
    fun floatTop(tv: Boolean) = (if (tv) TV_TOP else PHONE_TOP) + BAR
    /** Compact logo in the top-left corner. */
    val LOGO_TV = 26.dp
    val LOGO_PHONE = 24.dp
    /** Gaps: XS 4, S 8, M 12, L 16, XL 24, XXL 32. */
    val XS = 4.dp
    val S = 8.dp
    val M = 12.dp
    val L = 16.dp
    val XL = 24.dp
    val XXL = 32.dp
    fun side(tv: Boolean) = if (tv) TV_SIDE else PHONE_SIDE
}

/** Set when a top bar tab switched the screen by focus alone, so the next bar grabs focus. */
object BarSwitch { var pending = false }

/** One entry of the TV top menu. [icon]: drawn instead of the label (the label is still read out). */
class TopTab(val key: String, val label: String, val icon: ImageVector? = null, val onClick: () -> Unit)

/** The TV top menu entries, the same on every screen that shows the menu. */
fun topTabs(go: (Screen) -> Unit, onSearch: () -> Unit): List<TopTab> = listOf(
    TopTab("search", "Search", RailIcons.Search, onSearch),
    TopTab("home", "Home") { go(Screen.Home) },
    TopTab("movies", "Movies") { go(Screen.MoviesTab) },
    TopTab("series", "TV Shows") { go(Screen.SeriesTab) },
    TopTab("live", "Live TV") { go(Screen.Live) }
)

/**
 * TV / tablet top menu (Netflix style), shared by Home, Movies, TV Shows and Live TV: compact logo top-left, tabs
 * centred, profile on the right. Left / Right stay inside the bar; Left on the first tab always opens the side
 * menu on TV (including while the top bar is visible). Down goes to the page.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun TopNavBar(current: String, tabs: List<TopTab>, onOpenRail: (() -> Unit)?, onProfile: () -> Unit, modifier: Modifier = Modifier,
              pill: String = "", onDown: (() -> Unit)? = null, chips: List<String> = emptyList(), tabModifier: (String) -> Modifier = { Modifier }) {
    val count = tabs.size + 1
    val frs = remember(count) { List(count) { FocusRequester() } }
    var ix by remember { mutableIntStateOf(-1) }
    // After a switch made from the bar, the new screen's bar takes focus on its own tab so Left / Right keep going
    LaunchedEffect(Unit) {
        if (BarSwitch.pending) {
            BarSwitch.pending = false
            val me = tabs.indexOfFirst { it.key == current }
            if (me >= 0) repeat(6) { kotlinx.coroutines.delay(120); if (runCatching { frs[me].requestFocus() }.isSuccess) return@LaunchedEffect }
        }
    }
    Box(
        modifier.fillMaxWidth().chromeBar()
            .padding(start = Layout.TV_SIDE, end = Layout.TV_SIDE, top = Layout.TV_TOP, bottom = 6.dp)
            .heightIn(min = Layout.BAR)
            .menuRow({ ix }, { count }, onLeftEdge = onOpenRail?.let { open -> {
                SideMenu.rememberContent(frs.getOrNull(ix) ?: frs.getOrNull(0))
                open()
            } }, onMove = { n ->
                ix = n
                runCatching { frs.getOrNull(n)?.requestFocus() }
                // Moving onto Home / Movies / TV Shows / Live TV opens it right away, no OK needed
                val t = tabs.getOrNull(n)
                if (t != null && t.key != "search" && t.key != current) { BarSwitch.pending = true; t.onClick() }
            }, onDown = onDown)
            .onFocusChanged { if (!it.hasFocus) ix = -1 }
            .focusRestorer(),
        contentAlignment = Alignment.Center
    ) {
        // One row: logo, tabs, then the right cluster. The spacers keep the tabs clear of the language chips and the counts.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BlueyMark(size = 22.dp)
            Spacer(Modifier.weight(1f))
            Row(Modifier.helpAnchor("tabs"), horizontalArrangement = Arrangement.spacedBy(Layout.XS), verticalAlignment = Alignment.CenterVertically) {
                tabs.forEachIndexed { i, t ->
                    NavTab(t.label, t.onClick,
                        Modifier.focusRequester(frs[i]).onFocusChanged { if (it.isFocused) ix = i }.then(tabModifier(t.key)),
                        selected = t.key == current, icon = t.icon)
                }
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // The picked languages as one small chip (EN HI ...)
                if (chips.isNotEmpty()) Text(chips.take(6).joinToString(" "), color = Pal.Text2, fontSize = Ts.CAPTION.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Pal.Soft).padding(horizontal = 8.dp, vertical = 2.dp))
                // Loaded counts: three tiny lines that fit inside the bar's own height
                if (pill.isNotEmpty()) {
                    Column(Modifier.widthIn(max = 120.dp), horizontalAlignment = Alignment.End) {
                        pill.lines().take(3).forEach { l ->
                            Text(l, color = Pal.Dim, fontSize = 9.sp, lineHeight = 11.sp, maxLines = 1, overflow = TextOverflow.Clip)
                        }
                    }
                }
                Box(Modifier.helpAnchor("profile").focusRequester(frs[tabs.size]).onFocusChanged { if (it.hasFocus) ix = tabs.size }) {
                    AvatarButton(onProfile)
                }
            }
        }
    }
}

/** Two-letter chip for a language name ("English" is EN, "Hindi" is HI). */
fun langChip(name: String): String = when (name.lowercase()) {
    "english" -> "EN"; "hindi" -> "HI"; "tamil" -> "TA"; "telugu" -> "TE"; "malayalam" -> "ML"; "kannada" -> "KN"
    "punjabi" -> "PA"; "bengali" -> "BN"; "marathi" -> "MR"; "gujarati" -> "GU"; "urdu" -> "UR"; "arabic" -> "AR"
    "persian" -> "FA"; "turkish" -> "TR"; "spanish" -> "ES"; "portuguese" -> "PT"; "french" -> "FR"; "german" -> "DE"
    "italian" -> "IT"; "dutch" -> "NL"; "polish" -> "PL"; "russian" -> "RU"; "korean" -> "KO"; "japanese" -> "JA"
    "chinese" -> "ZH"; "thai" -> "TH"; "other" -> "··"
    else -> name.take(2).uppercase()
}

/** Asks "Exit Bluey?" (account menu, Options, and the TV side menu all use the same confirm). */
fun exitApp(ctx: Context) {
    AppExit.show()
}

/** Really leaves the app. Only the Exit button on the confirm dialog calls this. */
fun finishApp(ctx: Context) {
    var c: Context? = ctx
    while (c is ContextWrapper) {
        if (c is Activity) { c.finishAndRemoveTask(); return }
        c = c.baseContext
    }
}

/**
 * D-pad rules inside one home row (1.91). Plain functions so they can be unit-tested.
 * Left on the first card goes to the side menu (TV) and Right on the last card (the "See all" tile when there is one)
 * stays put: focus never jumps to another row at a row's ends. Up / Down are left to the page.
 */
object RowNav {
    enum class Action { NONE, STAY, TO_MENU }

    fun onKey(index: Int, count: Int, dir: TabNav.Dir, hasMenu: Boolean): Action {
        if (index < 0 || count <= 0) return Action.NONE
        return when (dir) {
            // Left opens the side menu only on the leftmost card; other cards use the default move
            TabNav.Dir.LEFT -> if (index == 0) (if (hasMenu) Action.TO_MENU else Action.STAY) else Action.NONE
            TabNav.Dir.RIGHT -> if (index >= count - 1) Action.STAY else Action.NONE
            else -> Action.NONE
        }
    }
}

/**
 * Left / Right on the Home / Movies / TV Shows hero (1.99.7).
 * [button] is 0 for Play (leftmost), then More info, Watchlist; -1 means the billboard itself is focused.
 * Left moves between buttons, or to the previous hero slide when the billboard is focused and not
 * on the first slide; the side menu opens only from the leftmost element (Play, or the first slide).
 */
object HeroNav {
    enum class Action { NONE, MOVE, PREV_SLIDE, NEXT_SLIDE, TO_MENU }

    fun onLeft(button: Int, slide: Int, slides: Int, hasMenu: Boolean): Action = when {
        button > 0 -> Action.MOVE
        button == 0 -> if (hasMenu) Action.TO_MENU else Action.NONE
        slides > 1 && slide > 0 -> Action.PREV_SLIDE
        hasMenu -> Action.TO_MENU
        else -> Action.NONE
    }

    fun onRight(button: Int, buttons: Int, slide: Int, slides: Int): Action = when {
        button in 0 until (buttons - 1) -> Action.MOVE
        button >= 0 -> Action.NONE
        slides > 1 -> Action.NEXT_SLIDE
        else -> Action.NONE
    }
}

/** Entries of the TV side menu, top to bottom. */
enum class RailEntry(val label: String) { SEARCH("Search"), HOME("Home"), MOVIES("Movies"), SERIES("TV Shows"), LIVE("Live TV"), EXIT("Exit") }

object RailIcons {
    private fun icon(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes(path), fill = SolidColor(Color.White)).build()
    val Search = icon("search", "M15.5,14h-0.79l-0.28,-0.27C15.41,12.59 16,11.11 16,9.5 16,5.91 13.09,3 9.5,3S3,5.91 3,9.5 5.91,16 9.5,16c1.61,0 3.09,-0.59 4.23,-1.57l0.27,0.28v0.79l5,4.99L20.49,19l-4.99,-5zM9.5,14C7.01,14 5,11.99 5,9.5S7.01,5 9.5,5 14,7.01 14,9.5 11.99,14 9.5,14z")
    val Exit = icon("exit", "M10.09,15.59L11.5,17l5,-5 -5,-5 -1.41,1.41L12.67,11H3v2h9.67l-2.58,2.59zM19,3H5c-1.11,0 -2,0.9 -2,2v4h2V5h14v14H5v-4H3v4c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2V5c0,-1.1 -0.9,-2 -2,-2z")
    fun of(e: RailEntry): ImageVector = when (e) {
        RailEntry.SEARCH -> Search
        RailEntry.HOME -> NavIcons.Home
        RailEntry.MOVIES -> NavIcons.Movie
        RailEntry.SERIES -> NavIcons.Series
        RailEntry.LIVE -> NavIcons.Live
        RailEntry.EXIT -> Exit
    }
}

/**
 * Apple TV / Netflix-style focus pivot (1.99.3). The focused card stays at a fixed offset from the
 * leading edge (about 12 %, clamped to 10–15 %), and the row slides smoothly under it.
 * Near the list's ends scrolling simply stops (the list cannot go past its start or end).
 */
object FocusPivot {
    const val RATIO = 0.12f
    const val MIN_RATIO = 0.10f
    const val MAX_RATIO = 0.15f
    const val SCROLL_MS = Motion.SCROLL_MS
    /** Focused poster / channel-tile scale on TV rows. */
    const val CARD_SCALE = 1.08f

    fun pivotPx(viewport: Float, ratio: Float = RATIO): Float {
        if (viewport <= 0f) return 0f
        return viewport * ratio.coerceIn(MIN_RATIO, MAX_RATIO)
    }

    /** Rect (along one axis) the parent list should bring into view: [start] - [pivot] … that + [viewport]. */
    fun span(start: Float, pivot: Float, viewport: Float): Pair<Float, Float> = (start - pivot) to (start - pivot + viewport)

    /** Pixels the list should scroll so the item whose viewport offset is [itemOffset] lands at [pivot]. */
    fun scrollBy(itemOffset: Float, pivot: Float): Float = itemOffset - pivot

    fun offsetOf(state: LazyListState, index: Int): Float? =
        state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.offset?.toFloat()

    fun offsetOfKey(state: LazyListState, key: Any): Float? =
        state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.offset?.toFloat()
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun Modifier.pivotInList(
    vertical: Boolean,
    state: LazyListState,
    index: () -> Int = { -1 },
    key: Any? = null,
    ratio: Float = FocusPivot.RATIO,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    val job = remember(state) { arrayOfNulls<Job>(1) }
    // A row re-centres the page once, when focus enters it. Moving sideways inside it must not move the page again.
    val entered = remember(key) { booleanArrayOf(false) }
    fun viewport(): Int {
        val s = state.layoutInfo.viewportSize
        return if (vertical) s.height else s.width
    }
    fun itemOffset(): Float? = if (key != null) FocusPivot.offsetOfKey(state, key) else FocusPivot.offsetOf(state, index())
    fun runScroll() {
        val vp = viewport()
        val src = itemOffset() ?: return
        val d = FocusPivot.scrollBy(src, FocusPivot.pivotPx(vp.toFloat(), ratio))
        if (kotlin.math.abs(d) < 1f) return
        job[0]?.cancel()
        job[0] = scope.launch {
            runCatching { state.animateScrollBy(d, Motion.scrollSpec()) }
        }
    }
    val responder = remember(vertical, state, ratio, key) {
        object : androidx.compose.foundation.relocation.BringIntoViewResponder {
            override fun calculateRectForParent(localRect: androidx.compose.ui.geometry.Rect): androidx.compose.ui.geometry.Rect {
                val vp = viewport().toFloat()
                if (vp <= 0f) return localRect
                val pivot = FocusPivot.pivotPx(vp, ratio)
                val (a, b) = FocusPivot.span(0f, pivot, vp)
                return if (vertical) androidx.compose.ui.geometry.Rect(localRect.left, a, localRect.right, b)
                else androidx.compose.ui.geometry.Rect(a, localRect.top, b, localRect.bottom)
            }
            override suspend fun bringChildIntoView(localRect: () -> androidx.compose.ui.geometry.Rect?) {
                if (vertical && entered[0]) return
                val vp = viewport()
                val src = itemOffset() ?: return
                val d = FocusPivot.scrollBy(src, FocusPivot.pivotPx(vp.toFloat(), ratio))
                if (kotlin.math.abs(d) < 1f) return
                job[0]?.cancel()
                // Same ScrollableState animation: a new focus (held key at 110 ms) cancels this and starts again,
                // so steps never queue up. After we settle at the pivot the parent list has nothing left to jump.
                try { state.animateScrollBy(d, Motion.scrollSpec()) }
                catch (e: CancellationException) { throw e }
            }
        }
    }
    this
        .onFocusChanged { f ->
            if (f.hasFocus || f.isFocused) { runScroll(); if (vertical) entered[0] = true } else entered[0] = false
        }
        .bringIntoViewResponder(responder)
}

/** The open Home / Movies / TV / Live screen reports its chrome so App-level Back can act on it. */
@Composable
fun MainBackSync(
    isTv: Boolean,
    railFocused: Boolean,
    topMenuFocused: Boolean,
    listState: LazyListState,
    closeRail: () -> Unit,
    focusTop: () -> Unit,
) {
    val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset <= 0
    SideEffect {
        MainBack.isTv = isTv
        MainBack.railFocused = railFocused
        MainBack.topMenuFocused = topMenuFocused
        MainBack.atTop = atTop
        MainBack.closeRail = closeRail
        MainBack.focusTop = focusTop
    }
    DisposableEffect(Unit) { onDispose { MainBack.reset() } }
}
