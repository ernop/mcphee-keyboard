package com.fuseki.mcpheekeyboard

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import android.util.Log
import com.fuseki.mcpheekeyboard.board.BoardFiles
import com.fuseki.mcpheekeyboard.board.FreeBoard
import java.io.File

class PrefsStore(context: Context) {

    private val prefs: SharedPreferences = openDeviceProtectedPrefs(context.applicationContext)

    init {
        BoardFiles.open(File(context.applicationContext.createDeviceProtectedStorageContext().filesDir, "boards"))
        migrateLegacyLayoutsIfNeeded()
        leaveMissingBoard()
    }

    private fun openDeviceProtectedPrefs(appContext: Context): SharedPreferences {
        val deContext = appContext.createDeviceProtectedStorageContext()
        val userManager = appContext.getSystemService(UserManager::class.java)
        // Migrate existing CE preferences before opening DE prefs so memory cache is never primed empty.
        if (userManager?.isUserUnlocked != false) {
            deContext.moveSharedPreferencesFrom(appContext, PREFS_NAME)
        }
        return deContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /**
     * One-time transactional migration from historical layout IDs (`c16_astra_c`, `a1_inverted_t`,
     * etc.) to the reorganized 19-layout canonical IDs. If the user's saved layout was retired,
     * says so in [pendingLayoutNotice] so the UI informs the user explicitly instead
     * of failing silently.
     */
    private fun migrateLegacyLayoutsIfNeeded() {
        if (prefs.getBoolean(KEY_LAYOUT_MIGRATED_V2, false)) return
        val rawCurrent = prefs.getString(KEY_QWERTY_DESIGN, null)
        val rawPrev = prefs.getString(KEY_PREVIOUS_QWERTY_DESIGN, null)
        val editor = prefs.edit().putBoolean(KEY_LAYOUT_MIGRATED_V2, true)

        if (rawCurrent != null) {
            val mapped = LayoutLineage.canonicalIdFor(rawCurrent)
            if (mapped != null) {
                editor.putString(KEY_QWERTY_DESIGN, mapped)
            } else if (QwertyDesign.findByIdOrNull(rawCurrent) == null) {
                editor.putString(KEY_QWERTY_DESIGN, QwertyDesign.COMPACT_16_ASTRA.id)
                editor.putString(KEY_LAYOUT_NOTICE, "Layout '$rawCurrent' was retired; using ${QwertyDesign.COMPACT_16_ASTRA.shortLabel}")
            }
        }
        if (rawPrev != null) {
            val mappedPrev = LayoutLineage.canonicalIdFor(rawPrev)
            when {
                mappedPrev != null -> editor.putString(KEY_PREVIOUS_QWERTY_DESIGN, mappedPrev)
                QwertyDesign.findByIdOrNull(rawPrev) == null -> editor.remove(KEY_PREVIOUS_QWERTY_DESIGN)
            }
        }
        editor.apply()
    }

    /** The list of layouts has [board] from now on, in the place of the one with the same id if there is one. */
    fun addBoard(board: FreeBoard) {
        BoardFiles.add(board)
        boardsChanged()
    }

    /** Removes a board from a file, or a file that is no board ([BoardFiles.unreadable]). */
    fun removeBoard(id: String) {
        BoardFiles.remove(id)
        boardsChanged()
    }

    /** The chosen board may be another one now although its id is the same: whoever listens to the settings looks again. */
    private fun boardsChanged() {
        leaveMissingBoard()
        prefs.edit().putInt(KEY_BOARDS_CHANGED, prefs.getInt(KEY_BOARDS_CHANGED, 0) + 1).apply()
    }

    /** Where the file of the chosen board is gone or no board any more, the default layout takes its place, and [pendingLayoutNotice] says so. */
    private fun leaveMissingBoard() {
        val chosen = prefs.getString(KEY_QWERTY_DESIGN, null) ?: return
        if (QwertyDesign.findByIdOrNull(chosen) != null) return
        val instead = QwertyDesign.COMPACT_16_ASTRA
        val what = if (BoardFiles.unreadable.any { it.id == chosen }) "cannot be read" else "is gone"
        Log.e(TAG, "CHOSEN_BOARD_HAS_NO_FILE id=$chosen file=\"$what\" now=${instead.id}")
        prefs.edit()
            .putString(KEY_QWERTY_DESIGN, instead.id)
            .putString(KEY_LAYOUT_NOTICE, "The file of the board '$chosen' $what; using ${instead.shortLabel}")
            .apply()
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

    var centerDotEnabled: Boolean
        get() = prefs.getBoolean(KEY_CENTER_DOT, false)
        set(value) = prefs.edit().putBoolean(KEY_CENTER_DOT, value).apply()

    var toolRowHeightDp: Int
        get() = prefs.getInt(KEY_TOOL_ROW_HEIGHT_DP, FreeBoard.DEFAULT_TOOL_ROW_DP)
            .coerceIn(FreeBoard.MIN_TOOL_ROW_DP, FreeBoard.MAX_TOOL_ROW_DP)
        set(value) = prefs.edit()
            .putInt(KEY_TOOL_ROW_HEIGHT_DP, value.coerceIn(FreeBoard.MIN_TOOL_ROW_DP, FreeBoard.MAX_TOOL_ROW_DP))
            .apply()

    var shiftUpLevelsArrows: Boolean
        get() = prefs.getBoolean(KEY_SHIFT_UP_LEVELS_ARROWS, false)
        set(value) = prefs.edit().putBoolean(KEY_SHIFT_UP_LEVELS_ARROWS, value).apply()

    var shiftUpLevelsDelete: Boolean
        get() = prefs.getBoolean(KEY_SHIFT_UP_LEVELS_DELETE, false)
        set(value) = prefs.edit().putBoolean(KEY_SHIFT_UP_LEVELS_DELETE, value).apply()

    var autoCapEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CAP, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CAP, value).apply()

    var autoCorrectEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CORRECT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CORRECT, value).apply()

