package com.fuseki.mcpheekeyboard

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager

class PrefsStore(context: Context) {

    private val prefs: SharedPreferences = openDeviceProtectedPrefs(context.applicationContext)

    private fun openDeviceProtectedPrefs(appContext: Context): SharedPreferences {
        val deContext = appContext.createDeviceProtectedStorageContext()
        val userManager = appContext.getSystemService(UserManager::class.java)
        // Migrate existing CE preferences before opening DE prefs so memory cache is never primed empty.
        if (userManager?.isUserUnlocked != false) {
            deContext.moveSharedPreferencesFrom(appContext, PREFS_NAME)
        }
        return deContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun registerChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    var hapticsEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTICS, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTICS, value).apply()

    var numberRowEnabled: Boolean
        get() = prefs.getBoolean(KEY_NUMBER_ROW, false)
        set(value) = prefs.edit().putBoolean(KEY_NUMBER_ROW, value).apply()

    var autoCapEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CAP, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CAP, value).apply()

    var autoCorrectEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CORRECT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CORRECT, value).apply()

    var slideTypingEnabled: Boolean
        get() = prefs.getBoolean(KEY_SLIDE_TYPING, true)
        set(value) = prefs.edit().putBoolean(KEY_SLIDE_TYPING, value).apply()

    var telemetryEnabled: Boolean
        get() = prefs.getBoolean(KEY_TELEMETRY, true)
        set(value) = prefs.edit().putBoolean(KEY_TELEMETRY, value).apply()

    var heightPreset: HeightPreset
        get() = HeightPreset.fromId(prefs.getString(KEY_HEIGHT_PRESET, HeightPreset.NORMAL.id))
        set(value) = prefs.edit().putString(KEY_HEIGHT_PRESET, value.id).apply()

    var qwertyDesign: QwertyDesign
        get() = QwertyDesign.fromId(prefs.getString(KEY_QWERTY_DESIGN, QwertyDesign.A1_INVERTED_T.id))
        set(value) = prefs.edit().putString(KEY_QWERTY_DESIGN, value.id).apply()

    var touchAdaptMode: TouchAdaptMode
        get() = TouchAdaptMode.fromId(prefs.getString(KEY_TOUCH_ADAPT_MODE, TouchAdaptMode.OFF.id))
        set(value) = prefs.edit().putString(KEY_TOUCH_ADAPT_MODE, value.id).apply()

    var defaultProfile: String
        get() = normalizeProfile(prefs.getString(KEY_DEFAULT_PROFILE, PROFILE_STANDARD))
        set(value) = prefs.edit().putString(KEY_DEFAULT_PROFILE, normalizeProfile(value)).apply()

    fun profileForPackage(packageName: String?): String {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isNotEmpty()) {
            val saved = prefs.getString("$KEY_PKG_PROFILE_PREFIX$pkg", null)
            if (saved != null) {
                return normalizeProfile(saved)
            }
            if (pkg in MESSAGING_PACKAGES) {
                return PROFILE_CASUAL
            }
        }
        return defaultProfile
    }

    fun setProfileForPackage(packageName: String?, profile: String) {
        val normalized = normalizeProfile(profile)
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) {
            defaultProfile = normalized
        } else {
            prefs.edit().putString("$KEY_PKG_PROFILE_PREFIX$pkg", normalized).apply()
        }
    }

    enum class HeightPreset(val id: String, val label: String, val scale: Float) {
        COMPACT("compact", "Compact", 0.88f),
        NORMAL("normal", "Normal", 1.0f),
        TALL("tall", "Tall", 1.14f);

        companion object {
            fun fromId(id: String?): HeightPreset =
                entries.firstOrNull { it.id == id } ?: NORMAL
        }
    }

    enum class QwertyDesign(val id: String, val label: String, val hasTopLevelNav: Boolean) {
        A1_INVERTED_T("a1_inverted_t", "A1: Inverted-T (Del over \u232b, 0 extra height)", true),
        A2_NAV_STRIP("a2_nav_strip", "A2: Top Nav Strip + side-by-side \u232b Del", true),
        A3_ONE_HANDED("a3_one_handed", "A3: 1-Handed Right + Inverted-T + word rail", true),
        CLASSIC("classic", "Classic QWERTY (original layout)", false);

        companion object {
            fun fromId(id: String?): QwertyDesign =
                entries.firstOrNull { it.id == id } ?: A1_INVERTED_T
        }
    }

    enum class TouchAdaptMode(val id: String, val label: String) {
        OFF("off", "Standard (uniform)"),
        INVISIBLE("invisible", "Invisible hitboxes"),
        VISIBLE("visible", "Visible adaptive keys");

        companion object {
            fun fromId(id: String?): TouchAdaptMode =
                entries.firstOrNull { it.id == id } ?: OFF
        }
    }

    companion object {
        const val PROFILE_CASUAL = "casual"
        const val PROFILE_STANDARD = "standard"
        const val PROFILE_STRICT = "strict"

        private const val PREFS_NAME = "mcphee_keyboard_prefs"
        private const val KEY_HAPTICS = "haptics_enabled"
        private const val KEY_NUMBER_ROW = "number_row_enabled"
        private const val KEY_AUTO_CAP = "auto_cap_enabled"
        private const val KEY_AUTO_CORRECT = "auto_correct_enabled"
        private const val KEY_SLIDE_TYPING = "slide_typing_enabled"
        private const val KEY_TELEMETRY = "telemetry_enabled"
        private const val KEY_HEIGHT_PRESET = "height_preset"
        private const val KEY_QWERTY_DESIGN = "qwerty_design"
        private const val KEY_TOUCH_ADAPT_MODE = "touch_adapt_mode"
        private const val KEY_DEFAULT_PROFILE = "default_profile"
        private const val KEY_PKG_PROFILE_PREFIX = "pkg_profile_"

        private val MESSAGING_PACKAGES = setOf(
            "com.google.android.apps.messaging",
            "com.whatsapp",
            "org.thoughtcrime.securesms",
            "com.discord",
            "com.Slack",
            "org.telegram.messenger",
            "com.facebook.orca",
            "com.instagram.android",
        )

        fun normalizeProfile(raw: String?): String = when (raw) {
            PROFILE_CASUAL, PROFILE_STANDARD, PROFILE_STRICT -> raw
            else -> PROFILE_STANDARD
        }

        fun profileDisplayLabel(profile: String): String = when (profile) {
            PROFILE_CASUAL -> "casual"
            PROFILE_STRICT -> "formal"
            else -> "normal"
        }
    }
}
