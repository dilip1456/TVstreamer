package tv.tvstreamer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One Settings screen for the whole app (1.91): every option lives here exactly once.
 * TV / tablet: a short section list on the left, the section's options on the right. Phone: sections, then options.
 * Related options are grouped into a handful of sections (1.99.7). Option names are plain title case
 * with no brackets; [SettingsLabels] holds them so a test can check that.
 */
object SettingsNav {
    enum class Sec(val title: String) {
        SHARED("Common"), ACCOUNT("Account"), PORTAL("Portal"), LIBRARY("Library"), PLAYBACK("Playback"),
        KEYS("API Keys"), APP("App")
    }
    /** Per profile sections. The common ones (Google account, endpoint, MAC, serial) live behind the gear on the profile screen. */
    // 2.15.16: PORTAL was built (Stalker/Xtream fields, Save & reload, Clear & reload) but never added here, so the
    // tab never appeared in Settings at all — fixing that, not just the code behind it.
    val ALL = listOf(Sec.PORTAL, Sec.LIBRARY, Sec.PLAYBACK, Sec.SHARED, Sec.APP)

    /** Back: from a section's rows up to the section list (TV) / the list of sections (phone); from there, leave. */
    fun back(inDetail: Boolean): Boolean = inDetail   // true = handled here (go up one level)
}

/** Every option name shown in Settings, by section. Plain title case, no brackets. */
object SettingsLabels {
    const val GOOGLE_ACCOUNT = "Google Account"
    const val SYNC_NOW = "Sync Now"
    const val SIGN_IN = "Sign In with Google"
    const val SIGN_OUT = "Sign Out"
    const val PORTAL_URL = "Portal URL"
    const val MAC = "MAC Address"
    const val SERIAL = "Serial Number"
    const val LOCK_PASSWORD = "Lock Password"
    const val SAVE_RELOAD = "Save and Reload"
    const val CATALOG_SELECTOR = "Catalog Selector"
    const val DEFAULT_WATCHLIST = "Default Watchlist"
    const val MANAGE_WATCHLISTS = "Manage Watchlists"
    const val SENSITIVE = "Sensitive Content Only"
    const val REFRESH_INTERVAL = "Library Refresh Interval"
    const val REFRESH_LIBRARY = "Refresh Library"
    const val STOP_LOADING = "Stop Loading"
    const val RESUME_LOADING = "Resume Loading"
    const val CONFIRM_REFRESH = "Check for New Titles Now"
    const val CLEAR_HISTORY = "Clear Watch History"
    const val CLEAR_DAY = "Last 24 Hours"
    const val CLEAR_ALL = "All History"
    const val CANCEL = "Cancel"
    const val LANG_MOVIES = "Movie Languages"
    const val LANG_SERIES = "Series Languages"
    const val LANG_LIVE = "Live TV Languages"
    const val AUTOPLAY = "Autoplay Next Episode"
    const val PICTURE = "Picture Size"
    const val PHONE_ORIENTATION = "Phone Player Orientation"
    const val SUB_SIZE = "Subtitle Size"
    const val RESET_TRACKS = "Reset Audio and Subtitle Choices"
    const val TMDB = "TMDB Key"
    const val OMDB = "OMDb Key"
    const val OS_KEY = "OpenSubtitles Key"
    const val OS_USER = "OpenSubtitles Username"
    const val OS_PASS = "OpenSubtitles Password"
    const val SUBDL = "SubDL Key"
    const val GEMINI = "Gemini Key"
    const val SAVE_TEST = "Save and Test"
    const val ABOUT_KEYS = "About API Keys"
    const val THEME = "Theme"
    const val REMOTE = "Remote Buttons"
    const val UPDATE_MODE = "App Updates"
    const val CHECK_UPDATE = "Check for Updates"
    const val PORTAL_REPLIES = "Portal Replies"
    const val LINK_DIAG = "Live Link Diagnostics"
    const val CLEAR_INFO = "Clear Movie Info Cache"

