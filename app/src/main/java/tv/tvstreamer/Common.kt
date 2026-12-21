@file:OptIn(ExperimentalFoundationApi::class)

package tv.tvstreamer

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.ImageRequest
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** App colours (Netflix-like dark theme). */
/** App theme: "dark" (default), "light" or "system". Saved in Store ("theme", synced) and applied app-wide. */
object Theme {
    var mode by mutableStateOf("dark")
    /** System dark mode, updated by the activity. */
    var systemDark by mutableStateOf(true)
    /** The full-screen player is always dark. */
    var forceDark by mutableStateOf(false)
    val dark: Boolean get() = forceDark || when (mode) { "light" -> false; "system" -> systemDark; else -> true }
    val label: String get() = when (mode) { "light" -> "Light"; "system" -> "System"; else -> "Dark" }
    fun next(m: String) = when (m) { "dark" -> "light"; "light" -> "system"; else -> "dark" }
}

/**
 * Brand palette (1.99): the only place the brand hues live. Every screen reads them through [Pal] (and the
 * MaterialTheme colour scheme built from it in [AppTheme]), so a rebrand is a palette swap here plus the logo drawables.
 */
object Brand {
    /** Main brand hue (Bluey blue #1E7AED): highlights, selected states, primary buttons. */
    const val PRIMARY = 0xFF1E7AED
    /** Brand hue for text on a light background (darker so it stays readable). */
    const val PRIMARY_ON_LIGHT = 0xFF0B4FA8
    /** Soft light blue (#B7DBFF): favourite star, search hint, secondary highlights. */
    const val ACCENT = 0xFFB7DBFF
    /** Focus ring around the focused card / button (#5CB6FF). */
    const val FOCUS = 0xFF5CB6FF
    /** Soft blue glow behind the logo (splash / loader). */
    const val GLOW = 0xFF3D9BFF
    /** Call-to-action fill (Play, primary buttons, progress): the brand blue. */
    const val ACTION = PRIMARY
    /** LIVE badge only: the one place red stays, because "live" reads as red on every TV app. */
    const val LIVE = 0xFFE5484D
    /** App background (#071018), raised surfaces (#0E1C2C) and main text (#F4F8FC) in the dark theme. */
    const val BG = 0xFF071018
    const val SURFACE = 0xFF0E1C2C
    const val CARD = 0xFF142536
    const val TEXT = 0xFFF4F8FC
    /** Dark tint of the brand hue (top-of-page wash, focused row fill). */
    const val WASH = 0xFF0A1A2C
    const val FOCUS_FILL_DARK = 0xFF15304D
    const val FOCUS_FILL_LIGHT = 0xFFDCEBFF
    const val CHIP_DARK = 0xFF1B4A80
    const val CHIP_LIGHT = 0xFFC4DEFF
}

/** Colours for the current theme. Video / poster overlays keep fixed dark colours. */
object Pal {
    private fun pick(dark: Long, light: Long) = Color(if (Theme.dark) dark else light)
    val Bg get() = pick(Brand.BG, 0xFFF4F7FB)
    val Surface get() = pick(Brand.SURFACE, 0xFFFFFFFF)
    val Card get() = pick(Brand.CARD, 0xFFE3EAF3)
    val Accent = Color(Brand.ACTION)
    /** Brand colour: focus borders and highlights. */
    val Primary = Color(Brand.PRIMARY)
    /** Brand colour for text (darker in light mode so it stays readable). */
    val PrimaryText get() = pick(0xFF5CB6FF, Brand.PRIMARY_ON_LIGHT)
    val Glow = Color(Brand.GLOW)
    val Highlight = Color(Brand.ACCENT)
    /** LIVE badge red. */
    val Live = Color(Brand.LIVE)
    /** Faint brand-tinted outline for panels and bars. */
    val Outline = Color(Brand.PRIMARY).copy(alpha = 0.16f)
    /** Focused menu tab / side-menu / settings / list row: brand-blue pill with light text (same in both themes). */
    val FocusPill = Color(Brand.PRIMARY)
    val OnFocusPill = Color(0xFFF4F8FC)
    /** Dimmed backdrop behind dialogs and menus. */
    val Scrim = Color(0xB3000000)
    val Focus = Color(Brand.FOCUS)
    val Dim get() = pick(0xFF9AA8BA, 0xFF52606F)
    val Warn get() = pick(0xFFFFB74D, 0xFFA04F00)
    val Error get() = pick(0xFFFF8A80, 0xFFC62828)
    /** Main text, secondary text, descriptions. */
    val Text get() = pick(Brand.TEXT, 0xFF0E1620)
    val Text2 get() = pick(0xFFDCE4EE, 0xFF26303C)
    val Desc get() = pick(0xFFD6DEE8, 0xFF36414E)
    /** Subtle fills for rows / buttons. */
    val Soft get() = pick(0x22FFFFFF, 0x12000000)
    val Soft2 get() = pick(0x33FFFFFF, 0x1C000000)
    val Selected get() = pick(0xFF22384F, 0xFFD3E2F3)
    val Field get() = pick(0xFF12243A, 0xFFE8EEF5)
    val FieldFocus get() = pick(0xFF183048, 0xFFDDE7F2)
    val Row get() = pick(0xFF12243A, 0xFFFFFFFF)
    val FocusBg get() = Color(Brand.PRIMARY).copy(alpha = 0.92f)
    val WarnBox get() = pick(0xFF2A1F1A, 0xFFFFEEDC)
    val ChipSel get() = pick(Brand.CHIP_DARK, Brand.CHIP_LIGHT)
    val Shimmer get() = pick(0xFF1F3550, 0xFFEAF0F7)
}