    /**
     * "Letters while typing": whether the letters on the screen follow the word, or stand as touched. One setting for the
     * boards [withMergedKeys], where the letters of the keys are often no text, and one for those with a key for each letter.
     */
    fun lettersFollow(withMergedKeys: Boolean): Boolean = prefs.getBoolean(lettersFollowKey(withMergedKeys), withMergedKeys)

    fun setLettersFollow(withMergedKeys: Boolean, follow: Boolean) =
        prefs.edit().putBoolean(lettersFollowKey(withMergedKeys), follow).apply()

    private fun lettersFollowKey(withMergedKeys: Boolean) = if (withMergedKeys) KEY_LETTERS_FOLLOW_MERGED else KEY_LETTERS_FOLLOW_SINGLE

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

    /**
     * A voice draft that builds 136 to 146 kept here, in device-protected storage, which is
     * readable before first unlock. [com.fuseki.mcpheekeyboard.voice.VoiceDraftStore] moves it to
     * credential-protected storage and removes this copy.
     */
    val legacyVoiceDraft: String?
        get() = prefs.getString(KEY_LEGACY_VOICE_DRAFT_TEXT, null)?.takeIf { it.isNotBlank() }

    fun removeLegacyVoiceDraft() {
        check(prefs.edit().remove(KEY_LEGACY_VOICE_DRAFT_TEXT).commit()) { "LEGACY_VOICE_DRAFT_REMOVE_FAILED" }
    }

    /** Why the layout is another one than the one that was chosen, until the user has been told. */
    var pendingLayoutNotice: String?
        get() = prefs.getString(KEY_LAYOUT_NOTICE, null)?.takeIf { it.isNotBlank() }
        set(value) {
            val editor = prefs.edit()
            if (value.isNullOrBlank()) editor.remove(KEY_LAYOUT_NOTICE)
            else editor.putString(KEY_LAYOUT_NOTICE, value)
            editor.apply()
        }

    var heightPreset: HeightPreset
        get() = HeightPreset.fromId(prefs.getString(KEY_HEIGHT_PRESET, HeightPreset.NORMAL.id))
        set(value) = prefs.edit().putString(KEY_HEIGHT_PRESET, value.id).apply()

