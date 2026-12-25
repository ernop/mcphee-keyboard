package com.fuseki.mcpheekeyboard

import android.content.SharedPreferences

/** Strings in memory; every write goes through [commits], one entry per commit. */
internal class FakePrefs : SharedPreferences {
    val stored = HashMap<String, String?>()
    var writable = true
    var commits = 0

    override fun getString(key: String, defValue: String?): String? = stored[key] ?: defValue
    override fun contains(key: String) = key in stored
    override fun getAll(): MutableMap<String, *> = stored
    override fun edit(): SharedPreferences.Editor = FakeEditor()

    private inner class FakeEditor : SharedPreferences.Editor {
        private val changes = LinkedHashMap<String, String?>()
        override fun putString(key: String, value: String?) = apply { changes[key] = value }
        override fun remove(key: String) = apply { changes[key] = null }
        override fun commit(): Boolean {
            commits++
            if (!writable) return false
            for ((key, value) in changes) if (value == null) stored.remove(key) else stored[key] = value
            return true
        }

        override fun apply() = throw UnsupportedOperationException("a write must be acknowledged")
        override fun clear() = throw UnsupportedOperationException()
        override fun putStringSet(key: String, values: MutableSet<String>?) = throw UnsupportedOperationException()
        override fun putInt(key: String, value: Int) = throw UnsupportedOperationException()
        override fun putLong(key: String, value: Long) = throw UnsupportedOperationException()
        override fun putFloat(key: String, value: Float) = throw UnsupportedOperationException()
        override fun putBoolean(key: String, value: Boolean) = throw UnsupportedOperationException()
    }

    override fun getStringSet(key: String, defValues: MutableSet<String>?) = throw UnsupportedOperationException()
    override fun getInt(key: String, defValue: Int) = throw UnsupportedOperationException()
    override fun getLong(key: String, defValue: Long) = throw UnsupportedOperationException()
    override fun getFloat(key: String, defValue: Float) = throw UnsupportedOperationException()
    override fun getBoolean(key: String, defValue: Boolean) = throw UnsupportedOperationException()
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
}
