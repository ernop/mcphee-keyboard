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

    /** Strictly opt-in local digital archive of Ernest's writing (default OFF). */
    var writingArchiveEnabled: Boolean
        get() = prefs.getBoolean(KEY_WRITING_ARCHIVE, false)
        set(value) = prefs.edit().putBoolean(KEY_WRITING_ARCHIVE, value).apply()

    var heightPreset: HeightPreset
        get() = HeightPreset.fromId(prefs.getString(KEY_HEIGHT_PRESET, HeightPreset.NORMAL.id))
        set(value) = prefs.edit().putString(KEY_HEIGHT_PRESET, value.id).apply()

    var qwertyDesign: QwertyDesign
        get() = QwertyDesign.fromId(prefs.getString(KEY_QWERTY_DESIGN, QwertyDesign.A1_INVERTED_T.id))
        set(value) {
            val current = qwertyDesign
            val editor = prefs.edit().putString(KEY_QWERTY_DESIGN, value.id)
            if (current != value) {
                editor.putString(KEY_PREVIOUS_QWERTY_DESIGN, current.id)
            }
            editor.apply()
        }

    var previousQwertyDesign: QwertyDesign?
        get() = prefs.getString(KEY_PREVIOUS_QWERTY_DESIGN, null)?.let { savedId ->
            QwertyDesign.entries.firstOrNull { it.id == savedId }
        }
        set(value) {
            val editor = prefs.edit()
            if (value == null) editor.remove(KEY_PREVIOUS_QWERTY_DESIGN)
            else editor.putString(KEY_PREVIOUS_QWERTY_DESIGN, value.id)
            editor.apply()
        }

    var layoutChangerOpen: Boolean
        get() = prefs.getBoolean(KEY_LAYOUT_CHANGER_OPEN, false)
        set(value) = prefs.edit().putBoolean(KEY_LAYOUT_CHANGER_OPEN, value).apply()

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

    enum class QwertyDesign(
        val id: String,
        val label: String,
        val shortLabel: String,
        val chipCode: String,
        val summary: String,
        val hasTopLevelNav: Boolean,
        val supportsQwertySwipe: Boolean = true,
        val isExperimental: Boolean = false,
        val isCombinableSeries: Boolean = false,
    ) {
        C1_COMB_1(
            id = "c1_comb_1",
            label = "C1: QWERTY +1 Pair (q\u00b7w · 0% err, 9-col top, large Del/\u232b)",
            shortLabel = "C1 (1pr)",
            chipCode = "C1",
            summary = "1 pair q\u00b7w \u00b7 0% err \u00b7 9-col top",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C2_COMB_2(
            id = "c2_comb_2",
            label = "C2: QWERTY +2 Pairs (q\u00b7w, z\u00b7x · 0% err, 2.15u \u232b + Del + ?/!)",
            shortLabel = "C2 (2pr)",
            chipCode = "C2",
            summary = "2 pairs q\u00b7w z\u00b7x \u00b7 0% err \u00b7 ?/!",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C3_COMB_3(
            id = "c3_comb_3",
            label = "C3: QWERTY +3 Pairs (q\u00b7w, i\u00b7j, z\u00b7x · 0% err, 1 merge/row, bigger A-row)",
            shortLabel = "C3 (3pr)",
            chipCode = "C3",
            summary = "3 pairs q\u00b7w i\u00b7j z\u00b7x \u00b7 0% err",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C3S_RARE_SUPER(
            id = "c3s_rare_super",
            label = "C3S: QWERTY Rare Superkey (j\u00b7q\u00b7x\u00b7z · 0% err, 22 pure keys + big Del/\u232b)",
            shortLabel = "C3S Rare4",
            chipCode = "C3S",
            summary = "Superkey j\u00b7q\u00b7x\u00b7z \u00b7 22 pure keys \u00b7 0% err",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C4_COMB_4(
            id = "c4_comb_4",
            label = "C4: 8-Col QWERTY +4 Pairs (a\u00b7q, i\u00b7j, y\u00b7u, z\u00b7x · 0% err, -65% slips)",
            shortLabel = "C4 (4pr)",
            chipCode = "C4",
            summary = "8-col \u00b7 a\u00b7q i\u00b7j y\u00b7u z\u00b7x \u00b7 0% err",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C6_COMB_6(
            id = "c6_comb_6",
            label = "C6: 7-Col Mega QWERTY +6 Pairs (a\u00b7q, w\u00b7e, i\u00b7j, o\u00b7k, y\u00b7u, z\u00b7x · 99.97%)",
            shortLabel = "C6 (6pr)",
            chipCode = "C6",
            summary = "7-col mega \u00b7 6 V+C pairs \u00b7 99.97%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C8_COMB_8(
            id = "c8_comb_8",
            label = "C8: 18-Key Super-QWERTY (y\u00b7u\u00b7h + 6 pairs · 99.92%, giant Del/\u232b + \u2715w)",
            shortLabel = "C8 (18k)",
            chipCode = "C8",
            summary = "18k super \u00b7 y\u00b7u\u00b7h + 6pr \u00b7 \u2715w",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C9_SUPER_NAV(
            id = "c9_super_nav",
            label = "C9: 18-Key Super-QWERTY (7×1u top 2 rows, z\u00b7x row 2, equal 20% Del+\u232b row 3, \u2190\u2192)",
            shortLabel = "C9 (18k+)",
            chipCode = "C9",
            summary = "18k super \u00b7 z\u00b7x row 2 \u00b7 equal 20% Del+\u232b row 3 \u00b7 \u2190\u2192 ?.",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C10_C9_6COL(
            id = "c10_c9_6col",
            label = "C10: 16-Key 6-Col C9 (11.8mm Rows 0-1, p\u00b7z\u00b7x top-right + i\u00b7j\u00b7g\u00b7v · 99.84%)",
            shortLabel = "C10 (16k)",
            chipCode = "C10",
            summary = "16k 6-col 11.8mm \u00b7 p\u00b7z\u00b7x i\u00b7j\u00b7g\u00b7v \u00b7 20% Del+\u232b \u00b7 99.84%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C11_C9_6COL_15K(
            id = "c11_c9_6col_15k",
            label = "C11: 15-Key 6-Col C9 (a\u00b7q\u00b7c, wider 23% Del+\u232b on Row 2 · 99.76%)",
            shortLabel = "C11 (15k)",
            chipCode = "C11",
            summary = "15k 6-col \u00b7 a\u00b7q\u00b7c \u00b7 23% Del+\u232b \u00b7 99.76%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C12_C9_6COL_14K(
            id = "c12_c9_6col_14k",
            label = "C12: 14-Key 6-Col Super-Del C9 (a\u00b7q\u00b7c + f\u00b7b, huge 27% Del+\u232b · 99.66%)",
            shortLabel = "C12 (14k)",
            chipCode = "C12",
            summary = "14k 6-col \u00b7 a\u00b7q\u00b7c f\u00b7b \u00b7 27% Del+\u232b \u00b7 99.66%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C13_C9_5COL_13K(
            id = "c13_c9_5col_13k",
            label = "C13: 13-Key 5-Col Giant C9 (14.2mm Rows 0-1, d\u00b7f + o\u00b7k\u00b7l + c\u00b7b, 22% Del+\u232b · 99.45%)",
            shortLabel = "C13 (13k 5c)",
            chipCode = "C13",
            summary = "13k 5-col 14.2mm \u00b7 d\u00b7f o\u00b7k\u00b7l c\u00b7b \u00b7 22% Del+\u232b \u00b7 99.45%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C14_C9_5COL_12K(
            id = "c14_c9_5col_12k",
            label = "C14: 12-Key 5-Col Super-Del C9 (14.2mm Rows 0-1, d\u00b7f\u00b7b, huge 27% Del+\u232b · 99.16%)",
            shortLabel = "C14 (12k 5c)",
            chipCode = "C14",
            summary = "12k 5-col 14.2mm \u00b7 a\u00b7q\u00b7c d\u00b7f\u00b7b \u00b7 27% Del+\u232b \u00b7 99.16%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C15_C9_4COL_10K(
            id = "c15_c9_4col_10k",
            label = "C15: 10-Key 4-Col Giant C9 (17.7mm Rows 0-1, w\u00b7e\u00b7r + o\u00b7k\u00b7p\u00b7z\u00b7x, 27% Del+\u232b · 98.28%)",
            shortLabel = "C15 (10k 4c)",
            chipCode = "C15",
            summary = "10k 4-col 17.7mm \u00b7 w\u00b7e\u00b7r o\u00b7k\u00b7p\u00b7z\u00b7x \u00b7 27% Del+\u232b \u00b7 98.28%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        R1_BIG8_QUASI(
            id = "r1_big8_quasi",
            label = "R1: Big-Key 8-Col Quasi-QWERTY (4 rows, 2u \u232b right, left Del)",
            shortLabel = "R1 Big-8",
            chipCode = "R1",
            summary = "8-col big keys \u00b7 2u \u232b + left Del",
            hasTopLevelNav = false,
            supportsQwertySwipe = false,
            isExperimental = true,
        ),
        R2_MERGED_QWERTY(
            id = "r2_merged_qwerty",
            label = "R2: Smart-Merged QWERTY (q\u00b7w, z\u00b7x, j\u00b7k auto-choose, 2u \u232b + left Del)",
            shortLabel = "R2 Merged",
            chipCode = "R2",
            summary = "q\u00b7w z\u00b7x j\u00b7k merged \u00b7 2u \u232b + Del",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
        ),
        R3_SPLIT_QWERTY(
            id = "r3_split_qwerty",
            label = "R3: Split-Center QWERTY (center Del / \u232b / \u2715w + q\u00b7z merged)",
            shortLabel = "R3 Split-Q",
            chipCode = "R3",
            summary = "Center Del/\u232b/\u2715w \u00b7 q\u00b7z merged",
            hasTopLevelNav = false,
            supportsQwertySwipe = false,
            isExperimental = true,
        ),
        R4_KALQ(
            id = "r4_kalq",
            label = "R4: KALQ Split Two-Thumb (CHI 2013 authentic + 2.4u \u232b + left Del)",
            shortLabel = "R4 KALQ",
            chipCode = "R4",
            summary = "CHI 2013 split \u00b7 2.4u \u232b + Del",
            hasTopLevelNav = false,
            supportsQwertySwipe = false,
            isExperimental = true,
        ),
        R5_ERNEST_SPLIT(
            id = "r5_ernest_split",
            label = "R5: Personal Split Two-Thumb (195k bigrams: 71% alt, 50/50 thumbs, q\u00b7z)",
            shortLabel = "R5 Personal",
            chipCode = "R5",
            summary = "195k bigrams \u00b7 71% alt \u00b7 q\u00b7z",
            hasTopLevelNav = false,
            supportsQwertySwipe = false,
            isExperimental = true,
        ),
        A1_INVERTED_T(
            id = "a1_inverted_t",
            label = "A1: Inverted-T (Del over \u232b, 0 extra height)",
            shortLabel = "A1 Inv-T",
            chipCode = "A1",
            summary = "Del over \u232b \u00b7 top-level nav",
            hasTopLevelNav = true,
            supportsQwertySwipe = true,
            isExperimental = false,
        ),
        A2_NAV_STRIP(
            id = "a2_nav_strip",
            label = "A2: Top Nav Strip + enlarged Del over \u232b",
            shortLabel = "A2 Nav",
            chipCode = "A2",
            summary = "Top nav strip \u00b7 large Del over \u232b",
            hasTopLevelNav = true,
            supportsQwertySwipe = true,
            isExperimental = false,
        ),
        A3_ONE_HANDED(
            id = "a3_one_handed",
            label = "A3: 1-Handed Right + Inverted-T + word rail",
            shortLabel = "A3 1-Hand",
            chipCode = "A3",
            summary = "1-handed right \u00b7 word rail",
            hasTopLevelNav = true,
            supportsQwertySwipe = true,
            isExperimental = false,
        ),
        CLASSIC(
            id = "classic",
            label = "Classic QWERTY (original layout)",
            shortLabel = "Classic",
            chipCode = "QW",
            summary = "Original 10-col QWERTY",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = false,
        );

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
        private const val KEY_WRITING_ARCHIVE = "writing_archive_enabled"
        private const val KEY_HEIGHT_PRESET = "height_preset"
        private const val KEY_QWERTY_DESIGN = "qwerty_design"
        private const val KEY_PREVIOUS_QWERTY_DESIGN = "previous_qwerty_design"
        private const val KEY_LAYOUT_CHANGER_OPEN = "layout_changer_open"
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
