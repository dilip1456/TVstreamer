package tv.tvstreamer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** One viewer of the app. "main" keeps today's saved settings under today's keys, so nothing has to be migrated. */
data class Profile(val id: String, val name: String, val color: Int, val pinSalt: String = "", val pinHash: String = "") {
    val hasPin: Boolean get() = pinHash.isNotEmpty()
}

object ProfileIds {
    const val MAIN = "main"
    /** The hidden profile: never listed, opened only by the phrase on the picker. */
    const val ADULT = "adult"
    fun isAdult(id: String) = id == ADULT
}

/** Salted SHA-256 for PINs and the phrase. */
object ProfileHash {
    fun of(salt: String, text: String): String =
        MessageDigest.getInstance("SHA-256").digest("$salt:$text".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** The phrase is compared trimmed and upper case, so typing style does not matter. */
    fun norm(phrase: String) = phrase.trim().uppercase()

    const val PHRASE_SALT = "tvs2.hidden.v1"
    /** Hash of the built-in phrase (the phrase itself is never stored in the app). */
    const val PHRASE_DEFAULT = "591dd54d3a89ef71dad3a28ac05d54567adb34568edd721d9ecdae672a4437f2"
}

/** Wrong PIN tries: 5 free tries, then 30 s, doubling after each further miss (capped at 10 minutes). */
object PinLock {
    const val FREE = 5
    fun waitMs(fails: Int): Long =
        if (fails < FREE) 0L else (30_000L shl (fails - FREE).coerceAtMost(5)).coerceAtMost(600_000L)
    fun remainingMs(fails: Int, lastFailAt: Long, now: Long): Long = (lastFailAt + waitMs(fails) - now).coerceAtLeast(0L)
}

/** Colours offered for a new profile (avatar tile with the initial). */
object ProfileColors {
    val ALL = listOf(0xFF2E7DFF.toInt(), 0xFFE5484D.toInt(), 0xFF30A46C.toInt(), 0xFFF5A524.toInt(),
        0xFF8E4EC6.toInt(), 0xFF12A594.toInt(), 0xFFE93D82.toInt(), 0xFF7C7C8A.toInt())
}

/** The list of profiles and their PINs (device only; the portal login and API keys stay shared by everyone). */
class ProfileStore(ctx: Context) {
    private val p = ctx.getSharedPreferences("profiles", Context.MODE_PRIVATE)

    fun list(): List<Profile> {
        val a = runCatching { JSONArray(p.getString("list", "") ?: "") }.getOrNull()
        val out = ArrayList<Profile>()
        if (a != null) for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            out += Profile(o.optString("id"), o.optString("name"), o.optInt("color", ProfileColors.ALL[0]), o.optString("salt"), o.optString("pin"))
        }
        if (out.none { it.id == ProfileIds.MAIN }) out.add(0, Profile(ProfileIds.MAIN, "Main", ProfileColors.ALL[0]))
        return out
    }

    private fun save(l: List<Profile>) {
        val a = JSONArray()
        for (x in l) if (x.id != ProfileIds.ADULT) a.put(JSONObject().put("id", x.id).put("name", x.name).put("color", x.color).put("salt", x.pinSalt).put("pin", x.pinHash))
        p.edit().putString("list", a.toString()).apply()
    }

    fun get(id: String): Profile? = list().firstOrNull { it.id == id }

