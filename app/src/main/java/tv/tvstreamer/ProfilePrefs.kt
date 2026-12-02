package tv.tvstreamer

import android.content.SharedPreferences

/**
 * The saved settings of one profile. Keys in [shared] (theme, update mode, quotas, remote key map...) always live in the
 * common file; everything else lives in this profile's own file. Store keeps using plain keys, so no setting needed rewriting.
 */
class ProfilePrefs(private val shared: SharedPreferences, private val own: SharedPreferences) : SharedPreferences {
    private fun pick(key: String?) = if (key != null && key in SHARED_KEYS) shared else own

    override fun getAll(): MutableMap<String, *> {
        val m = LinkedHashMap<String, Any?>()
        for ((k, v) in shared.all) if (k in SHARED_KEYS) m[k] = v
        m.putAll(own.all)
        return m
    }
    override fun getString(key: String?, defValue: String?) = pick(key).getString(key, defValue)
    override fun getStringSet(key: String?, defValues: MutableSet<String>?) = pick(key).getStringSet(key, defValues)
    override fun getInt(key: String?, defValue: Int) = pick(key).getInt(key, defValue)
    override fun getLong(key: String?, defValue: Long) = pick(key).getLong(key, defValue)
    override fun getFloat(key: String?, defValue: Float) = pick(key).getFloat(key, defValue)
    override fun getBoolean(key: String?, defValue: Boolean) = pick(key).getBoolean(key, defValue)
    override fun contains(key: String?) = pick(key).contains(key)
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) { own.registerOnSharedPreferenceChangeListener(l) }
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) { own.unregisterOnSharedPreferenceChangeListener(l) }

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val a = shared.edit()
        private val b = own.edit()
        private fun e(key: String?) = if (key != null && key in SHARED_KEYS) a else b
        override fun putString(key: String?, value: String?) = apply { e(key).putString(key, value) }
        override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { e(key).putStringSet(key, values) }
        override fun putInt(key: String?, value: Int) = apply { e(key).putInt(key, value) }
        override fun putLong(key: String?, value: Long) = apply { e(key).putLong(key, value) }
        override fun putFloat(key: String?, value: Float) = apply { e(key).putFloat(key, value) }
        override fun putBoolean(key: String?, value: Boolean) = apply { e(key).putBoolean(key, value) }
        override fun remove(key: String?) = apply { e(key).remove(key) }
        override fun clear() = apply { b.clear() }
        override fun commit(): Boolean { val x = a.commit(); val y = b.commit(); return x && y }
        override fun apply() { a.apply(); b.apply() }
    }

    companion object {
        /** Settings that belong to the device, not to a viewer. */
        val SHARED_KEYS = setOf("theme", "update_mode", "update_declined", "os_quota_until", "subdl_quota_until", "keymap",
            "catalog_refresh_hours", "refresh_policy", "phone_start_land", "live_nav_type", "bar_pos")
    }
}
