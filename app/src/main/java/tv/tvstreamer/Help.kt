package tv.tvstreamer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Help mode: bubbles that point at the real parts of the screen you are on, one after another. Turn it on from the
 * profile menu (any screen) or Settings. Each screen has its own steps; a step whose part is not on screen is skipped.
 */
object Help {
    var open by mutableStateOf(false)
    val anchors = mutableStateMapOf<String, Rect>()

    class Step(val anchor: String, val title: String, val body: String)

    private val top = listOf(
        Step("tabs", "Top menu", "Home, Movies, Series, Live TV and Search. Press Up from any list to reach it. Back twice also lands here."),
        Step("profile", "Profile and Help", "Switch profile, open Settings or turn Help mode on again for any screen.")
    )
    private val home = listOf(
        Step("hero", "Banner", "The title you are watching and titles from your watchlist take turns here. OK plays or resumes. Left and Right change the slide."),
        Step("row1", "Rows", "Press Down for Continue watching, favourites, AI picks and catalogs. Menu or hold OK on a title opens its options.")
    )
    private val catalog = listOf(
        Step("row1", "Rows", "Each row is a catalog. Menu or hold OK on a title for options, and hold OK on a row title to hide it.")
    )
    private val live = listOf(
        Step("rail", "Categories", "Left from the channel list comes here. Menu or hold OK on a category to hide, show or reorder it."),
        Step("langtabs", "Language tabs", "Rewind and Fast forward switch between languages. Each category is split by language."),
        Step("list", "Channels", "Move to preview a channel. OK plays it full screen. Double OK hides or shows it. Hold OK adds or removes a favourite. Menu opens options."),
        Step("preview", "Mini player and guide", "The channel you rest on plays here with its guide. Mute the mini player from the Menu."),
        Step("list", "Channel selector mode", "Menu on a channel, then Channel selector mode. Pick Only active, Only inactive or Show all. Hidden channels look dimmed.")
    )

    fun key(s: Screen): String = when (s) {
        is Screen.Home -> "home"
        is Screen.MoviesTab, is Screen.SeriesTab -> "catalog"
        is Screen.Live -> "live"
        else -> ""
    }

    fun steps(screenKey: String): List<Step> = when (screenKey) {
        "home" -> home + top
        "catalog" -> catalog + top
        "live" -> live + top
        else -> emptyList()
    }

    fun start() { open = true }
}

/** Marks a part of the screen that Help mode can point at. */
fun Modifier.helpAnchor(id: String): Modifier = composed {
    DisposableEffect(id) { onDispose { Help.anchors.remove(id) } }
    onGloballyPositioned { c -> val r = c.boundsInRoot(); if (Help.anchors[id] != r) Help.anchors[id] = r }
}

@Composable
fun HelpOverlay(screenKey: String, onDone: () -> Unit) {
    val all = remember(screenKey) { Help.steps(screenKey) }
    val avail = all.filter { Help.anchors[it.anchor] != null }
    var i by remember(screenKey) { mutableIntStateOf(0) }
    var stamp by remember { mutableIntStateOf(0) }
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
    // Nothing to point at on this screen (not laid out after a moment): close quietly
    LaunchedEffect(avail.isEmpty()) { if (avail.isEmpty()) { delay(900); if (Help.steps(screenKey).none { Help.anchors[it.anchor] != null }) onDone() } }
    val last = (avail.size - 1).coerceAtLeast(0)
    val ix = i.coerceIn(0, last)
    fun go(n: Int) { if (n > last) onDone() else { i = n.coerceAtLeast(0); stamp++ } }
    LaunchedEffect(ix, stamp, avail.size) { if (avail.isNotEmpty() && ix < last) { delay(9000); go(ix + 1) } }
    BackHandler { onDone() }
    val step = avail.getOrNull(ix) ?: return Box(Modifier.fillMaxSize().focusRequester(fr).focusable())
    val r = Help.anchors[step.anchor] ?: return
    val d = LocalDensity.current
    val cfg = LocalConfiguration.current
    val sw = cfg.screenWidthDp.dp; val sh = cfg.screenHeightDp.dp
    fun px(v: Float): Dp = with(d) { v.toDp() }
    val pad = 6.dp
    val bubbleW = 330.dp
    val cx = px(r.center.x)
    val bx = (cx - bubbleW / 2).coerceIn(12.dp, (sw - bubbleW - 12.dp).coerceAtLeast(12.dp))
    val arrowX = (cx - bx - 7.dp).coerceIn(18.dp, bubbleW - 32.dp)
    val below = r.center.y < with(d) { sh.toPx() } / 2f
    val accent = Pal.Accent
    Box(Modifier.fillMaxSize().clickable { go(ix + 1) }.focusRequester(fr).focusable()
        .onPreviewKeyEvent { e ->
            if (e.type == KeyEventType.KeyDown) when (e.key) {
                Key.DirectionRight, Key.DirectionDown, Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> go(ix + 1)
                Key.DirectionLeft, Key.DirectionUp -> go(ix - 1)
                Key.Back, Key.Escape -> onDone()
                else -> {}
            }
            true
        }) {
        // Dim everything except the part being explained
        Box(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawBehind {
            val p = pad.toPx()
            val tl = Offset(r.left - p, r.top - p); val sz = Size(r.width + 2 * p, r.height + 2 * p)
            drawRect(Color.Black.copy(alpha = 0.66f))
            drawRoundRect(Color.Black, tl, sz, CornerRadius(16.dp.toPx()), blendMode = BlendMode.Clear)
            drawRoundRect(accent, tl, sz, CornerRadius(16.dp.toPx()), style = Stroke(2.5.dp.toPx()))
        })
        val gap = 14.dp
        val bubble: @Composable () -> Unit = {
            Box {
                Box(Modifier.offset(x = arrowX, y = if (below) (-7).dp else 0.dp).align(if (below) Alignment.TopStart else Alignment.BottomStart)
                    .then(if (below) Modifier else Modifier.offset(y = 7.dp)).size(14.dp).rotate(45f).background(Pal.Surface))
                Column(Modifier.width(bubbleW).clip(RoundedCornerShape(Radii.panel)).background(Pal.Surface).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Label("${ix + 1} / ${avail.size}", Ts.CAPTION, Pal.Dim)
                    Label(step.title, Ts.HEAD, Pal.Text)
                    Label(step.body, Ts.SECONDARY, Pal.Text, maxLines = 6)
                    Label("OK: next    Left: back    Back: close", Ts.CAPTION, Pal.Accent)
                }
            }
        }
        if (below) Box(Modifier.offset(x = bx, y = px(r.bottom) + pad + gap)) { bubble() }
        else Box(Modifier.offset(x = bx).height((px(r.top) - pad - gap).coerceAtLeast(40.dp)).width(bubbleW), contentAlignment = Alignment.BottomStart) { bubble() }
    }
}
