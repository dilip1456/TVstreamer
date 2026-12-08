package tv.tvstreamer

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color

sealed interface Screen {
    object Home : Screen
    object MoviesTab : Screen
    object SeriesTab : Screen
    object Live : Screen
    /** Classic Live TV list with show / hide, folders and ordering (TV browse links here). */
    object Search : Screen
    object Settings : Screen
    object Categories : Screen
    object Remote : Screen
    object Account : Screen
    /** Google account, portal and API keys: common to every profile. */
    object Common : Screen
    object Profile : Screen
    /** Language checklist for a tab ("movies" / "series"). */
    class Languages(val tab: String, val back: Screen) : Screen
    /** focusEp: episode key to open on (its season, focused) — from Continue watching. */
    class Detail(val item: Item, val back: Screen, val focusEp: String? = null) : Screen
    class Grid(val cat: Cat, val back: Screen) : Screen
    /** See all for a language / genre row. */
    class Pool(val tab: String, val lang: String, val genre: String, val title: String, val sort: String, val back: Screen) : Screen
    class Play(val list: List<Item>, val index: Int, val back: Screen) : Screen
    /** Tinder style swipe through a category / list (see Swipe). */
    class Swipe(val title: String, val back: Screen) : Screen
}

class MainActivity : ComponentActivity() {
    private lateinit var repo: Repo
    private var replaying = false
    private var downCode = -1
    private var downAt = 0L
    private var longFired = false

    /** Android 6 to 9 only: the saved settings and channel list copy in shared storage needs this (silent if refused). */
    private fun askStorageOnce() {
        if (android.os.Build.VERSION.SDK_INT !in 23..28) return
        runCatching {
            val perm = android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            if (checkSelfPermission(perm) != android.content.pm.PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(perm), 41)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StartupTiming.markStart()
        CrashNote.install(applicationContext)
        askStorageOnce()
        val ps = ProfileStore(applicationContext)
        // The picker opens every time the app starts (and from Switch profile)
        AppUi.switchProfile = { ProfileGate.current = null; ProfileGate.skipAuto = true; recreate() }
        // Open the last used profile straight away (a PIN is asked once per device; not after Switch profile)
        if (ProfileGate.current == null && !ProfileGate.skipAuto) ps.get(ps.last)?.takeIf { !it.hasPin || ps.trusted(it.id) }?.let { ProfileGate.current = it.id }
        ProfileGate.current?.let { startProfile(it) }
        AppUi.phoneNav = !isLeanback(this)
        AppUi.quickFav = { i ->
            if (::repo.isInitialized) { repo.toggleFav(i); toast(this, repo.favMessage(i)) }
        }
        // Phone / tablet: keep browsing in portrait. The player may switch to landscape; it restores portrait on exit.
        if (!isLeanback(this)) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            AppTheme {
                Theme.systemDark = androidx.compose.foundation.isSystemInDarkTheme()
                var open by remember { mutableStateOf(ProfileGate.current) }
                val id = open
                if (id == null) ProfilePicker(ps, onCommon = { startProfile(ProfileIds.MAIN); repo }) { picked -> ProfileGate.current = picked; startProfile(picked); open = picked }
                else {
                    // The hidden profile closes itself after 10 minutes without a key press
                    if (id == ProfileIds.ADULT) LaunchedEffect(Unit) {
                        while (true) {
                            kotlinx.coroutines.delay(30_000)
                            if (android.os.SystemClock.elapsedRealtime() - ProfileGate.lastKeyAt > ProfileGate.ADULT_IDLE_MS) { AppUi.switchProfile(); break }
                        }
                    }
                    App(repo)
                }
            }
        }
    }

