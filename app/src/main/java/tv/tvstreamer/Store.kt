package tv.tvstreamer

import android.content.Context
import android.os.Environment
import org.json.JSONObject
import android.content.SharedPreferences
import org.json.JSONArray
import java.io.File

class Store(ctx: Context, val profile: String = ProfileIds.MAIN) {
    private val common: SharedPreferences = ctx.getSharedPreferences("data", Context.MODE_PRIVATE)
    /** Main keeps the original file (nothing to migrate); every other profile has its own. */
    private val p: SharedPreferences =
        if (profile == ProfileIds.MAIN) common else ProfilePrefs(common, ctx.getSharedPreferences("data_$profile", Context.MODE_PRIVATE))
    private val dir: File = ctx.filesDir
    /** Where this profile's own files live (Main: the app folder, as before). */
    private val ownDir: File = if (profile == ProfileIds.MAIN) ctx.filesDir else File(ctx.filesDir, "profiles/$profile")
    private fun fileOf(name: String): File = if (name in OWN_FILES || name.startsWith("shelves_")) File(ownDir, name) else File(dir, name)
    /** The Google sync belongs to Main (the other profiles stay on this device). */
    val syncAllowed: Boolean get() = profile == ProfileIds.MAIN

    /** Titles and channels moved to adult mode by the owner (device wide, so every profile agrees). */
    var adultMarks: Set<String>
        get() = (p.getString("adult_marks", "") ?: "").split("\n").filter { it.isNotEmpty() }.toSet()
        set(v) { p.edit().putString("adult_marks", v.joinToString("\n")).apply(); AdultContent.marks = v }
    /** Titles the owner removed from Private mode (device wide). */
    var adultOff: Set<String>
        get() = (p.getString("adult_off", "") ?: "").split("\n").filter { it.isNotEmpty() }.toSet()
        set(v) { p.edit().putString("adult_off", v.joinToString("\n")).apply(); AdultContent.off = v }
    private val appCtx: Context = ctx.applicationContext

    // Prefs + internal file (always writable) + external file (survives reinstall)
    private val sec: SharedPreferences = ctx.getSharedPreferences("secure", Context.MODE_PRIVATE)
    /** API keys and logins for subtitles / metadata / AI: common to every profile, like the portal login. */
    private val keys: SharedPreferences = sec
    private val internalCfg: File = File(dir, "config.json")
    private val externalCfg: File = File(Environment.getExternalStorageDirectory(), "TVStreamer/config.json")

    init { loadConfig() }

    private fun loadConfig() {
        val sources = listOf(internalCfg, externalCfg)
        for (f in sources) {
            runCatching {
                if (f.exists()) {
                    val o = JSONObject(f.readText())
                    if (portal.isEmpty() && o.optString("portal").isNotEmpty()) portal = o.optString("portal")
                    if (mac.isEmpty() && o.optString("mac").isNotEmpty()) mac = o.optString("mac")
                    if (serial.isEmpty() && o.optString("serial").isNotEmpty()) serial = o.optString("serial")
                    if (password.isEmpty() && o.optString("pw").isNotEmpty()) password = o.optString("pw")
                    if (o.optString("source_type").isNotEmpty() && sec.getString("source_type", null) == null) sourceType = o.optString("source_type")
                    if (xtUrl.isEmpty() && o.optString("xt_url").isNotEmpty()) xtUrl = o.optString("xt_url")
                    if (xtUser.isEmpty() && o.optString("xt_user").isNotEmpty()) xtUser = o.optString("xt_user")
                    if (xtPass.isEmpty() && o.optString("xt_pass").isNotEmpty()) xtPass = o.optString("xt_pass")
                }
            }
        }
    }

    private fun saveConfig() {
        val json = JSONObject()
            .put("portal", portal)
            .put("mac", mac)
            .put("serial", serial)
            .put("pw", password)
            .put("source_type", sourceType)
            .put("xt_url", xtUrl)
            .put("xt_user", xtUser)
            .put("xt_pass", xtPass)
            .toString()
        runCatching { internalCfg.writeText(json) }
        runCatching {
            externalCfg.parentFile?.mkdirs()
            externalCfg.writeText(json)
        }
    }

    var portal: String
        get() = sec.getString("portal", "") ?: ""
        set(v) { sec.edit().putString("portal", v.trim()).commit(); saveConfig() }

    var mac: String
        get() = sec.getString("mac", "") ?: ""
        set(v) { sec.edit().putString("mac", v.trim()).commit(); saveConfig() }

    var serial: String
        get() = sec.getString("serial", "") ?: ""
        set(v) { sec.edit().putString("serial", v.trim()).commit(); saveConfig() }