/**
 * App-wide MaterialTheme (1.99): colour scheme and type scale come from [Pal] / [Brand] and [Ts], so Material
 * components (text fields, progress bars, dialogs) pick up the same palette as the custom views.
 */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = Theme.dark
    val scheme = if (dark) androidx.compose.material3.darkColorScheme(
        primary = Pal.Primary, onPrimary = Color.White, secondary = Pal.Accent, onSecondary = Color.White,
        background = Pal.Bg, onBackground = Pal.Text, surface = Pal.Surface, onSurface = Pal.Text,
        surfaceVariant = Pal.Card, onSurfaceVariant = Pal.Dim, outline = Pal.Outline, error = Pal.Error, scrim = Pal.Scrim
    ) else androidx.compose.material3.lightColorScheme(
        primary = Pal.PrimaryText, onPrimary = Color.White, secondary = Pal.Accent, onSecondary = Color.White,
        background = Pal.Bg, onBackground = Pal.Text, surface = Pal.Surface, onSurface = Pal.Text,
        surfaceVariant = Pal.Card, onSurfaceVariant = Pal.Dim, outline = Pal.Outline, error = Pal.Error, scrim = Pal.Scrim
    )
    fun st(size: Int, w: FontWeight) = androidx.compose.ui.text.TextStyle(fontSize = size.sp, fontWeight = w)
    val type = androidx.compose.material3.Typography(
        displaySmall = st(Ts.DISPLAY, FontWeight.Bold),
        headlineSmall = st(Ts.TITLE, FontWeight.Bold),
        titleMedium = st(Ts.HEAD, FontWeight.SemiBold),
        bodyLarge = st(Ts.ROW, FontWeight.Normal),
        bodyMedium = st(Ts.SECONDARY, FontWeight.Normal),
        labelSmall = st(Ts.CAPTION, FontWeight.Medium)
    )
    androidx.compose.material3.MaterialTheme(colorScheme = scheme, typography = type, content = content)
}

/** True on Fire TV / Android TV (or a large screen), false on phones. */
@Composable
fun rememberIsTv(): Boolean {
    val ctx = LocalContext.current
    return remember { isTvDevice(ctx) }
}