    var qwertyDesign: QwertyDesign
        get() = QwertyDesign.fromId(prefs.getString(KEY_QWERTY_DESIGN, QwertyDesign.COMPACT_16_ASTRA.id))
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
            QwertyDesign.findByIdOrNull(savedId)
        }
        set(value) {
            val editor = prefs.edit()
            if (value == null) editor.remove(KEY_PREVIOUS_QWERTY_DESIGN)
            else editor.putString(KEY_PREVIOUS_QWERTY_DESIGN, value.id)
            editor.apply()
        }

    var pinnedLayoutIds: List<String>
        get() {
            val raw = prefs.getString(KEY_PINNED_LAYOUTS, null)
            if (raw.isNullOrBlank()) {
                return QwertyDesign.entries.filter { it.tier == LayoutTier.ACTIVE }.map { it.id }
            }
            val parsed = raw.split(',')
                .map { it.trim() }
                .mapNotNull { id -> QwertyDesign.findByIdOrNull(id)?.id }
                .distinct()
            return parsed.ifEmpty { QwertyDesign.entries.filter { it.tier == LayoutTier.ACTIVE }.map { it.id } }
        }
        set(value) {
            val clean = value.mapNotNull { QwertyDesign.findByIdOrNull(it)?.id }.distinct()
            prefs.edit().putString(KEY_PINNED_LAYOUTS, clean.joinToString(",")).apply()
        }

    fun pinnedDesigns(): List<QwertyDesign> =
        pinnedLayoutIds.mapNotNull { QwertyDesign.findByIdOrNull(it) }

    fun isPinned(design: QwertyDesign): Boolean = design.id in pinnedLayoutIds

    fun togglePinned(design: QwertyDesign): Boolean {
        val current = pinnedLayoutIds.toMutableList()
        val nowPinned = if (design.id in current) {
            if (current.size <= 1) return true
            current.remove(design.id)
            false
        } else {
            current.add(design.id)
            true
        }
        pinnedLayoutIds = current
        return nowPinned
    }

    var layoutChangerOpen: Boolean
        get() = prefs.getBoolean(KEY_LAYOUT_CHANGER_OPEN, false)
        set(value) = prefs.edit().putBoolean(KEY_LAYOUT_CHANGER_OPEN, value).apply()

    var touchAdaptMode: TouchAdaptMode
        get() = TouchAdaptMode.fromId(prefs.getString(KEY_TOUCH_ADAPT_MODE, TouchAdaptMode.OFF.id))
        set(value) = prefs.edit().putString(KEY_TOUCH_ADAPT_MODE, value.id).apply()

    /** Anchor-preserving continuation cues when 4+ letters narrow to 1..5 exact longer words. */
    var continuationCueMode: ContinuationCueMode
        get() = ContinuationCueMode.fromId(prefs.getString(KEY_CONTINUATION_CUE_MODE, ContinuationCueMode.FADE.id))
        set(value) = prefs.edit().putString(KEY_CONTINUATION_CUE_MODE, value.id).apply()

    /** Directional corner/quadrant flick on 2/3/4-letter merged keys for 1-gesture literal letters. */
    var cornerFlickEnabled: Boolean
        get() = prefs.getBoolean(KEY_CORNER_FLICK, true)
        set(value) = prefs.edit().putBoolean(KEY_CORNER_FLICK, value).apply()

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

    enum class LayoutFamily(val id: String, val label: String) {
        COMPACT("compact", "Compact"),
        QWERTY("qwerty", "QWERTY"),
        MERGED("merged", "Merged"),
        ULTRA("ultra", "Ultra"),
        SPLIT("split", "Split"),

        /** The boards from files: their keys stand anywhere. */
        FREE("free", "Free"),
    }

    enum class LayoutTier {
        ACTIVE,
        LAB,
    }

    /**
     * A letter layout: one of the built-in ones named below, or a board from a file. [entries] has them all, and whoever gets
     * one does not have to know which kind it is: its keys, their places and its geometry id come from
     * [com.fuseki.mcpheekeyboard.ui.KeyboardLayout] for both.
     *
     * Naming invariant for merged/compact/ultra keyboards: `C<N>` means `N = 26 - letterKeyCount`
     * (e.g. `C16` = 10 letter keys, `C17` = 9, `C14` = 12, `C8N` = 18). Suffix letters identify the
     * design axis (`A` Astra balanced, `X` collision-regrouped, `R` dedicated R, `Q` QWERTY-local,
     * `V` vowel split/row, `H` high Space, `N` nav, `J` j·k merge). Full QWERTY uses `QT`/`QN`/`QW`,
     * and personal split uses `ES`.
     */
    class QwertyDesign private constructor(
        val id: String,
        val label: String,
        val shortLabel: String,
        val chipCode: String,
        val summary: String,
        val family: LayoutFamily,
        val tier: LayoutTier,
        val letterKeyCount: Int,
        val hasTopLevelNav: Boolean = false,
        val supportsQwertySwipe: Boolean = true,
        /** The keys of a board from a file; null for a built-in layout, whose keys stand in rows. */
        val board: FreeBoard? = null,
    ) {
        val isExperimental: Boolean get() = family != LayoutFamily.QWERTY
        val isCombinableSeries: Boolean get() = family == LayoutFamily.MERGED || family == LayoutFamily.COMPACT || family == LayoutFamily.ULTRA

        /** A board that has come in the place of another one with the same id is another layout. */
        override fun equals(other: Any?): Boolean = this === other || (other is QwertyDesign && id == other.id && board == other.board)

        override fun hashCode(): Int = id.hashCode()

        override fun toString(): String = id

        companion object {
            private val builtIn = ArrayList<QwertyDesign>()

            private fun QwertyDesign.builtIn(): QwertyDesign = also { builtIn += it }

            // --- Active (8 everyday & A/B challenger keyboards) ---
            val COMPACT_16_ASTRA = QwertyDesign(
                id = "compact_16_astra",
                label = "C16A: Astra (10 keys, balanced controls)",
                shortLabel = "C16A Astra",
                chipCode = "C16A",
                summary = "10 keys \u00b7 balanced daily driver \u00b7 43% Space",
                family = LayoutFamily.COMPACT,
                tier = LayoutTier.ACTIVE,
                letterKeyCount = 10,
            ).builtIn()
            val COMPACT_15_ARC = QwertyDesign(
                id = "compact_15_arc",
                label = "C15E: Arc Right-Thumb (11 keys, max 3/key, pure E)",
                shortLabel = "C15E Arc",
                chipCode = "C15E",
                summary = "11 keys \u00b7 lower-right thumb arc \u00b7 pure E \u00b7 max 3/key",
                family = LayoutFamily.COMPACT,
                tier = LayoutTier.ACTIVE,
                letterKeyCount = 11,
            ).builtIn()
            val COMPACT_16_ARC = QwertyDesign(
                id = "compact_16_arc",
                label = "C16E: Arc Right-Thumb (10 giant 5/5/5 keys, max 3/key)",
                shortLabel = "C16E Arc",
                chipCode = "C16E",
                summary = "10 giant keys \u00b7 lower-right thumb arc \u00b7 max 3/key",
                family = LayoutFamily.COMPACT,
                tier = LayoutTier.ACTIVE,
                letterKeyCount = 10,
            ).builtIn()
            val COMPACT_16_LOCAL = QwertyDesign(
                id = "compact_16_local",
                label = "C16X: Astra Local (10 keys, collision-regrouped low deck)",
                shortLabel = "C16X Local",
                chipCode = "C16X",
                summary = "10 keys \u00b7 collision-regrouped low deck",
                family = LayoutFamily.COMPACT,
                tier = LayoutTier.ACTIVE,
                letterKeyCount = 10,
            ).builtIn()
            val COMPACT_15_SPLIT_R = QwertyDesign(
                id = "compact_15_split_r",
                label = "C15R: Split R (11 keys, dedicated R low deck)",
                shortLabel = "C15R Split R",
                chipCode = "C15R",
                summary = "11 keys \u00b7 dedicated R \u00b7 safe top punctuation",
                family = LayoutFamily.COMPACT,
                tier = LayoutTier.ACTIVE,
                letterKeyCount = 11,
            ).builtIn()
            val COMPACT_14_LOCAL = QwertyDesign(
                id = "compact_14_local",
                label = "C14Q: Q-Local (12 keys, QWERTY zones, max 3/key)",
                shortLabel = "C14Q Local",
                chipCode = "C14Q",
                summary = "12 keys \u00b7 QWERTY-local low deck \u00b7 max 3/key",
                family = LayoutFamily.COMPACT,
                tier = LayoutTier.ACTIVE,
                letterKeyCount = 12,
            ).builtIn()
            val QWERTY_INVERTED = QwertyDesign(
                id = "qwerty_inverted",
                label = "QT: QWERTY Inverted-T (26 keys, Del over \u232b)",
                shortLabel = "QT Inv-T",
                chipCode = "QT",
                summary = "26 keys \u00b7 Del over \u232b \u00b7 top-level nav",
                family = LayoutFamily.QWERTY,
                tier = LayoutTier.ACTIVE,
                letterKeyCount = 26,
                hasTopLevelNav = true,
            ).builtIn()
            val QWERTY_NAV = QwertyDesign(
                id = "qwerty_nav",
                label = "QN: QWERTY Nav Strip (26 keys, top nav strip + Del over \u232b)",
                shortLabel = "QN Nav",
                chipCode = "QN",
                summary = "26 keys \u00b7 top nav strip \u00b7 large Del over \u232b",
                family = LayoutFamily.QWERTY,
                tier = LayoutTier.ACTIVE,
                letterKeyCount = 26,
                hasTopLevelNav = true,
            ).builtIn()

            // --- Lab (13 reference, intermediate, and experimental hypotheses) ---
            val QWERTY_CLASSIC = QwertyDesign(
                id = "qwerty_classic",
                label = "QW: Classic QWERTY (26 keys, standard reference)",
                shortLabel = "QW Classic",
                chipCode = "QW",
                summary = "26 keys \u00b7 standard 10-col QWERTY",
                family = LayoutFamily.QWERTY,
                tier = LayoutTier.LAB,
                letterKeyCount = 26,
            ).builtIn()
            val COMPACT_16 = QwertyDesign(
                id = "compact_16",
                label = "C16: Original Uniform (10 keys, 5/6/5 baseline)",
                shortLabel = "C16 Orig",
                chipCode = "C16",
                summary = "10 keys \u00b7 uniform 5/6/5 historical control",
                family = LayoutFamily.COMPACT,
                tier = LayoutTier.LAB,
                letterKeyCount = 10,
            ).builtIn()
            val MERGE_03_JK = QwertyDesign(
                id = "merge_03_jk",
                label = "C3J: Classic Merge (23 keys, q\u00b7w z\u00b7x j\u00b7k)",
                shortLabel = "C3J Merge",
                chipCode = "C3J",
                summary = "23 keys \u00b7 q\u00b7w z\u00b7x j\u00b7k \u00b7 2u \u232b + Del",
                family = LayoutFamily.MERGED,
                tier = LayoutTier.LAB,
                letterKeyCount = 23,
            ).builtIn()
            val MERGE_06 = QwertyDesign(
                id = "merge_06",
                label = "C6: Seven-Column (20 keys, 6 merged pairs)",
                shortLabel = "C6 7-Col",
                chipCode = "C6",
                summary = "20 keys \u00b7 7-col \u00b7 6 V+C pairs",
                family = LayoutFamily.MERGED,
                tier = LayoutTier.LAB,
                letterKeyCount = 20,
            ).builtIn()
            val MERGE_08_NAV = QwertyDesign(
                id = "merge_08_nav",
                label = "C8N: Uniform 18 (18 keys, 8/8/8 with word arrows)",
                shortLabel = "C8N 18k",
                chipCode = "C8N",
                summary = "18 keys \u00b7 8/8/8 equal keys \u00b7 word arrows",
                family = LayoutFamily.MERGED,
                tier = LayoutTier.LAB,
                letterKeyCount = 18,
            ).builtIn()
            val MERGE_10 = QwertyDesign(
                id = "merge_10",
                label = "C10: Uniform 16 (16 keys, 8/7/7)",
                shortLabel = "C10 16k",
                chipCode = "C10",
                summary = "16 keys \u00b7 8/7/7 equal keys \u00b7 ijgv + ml",
                family = LayoutFamily.MERGED,
                tier = LayoutTier.LAB,
                letterKeyCount = 16,
            ).builtIn()
            val MERGE_13 = QwertyDesign(
                id = "merge_13",
                label = "C13: Uniform 13 (13 keys, 7/6/6)",
                shortLabel = "C13 13k",
                chipCode = "C13",
                summary = "13 keys \u00b7 7/6/6 equal keys \u00b7 dfb ijgv okl",
                family = LayoutFamily.MERGED,
                tier = LayoutTier.LAB,
                letterKeyCount = 13,
            ).builtIn()
            val COMPACT_14_VOWEL = QwertyDesign(
                id = "compact_14_vowel",
                label = "C14V: Vowel Split (12 keys, 2/5/5 low deck)",
                shortLabel = "C14V Vowel",
                chipCode = "C14V",
                summary = "12 keys \u00b7 AEI/OU left \u00b7 max 3/key low deck",
                family = LayoutFamily.COMPACT,
                tier = LayoutTier.LAB,
                letterKeyCount = 12,
            ).builtIn()
            val COMPACT_15_VOWEL = QwertyDesign(
                id = "compact_15_vowel",
                label = "C15V: Vowel Row (11 keys, 2-row deck, vowels on R2)",
                shortLabel = "C15V 2-Row",
                chipCode = "C15V",
                summary = "11 keys \u00b7 2-row deck \u00b7 AEIOU on R2",
                family = LayoutFamily.COMPACT,
                tier = LayoutTier.LAB,
                letterKeyCount = 11,
            ).builtIn()
            val COMPACT_16_RAISED = QwertyDesign(
                id = "compact_16_raised",
                label = "C16H: Raised Space (10 keys, Space on R2)",
                shortLabel = "C16H High",
                chipCode = "C16H",
                summary = "10 keys \u00b7 raised Space on R2",
                family = LayoutFamily.COMPACT,
                tier = LayoutTier.LAB,
                letterKeyCount = 10,
            ).builtIn()
            val ULTRA_17 = QwertyDesign(
                id = "ultra_17",
                label = "C17: Uniform 9 (9 keys, 5/5/5)",
                shortLabel = "C17 9k",
                chipCode = "C17",
                summary = "9 keys \u00b7 5/5/5 equal keys \u00b7 max 4/key",
                family = LayoutFamily.ULTRA,
                tier = LayoutTier.LAB,
                letterKeyCount = 9,
            ).builtIn()
            val ULTRA_18 = QwertyDesign(
                id = "ultra_18",
                label = "C18: Uniform 8 (8 keys, 5/4/5)",
                shortLabel = "C18 8k",
                chipCode = "C18",
                summary = "8 keys \u00b7 5/4/5 equal keys \u00b7 max 5/key",
                family = LayoutFamily.ULTRA,
                tier = LayoutTier.LAB,
                letterKeyCount = 8,
            ).builtIn()
            val ERGO_PERSONAL = QwertyDesign(
                id = "ergo_personal",
                label = "ES: Personal Split (25 keys, two-thumb split)",
                shortLabel = "ES Split",
                chipCode = "ES",
                summary = "25 keys \u00b7 two-thumb split \u00b7 q\u00b7z merged",
                family = LayoutFamily.SPLIT,
                tier = LayoutTier.LAB,
                letterKeyCount = 25,
                supportsQwertySwipe = false,
            ).builtIn()

            /** The layouts that are part of the app, in the order in which they are shown. */
            val BUILT_IN: List<QwertyDesign> = builtIn.toList()

            /** Every layout there is now: the built-in ones, then the boards from files. */
            val entries: List<QwertyDesign> get() = BUILT_IN + BoardFiles.designs

            fun of(board: FreeBoard): QwertyDesign {
                val letterKeys = board.keys.count { it.letters.isNotEmpty() }
                val does = board.keys.map { it.does }
                return QwertyDesign(
                    id = board.id,
                    label = "${board.code}: ${board.name} ($letterKeys keys, no rows)",
                    shortLabel = "${board.code} ${board.name}",
                    chipCode = board.code,
                    summary = "$letterKeys keys \u00b7 no rows \u00b7 from a file",
                    family = LayoutFamily.FREE,
                    tier = LayoutTier.LAB,
                    letterKeyCount = letterKeys,
                    hasTopLevelNav = does.containsAll(listOf("left", "right", "up", "down")),
                    supportsQwertySwipe = false,
                    board = board,
                )
            }

            fun findByIdOrNull(id: String?): QwertyDesign? {
                if (id.isNullOrBlank()) return null
                entries.firstOrNull { it.id == id }?.let { return it }
                val mapped = LayoutLineage.canonicalIdFor(id)
                return mapped?.let { cid -> entries.firstOrNull { it.id == cid } }
            }

            fun fromId(id: String?): QwertyDesign =
                findByIdOrNull(id) ?: COMPACT_16_ASTRA
        }
    }

    /**
     * Authoritative lineage of all 41 historical layout IDs for preference migration and
     * telemetry v8 `layout_lineage` (never rewriting historical `qwerty_design` or `geometry_id`).
     */
    object LayoutLineage {
        data class Entry(
            val recordedDesign: String,
            val currentLayoutId: String?,
            val disposition: String,
        )

        val LEGACY_TO_CANONICAL: Map<String, String> = linkedMapOf(
            "c16_astra_c" to QwertyDesign.COMPACT_16_ASTRA.id,
            "c16x_local" to QwertyDesign.COMPACT_16_LOCAL.id,
            "c15r_split_r" to QwertyDesign.COMPACT_15_SPLIT_R.id,
            "q12_local" to QwertyDesign.COMPACT_14_LOCAL.id,
            "a1_inverted_t" to QwertyDesign.QWERTY_INVERTED.id,
            "a2_nav_strip" to QwertyDesign.QWERTY_NAV.id,
            "classic" to QwertyDesign.QWERTY_CLASSIC.id,
            "c16_c9_10k" to QwertyDesign.COMPACT_16.id,
            "r2_merged_qwerty" to QwertyDesign.MERGE_03_JK.id,
            "c6_comb_6" to QwertyDesign.MERGE_06.id,
            "c9_super_nav" to QwertyDesign.MERGE_08_NAV.id,
            "c10_c9_6col" to QwertyDesign.MERGE_10.id,
            "c13_c9_5col_13k" to QwertyDesign.MERGE_13.id,
            "k12_vowel_split" to QwertyDesign.COMPACT_14_VOWEL.id,
            "q11_vowel_row" to QwertyDesign.COMPACT_15_VOWEL.id,
            "c16r_raised" to QwertyDesign.COMPACT_16_RAISED.id,
            "c17_c9_9k" to QwertyDesign.ULTRA_17.id,
            "c18_c9_8k" to QwertyDesign.ULTRA_18.id,
            "r5_ernest_split" to QwertyDesign.ERGO_PERSONAL.id,
        )

        val RETIRED_IDS: Set<String> = linkedSetOf(
            "c1_comb_1",
            "c2_comb_2",
            "c3_comb_3",
            "c3s_rare_super",
            "c4_comb_4",
            "c8_comb_8",
            "c11_c9_6col_15k",
            "c12_c9_6col_14k",
            "c14_c9_5col_12k",
            "c15_c9_4col_10k",
            "c16b_centered",
            "c16c_astra",
            "c16d_down",
            "c16l_low",
            "l10_low_deck",
            "c19_c9_7k",
            "c20_c9_6k",
            "c21_c9_5k",
            "r1_big8_quasi",
            "r3_split_qwerty",
            "r4_kalq",
            "a3_one_handed",
        )

        fun canonicalIdFor(recordedDesign: String): String? = LEGACY_TO_CANONICAL[recordedDesign]

        fun allEntries(): List<Entry> = buildList(LEGACY_TO_CANONICAL.size + RETIRED_IDS.size) {
            for ((oldId, newId) in LEGACY_TO_CANONICAL) {
                add(Entry(oldId, newId, "renamed"))
            }
            for (retiredId in RETIRED_IDS) {
                add(Entry(retiredId, null, "retired"))
            }
        }
    }

    enum class TouchAdaptMode(val id: String, val label: String) {
        /** The keys as painted; nothing learned from presses is used. */
        OFF("off", "Standard"),

        /** The keys look as painted, and presses follow the learned borders. */
        INVISIBLE("invisible", "Invisible"),

        /** The keys are drawn where the learned borders are. */
        VISIBLE("visible", "Visible"),

        /** As [VISIBLE], with a dot where each key is aimed for. */
        DIAGNOSTIC("diagnostic", "Diagnostic");

        companion object {
            fun fromId(id: String?): TouchAdaptMode =
                entries.firstOrNull { it.id == id } ?: OFF
        }
    }

    enum class ContinuationCueMode(val id: String, val label: String) {
        OFF("off", "Off"),
        FADE("fade", "Green + fade"),
        FADE_AND_EXPAND("fade_and_expand", "Green + expand");

        companion object {
            fun fromId(id: String?): ContinuationCueMode =
                entries.firstOrNull { it.id == id } ?: FADE
        }
    }

    companion object {
        const val PROFILE_CASUAL = "casual"
        const val PROFILE_STANDARD = "standard"
        const val PROFILE_STRICT = "strict"

        private const val TAG = "PrefsStore"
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
        private const val KEY_CENTER_DOT = "center_dot_enabled"
        private const val KEY_TOOL_ROW_HEIGHT_DP = "tool_row_height_dp"
        private const val KEY_SHIFT_UP_LEVELS_ARROWS = "shift_up_levels_arrows"
        private const val KEY_SHIFT_UP_LEVELS_DELETE = "shift_up_levels_delete"
        private const val KEY_AUTO_CAP = "auto_cap_enabled"
        private const val KEY_AUTO_CORRECT = "auto_correct_enabled"
        private const val KEY_LETTERS_FOLLOW_MERGED = "letters_follow_merged_keys"
        private const val KEY_LETTERS_FOLLOW_SINGLE = "letters_follow_single_keys"
        private const val KEY_HONOR_APP_NO_SUGGESTIONS = "honor_app_no_suggestions"
        private const val KEY_SLIDE_TYPING = "slide_typing_enabled"
        private const val KEY_TELEMETRY = "telemetry_enabled"
        private const val KEY_WRITING_ARCHIVE = "writing_archive_enabled"
        private const val KEY_LEGACY_VOICE_DRAFT_TEXT = "voice_draft_text"
        private const val KEY_LAYOUT_MIGRATED_V2 = "layout_migrated_v2"
        private const val KEY_LAYOUT_NOTICE = "layout_notice"
        private const val KEY_BOARDS_CHANGED = "boards_changed"
        private const val KEY_PINNED_LAYOUTS = "pinned_layout_ids"
        private const val KEY_HEIGHT_PRESET = "height_preset"
        private const val KEY_QWERTY_DESIGN = "qwerty_design"
        private const val KEY_PREVIOUS_QWERTY_DESIGN = "previous_qwerty_design"
        private const val KEY_LAYOUT_CHANGER_OPEN = "layout_changer_open"
        private const val KEY_TOUCH_ADAPT_MODE = "touch_adapt_mode"
        private const val KEY_CONTINUATION_CUE_MODE = "continuation_cue_mode"
        private const val KEY_CORNER_FLICK = "corner_flick_enabled"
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