    val ALL = listOf(GOOGLE_ACCOUNT, SYNC_NOW, SIGN_IN, SIGN_OUT, PORTAL_URL, MAC, SERIAL, LOCK_PASSWORD, SAVE_RELOAD,
        CATALOG_SELECTOR, DEFAULT_WATCHLIST, MANAGE_WATCHLISTS, REFRESH_INTERVAL, REFRESH_LIBRARY, STOP_LOADING, RESUME_LOADING, CONFIRM_REFRESH,
        CLEAR_HISTORY, CLEAR_DAY, CLEAR_ALL, CANCEL, LANG_MOVIES, LANG_SERIES, LANG_LIVE, AUTOPLAY, PICTURE,
        PHONE_ORIENTATION, SUB_SIZE, RESET_TRACKS, TMDB, OMDB, OS_KEY, OS_USER, OS_PASS, SUBDL, GEMINI, SAVE_TEST,
        ABOUT_KEYS, THEME, REMOTE, UPDATE_MODE, CHECK_UPDATE, PORTAL_REPLIES, LINK_DIAG, CLEAR_INFO)

    /** Picture size values (stored key "aspect": fit / fill / zoom). */
    fun aspectLabel(a: String) = when (a) { "fill" -> "Fill Screen"; "zoom" -> "Zoom"; else -> "Fit to Screen" }
    fun nextAspect(a: String) = when (a) { "fit" -> "fill"; "fill" -> "zoom"; else -> "fit" }
}

/** A compact premium settings button: one-line title, optional small value, brand-blue focus pill. */
@Composable
fun SettingRow(title: String, value: String = "", modifier: Modifier = Modifier, selected: Boolean = false, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    val bg by animateColorAsState(when { f -> Pal.FocusPill; selected -> Pal.FocusPill.copy(alpha = 0.45f); else -> Pal.Soft }, Motion.colorSpec(), label = "setBg")
    val fg = if (f) Pal.OnFocusPill else Pal.Text
    val vg = if (f) Pal.OnFocusPill else Pal.Dim
    val shape = RoundedCornerShape(Radii.row)
    Row(
        modifier.fillMaxWidth().heightIn(min = 36.dp)
            .onFocusChanged { f = it.isFocused }
            .focusCard(onClick, scale = 1.02f, shape = shape)
            .background(bg)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FitText(title, color = fg, fontSize = Ts.ROW.sp, fontWeight = if (f || selected) FontWeight.SemiBold else FontWeight.Medium, modifier = Modifier.weight(1f))
        if (value.isNotEmpty()) FitText(value, color = vg, fontSize = Ts.SECONDARY.sp,
            modifier = Modifier.widthIn(max = 320.dp))
    }
}