fun isTvDevice(ctx: Context): Boolean {
    val cfg = ctx.resources.configuration
    val tvMode = (cfg.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
    val leanback = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        ctx.packageManager.hasSystemFeature("amazon.hardware.fire_tv")
    return tvMode || leanback || cfg.smallestScreenWidthDp >= 600
}

/**
 * Focusable + clickable card for D-pad and touch: grows and gets a soft blue focus ring when focused.
 * Long press or the remote's Menu key fires onMenu. No blur / drop-shadow (cheap on Fire TV).
 */
fun Modifier.focusCard(
    onClick: () -> Unit,
    onMenu: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
    scale: Float = 1.06f,
    shape: Shape = RoundedCornerShape(14.dp),
    onDoubleTap: (() -> Unit)? = null
): Modifier = composed {
    var f by remember { mutableStateOf(false) }
    val s by animateFloatAsState(if (f) scale else 1f, Motion.focusSpec(), label = "focusScale")
    val ring by animateFloatAsState(if (f) 1f else 0f, Motion.focusSpec(), label = "focusRing")
    this
        .popupOpener()
        .onFocusChanged { if (it.isFocused != f) { f = it.isFocused; if (f) onFocused?.invoke() } }
        .graphicsLayer { scaleX = s; scaleY = s }
        .focusRing(ring, shape)
        .clip(shape)
        .onKeyEvent { e ->
            if (onMenu != null && e.type == KeyEventType.KeyUp && e.key == Key.Menu) { onMenu(); true } else false
        }
        .combinedClickable(onClick = onClick, onLongClick = onMenu, onDoubleClick = onDoubleTap)
}

/** The app's one focus look (1.99.7): a soft brand glow plus a crisp ring. [amount] 0 = none … 1 = focused. */
fun Modifier.focusRing(amount: Float, shape: Shape): Modifier =
    if (amount > 0.01f) this
        .border(8.dp, Pal.Glow.copy(alpha = 0.22f * amount), shape)
        .border(2.dp, Pal.Focus.copy(alpha = 0.95f * amount), shape)
    else this

/** Semi-transparent raised panel for menus and dialogs. Blur of the page behind is not applied to the
 *  panel's own text (that would look muddy); API 31+ devices can still use a frosted fill. */
fun Modifier.glassSurface(shape: Shape, alpha: Float = OverlayLook.PANEL_ALPHA): Modifier =
    this.clip(shape)
        .background(Pal.Surface.copy(alpha = OverlayLook.panelAlpha(alpha)))
        .border(1.dp, Color.White.copy(alpha = 0.12f), shape)

/** Thin floating top-bar wash: darker at the top, staying a readable dark tint through the bar's
 *  own height (where the tabs and labels actually sit) instead of fading to clear before it, then
 *  easing toward the page or hero below it. */
fun Modifier.chromeBar(): Modifier =
    this.background(
        Brush.verticalGradient(
            listOf(
                Pal.Bg.copy(alpha = (OverlayLook.BAR_ALPHA + 0.18f).coerceAtMost(0.92f)),
                Pal.Bg.copy(alpha = OverlayLook.BAR_ALPHA),
                Pal.Bg.copy(alpha = 0.55f),
                Pal.Bg.copy(alpha = 0.32f)
            )
        )
    )

/** Top menu tab (Netflix style): plain text; focused = soft light pill (animated), current tab = bold white. */
@Composable
fun NavTab(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false, icon: ImageVector? = null) {
    var f by remember { mutableStateOf(false) }
    val bg by androidx.compose.animation.animateColorAsState(if (f) Pal.FocusPill else Color.Transparent, Motion.colorSpec(), label = "tabBg")
    val fg by androidx.compose.animation.animateColorAsState(when { f -> Pal.OnFocusPill; selected -> Pal.Text; else -> Pal.Dim }, Motion.colorSpec(), label = "tabFg")
    Box(
        modifier.popupOpener()
            .onFocusChanged { f = it.isFocused }
            .clip(RoundedCornerShape(50))
            .background(bg)
            .combinedClickable(onClick = onClick)
            .semantics { contentDescription = text }
            .padding(horizontal = if (icon != null) 10.dp else 12.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        // Icon-only tab (Search): the label is read out but not drawn
        if (icon != null) androidx.compose.material3.Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
        else Text(text, color = fg, fontSize = Ts.HEAD.sp, fontWeight = if (selected || f) FontWeight.SemiBold else FontWeight.Medium,
            letterSpacing = 0.2.sp, maxLines = 1)
    }
}

/** Soft blue wash behind TV / catalog headers (static gradient, no blur). */
@Composable
fun CinematicWash(modifier: Modifier = Modifier) {
    if (!Theme.dark) return
    Box(
        modifier.fillMaxWidth().height(440.dp).background(
            Brush.verticalGradient(listOf(Color(Brand.WASH), Pal.Primary.copy(alpha = 0.08f), Color.Transparent))
        )
    )
}

/** One motion language for focus and transitions. Scroll is a 220 ms ease; focus scale / glow uses a spring. */
object Motion {
    const val MS = 180
    const val SCROLL_MS = 220
    fun <T> spec(): androidx.compose.animation.core.TweenSpec<T> = tween(MS, easing = FastOutSlowInEasing)
    fun <T> scrollSpec(): AnimationSpec<T> = tween(SCROLL_MS, easing = FastOutSlowInEasing)
    fun <T> focusSpec(): AnimationSpec<T> = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)
    fun colorSpec(): androidx.compose.animation.core.TweenSpec<Color> = spec()
}

/** Compact pill / text button (the "Fix match" style) with a filled light-blue focus state. Used for every action button in the app. */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    selected: Boolean = false,
    size: Int = Ts.HEAD,
    compact: Boolean = false,
    onMenu: (() -> Unit)? = null,
    icon: ImageVector? = null
) {
    var f by remember { mutableStateOf(false) }
    val target = when {
        f -> Pal.FocusPill
        primary -> Pal.Accent
        selected -> Pal.Selected
        else -> Pal.Soft2
    }
    val bg by androidx.compose.animation.animateColorAsState(target, Motion.colorSpec(), label = "pillBg")
    val s by animateFloatAsState(if (f) 1.05f else 1f, Motion.spec(), label = "pillScale")
    Box(
        modifier
            .popupOpener()
            .onFocusChanged { f = it.isFocused }
            .graphicsLayer { scaleX = s; scaleY = s }
            .clip(RoundedCornerShape(50))
            .background(bg)
            .onKeyEvent { e -> if (onMenu != null && e.type == KeyEventType.KeyUp && e.key == Key.Menu) { onMenu(); true } else false }
            .combinedClickable(onClick = onClick, onLongClick = onMenu)
            .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = if (compact) 6.dp else 8.dp),
        contentAlignment = Alignment.Center
    ) {
        val fg = if (f) Pal.OnFocusPill else if (primary) Color.White else Pal.Text
        androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
            if (icon != null) androidx.compose.material3.Icon(icon, null, tint = fg, modifier = Modifier.size((size + 4).dp))
            FitText(text, color = fg, fontSize = size.sp,
                fontWeight = if (primary || selected) FontWeight.Bold else FontWeight.Medium)
        }
    }
}