    /** Profile list as id -> JSON for Google sync (no hidden profile, no secret phrase). */
    fun exportJson(): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        list().filter { it.id != ProfileIds.ADULT }.forEach {
            m[it.id] = JSONObject().put("id", it.id).put("name", it.name).put("color", it.color).put("salt", it.pinSalt).put("pin", it.pinHash).toString()
        }
        // The owner's own secret phrase travels as a salted hash only; never the words
        val ph = p.getString("phrase", "") ?: ""
        if (ph.isNotEmpty()) m["_phrase"] = JSONObject().put("salt", p.getString("phrase_salt", "") ?: "").put("hash", ph).toString()
        return m
    }

    /** Replaces the list with what other devices synced. Main always stays. Empty input changes nothing. */
    fun importJson(m: Map<String, String>) {
        if (m.isEmpty()) return
        m["_phrase"]?.let { j -> runCatching { JSONObject(j) }.getOrNull()?.let { o ->
            if (o.optString("hash").isNotEmpty()) p.edit().putString("phrase_salt", o.optString("salt")).putString("phrase", o.optString("hash")).apply()
        } }
        val l = m.filterKeys { it != "_phrase" }.values.mapNotNull { j -> runCatching { JSONObject(j) }.getOrNull() }
            .map { o -> Profile(o.optString("id"), o.optString("name"), o.optInt("color", ProfileColors.ALL[0]), o.optString("salt"), o.optString("pin")) }
            .filter { it.id.isNotEmpty() && it.name.isNotEmpty() && it.id != ProfileIds.ADULT }
            .sortedWith(compareBy({ it.id != ProfileIds.MAIN }, { it.id.removePrefix("p").toIntOrNull() ?: 0 }))
        if (l.isEmpty()) return
        val cur = list()
        // Keep Main's local entry if the cloud has none
        save(if (l.any { it.id == ProfileIds.MAIN }) l else cur.filter { it.id == ProfileIds.MAIN } + l)
    }

    /** True when the app can open straight into Main (one profile, no PIN). */
    fun singleOpen(): Boolean = list().let { it.size == 1 && !it[0].hasPin }

    fun add(name: String, color: Int): Profile? {
        val n = name.trim().take(20)
        val l = list()
        if (n.isEmpty() || l.size >= 6 || l.any { it.name.equals(n, true) }) return null
        // The id is the creation time in seconds, so two devices never create the same id and the order is kept
        var k = (System.currentTimeMillis() / 1000L).toInt()
        while (l.any { it.id == "p$k" }) k++
        val x = Profile("p$k", n, color)
        save(l + x); return x
    }

    fun rename(id: String, name: String, color: Int) {
        val n = name.trim().take(20)
        if (n.isEmpty()) return
        val l = list()
        if (l.any { it.id != id && it.name.equals(n, true) }) return
        save(l.map { if (it.id == id) it.copy(name = n, color = color) else it })
    }

    fun delete(id: String) { if (id != ProfileIds.MAIN) save(list().filter { it.id != id }) }

    /** Empty [pin] removes it. */
    fun setPin(id: String, pin: String) {
        val salt = if (pin.isEmpty()) "" else java.util.UUID.randomUUID().toString().take(12)
        untrust(id)   // a changed PIN is asked again once
        save(list().map { if (it.id == id) it.copy(pinSalt = salt, pinHash = if (pin.isEmpty()) "" else ProfileHash.of(salt, pin)) else it })
    }

    fun pinOk(id: String, pin: String): Boolean {
        val x = get(id) ?: return false
        return !x.hasPin || ProfileHash.of(x.pinSalt, pin) == x.pinHash
    }

    var fails: Int
        get() = p.getInt("fails", 0)
        private set(v) { p.edit().putInt("fails", v).apply() }
    private var failAt: Long
        get() = p.getLong("fail_at", 0L)
        set(v) { p.edit().putLong("fail_at", v).apply() }

    /** Milliseconds until another PIN try is allowed (0 = now). */
    fun lockedFor(now: Long = System.currentTimeMillis()) = PinLock.remainingMs(fails, failAt, now)

    /** Checks a PIN with the lockout rules. Returns true when it opens the profile. */
    fun tryPin(id: String, pin: String, now: Long = System.currentTimeMillis()): Boolean {
        if (lockedFor(now) > 0) return false
        if (pinOk(id, pin)) { fails = 0; return true }
        fails = fails + 1; failAt = now
        return false
    }

    /** The phrase on the picker (a built-in one, or the one the owner set inside the hidden profile). */
    fun phraseOk(text: String): Boolean {
        val n = ProfileHash.norm(text)
        if (n.isEmpty()) return false
        val custom = p.getString("phrase", "") ?: ""
        val salt = p.getString("phrase_salt", "") ?: ""
        return if (custom.isNotEmpty()) ProfileHash.of(salt, n) == custom else ProfileHash.of(ProfileHash.PHRASE_SALT, n) == ProfileHash.PHRASE_DEFAULT
    }

    fun setPhrase(text: String) {
        val n = ProfileHash.norm(text)
        if (n.length < 4) return
        val salt = java.util.UUID.randomUUID().toString().take(12)
        p.edit().putString("phrase_salt", salt).putString("phrase", ProfileHash.of(salt, n)).apply()
    }

    /** Profiles created but not yet through the language choice (asked once, on their first open). */
    fun needsLanguages(id: String): Boolean = (p.getString("pending_langs", "") ?: "").split(",").contains(id)
    fun markNeedsLanguages(id: String) { val l = (p.getString("pending_langs", "") ?: "").split(",").filter { it.isNotEmpty() && it != id } + id; p.edit().putString("pending_langs", l.joinToString(",")).apply() }
    fun languagesDone(id: String) { p.edit().putString("pending_langs", (p.getString("pending_langs", "") ?: "").split(",").filter { it.isNotEmpty() && it != id }.joinToString(",")).apply() }

    /** Profiles whose PIN was typed on this device once: they open without asking again (Private is never trusted). */
    fun trusted(id: String): Boolean = id != ProfileIds.ADULT && (p.getString("trusted", "") ?: "").split(",").contains(id)
    fun trust(id: String) {
        if (id == ProfileIds.ADULT) return
        val l = (p.getString("trusted", "") ?: "").split(",").filter { it.isNotEmpty() && it != id } + id
        p.edit().putString("trusted", l.joinToString(",")).apply()
    }
    private fun untrust(id: String) = p.edit().putString("trusted", (p.getString("trusted", "") ?: "").split(",").filter { it.isNotEmpty() && it != id }.joinToString(",")).apply()

    /** The last normal profile used (the picker puts focus on it). */
    var last: String
        get() = p.getString("last", ProfileIds.MAIN) ?: ProfileIds.MAIN
        set(v) { if (v != ProfileIds.ADULT) p.edit().putString("last", v).apply() }
}

/** Which profile is open in this run of the app (not saved: the picker comes back after the app was closed). */
object ProfileGate {
    @Volatile var current: String? = null
    @Volatile var lastKeyAt: Long = 0L
    /** Set by Switch profile so the picker shows instead of opening the last profile again. */
    @Volatile var skipAuto = false
    const val ADULT_IDLE_MS = 10 * 60 * 1000L
}