    var password: String
        get() = sec.getString("pw", "") ?: ""
        set(v) { sec.edit().putString("pw", v).commit(); saveConfig() }

    /** "stalker" (default, MAC-based portal) or "xtream" (Xtream Codes API: server + user + pass). */
    var sourceType: String
        get() = sec.getString("source_type", "stalker") ?: "stalker"
        set(v) { sec.edit().putString("source_type", v).commit(); saveConfig() }

    var xtUrl: String
        get() = sec.getString("xt_url", "") ?: ""
        set(v) { sec.edit().putString("xt_url", XtreamParser.normalizeServerUrl(v)).commit(); saveConfig() }

    var xtUser: String
        get() = sec.getString("xt_user", "") ?: ""
        set(v) { sec.edit().putString("xt_user", v.trim()).commit(); saveConfig() }

    var xtPass: String
        get() = sec.getString("xt_pass", "") ?: ""
        set(v) { sec.edit().putString("xt_pass", v.trim()).commit(); saveConfig() }

    var hidden: Set<String>
        get() = p.getStringSet("hidden", emptySet())?.toSet() ?: emptySet()
        set(v) { p.edit().putStringSet("hidden", v.toSet()).apply() }

    /**
     * 2.15.15: Settings > Clear & reload. Wipes every per-profile personal record that points at titles from the
     * old catalog — favourites, hidden, history, resume / continue watching, recent channels, saved catalogs, Swipe
     * decisions and taste, Private "seen", parental-guide marks, custom categories, channel names, and saved
     * sort / language picks. Portal, MAC, Xtream server/user/pass and the other account-level secrets in [sec] are
     * untouched, so this can't log you out or lose the provider you just set up.
     */
    fun wipePersonalData() { p.edit().clear().apply() }

    fun list(name: String): List<Item> =
        runCatching { JSONArray(p.getString(name, "[]")).toItems() }.getOrDefault(emptyList())

    fun saveList(name: String, l: List<Item>) {
        p.edit().putString(name, itemsJson(l).toString()).apply()
    }

    /** Watchlists the user made (1.97), JSON (see WatchLists). A plain string pref, so it syncs like other settings. */
    var watchlistsJson: String
        get() = p.getString(WatchLists.PREF, "") ?: ""
        set(v) { p.edit().putString(WatchLists.PREF, v).apply() }
    /** Catalogs saved with filter conditions (see SavedCatalogs). A plain string pref, so it syncs like other settings. */
    var savedCatalogsJson: String
        get() = p.getString(SavedCatalogs.PREF, "") ?: ""
        set(v) { p.edit().putString(SavedCatalogs.PREF, v).apply() }
    /** Titles decided on in Swipe mode (JSON list of keys): never offered again. Plain string pref, so it syncs. */
    var swipedJson: String
        get() = p.getString("swiped", "") ?: ""
        set(v) { p.edit().putString("swiped", v).apply() }
    /** Titles already played in Private mode (see PrivateSeen). Stays on this device. */
    var privateSeenJson: String
        get() = p.getString("private_seen", "") ?: ""
        set(v) { p.edit().putString("private_seen", v).apply() }
    /** Private mode: keep titles already played out of the catalogs (default on). */
    var hideSeen: Boolean
        get() = p.getBoolean("private_hide_seen", true)
        set(v) { p.edit().putBoolean("private_hide_seen", v).apply() }
    /** What Swipe learned: names liked (right) and passed (left), newest last. Stays on this device. */
    var swipeTasteJson: String
        get() = p.getString("swipe_taste", "") ?: ""
        set(v) { p.edit().putString("swipe_taste", v).apply() }
    /** Id of the default watchlist ("" = My List). */
    var watchlistDefault: String
        get() = p.getString(WatchLists.PREF_DEFAULT, "") ?: ""
        set(v) { p.edit().putString(WatchLists.PREF_DEFAULT, v).apply() }
    /** Name the user gave the built-in My List ("" = My List). */
    var myListName: String
        get() = p.getString(WatchLists.PREF_MY_NAME, "") ?: ""
        set(v) { p.edit().putString(WatchLists.PREF_MY_NAME, v).apply() }

    fun addRecent(i: Item) {
        if (profile == ProfileIds.ADULT) return                // 2.14.2: Private mode leaves no watch history at all
        if (i.locked) return
        saveList("recent", (listOf(i) + list("recent").filter { it.key != i.key }).take(30))
    }

    private fun resumeArray(): JSONArray =
        runCatching { JSONArray(p.getString("resume", "[]")) }.getOrDefault(JSONArray())

