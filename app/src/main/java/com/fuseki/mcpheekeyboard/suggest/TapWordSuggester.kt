package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.swipe.ContractionSpec
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.EXTENDED_HUNSPELL_RANK
import com.fuseki.mcpheekeyboard.swipe.forEachIndexedWord
import com.fuseki.mcpheekeyboard.swipe.LexiconFilter
import com.fuseki.mcpheekeyboard.swipe.LexiconWordTier
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.swipe.SwipeTextHelper
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import java.util.Arrays
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

data class TapSuggestion(
    val word: String,
    val autoCommit: Boolean,
    val kind: Kind,
    val isMergedExact: Boolean = false,
) {
    enum class Kind {
        CONTRACTION,
        CORRECTION,
        SPLIT,
        COMPLETION,
        LITERAL,
    }
}

data class ActiveWordSlice(
    val word: String,
    val previousWord: String?,
    val charsBeforeCursor: Int = word.length,
    val charsAfterCursor: Int = 0,
) {
    val isMidWord: Boolean get() = charsAfterCursor > 0
}

/**
 * Pure-Kotlin live tap suggester combining curated contraction recovery, 2D key-hit coordinates,
 * correlated hand-drift recovery, spacebar-miss multi-word splits, bigram next-word prediction,
 * and prefix completions.
 */
