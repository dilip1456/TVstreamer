package tv.tvstreamer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "Who is watching?" (2.0). The text field at the top looks like a label ("Choose your profile") but takes text: the
 * hidden profile opens from it, and nothing on screen says so. Profiles below; PIN where one is set.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfilePicker(ps: ProfileStore, onCommon: () -> Repo, onPick: (String) -> Unit) {
    var list by remember { mutableStateOf(ps.list()) }
    var typed by remember { mutableStateOf("") }
    var pinFor by remember { mutableStateOf<Profile?>(null) }
    var editing by remember { mutableStateOf<Profile?>(null) }      // rename / colour dialog
    var adding by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Profile?>(null) }
    var pinStep by remember { mutableStateOf<Pair<Profile, String?>?>(null) }  // set PIN: first entry kept here
    var verifyFor by remember { mutableStateOf<Profile?>(null) }               // current PIN before changing it
    var confirmDelete by remember { mutableStateOf<Profile?>(null) }
    val kb = LocalSoftwareKeyboardController.current
    val firstFr = remember { FocusRequester() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var view by remember { mutableStateOf("picker") }   // picker, common (Google account, endpoint, MAC, serial), account
    fun reload() { list = ps.list() }
    // A profile change is pushed to Google at once (merged per profile, newest action wins), so the other devices see it
    fun changed() { reload(); if (Cloud.signedIn) runCatching { Cloud.syncNow() } }
    if (view != "picker") {
        // The common details are not part of any profile. Plain screen, no Repo needed for the fields.
        androidx.activity.compose.BackHandler { view = if (view == "account") "common" else "picker" }
        if (view == "account") {
            val tmp = remember { runCatching { onCommon() }.getOrNull() }
            if (tmp != null) AccountScreen(tmp) { view = "common" } else view = "common"
        } else { CommonSettings(onAccount = { view = "account" }, onDone = { view = "picker" }) }
        return
    }
    val focusId = list.firstOrNull { it.id == ps.last }?.id ?: list.firstOrNull()?.id
    LaunchedEffect(focusId) { delay(120); runCatching { firstFr.requestFocus() } }
    // Every time the profiles show: pull the list from Google (names, colours, PINs, secret phrase), then show it
    LaunchedEffect(Unit) {
        runCatching { onCommon() }
        // The account loads a moment after launch: give it a few seconds before deciding there is nothing to pull
        var w = 0
        while (!Cloud.signedIn && w++ < 10) delay(500)
        if (Cloud.signedIn) {
            Cloud.syncNow(); delay(600)
            var n = 0
            while (Cloud.busy && n++ < 120) delay(500)
            reload()
            delay(1500); reload()
        }
    }

    fun open(p: Profile) {
        if (manage) { menuFor = p; return }
        if (p.hasPin && !ps.trusted(p.id)) pinFor = p else { ps.last = p.id; onPick(p.id) }
    }

    Box(Modifier.fillMaxSize().background(Pal.Bg), contentAlignment = Alignment.Center) {
        GearButton(Modifier.align(Alignment.TopEnd).padding(16.dp)) { view = "common" }
        Column(Modifier.widthIn(max = 920.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(28.dp)) {
            KeyboardGate(Modifier.widthIn(max = 520.dp).fillMaxWidth(), shape = RoundedCornerShape(28.dp)) { inner ->
                androidx.compose.material3.TextField(
                    value = typed, onValueChange = {
                        typed = it.take(40)
                        // Auto login: the right secret phrase opens Private as soon as it is typed, no Done key needed
                        if (typed.length >= 4 && ps.phraseOk(typed)) { kb?.hide(); typed = ""; onPick(ProfileIds.ADULT) }
                    }, singleLine = true,
                    placeholder = { androidx.compose.material3.Text("Choose your profile", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontSize = 26.sp, color = Pal.Text) },
                    textStyle = androidx.compose.ui.text.TextStyle(textAlign = TextAlign.Center, fontSize = 26.sp, color = Pal.Text),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        kb?.hide()
                        val t = typed; typed = ""
                        if (ps.phraseOk(t)) onPick(ProfileIds.ADULT) else runCatching { firstFr.requestFocus() }
                    }),
                    colors = androidx.compose.material3.TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = Pal.Primary),
                    modifier = inner.fillMaxWidth()
                )
            }
            // One row; it scrolls sideways when there are more profiles than the screen is wide
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.Top) {
                list.forEachIndexed { i, p ->
                    ProfileTile(p.name, p.color, if (p.hasPin) "🔒" else "", if (p.id == focusId) Modifier.focusRequester(firstFr) else Modifier) { open(p) }
                }
                if (list.size < 6) ProfileTile("Add profile", 0xFF3A4252.toInt(), "+", Modifier) { adding = true }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(if (manage) "Done" else "Manage profiles", { manage = !manage }, selected = manage, size = 18)
            }
            if (manage) Label("Pick a profile to rename it, set a PIN or delete it", Ts.SECONDARY, Pal.Dim)
        }
    }

    pinFor?.let { p ->
        PinDialog("PIN for ${p.name}", "Enter 4 digits", ps::lockedFor, { pinFor = null }) { pin ->
            if (ps.tryPin(p.id, pin)) { ps.last = p.id; ps.trust(p.id); pinFor = null; onPick(p.id); true } else false
        }
    }
    verifyFor?.let { p ->
        PinDialog("Current PIN", p.name, ps::lockedFor, { verifyFor = null }) { pin ->
            if (ps.tryPin(p.id, pin)) { verifyFor = null; pinStep = p to null; true } else false
        }
    }
    pinStep?.let { (p, first) ->
        // key: the second step is a new dialog with empty digits (the old one kept its four digits and could not be typed into)
        androidx.compose.runtime.key(first != null) {
            PinDialog(if (first == null) "New PIN for ${p.name}" else "Repeat the PIN", if (first == null) "4 digits" else "Type the same 4 digits again", { 0L }, { pinStep = null }) { pin ->
                if (first == null) { pinStep = p to pin; true }
                else if (first == pin) { ps.setPin(p.id, pin); pinStep = null; changed(); true } else { pinStep = p to null; true }
            }
        }
    }
    if (adding) ProfileEditDialog("New profile", "", ProfileColors.ALL[list.size % ProfileColors.ALL.size], "Create", { adding = false }) { n, c ->
        ps.add(n, c)?.let { adding = false; ps.markNeedsLanguages(it.id); changed() }
    }
    editing?.let { p ->
        ProfileEditDialog("Rename ${p.name}", p.name, p.color, "Save", { editing = null }) { n, c -> ps.rename(p.id, n, c); editing = null; changed() }
    }
    menuFor?.let { p ->
        val opts = ArrayList<Pair<String, () -> Unit>>()
        opts += "Rename or change colour" to { menuFor = null; editing = p }
        opts += (if (p.hasPin) "Change PIN" else "Set a PIN") to { menuFor = null; if (p.hasPin) verifyFor = p else pinStep = p to null }
        if (p.hasPin) opts += "Remove PIN" to { menuFor = null; ps.setPin(p.id, ""); changed() }
        if (p.id != ProfileIds.MAIN) opts += "Delete profile" to { menuFor = null; confirmDelete = p }
        ChoiceDialog(p.name, opts, onClose = { menuFor = null })
    }
    confirmDelete?.let { p ->
        ChoiceDialog("Delete ${p.name}? Its favourites and history on this device go too.", listOf(
            "Delete" to { ps.delete(p.id); confirmDelete = null; changed() }, "Cancel" to { confirmDelete = null }), onClose = { confirmDelete = null })
    }
}

