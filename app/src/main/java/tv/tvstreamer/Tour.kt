package tv.tvstreamer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Auto walkthrough: shows once on first launch, replay from Settings. */
object Tour {
    var open by mutableStateOf(false)

    class Step(val title: String, val body: String, val hint: String = "")

    val steps = listOf(
        Step("Welcome", "Move with the arrow keys. OK selects. Back goes up one level. This guide moves on by itself.", "Right: next   Left: previous   Back: close"),
        Step("Top menu", "Home, Movies, Series, Live TV and Search sit along the top. Press Up from any list until you reach it.", "Back twice also lands on the top menu"),
        Step("Home", "The big banner is the last title you watched. Press Down for Continue watching, favourites, AI picks and catalogs.", "Up from the first row returns to the banner"),
        Step("Options", "On any title or channel press Menu, or hold OK, to open its options.", "Menu or hold OK"),
        Step("Live TV", "Categories on the left, channels in the middle, guide on the right. Scrolling previews a channel in the mini player. OK plays it full screen.", "Left: categories. Rewind and Fast forward: language tabs"),
        Step("Favourites", "Hold OK on a channel to add it to Favourites or remove it. A star marks favourites, and the Favourites category sits at the top of the list.", "Hold OK: favourite"),
        Step("Hide a channel", "Press OK twice quickly on a channel to hide it. It works in normal mode too, and the list moves to the next channel.", "Double OK: hide or show"),
        Step("Channel selector mode", "Open a channel menu and choose Channel selector mode. A badge shows at the top while it is on.", "Double OK shows or hides a channel. The eye icon shows its state"),
        Step("Selector views", "In the menu pick Only active, Only inactive or Show all. Hidden channels look dimmed. Exit the mode to see active channels only.", "Double OK on a dimmed channel shows it again"),
        Step("Categories", "Highlight a category and press Menu to hide, show or reorder it. In reorder, Up and Down move it and OK saves the place.", "Menu or hold OK on a category"),
        Step("Back button", "Back once goes to the top of the list. Twice goes to the top menu. A third time asks to exit. It never jumps straight to Home.", ""),
        Step("All set", "Open this guide again any time from Settings, Walkthrough.", "Press OK to finish")
    )

    fun start() { open = true }
}

@Composable
fun TourOverlay(onDone: () -> Unit) {
    var i by remember { mutableIntStateOf(0) }
    var stamp by remember { mutableIntStateOf(0) }
    val fr = remember { FocusRequester() }
    val last = Tour.steps.lastIndex
    fun go(n: Int) { if (n > last) onDone() else { i = n.coerceAtLeast(0); stamp++ } }
    LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
    LaunchedEffect(i, stamp) { if (i < last) { delay(7000); go(i + 1) } }
    BackHandler { onDone() }
    val s = Tour.steps[i]
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.72f)).clickable { go(i + 1) }
        .focusRequester(fr).focusable()
        .onPreviewKeyEvent { e ->
            if (e.type == KeyEventType.KeyDown) {
                when (e.key) {
                    Key.DirectionRight, Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> go(i + 1)
                    Key.DirectionLeft -> go(i - 1)
                    Key.Back, Key.Escape -> onDone()
                    else -> {}
                }
            }
            true
        }, contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 560.dp).padding(24.dp).clip(RoundedCornerShape(Radii.panel)).background(Pal.Surface).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Label("${i + 1} / ${Tour.steps.size}", Ts.CAPTION, Pal.Dim)
            Label(s.title, Ts.TITLE, Pal.Text)
            Label(s.body, Ts.ROW, Pal.Text, maxLines = 6)
            if (s.hint.isNotEmpty()) Label(s.hint, Ts.SECONDARY, Pal.Accent, Modifier.clip(RoundedCornerShape(50)).background(Pal.Card).padding(horizontal = 12.dp, vertical = 5.dp), maxLines = 2)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.padding(top = 4.dp)) {
                Tour.steps.indices.forEach { k -> Box(Modifier.size(if (k == i) 18.dp else 7.dp, 7.dp).clip(RoundedCornerShape(50)).background(if (k == i) Pal.Accent else Pal.Dim.copy(alpha = 0.5f))) }
            }
        }
    }
}