/** Wrapping row of compact buttons (side by side, wraps onto the next line when narrow). */
@Composable
fun ButtonFlow(gapDp: Int = 8, content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content) { measurables, constraints ->
        val gap = gapDp.dp.roundToPx()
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

/** One shared Coil image loader: memory + 200 MB disk cache, MAG user agent. */
object Images {
    @Volatile private var loader: ImageLoader? = null
    fun get(ctx: Context): ImageLoader = loader ?: synchronized(this) {
        loader ?: ImageLoader.Builder(ctx.applicationContext)
            .okHttpClient {
                OkHttpClient.Builder()
                    // Posters often come from the portal's own server: a few at a time, not a burst per screen
                    .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 3 })
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", UA).build()) }
                    .build()
            }
            .memoryCache { MemoryCache.Builder(ctx.applicationContext).maxSizePercent(0.2).build() }
            .diskCache { DiskCache.Builder().directory(ctx.applicationContext.cacheDir.resolve("img")).maxSizeBytes(200L * 1024 * 1024).build() }
            .respectCacheHeaders(false)
            .crossfade(true)
            .build().also { loader = it }
    }

    /** Wipe Coil memory and disk caches (used on Clear & reload / provider switch). */
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun clear(ctx: Context) {
        runCatching {
            val l = loader ?: get(ctx)
            l.memoryCache?.clear()
            l.diskCache?.clear()
        }
        runCatching { ctx.applicationContext.cacheDir.resolve("img").deleteRecursively() }
    }

    /** 2.12: fetch posters into the disk cache before they scroll into view (not decoded, so no memory or UI cost). */
    fun prefetch(ctx: Context, urls: List<String>) {
        val l = get(ctx)
        urls.asSequence().filter { it.isNotBlank() }.distinct().forEach { u ->
            l.enqueue(ImageRequest.Builder(ctx.applicationContext).data(u)
                .memoryCachePolicy(coil.request.CachePolicy.DISABLED).size(coil.size.Size(320, 480)).build())
        }
    }
}

/**
 * Poster / backdrop / logo with a coloured initials card underneath: it shows while loading,
 * and stays when the portal has no image or the image fails.
 */