@Composable
fun SettingsScreen(repo: Repo, go: (Screen) -> Unit, commonOnly: Boolean = false) {
    val s = repo.store
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val ctx = LocalContext.current
    val tv = rememberIsTv()
    val split = !AppUi.phoneNav || tv
    var portal by remember { mutableStateOf("") }
    var mac by remember { mutableStateOf("") }
    var serial by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    // 2.15.13: a second source type (Xtream Codes: server + user + pass, no MAC)
    var srcType by remember { mutableStateOf("stalker") }
    var xtUrl by remember { mutableStateOf("") }
    var xtUser by remember { mutableStateOf("") }
    var xtPass by remember { mutableStateOf("") }
    var tmdb by remember { mutableStateOf("") }
    var omdb by remember { mutableStateOf("") }
    var gem by remember { mutableStateOf("") }
    var osk by remember { mutableStateOf("") }
    var osu by remember { mutableStateOf("") }
    var osp by remember { mutableStateOf("") }
    var sdk by remember { mutableStateOf("") }
    var autoNext by remember { mutableStateOf(s.autoNext) }
    var previewSound by remember { mutableStateOf(s.previewSound) }
    var phoneStartLand by remember { mutableStateOf(s.phoneStartLandscape) }
    var updateMode by remember { mutableStateOf(s.updateMode) }
    var subSize by remember { mutableStateOf(s.subSize) }
    var aspect by remember { mutableStateOf(s.aspect) }
    var note by remember { mutableStateOf("") }
    var showLog by remember { mutableStateOf(false) }
    var learn by remember { mutableStateOf<Pair<String, String>?>(null) }
    var wlPage by remember { mutableStateOf("") }
    var clearHist by remember { mutableStateOf(false) }
    var infoPop by remember { mutableStateOf(false) }
    var sec by remember { mutableStateOf(if (split) SettingsNav.Sec.LIBRARY else null) }
    var inDetail by remember { mutableStateOf(false) }
    val secFr = remember { SettingsNav.ALL.associateWith { FocusRequester() } }
    val detailFr = remember { FocusRequester() }
    // Secrets sit in encrypted storage (slow to open): read them off the main thread so Settings shows at once
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val v = listOf(s.portal, s.mac, s.serial, s.password, s.tmdbKey, s.omdbKey, s.geminiKey, s.osKey, s.osUser, s.osPass, s.subdlKey)
            val x = listOf(s.sourceType, s.xtUrl, s.xtUser, s.xtPass)
            withContext(Dispatchers.Main) {
                portal = v[0]; mac = v[1]; serial = v[2]; pw = v[3]; tmdb = v[4]; omdb = v[5]; gem = v[6]; osk = v[7]; osu = v[8]; osp = v[9]; sdk = v[10]
                srcType = x[0]; xtUrl = x[1]; xtUser = x[2]; xtPass = x[3]
                ready = true
            }
        }
    }
    LaunchedEffect(Unit) { if (tv) { delay(150); runCatching { secFr.getValue(SettingsNav.Sec.LIBRARY).requestFocus() } } }
    fun link(name: String, url: String) {
        note = if (openUrl(ctx, url)) "Opened $name in the browser" else "No browser here. Open $url on a phone"
    }
    val statusText = note.ifEmpty { repo.status }

    // Back goes up one level: section rows -> section list (TV) / sections (phone) -> leave Settings
    BackHandler(enabled = !Popups.any && learn == null && (if (split) inDetail else sec != null)) {
        if (split) sec?.let { runCatching { secFr.getValue(it).requestFocus() } } else sec = null
    }

    @Composable
    fun Detail(which: SettingsNav.Sec, first: Modifier) {
        val L = SettingsLabels
        when (which) {
            SettingsNav.Sec.SHARED -> {
                SettingRow("Common settings", "Google account, portal, API keys", first) { go(Screen.Common) }
                Label("Shared by every profile.", Ts.SECONDARY, Pal.Dim, maxLines = 2)
            }
            SettingsNav.Sec.ACCOUNT -> {
                SettingRow(L.GOOGLE_ACCOUNT, if (Cloud.signedIn) Cloud.email.ifEmpty { "Signed in" } else "Not signed in", first) { go(Screen.Account) }
                if (Cloud.signedIn) {
                    SettingRow(L.SYNC_NOW, if (Cloud.busy) "Syncing…" else Cloud.status.ifEmpty { "Signed in" } + syncAgo()) { Cloud.syncNow() }
                    SettingRow(L.SIGN_OUT) { Cloud.signOut(); note = "Signed out. Data on this device is kept." }
                } else SettingRow(L.SIGN_IN, "Sync your TV and phone") { go(Screen.Account) }
                if (Cloud.error.isNotEmpty()) Text(Cloud.error, color = Pal.Warn, fontSize = Ts.SECONDARY.sp, maxLines = 3, overflow = TextOverflow.Clip)
            }
            SettingsNav.Sec.PORTAL -> if (!ready) Label("Loading…", Ts.SECONDARY, Pal.Dim) else {
                Row(first.then(Modifier.fillMaxWidth()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("Stalker portal", { srcType = "stalker" }, primary = srcType == "stalker")
                    PillButton("Xtream Codes", { srcType = "xtream" }, primary = srcType == "xtream")
                }
                Label("Xtream Codes: no MAC, just a server address, username and password (the kind of panel that shows \"ADD M3U URL\" / \"XTREAM-CODES-API\").",
                    Ts.SECONDARY, Pal.Dim, maxLines = 3)
                if (srcType == "stalker") {
                    SettingField(L.PORTAL_URL, portal) { portal = it }
                    SettingField(L.MAC, mac) { mac = it }
                    SettingField(L.SERIAL, serial) { serial = it }
                    SettingField(L.LOCK_PASSWORD, pw, password = true) { pw = it }
                } else {
                    SettingField("Server URL (e.g. http://host:port)", xtUrl) { xtUrl = it }
                    SettingField("Username", xtUser) { xtUser = it }
                    SettingField("Password", xtPass, password = true) { xtPass = it }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(L.SAVE_RELOAD, {
                        keyboard?.hide()
                        val normXtUrl = XtreamParser.normalizeServerUrl(xtUrl)
                        val sourceChanged = s.sourceType != srcType ||
                            (srcType == "xtream" && (XtreamParser.normalizeServerUrl(s.xtUrl) != normXtUrl || s.xtUser.trim() != xtUser.trim())) ||
                            (srcType == "stalker" && (s.portal.trim().trimEnd('/') != portal.trim().trimEnd('/') || s.mac.trim().uppercase() != mac.trim().uppercase()))
                        s.sourceType = srcType
                        if (srcType == "stalker") { s.portal = portal; s.mac = mac.trim().uppercase(); s.serial = serial.trim(); s.password = pw }
                        else { xtUrl = normXtUrl; s.xtUrl = normXtUrl; s.xtUser = xtUser.trim(); s.xtPass = xtPass.trim() }
                        if (commonOnly) {
                            note = "Saved"
                        } else if (sourceChanged) {
                            note = "Source changed — wiping old cache and reloading…"
                            repo.lib.clearAndReload()
                        } else {
                            note = "Saved. Reloading…"
                            scope.launch { repo.api.reset(); repo.xt.reset(); repo.load(force = true); note = repo.status.ifEmpty { "Loaded" } }
                        }
                    }, primary = true)
                    var confirmClear by remember { mutableStateOf(false) }
                    if (!confirmClear) PillButton("Clear & reload", { confirmClear = true })
                    else PillButton("Really clear everything? Tap to confirm", {
                        keyboard?.hide()
                        s.sourceType = srcType
                        if (srcType == "stalker") { s.portal = portal; s.mac = mac.trim().uppercase(); s.serial = serial.trim(); s.password = pw }
                        else { val n = XtreamParser.normalizeServerUrl(xtUrl); xtUrl = n; s.xtUrl = n; s.xtUser = xtUser.trim(); s.xtPass = xtPass.trim() }
                        note = "Clearing everything and reloading…"
                        confirmClear = false
                        repo.lib.clearAndReload()
                    })
                }
                Label("Clear & reload wipes the saved catalog AND your favourites, history, hidden titles, saved catalogs, Swipe decisions and marks for this profile — use it after switching to a new provider, or if a portal looks stuck or mixed up. It does not touch the portal URL / MAC / Xtream details above.",
                    Ts.SECONDARY, Pal.Dim, maxLines = 4)
            }
            SettingsNav.Sec.LIBRARY -> {
                SettingRow(L.CATALOG_SELECTOR, "Languages, categories and channels for Movies, Series and Live TV", first) { go(Screen.Categories) }
                // 1.97: several watchlists; Add to Watchlist uses the default one
                SettingRow(L.DEFAULT_WATCHLIST, repo.defaultList().name) { wlPage = "default" }
                SettingRow(L.MANAGE_WATCHLISTS, repo.watchLists.size.let { if (it == 1) "1 list" else "$it lists" }) { wlPage = "manage" }
                var hours by remember { mutableStateOf(s.catalogRefreshHours) }
                SettingRow(L.REFRESH_INTERVAL, "Every $hours hours") {
                    hours = CatalogStale.HOURS[(CatalogStale.HOURS.indexOf(hours).let { if (it < 0) 0 else it } + 1) % CatalogStale.HOURS.size]
                    s.catalogRefreshHours = hours
                    note = "The Movies and Series lists will refresh from the portal after $hours hours, or on the first launch of a new day."
                }
                val lib = repo.lib
                var confirm by remember { mutableStateOf(false) }
                when {
                    lib.loading || lib.indexing -> SettingRow(L.STOP_LOADING, libraryStatus(repo)) { lib.stop(); note = "Loading stopped" }
                    confirm -> SettingRow(L.CONFIRM_REFRESH, "Press OK to confirm") { confirm = false; note = lib.requestManual() }
                    else -> SettingRow(L.REFRESH_LIBRARY, libraryStatus(repo)) {
                        val w = lib.manualWait()
                        if (w > 0) note = "Try again in ${(w + 59_999) / 60_000} min" else confirm = true
                    }
                }
                if (lib.stopped && !lib.loading && !lib.indexing) SettingRow(L.RESUME_LOADING) { lib.resume(); note = "Loading resumed" }
                SettingRow(L.CLEAR_HISTORY, "Continue watching and resume points") { clearHist = true }
            }
            SettingsNav.Sec.PLAYBACK -> {
                SettingRow("Channel info", "${s.infoSecs} s") { infoPop = true }
                SettingRow(L.AUTOPLAY, if (autoNext) "On" else "Off", first) { autoNext = !autoNext; s.autoNext = autoNext }
                SettingRow("Live list preview sound", if (previewSound) "On" else "Off") { previewSound = !previewSound; s.previewSound = previewSound }
                SettingRow(L.PICTURE, L.aspectLabel(aspect)) { aspect = L.nextAspect(aspect); s.aspect = aspect }
                if (AppUi.phoneNav) SettingRow(L.PHONE_ORIENTATION, if (phoneStartLand) "Landscape" else "Portrait") {
                    phoneStartLand = !phoneStartLand; s.phoneStartLandscape = phoneStartLand
                }
                SettingRow(L.SUB_SIZE, subSize.replaceFirstChar { it.uppercase() }) {
                    subSize = TrackPrefs.SIZES[(TrackPrefs.SIZES.indexOf(subSize) + 1) % TrackPrefs.SIZES.size]; s.subSize = subSize
                }
                if (s.audioLang.isNotEmpty() || s.subLang.isNotEmpty())
                    SettingRow(L.RESET_TRACKS) { s.audioLang = ""; s.subLang = ""; s.seriesTracks = ""; note = "Audio and subtitle choices reset" }
            }
            SettingsNav.Sec.KEYS -> if (!ready) Label("Loading…", Ts.SECONDARY, Pal.Dim) else {
                Box(first) { FieldWithLink({ SettingField(L.TMDB, tmdb, password = true) { tmdb = it } }, "Get Key") { link("TMDB", TMDB_KEY_URL) } }
                FieldWithLink({ SettingField(L.OMDB, omdb, password = true) { omdb = it } }, "Get Key") { link("OMDb", OMDB_KEY_URL) }
                FieldWithLink({ SettingField(L.GEMINI, gem, password = true) { gem = it } }, "Get Key") { link("Google AI Studio", Gemini.KEY_URL) }
                FieldWithLink({ SettingField(L.OS_KEY, osk, password = true) { osk = it } }, "Get Key") { link("OpenSubtitles", OpenSubs.KEY_URL) }
                SettingField(L.OS_USER, osu) { osu = it }
                SettingField(L.OS_PASS, osp, password = true) { osp = it }
                FieldWithLink({ SettingField(L.SUBDL, sdk, password = true) { sdk = it } }, "Get Key") { link("SubDL", SubDl.KEY_URL) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton(L.SAVE_TEST, {
                        keyboard?.hide()
                        s.tmdbKey = tmdb; s.omdbKey = omdb; s.osKey = osk; s.subdlKey = sdk
                        if (osu != s.osUser) s.osUser = osu
                        if (osp != s.osPass) s.osPass = osp
                        Tmdb.setKeys(tmdb, omdb)
                        val gemChanged = gem != s.geminiKey
                        s.geminiKey = gem; Gemini.useKey(gem)
                        note = "Testing keys…"
                        scope.launch {
                            val parts = mutableListOf<String>()
                            if (tmdb.isNotBlank() || omdb.isNotBlank()) parts += withContext(Dispatchers.IO) { Tmdb.test(tmdb, omdb) }
                            if (gem.isNotBlank()) parts += withContext(Dispatchers.IO) { Gemini.test(gem) } else if (gemChanged) parts += "Gemini off"
                            if (osk.isNotBlank()) parts += "OpenSubtitles saved"
                            if (sdk.isNotBlank()) parts += "SubDL saved"
                            note = parts.joinToString(" · ").ifEmpty { "Saved" }
                            if (gem.isNotBlank()) launch { Ai.refreshSuggested(repo, force = true) }
                        }
                    }, primary = true)
                    PillButton(L.ABOUT_KEYS, {
                        learn = L.ABOUT_KEYS to ("All keys are optional and sync with your Google account.\n\n" +
                            "TMDB: posters, plots and cast. OMDb: IMDb ratings.\n\n" +
                            "Gemini: Suggested for you, plus voice and AI search. Titles from your history are sent to Google.\n\n" +
                            "OpenSubtitles and SubDL: subtitle downloads, saved on the device so replays never download again. " +
                            "Signing in with an OpenSubtitles username and password raises the limit from 5 to 20 downloads a day.")
                    })
                }
            }
            SettingsNav.Sec.APP -> {
                SettingRow(L.THEME, Theme.label, first) { Theme.mode = Theme.next(Theme.mode); s.theme = Theme.mode }
                SettingRow(L.REMOTE) { go(Screen.Remote) }
                SettingRow(L.UPDATE_MODE, updateMode.label) {
                    updateMode = updateMode.next(); s.updateMode = updateMode; note = updateMode.detail
                }
                CrashNote.last(ctx).takeIf { it.isNotEmpty() }?.let { c ->
                    SettingRow("Last crash report", c.lineSequence().firstOrNull().orEmpty()) { note = if (copyText(ctx, "Crash report", c)) "Report copied to the clipboard" else c.take(700) }
                }
                run {
                    val lib = repo.lib
                    val st = remember(lib.size, lib.totalsVer, lib.version) { lib.status() }
                    fun line(name: String, have: Int, all: Int) = if (all > 0) "$name: %,d saved of %,d on the portal".format(have, all) else "$name: %,d saved".format(have)
                    val counted = if (st.counted < st.cats) "Portal totals are known for ${st.counted} of ${st.cats} categories, so the portal figures are a minimum. Use Count the whole catalog to complete them."
                        else "Portal totals are complete."
                    val full = line("Movies", st.movies, st.moviesTotal) + "\n" + line("Series", st.series, st.seriesTotal) + "\nChannels: %,d (the whole channel list is always loaded)".format(repo.channels.size) + "\n\n" + counted
                    SettingRow("Catalog status", if (st.moviesTotal > 0) "%,d of %,d movies".format(st.movies, st.moviesTotal) else "%,d movies saved".format(st.movies)) { learn = "Catalog status" to full }
                    SettingRow("Count the whole catalog", if (lib.counting.isNotEmpty()) lib.counting else "${st.counted} of ${st.cats} categories counted") { note = lib.countCatalog() }
                }
                SettingRow("Stream log", "Recent portal and stream requests, for troubleshooting") { showLog = true }
                if (repo.showAdult) {
                    SettingRow("Ratings checked", if (repo.lib.certTotal == 0) "Waiting for the catalog" else "%,d of %,d".format(repo.lib.certDone, repo.lib.certTotal)) {}
                    SettingRow("Scan now", "Check ratings now instead of in the background") {
                        repo.lib.certScanNow(); note = "Scanning ratings. Rows fill in as they are found"
                    }
                    SettingRow("Hide titles I have already played", (if (repo.store.hideSeen) "On" else "Off") + ". %,d remembered on this device. Private keeps no history; this only keeps played titles out of the catalogs".format(PrivateSeen.count(repo.store))) {
                        repo.store.hideSeen = !repo.store.hideSeen; repo.lib.privateChanged(); PrivateSeen.clearTick()
                        note = if (repo.store.hideSeen) "Played titles are hidden from the Private catalogs" else "Played titles show again"
                    }
                    SettingRow("Forget played titles", "Show everything again in the Private catalogs") {
                        PrivateSeen.clear(repo.store); repo.lib.privateChanged(); note = "Cleared"
                    }
                    SettingRow("Refresh Private list", if (PrivateScan.running) "Checking %,d of %,d R / TV-MA titles".format(PrivateScan.done, PrivateScan.total)
                        else "Check R and TV-MA titles again with AI (needs a Gemini key). %,d checked so far".format(Certs.verdictCount())) {
                        if (!Gemini.enabled) note = "Add a Gemini key in Settings > AI first"
                        else { PrivateScan.start(repo, redo = true); note = "Checking again. The Private lists fill in as answers arrive" }
                    }
                    SettingRow("Refresh Picked for you", "Ask AI for new Private picks from your favourites and swipes") {
                        if (!Gemini.enabled) note = "Add a Gemini key in Settings > AI first"
                        else { PrivateAi.ensure(repo, "movies", force = true); PrivateAi.ensure(repo, "series", force = true); note = "Asking for new picks" }
                    }
                }
                SettingRow(L.CHECK_UPDATE, Updater.statusLine()) {
                    note = "Checking for updates…"
                    scope.launch { note = Updater.check(ctx, s, manual = true).ifEmpty { Updater.statusLine().ifEmpty { "Up to date" } } }
                }
                val ver = remember { try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (e: Exception) { "?" } }
                Text(stringResource(R.string.app_name) + " version $ver", color = Pal.Dim, fontSize = Ts.CAPTION.sp, modifier = Modifier.padding(start = 6.dp, top = 2.dp, bottom = 4.dp))
                val hiddenRows = HomeHide.entries(repo.hidden)
                if (hiddenRows.isNotEmpty()) SettingRow("Hidden home rows", "${hiddenRows.size} hidden. Tap to show them again") { hiddenRows.forEach { repo.unhideRow(it) }; note = "Home rows are back" }
                val hiddenTitles = repo.hiddenTitleCount()
                if (hiddenTitles > 0) SettingRow("Hidden titles", "$hiddenTitles hidden. Tap to show them again") { repo.unhideAllTitles(); note = "Titles are back" }
                SettingRow(L.PORTAL_REPLIES) { learn = L.PORTAL_REPLIES to repo.debugLog() }
                SettingRow(L.LINK_DIAG, "Last channels tried") { learn = L.LINK_DIAG to LinkDiag.report() }
                SettingRow(L.CLEAR_INFO) { Tmdb.clearCache(); note = "Cleared" }
            }
        }
    }

    @Composable
    fun DetailPane(which: SettingsNav.Sec, modifier: Modifier) {
        Column(
            modifier.verticalScroll(rememberScrollState()).imePadding().onFocusChanged { inDetail = it.hasFocus },
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(which.title, color = Pal.Text, fontSize = Ts.HEAD.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 2.dp))
            if (statusText.isNotEmpty()) Text(statusText, color = Pal.Warn, fontSize = Ts.SECONDARY.sp, maxLines = 2, overflow = TextOverflow.Clip)
            Detail(which, Modifier.focusRequester(detailFr))
            Spacer(Modifier.height(40.dp))
        }
    }

    if (commonOnly) {
        // Opened from the profile screen: no profile is open yet, so only the common details
        LaunchedEffect(Unit) { delay(150); runCatching { detailFr.requestFocus() } }
        Box(Modifier.fillMaxSize().background(Pal.Bg), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxHeight().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Common settings", color = Pal.Text, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold)
                if (statusText.isNotEmpty()) Text(statusText, color = Pal.Warn, fontSize = Ts.SECONDARY.sp, maxLines = 2, overflow = TextOverflow.Clip)
                Detail(SettingsNav.Sec.SHARED, Modifier.focusRequester(detailFr))
                Spacer(Modifier.height(40.dp))
            }
        }
        return
    }
    Box(Modifier.fillMaxSize().background(Pal.Bg)) {
        if (showLog) InfoDialog("Stream log", repo.debugLog().ifBlank { "Nothing logged yet" }) { showLog = false }
        if (split) Row(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.width(240.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Settings", color = Pal.Text, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
                SettingsNav.ALL.forEach { x ->
                    // Focusing a section shows it on the right (Netflix style); Right / OK go into it
                    SettingRow(x.title, "", Modifier.focusRequester(secFr.getValue(x)).onFocusChanged { if (it.isFocused) { sec = x; note = "" } },
                        selected = sec == x) { runCatching { detailFr.requestFocus() } }
                }
            }
            sec?.let { DetailPane(it, Modifier.weight(1f).fillMaxHeight()) }
        } else {
            val cur = sec
            if (cur == null) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Settings", color = Pal.PrimaryText, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                    Avatar(52.dp)
                    Column(Modifier.weight(1f)) {
                        FitText(if (Cloud.signedIn) Cloud.name.ifEmpty { "Google account" } else "Not signed in", color = Pal.Text, fontSize = Ts.ROW.sp)
                        FitText(if (Cloud.signedIn) Cloud.email else "Sign in to sync your TV and phone", color = Pal.Dim, fontSize = Ts.SECONDARY.sp)
                    }
                }
                if (statusText.isNotEmpty()) Text(statusText, color = Pal.Warn, fontSize = Ts.SECONDARY.sp, maxLines = 2, overflow = TextOverflow.Clip)
                SettingsNav.ALL.forEach { x -> SettingRow(x.title) { sec = x; note = "" } }
            } else DetailPane(cur, Modifier.fillMaxSize().padding(16.dp))
        }
        learn?.let { (t, b) -> InfoDialog(t, b) { learn = null } }
        if (infoPop) ChoiceDialog("Channel info stays for", listOf(1, 2, 3, 5).map { n -> ((if (s.infoSecs == n) "✓  " else "") + "$n s") to { s.infoSecs = n; infoPop = false } },
            focusKey = "info-secs") { infoPop = false }
        if (clearHist) ChoiceDialog(SettingsLabels.CLEAR_HISTORY, listOf(
            SettingsLabels.CLEAR_DAY to { s.clearHistory(24 * 3600_000L); note = "Cleared last 24 hours"; clearHist = false },
            SettingsLabels.CLEAR_ALL to { s.clearHistory(); note = "All history cleared"; clearHist = false },
            SettingsLabels.CANCEL to { clearHist = false }), focusKey = "clear-history") { clearHist = false }
        when (wlPage) {
            "default" -> ChoiceDialog(SettingsLabels.DEFAULT_WATCHLIST, repo.watchLists.map { l ->
                ((if (l.id == repo.defaultList().id) "✓  " else "") + l.name) to { repo.setDefaultList(l.id); note = "${l.name} is now the default watchlist"; wlPage = "" }
            }, focusKey = "wl-default-settings") { wlPage = "" }
            "manage" -> WatchlistPicker(repo, null) { wlPage = "" }
        }
    }
}