    /** Opens the app for one profile: its own settings, lists and history (the portal login is shared). */
    private fun startProfile(id: String) {
        // One Repo per profile: opening the common settings and then the profile must not start a second copy of the same data
        if (!::repo.isInitialized || repo.profile != id || id == ProfileIds.ADULT) repo = Repo(applicationContext, id)
        ProfileGate.lastKeyAt = android.os.SystemClock.elapsedRealtime()
        AppUi.profile = ProfileStore(applicationContext).get(id) ?: Profile(id, if (id == ProfileIds.ADULT) "Private" else "Profile", 0xFF3A4252.toInt())
        Ai.reset()
        Keys.init(repo.store)
        Cloud.init(applicationContext, repo)
        Theme.mode = repo.store.theme
        // The hidden profile stays out of screenshots and the recent apps view
        if (id == ProfileIds.ADULT) window.setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE, android.view.WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onUserInteraction() { ProfileGate.lastKeyAt = android.os.SystemClock.elapsedRealtime(); super.onUserInteraction() }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /**
     * Voice / search intents (Fire TV Alexa or Google Assistant "search for X in TVstreamer", the remote's search):
     * a query lands in the app's search bar; an assist request without one opens search and starts listening.
     */
    private fun handleIntent(i: android.content.Intent?) {
        val a = i?.action ?: return
        // A card in the app's TV home screen row (Continue watching / Live / Recommended)
        if (a == android.content.Intent.ACTION_VIEW) { HomeRowsPlan.parse(i.dataString)?.let { DeepLinkBus.pending = it }; return }
        val searchy = a == android.content.Intent.ACTION_SEARCH || a == "com.google.android.gms.actions.SEARCH_ACTION" ||
            a == android.content.Intent.ACTION_ASSIST || a == android.content.Intent.ACTION_VOICE_COMMAND
        if (!searchy) return
        val q = (i.getStringExtra(android.app.SearchManager.QUERY) ?: i.getStringExtra("query")
            ?: i.getStringExtra(android.app.SearchManager.USER_QUERY))?.trim()
        if (!q.isNullOrEmpty()) VoiceBus.query = q
        else VoiceBus.request++
    }

    override fun onStart() {
        super.onStart()
        // Back from the background into the hidden profile: ask again
        if (ProfileGate.current == null && ::repo.isInitialized && repo.profile == ProfileIds.ADULT) { recreate(); return }
        Cloud.syncSoon()
    }
    override fun onStop() {
        if (::repo.isInitialized) {
            Cloud.flush(); HomeRows.syncSoon(this, repo)
            if (repo.profile == ProfileIds.ADULT && !isChangingConfigurations) ProfileGate.current = null
        }
        super.onStop()
    }

    /**
     * Normal (Compose) key handling. A navigation key must never take the app down: a focus move that races a lazy
     * list (target not composed yet / just disposed) throws inside Compose's focus search; that step is skipped instead.
     */
    @android.annotation.SuppressLint("RestrictedApi")   // lint false positive: Activity.dispatchKeyEvent is public API
    private fun safeDispatch(e: KeyEvent): Boolean =
        if (!KeyRepeat.isNav(e.keyCode)) super.dispatchKeyEvent(e)
        else try { super.dispatchKeyEvent(e) } catch (t: RuntimeException) {
            android.util.Log.w("TVstreamer", "D-pad step skipped", t); true
        }

    /** Re-send a key to the normal (Compose) handling, as a fresh down + up. */
    private fun replay(up: KeyEvent) {
        replaying = true
        try {
            safeDispatch(KeyEvent.changeAction(up, KeyEvent.ACTION_DOWN))
            safeDispatch(up)
        } finally { replaying = false }
    }

    /**
     * Central key handler: learning mode, then custom short / long press bindings (Keys), else normal handling.
     * Keys with a long-press action wait for release (or [Keys.LONG_MS]) to tell short from long.
     */
    @android.annotation.SuppressLint("RestrictedApi")   // lint false positive: Activity.dispatchKeyEvent is public API
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (replaying) return safeDispatch(e)
        val code = e.keyCode
        // Held D-pad (1.95): pace key repeats so a long press scrolls smoothly instead of flooding focus moves
        if (e.action == KeyEvent.ACTION_DOWN && KeyRepeat.drop(code, e.repeatCount, e.eventTime)) return true
        Keys.learn?.let { learn ->
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) learn(if (code == KeyEvent.KEYCODE_BACK) -1 else code)
            return true
        }
        // Remote mic / search key (Fire TV Alexa remote, Android TV remotes): open search and listen.
        // KEYCODE_SEARCH only while it keeps its default mapping, so a custom assignment still wins.
        val voiceKey = code == KeyEvent.KEYCODE_VOICE_ASSIST || code == KeyEvent.KEYCODE_ASSIST ||
            (code == KeyEvent.KEYCODE_SEARCH && Keys.shortOf(code) == Act.SEARCH && Keys.longOf(code) == Act.DEFAULT)
        if (voiceKey) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) VoiceBus.request++
            return true
        }
        if (code in Keys.reserved) return safeDispatch(e)
        val s = Keys.shortOf(code)
        val l = Keys.longOf(code)
        if (s == Act.DEFAULT && l == Act.DEFAULT) return safeDispatch(e)
        if (l != Act.DEFAULT) {
            when (e.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (e.repeatCount == 0) { downCode = code; downAt = e.eventTime; longFired = false }
                    else if (code == downCode && !longFired && (e.isLongPress || e.eventTime - downAt >= Keys.LONG_MS)) {
                        longFired = true
                        Keys.run(l)
                    }
                    return true
                }
                KeyEvent.ACTION_UP -> {
                    val same = code == downCode
                    val wasLong = longFired && same
                    downCode = -1; longFired = false
                    if (wasLong) return true
                    // Remotes that send no key repeats: decide by how long the button was held
                    if (same && e.eventTime - downAt >= Keys.LONG_MS) { Keys.run(l); return true }
                    if (s == Act.DEFAULT || !Keys.run(s)) replay(e)
                    return true
                }
            }
            return true
        }
        // Only a short-press action: act on the first down
        if (e.action == KeyEvent.ACTION_DOWN) {
            if (e.repeatCount == 0 && !Keys.run(s)) return safeDispatch(e)
            return true
        }
        return true
    }
}