@Composable
private fun GearButton(modifier: Modifier, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    Box(modifier.size(48.dp).clip(CircleShape).onFocusChanged { f = it.isFocused }
        .background(if (f) Pal.FocusBg else Pal.Soft).clickable(onClick = onClick)
        .semantics { contentDescription = "Common settings" }, contentAlignment = Alignment.Center) {
        androidx.compose.material3.Text("⚙", color = if (f) Pal.OnFocusPill else Pal.Text, fontSize = 24.sp)
    }
}

@Composable
private fun ProfileTile(name: String, color: Int, badge: String, modifier: Modifier, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    Column(modifier.width(100.dp).clip(RoundedCornerShape(Radii.card)).onFocusChanged { f = it.isFocused }
        .background(if (f) Pal.FocusBg else Color.Transparent).clickable(onClick = onClick).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(84.dp).clip(CircleShape).background(Color(color)), contentAlignment = Alignment.Center) {
            androidx.compose.material3.Text(if (badge == "+") "+" else name.take(1).uppercase(), color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.Bold)
        }
        Label(name + if (badge == "🔒") " 🔒" else "", Ts.ROW, if (f) Pal.OnFocusPill else Pal.Text)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileEditDialog(title: String, name0: String, color0: Int, ok: String, onClose: () -> Unit, onSave: (String, Int) -> Unit) {
    var name by remember { mutableStateOf(name0) }
    var color by remember { mutableIntStateOf(color0) }
    val fieldFr = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(100); runCatching { fieldFr.requestFocus() } }
    PopupFrame(onClose) {
        Column(
            Modifier.widthIn(min = 280.dp, max = 480.dp).padding(16.dp).background(Pal.Surface.copy(alpha = 0.98f), RoundedCornerShape(Radii.panel))
                .border(1.dp, Pal.Outline, RoundedCornerShape(Radii.panel)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Label(title, Ts.TITLE, Pal.Text)
            Box(Modifier.focusRequester(fieldFr)) { SettingField("Name", name) { name = it.take(20) } }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ProfileColors.ALL.forEach { c ->
                    var f by remember { mutableStateOf(false) }
                    Box(Modifier.size(44.dp).clip(CircleShape).background(Color(c)).onFocusChanged { f = it.isFocused }
                        .then(if (f) Modifier.border(3.dp, Color.White, CircleShape) else Modifier)
                        .clickable { color = c }, contentAlignment = Alignment.Center) { if (c == color) androidx.compose.material3.Text("✓", color = Color.White, fontSize = 20.sp) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(ok, { if (name.isNotBlank()) onSave(name, color) }, primary = true, size = Ts.ROW)
                PillButton("Cancel", onClose, size = Ts.ROW)
            }
        }
    }
}

/** A 4 digit PIN pad that works with the remote (D-pad + OK) and with number keys. [onDone] returns true when the PIN was accepted. */
@Composable
fun PinDialog(title: String, hint: String, lockedMs: () -> Long, onClose: () -> Unit, onDone: (String) -> Boolean) {
    var pin by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var wait by remember { mutableLongStateOf(lockedMs()) }
    val firstFr = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(100); runCatching { firstFr.requestFocus() } }
    LaunchedEffect(wait > 0) { while (wait > 0) { delay(1000); wait = lockedMs() } }
    fun press(d: Int) {
        if (wait > 0 || pin.length >= 4) return
        pin += d
        if (pin.length == 4) {
            val ok = onDone(pin)
            if (!ok) { pin = ""; wait = lockedMs(); msg = if (wait > 0) "Too many tries" else "Wrong PIN" } else msg = ""
        }
    }
    PopupFrame(onClose) {
        Column(Modifier.widthIn(max = 360.dp).padding(16.dp).background(Pal.Surface.copy(alpha = 0.98f), RoundedCornerShape(Radii.panel)).border(1.dp, Pal.Outline, RoundedCornerShape(Radii.panel)).padding(20.dp)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val c = e.nativeKeyEvent.keyCode
                val d = when (c) { in 7..16 -> c - 7; in 144..153 -> c - 144; else -> -1 }
                when { d >= 0 -> { press(d); true }; c == 67 -> { pin = pin.dropLast(1); true }; else -> false }
            },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Label(title, Ts.TITLE, Pal.Text)
            Label(if (wait > 0) "Try again in ${(wait + 999) / 1000} s" else if (msg.isNotEmpty()) msg else hint, Ts.SECONDARY, if (msg.isNotEmpty() || wait > 0) Pal.Warn else Pal.Dim)
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                repeat(4) { i -> Box(Modifier.size(16.dp).clip(CircleShape).background(if (i < pin.length) Pal.Primary else Pal.Soft2)) }
            }
            val rows = listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7, 8, 9), listOf(-1, 0, -2))
            rows.forEachIndexed { r, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEachIndexed { c, k ->
                        val label = when (k) { -1 -> "⌫"; -2 -> "✕"; else -> "$k" }
                        PadKey(label, if (r == 0 && c == 0) Modifier.focusRequester(firstFr) else Modifier) {
                            when (k) { -1 -> pin = pin.dropLast(1); -2 -> onClose(); else -> press(k) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PadKey(label: String, modifier: Modifier, onClick: () -> Unit) {
    var f by remember { mutableStateOf(false) }
    Box(modifier.size(78.dp, 56.dp).clip(RoundedCornerShape(Radii.row)).onFocusChanged { f = it.isFocused }
        .background(if (f) Pal.FocusBg else Pal.Soft).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        androidx.compose.material3.Text(label, color = if (f) Pal.OnFocusPill else Pal.Text, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
    }
}


/** Common to every profile: Google account, portal, MAC, serial, lock password and all API keys. Self-contained. */
@Composable
fun CommonSettings(onAccount: () -> Unit, onDone: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val store = remember { runCatching { Store(ctx.applicationContext, ProfileIds.MAIN) }.getOrNull() }
    val crash = remember { CrashNote.last(ctx) }
    var ready by remember { mutableStateOf(false) }
    val f = remember { mutableStateListOf("", "", "", "", "", "", "", "", "", "", "") }   // portal mac serial pw tmdb omdb gemini osKey osUser osPass subdl
    var note by remember { mutableStateOf(if (store == null) "Could not open the saved settings" else "") }
    LaunchedEffect(store) {
        val st = store ?: return@LaunchedEffect
        val v = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { listOf(st.portal, st.mac, st.serial, st.password, st.tmdbKey, st.omdbKey, st.geminiKey, st.osKey, st.osUser, st.osPass, st.subdlKey) }.getOrNull()
        }
        if (v != null) v.forEachIndexed { i, x -> f[i] = x } else note = "Could not read the saved settings"
        ready = true
    }
    fun link(url: String) { if (!openUrl(ctx, url)) note = "No browser here. Open $url on a phone" }
    val signed = runCatching { Cloud.signedIn }.getOrDefault(false)
    val who = runCatching { Cloud.email }.getOrDefault("")
    var page by remember { mutableStateOf("main") }   // main, portal, keys
    androidx.activity.compose.BackHandler(page != "main") { page = "main" }
    val keysSet = (4..10).count { f[it].isNotBlank() && it != 8 && it != 9 }
    fun savePortal() {
        val st = store
        if (st == null) note = "Nothing saved" else runCatching {
            st.portal = f[0]; st.mac = f[1].trim().uppercase(); st.serial = f[2].trim(); st.password = f[3]
            note = "Portal saved. Open a profile to load it."
        }.onFailure { note = "Save failed: ${it.message}" }
    }
    fun saveKeys() {
        val st = store
        if (st == null) { note = "Nothing saved"; return }
        runCatching {
            st.tmdbKey = f[4]; st.omdbKey = f[5]; st.osKey = f[7]; st.subdlKey = f[10]
            if (f[8] != st.osUser) st.osUser = f[8]
            if (f[9] != st.osPass) st.osPass = f[9]
            Tmdb.setKeys(f[4], f[5]); st.geminiKey = f[6]; Gemini.useKey(f[6])
        }.onFailure { note = "Save failed: ${it.message}"; return }
        note = "Testing keys…"
        scope.launch {
            val parts = mutableListOf<String>()
            if (f[4].isNotBlank() || f[5].isNotBlank()) parts += kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Tmdb.test(f[4], f[5]) }
            if (f[6].isNotBlank()) parts += kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Gemini.test(f[6]) }
            if (f[7].isNotBlank()) parts += "OpenSubtitles saved"
            if (f[10].isNotBlank()) parts += "SubDL saved"
            note = parts.joinToString(" · ").ifEmpty { "Saved" }
        }
    }
    Box(Modifier.fillMaxSize().background(Pal.Bg), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxHeight().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.compose.material3.Text(when (page) { "portal" -> "Portal"; "keys" -> "API keys"; else -> "Common settings" },
                color = Pal.Text, fontSize = Ts.TITLE.sp, fontWeight = FontWeight.SemiBold)
            if (note.isNotEmpty()) androidx.compose.material3.Text(note, color = Pal.Warn, fontSize = Ts.SECONDARY.sp, maxLines = 3)
            when {
                page == "portal" && ready -> {
                    SettingField("Portal URL", f[0]) { f[0] = it }
                    SettingField("MAC address", f[1]) { f[1] = it }
                    SettingField("Serial number", f[2]) { f[2] = it }
                    SettingField("Lock password", f[3], password = true) { f[3] = it }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton("Save", { savePortal() }, primary = true, compact = true)
                        PillButton("Back", { page = "main" }, compact = true)
                    }
                }
                page == "keys" && ready -> {
                    FieldWithLink({ SettingField("TMDB", f[4], password = true) { f[4] = it } }, "Get key") { link(TMDB_KEY_URL) }
                    FieldWithLink({ SettingField("OMDb", f[5], password = true) { f[5] = it } }, "Get key") { link(OMDB_KEY_URL) }
                    FieldWithLink({ SettingField("Gemini", f[6], password = true) { f[6] = it } }, "Get key") { link(Gemini.KEY_URL) }
                    FieldWithLink({ SettingField("OpenSubtitles", f[7], password = true) { f[7] = it } }, "Get key") { link(OpenSubs.KEY_URL) }
                    SettingField("OpenSubtitles user", f[8]) { f[8] = it }
                    SettingField("OpenSubtitles password", f[9], password = true) { f[9] = it }
                    FieldWithLink({ SettingField("SubDL", f[10], password = true) { f[10] = it } }, "Get key") { link(SubDl.KEY_URL) }
                    androidx.compose.material3.Text("All optional. They sync with your Google account.", color = Pal.Dim, fontSize = Ts.CAPTION.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton("Save and test", { saveKeys() }, primary = true, compact = true)
                        PillButton("Back", { page = "main" }, compact = true)
                    }
                }
                else -> {
                    SettingRow("Google account", if (signed) who.ifEmpty { "Signed in" } else "Not signed in") { onAccount() }
                    if (signed) SettingRow("Push to Drive", Cloud.status.ifBlank { "Sync profiles now" }) {
                        runCatching { Cloud.syncNow() }; note = "Syncing profiles with your Google account…"
                    }
                    SettingRow("Portal", if (!ready) "Loading…" else f[0].removePrefix("http://").removePrefix("https://").substringBefore('/').ifBlank { "Not set" }) { if (ready) page = "portal" }
                    SettingRow("API keys", if (!ready) "Loading…" else "$keysSet of 5 set") { if (ready) page = "keys" }
                    if (crash.isNotEmpty()) SettingRow("Last crash report", crash.lineSequence().firstOrNull().orEmpty().take(60)) {
                        note = if (copyText(ctx, "Crash report", crash)) "Report copied to the clipboard" else "Could not copy"
                    }
                    Spacer(Modifier.height(4.dp))
                    PillButton("Back", onDone, compact = true)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