    /** [force] is for an explicit "mark watched"; playing in Private mode never records a resume point or history. */
    fun saveResume(i: Item, pos: Long, dur: Long, force: Boolean = false) {
        if (profile == ProfileIds.ADULT && !force) {
            // No history in Private mode; a title played for a couple of minutes (or a tenth of it) is only remembered as seen
            if (i.kind == "vod" && dur > 0 && (pos >= 120_000L || pos * 10 >= dur)) PrivateSeen.add(this, i)
            return
        }
        if (profile == ProfileIds.ADULT && i.kind == "vod") PrivateSeen.add(this, i)   // an explicit "mark watched"
        if (i.locked && profile != ProfileIds.ADULT) return
        val old = resumeArray()
        val out = JSONArray()
        out.put(i.toJson().put("p", pos).put("d", dur).put("t", System.currentTimeMillis()))
        for (x in 0 until old.length()) {
            val o = old.getJSONObject(x)
            if ("${o.getString("k")}:${o.getString("i")}" != i.key) out.put(o)
            if (out.length() >= 40) break
        }
        p.edit().putString("resume", out.toString()).apply()
    }


    fun continueList(): List<Pair<Item, Long>> {
        val a = resumeArray()
        val out = mutableListOf<Pair<Item, Long>>()
        for (x in 0 until a.length()) {
            val o = a.getJSONObject(x)
            val pos = o.optLong("p")
            val d = o.optLong("d")
            if (pos > 30000 && (d <= 0 || pos < d * 0.95)) out += Item.from(o) to pos
        }
        return out
    }

    /** Continue watching records with their length and when each was last played (for the TV home screen row). */
    fun continueRecords(): List<HomeRowsPlan.Resume> {
        val a = resumeArray()
        return (0 until a.length()).mapNotNull { x ->
            runCatching { val o = a.getJSONObject(x); HomeRowsPlan.Resume(Item.from(o), o.optLong("p"), o.optLong("d"), o.optLong("t")) }.getOrNull()
        }
    }

    fun customCats(): Map<String, List<Item>> {
        val raw = p.getString("custom_cats", "{}") ?: "{}"
        return try {
            val o = org.json.JSONObject(raw)
            o.keys().asSequence().associateWith { k -> o.getJSONArray(k).toItems() }
        } catch (_: Exception) { emptyMap() }
    }
    /** My Channels folders (the source of truth for favourite channels) with the user's folder order. */
    fun folders(): FolderSet {
        val order = runCatching { JSONArray(p.getString("folder_order", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } } }
            .getOrDefault(emptyList())
        return FolderSet(customCats(), order)
    }
    fun saveFolders(f: FolderSet) {
        val o = org.json.JSONObject()
        f.names.forEach { n -> o.put(n, itemsJson(f.items(n))) }
        p.edit().putString("custom_cats", o.toString()).putString("folder_order", JSONArray(f.names).toString()).apply()
    }
    /** Old favourite channels were moved into folders once (local flag, see Repo). */
    var favChannelsMigrated: Boolean
        get() = p.getString("fav_ch_migrated", "") == "1"
        set(v) { p.edit().putString("fav_ch_migrated", if (v) "1" else "").apply() }