fun toast(ctx: android.content.Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

@Composable
fun App(repo: Repo) {
    val ctx = LocalContext.current
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    var tick by remember { mutableIntStateOf(0) }
    val search = remember { SearchState() }
    LaunchedEffect(search.open) { AppUi.searchOpen = search.open }
    // Detail screen opened from a search result: Back from it brings the search overlay back
    var fromSearch by remember { mutableStateOf<Screen?>(null) }
    // Screen shown on the previous frame (to cut, not fade, when leaving the player)
    val shownBefore = remember { arrayOf<Screen>(Screen.Home) }   // plain holder: no extra recomposition
    LaunchedEffect(Unit) {
        repo.load()
        // A profile made just now: pick the languages for Movies, Series and Live TV before anything else
        ProfileStore(ctx).let { ps ->
            if (ps.needsLanguages(repo.profile)) {
                ps.languagesDone(repo.profile)
                screen = Screen.Categories
            }
        }
        StartupTiming.log("local+load", "channels=${repo.channels.size} titles=${repo.lib.size}")
        Updater.isPlaying = { repo.playing }
        val msg = Updater.onLaunch(ctx, repo.store)
        if (msg.isNotEmpty() && !msg.startsWith("Up to date")) repo.status = msg
        // Stay current while the app stays open: look again every few hours, install a waiting update once nothing plays
        while (true) {
            kotlinx.coroutines.delay(5 * 60_000L)
            Updater.tick(ctx, repo.store, repo.playing)
        }
    }

    fun back() {
        val s = screen
        screen = when (s) {
            is Screen.Play -> s.back
            is Screen.Detail -> s.back
            is Screen.Grid -> s.back
            is Screen.Pool -> s.back
            is Screen.Swipe -> s.back
            is Screen.Languages -> s.back
            Screen.Remote -> Screen.Settings
            Screen.Account -> Screen.Settings
            Screen.Common -> Screen.Settings
            Screen.Categories -> if (AppUi.phoneNav) Screen.Settings else Screen.Home
            else -> Screen.Home
        }
        if (s === fromSearch) { search.open = true; fromSearch = null }
        tick++
    }
    fun onAppBack() {
        // Back never jumps to Home from a main tab: list to the top, then the top menu, then "Exit?"
        val main = screen is Screen.Home || screen is Screen.MoviesTab || screen is Screen.SeriesTab || screen is Screen.Live
        when (BackNav.action(
            search = search.open,
            canLeaveScreen = !main && screen !is Screen.Play,
            railFocused = SideMenu.open,
            mainSection = main,
            atChrome = MainBack.atChrome,
            exitConfirmOpen = AppExit.open,
            now = android.os.SystemClock.elapsedRealtime(),
            exitOpenedAt = AppExit.openedAt,
        )) {
            BackNav.Action.CLOSE_SEARCH -> search.open = false
            BackNav.Action.CLOSE_RAIL -> { SideMenu.close(); Unit }
            BackNav.Action.FOCUS_TOP -> MainBack.focusTop()
            BackNav.Action.SHOW_EXIT -> AppExit.show()
            BackNav.Action.CANCEL_EXIT -> AppExit.cancel()
            BackNav.Action.LEAVE_SCREEN -> back()
            else -> {}
        }
    }
    // Always intercept Back outside the player so Home (and a main tab) cannot finish the app.
    // Popups, search, settings subsections and Live select mode register their own handlers above this.
    BackHandler(screen !is Screen.Play && !Popups.any && !search.open) { onAppBack() }
    LaunchedEffect(screen) { Keys.focused = null; if (SideMenu.open) SideMenu.close(restore = false) }

    val play: (List<Item>, Int) -> Unit = { l, i -> if (l.isNotEmpty()) screen = Screen.Play(l, i, screen) }
    val open: (Item) -> Unit = { item ->
        if (item.kind == "vod" && !item.isEpisode()) screen = Screen.Detail(item, screen)
        else play(listOf(item), 0)
    }
    // Grid / list screens remember where they were opened from
    val go: (Screen) -> Unit = go@{ to ->
        if (to == Screen.Search) { search.open = true; return@go }
        val cur = screen
        screen = when {
            to is Screen.Grid && cur !is Screen.Grid -> Screen.Grid(to.cat, cur)
            to is Screen.Pool -> Screen.Pool(to.tab, to.lang, to.genre, to.title, to.sort, cur)
            to is Screen.Swipe -> Screen.Swipe(to.title, cur)
            to is Screen.Languages -> Screen.Languages(to.tab, cur)
            to is Screen.Detail -> Screen.Detail(to.item, cur, to.focusEp)
            else -> to
        }
    }
    androidx.compose.runtime.SideEffect { AppChrome.navigate = go }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { AppChrome.navigate = null } }

    // Remote mic key / assist intent: open search and start voice capture (not over the player)
    LaunchedEffect(VoiceBus.request) {
        if (VoiceBus.request > VoiceBus.handled) {
            VoiceBus.handled = VoiceBus.request
            if (screen !is Screen.Play && screen != Screen.Remote) { search.open = true; search.voiceReq++ }
        }
    }
    // A card from the TV home screen row: play it (Continue watching / live) or open its details (Recommended).
    // Looked up in local data only; waits briefly for the saved catalog when the app was cold-started.
    LaunchedEffect(DeepLinkBus.pending) {
        val link = DeepLinkBus.pending ?: return@LaunchedEffect
        var item: Item? = null
        for (attempt in 0 until 40) {
            item = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { deepLinkItem(repo, link) }.getOrNull() }
            if (item != null) break
            kotlinx.coroutines.delay(500)
        }
        DeepLinkBus.pending = null
        val it = item ?: run { toast(ctx, "That title is no longer in the catalog"); return@LaunchedEffect }
        search.open = false
        screen = when {
            it.kind == "itv" -> Screen.Play(listOf(repo.fresh(it)), 0, Screen.Home)
            it.isSeries -> Screen.Detail(it, Screen.Home)
            link.play || it.isEpisode() -> Screen.Play(listOf(it), 0, Screen.Home)
            else -> Screen.Detail(it, Screen.Home)
        }
        tick++
    }
    // Search intent with a query (e.g. "Alexa, search for Inception" / android.intent.action.SEARCH)
    LaunchedEffect(VoiceBus.query) {
        val q = VoiceBus.query ?: return@LaunchedEffect
        VoiceBus.query = null
        if (screen is Screen.Play || screen == Screen.Remote) screen = Screen.Home
        search.aiItems = emptyList(); search.aiMsg = ""
        search.query = q; search.open = true
    }

    // Remote button actions outside the player
    DisposableEffect(Unit) {
        Keys.app = { a ->
            when (a) {
                Act.HOME -> { screen = Screen.Home; AppChrome.requestTop(); true }
                Act.MOVIES -> { screen = Screen.MoviesTab; true }
                Act.SERIES -> { screen = Screen.SeriesTab; true }
                Act.LIVE -> { screen = Screen.Live; true }
                Act.SEARCH -> { if (screen !is Screen.Play) search.open = !search.open; true }
                Act.SETTINGS -> { screen = Screen.Settings; true }
                Act.BACK -> { if (screen !is Screen.Play) onAppBack(); true }
                Act.FAV -> {
                    val f = Keys.focused
                    if (f != null && !f.isEpisode()) {
                        repo.toggleFav(f)
                        toast(ctx, repo.favMessage(f))
                        tick++
                    } else toast(ctx, "Focus a title or channel first")
                    true
                }
                else -> false
            }
        }
        onDispose { Keys.app = null }
    }

    val phone = AppUi.phoneNav
    val cur = screen
    val showBar = phone && cur !is Screen.Play && cur != Screen.Remote
    val barSpace = if (showBar) 84.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() else 0.dp
    val bannerKind = if (cur is Screen.Play) UpdateLogic.Banner.HIDDEN
        else UpdateLogic.banner(Updater.progress, Updater.busy, Updater.pending != null, Updater.status)
    // Cold-start brand overlay. The window background already shows the mark; this overlay keeps
    // the pulsing glow up until cached content is ready (or the cap), so there is never a blank blue screen.
    var splash by remember { mutableStateOf(true) }
    var splashReady by remember { mutableStateOf(false) }
    val cached = repo.channels.isNotEmpty() || repo.lib.hasData
    val localDone = !repo.localReading
    LaunchedEffect(cached, localDone) { if (cached || localDone) splashReady = true }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val tvUi = rememberIsTv() && !phone
    val edgePx = with(androidx.compose.ui.platform.LocalDensity.current) { 56.dp.toPx() }
    val swipePx = with(androidx.compose.ui.platform.LocalDensity.current) { 64.dp.toPx() }
    Surface(Modifier.fillMaxSize().background(Pal.Bg), color = Pal.Bg) {
        Box(Modifier.fillMaxSize()
            // TV: Left with nothing to the left (first card, first tab, a list) opens the side menu, on every screen
            .onKeyEvent { e ->
                if (tvUi && e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.key == androidx.compose.ui.input.key.Key.DirectionLeft &&
                    cur !is Screen.Play && !SideMenu.open && !Popups.any && !search.open && !AppExit.open) {
                    if (!focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Left)) SideMenu.open()
                    true
                } else false
            }
            // Phone: a swipe that starts at the left edge and goes right opens the side menu (nothing is consumed)
            .pointerInput(phone, cur is Screen.Play) {
                if (!phone || cur is Screen.Play) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    if (down.position.x > edgePx || SideMenu.open) return@awaitEachGesture
                    var opened = false
                    while (!opened) {
                        val ev = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        val dx = c.position.x - down.position.x
                        val dy = kotlin.math.abs(c.position.y - down.position.y)
                        if (dx > swipePx && dx > dy * 1.5f) { SideMenu.open(); opened = true }
                    }
                }
            }) {
        Column(Modifier.fillMaxSize()) {
            if (bannerKind != UpdateLogic.Banner.HIDDEN) {
                UpdateBanner(repo.store, ctx, Modifier.fillMaxWidth())
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                NoticeHost(Modifier.align(Alignment.BottomCenter))
            Box(Modifier.fillMaxSize().padding(bottom = barSpace)) {
                // Screens cross-fade (~180 ms); the player cuts in AND out directly (1.68): a fading-out player kept its
                // key handling and focus requests alive for a moment, so the list behind lost its restored focus and a
                // quick second Back went on to Home.
                val cut = screen is Screen.Play || shownBefore[0] is Screen.Play
                SideEffect { shownBefore[0] = screen }
                androidx.compose.animation.Crossfade(screen, animationSpec = if (cut) androidx.compose.animation.core.snap<Float>() else Motion.spec<Float>(),
                    label = "screen") { shown ->
                when (val s = shown) {
                    Screen.Home -> Catalog(repo, "home", go, open, play, tick)
                    Screen.MoviesTab -> Catalog(repo, "movies", go, open, play, tick)
                    Screen.SeriesTab -> Catalog(repo, "series", go, open, play, tick)
                    Screen.Live -> LiveBrowse(repo, play, go) { search.open = true }
                    Screen.Search -> Catalog(repo, "home", go, open, play, tick)
                    Screen.Settings -> SettingsScreen(repo, go)
                    Screen.Categories -> CategoriesScreen(repo, go)
                    Screen.Remote -> RemoteScreen { back() }
                    Screen.Common -> CommonSettings(onAccount = { go(Screen.Account) }, onDone = { back() })
                    Screen.Account -> AccountScreen(repo) { screen = Screen.Home; tick++ }
                    Screen.Profile -> SettingsScreen(repo, go)   // the old Preferences screen is merged into Settings
                    is Screen.Languages -> LanguagesScreen(repo, s.tab) { back() }
                    is Screen.Detail -> DetailScreen(repo, s.item, play, { back() }, tick, s.focusEp, go)
                    is Screen.Grid -> GridScreen(repo, s.cat, open, play)
                    is Screen.Pool -> PoolScreen(repo, s.tab, s.lang, s.genre, s.title, s.sort, open)
                    is Screen.Swipe -> SwipeScreen(repo, open, play) { back() }
                    is Screen.Play -> PlayerScreen(repo, remember(s) { s.list.map(repo::fresh) }, s.index) { back() }
                }
                }
                // Floating search: on every screen except the full-screen player and the remote-learning screen
                if (cur !is Screen.Play && cur != Screen.Remote) {
                    if (search.open) {
                        BackHandler(!Popups.any) { search.open = false }
                        DisposableEffect(Unit) { onDispose { AppUi.searchClosed++ } }
                        SearchOverlay(repo, search, { item ->
                            search.open = false
                            open(item)
                            fromSearch = screen.takeIf { it is Screen.Detail }
                        }, { l, i -> search.open = false; play(l, i) }, onClose = { search.open = false })
                    } else if (!(rememberIsTv() && !phone)) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) {
                        // Touch screens only: on TV a floating button is a D-pad trap (Right at the end of the top menu
                        // jumped to it with no way back). TV has Search in the top menu, on Live TV and on the remote's key.
                        SearchFab(Modifier.padding(18.dp)) { search.open = true }
                    }
                }
            }
            if (showBar) BottomBar(tabOf(cur), { t ->
                search.open = false
                when (t) {
                    NavTab.HOME -> screen = Screen.Home
                    NavTab.MOVIES -> screen = Screen.MoviesTab
                    NavTab.SERIES -> screen = Screen.SeriesTab
                    NavTab.LIVE -> screen = Screen.Live
                    NavTab.PROFILE -> AppUi.accountMenu = true
                }
                tick++
            }, Modifier.align(Alignment.BottomCenter))
            if (AppUi.accountMenu && cur !is Screen.Play) AccountMenu(repo.store, go) { AppUi.accountMenu = false }
            repo.dueReminder?.let { r ->
                val ch = repo.live.snap?.items?.firstOrNull { it.key == r.chKey }
                ChoiceDialog("⏰ " + r.title, hint = "Starts at ${hhmm(r.start)} on ${r.chName}",
                    opts = listOfNotNull(
                        if (ch != null) "Switch to ${r.chName}" to { repo.dueReminder = null; play(listOf(ch), 0) } else null,
                        "Not now" to { repo.dueReminder = null }),
                    focusKey = "reminder-due", onClose = { repo.dueReminder = null })
            }
            if (AppExit.open && cur !is Screen.Play) ExitConfirm()
            if (cur !is Screen.Play) SideMenuPanel(
                current = when (cur) {
                    Screen.MoviesTab -> RailEntry.MOVIES
                    Screen.SeriesTab -> RailEntry.SERIES
                    Screen.Live -> RailEntry.LIVE
                    else -> RailEntry.HOME
                },
                onPick = { e ->
                    when (e) {
                        RailEntry.SEARCH -> { SideMenu.close(restore = false); search.open = true }
                        RailEntry.HOME -> { SideMenu.close(restore = false); screen = Screen.Home; AppChrome.requestTop() }
                        RailEntry.MOVIES -> { SideMenu.close(restore = false); screen = Screen.MoviesTab }
                        RailEntry.SERIES -> { SideMenu.close(restore = false); screen = Screen.SeriesTab }
                        RailEntry.LIVE -> { SideMenu.close(restore = false); screen = Screen.Live }
                        RailEntry.EXIT -> { SideMenu.close(restore = false); AppExit.show() }
                    }
                }
            )
            }
        }
        if (splash) BrandSplash(ready = splashReady) { splash = false }
        LaunchedEffect(splash) { if (!splash && !repo.store.tourSeen) { kotlinx.coroutines.delay(1500); Help.start() } }
        // Help mode points at the parts of the screen you are on; screens without steps send you Home first
        LaunchedEffect(Help.open) { if (Help.open && Help.steps(Help.key(screen)).isEmpty()) screen = Screen.Home }
        if (!splash && Help.open && Help.steps(Help.key(screen)).isNotEmpty()) HelpOverlay(Help.key(screen)) { Help.open = false; repo.store.tourSeen = true }
        }
    }
}

/** The item a home screen card points at, from local data only (history, saved lists, AI suggestions, catalog). */
private fun deepLinkItem(repo: Repo, link: HomeRowsPlan.Link): Item? {
    val key = link.key
    repo.store.continueList().firstOrNull { it.first.key == key }?.let { return it.first }
    repo.store.history().firstOrNull { it.key == key }?.let { return it }
    if (link.kind == "itv") return repo.store.list("recent").firstOrNull { it.key == key }
        ?: repo.channels.firstOrNull { it.key == key }
    Ai.suggested.firstOrNull { it.key == key }?.let { return it }
    return repo.lib.everything().firstOrNull { it.key == key }
}
