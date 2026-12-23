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

    var showToolRow: Boolean
        get() = prefs.getBoolean(KEY_SHOW_TOOL_ROW, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_TOOL_ROW, value).apply()

    var showSuggestionRow: Boolean
        get() = prefs.getBoolean(KEY_SHOW_SUGGESTION_ROW, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_SUGGESTION_ROW, value).apply()

    var alphabeticalWithinKey: Boolean
        get() = prefs.getBoolean(KEY_ALPHABETICAL_WITHIN_KEY, false)
        set(value) = prefs.edit().putBoolean(KEY_ALPHABETICAL_WITHIN_KEY, value).apply()

    var spreadKeyLetters: Boolean
        get() = prefs.getBoolean(KEY_SPREAD_KEY_LETTERS, false)
        set(value) = prefs.edit().putBoolean(KEY_SPREAD_KEY_LETTERS, value).apply()

    var vowelAccentEnabled: Boolean
        get() = prefs.getBoolean(KEY_VOWEL_ACCENT, false)
        set(value) = prefs.edit().putBoolean(KEY_VOWEL_ACCENT, value).apply()

    var muteRareLetters: Boolean
        get() = prefs.getBoolean(KEY_MUTE_RARE_LETTERS, false)
        set(value) = prefs.edit().putBoolean(KEY_MUTE_RARE_LETTERS, value).apply()

    var alwaysUppercaseKeys: Boolean
        get() = prefs.getBoolean(KEY_ALWAYS_UPPERCASE_KEYS, false)
        set(value) = prefs.edit().putBoolean(KEY_ALWAYS_UPPERCASE_KEYS, value).apply()

    var autoCapEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CAP, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CAP, value).apply()

    var autoCorrectEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CORRECT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CORRECT, value).apply()

    /**
     * When false (default), app `TYPE_TEXT_FLAG_NO_SUGGESTIONS` and URI/email hints do not shut off
     * suggestions, combined-key disambiguation, or autocorrect. Password and numeric fields remain gated.
     */
    var honorAppNoSuggestions: Boolean
        get() = prefs.getBoolean(KEY_HONOR_APP_NO_SUGGESTIONS, false)
        set(value) = prefs.edit().putBoolean(KEY_HONOR_APP_NO_SUGGESTIONS, value).apply()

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

    /** Volatile private voice draft persisted across process kills; wiped on Insert or Cancel. */
    var voiceDraftText: String?
        get() = prefs.getString(KEY_VOICE_DRAFT_TEXT, null)?.takeIf { it.isNotBlank() }
        set(value) {
            val editor = prefs.edit()
            if (value.isNullOrBlank()) editor.remove(KEY_VOICE_DRAFT_TEXT)
            else editor.putString(KEY_VOICE_DRAFT_TEXT, value)
            editor.apply()
        }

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
            label = "C9: 18-Key Uniform 8/8/8 (qzx corner, equal keys, \u25c0W \u2190 Space \u2192 W\u25b6)",
            shortLabel = "C9 (18k+)",
            chipCode = "C9",
            summary = "18k 8/8/8 equal keys \u00b7 \u25c0W \u2190 Space \u2192 W\u25b6",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C10_C9_6COL(
            id = "c10_c9_6col",
            label = "C10: 16-Key Uniform 8/7/7 (equal keys, ijgv + ml · 99.7%)",
            shortLabel = "C10 (16k)",
            chipCode = "C10",
            summary = "16k 8/7/7 equal keys \u00b7 ijgv ml \u00b7 99.7%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C11_C9_6COL_15K(
            id = "c11_c9_6col_15k",
            label = "C11: 15-Key Uniform 7/7/7 (all 21 keys equal 10.2mm, max 3/key · 97.9%/100% t3)",
            shortLabel = "C11 (15k)",
            chipCode = "C11",
            summary = "15k 7/7/7 equal 10.2mm \u00b7 max 3/key \u00b7 97.9%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C12_C9_6COL_14K(
            id = "c12_c9_6col_14k",
            label = "C12: 14-Key Uniform 7/7/6 (equal keys, ac + fb + okl · 99.4%)",
            shortLabel = "C12 (14k)",
            chipCode = "C12",
            summary = "14k 7/7/6 equal keys \u00b7 ac fb okl \u00b7 99.4%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C13_C9_5COL_13K(
            id = "c13_c9_5col_13k",
            label = "C13: 13-Key Uniform 7/6/6 (equal keys, dfb + ijgv + okl · 99.2%)",
            shortLabel = "C13 (13k)",
            chipCode = "C13",
            summary = "13k 7/6/6 equal keys \u00b7 dfb ijgv okl \u00b7 99.2%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C14_C9_5COL_12K(
            id = "c14_c9_5col_12k",
            label = "C14: 12-Key Uniform 6/6/6 (all 18 keys equal 11.9mm, max 3/key 1-line · 97.3%)",
            shortLabel = "C14 (12k)",
            chipCode = "C14",
            summary = "12k 6/6/6 equal 11.9mm \u00b7 max 3/key 1-line \u00b7 97.3%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C15_C9_4COL_10K(
            id = "c15_c9_4col_10k",
            label = "C15: 11-Key Uniform 6/6/5 (equal keys, max 4/key, qzx wer okp dfb ijgv · 96.8%)",
            shortLabel = "C15 (11k)",
            chipCode = "C15",
            summary = "11k 6/6/5 equal keys \u00b7 max 4/key \u00b7 96.8%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C16_C9_10K(
            id = "c16_c9_10k",
            label = "C16: 10-Key Uniform 5/6/5 (equal 12-14mm keys, max 4/key · 96.6%)",
            shortLabel = "C16 (10k)",
            chipCode = "C16",
            summary = "10k 5/6/5 equal 12-14mm \u00b7 max 4/key \u00b7 96.6%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C16_ASTRA_C(
            id = "c16_astra_c",
            label = "C16 Astra: 10-Key Balanced (Shift 10%, paired \u25c0W/W\u25b6 & \u2190/\u2192, 43% Space · 96.6%)",
            shortLabel = "C16 Astra",
            chipCode = "16A",
            summary = "10k Astra \u00b7 Shift 10% \u00b7 paired arrows \u00b7 43% Space",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C16B_CENTERED(
            id = "c16b_centered",
            label = "C16b: 10-Key Centered Letters (flanked ?/Shift & \u232b/Del, 14% paired arrows, 44% Space · 96.6%)",
            shortLabel = "C16b",
            chipCode = "16B",
            summary = "10k centered letters \u00b7 14% paired arrows \u00b7 44% Space",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C16C_ASTRA(
            id = "c16c_astra",
            label = "C16c (Astra 6.3): Pure 4-Col Centered Letters (25% R0/R1, 50% center, compact R2/R3 controls · 96.6%)",
            shortLabel = "C16c",
            chipCode = "16C",
            summary = "10k Astra 6.3 \u00b7 full-width 25% R0/R1 \u00b7 50% centered",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C16D_DOWN(
            id = "c16d_down",
            label = "C16 Down (16D): Low-Gravity C16 (R0 11%, heavy R1/R2, \u232b on R2, same C16 groups · 95.8%)",
            shortLabel = "C16 Down",
            chipCode = "16D",
            summary = "10k low-gravity \u00b7 R1-peak \u00b7 R0 11% \u00b7 \u232b on R2",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C16L_LOW(
            id = "c16l_low",
            label = "C16 Low (16L): Bottom-Heavy C16 (R2 49% right above Space, R0 11%, \u232b on R2 · 95.8%)",
            shortLabel = "C16 Low",
            chipCode = "16L",
            summary = "10k bottom-heavy \u00b7 R2 49% \u00b7 -34% Space jump \u00b7 \u232b on R2",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        L10_LOW_DECK(
            id = "l10_low_deck",
            label = "L10 Low Deck: 2-Row Letters Only (0% R0 letters, 10 equal 14.2mm keys, AEI/OU left · 96.8%)",
            shortLabel = "L10 Low Deck",
            chipCode = "L10",
            summary = "10k 2-row deck \u00b7 0% R0 letters \u00b7 66% alt \u00b7 96.8%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        K12_VOWEL_SPLIT(
            id = "k12_vowel_split",
            label = "K12 Vowel Split (Astra 6.3): 12-Key 2/5/5 Low Deck (max 3/key, 8% R0, 68% alt · 98.5%)",
            shortLabel = "K12 Vowel Split",
            chipCode = "K12",
            summary = "12k AEI/OU left \u00b7 max 3/key \u00b7 8% R0 \u00b7 68% alt \u00b7 98.5%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C16X_LOCAL(
            id = "c16x_local",
            label = "16X (C16 Local): 10-Key Low-Gravity, 5-Letter Collision Fix (21/26 same as 16L · 96.5%)",
            shortLabel = "C16 Local",
            chipCode = "16X",
            summary = "10k 16L grid \u00b7 5-letter fix \u00b7 same-key 7.7% \u00b7 96.5%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C15R_SPLIT_R(
            id = "c15r_split_r",
            label = "15R (C15 Split R): 11-Key Low-Gravity Dedicated R (0 regressions vs C16, safe punct · 96.5%)",
            shortLabel = "C15 Split R",
            chipCode = "15R",
            summary = "11k split R \u00b7 R2 qwe r t yuh okp \u00b7 safe punct \u00b7 96.5%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        Q12_LOCAL(
            id = "q12_local",
            label = "Q12 Local (Astra 6.3): 12-Key QWERTY-Local Low Deck (26/26 QWERTY zone, max 3/key · 98.4%)",
            shortLabel = "Q12 Local",
            chipCode = "Q12",
            summary = "12k 26/26 QWERTY \u00b7 max 3/key \u00b7 9% R0 \u00b7 98.4%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C16R_RAISED(
            id = "c16r_raised",
            label = "16R (C16 Raised): Raised Spacebar on R2 (+12.4mm lift, same C16 groups, 0.7% 3-row jumps · 95.7%)",
            shortLabel = "C16 Raised",
            chipCode = "16R",
            summary = "10k raised Space R2 (+12.4mm) \u00b7 0.81 jump \u00b7 95.7%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        Q11_VOWEL_ROW(
            id = "q11_vowel_row",
            label = "Q11 Vowel Row (Astra 6.3): 11-Key 2-Row Deck (0% R0 letters, AEIOU on R2, max 3/key · 97.8%)",
            shortLabel = "Q11 Vowel Row",
            chipCode = "Q11",
            summary = "11k 2-row \u00b7 0% R0 letters \u00b7 52% Space \u00b7 97.8%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C17_C9_9K(
            id = "c17_c9_9k",
            label = "C17: 9-Key Uniform 5/5/5 (all 15 keys equal 14.3mm, max 4/key · 95.2%)",
            shortLabel = "C17 (9k)",
            chipCode = "C17",
            summary = "9k 5/5/5 equal 14.3mm \u00b7 max 4/key \u00b7 95.2%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C18_C9_8K(
            id = "c18_c9_8k",
            label = "C18: 8-Key Uniform 5/4/5 T9-Killer (14-18mm equal keys, max 5/key, beats T9 +2% · 93.9%)",
            shortLabel = "C18 (8k)",
            chipCode = "C18",
            summary = "8k 5/4/5 equal 14-18mm \u00b7 beats T9 +2% \u00b7 93.9%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C19_C9_7K(
            id = "c19_c9_7k",
            label = "C19: 7-Key Uniform 5/4/4 (14-18mm equal keys, max 5/key · 90.2%/98.7% t3)",
            shortLabel = "C19 (7k)",
            chipCode = "C19",
            summary = "7k 5/4/4 equal 14-18mm \u00b7 max 5/key \u00b7 90.2%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C20_C9_6K(
            id = "c20_c9_6k",
            label = "C20: 6-Key Uniform 4/4/4 (all 12 keys equal 17.8mm, 4-5/key, 5 vowels split · 87.3%)",
            shortLabel = "C20 (6k)",
            chipCode = "C20",
            summary = "6k 4/4/4 equal 17.8mm \u00b7 4-5/key \u00b7 87.3%",
            hasTopLevelNav = false,
            supportsQwertySwipe = true,
            isExperimental = true,
            isCombinableSeries = true,
        ),
        C21_C9_5K(
            id = "c21_c9_5k",
            label = "C21: 5-Key Uniform 3/4/4 Five-Vowel (18-24mm equal keys, 4-6/key, 1/vowel · 82.5%/96.1% t3)",
            shortLabel = "C21 (5k)",
            chipCode = "C21",
            summary = "5k 3/4/4 equal 18-24mm \u00b7 1/vowel \u00b7 82.5%",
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
        VISIBLE("visible", "Visible adaptive keys"),
        DIAGNOSTIC("diagnostic", "Diagnostic (true Voronoi + dots)");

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
        private const val KEY_SHOW_TOOL_ROW = "show_tool_row"
        private const val KEY_SHOW_SUGGESTION_ROW = "show_suggestion_row"
        private const val KEY_ALPHABETICAL_WITHIN_KEY = "alphabetical_within_key"
        private const val KEY_SPREAD_KEY_LETTERS = "spread_key_letters"
        private const val KEY_VOWEL_ACCENT = "vowel_accent_enabled"
        private const val KEY_MUTE_RARE_LETTERS = "mute_rare_letters"
        private const val KEY_ALWAYS_UPPERCASE_KEYS = "always_uppercase_keys"
        private const val KEY_AUTO_CAP = "auto_cap_enabled"
        private const val KEY_AUTO_CORRECT = "auto_correct_enabled"
        private const val KEY_HONOR_APP_NO_SUGGESTIONS = "honor_app_no_suggestions"
        private const val KEY_SLIDE_TYPING = "slide_typing_enabled"
        private const val KEY_TELEMETRY = "telemetry_enabled"
        private const val KEY_WRITING_ARCHIVE = "writing_archive_enabled"
        private const val KEY_VOICE_DRAFT_TEXT = "voice_draft_text"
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