    /** Custom channel display names: channel key -> name. */
    fun chNames(): Map<String, String> = runCatching {
        val o = JSONObject(p.getString("ch_names", "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap())
    fun saveChNames(m: Map<String, String>) {
        p.edit().putString("ch_names", JSONObject().also { o -> m.forEach { (k, v) -> o.put(k, v) } }.toString()).apply()
    }

    /** User arranged order of categories by kind ("itv" or "vod"). Ids not listed keep the portal order after these. */
    fun catOrder(kind: String): List<String> =
        runCatching { JSONArray(p.getString("order_$kind", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } } }
            .getOrDefault(emptyList())

    fun saveCatOrder(kind: String, ids: List<String>) {
        p.edit().putString("order_$kind", JSONArray(ids).toString()).apply()
    }

    fun removeResume(key: String) {
        val old = resumeArray()
        val out = JSONArray()
        for (x in 0 until old.length()) {
            val o = old.getJSONObject(x)
            if ("${o.getString("k")}:${o.getString("i")}" != key) out.put(o)
        }
        p.edit().putString("resume", out.toString()).apply()
    }

    fun resumeInfo(i: Item): Pair<Long, Long> {
        val a = resumeArray()
        for (x in 0 until a.length()) {
            val o = a.getJSONObject(x)
            if ("${o.getString("k")}:${o.getString("i")}" == i.key) return o.optLong("p") to o.optLong("d")
        }
        return 0L to 0L
    }

    /** App theme: dark (default), light or system. Synced. */
    var theme: String
        get() = p.getString("theme", "dark") ?: "dark"
        set(v) { p.edit().putString("theme", v).apply() }

    /** Player picture mode: fit, fill or zoom. */
    var aspect: String
        get() = p.getString("aspect", "fit") ?: "fit"
        set(v) { p.edit().putString("aspect", v).apply() }

    /** Where the player's option bar sits: bottom, left or right. */
    var barPos: String
        get() = p.getString("bar_pos", "bottom") ?: "bottom"
        set(v) { p.edit().putString("bar_pos", v).apply() }

    /** In-app updater: "ask" (Ask once, default) or "auto". */
    var updateMode: UpdateLogic.Mode
        get() = UpdateLogic.Mode.parse(p.getString("update_mode", "auto"))
        set(v) { p.edit().putString("update_mode", UpdateLogic.Mode.encode(v)).apply() }

    /** Version code the user dismissed in Ask-once mode (device-local; 0 = none). */
    var updateDeclinedCode: Long
        get() = p.getString("update_declined", "0")?.toLongOrNull() ?: 0L
        set(v) { p.edit().putString("update_declined", v.toString()).apply() }

    /**
     * Phone / mobile: start the player in landscape. Default off — playback starts (and browsing stays) in
     * portrait; a Fullscreen control in the player switches to landscape. Fire TV ignores this.
     */
    var phoneStartLandscape: Boolean
        get() = (p.getString("phone_start_land", "0") ?: "0") != "0"
        set(v) { p.edit().putString("phone_start_land", if (v) "1" else "0").apply() }

    /** Play the next episode automatically at the end of an episode (Settings > Player). Synced; default on. */
    var autoNext: Boolean
        get() = (p.getString("auto_next", "1") ?: "1") != "0"
        set(v) { p.edit().putString("auto_next", if (v) "1" else "0").apply() }

    /**
     * Settings > Sensitive Content Only. On = lists show ONLY password-controlled titles and channels (see [AdultContent]).
     * Synced; default off (a fresh install shows the normal catalog). Playing a locked item still needs the lock password.
     */
    var showAdult: Boolean
        get() = profile == ProfileIds.ADULT   // 2.0: normal profiles never show adult items; the hidden profile shows only those
        set(@Suppress("UNUSED_PARAMETER") v) {}

    /** Preferred audio language ("" = the stream's default). Synced. */
    var audioLang: String
        get() = p.getString("audio_lang", "") ?: ""
        set(v) { p.edit().putString("audio_lang", v).apply() }

    /** Preferred subtitles: "" = the stream's default, "off", or a language code. Synced. */
    var subLang: String
        get() = p.getString("sub_lang", "") ?: ""
        set(v) { p.edit().putString("sub_lang", v).apply() }

    /** Per-series audio / subtitle choices (JSON, see TrackPrefs). Synced. */
    var seriesTracks: String
        get() = p.getString("series_tracks", "") ?: ""
        set(v) { p.edit().putString("series_tracks", v).apply() }

    /** Live countries to show (empty = every country). Per profile. */
    var liveCountries: Set<String>
        get() = p.getStringSet("live_countries", emptySet())?.toSet() ?: emptySet()
        set(v) { p.edit().putStringSet("live_countries", v).apply() }
    /** Seconds the channel strip stays on screen after zapping (1, 2, 3 or 5). Per profile. */
    var infoSecs: Int
        get() = p.getInt("info_secs", 2).coerceIn(1, 10)
        set(v) { p.edit().putInt("info_secs", v).apply() }
    /** Subtitle text size: small, normal, large or huge. Synced. */
    var subSize: String
        get() = p.getString("sub_size", "normal") ?: "normal"
        set(v) { p.edit().putString("sub_size", v).apply() }

    /** OpenSubtitles.com API key (the user's own, optional). Private prefs only, never in the repo; synced with the other keys. */
    var osKey: String
        get() = keys.getString("os_key", "") ?: ""
        set(v) { keys.edit().putString("os_key", v.trim()).apply() }

    /** Optional OpenSubtitles login (20 downloads a day instead of 5). Private prefs only; not synced. */
    var osUser: String
        get() = keys.getString("os_user", "") ?: ""
        set(v) { keys.edit().putString("os_user", v.trim()).remove("os_token").remove("os_login_failed").apply() }
    var osPass: String
        get() = keys.getString("os_pass", "") ?: ""
        set(v) { keys.edit().putString("os_pass", v).remove("os_token").remove("os_login_failed").apply() }
    var osToken: String
        get() = keys.getString("os_token", "") ?: ""
        set(v) { keys.edit().putString("os_token", v).apply() }
    var osTokenUntil: Long
        get() = keys.getLong("os_token_until", 0)
        set(v) { keys.edit().putLong("os_token_until", v).apply() }
    var osLoginFailed: String
        get() = keys.getString("os_login_failed", "") ?: ""
        set(v) { keys.edit().putString("os_login_failed", v).apply() }
    /** SubDL API key (the user's own, optional). Private prefs; synced with the other keys. */
    var subdlKey: String
        get() = keys.getString("subdl_key", "") ?: ""
        set(v) { keys.edit().putString("subdl_key", v.trim()).apply() }
    /** "Daily quota used up until" per subtitle source (epoch ms). */
    var osQuotaUntil: Long
        get() = p.getLong("os_quota_until", 0)
        set(v) { p.edit().putLong("os_quota_until", v).apply() }
    var subdlQuotaUntil: Long
        get() = p.getLong("subdl_quota_until", 0)
        set(v) { p.edit().putLong("subdl_quota_until", v).apply() }

    /** TMDB v3 API key (or v4 read token) and optional OMDb key. Stored only in the private "secure" prefs, never in the repo. */
    var tmdbKey: String
        get() = keys.getString("tmdb_key", "") ?: ""
        set(v) { keys.edit().putString("tmdb_key", v.trim()).apply() }

    var omdbKey: String
        get() = keys.getString("omdb_key", "") ?: ""
        set(v) { keys.edit().putString("omdb_key", v.trim()).apply() }

    /** Encrypted prefs (Android Keystore AES-256) for the Gemini key; app-private plain prefs if the device can't encrypt. */
    private val enc: SharedPreferences by lazy {
        runCatching {
            val mk = androidx.security.crypto.MasterKey.Builder(appCtx).setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM).build()
            androidx.security.crypto.EncryptedSharedPreferences.create(appCtx, "secure_ai", mk,
                androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
        }.getOrElse { keys }
    }

    /** The user's own Google Gemini API key (Settings > AI). Never in the repo; synced with the other keys. */
    var geminiKey: String
        get() = runCatching { enc.getString("gemini_key", "") }.getOrNull() ?: ""   // unreadable after a restore to another device: treat as unset
        set(v) { if (v.trim() != geminiKey) { runCatching { enc.edit().putString("gemini_key", v.trim()).apply() }; if (!muted) onChange?.invoke() } }

    /** Everything played (newest first, up to 40), finished or not: watch history for suggestions. */
    fun history(): List<Item> = resumeArray().let { a -> (0 until a.length()).mapNotNull { runCatching { Item.from(a.getJSONObject(it)) }.getOrNull() } }

    /** When the library last asked the portal for new titles (see RefreshPolicy). Device-only, not synced. */
    var refreshPolicy: String
        get() = p.getString("refresh_policy", "") ?: ""
        set(v) { p.edit().putString("refresh_policy", v).apply() }

    /** Hours after which Movies / Series may pull the portal again (also the first launch of a new day). Device-only. */
    var catalogRefreshHours: Int
        get() = p.getInt("catalog_refresh_hours", CatalogStale.DEFAULT_HOURS).let { if (it in CatalogStale.HOURS) it else CatalogStale.DEFAULT_HOURS }
        set(v) { p.edit().putInt("catalog_refresh_hours", if (v in CatalogStale.HOURS) v else CatalogStale.DEFAULT_HOURS).apply() }

    /** Remote button mapping (JSON, see Keys). */
    var keymap: String
        get() = p.getString("keymap", "") ?: ""
        set(v) { p.edit().putString("keymap", v).apply() }

    /** Languages picked for a tab ("movies" / "series"). null = never chosen (show everything). */
    /** The order of the Live TV categories on the left (News, Sports ...), as set with Reorder category. */
    var liveTypeOrder: List<String>
        get() = (p.getString("live_type_order", "") ?: "").split("|").filter { it.isNotEmpty() }
        set(v) { p.edit().putString("live_type_order", v.joinToString("|")).apply() }

    /** Collapsed Live TV sections (1.56) and type parents (Sports, News, and the rest). */
    var liveCollapsed: String
        get() = p.getString("live_collapsed", "").orEmpty()
        set(v) { p.edit().putString("live_collapsed", v).apply() }

    /** Last opened type in the Live TV left nav (Sports, News, …). */
    var liveNavType: String
        get() = p.getString("live_nav_type", "").orEmpty()
        set(v) { p.edit().putString("live_nav_type", v).apply() }

    /** Folded sections in Catalog Selector (Movies / Series / Live type rows). Device-only. */
    var catalogFolded: String
        get() = p.getString("catalog_folded", "").orEmpty()
        set(v) { p.edit().putString("catalog_folded", v).apply() }

    /** The languages picked for a tab. Private ignores them: it searches every language and shows only titles rated for it. */
    fun langs(tab: String): Set<String>? = when {
        profile == ProfileIds.ADULT && tab != "live" -> null
        p.contains("langs_$tab") -> p.getStringSet("langs_$tab", emptySet())?.toSet()
        else -> null
    }

    fun saveLangs(tab: String, v: Set<String>?) {
        if (v == null) p.edit().remove("langs_$tab").apply() else p.edit().putStringSet("langs_$tab", v.toSet()).apply()
    }

    /** Chosen sort order per place (tab / grid). */
    /** The first-run walkthrough was shown on this device. */
    var tourSeen: Boolean
        get() = p.getBoolean("tour_seen", false)
        set(v) { p.edit().putBoolean("tour_seen", v).apply() }

    /** Live list preview plays with sound (turn off to keep it silent while browsing). */
    var previewSound: Boolean
        get() = p.getBoolean("preview_sound", true)
        set(v) { p.edit().putBoolean("preview_sound", v).apply() }

    /**
     * Cutoff for the "New since your last visit" row of a tab. It moves forward only after the app was away for
     * [AWAY_MS], so reopening the app a minute later does not make the row vanish. First use looks back two days.
     */
    fun newCut(tab: String, now: Long): Long {
        val last = p.getLong("visit_last_$tab", 0L)
        var cut = p.getLong("visit_cut_$tab", 0L)
        if (last == 0L) cut = now - 2L * 24 * 3600 * 1000
        else if (now - last > AWAY_MS) cut = last
        p.edit().putLong("visit_last_$tab", now).putLong("visit_cut_$tab", cut).apply()
        return cut
    }
    private val AWAY_MS = 6L * 3600 * 1000

    fun sort(scope: String, def: String): String = p.getString("sort_$scope", def) ?: def
    fun saveSort(scope: String, v: String) { p.edit().putString("sort_$scope", v).apply() }

    /** Episode key -> its series (JSON), so "See all episodes" works from Continue watching. */
    fun saveParent(seriesItem: Item, eps: List<Item>) {
        runCatching {
            val f = File(dir, "parents.json")
            val o = if (f.exists()) JSONObject(f.readText()) else JSONObject()
            val series = o.optJSONObject("s") ?: JSONObject()
            val map = o.optJSONObject("e") ?: JSONObject()
            series.put(seriesItem.key, seriesItem.toJson())
            eps.forEach { map.put(it.key, seriesItem.key) }
            // Keep the file small: at most ~60 series
            if (series.length() > 60) {
                val keep = series.keys().asSequence().toList().takeLast(60).toSet()
                series.keys().asSequence().toList().filter { it !in keep }.forEach { series.remove(it) }
                map.keys().asSequence().toList().filter { map.optString(it) !in keep }.forEach { map.remove(it) }
            }
            f.writeText(JSONObject().put("s", series).put("e", map).toString())
        }
    }

    fun parentOf(ep: Item): Item? = runCatching {
        val f = File(dir, "parents.json")
        if (!f.exists()) return null
        val o = JSONObject(f.readText())
        val sk = o.optJSONObject("e")?.optString(ep.key).orEmpty()
        o.optJSONObject("s")?.optJSONObject(sk)?.let { Item.from(it) }
    }.getOrNull()

    /** Last episode played per series (and whether it was watched to the end), for opening a show where you left off. */
    fun saveLastEp(seriesKey: String, epKey: String, done: Boolean) {
        val o = runCatching { JSONObject(p.getString("lastep", "{}") ?: "{}") }.getOrDefault(JSONObject())
        o.remove(seriesKey)
        o.put(seriesKey, JSONObject().put("e", epKey).put("d", done))
        // keep the newest ~100 shows
        val ks = o.keys().asSequence().toList()
        if (ks.size > 100) ks.take(ks.size - 100).forEach { o.remove(it) }
        p.edit().putString("lastep", o.toString()).apply()
    }

    /** (episode key, finished) or null when the show was never played. */
    fun lastEp(seriesKey: String): Pair<String, Boolean>? = runCatching {
        JSONObject(p.getString("lastep", "{}") ?: "{}").optJSONObject(seriesKey)?.let { it.getString("e") to it.optBoolean("d") }
    }.getOrNull()

    fun clearHistory(olderThanMs: Long? = null) {
        if (olderThanMs == null) {
            p.edit().remove("recent").remove("resume").remove("lastep").apply()
            return
        }
        val cutoff = System.currentTimeMillis() - olderThanMs
        val old = resumeArray()
        val out = JSONArray()
        for (x in 0 until old.length()) {
            val o = old.getJSONObject(x)
            val t = o.optLong("t", 0L)
            // Entries without a timestamp are treated as older than 24h
            if (t > 0 && t >= cutoff) out.put(o)
        }
        p.edit().putString("resume", out.toString()).remove("recent").apply()
    }

    // ---------- Cloud sync ----------

    /** Called (on the writing thread) whenever synced data changes; muted while sync itself writes. */
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile private var muted = false
    private val watcher = SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
        if (!muted && k != null && k !in LOCAL_ONLY) onChange?.invoke()
    }
    init { p.registerOnSharedPreferenceChangeListener(watcher); sec.registerOnSharedPreferenceChangeListener(watcher); keys.registerOnSharedPreferenceChangeListener(watcher) }

    private fun prefStrings(): Map<String, String> = p.all.filter { (k, v) ->
        v is String && k !in STRUCTURED && !k.startsWith("order_") && !k.startsWith("langs_") && k !in LOCAL_ONLY
    }.mapValues { it.value as String }

    /** This device's synced data as raw values. Fixes (TMDB overrides) are added by the caller. */
    fun syncRead(withSecrets: Boolean): SyncLocal {
        val favs = runCatching { JSONArray(p.getString("fav", "[]")).let { a -> (0 until a.length()).map { a.getJSONObject(it).toString() } } }.getOrDefault(emptyList())
        val custom = runCatching {
            val o = JSONObject(p.getString("custom_cats", "{}") ?: "{}")
            o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getJSONObject(it).toString() } } }
        }.getOrDefault(emptyMap())
        val orders = p.all.keys.filter { it.startsWith("order_") }.associate { it.removePrefix("order_") to catOrder(it.removePrefix("order_")) }
        val langs = p.all.keys.filter { it.startsWith("langs_") }.mapNotNull { k -> langs(k.removePrefix("langs_"))?.let { k.removePrefix("langs_") to it } }.toMap()
        val resume = resumeArray().let { a -> (0 until a.length()).map { a.getJSONObject(it).toString() } }
        val last = runCatching { JSONObject(p.getString("lastep", "{}") ?: "{}").let { o -> o.keys().asSequence().associateWith { o.getJSONObject(it).toString() } } }.getOrDefault(emptyMap())
        val secrets = if (!withSecrets) emptyMap() else mapOf(
            "portal" to portal, "mac" to mac, "serial" to serial, "pw" to password,
            "source_type" to sourceType, "xt_url" to xtUrl, "xt_user" to xtUser, "xt_pass" to xtPass,
            "tmdb" to tmdbKey, "omdb" to omdbKey,
            "gemini" to geminiKey, "osub" to osKey, "subdl" to subdlKey
        ).filterValues { it.isNotEmpty() }
        return SyncLocal(
            favs = favs, hidden = hidden, custom = custom, orders = orders, langs = langs, prefs = prefStrings(),
            recent = p.getString("recent", "") ?: "", resume = resume, lastEp = last, secrets = secrets, names = chNames()
        )
    }

    /** Replaces this device's synced data. Secrets are only written when [withSecrets]; they are never cleared by sync. */
    fun syncWrite(l: SyncLocal, withSecrets: Boolean): Boolean {
        muted = true
        var secretsChanged = false
        try {
            val e = p.edit()
            e.putString("fav", JSONArray().also { a -> l.favs.forEach { a.put(JSONObject(it)) } }.toString())
            e.putStringSet("hidden", l.hidden.toSet())
            val custom = JSONObject()
            l.custom.forEach { (k, v) -> custom.put(k, JSONArray().also { a -> v.forEach { a.put(JSONObject(it)) } }) }
            e.putString("custom_cats", custom.toString())
            p.all.keys.filter { it.startsWith("order_") && it.removePrefix("order_") !in l.orders }.forEach { e.remove(it) }
            l.orders.forEach { (k, v) -> e.putString("order_$k", JSONArray(v).toString()) }
            p.all.keys.filter { it.startsWith("langs_") && it.removePrefix("langs_") !in l.langs }.forEach { e.remove(it) }
            l.langs.forEach { (k, v) -> e.putStringSet("langs_$k", v.toSet()) }
            prefStrings().keys.filter { it !in l.prefs }.forEach { e.remove(it) }
            l.prefs.forEach { (k, v) -> if (k !in STRUCTURED && k !in LOCAL_ONLY) e.putString(k, v) }
            if (l.recent.isEmpty()) e.remove("recent") else e.putString("recent", l.recent)
            e.putString("resume", JSONArray().also { a -> l.resume.forEach { a.put(JSONObject(it)) } }.toString())
            e.putString("lastep", JSONObject().also { o -> l.lastEp.forEach { (k, v) -> o.put(k, JSONObject(v)) } }.toString())
            e.putString("ch_names", JSONObject().also { o -> l.names.forEach { (k, v) -> o.put(k, v) } }.toString())
            e.commit()
            if (withSecrets) {
                fun put(name: String, cur: String, set: (String) -> Unit) {
                    val v = l.secrets[name]
                    if (!v.isNullOrEmpty() && v != cur) { set(v); if (name != "tmdb" && name != "omdb" && name != "gemini" && name != "osub") secretsChanged = true }
                }
                put("portal", portal) { portal = it }
                put("mac", mac) { mac = it }
                put("serial", serial) { serial = it }
                put("pw", password) { password = it }
                put("source_type", sourceType) { sourceType = it }
                put("xt_url", xtUrl) { xtUrl = it }
                put("xt_user", xtUser) { xtUser = it }
                put("xt_pass", xtPass) { xtPass = it }
                put("tmdb", tmdbKey) { tmdbKey = it }
                put("omdb", omdbKey) { omdbKey = it }
                put("gemini", geminiKey) { geminiKey = it }
                put("osub", osKey) { osKey = it }
                put("subdl", subdlKey) { subdlKey = it }
            }
        } finally { muted = false }
        return secretsChanged
    }

    companion object {
        /** Prefs stored in their own sync entries. */
        val STRUCTURED = setOf("fav", "hidden", "custom_cats", "recent", "resume", "lastep", "ch_names")
        /** Never synced. */
        val LOCAL_ONLY = setOf("fav_ch_migrated", "update_declined", "catalog_refresh_hours", "catalog_folded", "swipe_taste", "private_seen", "private_hide_seen")
        /** Files that are per profile (the rest of the caches are shared by everyone). */
        val OWN_FILES = setOf("lib.json", "reminders.json", "live_last_cat.txt", "ai_suggest.json", "ai_feedback.json")
    }

    fun cacheWrite(name: String, text: String) { runCatching { val f = fileOf(name); f.parentFile?.mkdirs(); f.writeText(text) } }
    /**
     * 1.72: save without ever leaving a half-written file: write [name].tmp, keep the current file as [name].bak,
     * then rename the new one into place (a rename is all-or-nothing). See [cacheReadBackup].
     */
    fun cacheWriteSafe(name: String, text: String) { runCatching { SafeFile.write(fileOf(name), text) } }
    /** The previous good copy kept by [cacheWriteSafe]. */
    fun cacheReadBackup(name: String): String? = runCatching { SafeFile.readBackup(fileOf(name)) }.getOrNull()
    /**
     * 1.99.9: a second copy of the small caches (channel list, sort, guide) in shared storage next to config.json, so a
     * reinstall (which wipes the app's own folder) does not mean downloading everything again. Only works where the app
     * may write there (Android 9 and older with the storage permission); every call is silent when it cannot.
     */
    private val mirrorDir: File get() = File(Environment.getExternalStorageDirectory(), "TVStreamer/cache")
    fun mirrorWrite(name: String, text: String) { runCatching { SafeFile.write(File(mirrorDir, name), text) } }
    fun mirrorRead(name: String): String? =
        runCatching { File(mirrorDir, name).takeIf { it.exists() }?.readText() }.getOrNull()
    fun mirrorReadBackup(name: String): String? = runCatching { SafeFile.readBackup(File(mirrorDir, name)) }.getOrNull()
    fun cacheFile(name: String): File = fileOf(name)
    /** A folder in the app's cache (Android may clear it; everything there can be fetched again). */
    fun cacheDir(name: String): File = File(appCtx.cacheDir, name)
    fun cacheDelete(name: String) {
        runCatching {
            val f = fileOf(name)
            f.delete()
            File(f.path + ".bak").delete()
            File(f.path + ".tmp").delete()
        }
    }

    /** Wipe all cached catalog, live, EPG, hero, and index files (preserving config.json). */
    fun wipeCaches() {
        val keep = setOf("config.json")
        for (d in listOf(dir, ownDir).distinct()) {
            runCatching {
                d.listFiles()?.forEach { f ->
                    if (f.isFile && f.name !in keep) f.delete()
                }
            }
        }
        runCatching {
            for (n in listOf("live.json", "live.json.bak", "live.json.tmp")) File(mirrorDir, n).delete()
        }
    }
    fun cacheRead(name: String): String? =
        runCatching { fileOf(name).takeIf { it.exists() }?.readText() }.getOrNull()
}

/** All-or-nothing file saves (1.72): the old copy stays as name.bak until the new one is fully on disk. */
object SafeFile {
    fun write(f: File, text: String) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.outputStream().use { o -> o.write(text.toByteArray(Charsets.UTF_8)); o.flush(); runCatching { o.fd.sync() } }
        val bak = File(f.path + ".bak")
        if (f.exists()) { bak.delete(); if (!f.renameTo(bak)) f.copyTo(bak, overwrite = true) }
        if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
    }
    fun readBackup(f: File): String? = File(f.path + ".bak").takeIf { it.exists() }?.readText()
}