class TapWordSuggester private constructor(
    private val entryByLower: HashMap<String, LexEntry>,
    private val wordToId: HashMap<String, Int>,
    private val idToWord: Array<String>,
    private val byLength: Array<Array<LexEntry>>,
    private val byFirstLetter: Array<Array<LexEntry>>,
    private val byFirstTwoLetters: Array<Array<LexEntry>>,
    private val bigrams: SwipeBigramTable,
    private val lexiconFilter: LexiconFilter,
) {

    // Contiguous masks reject impossible OSA matches without chasing every LexEntry reference.
    private val masks = Array(byLength.size) { len ->
        IntArray(byLength[len].size) { i -> letterBitmask(byLength[len][i].lower) }
    }

    /** The lexicon in one layout's key presses, so the edit searches compare keys without a lookup per letter. */
    private class LayoutKeys(
        val geometry: KeyGeometry,
        /** [masks] as [KeyGeometry.keyMask], by length bucket. */
        val masks: Array<IntArray>,
        /** Each word with every letter replaced by the first letter of its key, by length bucket. */
        val spellings: Array<Array<String>>,
    ) {
        fun spell(word: String): String =
            if (geometry.hasMergedKeys) String(CharArray(word.length) { i -> 'a' + geometry.keyIndexOf(word[i]) }) else word
    }

    @Volatile
    private var layoutKeysCache: LayoutKeys? = null

    /** Built on the first search after the layout changes. */
    private fun layoutKeysFor(geom: KeyGeometry): LayoutKeys {
        layoutKeysCache?.let { if (it.geometry == geom) return it }
        val keys = if (geom.hasMergedKeys) {
            val spellings = Array(byLength.size) { len -> Array(byLength[len].size) { "" } }
            val built = LayoutKeys(geom, Array(masks.size) { len -> IntArray(masks[len].size) { i -> geom.keyMask(masks[len][i]) } }, spellings)
            for (len in byLength.indices) for (i in byLength[len].indices) spellings[len][i] = built.spell(byLength[len][i].lower)
            built
        } else {
            LayoutKeys(geom, masks, Array(byLength.size) { len -> Array(byLength[len].size) { i -> byLength[len][i].lower } })
        }
        layoutKeysCache = keys
        return keys
    }

    private class LexEntry(
        val lower: String,
        val display: String,
        val rank: Int,
        val wordId: Int,
        val isProperNoun: Boolean = false,
        val isNoSuggest: Boolean = false,
        val isPersonName: Boolean = false,
        val isAlsoCommonName: Boolean = false,
        val exactOnly: Boolean = false,
        val ambiguous: Boolean = false,
    ) {
        // Splitting a lowercase run-on supplies no evidence for a shift to a proper name.
        val splitDisplay: String get() = if (isProperNoun) lower else display
    }

    private class UserOverlay(
        val customLowerToDisplay: Map<String, String>,
        val ignoredLower: Set<String>,
        val contactLowerToDisplay: Map<String, String> = emptyMap(),
        val contactLettersToDisplay: Map<String, String> = emptyMap(),
    ) {
        companion object {
            val EMPTY = UserOverlay(emptyMap(), emptySet(), emptyMap(), emptyMap())
        }
    }

    private class ScoredCand(
        var display: String,
        var normLower: String,
        var kind: TapSuggestion.Kind,
        var score: Float,
        var autoEligible: Boolean,
        var isCurated: Boolean,
        var isMergedExact: Boolean = false,
        var isPersonName: Boolean = false,
        var isProperNoun: Boolean = false,
        /** Where the display's casing comes from; a duplicate replaces it only from an equal or stronger source. */
        var casing: CasingSource = CasingSource.SCORED,
        /** The grammar tie-break's change to [score]; it scores only some candidates. */
        var grammarAdjustment: Float = 0f,
    )

    /** Sources of a candidate's casing, weakest first. */
    private enum class CasingSource {
        /** Whichever source scores the word best writes it. */
        SCORED,
        /** The user's saved spelling ([savedSpelling]). */
        SAVED,
        /** The casing the user's own accepts of this correction show. */
        LEARNED,
    }

    private class OsaScratch {
        val r0 = IntArray(MAX_SPATIAL_LEN + 4)
        val r1 = IntArray(MAX_SPATIAL_LEN + 4)
        val r2 = IntArray(MAX_SPATIAL_LEN + 4)
        val countScratch = IntArray(26)
        val alignCost = FloatArray((MAX_SPATIAL_LEN + 1) * (MAX_SPATIAL_LEN + 3))
        val extraPressCost = FloatArray(MAX_SPATIAL_LEN)
        val missedLetterCost = FloatArray(MAX_SPATIAL_LEN + 2)
        val typedKeyCounts = IntArray(26)
        val sharedKeyCounts = IntArray(26)
    }

    private class CalibratedKeyCenters(
        val keyX: FloatArray,
        val keyY: FloatArray,
        val xWeight: FloatArray,
        val geometry: KeyGeometry = SwipeGeometry.DEFAULT_GEOMETRY,
        val spaceReach: TouchCalibration.SpaceReach = TouchCalibration.SpaceReach.NONE,
    ) {
        companion object {
            val DEFAULT: CalibratedKeyCenters = fromProfile(TouchCalibration.EMPTY, SwipeGeometry.DEFAULT_GEOMETRY)

            fun fromProfile(
                profile: TouchCalibration.Profile,
                geometry: KeyGeometry = SwipeGeometry.DEFAULT_GEOMETRY,
            ): CalibratedKeyCenters {
                val kx = FloatArray(26) { geometry.keyX(it) }
                val ky = FloatArray(26) { geometry.keyY(it) }
                val xw = FloatArray(26) { 1f }
                if (profile.isReady) {
                    for (i in 0 until 26) {
                        // Every letter of a merged key sits where that key is pressed.
                        val cal = profile.forKey(geometry.mergedGroupOf('a' + i)) ?: continue
                        kx[i] += cal.biasX
                        ky[i] += cal.biasY * SwipeGeometry.ROW_ASPECT
                        // Gentle Gaussian inverse-variance weighting around typical thumb scatter.
                        val sigma = cal.stdX.coerceIn(0.22f, 0.48f)
                        val ratio = TYPICAL_PRESS_STD_X / sigma
                        xw[i] = (0.75f + 0.25f * ratio * ratio).coerceIn(0.75f, 1.35f)
                    }
                }
                return CalibratedKeyCenters(kx, ky, xw, geometry, profile.spaceReach)
            }
        }
    }

    private class ScoreCtx(
        val prevId: Int,
        val prevNorm: String?,
        val recentContextWords: Set<String>,
        val personal: PersonalTypingModel,
        val cal: CalibratedKeyCenters,
    )

    private val scratchLocal = ThreadLocal.withInitial { OsaScratch() }

    @Volatile
    private var userOverlay: UserOverlay = UserOverlay.EMPTY

    private val geometryCalibrationLock = Any()

    @Volatile
    private var currentTouchProfile: TouchCalibration.Profile = TouchCalibration.EMPTY

    @Volatile
    private var currentLayoutGeometry: KeyGeometry = SwipeGeometry.DEFAULT_GEOMETRY

    @Volatile
    private var calibratedCenters: CalibratedKeyCenters = CalibratedKeyCenters.DEFAULT

    @Volatile
    private var personalModel: PersonalTypingModel = PersonalTypingModel.EMPTY

    @Volatile
    private var personalFormIndex: PersonalFormIndex = PersonalFormIndex.EMPTY

    fun updatePersonalFormIndex(index: PersonalFormIndex) {
        personalFormIndex = index
    }

    fun updateTouchCalibration(profile: TouchCalibration.Profile) {
        synchronized(geometryCalibrationLock) {
            currentTouchProfile = profile
            calibratedCenters = CalibratedKeyCenters.fromProfile(profile, currentLayoutGeometry)
        }
    }

    /**
     * Switches spatial tap geometry synchronously. Whenever [geometry] differs from the previous
     * layout geometry, any retained [currentTouchProfile] from the old layout is cleared atomically
     * (unless an explicit replacement [touchProfile] is provided) so stale offsets are never
     * combined with the new physical key layout while async calibration loads.
     */
    fun updateLayoutGeometry(
        geometry: KeyGeometry,
        touchProfile: TouchCalibration.Profile? = null,
    ) {
        synchronized(geometryCalibrationLock) {
            val nextProfile = when {
                touchProfile != null -> touchProfile
                geometry != currentLayoutGeometry -> TouchCalibration.EMPTY
                else -> currentTouchProfile
            }
            currentLayoutGeometry = geometry
            currentTouchProfile = nextProfile
            calibratedCenters = CalibratedKeyCenters.fromProfile(nextProfile, geometry)
        }
    }

    internal fun activeTouchCalibrationForTest(): TouchCalibration.Profile = currentTouchProfile

    internal fun calibratedKeyCenterForTest(ch: Char): SwipePoint =
        calibratedCenters.let { SwipePoint(it.keyX[ch - 'a'], it.keyY[ch - 'a']) }

    internal fun activeLayoutGeometryForTest(): KeyGeometry = currentLayoutGeometry

    fun updatePersonalModel(model: PersonalTypingModel) {
        personalModel = model
    }

    fun updateUserLists(
        customWords: Collection<String>,
        ignoredWords: Collection<String>,
        contactNames: Collection<String> = emptyList(),
    ) {
        userOverlay = userOverlayOf(customWords, ignoredWords, contactNames)
    }

    /** [isVerifiedWord] for the given lists rather than those in use, to build a model of one revision. */
    fun verifiedWordCheck(
        customWords: Collection<String>,
        ignoredWords: Collection<String>,
        contactNames: Collection<String>,
    ): (String) -> Boolean {
        val overlay = userOverlayOf(customWords, ignoredWords, contactNames)
        return { isVerifiedWord(it, overlay) }
    }

    private fun userOverlayOf(
        customWords: Collection<String>,
        ignoredWords: Collection<String>,
        contactNames: Collection<String>,
    ): UserOverlay {
        val customMap = LinkedHashMap<String, String>(customWords.size)
        for (raw in customWords) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            customMap.putIfAbsent(LexiconConstants.userListKey(trimmed), trimmed)
        }
        val ignoredSet = HashSet<String>(ignoredWords.size)
        for (raw in ignoredWords) {
            val low = LexiconConstants.userListKey(raw)
            if (low.isNotEmpty()) ignoredSet.add(low)
        }
        val contactLowerMap = LinkedHashMap<String, String>(contactNames.size)
        val contactLettersMap = LinkedHashMap<String, String>(contactNames.size)
        for (raw in contactNames) {
            val trimmed = raw.trim()
            if (trimmed.length < 2 || trimmed.length > MAX_SPATIAL_LEN) continue
            val low = LexiconConstants.userListKey(trimmed)
            if (customMap.containsKey(low) || ignoredSet.contains(low)) continue
            val letters = LexiconConstants.nameLettersKey(trimmed)
            if (letters.length < 2 || letters.length > MAX_SPATIAL_LEN) continue
            contactLowerMap.putIfAbsent(low, trimmed)
            contactLettersMap.putIfAbsent(letters, trimmed)
        }
        return UserOverlay(customMap, ignoredSet, contactLowerMap, contactLettersMap)
    }

    /** Literal recognition outside the indexed length range of the tap decoder. */
    private fun isExtendedHunspellWord(lower: String): Boolean {
        if (lexiconFilter === LexiconFilter.UNFILTERED) return false
        if (lower.length <= MAX_SPATIAL_LEN) return lexiconFilter.isNoSuggest(lower)
        for (i in lower.indices) {
            if (lower[i] !in 'a'..'z') return false
        }
        val tier = lexiconFilter.classify(lower)
        return tier != LexiconWordTier.REJECTED
    }

    // Rebuilding the model and showing "+ word" must not treat inferred words as explicit saves.
    internal fun isVerifiedWord(rawWord: String): Boolean = isVerifiedWord(rawWord, userOverlay)

    private fun isVerifiedWord(rawWord: String, overlay: UserOverlay): Boolean {
        if (rawWord.isEmpty()) return false
        val lower = rawWord.replace('\u2019', '\'').lowercase(Locale.US)
        return entryByLower[lower]?.let { !it.ambiguous || (it.isProperNoun && it.display == rawWord) } == true ||
            overlay.customLowerToDisplay.containsKey(lower) ||
            overlay.contactLowerToDisplay.containsKey(lower) ||
            overlay.contactLettersToDisplay.containsKey(lower) ||
            overlay.ignoredLower.contains(lower) ||
            isExtendedHunspellWord(lower)
    }

    fun isKnownWord(rawWord: String): Boolean =
        isVerifiedWord(rawWord) || rawWord.lowercase(Locale.US) in personalModel.learnedWords

    /**
     * Detects accidental mid-word Space splits live (`"beauti"` + `"ful"` -> `"beautiful"`,
     * `"to"` + `"morrow"` -> `"tomorrow"`). Triggers only when the combined word is a common
     * dictionary word and at least one half is unknown or significantly rarer than the merged word.
     */
    fun suggestCrossSpaceMerge(previousWord: String?, currentWord: String?): String? {
        if (previousWord.isNullOrEmpty() || currentWord.isNullOrEmpty()) return null
        if (previousWord.length < 2 || currentWord.length < 2) return null
        if (previousWord.length + currentWord.length > MAX_SPATIAL_LEN) return null
        val leftLow = previousWord.lowercase(Locale.US)
        val rightLow = currentWord.lowercase(Locale.US)
        if (!leftLow.all { it in 'a'..'z' } || !rightLow.all { it in 'a'..'z' }) return null

        val joined = leftLow + rightLow
        val merged = entryByLower[joined] ?: return null
        if (merged.isNoSuggest || merged.exactOnly || merged.rank > 12_000) return null

        val leftEntry = entryByLower[leftLow]
        val rightEntry = entryByLower[rightLow]
        val leftKnownCommon = leftEntry != null && leftEntry.rank <= 6_000
        val rightKnownCommon = rightEntry != null && rightEntry.rank <= 6_000
        // Do not merge two ordinary common words like "to day" unless one half is unknown/rare.
        if (leftKnownCommon && rightKnownCommon) return null

        return styleCandidate(previousWord, merged.display)
    }

    /**
     * Resolves a raw bigram token (including apostrophe-stripped contraction tokens such as
     * `"dont"` / `"im"`) to its registered [LexEntry] so contraction predictions are preserved.
     */
    private fun resolveBigramTargetEntry(rawToken: String): LexEntry? {
        entryByLower[rawToken]?.let { return it }
        val spec = LexiconConstants.CONTRACTION_BY_LETTERS[rawToken] ?: return null
        return entryByLower[spec.display.lowercase(Locale.US)]
    }

    /**
     * O(1) bigram next-word prediction when the cursor is between words (Issue 08),
     * blending the user's personal phrasing bigrams ahead of generic English bigrams.
     */
    fun predictNextWords(previousWord: String?, maxResults: Int = 3): List<String> {
        if (previousWord.isNullOrBlank() || maxResults <= 0) return emptyList()
        val prevNorm = previousWord.replace('\u2019', '\'').lowercase(Locale.US)
        val out = ArrayList<String>(maxResults)
        for (personalNext in personalModel.topNextWords(prevNorm, maxResults)) {
            if (out.size >= maxResults) break
            if (personalNext in LexiconConstants.WEB_TYPO_TOKENS) continue
            val pEntry = resolveBigramTargetEntry(personalNext)
            if (lexiconFilter.isNoSuggest(personalNext)) continue
            val disp = if (personalNext == "i") "I" else (pEntry?.display ?: personalNext)
            if (disp !in out) out.add(disp)
        }
        if (out.size >= maxResults) return out

        val prevId = wordToId[prevNorm] ?: wordToId[prevNorm.replace("'", "")] ?: return out
        val nextIds = bigrams.topNextWordIds(prevId, maxResults + 4)
        for (id in nextIds) {
            if (out.size >= maxResults) break
            if (id !in idToWord.indices) continue
            val w = idToWord[id]
            if (w.isEmpty()) continue
            val entry = resolveBigramTargetEntry(w)
            if (entry == null || entry.isNoSuggest || entry.isPersonName) continue
            val disp = if (w == "i") "I" else entry.display
            if (disp !in out) out.add(disp)
        }
        return out
    }

    /**
     * O(1) fast-path check for Space/punctuation commits: returns false whenever [rawWord]
     * cannot possibly trigger an automatic replacement, avoiding any lexicon scan on valid words.
     */
    fun needsBoundaryAutoCorrectCheck(
        rawWord: String,
        profile: String = "standard",
        sessionReverted: Set<String> = emptySet(),
        autoShorthand: Boolean = true,
    ): Boolean {
        if (rawWord.isEmpty()) return false
        val lower = rawWord.replace('\u2019', '\'').lowercase(Locale.US)
        if (lower == "i") {
            return rawWord != "I" && profile != "casual" && !sessionReverted.contains("i")
        }
        // Standalone lowercase "s" -> "a" (Issue 10: adjacent key slip on Space commit).
        if (rawWord == "s") {
            return !sessionReverted.contains("s") &&
                !userOverlay.customLowerToDisplay.containsKey("s") &&
                !userOverlay.ignoredLower.contains("s")
        }
        // Standalone "u" never stays bare "u" — always resolves to "I" (slip) or "you".
        if (lower == "u") {
            return !sessionReverted.contains("u") &&
                !userOverlay.customLowerToDisplay.containsKey("u") &&
                !userOverlay.ignoredLower.contains("u")
        }
        var letterCount = 0
        var hasLower = false
        for (k in 0 until rawWord.length) {
            val ch = rawWord[k]
            if (ch.isLetter()) {
                letterCount++
                if (ch.isLowerCase()) hasLower = true
            }
        }
        if (letterCount == 0) return false
        if (letterCount >= 2 && !hasLower) return false
        if (sessionReverted.contains(lower)) return false
        val formIdx = personalFormIndex
        // An explicit automatic shorthand expands even though its trigger is protected (punctuated
        // triggers such as `/sig` always are).
        if (autoShorthand && formIdx.autoShorthandForExact(rawWord, profile, allowPrivate = false) != null) {
            return true
        }
        val exactProtected = formIdx.exactProtectedDisplay(rawWord)
        if (exactProtected != null) {
            return exactProtected != rawWord && exactProtected.any { it.isUpperCase() }
        }
        val overlay = userOverlay
        val customDisplay = overlay.customLowerToDisplay[lower]
        if (customDisplay != null) {
            return customDisplay != rawWord && customDisplay.any { it.isUpperCase() }
        }
        if (overlay.ignoredLower.contains(lower)) {
            return false
        }
        if (lower in personalModel.learnedWords) {
            val learnedDisp = personalModel.displayForLearnedWord(lower)
            return learnedDisp != null && learnedDisp != rawWord && learnedDisp.any { it.isUpperCase() }
        }
        if (CURATED_AUTO_MAP.containsKey(lower)) return true
        if (AMBIGUOUS_CONTRACTIONS.containsKey(lower)) return true
        val geom = currentLayoutGeometry
        if (geom.hasMergedKeys && lower.length in 2..MAX_SPATIAL_LEN && lower.any { geom.isMergedChar(it) }) {
            return true
        }
        val entry = entryByLower[lower]
        if (entry != null) {
            if (entry.ambiguous) return !(entry.isProperNoun && entry.display == rawWord)
            if (!entry.isPersonName) return false
            return entry.display != rawWord
        }
        val contactDisp = overlay.contactLowerToDisplay[lower] ?: overlay.contactLettersToDisplay[lower]
        if (contactDisp != null) {
            return contactDisp != rawWord
        }
        if (isExtendedHunspellWord(lower)) return false
        return lower.length >= 2
    }

    /**
     * Boundary-only suggestion lookup for Space/punctuation auto-correct.
     * Skips prefix completions and real-word neighbors since neither can auto-commit.
     */
    fun suggestForBoundary(
        rawWord: String,
        previousWord: String? = null,
        tapPoints: List<SwipePoint?>? = null,
        profile: String = "standard",
        sessionReverted: Set<String> = emptySet(),
        recentContextWords: Set<String> = emptySet(),
        maxResults: Int = 4,
        leadingCapsAreAutomatic: Boolean = false,
        prefixClause: String? = null,
        suffixClause: String? = null,
        grammarScorer: ((prefix: String, suffix: String, candidates: List<String>) -> FloatArray?)? = null,
        autoShorthand: Boolean = true,
    ): List<TapSuggestion> = suggestInternal(
        rawWord = rawWord,
        previousWord = previousWord,
        tapPoints = tapPoints,
        profile = profile,
        sessionReverted = sessionReverted,
        recentContextWords = recentContextWords,
        maxResults = maxResults,
        leadingCapsAreAutomatic = leadingCapsAreAutomatic,
        includeCompletions = false,
        includeRealWordNeighbors = false,
        prefixClause = prefixClause,
        suffixClause = suffixClause,
        grammarScorer = grammarScorer,
        autoShorthand = autoShorthand,
    )

    fun suggest(
        rawWord: String,
        previousWord: String? = null,
        tapPoints: List<SwipePoint?>? = null,
        profile: String = "standard",
        sessionReverted: Set<String> = emptySet(),
        recentContextWords: Set<String> = emptySet(),
        maxResults: Int = 4,
        leadingCapsAreAutomatic: Boolean = false,
        prefixClause: String? = null,
        suffixClause: String? = null,
        grammarScorer: ((prefix: String, suffix: String, candidates: List<String>) -> FloatArray?)? = null,
    ): List<TapSuggestion> = suggestInternal(
        rawWord = rawWord,
        previousWord = previousWord,
        tapPoints = tapPoints,
        profile = profile,
        sessionReverted = sessionReverted,
        recentContextWords = recentContextWords,
        maxResults = maxResults,
        leadingCapsAreAutomatic = leadingCapsAreAutomatic,
        includeCompletions = true,
        includeRealWordNeighbors = true,
        prefixClause = prefixClause,
        suffixClause = suffixClause,
        grammarScorer = grammarScorer,
        autoShorthand = true,
    )

    private fun suggestInternal(
        rawWord: String,
        previousWord: String?,
        tapPoints: List<SwipePoint?>?,
        profile: String,
        sessionReverted: Set<String>,
        recentContextWords: Set<String>,
        maxResults: Int,
        leadingCapsAreAutomatic: Boolean,
        includeCompletions: Boolean,
        includeRealWordNeighbors: Boolean,
        prefixClause: String?,
        suffixClause: String?,
        grammarScorer: ((prefix: String, suffix: String, candidates: List<String>) -> FloatArray?)?,
        autoShorthand: Boolean,
    ): List<TapSuggestion> {
        if (rawWord.isEmpty() || maxResults <= 0) return emptyList()

        val lower = rawWord.replace('\u2019', '\'').lowercase(Locale.US)
        val letterCount = rawWord.count { it.isLetter() }
        if (letterCount == 0) return emptyList()

        val isAllCaps = letterCount >= 2 && rawWord.none { it.isLetter() && it.isLowerCase() }
        val formIdx = personalFormIndex
        // An explicit automatic shorthand expands before protection, which covers its own trigger.
        if (autoShorthand && !includeCompletions && !sessionReverted.contains(lower)) {
            formIdx.autoShorthandForExact(rawWord, profile, allowPrivate = false)?.let { sh ->
                return listOf(
                    TapSuggestion(
                        word = sh.expansion,
                        autoCommit = true,
                        kind = TapSuggestion.Kind.CORRECTION,
                    ),
                )
            }
        }
        val exactProtected = formIdx.exactProtectedDisplay(rawWord)
        if (exactProtected != null && !PersonalFormIndex.isPlainStandardToken(exactProtected)) {
            val shouldRestoreCase = !isAllCaps &&
                !sessionReverted.contains(lower) &&
                exactProtected != rawWord &&
                exactProtected.any { it.isUpperCase() }
            return listOf(
                TapSuggestion(
                    word = exactProtected,
                    autoCommit = shouldRestoreCase,
                    kind = TapSuggestion.Kind.LITERAL,
                ),
            )
        }
        val overlay = userOverlay
        val isCustomWord = overlay.customLowerToDisplay.containsKey(lower)
        if (!isCustomWord && lexiconFilter.isNoSuggest(lower)) return emptyList()
        val isIgnoredWord = overlay.ignoredLower.contains(lower)
        val model = personalModel
        val learned = lower in model.learnedWords && !isCustomWord && !isIgnoredWord &&
            lower !in overlay.contactLettersToDisplay
        val isUserWord = isCustomWord || isIgnoredWord || learned
        val extendedKnown = !isUserWord && !entryByLower.containsKey(lower) && isExtendedHunspellWord(lower)
        val knownEntry = entryByLower[lower] ?: if (extendedKnown) {
            LexEntry(lower, lower, EXTENDED_HUNSPELL_RANK, -1)
        } else {
            null
        }
        val contactDisplay = overlay.contactLowerToDisplay[lower] ?: overlay.contactLettersToDisplay[lower]
        val isExplicitProperLiteral = knownEntry != null && knownEntry.isProperNoun && knownEntry.display == rawWord
        val isAmbiguousLiteral = knownEntry?.ambiguous == true && !isExplicitProperLiteral
        val isStandardKnownEntry = knownEntry != null && !knownEntry.isPersonName && !isAmbiguousLiteral
        val isKnownPersonName = !isUserWord && (
            (knownEntry != null && knownEntry.isPersonName) ||
                (contactDisplay != null && !isStandardKnownEntry)
            )
        val isKnownWord = isUserWord || isStandardKnownEntry

        val prevNorm = previousWord?.replace('\u2019', '\'')?.lowercase(Locale.US)
        // A capital is deliberate only where auto-capitalization cannot have produced it.
        val isMidSentenceExplicitCap = prevNorm != null &&
            !leadingCapsAreAutomatic &&
            rawWord.isNotEmpty() &&
            rawWord[0].isUpperCase() &&
            !isAllCaps
        val prevId = prevNorm?.let { wordToId[it] ?: wordToId[it.replace("'", "")] } ?: -1
        val ctx = ScoreCtx(
            prevId = prevId,
            prevNorm = prevNorm,
            recentContextWords = recentContextWords,
            personal = model,
            cal = calibratedCenters,
        )
        // On merged keys the typed letters are one reading of the keys pressed, and 2c scores every
        // reading. A saved or learned spelling equal to them then earns no bonus for being typed.
        val rawIsOneReading = ctx.cal.geometry.hasMergedKeys && lower.length in 2..MAX_SPATIAL_LEN &&
            lower.all { it in 'a'..'z' } && lower.any { ctx.cal.geometry.isMergedChar(it) }

        val cands = LinkedHashMap<String, ScoredCand>(24)
        // The casing the user's accepts show for the word this typo is learned to mean (2b). It writes
        // that word whichever path offers it, found by the word it spells.
        val learnedSpelling = if (!isKnownWord && !isUserWord) {
            model.verifiedCorrection(lower)?.let { learned -> learned.display?.let { wordIdentity(learned.target) to it } }
        } else {
            null
        }
        fun pushWithFlags(
            display: String,
            kind: TapSuggestion.Kind,
            score: Float,
            autoEligible: Boolean,
            isCurated: Boolean,
            isMergedExact: Boolean,
            forcePersonName: Boolean = false,
            learnedCasing: Boolean = false,
            wordKey: String? = null,
        ) {
            // Another word than the typed letters is written with the casing the user's accepts show
            // for it, else as the user saved it, whichever path offers it. The typed letters' own
            // display is the exact-word paths' (literal, saved and learned case restore), so neither
            // moves a candidate onto them. Both are found by the word a display spells ([wordKey], or
            // the lexicon entry's own key, which has no apostrophe for a name like `O'Brien`); the
            // saved spelling also by the display offered.
            val offeredNorm = display.replace('\u2019', '\'').lowercase(Locale.US)
            val identity = wordIdentity(wordKey ?: offeredNorm)
            val learnedHere = learnedCasing ||
                (offeredNorm != lower && learnedSpelling != null && identity == learnedSpelling.first)
            val saved = if (learnedHere || offeredNorm == lower) {
                null
            } else {
                savedSpelling(offeredNorm, identity, overlay)
                    ?.takeIf { it.replace('\u2019', '\'').lowercase(Locale.US) != lower }
            }
            val shown = when {
                learnedCasing -> display
                learnedHere -> styleCandidate(rawWord, learnedSpelling!!.second)
                saved != null -> styleCandidate(rawWord, saved)
                else -> display
            }
            val casing = when {
                learnedHere -> CasingSource.LEARNED
                saved != null -> CasingSource.SAVED
                else -> CasingSource.SCORED
            }
            val norm = shown.replace('\u2019', '\'').lowercase(Locale.US)
            val lex = entryByLower[norm]
            // A word the user saved is theirs, not a stranger's name, under either key.
            val isName = !overlay.customLowerToDisplay.containsKey(norm) &&
                !overlay.customLowerToDisplay.containsKey(identity) && (
                forcePersonName ||
                    lex?.isPersonName == true ||
                    (lex == null && (overlay.contactLowerToDisplay.containsKey(norm) ||
                        overlay.contactLettersToDisplay.containsKey(norm)))
                )
            val isProper = isName ||
                lex?.isProperNoun == true ||
                (isMidSentenceExplicitCap && lex?.isAlsoCommonName == true)
            val existing = cands[norm]
            if (existing == null) {
                cands[norm] = ScoredCand(shown, norm, kind, score, autoEligible, isCurated, isMergedExact, isName, isProper, casing)
            } else {
                val preserveCorrectionKind =
                    kind == TapSuggestion.Kind.COMPLETION && existing.kind != TapSuggestion.Kind.COMPLETION
                if (score < existing.score) {
                    existing.score = score
                    if (casing >= existing.casing) existing.display = shown
                    if (!preserveCorrectionKind) {
                        existing.kind = kind
                    }
                }
                // Learned and saved casing are chosen apart from which source scored the word best.
                if (casing > existing.casing) {
                    existing.display = shown
                    existing.casing = casing
                }
                existing.autoEligible = existing.autoEligible || autoEligible
                existing.isCurated = existing.isCurated || isCurated
                existing.isMergedExact = existing.isMergedExact || isMergedExact
                existing.isPersonName = (existing.isPersonName && isName) || (forcePersonName && isMidSentenceExplicitCap)
                existing.isProperNoun = existing.isProperNoun || isProper
            }
        }

        fun push(
            display: String,
            kind: TapSuggestion.Kind,
            score: Float,
            autoEligible: Boolean,
            isCurated: Boolean = false,
        ) = pushWithFlags(display, kind, score, autoEligible, isCurated, isMergedExact = false)

        fun pushContact(
            display: String,
            kind: TapSuggestion.Kind,
            score: Float,
            autoEligible: Boolean,
        ) = pushWithFlags(
            display = display,
            kind = kind,
            score = score,
            autoEligible = autoEligible,
            isCurated = false,
            isMergedExact = false,
            forcePersonName = true,
        )

        fun pushMerged(
            display: String,
            kind: TapSuggestion.Kind,
            score: Float,
            autoEligible: Boolean,
            forcePersonName: Boolean = false,
        ) = pushWithFlags(
            display = display,
            kind = kind,
            score = score,
            autoEligible = autoEligible,
            isCurated = false,
            isMergedExact = true,
            forcePersonName = forcePersonName,
        )

        // 1. Standalone lowercase "i" and boundary standalone "s" -> "a" (Issue 10)
        if (lower == "i") {
            if (rawWord == "I") return emptyList()
            val canAuto = profile != "casual" && !sessionReverted.contains("i")
            return listOf(TapSuggestion(word = "I", autoCommit = canAuto, kind = TapSuggestion.Kind.CORRECTION))
        }
        if (rawWord == "s" && !includeCompletions && !isUserWord) {
            val canAuto = !sessionReverted.contains("s")
            return listOf(TapSuggestion(word = "a", autoCommit = canAuto, kind = TapSuggestion.Kind.CORRECTION))
        }
        // Standalone "u" never stays bare "u": resolves to "I" (adjacent key slip) or "you", using
        // grammar/context to order them while always keeping the other right beside it.
        if (lower == "u" && !isUserWord) {
            val canAuto = !sessionReverted.contains("u")
            val youDisp = if (rawWord == "U" && prevNorm == null) "You" else "you"
            var preferYou = prevNorm != null && prevNorm in PREV_YOU_OBJECT_CUES
            if (grammarScorer != null && !prefixClause.isNullOrBlank()) {
                val scores = grammarScorer(prefixClause, suffixClause.orEmpty(), listOf("I", youDisp))
                if (scores != null && scores.size == 2 && abs(scores[0] - scores[1]) >= 0.5f) {
                    preferYou = scores[1] < scores[0]
                }
            }
            val first = if (preferYou) youDisp else "I"
            val second = if (preferYou) "I" else youDisp
            return listOf(
                TapSuggestion(word = first, autoCommit = canAuto, kind = TapSuggestion.Kind.CORRECTION),
                TapSuggestion(word = second, autoCommit = false, kind = TapSuggestion.Kind.CORRECTION),
            ).take(maxResults)
        }

        // 2. Curated contractions and classic finger slips
        val curated = CURATED_AUTO_MAP[lower]
        if (curated != null && !isUserWord) {
            val styled = styleCandidate(rawWord, curated)
            val targetLow = curated.lowercase(Locale.US)
            val targetEntry = entryByLower[targetLow]
            val rank = targetEntry?.rank ?: 250
            val wid = targetEntry?.wordId ?: -1
            val kind = when {
                styled.indexOf('\'') >= 0 || styled.indexOf('\u2019') >= 0 -> TapSuggestion.Kind.CONTRACTION
                styled.indexOf(' ') >= 0 -> TapSuggestion.Kind.SPLIT
                else -> TapSuggestion.Kind.CORRECTION
            }
            push(styled, kind, lmBits(rank, wid, targetLow, ctx) - 4.5f, autoEligible = true, isCurated = true)
            if (isKnownWord && (lower == "cant" || lower == "wont")) {
                push(rawWord, TapSuggestion.Kind.LITERAL, lmBits(knownEntry!!.rank, knownEntry.wordId, lower, ctx) + 0.5f, autoEligible = false)
            }
        }

        // 2b. Personal verified typo-pair prior learned from the user's own accepted corrections (never reverted).
        if (!isKnownWord && !isUserWord) {
            ctx.personal.verifiedCorrection(lower)?.let { learned ->
                val targetLow = learned.target
                val count = learned.count
                val targetEntry = entryByLower[targetLow]
                val rank = targetEntry?.rank ?: 1_500
                val wid = targetEntry?.wordId ?: -1
                // Without casing from the accepts, a saved spelling writes it (pushWithFlags), else an
                // unambiguous lexicon entry.
                val display = learned.display ?: targetEntry?.takeIf { !it.ambiguous }?.display ?: targetLow
                val styled = styleCandidate(rawWord, display)
                val repeatBonus = (ln(1.0 + count.toDouble()).toFloat() * 0.65f).coerceAtMost(1.8f)
                pushWithFlags(
                    styled,
                    TapSuggestion.Kind.CORRECTION,
                    lmBits(rank, wid, targetLow, ctx) + 1.4f - repeatBonus,
                    autoEligible = count >= 2,
                    isCurated = false,
                    isMergedExact = false,
                    learnedCasing = learned.display != null,
                    wordKey = targetLow,
                )
            }
        }

        // 2c. Merged-key & k-way superkey zero-cost exact disambiguation (q·w, w·e, a·q, i·j, o·k, y·u, z·x, y·u·h, j·q·x·z)
        if (rawIsOneReading) {
            addMergedKeyExactCandidates(
                rawWord = rawWord,
                lower = lower,
                ctx = ctx,
                overlay = overlay,
                isUserWord = isUserWord,
                isMidSentenceExplicitCap = isMidSentenceExplicitCap,
                pushMerged = ::pushMerged,
            )
        }

        // 3. Valid words with high-frequency apostrophe contractions ("its"/"it's", "ill"/"I'll", "id"/"I'd", ...)
        // Prioritized by grammar/context first, then frequency (no artificial bias against apostrophes),
        // and auto-commit-eligible when grammar or frequency clearly favors the contraction.
        val ambiguousSpec = AMBIGUOUS_CONTRACTIONS[lower]
        if (ambiguousSpec != null && !isUserWord && knownEntry != null) {
            val contrStyled = styleCandidate(rawWord, ambiguousSpec.display)
            val contrLow = ambiguousSpec.display.lowercase(Locale.US)
            val (litAdj, contrAdj) = ambiguousContractionContextDelta(lower, prevNorm)
            val litScore = lmBits(knownEntry.rank, knownEntry.wordId, lower, ctx) + litAdj - 2.0f
            val contrScore = lmBits(
                ambiguousSpec.rank,
                wordToId[contrLow] ?: wordToId[ambiguousSpec.letters] ?: -1,
                contrLow,
                ctx,
            ) + contrAdj - 2.0f
            push(rawWord, TapSuggestion.Kind.LITERAL, litScore, autoEligible = false)
            push(contrStyled, TapSuggestion.Kind.CONTRACTION, contrScore, autoEligible = true)
        }

        val hasTapPoints = tapPoints != null &&
            tapPoints.size == rawWord.length &&
            tapPoints.all { it != null }
        val isAsciiLetters = lower.all { it in 'a'..'z' }
        val tapDistSq = if (hasTapPoints && isAsciiLetters && lower.length in 2..MAX_SPATIAL_LEN) {
            buildTapDistSqTable(tapPoints, lower.length, ctx.cal)
        } else {
            null
        }

        // A rare literal can be correct and still deserve the usual visual repair choices.
        val keepLiteral = curated == null && knownEntry?.exactOnly == true && !isAmbiguousLiteral && !isUserWord
        val suggestRepairs = !isKnownWord || (includeRealWordNeighbors && keepLiteral)
        // 4. Spatial touch-coordinate, unrestricted OSA<=2 typos, and real-word neighbor surfacing
        if (isAsciiLetters && lower.length in 2..MAX_SPATIAL_LEN) {
            if (hasTapPoints && tapDistSq != null) {
                scoreSpatialNeighbors(
                    rawWord = rawWord,
                    lower = lower,
                    tapPoints = tapPoints,
                    tapDistSq = tapDistSq,
                    ctx = ctx,
                    isUserWord = isUserWord,
                    push = ::push,
                )
                if (suggestRepairs) {
                    addUnrestrictedOsaCandidates(
                        rawWord = rawWord,
                        lower = lower,
                        ctx = ctx,
                        tapDistSq = tapDistSq,
                        skipSameLenSub = true,
                        push = ::push,
                    )
                } else if (includeRealWordNeighbors && knownEntry != null && !isUserWord && curated == null && ambiguousSpec == null) {
                    if (extendedKnown) {
                        var extSpatial = 0f
                        for (i in 0 until lower.length) {
                            extSpatial += 2.6f * tapDistSq[i * 26 + (lower[i] - 'a')]
                        }
                        push(
                            rawWord,
                            TapSuggestion.Kind.LITERAL,
                            extSpatial + lmBits(knownEntry.rank, -1, lower, ctx) - 1.2f,
                            autoEligible = false,
                        )
                    }
                    val litFloor = (cands[lower]?.score ?: lmBits(knownEntry.rank, knownEntry.wordId, lower, ctx)) + 0.35f
                    addRealWordNeighbors(
                        rawWord = rawWord,
                        lower = lower,
                        knownEntry = knownEntry,
                        ctx = ctx,
                        allowSameLength = false,
                        litFloorScore = litFloor,
                        push = ::push,
                    )
                }
            } else if (suggestRepairs) {
                addUnrestrictedOsaCandidates(
                    rawWord = rawWord,
                    lower = lower,
                    ctx = ctx,
                    tapDistSq = null,
                    skipSameLenSub = false,
                    push = ::push,
                )
            } else if (includeRealWordNeighbors && knownEntry != null && !isUserWord && curated == null && ambiguousSpec == null) {
                val litScore = lmBits(knownEntry.rank, knownEntry.wordId, lower, ctx) -
                    if (knownEntry.rank <= REAL_WORD_COMMON_RANK) 2.2f else 1.6f
                push(styleCandidate(rawWord, knownEntry.display), TapSuggestion.Kind.LITERAL, litScore, autoEligible = false)
                addRealWordNeighbors(
                    rawWord = rawWord,
                    lower = lower,
                    knownEntry = knownEntry,
                    ctx = ctx,
                    allowSameLength = true,
                    litFloorScore = litScore + 0.35f,
                    push = ::push,
                )
            }
        }

        // 4b. Correlated hand-drift & 3+ neighbor slips (Issue 09: "ragibfs" -> "ratings", "rhabj" -> "thank")
        if (!isKnownWord && isAsciiLetters && lower.length in 4..14) {
            addCorrelatedDriftCandidates(
                rawWord = rawWord,
                lower = lower,
                tapPoints = if (hasTapPoints) tapPoints else null,
                ctx = ctx,
                push = ::push,
            )
        }

        // 5. Missing apostrophes, stripped contractions, possessives, and custom dictionary / contact recovery
        if (isAsciiLetters && lower.length in 2..MAX_SPATIAL_LEN) {
            if (!isKnownWord) {
                addMissingApostropheAndCustomCandidates(
                    rawWord = rawWord,
                    lower = lower,
                    tapDistSq = tapDistSq,
                    hasTapPoints = hasTapPoints,
                    ctx = ctx,
                    overlay = overlay,
                    isMidSentenceExplicitCap = isMidSentenceExplicitCap,
                    push = ::push,
                    pushContact = ::pushContact,
                )
            } else if (!isUserWord) {
                addKnownWordApostropheCompanions(
                    rawWord = rawWord,
                    lower = lower,
                    tapDistSq = tapDistSq,
                    hasTapPoints = hasTapPoints,
                    ctx = ctx,
                    overlay = overlay,
                    includeRealWordNeighbors = includeRealWordNeighbors,
                    push = ::push,
                )
            }
        }

        // 6. Missing spacebar, compound typo+spacebar splits (Issue 01), and multi-word chains (Issue 04)
        if (!isKnownWord && isAsciiLetters && lower.length in 4..20) {
            addSpaceSplits(rawWord, lower, tapPoints, tapDistSq, hasTapPoints, ctx, ::push)
            if (lower.length >= 6) {
                addMultiWordChainSplits(
                    rawWord = rawWord,
                    lower = lower,
                    tapPoints = if (hasTapPoints) tapPoints else null,
                    ctx = ctx,
                    includeCompletions = includeCompletions,
                    push = ::push,
                )
            }
        }

        // 7. Prefix completions (1-letter completions, document-context cache boost, and keyboard-fuzzy prefix fallback)
        if (includeCompletions && isAsciiLetters && lower.length in 1..20) {
            if (lower.length == 1 && knownEntry != null) {
                push(rawWord, TapSuggestion.Kind.LITERAL, -1.0f, autoEligible = false)
            }
            addPrefixCompletions(
                rawWord = rawWord,
                lower = lower,
                tapPoints = if (hasTapPoints) tapPoints else null,
                ctx = ctx,
                isKnownWord = isKnownWord,
                overlay = overlay,
                recentContextWords = recentContextWords,
                isMidSentenceExplicitCap = isMidSentenceExplicitCap,
                push = ::push,
                pushContact = ::pushContact,
            )
        }

        if (keepLiteral) {
            val display = styleCandidate(rawWord, knownEntry.display)
            push(display, TapSuggestion.Kind.LITERAL, lmBits(knownEntry.rank, knownEntry.wordId, lower, ctx), false)
        }

        val learnedDisp = if (learned) model.displayForLearnedWord(lower) else null
        val needsLearnedCaseRestore = learnedDisp != null &&
            learnedDisp != rawWord &&
            learnedDisp.any { it.isUpperCase() } &&
            !isAllCaps
        if (learned && !rawIsOneReading) {
            val disp = learnedDisp?.let { styleCandidate(rawWord, it) } ?: rawWord
            push(
                disp,
                if (needsLearnedCaseRestore) TapSuggestion.Kind.CORRECTION else TapSuggestion.Kind.LITERAL,
                if (needsLearnedCaseRestore) lmBits(EXTENDED_HUNSPELL_RANK, -1, lower, ctx) - 2.0f else 0f,
                autoEligible = needsLearnedCaseRestore,
            )
        }

        // Keep user's custom word visible and auto-restore canonical proper/CamelCase (e.g. `spacex` -> `SpaceX`).
        val customMatch = overlay.customLowerToDisplay[lower]
        val needsCustomCaseRestore = customMatch != null &&
            customMatch != rawWord &&
            customMatch.any { it.isUpperCase() } &&
            !isAllCaps
        if (customMatch != null && !rawIsOneReading) {
            val styledCustom = styleCandidate(rawWord, customMatch)
            push(
                styledCustom,
                if (needsCustomCaseRestore) TapSuggestion.Kind.CORRECTION else TapSuggestion.Kind.LITERAL,
                lmBits(CUSTOM_WORD_RANK, -1, lower, ctx) - 4.5f,
                autoEligible = needsCustomCaseRestore,
            )
        }

        // Exact literal person name (bundled Census/SSA or synced Contact, e.g. "sarah" -> "Sarah",
        // "obrien" -> "O'Brien"): always include in candidates so it is available for visual picking,
        // fallback when nothing else matches, or immediate promotion on mid-sentence explicit Shift.
        if (isKnownPersonName) {
            val personDisp = contactDisplay ?: knownEntry!!.display
            val personRank = if (contactDisplay != null) CONTACT_NAME_RANK else knownEntry!!.rank
            val personWordId = knownEntry?.wordId ?: -1
            val personLower = knownEntry?.lower ?: lower
            val styledName = styleCandidate(rawWord, personDisp)
            pushContact(
                styledName,
                if (styledName == rawWord) TapSuggestion.Kind.LITERAL else TapSuggestion.Kind.CORRECTION,
                lmBits(personRank, personWordId, personLower, ctx) - 1.0f,
                autoEligible = styledName != rawWord,
            )
        }

        val manualLiteral = isAmbiguousLiteral && !isUserWord && lower !in cands
        if (manualLiteral) {
            val score = lmBits(knownEntry.rank, knownEntry.wordId, lower, ctx)
            push(styleCandidate(rawWord, knownEntry.display), TapSuggestion.Kind.LITERAL, score, false)
        }

        // Ensure any candidate matching an ambiguous contraction key (via spatial slip like "ita"->"its",
        // "ull"->"ill", "leys"->"lets", or merged-key reading like "eere"->"were") ALSO surfaces its
        // apostrophe contraction partner with fair context + frequency scoring.
        if (!isUserWord && cands.isNotEmpty()) {
            val ambKeysPresent = cands.values
                .filter { it.kind != TapSuggestion.Kind.COMPLETION && it.normLower in AMBIGUOUS_CONTRACTIONS }
                .toList()
            for (litCand in ambKeysPresent) {
                if (litCand.normLower == lower && ambiguousSpec != null && !litCand.isMergedExact) continue
                val spec = AMBIGUOUS_CONTRACTIONS[litCand.normLower] ?: continue
                val litEntry = entryByLower[litCand.normLower] ?: continue
                val contrLow = spec.display.lowercase(Locale.US)
                val (litAdj, contrAdj) = ambiguousContractionContextDelta(litCand.normLower, prevNorm)
                val litBaseLm = lmBits(litEntry.rank, litEntry.wordId, litCand.normLower, ctx)
                val contrBaseLm = lmBits(spec.rank, wordToId[contrLow] ?: wordToId[spec.letters] ?: -1, contrLow, ctx)
                val alreadyHasLitAdj = litCand.normLower == lower && ambiguousSpec != null
                val channelOverhead = litCand.score - litBaseLm - (if (alreadyHasLitAdj) litAdj else 0f)
                if (!alreadyHasLitAdj) {
                    litCand.score += litAdj
                }
                val contrScore = channelOverhead + contrBaseLm + contrAdj
                val contrStyled = styleCandidate(rawWord, spec.display)
                pushWithFlags(
                    display = contrStyled,
                    kind = TapSuggestion.Kind.CONTRACTION,
                    score = contrScore,
                    autoEligible = true,
                    isCurated = false,
                    isMergedExact = litCand.isMergedExact,
                )
            }
        }
        if (cands.isEmpty()) return emptyList()

        // Person names (bundled Census/SSA + synced Android Contacts) obey strict non-collision rules:
        // - Lowercase or sentence-start auto-cap: regular English words ALWAYS beat colliding names
        //   ("began" > "Brian", "like" > "Mike"), with exact names kept as trailing visual picks;
        //   exact merged-key or unique-prefix names still surface when no regular English word fits.
        // - Deliberate mid-sentence Shift (`isMidSentenceExplicitCap`): exact/merged-key person names
        //   (and capitalized proper nouns) take slot 0 ahead of lowercase-only regular words
        //   ("with Deian" -> "Brian", "tell Lioe" -> "Mike").
        val hasAnyName = cands.values.any { it.isPersonName || (isMidSentenceExplicitCap && it.isProperNoun) }
        val hasExactMergedNonName = cands.values.any { !it.isPersonName && it.isMergedExact }
        val hasNonNamePrefixOrExact = cands.values.any {
            !it.isPersonName && (
                it.kind == TapSuggestion.Kind.COMPLETION ||
                    it.kind == TapSuggestion.Kind.LITERAL ||
                    it.isMergedExact ||
                    it.isCurated
                )
        }
        val hasSingleWordNonName = cands.values.any { cand ->
            !cand.isPersonName &&
                cand.kind != TapSuggestion.Kind.SPLIT &&
                (
                    cand.isMergedExact ||
                        cand.normLower == lower ||
                        (entryByLower[cand.normLower]?.rank ?: Int.MAX_VALUE) < EXTENDED_HUNSPELL_RANK
                    )
        }
        val hasAnyNonName = cands.values.any { !it.isPersonName }
        fun isExactNameMatch(cand: ScoredCand): Boolean =
            cand.isPersonName && (
                cand.isMergedExact ||
                    cand.normLower == lower ||
                    cand.normLower.replace("'", "") == lower
                )
        fun isExactProperOrNameMatch(cand: ScoredCand): Boolean =
            (cand.isPersonName || cand.isProperNoun) && (
                cand.isMergedExact ||
                    cand.normLower == lower ||
                    cand.normLower.replace("'", "") == lower
                )
        fun isUniquePrefixNameMatch(cand: ScoredCand): Boolean =
            cand.isPersonName &&
                !hasNonNamePrefixOrExact &&
                lower.length >= 4 &&
                (cand.normLower.startsWith(lower) || cand.kind == TapSuggestion.Kind.COMPLETION)
        val hasExactMergedName = cands.values.any { it.isPersonName && it.isMergedExact }
        val hasExactProperOrName = isMidSentenceExplicitCap && cands.values.any { isExactProperOrNameMatch(it) }

        val filtered = if (!hasAnyName) {
            cands.values.toList()
        } else {
            cands.values.filter { cand ->
                when {
                    !cand.isPersonName -> true
                    isExactNameMatch(cand) -> true
                    isMidSentenceExplicitCap -> true
                    isUniquePrefixNameMatch(cand) -> true
                    !hasAnyNonName -> true
                    else -> false
                }
            }
        }
        if (filtered.isEmpty()) return emptyList()

        fun candidateTier(cand: ScoredCand): Int = when {
            keepLiteral && !ctx.cal.geometry.hasMergedKeys && cand.normLower == lower -> -1
            manualLiteral && cand.normLower == lower -> Int.MAX_VALUE
            !hasAnyName -> 0
            isMidSentenceExplicitCap && hasExactProperOrName -> when {
                isExactProperOrNameMatch(cand) -> 0
                !cand.isPersonName && cand.isMergedExact -> 1
                cand.isPersonName -> 2
                else -> 3
            }
            isMidSentenceExplicitCap -> when {
                !cand.isPersonName && (cand.isMergedExact || cand.normLower == lower) -> 0
                else -> 1
            }
            hasExactMergedNonName && hasExactMergedName -> when {
                !cand.isPersonName && cand.isMergedExact -> 0
                cand.isPersonName && cand.isMergedExact -> 1
                !cand.isPersonName -> 2
                else -> 3
            }
            hasExactMergedName -> when {
                cand.isPersonName && cand.isMergedExact -> 0
                !cand.isPersonName -> 1
                else -> 2
            }
            !hasSingleWordNonName -> when {
                isUniquePrefixNameMatch(cand) || isExactNameMatch(cand) -> 0
                !cand.isPersonName -> 1
                else -> 2
            }
            else -> if (!cand.isPersonName) 0 else 1
        }

        // Apply learned Bayesian pairwise collision preferences (`B` chosen over `A`) symmetrically
        // across competing exact/merged candidates before final ranking.
        if (ctx.personal.hasCollisionPreferences && filtered.size >= 2) {
            val competitors = filtered.filter { it.isMergedExact || it.normLower == lower }
            if (competitors.size >= 2) {
                val deltas = FloatArray(competitors.size)
                for (i in competitors.indices) {
                    var sum = 0f
                    val u = competitors[i].normLower
                    for (j in competitors.indices) {
                        if (i == j) continue
                        sum += ctx.personal.signedPairwisePreferenceBits(u, competitors[j].normLower)
                    }
                    deltas[i] = sum.coerceIn(-3.2f, 3.2f)
                }
                for (i in competitors.indices) {
                    if (deltas[i] != 0f) {
                        competitors[i].score -= deltas[i]
                    }
                }
            }
        }

        var sorted = filtered.sortedWith(
            compareBy<ScoredCand>(
                { candidateTier(it) },
                { it.score },
                { it.normLower },
            ),
        )

        // Fast Harper sentence-context grammar tie-breaker: scores close same-tier non-completion
        // competitors across merged-key collisions, ambiguous contractions, and real-word/slip rivals.
        if (grammarScorer != null && sorted.size >= 2) {
            val nonComp = sorted.filter { it.kind != TapSuggestion.Kind.COMPLETION }
            if (nonComp.size >= 2) {
                val topTier0 = candidateTier(nonComp[0])
                val second0 = nonComp[1]
                val hasContractionPair = nonComp.take(4).any {
                    it.kind == TapSuggestion.Kind.CONTRACTION || it.normLower in AMBIGUOUS_CONTRACTIONS
                }
                val hasClauseContext = !prefixClause.isNullOrBlank() || !suffixClause.isNullOrBlank()
                val grammarEligible = hasContractionPair ||
                    (hasClauseContext && (ctx.cal.geometry.hasMergedKeys || nonComp[0].isMergedExact || second0.isMergedExact || !isKnownWord))
                if (
                    grammarEligible &&
                    candidateTier(second0) == topTier0 &&
                    (second0.score - nonComp[0].score) <= GRAMMAR_TIE_MARGIN_BITS
                ) {
                    val close = nonComp.take(4).filter {
                        candidateTier(it) == topTier0 && (it.score - nonComp[0].score) <= (GRAMMAR_TIE_MARGIN_BITS + 0.6f)
                    }
                    if (close.size >= 2) {
                        // The scorer is its own failure boundary: null means no grammar evidence.
                        val penalties = grammarScorer(prefixClause ?: "", suffixClause.orEmpty(), close.map { it.display })
                        if (penalties != null && penalties.size == close.size) {
                            for (i in close.indices) {
                                val adjustment = penalties[i].coerceIn(-2.8f, 4.2f)
                                close[i].score += adjustment
                                close[i].grammarAdjustment += adjustment
                            }
                            sorted = filtered.sortedWith(
                                compareBy<ScoredCand>(
                                    { candidateTier(it) },
                                    { it.score },
                                    { it.normLower },
                                ),
                            )
                        }
                    }
                }
            }
        }

        val top = sorted[0]
        val second = sorted.getOrNull(1)
        val topTier = candidateTier(top)
        val secondTier = second?.let { candidateTier(it) } ?: Int.MAX_VALUE
        val secondScore = second?.score ?: Float.POSITIVE_INFINITY
        val secondBlocksMargin = second != null &&
            second.kind != TapSuggestion.Kind.COMPLETION &&
            secondTier == topTier &&
            (!second.isPersonName || top.isPersonName)
        val topEntryRank = entryByLower[top.normLower]?.rank ?: Int.MAX_VALUE
        val isCaseRestoreTop = (needsCustomCaseRestore || needsLearnedCaseRestore) &&
            top.normLower == lower &&
            top.display != rawWord
        // A saved spelling among the readings of merged keys protects itself, not the keys: another
        // reading that wins is written.
        val isOtherReading = top.isMergedExact && top.normLower != lower
        val canAutoCommitBase = !isAllCaps &&
            (!isUserWord || isCaseRestoreTop || isOtherReading) &&
            !sessionReverted.contains(lower)
        val topAuto = if (!canAutoCommitBase || !top.autoEligible) {
            false
        } else if (isCaseRestoreTop) {
            true
        } else if (top.isPersonName) {
            // Auto-commit an exact/merged-key person name when the user deliberately capitalized
            // mid-sentence OR when no real regular English word matched.
            val allowedByContext = isMidSentenceExplicitCap ||
                (!hasExactMergedNonName && (top.isMergedExact || !hasSingleWordNonName))
            // The tiers rank a name above ordinary words; without a deliberate capital, an ordinary
            // word scored within the margin of the name, in any tier, leaves the choice to the user.
            // Grammar scores only close candidates of the top tier, so it takes no part here.
            val topBeforeGrammar = top.score - top.grammarAdjustment
            val ordinaryClose = !isMidSentenceExplicitCap && sorted.any {
                !it.isPersonName && it.kind != TapSuggestion.Kind.COMPLETION &&
                    it.score - it.grammarAdjustment - topBeforeGrammar < 0.45f
            }
            allowedByContext &&
                !ordinaryClose &&
                isExactNameMatch(top) &&
                !top.display.equals(rawWord, ignoreCase = false) &&
                (!secondBlocksMargin || (secondScore - top.score) >= 0.45f)
        } else if (top.isCurated) {
            !top.normLower.equals(lower, ignoreCase = false)
        } else if (top.isMergedExact) {
            // Exact physical keystroke match on merged/superkey boards: auto-commit only when a
            // different word clearly wins under LM + sentence context (e.g., "mu" -> "my",
            // "wuick" -> "quick", "juestion" -> "question"), never flipping a coin on tied candidates.
            !top.normLower.equals(lower, ignoreCase = false) && (
                !secondBlocksMargin ||
                    (secondScore - top.score) >= 0.45f
                )
        } else if (
            top.kind == TapSuggestion.Kind.CONTRACTION &&
            top.normLower.replace("'", "") == lower
        ) {
            // Ambiguous exact-letter contractions ("its"->"it's", "ill"->"I'll", "id"->"I'd",
            // "lets"->"let's", "were"->"we're", "well"->"we'll"): auto-commit when grammar/frequency
            // clearly favors the apostrophe form; literal stays one tap away.
            !top.normLower.equals(lower, ignoreCase = false) && (
                !secondBlocksMargin ||
                    (secondScore - top.score) >= 0.45f
                )
        } else if (!isKnownWord && lower.length == 2) {
            // Allow 2-letter unknown typos (e.g. "ir"->"it", "ia"->"is", "ti"->"to", "ar"->"are") to auto-commit
            // only onto top-250 everyday single words with a clear lead over #2.
            val reqMargin = if (topEntryRank <= 80) 0.70f else 1.15f
            (top.kind == TapSuggestion.Kind.CORRECTION || top.kind == TapSuggestion.Kind.CONTRACTION) &&
                topEntryRank <= 250 &&
                (!secondBlocksMargin || (secondScore - top.score) >= reqMargin)
        } else {
            val singleWordLongCommon = (top.kind == TapSuggestion.Kind.CORRECTION || top.kind == TapSuggestion.Kind.CONTRACTION) &&
                lower.length >= 6 &&
                topEntryRank <= 3_500
            val reqMargin = if (singleWordLongCommon) 0.85f else 1.15f
            val blockedByExactTypedName = isKnownPersonName &&
                !ctx.cal.geometry.hasMergedKeys &&
                topEntryRank > 500
            !isKnownWord &&
                !blockedByExactTypedName &&
                lower.length >= 3 &&
                (top.kind == TapSuggestion.Kind.CORRECTION ||
                    top.kind == TapSuggestion.Kind.SPLIT ||
                    top.kind == TapSuggestion.Kind.CONTRACTION) &&
                (!secondBlocksMargin || (secondScore - top.score) >= reqMargin)
        }

        val out = ArrayList<TapSuggestion>(minOf(maxResults, sorted.size))
        for (i in sorted.indices) {
            if (out.size >= maxResults) break
            val item = sorted[i]
            out.add(
                TapSuggestion(
                    word = item.display,
                    autoCommit = (i == 0) && topAuto,
                    kind = item.kind,
                    isMergedExact = item.isMergedExact,
                ),
            )
        }
        // Always keep the apostrophe contraction partner visible at least as a suggestion when an
        // ambiguous literal ("its", "ill", "id", "were", "well", "lets", ...) is active or wins slot 0.
        if (maxResults >= 2) {
            val partnerSpec = AMBIGUOUS_CONTRACTIONS[top.normLower] ?: AMBIGUOUS_CONTRACTIONS[lower]
            if (partnerSpec != null) {
                val partnerLow = partnerSpec.display.lowercase(Locale.US)
                if (out.none { it.word.replace('\u2019', '\'').lowercase(Locale.US) == partnerLow }) {
                    val partnerCand = cands[partnerLow]
                    if (partnerCand != null) {
                        val sug = TapSuggestion(
                            word = partnerCand.display,
                            autoCommit = false,
                            kind = TapSuggestion.Kind.CONTRACTION,
                            isMergedExact = partnerCand.isMergedExact,
                        )
                        if (out.size < maxResults) {
                            out.add(sug)
                        } else {
                            out[maxResults - 1] = sug
                        }
                    }
                }
            }
        }
        // Ambiguity keeps recovery in slot zero while the exact spelling remains selectable.
        if (manualLiteral && maxResults > 1 && sorted.size > maxResults) {
            out[maxResults - 1] = TapSuggestion(cands.getValue(lower).display, false, TapSuggestion.Kind.LITERAL)
            return out
        }
        // If an exact/merged-key or unique-prefix person name was pushed past maxResults by
        // trailing non-name alternatives, keep the top matching name reachable in the last
        // non-auto-commit visual slot (never displacing slot 0) so the user can pick it visually.
        if (maxResults >= 3 && sorted.size > maxResults && out.none { s -> sorted.any { it.isPersonName && it.display == s.word } }) {
            val topVisualName = sorted.drop(maxResults).firstOrNull { cand ->
                isExactNameMatch(cand) || isUniquePrefixNameMatch(cand)
            }
            if (topVisualName != null) {
                out[maxResults - 1] = TapSuggestion(
                    word = topVisualName.display,
                    autoCommit = false,
                    kind = topVisualName.kind,
                )
            }
        }
        if (includeCompletions && !formIdx.isEmpty && lower.length >= 2) {
            val geom = ctx.cal.geometry
            val matchingPunct = ArrayList<String>(2)
            for (form in formIdx.punctuatedProtectedForms()) {
                val skel = PersonalFormIndex.styleNorm(form).filter { it in 'a'..'z' }
                if (skel.length == lower.length &&
                    (skel == lower || (geom.hasMergedKeys && matchesMergedWord(skel, lower, geom)))
                ) {
                    if (out.none { it.word.equals(form, ignoreCase = true) }) {
                        matchingPunct.add(form)
                    }
                }
            }
            for (form in matchingPunct.take(2)) {
                val sug = TapSuggestion(word = form, autoCommit = false, kind = TapSuggestion.Kind.CORRECTION)
                if (out.size < maxResults) {
                    out.add(sug)
                } else if (maxResults >= 2) {
                    out[maxResults - 1] = sug
                }
            }
        }
        return out
    }

    /**
     * Unlimited zero-edit exact disambiguation across 2-way, 3-way, and 4-way merged/superkeys.
     * Indexes directly into [byFirstTwoLetters] (`|group(c0)| × |group(c1)|` small buckets), so even
     * 12-letter words hitting 8+ merged keys resolve in <0.02ms with zero `maxSlots` truncation.
     */
    private fun addMergedKeyExactCandidates(
        rawWord: String,
        lower: String,
        ctx: ScoreCtx,
        overlay: UserOverlay,
        isUserWord: Boolean,
        isMidSentenceExplicitCap: Boolean,
        pushMerged: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        val geom = ctx.cal.geometry
        if (!lower.any { geom.isMergedChar(it) }) return
        val len = lower.length

        // 1. Personal custom dictionary words (e.g., "SpaceX", "McPhee", "Fuseki") — dynamically scored
        //    with personal unigram/bigram/context boosts. A saved word the lexicon has keeps its own
        //    frequency, so saving it does not outrank a commoner word the same keys spell.
        for ((cLow, cDisp) in overlay.customLowerToDisplay) {
            if (cLow.length == len && matchesMergedWord(cLow, lower, geom)) {
                val lex = entryByLower[cLow]
                val score = lmBits(lex?.rank ?: CUSTOM_WORD_RANK, lex?.wordId ?: -1, cLow, ctx) - 2.6f
                val styled = styleCandidate(rawWord, cDisp)
                val autoEligible = cLow != lower || !isUserWord || (styled != rawWord && cDisp.any { it.isUpperCase() })
                pushMerged(styled, TapSuggestion.Kind.CORRECTION, score, autoEligible, false)
            }
        }

        // Inferred vocabulary preserves observed proper-noun casing (`SpaceX`) without auto-commit authority.
        for (word in ctx.personal.learnedWords) {
            if (word.length != len || !matchesMergedWord(word, lower, geom) || word in overlay.ignoredLower ||
                word in overlay.customLowerToDisplay || word in overlay.contactLettersToDisplay
            ) continue
            val score = lmBits(EXTENDED_HUNSPELL_RANK, -1, word, ctx) - 2.6f
            val disp = ctx.personal.displayForLearnedWord(word) ?: word
            pushMerged(styleCandidate(rawWord, disp), TapSuggestion.Kind.CORRECTION, score, false, false)
        }

        // 1b. Synced personal contact names (high priority among person names, still obeying
        // person-name non-collision rules against regular lowercase English words).
        for ((cLetters, cDisp) in overlay.contactLettersToDisplay) {
            if (cLetters.length != len || !matchesMergedWord(cLetters, lower, geom)) continue
            val lex = entryByLower[cLetters]
            if (!isMidSentenceExplicitCap && lex != null && !lex.isPersonName) continue
            val score = lmBits(CONTACT_NAME_RANK, -1, cLetters, ctx) - 2.6f
            val styled = styleCandidate(rawWord, cDisp)
            val kind = if (cLetters == lower && styled == rawWord) TapSuggestion.Kind.LITERAL else TapSuggestion.Kind.CORRECTION
            val autoEligible = cLetters != lower || (!isUserWord && styled != rawWord)
            pushMerged(styled, kind, score, autoEligible, true)
        }

        // 2. Full lexicon including exact-only short words, proper names and acronyms via
        // (group[c0] x group[c1]) two-letter buckets — zero slot cap!
        val g0 = geom.mergedGroupOf(lower[0])
        val g1 = geom.mergedGroupOf(lower[1])
        for (a in g0) {
            if (a !in 'a'..'z') continue
            val rowOff = (a - 'a') * 26
            for (b in g1) {
                if (b !in 'a'..'z') continue
                val bucket = byFirstTwoLetters[rowOff + (b - 'a')]
                for (entry in bucket) {
                    val w = entry.lower
                    if (w.length != len || entry.isNoSuggest) continue
                    if (!matchesMergedRest(w, lower, geom)) continue
                    val score = lmBits(entry.rank, entry.wordId, w, ctx) - 2.6f
                    val styled = styleCandidate(rawWord, entry.display)
                    val kind = if (w == lower && styled == rawWord) TapSuggestion.Kind.LITERAL else TapSuggestion.Kind.CORRECTION
                    val autoEligible = w != lower || (!isUserWord && entry.isPersonName && styled != rawWord)
                    pushMerged(styled, kind, score, autoEligible, false)
                }
            }
        }

        // 3. All apostrophe contractions (curated + ambiguous: "don't", "can't", "it's", "I'd",
        //    "I'll", "we're", "we'll", "let's", ...) whose stripped letters physically match the
        //    merged key sequence — scored at exact zero-edit merged-key priority.
        if (!isUserWord) {
            for (spec in LexiconConstants.CONTRACTIONS) {
                val letters = spec.letters
                if (letters.length != len || !matchesMergedWord(letters, lower, geom)) continue
                val targetLow = spec.display.lowercase(Locale.US)
                val targetEntry = entryByLower[targetLow]
                if (targetEntry?.isNoSuggest == true) continue
                val (_, contrAdj) = if (letters in AMBIGUOUS_CONTRACTIONS) {
                    ambiguousContractionContextDelta(letters, ctx.prevNorm)
                } else {
                    0f to 0f
                }
                val score = lmBits(targetEntry?.rank ?: spec.rank, targetEntry?.wordId ?: -1, targetLow, ctx) + contrAdj - 2.6f
                val styled = styleCandidate(rawWord, spec.display)
                pushMerged(styled, TapSuggestion.Kind.CONTRACTION, score, true, false)
            }
        }
    }

    private fun matchesMergedWord(cand: String, typed: String, geom: KeyGeometry): Boolean {
        for (i in typed.indices) {
            if (!geom.areMerged(cand[i], typed[i])) return false
        }
        return true
    }

    private fun matchesMergedRest(cand: String, typed: String, geom: KeyGeometry): Boolean {
        for (i in 2 until typed.length) {
            if (!geom.areMerged(cand[i], typed[i])) return false
        }
        return true
    }

    private fun buildTapDistSqTable(
        tapPoints: List<SwipePoint?>,
        len: Int,
        cal: CalibratedKeyCenters,
    ): FloatArray {
        val table = FloatArray(len * 26)
        val kx = cal.keyX
        val ky = cal.keyY
        val xw = cal.xWeight
        for (i in 0 until len) {
            val pt = tapPoints[i]!!
            val px = pt.x
            val py = pt.y
            val base = i * 26
            for (k in 0 until 26) {
                val dx = px - kx[k]
                val dy = py - ky[k]
                table[base + k] = dx * dx * xw[k] + dy * dy
            }
        }
        return table
    }

    private fun scoreSpatialNeighbors(
        rawWord: String,
        lower: String,
        tapPoints: List<SwipePoint?>,
        tapDistSq: FloatArray,
        ctx: ScoreCtx,
        isUserWord: Boolean,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        val len = lower.length
        val bucket = byLength.getOrNull(len) ?: return

        // Always score curated 1-key-neighbor targets too (e.g. "om" with 1st tap near 'i' -> "im" -> "I'm").
        for (pos in 0 until len) {
            val pt = tapPoints[pos] ?: continue
            val nearKeys = ctx.cal.geometry.nearestKeyIndices(pt.x, pt.y, maxRadius = 1.65f, maxCount = 5)
            for (kIdx in nearKeys) {
                val sub = ('a'.code + kIdx).toChar()
                if (sub == lower[pos]) continue
                val mutated = lower.substring(0, pos) + sub + lower.substring(pos + 1)
                val curated = CURATED_AUTO_MAP[mutated] ?: continue
                val targetLow = curated.lowercase(Locale.US)
                val targetEntry = entryByLower[targetLow]
                val rank = targetEntry?.rank ?: 250
                val wid = targetEntry?.wordId ?: -1
                val spatialSum = spatialCostForWord(lower, pos, sub, tapDistSq)
                val uni = lmBits(rank, wid, targetLow, ctx)
                val apostropheExtra = if ('\'' in curated) 0.9f else 0f
                val styled = styleCandidate(rawWord, curated)
                val kind = if ('\'' in styled) TapSuggestion.Kind.CONTRACTION else TapSuggestion.Kind.CORRECTION
                push(styled, kind, spatialSum + 1.4f + apostropheExtra + uni, !isUserWord, false)
            }
        }

        // Scan same-length valid lexicon entries (up to 2 spatial substitutions within key proximity).
        // A slip is a press on another key; a letter sharing the pressed merged key is no slip.
        val geom = ctx.cal.geometry
        val maxDiffs = if (len <= 12) 2 else 1
        val radius1Sq = 1.75f * 1.75f
        val radius2Sq = 1.6f * 1.6f
        val closeSubSq = 0.55f * 0.55f
        for (entry in bucket) {
            val w = entry.lower
            var diffs = 0
            var spatialCost = 0f
            var maxSubDistSq = 0f
            var confDiscount = 0f
            var rejected = false
            for (i in 0 until len) {
                val ch = w[i]
                if (ch !in 'a'..'z') {
                    rejected = true
                    break
                }
                val d2 = tapDistSq[i * 26 + (ch - 'a')]
                if (!geom.sameKey(ch, lower[i])) {
                    diffs++
                    if (diffs > maxDiffs) {
                        rejected = true
                        break
                    }
                    val radiusLimitSq = if (maxDiffs == 2 && diffs == 2) radius2Sq else radius1Sq
                    if (d2 > radiusLimitSq) {
                        rejected = true
                        break
                    }
                    if (d2 > maxSubDistSq) maxSubDistSq = d2
                    confDiscount += ctx.personal.substitutionCostDiscount(lower[i], ch)
                }
                spatialCost += 2.6f * d2
            }
            if (rejected) continue
            if (diffs == 0) {
                // Other letters on the pressed keys are the merged-key exact match's (addMergedKeyExactCandidates).
                if (w != lower) continue
                push(
                    if (w == "i") "I" else styleCandidate(rawWord, entry.display),
                    TapSuggestion.Kind.LITERAL,
                    spatialCost + lmBits(entry.rank, entry.wordId, w, ctx),
                    false,
                    false,
                )
            } else {
                val editPenalty = when {
                    diffs == 1 && maxSubDistSq <= closeSubSq -> 0.55f
                    diffs == 1 -> 1.15f
                    else -> 2.75f
                }
                val uni = lmBits(entry.rank, entry.wordId, w, ctx)
                val styled = styleCandidate(rawWord, entry.display)
                val kind = if ('\'' in styled) TapSuggestion.Kind.CONTRACTION else TapSuggestion.Kind.CORRECTION
                push(
                    styled,
                    kind,
                    spatialCost + (editPenalty - confDiscount).coerceAtLeast(0.25f) + uni,
                    (diffs == 1 && entry.rank <= 15_000) ||
                        (diffs == 2 && maxSubDistSq <= 1.35f * 1.35f &&
                            (entry.rank <= 5_000 || (len >= 8 && entry.rank <= 6_500 && maxSubDistSq <= 1.25f * 1.25f))),
                    false,
                )
            }
        }
    }

    private fun spatialCostForWord(
        base: String,
        pos: Int,
        subChar: Char,
        tapDistSq: FloatArray,
    ): Float {
        var sum = 0f
        for (i in 0 until base.length) {
            val ch = if (i == pos) subChar else base[i]
            if (ch !in 'a'..'z') continue
            sum += 2.6f * tapDistSq[i * 26 + (ch - 'a')]
        }
        return sum
    }

    private fun addUnrestrictedOsaCandidates(
        rawWord: String,
        lower: String,
        ctx: ScoreCtx,
        tapDistSq: FloatArray?,
        skipSameLenSub: Boolean,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        // Edits are counted in key presses: a letter sharing the pressed merged key is no edit.
        // With taps every candidate is scored as the slip search scores its words (tapAlignedEditCost);
        // without taps, by fixed costs per edit.
        val geom = ctx.cal.geometry
        val layout = layoutKeysFor(geom)
        val lowerKeys = layout.spell(lower)
        val m = lower.length
        val mMask = geom.keyMask(letterBitmask(lower))
        val scratch = scratchLocal.get()!!
        val r0 = scratch.r0
        val r1 = scratch.r1
        val r2 = scratch.r2
        val countScratch = scratch.countScratch
        if (tapDistSq != null) fillExtraPressCosts(lower, geom, scratch.extraPressCost)
        val typedKeyCounts = scratch.typedKeyCounts
        typedKeyCounts.fill(0)
        for (k in lowerKeys) typedKeyCounts[k - 'a']++
        val sharedKeyCounts = scratch.sharedKeyCounts
        val minLen = maxOf(2, m - 2)
        val maxLen = minOf(MAX_SPATIAL_LEN, m + 2)

        for (targetLen in minLen..maxLen) {
            val bucket = byLength.getOrNull(targetLen) ?: continue
            val lenDiff = abs(targetLen - m)
            // Exact length-differential bitmask limits for OSA <= 2: cannot exceed len-forced ins/del budget.
            val maxAOnly = when (targetLen - m) {
                2 -> 0
                1 -> 1
                else -> 2
            }
            val maxBOnly = when (m - targetLen) {
                2 -> 0
                1 -> 1
                else -> 2
            }

            val bucketMasks = layout.masks[targetLen]
            val bucketKeys = layout.spellings[targetLen]
            for (index in bucket.indices) {
                val wMask = bucketMasks[index]
                if (Integer.bitCount(mMask and wMask.inv()) > maxAOnly) continue
                if (Integer.bitCount(wMask and mMask.inv()) > maxBOnly) continue
                val wKeys = bucketKeys[index]
                // Within two edits the words share all but two presses: a cheap exact reject before the distance.
                System.arraycopy(typedKeyCounts, 0, sharedKeyCounts, 0, 26)
                var shared = 0
                for (k in wKeys) {
                    if (sharedKeyCounts[k - 'a'] > 0) {
                        sharedKeyCounts[k - 'a']--
                        shared++
                    }
                }
                if (shared < maxOf(m, targetLen) - 2) continue
                val dist = osaDistanceMax2(lowerKeys, wKeys, r0, r1, r2, keys = null)
                if (dist == 0 || dist > 2) continue
                val entry = bucket[index]
                val w = entry.lower

                val channelCost: Float
                val autoEligible: Boolean
                if (dist == 1) {
                    if (targetLen == m) {
                        var diffPos = -1
                        var diffs = 0
                        for (i in 0 until m) {
                            if (!geom.sameKey(w[i], lower[i])) {
                                diffs++
                                diffPos = i
                            }
                        }
                        if (diffs == 1) {
                            if (skipSameLenSub) continue
                            val kd = ctx.cal.geometry.distance(lower[diffPos], w[diffPos])
                            val conf = ctx.personal.substitutionCostDiscount(lower[diffPos], w[diffPos])
                            channelCost = (1.6f + 1.15f * minOf(kd, 2.5f) * minOf(kd, 2.5f) - conf).coerceAtLeast(0.6f)
                        } else {
                            channelCost = 2.4f
                        }
                    } else if (targetLen == m + 1) {
                        var pos = 0
                        while (pos < m && geom.sameKey(lower[pos], w[pos])) pos++
                        val ch = w[pos]
                        val prevC = if (pos > 0) w[pos - 1] else '\u0000'
                        val nextC = if (pos + 1 < w.length) w[pos + 1] else '\u0000'
                        channelCost = when {
                            geom.sameKey(ch, prevC) || geom.sameKey(ch, nextC) -> 2.4f
                            (prevC != '\u0000' && ctx.cal.geometry.distance(ch, prevC) <= 1.25f) ||
                                (nextC != '\u0000' && ctx.cal.geometry.distance(ch, nextC) <= 1.25f) -> 3.0f
                            else -> 3.9f
                        }
                    } else {
                        var pos = 0
                        while (pos < targetLen && geom.sameKey(lower[pos], w[pos])) pos++
                        val ch = lower[pos]
                        val prevC = if (pos > 0) lower[pos - 1] else '\u0000'
                        val nextC = if (pos + 1 < m) lower[pos + 1] else '\u0000'
                        val delCost = when {
                            geom.sameKey(ch, prevC) || geom.sameKey(ch, nextC) -> 2.1f
                            (prevC != '\u0000' && ctx.cal.geometry.distance(ch, prevC) <= 1.25f) ||
                                (nextC != '\u0000' && ctx.cal.geometry.distance(ch, nextC) <= 1.25f) -> 2.6f
                            else -> 3.3f
                        }
                        channelCost = delCost
                    }
                    val maxAutoRank = if (m <= 3) REAL_WORD_COMMON_RANK else 28_000
                    autoEligible = entry.rank <= maxAutoRank
                } else {
                    // Keyboard-aware OSA=2 scoring: reward adjacent double-slips and duplicate-char + adjacent slip
                    // (e.g. "gerss" -> "gets", "kabes" -> "lanes") instead of a blind flat penalty cliff.
                    val sameSet = targetLen == m && sameKeyCounts(lower, w, countScratch, geom)
                    var smartCost: Float? = null
                    if (targetLen == m && !sameSet) {
                        var diffs = 0
                        var p1 = -1
                        var p2 = -1
                        for (i in 0 until m) {
                            if (!geom.sameKey(lower[i], w[i])) {
                                diffs++
                                if (diffs == 1) p1 = i else if (diffs == 2) p2 = i else break
                            }
                        }
                        if (diffs == 2 && m >= 4) {
                            val d1 = ctx.cal.geometry.distance(lower[p1], w[p1])
                            val d2 = ctx.cal.geometry.distance(lower[p2], w[p2])
                            if (d1 <= 1.55f && d2 <= 1.55f) {
                                val conf = ctx.personal.substitutionCostDiscount(lower[p1], w[p1]) +
                                    ctx.personal.substitutionCostDiscount(lower[p2], w[p2])
                                smartCost = (2.85f + 0.9f * (d1 + d2) - conf).coerceAtLeast(1.8f)
                            }
                        }
                    } else if (targetLen == m - 1 && m >= 4) {
                        // Doubled-letter deletion + 1 adjacent key slip (e.g. "gerss" -> "gers" -> "gets")
                        var bestDupCost = Float.POSITIVE_INFINITY
                        for (delIdx in 0 until m) {
                            val isDup = (delIdx > 0 && geom.sameKey(lower[delIdx], lower[delIdx - 1])) ||
                                (delIdx + 1 < m && geom.sameKey(lower[delIdx], lower[delIdx + 1]))
                            if (!isDup) continue
                            var diffs = 0
                            var subKd = 0f
                            var conf = 0f
                            var wi = 0
                            for (i in 0 until m) {
                                if (i == delIdx) continue
                                if (!geom.sameKey(lower[i], w[wi])) {
                                    diffs++
                                    if (diffs > 1) break
                                    subKd = ctx.cal.geometry.distance(lower[i], w[wi])
                                    conf = ctx.personal.substitutionCostDiscount(lower[i], w[wi])
                                }
                                wi++
                            }
                            if (diffs == 1 && subKd <= 1.55f) {
                                val c = (2.8f + 1.0f * subKd - conf).coerceAtLeast(1.8f)
                                if (c < bestDupCost) bestDupCost = c
                            }
                        }
                        if (bestDupCost.isFinite()) smartCost = bestDupCost
                    }

                    if (smartCost == null) {
                        if (!sameSet) {
                            if (m < 5 || targetLen < 4) continue
                            if (lenDiff == 2 && (m < 6 || targetLen < 5)) continue
                        } else if (m < 4) {
                            continue
                        }
                    }
                    channelCost = smartCost ?: when {
                        sameSet -> 4.6f
                        lenDiff == 1 -> 5.7f
                        else -> 6.3f
                    }
                    autoEligible = entry.rank <= 5_000
                }

                val cost = if (tapDistSq != null) {
                    tapAlignedEditCost(lower, w, tapDistSq, ctx, scratch)
                } else {
                    channelCost
                }
                val styled = styleCandidate(rawWord, entry.display)
                val kind = if ('\'' in styled) TapSuggestion.Kind.CONTRACTION else TapSuggestion.Kind.CORRECTION
                push(styled, kind, cost + lmBits(entry.rank, entry.wordId, w, ctx), autoEligible, false)
            }
        }
    }

    /**
     * Cheapest alignment of the presses [typed] to the letters of [word], in the slip search's terms:
     * each press pays its tap's distance to the letter it is read as (2.6 * d2, as in
     * [scoreSpatialNeighbors]), plus a penalty per edit: a press on another key, an extra press, a
     * missed letter, or two presses swapped. [scratch] holds [typed]'s extra-press costs
     * ([fillExtraPressCosts]).
     */
    private fun tapAlignedEditCost(
        typed: String,
        word: String,
        tapDistSq: FloatArray,
        ctx: ScoreCtx,
        scratch: OsaScratch,
    ): Float {
        val geom = ctx.cal.geometry
        val m = typed.length
        val n = word.length
        val cols = n + 1
        val dp = scratch.alignCost
        val extra = scratch.extraPressCost
        val missed = scratch.missedLetterCost
        for (j in 0 until n) {
            val ch = word[j]
            val prev = if (j > 0) word[j - 1] else '\u0000'
            val next = if (j + 1 < n) word[j + 1] else '\u0000'
            missed[j] = when {
                geom.sameKey(ch, prev) || geom.sameKey(ch, next) -> MISSED_LETTER_DOUBLED_COST
                (prev != '\u0000' && geom.distance(ch, prev) <= 1.25f) || (next != '\u0000' && geom.distance(ch, next) <= 1.25f) -> MISSED_LETTER_NEAR_COST
                else -> MISSED_LETTER_FAR_COST
            }
        }
        dp[0] = 0f
        for (j in 1..n) dp[j] = dp[j - 1] + missed[j - 1]
        for (i in 1..m) {
            val row = i * cols
            val up = row - cols
            val t = typed[i - 1]
            val tapRow = (i - 1) * 26
            dp[row] = dp[up] + extra[i - 1]
            for (j in 1..n) {
                val c = word[j - 1]
                var v = dp[up + j - 1] + (
                    2.6f * tapDistSq[tapRow + (c - 'a')] +
                        (if (geom.sameKey(t, c)) 0f else (ALIGNED_SLIP_COST - ctx.personal.substitutionCostDiscount(t, c)).coerceAtLeast(0.25f))
                    )
                val ext = dp[up + j] + extra[i - 1]
                if (ext < v) v = ext
                val mis = dp[row + j - 1] + missed[j - 1]
                if (mis < v) v = mis
                if (i >= 2 && j >= 2 && geom.sameKey(typed[i - 2], c) && geom.sameKey(t, word[j - 2])) {
                    // Both presses land on the swapped letters' keys: only their taps' distances count.
                    val swap = dp[up - cols + j - 2] + 2.6f * tapDistSq[tapRow - 26 + (c - 'a')] +
                        2.6f * tapDistSq[tapRow + (word[j - 2] - 'a')] + SWAPPED_PRESSES_COST
                    if (swap < v) v = swap
                }
                dp[row + j] = v
            }
        }
        return dp[m * cols + n]
    }

    /** The cost of reading each press of [typed] as extra: least as a doubled press, then beside the press next to it. */
    private fun fillExtraPressCosts(typed: String, geom: KeyGeometry, out: FloatArray) {
        val m = typed.length
        for (i in 0 until m) {
            val ch = typed[i]
            val prev = if (i > 0) typed[i - 1] else '\u0000'
            val next = if (i + 1 < m) typed[i + 1] else '\u0000'
            out[i] = when {
                geom.sameKey(ch, prev) || geom.sameKey(ch, next) -> EXTRA_PRESS_DOUBLED_COST
                (prev != '\u0000' && geom.distance(ch, prev) <= 1.25f) || (next != '\u0000' && geom.distance(ch, next) <= 1.25f) -> EXTRA_PRESS_NEAR_COST
                else -> EXTRA_PRESS_FAR_COST
            }
        }
    }

    private fun addRealWordNeighbors(
        rawWord: String,
        lower: String,
        knownEntry: LexEntry,
        ctx: ScoreCtx,
        allowSameLength: Boolean,
        litFloorScore: Float,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        val m = lower.length
        val knownRank = knownEntry.rank
        if (knownRank < REAL_WORD_COMMON_RANK && ctx.prevId < 0 && ctx.prevNorm == null) return

        val geom = ctx.cal.geometry
        val layout = layoutKeysFor(geom)
        val lowerKeys = layout.spell(lower)
        val mMask = geom.keyMask(letterBitmask(lower))
        val knownLm = lmBits(knownRank, knownEntry.wordId, lower, ctx)
        val scratch = scratchLocal.get()!!
        val r0 = scratch.r0
        val r1 = scratch.r1
        val r2 = scratch.r2
        val minLen = maxOf(2, m - 1)
        val maxLen = minOf(MAX_SPATIAL_LEN, m + 1)

        for (targetLen in minLen..maxLen) {
            if (!allowSameLength && targetLen == m) continue
            val bucket = byLength.getOrNull(targetLen) ?: continue
            val maxAOnly = if (targetLen > m) 1 else 2
            val maxBOnly = if (m > targetLen) 1 else 2

            val bucketMasks = layout.masks[targetLen]
            val bucketKeys = layout.spellings[targetLen]
            for (index in bucket.indices) {
                val entry = bucket[index]
                if (entry.rank > REAL_WORD_COMMON_RANK) break
                val wMask = bucketMasks[index]
                if (Integer.bitCount(mMask and wMask.inv()) > maxAOnly) continue
                if (Integer.bitCount(wMask and mMask.inv()) > maxBOnly) continue
                val w = entry.lower
                if (w == lower) continue
                val dist = osaDistanceMax2(lowerKeys, bucketKeys[index], r0, r1, r2, keys = null)
                if (dist != 1) continue

                val candLm = lmBits(entry.rank, entry.wordId, w, ctx)
                val contextuallyFavored = (ctx.prevId >= 0 || ctx.prevNorm != null) && (knownLm - candLm) >= 0.85f
                val muchCommoner = knownRank >= REAL_WORD_COMMON_RANK &&
                    (knownRank >= entry.rank * 8 || contextuallyFavored)
                if (!muchCommoner && !((ctx.prevId >= 0 || ctx.prevNorm != null) && (knownLm - candLm) >= 1.15f)) continue

                val channelCost = if (targetLen == m) {
                    var diffPos = -1
                    var diffs = 0
                    for (i in 0 until m) {
                        if (!geom.sameKey(w[i], lower[i])) {
                            diffs++
                            diffPos = i
                        }
                    }
                    if (diffs == 1) {
                        val kd = ctx.cal.geometry.distance(lower[diffPos], w[diffPos])
                        if (kd > 1.5f && !contextuallyFavored) continue
                        val conf = ctx.personal.substitutionCostDiscount(lower[diffPos], w[diffPos])
                        (1.6f + 0.85f * minOf(kd, 2.0f) - conf).coerceAtLeast(0.8f)
                    } else {
                        2.3f
                    }
                } else {
                    2.1f
                }

                val rawScore = candLm + channelCost - (if (contextuallyFavored) 0.45f else 0f)
                val finalScore = maxOf(litFloorScore, rawScore)
                val styled = styleCandidate(rawWord, entry.display)
                push(styled, TapSuggestion.Kind.CORRECTION, finalScore, false, false)
            }
        }
    }

    private fun addMissingApostropheAndCustomCandidates(
        rawWord: String,
        lower: String,
        tapDistSq: FloatArray?,
        hasTapPoints: Boolean,
        ctx: ScoreCtx,
        overlay: UserOverlay,
        isMidSentenceExplicitCap: Boolean,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
        pushContact: (String, TapSuggestion.Kind, Float, Boolean) -> Unit,
    ) {
        // Missing apostrophe recovery
        for (ap in 1 until lower.length) {
            val withAp = lower.substring(0, ap) + "'" + lower.substring(ap)
            val entry = entryByLower[withAp] ?: continue
            push(
                styleCandidate(rawWord, entry.display),
                TapSuggestion.Kind.CONTRACTION,
                1.8f + lmBits(entry.rank, entry.wordId, withAp, ctx),
                true,
                false,
            )
        }

        // Stripped-contraction OSA==1 recovery ("dnot" -> "don't", "Ehats" -> "What's", "youer" -> "you're")
        // Weight substitutions by actual QWERTY/tap distance so nearby slips ("Ehats"->"What's", E-W=1.0)
        // cleanly beat farther higher-frequency rivals ("That's", E-T=2.0).
        val scratch = scratchLocal.get()!!
        if (lower.length in 2..10) {
            val r0 = scratch.r0
            val r1 = scratch.r1
            val r2 = scratch.r2
            val geom = ctx.cal.geometry
            for (spec in LexiconConstants.CONTRACTIONS) {
                val stripped = spec.letters
                if (abs(stripped.length - lower.length) > 1) continue
                val keyEdits = osaDistanceMax2(lower, stripped, r0, r1, r2, keys = geom)
                if (keyEdits == 0 && stripped != lower) {
                    // The typed keys spell the contraction's letters: only the apostrophe is missing.
                    val targetLow = spec.display.lowercase(Locale.US)
                    val targetEntry = entryByLower[targetLow]
                    push(
                        styleCandidate(rawWord, spec.display),
                        TapSuggestion.Kind.CONTRACTION,
                        1.8f + lmBits(targetEntry?.rank ?: spec.rank, targetEntry?.wordId ?: -1, targetLow, ctx),
                        true,
                        false,
                    )
                } else if (keyEdits == 1) {
                    val targetLow = spec.display.lowercase(Locale.US)
                    val targetEntry = entryByLower[targetLow]
                    val rank = targetEntry?.rank ?: spec.rank
                    val wid = targetEntry?.wordId ?: -1
                    val channelCost = if (lower.length == stripped.length) {
                        var diffs = 0
                        var diffPos = -1
                        for (i in lower.indices) {
                            if (!geom.sameKey(lower[i], stripped[i])) {
                                diffs++
                                diffPos = i
                            }
                        }
                        if (diffs == 1 && diffPos >= 0) {
                            val kd = ctx.cal.geometry.distance(lower[diffPos], stripped[diffPos])
                            val conf = ctx.personal.substitutionCostDiscount(lower[diffPos], stripped[diffPos])
                            if (hasTapPoints && tapDistSq != null) {
                                val spatialSum = spatialCostForWord(lower, diffPos, stripped[diffPos], tapDistSq)
                                val farExtra = if (kd > 1.55f) 1.50f else 0f
                                (spatialSum + 1.25f + farExtra - conf).coerceAtLeast(1.1f)
                            } else {
                                (1.25f + 0.95f * kd * kd - conf).coerceAtLeast(1.2f)
                            }
                        } else {
                            // Adjacent transposition (e.g. "dnot" -> "don't", "youer" -> "you're")
                            2.45f + (if (hasTapPoints) 0.6f else 0f)
                        }
                    } else {
                        // Single insertion/deletion
                        3.10f + (if (hasTapPoints) 0.7f else 0f)
                    }
                    push(
                        styleCandidate(rawWord, spec.display),
                        TapSuggestion.Kind.CONTRACTION,
                        channelCost + lmBits(rank, wid, targetLow, ctx),
                        spec.rank <= REAL_WORD_COMMON_RANK,
                        false,
                    )
                } else if (keyEdits == 2 && lower.length >= 4 && abs(stripped.length - lower.length) <= 1) {
                    // Keyboard-adjacent 2-edit contraction recovery (e.g. "dudbt"->"didn't", "theews"->"there's", "iirs"->"it's")
                    val targetLow = spec.display.lowercase(Locale.US)
                    val targetEntry = entryByLower[targetLow]
                    val rank = targetEntry?.rank ?: spec.rank
                    val wid = targetEntry?.wordId ?: -1
                    var twoEditCost: Float? = null
                    if (lower.length == stripped.length) {
                        var diffs = 0
                        var p1 = -1
                        var p2 = -1
                        for (i in lower.indices) {
                            if (!geom.sameKey(lower[i], stripped[i])) {
                                diffs++
                                if (diffs == 1) p1 = i else if (diffs == 2) p2 = i else break
                            }
                        }
                        if (diffs == 2) {
                            val d1 = ctx.cal.geometry.distance(lower[p1], stripped[p1])
                            val d2 = ctx.cal.geometry.distance(lower[p2], stripped[p2])
                            if (d1 <= 1.55f && d2 <= 1.55f) {
                                val conf = ctx.personal.substitutionCostDiscount(lower[p1], stripped[p1]) +
                                    ctx.personal.substitutionCostDiscount(lower[p2], stripped[p2])
                                twoEditCost = (2.65f + 0.9f * (d1 + d2) - conf).coerceAtLeast(1.75f)
                            }
                        }
                    } else if (lower.length == stripped.length + 1) {
                        // Doubled/extra letter + 1 adjacent slip (e.g. "iirs" -> "its" -> "it's")
                        var bestDup = Float.POSITIVE_INFINITY
                        for (delIdx in lower.indices) {
                            val isDup = (delIdx > 0 && geom.sameKey(lower[delIdx], lower[delIdx - 1])) ||
                                (delIdx + 1 < lower.length && geom.sameKey(lower[delIdx], lower[delIdx + 1]))
                            if (!isDup) continue
                            var diffs = 0
                            var subKd = 0f
                            var j = 0
                            for (i in lower.indices) {
                                if (i == delIdx) continue
                                if (!geom.sameKey(lower[i], stripped[j])) {
                                    diffs++
                                    subKd = ctx.cal.geometry.distance(lower[i], stripped[j])
                                    if (diffs > 1) break
                                }
                                j++
                            }
                            if (diffs == 1 && subKd <= 1.55f) {
                                val c = 2.55f + 0.9f * subKd
                                if (c < bestDup) bestDup = c
                            }
                        }
                        if (bestDup < Float.POSITIVE_INFINITY) twoEditCost = bestDup
                    }
                    if (twoEditCost != null) {
                        val (_, contrAdj) = if (stripped in AMBIGUOUS_CONTRACTIONS) {
                            ambiguousContractionContextDelta(stripped, ctx.prevNorm)
                        } else {
                            0f to 0f
                        }
                        push(
                            styleCandidate(rawWord, spec.display),
                            TapSuggestion.Kind.CONTRACTION,
                            twoEditCost + lmBits(rank, wid, targetLow, ctx) + contrAdj,
                            spec.rank <= REAL_WORD_COMMON_RANK,
                            false,
                        )
                    }
                }
            }
        }

        // Possessive stem recovery ("sarahs"->"Sarah's", "micgaels"->"Michael's",
        // "eilsons"->"Wilson's", "peooles"->"people's").
        addPossessiveStemCandidates(
            rawWord = rawWord,
            lower = lower,
            isKnownWord = false,
            ctx = ctx,
            overlay = overlay,
            push = push,
        )

        // Custom user dictionary OSA<=2 recovery (dynamically scored with personal frequency/context)
        if (overlay.customLowerToDisplay.isNotEmpty()) {
            val cr0 = scratch.r0
            val cr1 = scratch.r1
            val cr2 = scratch.r2
            for ((cLow, cDisp) in overlay.customLowerToDisplay) {
                if (cLow == lower || cLow.length > MAX_SPATIAL_LEN) continue
                val d = osaDistanceMax2(lower, cLow, cr0, cr1, cr2, keys = ctx.cal.geometry)
                if (d in 1..2) {
                    val cost = (if (d == 1) 2.2f else 5.0f) + lmBits(CUSTOM_WORD_RANK, -1, cLow, ctx)
                    push(styleCandidate(rawWord, cDisp), TapSuggestion.Kind.CORRECTION, cost, d == 1, false)
                }
            }
        }

        // Synced personal contact names OSA<=2 recovery (tagged as person name so they never
        // displace regular English words, but beat generic Census names on fuzzy/Shift matches).
        if (overlay.contactLettersToDisplay.isNotEmpty()) {
            val cr0 = scratch.r0
            val cr1 = scratch.r1
            val cr2 = scratch.r2
            for ((cLetters, cDisp) in overlay.contactLettersToDisplay) {
                if (cLetters == lower || cLetters.length > MAX_SPATIAL_LEN) continue
                val lex = entryByLower[cLetters]
                if (!isMidSentenceExplicitCap && lex != null && !lex.isPersonName) continue
                val d = osaDistanceMax2(lower, cLetters, cr0, cr1, cr2, keys = ctx.cal.geometry)
                if (d in 1..2) {
                    val cost = (if (d == 1) 2.2f else 5.2f) + lmBits(CONTACT_NAME_RANK, -1, cLetters, ctx)
                    pushContact(styleCandidate(rawWord, cDisp), TapSuggestion.Kind.CORRECTION, cost, false)
                }
            }
        }
    }

    /**
     * For known words, offers apostrophe visual companions without clobbering real words:
     * (1) Possessive stem forms for exact stems ending in 's' ("crowds"->"crowd's", "wolfs"->"Wolf's"),
     * (2) 1-key-neighbor contractions on live strip ("ice"->"I've", "dint"->"don't", "um"->"I'm", "irs"->"it's").
     */
    private fun addKnownWordApostropheCompanions(
        rawWord: String,
        lower: String,
        tapDistSq: FloatArray?,
        hasTapPoints: Boolean,
        ctx: ScoreCtx,
        overlay: UserOverlay,
        includeRealWordNeighbors: Boolean,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        addPossessiveStemCandidates(
            rawWord = rawWord,
            lower = lower,
            isKnownWord = true,
            ctx = ctx,
            overlay = overlay,
            push = push,
        )
        if (!includeRealWordNeighbors || lower.length !in 2..8) return
        val scratch = scratchLocal.get()!!
        val geom = ctx.cal.geometry
        for (spec in LexiconConstants.CONTRACTIONS) {
            val stripped = spec.letters
            if (stripped == lower || stripped.length != lower.length) continue
            val d = osaDistanceMax2(lower, stripped, scratch.r0, scratch.r1, scratch.r2, keys = geom)
            if (d != 1) continue
            var diffs = 0
            var diffPos = -1
            for (i in lower.indices) {
                if (!geom.sameKey(lower[i], stripped[i])) {
                    diffs++
                    diffPos = i
                }
            }
            if (diffs != 1 || diffPos < 0) continue
            val kd = geom.distance(lower[diffPos], stripped[diffPos])
            if (kd > 1.35f) continue
            val targetLow = spec.display.lowercase(Locale.US)
            val targetEntry = entryByLower[targetLow]
            val spatial = if (hasTapPoints && tapDistSq != null) {
                spatialCostForWord(lower, diffPos, stripped[diffPos], tapDistSq)
            } else {
                0.95f * kd * kd
            }
            val score = 1.65f + spatial + lmBits(targetEntry?.rank ?: spec.rank, targetEntry?.wordId ?: -1, targetLow, ctx)
            push(styleCandidate(rawWord, spec.display), TapSuggestion.Kind.CONTRACTION, score, false, false)
        }
    }

    /**
     * Generates possessive `<Stem>'s` suggestions when typing a word ending in `s` without an
     * apostrophe (`sarahs`->`Sarah's`, `micgaels`->`Michael's`, `eilsons`->`Wilson's`,
     * `peooles`->`people's`, `crowds`->`crowd's`). Never auto-commits over a known plural word.
     */
    private fun addPossessiveStemCandidates(
        rawWord: String,
        lower: String,
        isKnownWord: Boolean,
        ctx: ScoreCtx,
        overlay: UserOverlay,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        if (lower.length < 4 || !lower.endsWith('s') || lower.endsWith("ss") || lower.endsWith("us") || lower.endsWith("is")) {
            return
        }
        val stemLower = lower.dropLast(1)
        val geom = ctx.cal.geometry
        fun pushPossessive(stemDisp: String, stemKey: String, stemRank: Int, stemWid: Int, channelCost: Float, canAuto: Boolean) {
            val possDisp = styleCandidate(rawWord, "$stemDisp's")
            val score = channelCost + lmBits(stemRank, stemWid, stemKey, ctx) + 0.9f
            push(possDisp, TapSuggestion.Kind.CONTRACTION, score, canAuto, false)
        }

        // 1. Exact stem match (custom word, contact, proper noun, person name, or common singular noun).
        //    When the typed word is already a known word (e.g. "places", "keys", "works"), only add a
        //    visual possessive if the stem is a proper noun, name, custom word, or explicitly capitalized.
        val customStem = overlay.customLowerToDisplay[stemLower]
        val contactStem = overlay.contactLowerToDisplay[stemLower] ?: overlay.contactLettersToDisplay[stemLower]
        val lexStem = entryByLower[stemLower]
        when {
            customStem != null -> pushPossessive(customStem, stemLower, CUSTOM_WORD_RANK, -1, 1.35f, !isKnownWord)
            contactStem != null -> pushPossessive(contactStem, stemLower, CONTACT_NAME_RANK, -1, 1.45f, !isKnownWord)
            lexStem != null && !lexStem.isNoSuggest &&
                (!isKnownWord || lexStem.isProperNoun || lexStem.isPersonName || rawWord[0].isUpperCase()) -> {
                val baseCost = if (isKnownWord) 2.25f else 1.35f
                pushPossessive(lexStem.display, lexStem.lower, lexStem.rank, lexStem.wordId, baseCost, !isKnownWord)
            }
        }
        if (isKnownWord || stemLower.length !in 4..16) return

        // 2. 1-key-neighbor fuzzy stem match when the typed word is unknown ("micgaels"->"Michael's",
        //    "eilsons"->"Wilson's", "peooles"->"people's").
        //    Skip ordinary nouns whose plural "<stem>s" is already a standard dictionary word so typos
        //    like "plwces" resolve to "places" rather than "place's".
        val bucket = byLength.getOrNull(stemLower.length) ?: return
        var bestEntry: LexEntry? = null
        var bestCost = Float.POSITIVE_INFINITY
        for (entry in bucket) {
            if (entry.isNoSuggest) continue
            val w = entry.lower
            val pluralEntry = entryByLower["${w}s"]
            if (pluralEntry != null && !pluralEntry.isProperNoun && !pluralEntry.isPersonName && pluralEntry.rank < EXTENDED_HUNSPELL_RANK) {
                continue
            }
            var diffs = 0
            var diffPos = -1
            for (i in w.indices) {
                if (!geom.sameKey(w[i], stemLower[i])) {
                    diffs++
                    diffPos = i
                    if (diffs > 1) break
                }
            }
            if (diffs != 1 || diffPos < 0) continue
            val kd = geom.distance(stemLower[diffPos], w[diffPos])
            if (kd > 1.45f) continue
            val candCost = 1.65f + 0.95f * kd * kd + lmBits(entry.rank, entry.wordId, w, ctx)
            if (candCost < bestCost) {
                bestCost = candCost
                bestEntry = entry
            }
        }
        bestEntry?.let { entry ->
            val possDisp = styleCandidate(rawWord, "${entry.display}'s")
            push(possDisp, TapSuggestion.Kind.CONTRACTION, bestCost + 0.55f, entry.rank <= 25_000 || entry.isProperNoun, false)
        }
    }

    /**
     * Recovers 2..4 correlated neighbor/hand-drift slips without a hard edit-2 cliff (Issue 09:
     * e.g. `"ragibfs"` -> `"ratings"`, `"rhabj"` -> `"thank"`). Subtracts a clamped word-level
     * mean hand-drift vector `(dxMean, dyMean)` so shared thumb shift collapses residual cost.
     */
    private fun addCorrelatedDriftCandidates(
        rawWord: String,
        lower: String,
        tapPoints: List<SwipePoint?>?,
        ctx: ScoreCtx,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        val len = lower.length
        val bucket = byLength.getOrNull(len) ?: return
        val kx = ctx.cal.keyX
        val ky = ctx.cal.keyY
        val tx = FloatArray(len)
        val ty = FloatArray(len)
        for (i in 0 until len) {
            val pt = tapPoints?.getOrNull(i)
            if (pt != null) {
                tx[i] = pt.x
                ty[i] = pt.y
            } else {
                val idx = lower[i] - 'a'
                tx[i] = kx[idx]
                ty[i] = ky[idx]
            }
        }
        val maxDiffs = minOf(4, maxOf(3, len / 2))
        val dxArr = FloatArray(len)
        val dyArr = FloatArray(len)

        for (entry in bucket) {
            if (entry.rank > 15_000) break
            val w = entry.lower
            var diffs = 0
            var sumDx = 0f
            var sumDy = 0f
            var confDiscount = 0f
            var rejected = false
            for (i in 0 until len) {
                val c = w[i]
                if (c !in 'a'..'z') {
                    rejected = true
                    break
                }
                val idx = c - 'a'
                val dx = tx[i] - kx[idx]
                val dy = ty[i] - ky[idx]
                if (!ctx.cal.geometry.sameKey(c, lower[i])) {
                    diffs++
                    if (diffs > maxDiffs) {
                        rejected = true
                        break
                    }
                    // Coarse reject: single key slip > 2.25 QWERTY units (dx² + dy² > 5.06)
                    if (dx * dx + dy * dy > 5.06f) {
                        rejected = true
                        break
                    }
                    confDiscount += ctx.personal.substitutionCostDiscount(lower[i], c)
                }
                dxArr[i] = dx
                dyArr[i] = dy
                sumDx += dx
                sumDy += dy
            }
            if (rejected || diffs < 2) continue

            // Estimate shared hand drift across the word and evaluate residual key distance.
            val meanDx = (sumDx / len.toFloat()).coerceIn(-0.85f, 0.85f)
            val meanDy = (sumDy / len.toFloat()).coerceIn(-0.85f, 0.85f)
            var residSumSq = 0f
            var rawSumSq = 0f
            var maxResidSq = 0f
            for (i in 0 until len) {
                val rdx = dxArr[i] - meanDx
                val rdy = dyArr[i] - meanDy
                val r2 = rdx * rdx + rdy * rdy
                residSumSq += r2
                rawSumSq += dxArr[i] * dxArr[i] + dyArr[i] * dyArr[i]
                if (r2 > maxResidSq) maxResidSq = r2
            }
            // Every mismatch must stay close after subtracting shared drift.
            if (maxResidSq > 2.25f) continue
            val avgResidSq = residSumSq / len.toFloat()
            if (avgResidSq > 0.72f) continue

            val driftPenalty = 1.6f * (meanDx * meanDx + meanDy * meanDy)
            val effectiveSpatial = minOf(rawSumSq, residSumSq + driftPenalty)
            val score = (2.1f + 1.85f * effectiveSpatial + 0.45f * diffs - confDiscount).coerceAtLeast(1.2f) +
                lmBits(entry.rank, entry.wordId, w, ctx)
            val styled = styleCandidate(rawWord, entry.display)
            push(styled, TapSuggestion.Kind.CORRECTION, score, diffs <= 3 && entry.rank <= 4_000, false)
        }
    }

    private fun bestFuzzyWord(raw: String, maxRank: Int): Pair<LexEntry, Float>? =
        fuzzyWords(raw, maxRank, limit = 1).firstOrNull()

    /**
     * Returns up to [limit] exact or edit-1/transposition lexicon matches for [raw] along with
     * their pure edit channel cost (without double-counting LM rank).
     */
    private fun fuzzyWords(raw: String, maxRank: Int, limit: Int = 3): List<Pair<LexEntry, Float>> {
        if (raw.isEmpty() || limit <= 0) return emptyList()
        if (raw == "a") return entryByLower["a"]?.let { listOf(it to 0f) } ?: emptyList()
        if (raw == "i") return entryByLower["i"]?.let { listOf(it to 0f) } ?: emptyList()
        val contr = LexiconConstants.CONTRACTION_BY_LETTERS[raw]
        if (contr != null && raw in LexiconConstants.SKIP_STRIPPED && contr.rank <= maxRank) {
            entryByLower[contr.display.lowercase(Locale.US)]?.let { return listOf(it to 0.15f) }
        }
        // Always accept exact suggestable lexicon words (e.g. "rude" in "sayvrude", "naive" in "mynaive") before trying fuzzy edits.
        entryByLower[raw]?.takeIf {
            !it.isNoSuggest && !it.exactOnly && (it.rank <= maxRank || (raw.length >= 3 && it.rank <= EXACT_SPLIT_MAX_RANK))
        }?.let { return listOf(it to 0f) }
        if (raw.length < 2 || raw.length > 12) return emptyList()

        val bucket = byLength.getOrNull(raw.length) ?: return emptyList()
        val out = ArrayList<Triple<LexEntry, Float, Float>>(limit + 1) // (entry, editCost, sortScore)
        for (cand in bucket) {
            if (cand.rank > maxRank) break
            val w = cand.lower
            var diffs = 0
            var pos1 = -1
            var pos2 = -1
            for (k in 0 until w.length) {
                if (w[k] != raw[k]) {
                    diffs++
                    if (diffs == 1) pos1 = k
                    else if (diffs == 2) pos2 = k
                    else break
                }
            }
            val editCost = when {
                diffs == 1 -> {
                    val kd = currentLayoutGeometry.distance(raw[pos1], w[pos1])
                    if (kd > 1.45f) continue
                    0.95f + 0.75f * kd
                }
                diffs == 2 && pos2 == pos1 + 1 && raw[pos1] == w[pos2] && raw[pos2] == w[pos1] -> 1.35f
                else -> continue
            }
            val sortScore = editCost + (ln((cand.rank + 10).toDouble()) / LN2).toFloat() * 0.28f
            if (out.size < limit || sortScore < out[out.lastIndex].third) {
                var ins = out.size
                while (ins > 0 && sortScore < out[ins - 1].third) ins--
                out.add(ins, Triple(cand, editCost, sortScore))
                if (out.size > limit) out.removeAt(out.lastIndex)
            }
        }
        return out.map { it.first to it.second }
    }

    private fun bestFuzzyPrefixWord(rawPrefix: String, maxRank: Int): Pair<LexEntry, Float>? {
        if (rawPrefix.length < 2 || rawPrefix.length > 8) return null
        // Exact prefix first
        var bestEntry: LexEntry? = null
        var bestCost = Float.POSITIVE_INFINITY
        fun scanPrefix(pref: String, subPenalty: Float) {
            if (pref.length < 2 || pref[0] !in 'a'..'z' || pref[1] !in 'a'..'z') return
            val bucket = byFirstTwoLetters[(pref[0] - 'a') * 26 + (pref[1] - 'a')]
            for (cand in bucket) {
                if (cand.rank > maxRank) break
                if (cand.lower.length < pref.length || !cand.lower.startsWith(pref)) continue
                val extraLen = (cand.lower.length - pref.length).coerceAtMost(4)
                val cost = subPenalty + 0.35f * extraLen + (ln((cand.rank + 10).toDouble()) / LN2).toFloat() * 0.28f
                if (cost < bestCost) {
                    bestCost = cost
                    bestEntry = cand
                }
                break // bucket is rank-sorted, first hit is highest frequency
            }
        }
        scanPrefix(rawPrefix, 0.2f)
        // 1-adjacent-key substitution on first or internal char (e.g. "jee" -> "nee" -> "need")
        val chars = rawPrefix.toCharArray()
        for (pos in chars.indices) {
            val orig = chars[pos]
            if (orig !in 'a'..'z') continue
            val origIdx = orig - 'a'
            val geom = currentLayoutGeometry
            val near = geom.nearestKeyIndices(geom.keyX(origIdx), geom.keyY(origIdx), 1.4f, 6)
            for (kIdx in near) {
                val sub = ('a'.code + kIdx).toChar()
                if (sub == orig) continue
                chars[pos] = sub
                val kd = geom.distance(orig, sub)
                scanPrefix(String(chars), 1.45f + 0.7f * kd)
            }
            chars[pos] = orig
        }
        return bestEntry?.let { it to bestCost }
    }

    /**
     * Multi-word spacebar-miss chain beam decoder (Issue 04: e.g. `"Ibjustvjee"` -> `"I just need"`).
     * Treats presses on letters above Space ([missedSpaceEvidence]) as noisy Space boundaries and supports fuzzy
     * 1-key neighbor words (plus prefix completion on the trailing unfinished word).
     */
    private fun addMultiWordChainSplits(
        rawWord: String,
        lower: String,
        tapPoints: List<SwipePoint?>?,
        ctx: ScoreCtx,
        includeCompletions: Boolean,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        val len = lower.length
        data class BeamState(
            val pos: Int,
            val words: List<LexEntry>,
            val cost: Float,
            val fuzzyCount: Int,
        )

        var beam = listOf(BeamState(0, emptyList(), 0f, 0))
        val finished = ArrayList<BeamState>(8)

        repeat(4) { step ->
            val nextBeam = ArrayList<BeamState>(24)
            for (st in beam) {
                val pos = st.pos
                if (pos >= len) continue
                val remaining = len - pos
                val lastWord = st.words.lastOrNull()
                val lastWordId = lastWord?.wordId ?: ctx.prevId
                val lastWordNorm = lastWord?.lower ?: ctx.prevNorm

                // Try word ending before end of string (followed by a missed Space, or a letter above Space pressed instead)
                val maxSegLen = minOf(9, remaining)
                for (segLen in 1..maxSegLen) {
                    val endPos = pos + segLen
                    if (endPos == len) {
                        // Last word in phrase: allow exact/fuzzy full word, or fuzzy prefix completion while typing.
                        val seg = lower.substring(pos, endPos)
                        val match = bestFuzzyWord(seg, maxRank = 3_000)
                        if (match != null && st.words.size >= 1) {
                            val (entry, editCost) = match
                            val nextFuzzy = st.fuzzyCount + if (editCost > 0.2f) 1 else 0
                            if (nextFuzzy <= 2) {
                                val lm = lmBitsForPrev(entry.rank, entry.wordId, entry.lower, lastWordId, lastWordNorm, ctx) * 0.55f
                                finished.add(BeamState(endPos, st.words + entry, st.cost + editCost + lm, nextFuzzy))
                            }
                        } else if (includeCompletions && st.words.size >= 2 && segLen in 3..6) {
                            val prefMatch = bestFuzzyPrefixWord(seg, maxRank = 1_200)
                            if (prefMatch != null) {
                                val (entry, editCost) = prefMatch
                                val nextFuzzy = st.fuzzyCount + if (editCost > 0.3f) 1 else 0
                                if (nextFuzzy <= 2) {
                                    val lm = lmBitsForPrev(entry.rank, entry.wordId, entry.lower, lastWordId, lastWordNorm, ctx) * 0.55f
                                    finished.add(BeamState(endPos, st.words + entry, st.cost + editCost + lm + 0.9f, nextFuzzy))
                                }
                            }
                        }
                        continue
                    }

                    if (step >= 3) continue
                    val seg = lower.substring(pos, endPos)
                    // Require at least 1 exact or fuzzy common word; allow 1-letter only for "a"/"i".
                    val match = if (segLen == 1) {
                        if (seg == "a" || seg == "i") entryByLower[seg]?.let { it to 0f } else null
                    } else {
                        bestFuzzyWord(seg, maxRank = 2_000)
                    } ?: continue
                    val (entry, editCost) = match
                    val nextFuzzy = st.fuzzyCount + if (editCost > 0.2f) 1 else 0
                    if (nextFuzzy > 2) continue
                    val lm = lmBitsForPrev(entry.rank, entry.wordId, entry.lower, lastWordId, lastWordNorm, ctx) * 0.55f

                    // Transition A: a letter above Space pressed instead of Space, charged for its press
                    val boundaryChar = lower[endPos]
                    if (boundaryChar in ctx.cal.geometry.spaceNeighbors && endPos + 1 < len) {
                        val evidence = missedSpaceEvidence(boundaryChar, tapPoints?.getOrNull(endPos), ctx.cal)
                        nextBeam.add(BeamState(endPos + 1, st.words + entry, st.cost + editCost + lm + 0.85f + evidence.cost, nextFuzzy))
                    }
                    // Transition B: pure missed Spacebar (only when exact or short common word to limit branching)
                    if (editCost <= 0.2f && entry.rank <= 1_500) {
                        nextBeam.add(BeamState(endPos, st.words + entry, st.cost + editCost + lm + 1.85f, nextFuzzy))
                    }
                }
            }
            if (nextBeam.isEmpty()) return@repeat
            beam = nextBeam.sortedBy { it.cost }.take(10)
        }

        if (finished.isEmpty()) return
        // Emit strictly 3+ word chains here; 2-word splits are scored centrally by addSpaceSplits().
        val topFinished = finished.filter { it.words.size >= 3 }.sortedBy { it.cost }.take(3)
        for (st in topFinished) {
            val phrase = st.words.joinToString(" ") { w -> w.splitDisplay }
            val styled = styleCandidate(rawWord, phrase)
            push(styled, TapSuggestion.Kind.SPLIT, 4.1f + st.cost, false, false)
        }
    }

    private fun addSpaceSplits(
        rawWord: String,
        lower: String,
        tapPoints: List<SwipePoint?>?,
        tapDistSq: FloatArray?,
        hasTapPoints: Boolean,
        ctx: ScoreCtx,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
    ) {
        fun splitSpatialCost(leftLower: String, rightLower: String, rightStartIdx: Int): Float {
            if (!hasTapPoints || tapDistSq == null) return 0f
            var sum = 0f
            val lLen = minOf(leftLower.length, rightStartIdx)
            for (k in 0 until lLen) {
                val c = leftLower[k]
                if (c in 'a'..'z') sum += 2.6f * tapDistSq[k * 26 + (c - 'a')]
            }
            val rMax = minOf(rightLower.length, lower.length - rightStartIdx)
            for (k in 0 until rMax) {
                val c = rightLower[k]
                if (c in 'a'..'z') sum += 2.6f * tapDistSq[(rightStartIdx + k) * 26 + (c - 'a')]
            }
            return sum
        }

        // Pure missing space + fuzzy 1-key slip on either or both halves ("ofthe", "readyti", "onteh", "onkyslightky")
        for (i in 1 until lower.length) {
            val leftMatches = fuzzyWords(lower.substring(0, i), maxRank = 3_500, limit = 2)
            if (leftMatches.isEmpty()) continue
            val rightMatches = fuzzyWords(lower.substring(i), maxRank = 3_500, limit = 3)
            if (rightMatches.isEmpty()) continue
            val allowBothFuzzy = i >= 4 && (lower.length - i) >= 4
            for ((left, leftEdit) in leftMatches) {
                for ((right, rightEdit) in rightMatches) {
                    if (leftEdit > 0.2f && rightEdit > 0.2f && !allowBothFuzzy) continue
                    // Guard against junk-token + 1-letter splits (e.g. "bosa" -> "bos a" beating "boss").
                    if ((left.lower.length == 1 && right.rank > 2_500) ||
                        (right.lower.length == 1 && left.rank > 2_500)
                    ) {
                        continue
                    }
                    val pairCost = pairPhraseScore(left, right, ctx)
                    val phrase = "${left.splitDisplay} ${right.splitDisplay}"
                    val editExtra = leftEdit + rightEdit
                    val hasFuzzy = editExtra > 0.2f
                    val bothFuzzy = leftEdit > 0.2f && rightEdit > 0.2f
                    val hasBigram = (left.wordId >= 0 && right.wordId >= 0 && bigrams.lookupHalfBits(left.wordId, right.wordId) > 0) ||
                        ctx.personal.bigramBoostBits(left.lower, right.lower) > 0f
                    val fuzzySplitOverhead = if (hasFuzzy) 1.0f else 0f
                    val ungrammaticalFuzzyPenalty = if (hasFuzzy && !hasBigram) 1.35f else 0f
                    val rareUngrammaticalPenalty = if (!hasBigram && maxOf(left.rank, right.rank) > 12_000) 2.2f else 0f
                    val spatialCost = splitSpatialCost(left.lower, right.lower, i)
                    val exactTwoWordAuto = !hasFuzzy &&
                        ((left.lower.length >= 3 && right.lower.length >= 3 && left.rank <= 10_000 && right.rank <= 10_000) ||
                            (left.lower.length >= 2 && right.lower.length >= 2 && left.rank <= 5_000 && right.rank <= 5_000))
                    val autoOk = !bothFuzzy && (
                        exactTwoWordAuto || (
                            left.rank <= 2_500 &&
                                right.rank <= 2_500 &&
                                editExtra <= 2.4f &&
                                (!hasFuzzy || hasBigram)
                            )
                        )
                    push(
                        styleCandidate(rawWord, phrase),
                        TapSuggestion.Kind.SPLIT,
                        3.6f + spatialCost + fuzzySplitOverhead + editExtra + (if (bothFuzzy) 0.5f else 0f) + ungrammaticalFuzzyPenalty + rareUngrammaticalPenalty + pairCost,
                        autoOk,
                        false,
                    )
                }
            }
        }

        // A letter above Space pressed instead of Space + compound 1-key slip ("inbthe" -> "in the", "oiecebof" -> "piece of", "sayvrude" -> "say rude")
        val spaceNeighbors = ctx.cal.geometry.spaceNeighbors
        for (i in 1 until lower.length - 1) {
            val mid = lower[i]
            if (mid !in spaceNeighbors) continue
            val leftMatches = fuzzyWords(lower.substring(0, i), maxRank = 3_000, limit = 2)
            if (leftMatches.isEmpty()) continue
            val rightMatches = fuzzyWords(lower.substring(i + 1), maxRank = 3_000, limit = 3)
            if (rightMatches.isEmpty()) continue
            // Scored against the centers' own geometry and Space reach, so a concurrent layout switch cannot mix two layouts.
            val evidence = missedSpaceEvidence(mid, if (hasTapPoints) tapPoints!![i] else null, ctx.cal)
            val isLowSpaceHit = evidence.isLow
            for ((left, leftEdit) in leftMatches) {
                for ((right, rightEdit) in rightMatches) {
                    if (leftEdit > 0.2f && rightEdit > 0.2f) continue
                    if ((left.lower.length == 1 && right.rank > 2_500) ||
                        (right.lower.length == 1 && left.rank > 2_500)
                    ) {
                        continue
                    }
                    val pairCost = pairPhraseScore(left, right, ctx)
                    val phrase = "${left.splitDisplay} ${right.splitDisplay}"
                    val editExtra = leftEdit + rightEdit
                    val hasFuzzy = editExtra > 0.2f
                    val hasBigram = (left.wordId >= 0 && right.wordId >= 0 && bigrams.lookupHalfBits(left.wordId, right.wordId) > 0) ||
                        ctx.personal.bigramBoostBits(left.lower, right.lower) > 0f
                    val fuzzySplitOverhead = if (hasFuzzy) 1.0f else 0f
                    val ungrammaticalFuzzyPenalty = if (hasFuzzy && !hasBigram) 1.35f else 0f
                    val ungrammaticalNeighborPenalty = if (!hasBigram && !isLowSpaceHit) 1.45f else 0f
                    val rareUngrammaticalPenalty = if (!hasBigram && maxOf(left.rank, right.rank) > 12_000) 2.2f else 0f
                    val spatialCost = splitSpatialCost(left.lower, right.lower, i + 1)
                    val exactSpaceSplit = !hasFuzzy &&
                        left.rank <= 8_000 &&
                        right.rank <= 8_000 &&
                        (isLowSpaceHit || (left.lower.length >= 3 && right.lower.length >= 3))
                    // Replacing a typed letter commits on its own only when the press itself supports Space.
                    val autoOk = evidence.supportsAutoCommit && (
                        exactSpaceSplit || (
                            left.rank <= 2_500 &&
                                right.rank <= 2_500 &&
                                editExtra <= 2.4f &&
                                (!hasFuzzy || hasBigram)
                            )
                        )
                    push(
                        styleCandidate(rawWord, phrase),
                        TapSuggestion.Kind.SPLIT,
                        3.8f + spatialCost + evidence.cost + fuzzySplitOverhead + editExtra + ungrammaticalFuzzyPenalty + ungrammaticalNeighborPenalty + rareUngrammaticalPenalty + pairCost,
                        autoOk,
                        false,
                    )
                }
            }
        }
    }

    /**
     * How a press on a letter above Space reads as a missed Space, as a cost added to the split.
     * [isLow]: it landed in the lower, Space-facing part of its key ([LOW_PRESS_BONUS] off).
     * [reachCost]: zero within [SPACE_REACH_FREE_SIGMAS] of where Space presses land on this layout
     * and height, then the Gaussian log-likelihood beyond; [reachMeasured] when that comes from this
     * layout's measured [TouchCalibration.SpaceReach], otherwise from the Space key's own span (the
     * presses' place on it unknown, so taken as spread evenly over it).
     */
    private class MissedSpaceEvidence(val isLow: Boolean, val reachCost: Float, val reachMeasured: Boolean) {
        val cost: Float get() = reachCost - if (isLow) LOW_PRESS_BONUS else 0f

        // An unmeasured reach cannot tell which letters Space presses reach, so only a low press commits.
        val supportsAutoCommit: Boolean get() = reachCost == 0f && (reachMeasured || isLow)
    }

    private fun missedSpaceEvidence(letter: Char, press: SwipePoint?, cal: CalibratedKeyCenters): MissedSpaceEvidence {
        val idx = letter - 'a'
        val g = cal.geometry
        val measured = cal.spaceReach.isReady
        val (meanX, stdX) = if (measured) {
            cal.spaceReach.meanX to cal.spaceReach.stdX
        } else {
            val left = g.spaceBelowX[2 * idx]
            val right = g.spaceBelowX[2 * idx + 1]
            (left + right) / 2f to (right - left) / sqrt(12f)
        }
        // Without a press position, the key's center stands in for it.
        val x = press?.x ?: cal.keyX[idx]
        val z = abs(x - meanX) / maxOf(stdX, TYPICAL_PRESS_STD_X)
        val reachCost = if (z > SPACE_REACH_FREE_SIGMAS) 0.5f * (z * z - SPACE_REACH_FREE_SIGMAS * SPACE_REACH_FREE_SIGMAS) else 0f
        return MissedSpaceEvidence(
            isLow = press != null && g.isLowOnKey(letter, press.y),
            reachCost = reachCost,
            reachMeasured = measured,
        )
    }

    private fun pairPhraseScore(left: LexEntry, right: LexEntry, ctx: ScoreCtx): Float {
        val leftCost = lmBits(left.rank, left.wordId, left.lower, ctx)
        val rightCost = lmBitsForPrev(right.rank, right.wordId, right.lower, left.wordId, left.lower, ctx)
        return (leftCost + rightCost) * 0.56f
    }

    private fun addPrefixCompletions(
        rawWord: String,
        lower: String,
        tapPoints: List<SwipePoint?>?,
        ctx: ScoreCtx,
        isKnownWord: Boolean,
        overlay: UserOverlay,
        recentContextWords: Set<String>,
        isMidSentenceExplicitCap: Boolean,
        push: (String, TapSuggestion.Kind, Float, Boolean, Boolean) -> Unit,
        pushContact: (String, TapSuggestion.Kind, Float, Boolean) -> Unit,
    ) {
        var hits = 0
        fun collectPrefix(prefix: String, extraPenalty: Float, maxRank: Int = Int.MAX_VALUE) {
            val pLen = prefix.length
            if (pLen == 0) return
            val firstChar = prefix[0]
            if (firstChar !in 'a'..'z') return
            val firstIdx = firstChar - 'a'
            if (pLen == 1) {
                val bucket = byFirstLetter[firstIdx]
                val limit = minOf(bucket.size, 500)
                for (i in 0 until limit) {
                    val entry = bucket[i]
                    if (entry.rank > maxRank) break
                    if (entry.lower == lower) continue
                    val extraLen = (entry.lower.length - 1).coerceAtLeast(1)
                    val cacheBonus = if (entry.lower in recentContextWords) CONTEXT_CACHE_BONUS else 0f
                    val score = lmBits(entry.rank, entry.wordId, entry.lower, ctx) + 0.22f * extraLen + 1.6f + extraPenalty - cacheBonus
                    push(styleCandidate(rawWord, entry.display), TapSuggestion.Kind.COMPLETION, score, false, false)
                    hits++
                }
                return
            }
            val secondChar = prefix[1]
            if (secondChar in 'a'..'z') {
                val bucket = byFirstTwoLetters[firstIdx * 26 + (secondChar - 'a')]
                if (pLen == 2) {
                    val limit = minOf(bucket.size, 120)
                    for (i in 0 until limit) {
                        val entry = bucket[i]
                        if (entry.rank > maxRank) break
                        if (entry.lower == lower) continue
                        val extraLen = (entry.lower.length - 2).coerceAtLeast(1)
                        val cacheBonus = if (entry.lower in recentContextWords) CONTEXT_CACHE_BONUS else 0f
                        val score = lmBits(entry.rank, entry.wordId, entry.lower, ctx) + 0.22f * extraLen + 1.6f + extraPenalty - cacheBonus
                        push(styleCandidate(rawWord, entry.display), TapSuggestion.Kind.COMPLETION, score, false, false)
                        hits++
                    }
                    return
                }
                val thirdChar = prefix[2]
                var matched = 0
                for (entry in bucket) {
                    if (entry.rank > maxRank) break
                    val w = entry.lower
                    if (w.length < pLen || w[2] != thirdChar || !w.startsWith(prefix)) continue
                    matched++
                    if (w != lower) {
                        val extraLen = (w.length - pLen).coerceAtLeast(1)
                        val cacheBonus = if (w in recentContextWords) CONTEXT_CACHE_BONUS else 0f
                        val score = lmBits(entry.rank, entry.wordId, w, ctx) + 0.22f * extraLen + 1.6f + extraPenalty - cacheBonus
                        push(styleCandidate(rawWord, entry.display), TapSuggestion.Kind.COMPLETION, score, false, false)
                        hits++
                    }
                    if (matched >= 120) break
                }
                return
            }
            val bucket = byFirstLetter[firstIdx]
            var matched = 0
            for (entry in bucket) {
                if (entry.rank > maxRank) break
                if (!entry.lower.startsWith(prefix)) continue
                matched++
                if (entry.lower != lower) {
                    val extraLen = (entry.lower.length - pLen).coerceAtLeast(1)
                    val cacheBonus = if (entry.lower in recentContextWords) CONTEXT_CACHE_BONUS else 0f
                    val score = lmBits(entry.rank, entry.wordId, entry.lower, ctx) + 0.22f * extraLen + 1.6f + extraPenalty - cacheBonus
                    push(styleCandidate(rawWord, entry.display), TapSuggestion.Kind.COMPLETION, score, false, false)
                    hits++
                }
                if (matched >= 120) break
            }
        }

        collectPrefix(lower, extraPenalty = 0f)

        // Unlimited merged/superkey prefix completions via (group[c0] x group[c1]) buckets
        // (e.g. "[z·x]er" -> "zero", "[j·q·x·z]ui" -> "quick", "[w·e][g·v][w·e]r" -> "everything").
        val geom = ctx.cal.geometry
        if (geom.hasMergedKeys && lower.length in 2..12 && lower.any { geom.isMergedChar(it) }) {
            val mergedMaxRank = when {
                lower.length <= 2 -> 4_000
                lower.length == 3 -> 12_000
                else -> 25_000
            }
            val g0 = geom.mergedGroupOf(lower[0])
            val g1 = geom.mergedGroupOf(lower[1])
            for (a in g0) {
                if (a !in 'a'..'z') continue
                val rowOff = (a - 'a') * 26
                for (b in g1) {
                    if (b !in 'a'..'z') continue
                    val bucket = byFirstTwoLetters[rowOff + (b - 'a')]
                    var matched = 0
                    for (entry in bucket) {
                        if (entry.rank > mergedMaxRank) {
                            val allowExtendedOrName = (entry.isPersonName || entry.rank == EXTENDED_HUNSPELL_RANK) &&
                                lower.length >= 4
                            if (!allowExtendedOrName) continue
                        }
                        val w = entry.lower
                        if (w.length <= lower.length || entry.isNoSuggest) continue
                        if (!matchesMergedRest(w, lower, geom)) continue
                        matched++
                        val extraLen = (w.length - lower.length).coerceAtLeast(1)
                        val cacheBonus = if (w in recentContextWords) CONTEXT_CACHE_BONUS else 0f
                        val score = lmBits(entry.rank, entry.wordId, w, ctx) + 0.22f * extraLen + 1.65f - cacheBonus
                        push(styleCandidate(rawWord, entry.display), TapSuggestion.Kind.COMPLETION, score, false, false)
                        hits++
                        if (matched >= 32) break
                    }
                }
            }
        }

        // Document-cache boost ONLY for verified lexicon/custom words (Issue 02: never promote unresolved typos).
        for (ctxWord in recentContextWords) {
            if (ctxWord == lower || !ctxWord.startsWith(lower)) continue
            if (ctxWord in overlay.ignoredLower) continue
            val customDisp = overlay.customLowerToDisplay[ctxWord]
            val entry = entryByLower[ctxWord]
            if (customDisp == null && (entry == null || entry.isNoSuggest)) continue
            val rank = entry?.rank ?: 2500
            val wid = entry?.wordId ?: -1
            val disp = customDisp ?: entry!!.display
            val extraLen = (ctxWord.length - lower.length).coerceAtLeast(1)
            val score = lmBits(rank, wid, ctxWord, ctx) + 0.22f * extraLen + 1.6f - CONTEXT_CACHE_BONUS
            push(styleCandidate(rawWord, disp), TapSuggestion.Kind.COMPLETION, score, false, false)
            hits++
        }

        // Both explicit and inferred words support literal and merged prefixes.
        fun personalPrefix(word: String): Boolean = word.length > lower.length &&
            (word.startsWith(lower) || (geom.hasMergedKeys && lower.length >= 2 && matchesMergedWord(word.substring(0, lower.length), lower, geom)))
        for (word in ctx.personal.learnedWords) {
            if (!personalPrefix(word) || word in overlay.ignoredLower || word in overlay.customLowerToDisplay ||
                word in overlay.contactLettersToDisplay
            ) continue
            val disp = ctx.personal.displayForLearnedWord(word) ?: word
            val score = lmBits(EXTENDED_HUNSPELL_RANK, -1, word, ctx) + 0.22f * (word.length - lower.length) + 1.6f
            push(styleCandidate(rawWord, disp), TapSuggestion.Kind.COMPLETION, score, false, false)
            hits++
        }
        for ((cLow, cDisp) in overlay.customLowerToDisplay) {
            if (personalPrefix(cLow)) {
                val score = lmBits(CUSTOM_WORD_RANK, -1, cLow, ctx) + 0.22f * (cLow.length - lower.length) + 1.4f
                push(styleCandidate(rawWord, cDisp), TapSuggestion.Kind.COMPLETION, score, false, false)
                hits++
            }
        }

        // Synced personal contact name prefix completions (exact prefix or merged-key prefix >= 3)
        if (overlay.contactLettersToDisplay.isNotEmpty() && lower.length >= 2) {
            for ((cLetters, cDisp) in overlay.contactLettersToDisplay) {
                if (cLetters.length <= lower.length) continue
                val lex = entryByLower[cLetters]
                if (!isMidSentenceExplicitCap && lex != null && !lex.isPersonName) continue
                val directMatch = cLetters.startsWith(lower)
                val mergedMatch = !directMatch && geom.hasMergedKeys && lower.length >= 3 &&
                    matchesMergedWord(cLetters.substring(0, lower.length), lower, geom)
                if (!directMatch && !mergedMatch) continue
                val extraLen = (cLetters.length - lower.length).coerceAtLeast(1)
                val cacheBonus = if (cLetters in recentContextWords) CONTEXT_CACHE_BONUS else 0f
                val score = lmBits(CONTACT_NAME_RANK, -1, cLetters, ctx) + 0.22f * extraLen + 1.6f - cacheBonus
                pushContact(styleCandidate(rawWord, cDisp), TapSuggestion.Kind.COMPLETION, score, false)
                hits++
            }
        }

        // Keyboard-neighbor & edit-1 fuzzy prefix completion when an unknown typed prefix has zero exact hits
        // (e.g. "hapoen" -> "happening", "ripoe" -> "ripped", "lwt" -> "later").
        if (!isKnownWord && hits == 0 && lower.length in 3..10) {
            val rankCap = if (lower.length == 3) 3_500 else 15_000
            val spatialScaleOffset = if (tapPoints != null) 0.75f else 0f
            val subProbes = LinkedHashMap<String, Float>(24)
            val chars = lower.toCharArray()
            for (pos in chars.indices) {
                val orig = chars[pos]
                if (orig !in 'a'..'z') continue
                val pt = tapPoints?.getOrNull(pos)
                val qx = pt?.x ?: ctx.cal.keyX[orig - 'a']
                val qy = pt?.y ?: ctx.cal.keyY[orig - 'a']
                val geom = ctx.cal.geometry
                val near = geom.nearestKeyIndices(qx, qy, maxRadius = 1.45f, maxCount = 4)
                for (kIdx in near) {
                    val sub = ('a'.code + kIdx).toChar()
                    if (sub == orig) continue
                    val kd = geom.distance(orig, sub)
                    if (kd > 1.45f) continue
                    chars[pos] = sub
                    val probe = String(chars)
                    val conf = ctx.personal.substitutionCostDiscount(orig, sub)
                    val pen = (2.25f + 0.75f * kd - conf).coerceAtLeast(1.5f) + spatialScaleOffset
                    val prev = subProbes[probe]
                    if (prev == null || pen < prev) subProbes[probe] = pen
                }
                chars[pos] = orig
            }
            for ((probe, pen) in subProbes) {
                collectPrefix(probe, extraPenalty = pen, maxRank = rankCap)
            }

            if (lower.length >= 4) {
                val editProbes = LinkedHashSet<String>(16)
                for (pos in 1 until lower.length) {
                    editProbes.add(lower.substring(0, pos) + lower.substring(pos + 1))
                }
                for (i in 1 until lower.length - 1) {
                    if (lower[i] != lower[i + 1]) {
                        editProbes.add(lower.substring(0, i) + lower[i + 1] + lower[i] + lower.substring(i + 2))
                    }
                }
                for (pos in 2..lower.length) {
                    val pre = lower.substring(0, pos)
                    val post = lower.substring(pos)
                    for (vowel in charArrayOf('a', 'e', 'i', 'o', 'u')) {
                        editProbes.add(pre + vowel + post)
                    }
                }
                for (probe in editProbes) {
                    if (probe !in subProbes) {
                        collectPrefix(probe, extraPenalty = 3.2f + spatialScaleOffset, maxRank = rankCap)
                    }
                }
            }
        }
    }

    private fun lmBits(rank: Int, wordId: Int, wordLower: String, ctx: ScoreCtx): Float =
        lmBitsForPrev(rank, wordId, wordLower, ctx.prevId, ctx.prevNorm, ctx)

    private fun lmBitsForPrev(
        rank: Int,
        wordId: Int,
        wordLower: String,
        prevId: Int,
        prevNorm: String?,
        ctx: ScoreCtx,
    ): Float {
        val uni = (ln((rank + 10).toDouble()) / LN2).toFloat()
        val staticBits = if (prevId >= 0 && wordId >= 0) {
            val q = bigrams.lookupHalfBits(prevId, wordId)
            if (q > 0) q * 0.5f else uni + 3.5f
        } else {
            uni + (if (prevId >= 0) 3.5f else 0f)
        }
        val personalUni = ctx.personal.unigramBoostBits(wordLower)
        val personalBi = ctx.personal.bigramBoostBits(prevNorm, wordLower)
        val docCtx = if (ctx.recentContextWords.isNotEmpty() && wordLower in ctx.recentContextWords) {
            DOCUMENT_CONTEXT_CORR_BONUS
        } else {
            0f
        }
        val properNounPen = if (entryByLower[wordLower]?.isProperNoun == true) PROPER_NOUN_PRIOR_PENALTY else 0f
        return staticBits * 0.45f + properNounPen - personalUni - personalBi - docCtx
    }

    /** The lexicon's own key for the word [key] spells (`obrien` for `o'brien`), else [key]. */
    private fun wordIdentity(key: String): String = entryByLower[key]?.lower ?: key

    /**
     * The user's own spelling of a word keyed [shown] and [word]: a custom word under either key, else
     * a contact when no ordinary lexicon word has those letters (the contact paths' collision rule),
     * else null.
     */
    private fun savedSpelling(shown: String, word: String, overlay: UserOverlay): String? {
        overlay.customLowerToDisplay[shown]?.let { return it }
        overlay.customLowerToDisplay[word]?.let { return it }
        fun contact(key: String): String? {
            val display = overlay.contactLowerToDisplay[key] ?: overlay.contactLettersToDisplay[key] ?: return null
            val lex = entryByLower[key]
            return display.takeIf { lex == null || lex.isPersonName }
        }
        return contact(shown) ?: contact(word)
    }

    private fun styleCandidate(input: String, candidate: String): String {
        var out = candidate
        if (input.isNotEmpty() && input[0].isUpperCase()) {
            val isAllCaps = input.count { it.isLetter() } >= 2 && input.none { it.isLetter() && it.isLowerCase() }
            if (isAllCaps && !out.startsWith("I'") && out != "I") {
                out = out.uppercase(Locale.US)
            } else if (out.isNotEmpty() && out[0].isLowerCase()) {
                out = out[0].uppercaseChar() + out.substring(1)
            }
        }
        if (input.indexOf('\u2019') >= 0) {
            out = out.replace('\'', '\u2019')
        }
        return out
    }

    companion object {
        private const val MAX_SPATIAL_LEN = 20

        // Edit penalties of tapAlignedEditCost, on top of the taps' distance cost. A slip costs half the
        // slip search's two-slip penalty (2.75), so two aligned slips cost what that search charges.
        // Extra presses, missed letters and swaps keep the fixed costs this search charged before
        // alignment; extra presses and swaps keep the 1.2 they paid with taps. Replays on the
        // 2026-12-22 corpus: a lower swap cost or 1.2 more per missed letter fixed fewer real typos.
        private const val ALIGNED_SLIP_COST = 1.375f
        private const val EXTRA_PRESS_DOUBLED_COST = 3.3f
        private const val EXTRA_PRESS_NEAR_COST = 3.8f
        private const val EXTRA_PRESS_FAR_COST = 4.5f
        private const val MISSED_LETTER_DOUBLED_COST = 2.4f
        private const val MISSED_LETTER_NEAR_COST = 3.0f
        private const val MISSED_LETTER_FAR_COST = 3.9f
        private const val SWAPPED_PRESSES_COST = 3.6f
        private const val REAL_WORD_COMMON_RANK = 4_000
        private const val EXACT_SPLIT_MAX_RANK = 30_000
        private const val CUSTOM_WORD_RANK = 800
        private const val CONTACT_NAME_RANK = 1_500
        private const val GRAMMAR_TIE_MARGIN_BITS = 3.6f
        // One thumb press's horizontal scatter, in canonical key widths; narrower measured spreads count as this.
        private const val TYPICAL_PRESS_STD_X = 0.30f
        // Every accepted letter-for-Space fix on a measured layout (20, the farthest at 3.05) landed within
        // 3.5 standard deviations of that layout's Space presses (docs/issues/04).
        private const val SPACE_REACH_FREE_SIGMAS = 3.5f
        private const val LOW_PRESS_BONUS = 1.0f
        private const val CONTEXT_CACHE_BONUS = 4.2f
        private const val DOCUMENT_CONTEXT_CORR_BONUS = 1.45f
        private const val PROPER_NOUN_PRIOR_PENALTY = 1.1f
        private val LN2 = ln(2.0)

        internal fun letterBitmask(s: String): Int {
            var m = 0
            for (i in 0 until s.length) {
                val c = s[i]
                if (c in 'a'..'z') {
                    m = m or (1 shl (c - 'a'))
                }
            }
            return m
        }

        /** True when [a] and [b] press the same keys the same number of times, in any order. */
        private fun sameKeyCounts(a: String, b: String, counts: IntArray, geom: KeyGeometry): Boolean {
            if (a.length != b.length) return false
            for (i in 0 until a.length) {
                counts[geom.keyIndexOf(a[i])]++
                counts[geom.keyIndexOf(b[i])]--
            }
            var same = true
            for (i in 0 until a.length) {
                val ia = geom.keyIndexOf(a[i])
                val ib = geom.keyIndexOf(b[i])
                if (counts[ia] != 0 || counts[ib] != 0) same = false
                counts[ia] = 0
                counts[ib] = 0
            }
            return same
        }

        internal fun osaDistanceMax2(a: String, b: String): Int {
            val n = b.length
            val r0 = IntArray(n + 4)
            val r1 = IntArray(n + 4)
            val r2 = IntArray(n + 4)
            return osaDistanceMax2(a, b, r0, r1, r2, keys = null)
        }

        /**
         * Exact Optimal String Alignment distance capped at 3 (meaning >= 3), using a
         * zero-allocation banded rolling DP. Any path of total OSA cost <= 2 stays within |i - j| <= 2.
         * With [keys], it counts key presses ([KeyGeometry.sameKey]: two letters on one merged key are
         * one press); without, letters.
         */
        private fun osaDistanceMax2(
            a: String,
            b: String,
            r0: IntArray,
            r1: IntArray,
            r2: IntArray,
            keys: KeyGeometry?,
        ): Int {
            val m = a.length
            val n = b.length
            if (m == 0) return minOf(n, 3)
            if (n == 0) return minOf(m, 3)
            if (abs(m - n) > 2) return 3
            if (a == b) return 0

            var p2 = r0
            var p1 = r1
            var cur = r2

            val initEnd = minOf(n, 2)
            for (j in 0..initEnd) {
                p1[j] = j
            }
            if (n >= 3) p1[3] = 3

            for (i in 1..m) {
                val jStart = maxOf(1, i - 2)
                val jEnd = minOf(n, i + 2)
                cur[jStart - 1] = if (jStart == 1) minOf(i, 3) else 3
                if (i + 2 <= n) p1[i + 2] = 3

                var rowMin = 3
                val ai = a[i - 1]
                for (j in jStart..jEnd) {
                    val bj = b[j - 1]
                    var v = p1[j - 1] + (if (samePress(ai, bj, keys)) 0 else 1)
                    val del = p1[j] + 1
                    if (del < v) v = del
                    val ins = cur[j - 1] + 1
                    if (ins < v) v = ins
                    if (i >= 2 && j >= 2 && samePress(ai, b[j - 2], keys) && samePress(a[i - 2], bj, keys)) {
                        val trans = p2[j - 2] + 1
                        if (trans < v) v = trans
                    }
                    if (v > 3) v = 3
                    cur[j] = v
                    if (v < rowMin) rowMin = v
                }
                if (rowMin > 2) return 3

                val tmp = p2
                p2 = p1
                p1 = cur
                cur = tmp
            }

            return p1[n]
        }

        private fun samePress(a: Char, b: Char, keys: KeyGeometry?): Boolean = a == b || (keys != null && keys.sameKey(a, b))

        private val CONTEXT_STOPWORDS = hashSetOf(
            "to", "of", "in", "on", "at", "by", "as", "is", "it", "be",
            "or", "an", "so", "my", "we", "he", "do", "no", "if", "up",
            "the", "and", "for", "that", "with", "this", "from", "have", "but", "not",
            "you", "all", "can", "had", "her", "was", "one", "our", "out", "are",
            "his", "they", "were", "been", "has", "into", "over", "than", "then", "them",
            "when", "what", "will", "would", "there", "their", "about", "which", "could", "other",
            "after", "first", "never", "before", "just", "more", "some", "very", "also", "only",
            "even", "she", "end",
        )

        private val PREV_CONTRACTION_CUES = hashSetOf(
            "think", "know", "hope", "believe", "guess", "suppose", "assume", "feel", "find",
            "say", "said", "told", "sure", "bet", "maybe", "probably", "actually", "hopefully",
            "honestly", "yes", "yeah", "no", "ok", "okay", "if", "because", "since", "though",
            "although", "that", "wish", "glad", "mean", "heard", "realize", "promise", "so",
            "but", "and", "or", "now", "then", "wait", "til", "until", "tomorrow", "later", "soon",
        )

        private val PREV_LITERAL_CUES = hashSetOf(
            "in", "for", "of", "on", "at", "by", "from", "into", "with", "over",
            "under", "without", "through", "via", "despite", "against", "as",
            "very", "quite", "felt", "feeling", "user", "photo", "your", "the", "a", "an",
        )

        private val PREV_WERE_LITERAL_CUES = hashSetOf(
            "we", "they", "you", "there", "who", "which", "all", "both",
            "many", "some", "few", "these", "those", "people", "things",
        )

        private val PREV_WELL_LITERAL_CUES = hashSetOf(
            "as", "very", "pretty", "quite", "so", "too", "really", "super", "fairly",
            "how", "the", "a", "an", "do", "does", "did", "doing", "done",
            "go", "goes", "went", "gone", "going", "work", "works", "worked", "working",
            "feel", "feels", "felt", "feeling", "know", "knows", "knew", "known",
            "fit", "fits", "play", "plays", "played", "sleep", "slept", "written", "made",
        )

        private val PREV_WELL_CONTRACTION_CUES = hashSetOf(
            "tomorrow", "later", "soon", "tonight", "hopefully", "maybe", "then",
            "otherwise", "if", "unless", "once", "when", "until", "til",
            "think", "hope", "bet", "guess", "sure",
        )

        private val PREV_ILL_LITERAL_CUES = hashSetOf(
            "am", "is", "was", "were", "be", "been", "being", "feel", "feels", "felt", "feeling",
            "become", "became", "get", "got", "getting", "fall", "fell", "fallen",
            "very", "quite", "too", "extremely", "severely", "mentally", "terminally",
            "critically", "chronically", "physically", "seriously", "the", "an", "a", "my", "your",
        )

        private val PREV_ID_LITERAL_CUES = hashSetOf(
            "the", "a", "an", "my", "your", "his", "her", "our", "their", "this",
            "each", "every", "any", "no", "same", "new", "old", "valid", "fake", "real",
            "unique", "user", "photo", "caller", "face", "touch", "session", "message",
            "event", "account", "tax", "student", "state", "gov", "government", "apple",
            "google", "device", "layout", "card", "number", "by", "with", "for", "of",
        )

        private val PREV_LETS_LITERAL_CUES = hashSetOf(
            "he", "she", "it", "this", "that", "which", "who", "what",
        )

        private val PREV_YOU_OBJECT_CUES = hashSetOf(
            "to", "for", "with", "of", "from", "at", "about", "by", "on", "without", "against",
            "thank", "thanks", "tell", "told", "see", "saw", "give", "gave", "ask", "asked",
            "help", "helped", "miss", "missed", "love", "loved", "meet", "met", "call", "called",
            "text", "email", "send", "sent", "show", "showed", "let", "are", "were",
            "hate", "need", "want", "believe", "trust", "watch", "hear", "heard", "wish",
            "remind", "join", "visit", "follow",
        )

        /**
         * Non-negative context penalties `(literalPenalty, contractionPenalty)` for ambiguous
         * apostrophe-stripped words (`its`/`it's`, `ill`/`I'll`, `id`/`I'd`, `were`/`we're`,
         * `well`/`we'll`, `lets`/`let's`, ...). Strictly penalizing the disfavored form (never
         * subsidizing below 0) prevents a contraction from stealing unrelated merged-key rivals
         * like `"if"` vs `"I'd"` on `d·f·b`.
         */
        private fun ambiguousContractionContextDelta(literalKey: String, prevNorm: String?): Pair<Float, Float> =
            when (literalKey) {
                "its" -> when {
                    prevNorm != null && prevNorm in PREV_LITERAL_CUES -> -1.4f to 2.2f
                    prevNorm == null || prevNorm in PREV_CONTRACTION_CUES || prevNorm == "like" -> 1.2f to -1.2f
                    else -> 0f to 0f
                }
                "ill" -> when {
                    prevNorm != null && prevNorm in PREV_ILL_LITERAL_CUES -> -1.6f to 2.4f
                    else -> 1.0f to -0.8f
                }
                "id" -> when {
                    prevNorm != null && prevNorm in PREV_ID_LITERAL_CUES -> -1.6f to 2.4f
                    prevNorm != null && prevNorm in PREV_CONTRACTION_CUES -> 1.2f to -0.7f
                    else -> 1.4f to 0f
                }
                "lets" -> when {
                    prevNorm != null && prevNorm in PREV_LETS_LITERAL_CUES -> -1.6f to 2.4f
                    else -> 1.0f to -1.0f
                }
                "were" -> when {
                    prevNorm != null && prevNorm in PREV_WERE_LITERAL_CUES -> -1.6f to 2.0f
                    prevNorm == null || prevNorm in PREV_CONTRACTION_CUES -> 1.2f to -1.2f
                    else -> 0f to 0f
                }
                "well" -> when {
                    prevNorm != null && prevNorm in PREV_WELL_LITERAL_CUES -> -1.6f to 2.0f
                    prevNorm != null && prevNorm in PREV_WELL_CONTRACTION_CUES -> 1.0f to -1.2f
                    else -> 0f to 0f
                }
                else -> when {
                    prevNorm != null && prevNorm in PREV_CONTRACTION_CUES -> 1.0f to -1.2f
                    prevNorm != null && prevNorm in PREV_LITERAL_CUES -> -1.4f to 1.2f
                    else -> 0f to 0f
                }
            }

        private val AMBIGUOUS_CONTRACTIONS: Map<String, ContractionSpec> by lazy {
            listOf(
                "its", "ill", "id", "were", "well", "lets", "wheres", "shed", "wed", "hell",
            ).mapNotNull { key ->
                LexiconConstants.CONTRACTION_BY_LETTERS[key]?.let { key to it }
            }.toMap()
        }

        fun isAmbiguousContractionWord(word: String): Boolean {
            val norm = word.replace('\u2019', '\'').lowercase(Locale.US)
            return norm in AMBIGUOUS_CONTRACTIONS || norm.replace("'", "") in AMBIGUOUS_CONTRACTIONS
        }

        private val CURATED_AUTO_MAP: Map<String, String> by lazy {
            buildMap {
                for (spec in LexiconConstants.CONTRACTIONS) {
                    if (spec.letters in LexiconConstants.SKIP_STRIPPED ||
                        spec.letters == "cant" ||
                        spec.letters == "wont"
                    ) {
                        put(spec.letters, spec.display)
                    }
                }
                // Classic McPhee COMMON_TYPOS
            put("teh", "the")
            put("hte", "the")
            put("taht", "that")
            put("thsi", "this")
            put("tihs", "this")
            put("adn", "and")
            put("jsut", "just")
            put("waht", "what")
            put("wiht", "with")
            put("thier", "their")
            put("woudl", "would")
            put("coudl", "could")
            put("shoudl", "should")
            put("beleive", "believe")
            put("untill", "until")
            put("wierd", "weird")
            put("becuase", "because")
            put("tommorow", "tomorrow")
            put("tommorrow", "tomorrow")
            put("recieve", "receive")
            put("recieved", "received")
            put("recieving", "receiving")
            put("speling", "spelling")
            put("writting", "writing")
            put("canot", "cannot")
            put("definately", "definitely")
            put("goverment", "government")
            put("mispelled", "misspelled")
            put("somthing", "something")
            put("pleae", "please")
            put("yuor", "your")
            put("hteir", "their")
            put("seperate", "separate")
            put("occured", "occurred")
            put("accomodate", "accommodate")
            put("alot", "a lot")
            // Mobile high-frequency slips (strictly non-words)
            put("tht", "that")
            put("nad", "and")
            put("yuo", "you")
            put("abotu", "about")
            put("ahve", "have")
            put("hvae", "have")
            put("cna", "can")
            put("wnat", "want")
            put("knwo", "know")
            put("lkie", "like")
            put("tme", "time")
            }
        }

        private fun isWordChar(ch: Char): Boolean =
            (ch in 'a'..'z') || (ch in 'A'..'Z') || ch == '\'' || ch == '\u2019'

        /** The longest run of word characters [extractActiveWord] calls a word. */
        const val MAX_ACTIVE_WORD_CHARS = 24

        /** Where the run of word characters that ends [text] starts ([text]'s length when none does). */
        fun wordRunStart(text: CharSequence): Int {
            var start = text.length
            while (start > 0 && isWordChar(text[start - 1])) start--
            return start
        }

        /** A digit or `_` touching a run of word characters makes the run part of a token such as `1990s`. */
        fun joinsRunToToken(ch: Char): Boolean = ch.isDigit() || ch == '_'

        /**
         * Extracts the word touched by the cursor, including mid-word edits (Issue 11: e.g.
         * `"ragibf|s"` -> full word `"ragibfs"` with `charsBeforeCursor=6, charsAfterCursor=1`),
         * while still excluding identifiers and alphanumeric tokens.
         */
        fun extractActiveWord(
            textBeforeCursor: String,
            textAfterCursor: String,
            formIndex: PersonalFormIndex? = null,
        ): ActiveWordSlice? {
            if (formIndex != null && !formIndex.isEmpty && textBeforeCursor.isNotEmpty() &&
                textAfterCursor.firstOrNull()?.let { isWordChar(it) } != true
            ) {
                val punctForms = formIndex.punctuatedProtectedForms()
                    .sortedByDescending { it.length }
                for (form in punctForms) {
                    if (form.length > textBeforeCursor.length) continue
                    val startIdx = textBeforeCursor.length - form.length
                    val sliceText = textBeforeCursor.substring(startIdx)
                    if (PersonalFormIndex.styleNorm(sliceText) != PersonalFormIndex.styleNorm(form)) continue
                    if (startIdx > 0) {
                        val prevCh = textBeforeCursor[startIdx - 1]
                        if (prevCh.isLetterOrDigit() || prevCh == '_') continue
                        if (!form.startsWith("/") && prevCh == '/') continue
                        if (form.endsWith("'") && (prevCh == '\'' || prevCh == '\u2018')) continue
                    }
                    val prev = SwipeTextHelper.extractPreviousWord(textBeforeCursor.substring(0, startIdx))
                    return ActiveWordSlice(
                        word = sliceText,
                        previousWord = prev,
                        charsBeforeCursor = sliceText.length,
                        charsAfterCursor = 0,
                    )
                }
            }
            val start = wordRunStart(textBeforeCursor)
            val beforeLen = textBeforeCursor.length - start
            if (beforeLen == 0) return null

            var afterLen = 0
            while (afterLen < textAfterCursor.length && isWordChar(textAfterCursor[afterLen])) {
                afterLen++
            }
            if (beforeLen + afterLen > MAX_ACTIVE_WORD_CHARS) return null
            if (start > 0 && joinsRunToToken(textBeforeCursor[start - 1])) {
                return null
            }
            if (afterLen < textAfterCursor.length && joinsRunToToken(textAfterCursor[afterLen])) {
                return null
            }
            val word = if (afterLen == 0) {
                textBeforeCursor.substring(start)
            } else {
                textBeforeCursor.substring(start) + textAfterCursor.substring(0, afterLen)
            }
            if (word.none { it.isLetter() }) return null
            val prev = SwipeTextHelper.extractPreviousWord(textBeforeCursor.substring(0, start))
            return ActiveWordSlice(
                word = word,
                previousWord = prev,
                charsBeforeCursor = beforeLen,
                charsAfterCursor = afterLen,
            )
        }

        /**
         * Extracts distinct lowercase content words preceding the active word for document-cache boosting.
         */
        fun extractContextWords(textBeforeActiveWord: String): Set<String> {
            if (textBeforeActiveWord.isEmpty()) return emptySet()
            val out = LinkedHashSet<String>()
            var i = 0
            val len = textBeforeActiveWord.length
            while (i < len) {
                while (i < len && !isWordChar(textBeforeActiveWord[i])) i++
                val start = i
                while (i < len && isWordChar(textBeforeActiveWord[i])) i++
                if (i - start >= 2) {
                    val word = textBeforeActiveWord.substring(start, i)
                        .replace('\u2019', '\'')
                        .lowercase(Locale.US)
                    if (word.length >= 2 && word !in CONTEXT_STOPWORDS) {
                        out.add(word)
                    }
                }
            }
            return out
        }

        fun fromAssets(
            en30kText: String,
            bigramsText: String,
            lexiconFilter: LexiconFilter,
            commonNamesText: String = "",
        ): TapWordSuggester {
            val rawWords = LexiconConstants.parseWordList(en30kText)
            val bigrams = SwipeBigramTable.parse(bigramsText)
            val commonNames = if (commonNamesText.isEmpty()) emptyList() else LexiconConstants.parseCommonNames(commonNamesText)
            return fromParsed(rawWords, bigrams, lexiconFilter, commonNames)
        }

        fun fromParsed(
            rawWords: List<String>,
            bigrams: SwipeBigramTable,
            lexiconFilter: LexiconFilter,
            commonNames: List<String> = emptyList(),
        ): TapWordSuggester {
            val wordToId = HashMap<String, Int>(rawWords.size * 3 / 2)
            for (i in rawWords.indices) {
                wordToId[rawWords[i]] = i
            }

            val entryByLower = HashMap<String, LexEntry>(120_000)
            val lenBuckets = Array(MAX_SPATIAL_LEN + 1) { ArrayList<LexEntry>() }
            val firstLetterBuckets = Array(26) { ArrayList<LexEntry>(1500) }
            val firstTwoBuckets = Array(26 * 26) { ArrayList<LexEntry>() }

            fun registerEntry(entry: LexEntry) {
                if (entryByLower.putIfAbsent(entry.lower, entry) != null) return
                // NOSUGGEST words stay recognized when typed literally but never enter suggestion buckets.
                if (entry.isNoSuggest) return
                val lower = entry.lower
                val len = lower.length
                if (len == 0) return
                var asciiLetters = true
                var asciiOrApos = true
                for (k in 0 until len) {
                    val c = lower[k]
                    if (c !in 'a'..'z') {
                        asciiLetters = false
                        if (c != '\'') {
                            asciiOrApos = false
                            break
                        }
                    }
                }
                val first = lower[0]
                if (asciiOrApos && first in 'a'..'z') {
                    val fIdx = first - 'a'
                    firstLetterBuckets[fIdx].add(entry)
                    if (len >= 2) {
                        val second = lower[1]
                        if (second in 'a'..'z') {
                            firstTwoBuckets[fIdx * 26 + (second - 'a')].add(entry)
                        }
                    }
                }
                if (!entry.exactOnly && asciiLetters && len in 2..MAX_SPATIAL_LEN) {
                    lenBuckets[len].add(entry)
                }
            }

            registerEntry(LexEntry("a", "a", 4, wordToId["a"] ?: -1))
            registerEntry(LexEntry("i", "I", 10, wordToId["i"] ?: -1))

            for (spec in LexiconConstants.CONTRACTIONS) {
                val low = spec.display.lowercase(Locale.US)
                registerEntry(LexEntry(low, spec.display, spec.rank, wordToId[low] ?: wordToId[spec.letters] ?: -1))
            }

            lexiconFilter.forEachIndexedWord(rawWords, wordToId, commonNames, MAX_SPATIAL_LEN, includeLongLower = true) { word ->
                val entry = LexEntry(
                    lower = word.lower,
                    display = word.display,
                    rank = word.rank,
                    wordId = word.wordId,
                    isProperNoun = word.tier == LexiconWordTier.PROPER_NOUN,
                    isNoSuggest = word.tier == LexiconWordTier.NO_SUGGEST,
                    isPersonName = word.person,
                    isAlsoCommonName = word.alsoName,
                    exactOnly = word.exactOnly,
                    ambiguous = word.ambiguous,
                )
                registerEntry(entry)
                if (word.person && '\'' in word.display) {
                    entryByLower.putIfAbsent(word.display.lowercase(Locale.US), entry)
                }
            }

            val byLength = Array(MAX_SPATIAL_LEN + 1) { len ->
                val arr = lenBuckets[len].toTypedArray()
                Arrays.sort(arr) { a, b -> a.rank.compareTo(b.rank) }
                arr
            }
            val byFirstLetter = Array(26) { idx ->
                val arr = firstLetterBuckets[idx].toTypedArray()
                Arrays.sort(arr) { a, b -> a.rank.compareTo(b.rank) }
                arr
            }
            val emptyEntries = emptyArray<LexEntry>()
            val byFirstTwoLetters = Array(26 * 26) { idx ->
                val list = firstTwoBuckets[idx]
                if (list.isEmpty()) {
                    emptyEntries
                } else {
                    val arr = list.toTypedArray()
                    Arrays.sort(arr) { a, b -> a.rank.compareTo(b.rank) }
                    arr
                }
            }

            return TapWordSuggester(
                entryByLower = entryByLower,
                wordToId = wordToId,
                idToWord = rawWords.toTypedArray(),
                byLength = byLength,
                byFirstLetter = byFirstLetter,
                byFirstTwoLetters = byFirstTwoLetters,
                bigrams = bigrams,
                lexiconFilter = lexiconFilter,
            )
        }
    }
}