@Composable
fun Poster(url: String, title: String, modifier: Modifier = Modifier, fit: ContentScale = ContentScale.Crop, initialsSize: Int = 26, decode: Int = 0) {
    val ctx = LocalContext.current
    val hue = ((title.hashCode() and 0x7FFFFFFF) % 360).toFloat()
    Box(
        modifier.background(Brush.linearGradient(listOf(Color.hsl(hue, 0.45f, 0.30f), Color.hsl((hue + 40) % 360, 0.45f, 0.14f)))),
        contentAlignment = Alignment.Center
    ) {
        if (initialsSize > 1) Text(
            title.split(" ", "-", ":").filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }.uppercase(),
            color = Pal.Text.copy(alpha = 0.8f), fontSize = initialsSize.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center
        )
        if (url.isNotBlank()) {
            val req = remember(url, decode) {
                ImageRequest.Builder(ctx).data(url).crossfade(150).also { b ->
                    if (decode > 0) b.size(decode)
                }.build()
            }
            AsyncImage(model = req, imageLoader = Images.get(ctx), contentDescription = title,
                contentScale = fit, modifier = Modifier.fillMaxSize())
        }
    }
}

/** Animated grey placeholder used while a row or grid is loading. */
fun Modifier.shimmer(): Modifier = composed {
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(-1f, 2f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "shimmerX")
    background(Brush.linearGradient(listOf(Pal.Card, Pal.Shimmer, Pal.Card), start = Offset(x * 500f, 0f), end = Offset(x * 500f + 500f, 500f)))
}

object Ic {
    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(addPathNodes(path), fill = SolidColor(Color.White))
            .build()

