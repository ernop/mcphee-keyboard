package com.fuseki.mcpheekeyboard

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.File

/** The settings of the app in memory, as a phone keeps them from one start to the next. */
internal class FakeSettings : SharedPreferences {
    val stored = HashMap<String, Any>()
    private val listeners = LinkedHashSet<SharedPreferences.OnSharedPreferenceChangeListener>()

    override fun getAll(): MutableMap<String, *> = stored
    override fun contains(key: String) = key in stored
    override fun getString(key: String, defValue: String?) = stored[key] as String? ?: defValue
    override fun getInt(key: String, defValue: Int) = stored[key] as Int? ?: defValue
    override fun getLong(key: String, defValue: Long) = stored[key] as Long? ?: defValue
    override fun getFloat(key: String, defValue: Float) = stored[key] as Float? ?: defValue
    override fun getBoolean(key: String, defValue: Boolean) = stored[key] as Boolean? ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?) = throw UnsupportedOperationException()
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) { listeners += l }
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) { listeners -= l }

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val changes = LinkedHashMap<String, Any?>()
        override fun putString(key: String, value: String?) = apply { changes[key] = value }
        override fun putInt(key: String, value: Int) = apply { changes[key] = value }
        override fun putLong(key: String, value: Long) = apply { changes[key] = value }
        override fun putFloat(key: String, value: Float) = apply { changes[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?) = throw UnsupportedOperationException()
        override fun remove(key: String) = apply { changes[key] = null }
        override fun clear() = apply { for (key in stored.keys) changes[key] = null }
        override fun apply() { commit() }
        override fun commit(): Boolean {
            val changed = changes.filter { (key, value) -> stored[key] != value }
            for ((key, value) in changed) if (value == null) stored.remove(key) else stored[key] = value
            for (key in changed.keys) for (listener in listeners.toList()) listener.onSharedPreferenceChanged(this@FakeSettings, key)
            return true
        }
    }
}

/** A phone with these [settings] and this folder for the app's [files]. */
internal class FakePhone(private val files: File, val settings: FakeSettings = FakeSettings()) : ContextWrapper(null) {
    override fun getApplicationContext(): Context = this
    override fun createDeviceProtectedStorageContext(): Context = this
    override fun getFilesDir(): File = files
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = settings
}
