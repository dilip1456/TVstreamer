@file:OptIn(ExperimentalFoundationApi::class)

package tv.tvstreamer

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.media3.ui.AspectRatioFrameLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val WARN get() = Pal.Warn
private val DIM get() = Pal.Dim

/** Shared corner radii so every screen uses the same card / row / panel shapes. */
object Radii {
    val row = 14.dp
    val card = 14.dp
    val poster = 14.dp
    val panel = 20.dp
    val field = 14.dp
    val pill = 50
}

/** Focusable, D-pad friendly: the same soft gold glow as posters and settings. Menu or long-press fires onMenu. */
fun Modifier.tv(onClick: () -> Unit, onMenu: (() -> Unit)? = null, onFocus: (() -> Unit)? = null): Modifier =
    this.focusCard(onClick, onMenu, onFocus, scale = 1.02f, shape = RoundedCornerShape(Radii.row))

@Composable
fun Label(text: String, size: Int = Ts.ROW, color: Color = Pal.Text, modifier: Modifier = Modifier, maxLines: Int = 1) {
    FitText(text, color = color, fontSize = size.sp, maxLines = maxLines, modifier = modifier)
}

@Composable
fun Row1(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, onMenu: (() -> Unit)? = null, onFocus: (() -> Unit)? = null) {
    Box(modifier.fillMaxWidth().tv(onClick, onMenu, onFocus).padding(horizontal = 12.dp, vertical = Ts.MENU_PAD)) {
        Label(text, Ts.ROW, maxLines = 3)
    }
}



fun groupCategories(cats: List<Cat>): Map<String, List<Cat>> {
    val order = listOf("English", "Indian", "Spanish", "Portuguese", "French", "Arabic", "Asian", "European", "African", "Adult", "Other")
    val map = mutableMapOf<String, MutableList<Cat>>()
    for (c in cats) {
        val t = c.title.uppercase()
        val g = when {
            "ADULT" in t || "XXX" in t || "18+" in t || "PORN" in t || "EROTIC" in t || "SEXY" in t -> "Adult"
            "ENGLISH" in t || "UK" in t || "USA" in t || "US " in t || "CANADA" in t || "AUSTRALIA" in t -> "English"
            "HINDI" in t || "KANNADA" in t || "TAMIL" in t || "TELUGU" in t || "MALAYALAM" in t ||
            "PUNJABI" in t || "BENGALI" in t || "MARATHI" in t || "GUJARATI" in t || "INDIAN" in t || "INDIA" in t -> "Indian"
            "SPANISH" in t || "ESPAÑOL" in t || "MEXICO" in t || "ARGENTINA" in t || "COLOMBIA" in t ||
            "CHILE" in t || "PERU" in t || "ECUADOR" in t || "PARAGUAY" in t -> "Spanish"
            "PORTUGUESE" in t || "BRASIL" in t || "BRAZIL" in t || "PORTUGAL" in t -> "Portuguese"
            "FRENCH" in t || "FRANCE" in t -> "French"
            "ARABIC" in t || "ARAB" in t -> "Arabic"
            "CHINESE" in t || "JAPAN" in t || "KOREA" in t || "FILIPINO" in t || "THAI" in t || "VIET" in t -> "Asian"
            "POLISH" in t || "GERMAN" in t || "ITALIAN" in t || "DUTCH" in t || "RUSSIAN" in t || "TURK" in t || "GREEK" in t -> "European"
            "AFRICAN" in t || "AFRICA" in t -> "African"
            else -> "Other"
        }
        map.getOrPut(g) { mutableListOf() }.add(c)
    }
    return order.filter { it in map }.associateWith { map[it]!! }
}

@Composable
fun ChannelCard(ch: Item, fav: Boolean, onClick: () -> Unit, onMenu: () -> Unit) {
    // Same look as Live TV: rounded logo tile, number badge, readable name
    Box(Modifier.width(150.dp)) { LiveTile(ch, fav, false, LocalPicked.current?.contains(ch.key) == true, rememberIsTv(), onClick, onMenu) }
}


@Composable
fun SettingField(label: String, value: String, password: Boolean = false, multiLine: Boolean = false, onChange: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val tv = rememberIsTv()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Label(label, Ts.SECONDARY, DIM, maxLines = 3)
        // TV: the keyboard opens only on OK / click, never because focus moved here (KeyboardGate)
        KeyboardGate(Modifier.fillMaxWidth()) { inner ->
            TextField(
                value = value,
                onValueChange = onChange,
                singleLine = !multiLine || password,
                maxLines = if (multiLine && !password) 3 else 1,
                visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                // "Done" on the keyboard closes it and moves focus on (no separate hide-keyboard button; Back also closes it)
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = {
                    keyboard?.hide(); focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Down)
                }),
                modifier = inner.fillMaxWidth().heightIn(min = if (tv) 64.dp else 56.dp),
                colors = androidx.compose.material3.TextFieldDefaults.colors(
                    focusedContainerColor = Pal.FieldFocus,
                    unfocusedContainerColor = Pal.Field,
                    focusedTextColor = Pal.Text,
                    unfocusedTextColor = Pal.Text
                ),
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = Ts.ROW.sp),
                placeholder = { Text("Tap to enter", color = DIM, fontSize = Ts.ROW.sp) }
            )
        }
    }
}