    val Play = icon("Play", "M8,5v14l11,-7z")
    val Check = icon("Check", "M9,16.17L4.83,12l-1.42,1.41L9,19 21,7l-1.41,-1.41z")
    val Add = icon("Add", "M19,13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z")
    val Restart = icon("Restart", "M12,5V1L7,6l5,5V7c3.31,0 6,2.69 6,6s-2.69,6 -6,6 -6,-2.69 -6,-6H4c0,4.42 3.58,8 8,8s8,-3.58 8,-8 -3.58,-8 -8,-8z")
    val Pause = icon("Pause", "M6,19h4V5H6v14zm8,-14v14h4V5h-4z")
    val Next = icon("Next", "M6,18l8.5,-6L6,6v12zM16,6v12h2V6h-2z")
    val Prev = icon("Prev", "M6,6h2v12H6zm3.5,6l8.5,6V6z")
    val Rewind = icon("Rewind", "M11,18V6l-8.5,6 8.5,6zm0.5,-6l8.5,6V6l-8.5,6z")
    val Forward = icon("Forward", "M4,18l8.5,-6L4,6v12zm9,-12v12l8.5,-6L13,6z")
    val Subtitles = icon("Subtitles", "M20,4H4c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V6c0,-1.1 -0.9,-2 -2,-2zM4,12h4v2H4v-2zm10,6H4v-2h10v2zm6,0h-4v-2h4v2zm0,-4H10v-2h10v2z")
    val Audio = icon("Audio", "M12,3v10.55c-0.59,-0.34 -1.27,-0.55 -2,-0.55 -2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4V7h4V3h-6z")
    val Aspect = icon("Aspect", "M19,12h-2v3h-3v2h5v-5zM7,9h3V7H5v5h2V9zm14,-6H3c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h18c1.1,0 2,-0.9 2,-2V5c0,-1.1 -0.9,-2 -2,-2zm0,16.01H3V4.99h18v14.02z")
    val Back = icon("Back", "M20,11H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20v-2z")
    val Star = icon("Star", "M12,17.27L18.18,21l-1.64,-7.03L22,9.24l-7.19,-0.61L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21z")
    val StarOutline = icon("StarOutline", "M22,9.24l-7.19,-0.62L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21 12,17.27 18.18,21l-1.63,-7.03L22,9.24zM12,15.4l-3.76,2.27 1,-4.28 -3.32,-2.88 4.38,-0.38L12,6.1l1.71,4.04 4.38,0.38 -3.32,2.88 1,4.28L12,15.4z")
    val More = icon("More", "M12,8c1.1,0 2,-0.9 2,-2s-0.9,-2 -2,-2 -2,0.9 -2,2 0.9,2 2,2zm0,2c-1.1,0 -2,0.9 -2,2s0.9,2 2,2 2,-0.9 2,-2 -0.9,-2 -2,-2zm0,6c-1.1,0 -2,0.9 -2,2s0.9,2 2,2 2,-0.9 2,-2 -0.9,-2 -2,-2z")
    // 1.68 player option bar
    val Eye = icon("Eye", "M12,4.5C7,4.5 2.73,7.61 1,12c1.73,4.39 6,7.5 11,7.5s9.27,-3.11 11,-7.5c-1.73,-4.39 -6,-7.5 -11,-7.5zM12,17c-2.76,0 -5,-2.24 -5,-5s2.24,-5 5,-5 5,2.24 5,5 -2.24,5 -5,5zm0,-8c-1.66,0 -3,1.34 -3,3s1.34,3 3,3 3,-1.34 3,-3 -1.34,-3 -3,-3z")
    val EyeOff = icon("EyeOff", "M12,7c2.76,0 5,2.24 5,5 0,0.65 -0.13,1.26 -0.36,1.83l2.92,2.92c1.51,-1.26 2.7,-2.89 3.43,-4.75 -1.73,-4.39 -6,-7.5 -11,-7.5 -1.4,0 -2.74,0.25 -3.98,0.7l2.16,2.16C10.74,7.13 11.35,7 12,7zM2,4.27l2.28,2.28 0.46,0.46C3.08,8.3 1.78,10.02 1,12c1.73,4.39 6,7.5 11,7.5 1.55,0 3.03,-0.3 4.38,-0.84l0.42,0.42L19.73,22 21,20.73 3.27,3 2,4.27zM7.53,9.8l1.55,1.55c-0.05,0.21 -0.08,0.43 -0.08,0.65 0,1.66 1.34,3 3,3 0.22,0 0.44,-0.03 0.65,-0.08l1.55,1.55c-0.67,0.33 -1.41,0.53 -2.2,0.53 -2.76,0 -5,-2.24 -5,-5 0,-0.79 0.2,-1.53 0.53,-2.2zm4.31,-0.78l3.15,3.15 0.02,-0.16c0,-1.66 -1.34,-3 -3,-3l-0.17,0.01z")
    val Channels = icon("Channels", "M3,13h2v-2H3v2zm0,4h2v-2H3v2zm0,-8h2V7H3v2zm4,4h14v-2H7v2zm0,4h14v-2H7v2zM7,7v2h14V7H7z")
    val Guide = icon("Guide", "M11.99,2C6.47,2 2,6.48 2,12s4.47,10 9.99,10C17.52,22 22,17.52 22,12S17.52,2 11.99,2zM12,20c-4.42,0 -8,-3.58 -8,-8s3.58,-8 8,-8 8,3.58 8,8 -3.58,8 -8,8zm0.5,-13H11v6l5.25,3.15 0.75,-1.23 -4.5,-2.67z")
    val Move = icon("Move", "M10,9h4V6h3l-5,-5 -5,5h3v3zm-1,1H6V7l-5,5 5,5v-3h3v-4zm14,2l-5,-5v3h-3v4h3v3l5,-5zm-9,3h-4v3H7l5,5 5,-5h-3v-3z")
    val VolumeUp = icon("VolumeUp", "M3,9v6h4l5,5V4L7,9H3zm13.5,3c0,-1.77 -1.02,-3.29 -2.5,-4.03v8.05c1.48,-0.73 2.5,-2.25 2.5,-4.02zM14,3.23v2.06c2.89,0.86 5,3.54 5,6.71s-2.11,5.85 -5,6.71v2.06c4.01,-0.91 7,-4.49 7,-8.77s-2.99,-7.86 -7,-8.77z")
    val VolumeOff = icon("VolumeOff", "M16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v2.21l2.45,2.45c0.03,-0.2 0.05,-0.41 0.05,-0.63zm2.5,0c0,0.94 -0.2,1.82 -0.54,2.64l1.51,1.51C20.63,14.91 21,13.5 21,12c0,-4.28 -2.99,-7.86 -7,-8.77v2.06c2.89,0.86 5,3.54 5,6.71zM4.27,3L3,4.27 7.73,9H3v6h4l5,5v-6.73l4.25,4.25c-0.67,0.52 -1.42,0.93 -2.25,1.18v2.06c1.38,-0.31 2.63,-0.95 3.69,-1.81L19.73,21 21,19.73l-9,-9L4.27,3zM12,4L9.91,6.09 12,8.18V4z")
    val Download = icon("Download", "M19,9h-4V3H9v6H5l7,7 7,-7zM5,18v2h14v-2H5z")
    // Live TV category icons
    val News = icon("News", "M19,3H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2V5c0,-1.1 -0.9,-2 -2,-2zm-5,14H7v-2h7v2zm3,-4H7v-2h10v2zm0,-4H7V7h10v2z")
    val Trophy = icon("Trophy", "M19,5h-2V3H7v2H5c-1.1,0 -2,0.9 -2,2v1c0,2.55 1.92,4.63 4.39,4.94 0.63,1.5 1.98,2.63 3.61,2.96V19H7v2h10v-2h-4v-3.1c1.63,-0.33 2.98,-1.46 3.61,-2.96C19.08,12.63 21,10.55 21,8V7c0,-1.1 -0.9,-2 -2,-2zM5,8V7h2v3.82C5.84,10.4 5,9.3 5,8zm14,0c0,1.3 -0.84,2.4 -2,2.82V7h2v1z")
    val Movie = icon("Movie", "M18,4l2,4h-3l-2,-4h-2l2,4h-3l-2,-4H8l2,4H7L5,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V4h-4z")
    val Face = icon("Face", "M11.99,2C6.47,2 2,6.48 2,12s4.47,10 9.99,10C17.52,22 22,17.52 22,12S17.52,2 11.99,2zM12,20c-4.42,0 -8,-3.58 -8,-8s3.58,-8 8,-8 8,3.58 8,8 -3.58,8 -8,8zm3.5,-9c0.83,0 1.5,-0.67 1.5,-1.5S16.33,8 15.5,8 14,8.67 14,9.5s0.67,1.5 1.5,1.5zm-7,0C9.33,11 10,10.33 10,9.5S9.33,8 8.5,8 7,8.67 7,9.5 7.67,11 8.5,11zm3.5,6.5c2.33,0 4.31,-1.46 5.11,-3.5H6.89c0.8,2.04 2.78,3.5 5.11,3.5z")
    val Globe = icon("Globe", "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM11,19.93c-3.95,-0.49 -7,-3.85 -7,-7.93 0,-0.62 0.08,-1.21 0.21,-1.79L9,15v1c0,1.1 0.9,2 2,2v1.93zm6.9,-2.54c-0.26,-0.81 -1,-1.39 -1.9,-1.39h-1v-3c0,-0.55 -0.45,-1 -1,-1H8v-2h2c0.55,0 1,-0.45 1,-1V7h2c1.1,0 2,-0.9 2,-2v-0.41c2.93,1.19 5,4.06 5,7.41 0,2.08 -0.8,3.97 -2.1,5.39z")
    val Info = icon("Info", "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zm1,15h-2v-6h2v6zm0,-8h-2V7h2v2z")
    val Heart = icon("Heart", "M12,21.35l-1.45,-1.32C5.4,15.36 2,12.28 2,8.5 2,5.42 4.42,3 7.5,3c1.74,0 3.41,0.81 4.5,2.09C13.09,3.81 14.76,3 16.5,3 19.58,3 22,5.42 22,8.5c0,3.78 -3.4,6.86 -8.55,11.54L12,21.35z")
    val Lock = icon("Lock", "M18,8h-1V6c0,-2.76 -2.24,-5 -5,-5S7,3.24 7,6v2H6c-1.1,0 -2,0.9 -2,2v10c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V10c0,-1.1 -0.9,-2 -2,-2zm-6,9c-1.1,0 -2,-0.9 -2,-2s0.9,-2 2,-2 2,0.9 2,2 -0.9,2 -2,2zm3.1,-9H8.9V6c0,-1.71 1.39,-3.1 3.1,-3.1 1.71,0 3.1,1.39 3.1,3.1v2z")
    val Fullscreen = icon("Fullscreen", "M7,14H5v5h5v-2H7v-3zm-2,-4h2V7h3V5H5v5zm12,7h-3v2h5v-5h-2v3zM14,5v2h3v3h2V5h-5z")
    val FullscreenExit = icon("FullscreenExit", "M5,16h3v3h2v-5H5v2zm3,-8H5v2h5V5H8v3zm6,11h2v-3h3v-2h-5v5zm2,-11V5h-2v5h5V8h-3z")
}


/** Puts text on the clipboard; true when it worked. */
fun copyText(ctx: android.content.Context, label: String, text: String): Boolean = runCatching {
    val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text)); true
}.getOrDefault(false)