/** A text field with a link button: side by side on TV, stacked on a phone so the field keeps its full width. */
@Composable
fun FieldWithLink(field: @Composable () -> Unit, button: String, onClick: () -> Unit) {
    if (AppUi.phoneNav) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { field(); PillButton(button, onClick) }
    else Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { field() }
        PillButton(button, onClick)
    }
}

const val TMDB_KEY_URL = "https://www.themoviedb.org/settings/api"
const val OMDB_KEY_URL = "https://www.omdbapi.com/apikey.aspx"

/** Opens [url] in a browser; false when the device has none (common on Fire TV). Never throws. */
fun openUrl(ctx: android.content.Context, url: String): Boolean = try {
    val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    ctx.startActivity(i); true
} catch (e: Exception) { false }

/** "1,234 titles · refreshed today 09:12 · next automatic refresh in about 24 h", with progress while loading. */
fun libraryStatus(repo: Repo): String {
    val lib = repo.lib
    lib.version
    val parts = mutableListOf<String>()
    if (lib.hasData) parts += "%,d titles saved on this device (only your languages)".format(lib.size)
    val t = lib.refreshedAt
    parts += if (t > 0) "last refreshed " + whenText(t) else if (lib.hasData) "not fully refreshed yet" else "not loaded yet"
    if (lib.loading) parts += if (lib.total > 0) "loading ${lib.done} of ${lib.total} pages" else "refreshing…"
    else if (t > 0) parts += "checks for new titles after ${repo.store.catalogRefreshHours} h or on the first launch of the day"
    parts += lib.indexText()
    if (lib.stopped) parts += "loading stopped"
    if (lib.note.isNotEmpty()) parts += lib.note
    return parts.joinToString(" · ")
}

fun whenText(t: Long): String {
    val d = java.util.Calendar.getInstance().apply { timeInMillis = t }
    val now = java.util.Calendar.getInstance()
    val hm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(t))
    val sameDay = d.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) && d.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)
    return if (sameDay) "today $hm" else java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(t))
}

/**
 * A TV menu row: Left / Right always stay inside the bar (moving to the neighbour via [onMove]),
 * instead of letting Compose's 2D focus search drop down into the page. Down is not consumed.
 * [index] is the focused item (-1: none).
 */
fun Modifier.menuRow(index: () -> Int, count: () -> Int, onLeftEdge: (() -> Unit)? = null, onMove: (Int) -> Unit = {},
                    onDown: (() -> Unit)? = null): Modifier = onPreviewKeyEvent {
    if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    val i = index()
    if (i < 0) return@onPreviewKeyEvent false
    val dir = when (it.key) {
        Key.DirectionLeft -> TabNav.Dir.LEFT
        Key.DirectionRight -> TabNav.Dir.RIGHT
        Key.DirectionUp -> TabNav.Dir.UP
        Key.DirectionDown -> TabNav.Dir.DOWN
        else -> return@onPreviewKeyEvent false
    }
    // 1.99: Left on the leftmost tab opens the TV side menu (when the screen has one)
    if (TabNav.opensRail(i, dir, onLeftEdge != null)) { onLeftEdge?.invoke(); return@onPreviewKeyEvent true }
    // Down leaves the bar for content (hero, first row, or a focusable placeholder while loading)
    if (dir == TabNav.Dir.DOWN) {
        if (onDown != null) { onDown(); return@onPreviewKeyEvent true }
        return@onPreviewKeyEvent false
    }
    val next = TabNav.move(i, count(), dir)
    if (next != i && next != TabNav.CONTENT) onMove(next)
    true
}

/**
 * One type scale for the whole app (1.56): every list, menu, panel and setting uses these sizes, so text looks the same
 * everywhere. TITLE: screen titles; HEAD: section headers; ROW: list rows and menu entries; SECONDARY: counts, numbers,
 * supporting text; CAPTION: tags and hints.
 */
object Ts {
    const val TITLE = 22
    const val HEAD = 14
    const val ROW = 15
    const val SECONDARY = 13
    const val CAPTION = 11
    /** Featured title on the hero / details banner only. */
    const val DISPLAY = 28
    val ROW_PAD = 6.dp
    val ROW_PAD_TV = 7.dp
    val MENU_PAD = 7.dp
}

/**
 * 2.12.3: a label that never ends in "...": same size for every item (no shrinking, so rows stay consistent); a text that
 * does not fit [maxLines] wraps onto one more line instead of being cut. Poster captions do not use this: they reserve two lines for every card.
 */
@Composable
fun FitText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    fontWeight: androidx.compose.ui.text.font.FontWeight? = null,
    fontStyle: androidx.compose.ui.text.font.FontStyle? = null,
    letterSpacing: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    lineHeight: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    textAlign: androidx.compose.ui.text.style.TextAlign? = null,
    maxLines: Int = 1
) {
    var extra by androidx.compose.runtime.remember(text, fontSize) { androidx.compose.runtime.mutableStateOf(false) }
    Text(
        text, modifier = modifier, color = color, fontSize = fontSize, fontWeight = fontWeight, fontStyle = fontStyle,
        letterSpacing = letterSpacing, lineHeight = lineHeight, textAlign = textAlign,
        maxLines = if (extra) maxLines + 1 else maxLines,
        overflow = TextOverflow.Clip,
        onTextLayout = { r -> if (r.hasVisualOverflow && !extra) extra = true }
    )
}
