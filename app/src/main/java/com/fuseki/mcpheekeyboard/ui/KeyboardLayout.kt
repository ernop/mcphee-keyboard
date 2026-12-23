package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry

object KeyCode {
    const val DELETE = -1
    const val ENTER = -2
    const val SPACE = -3
    const val SHIFT = -4
    const val SYMBOLS = -5
    const val LETTERS = -6
    const val FORWARD_DELETE = -8
    const val NAV = -9
    const val LEFT = -10
    const val RIGHT = -11
    const val UP = -12
    const val DOWN = -13
    const val WORD_LEFT = -14
    const val WORD_RIGHT = -15
    const val HOME = -16
    const val END = -17
    const val SELECT_TOGGLE = -18
    const val SELECT_ALL = -19
    const val CUT = -20
    const val COPY = -21
    const val PASTE = -22
    const val ERR_PREV = -23
    const val ERR_NEXT = -24
    const val DEL_WORD_BEFORE = -25
    const val DEL_WORD = -26
    const val DEL_WORD_AFTER = -27

    val REPEATING = setOf(DELETE, FORWARD_DELETE, LEFT, RIGHT, UP, DOWN, WORD_LEFT, WORD_RIGHT)
    val ARROWS = setOf(LEFT, RIGHT, UP, DOWN)
    val NAV_STRIP_CODES = setOf(LEFT, RIGHT, UP, DOWN, WORD_LEFT, WORD_RIGHT, HOME, END)
}

data class KeyDef(
    val label: String,
    val code: Int = label.firstOrNull()?.code ?: 0,
    val width: Float = 1f,
    val isSpecial: Boolean = false,
    val longPressChars: String = "",
    val isSpacer: Boolean = false,
    val flickHint: String = "",
    /** Explicit key code emitted when an arrow key is flicked outward (0 = flick disabled, independent of [flickHint]). */
    val flickActionCode: Int = 0,
    /**
     * When non-empty (e.g. `"qw"`, `"zx"`, `"jk"`, `"qz"`), this key represents a dual-letter
     * merged key that emits its primary character (`code.toChar()`) and lets `TapWordSuggester`
     * disambiguate between both letters at zero edit cost.
     */
    val mergedChars: String = "",
) {
    /** All lowercase ASCII letters represented by this key (1 for normal letters, 2 for merged keys). */
    fun representedLetters(): String = when {
        mergedChars.isNotEmpty() -> mergedChars.lowercase()
        !isSpecial && !isSpacer && label.length == 1 && label[0].lowercaseChar() in 'a'..'z' -> label.lowercase()
        else -> ""
    }

    val isLetterKey: Boolean
        get() = representedLetters().isNotEmpty()

    /** Primary ASCII character emitted on tap (lowercase). */
    val primaryLetter: Char?
        get() = when {
            mergedChars.isNotEmpty() -> code.toChar().lowercaseChar().takeIf { it in 'a'..'z' }
                ?: mergedChars.last().lowercaseChar()
            !isSpecial && !isSpacer && label.length == 1 && label[0].lowercaseChar() in 'a'..'z' ->
                label[0].lowercaseChar()
            else -> null
        }

    /**
     * Letters represented by a merged key in either layout order ([alphabetical] == false) or
     * sorted A-Z order ([alphabetical] == true). Single authoritative ordering shared by keycap
     * rendering and long-press popups.
     */
    fun orderedMergedChars(alphabetical: Boolean = false): String {
        if (mergedChars.isEmpty()) return ""
        val lower = mergedChars.lowercase()
        return if (alphabetical) lower.toCharArray().sorted().joinToString("") else lower
    }

    /**
     * Authoritative long-press popup options for this key:
     * - Merged keys expose ONLY the letters printed on the keycap, in exact keycap left-to-right
     *   reading order matching [orderedMergedChars] (no hidden digits or diacritics).
     * - Single keys expose their declared [longPressChars].
     */
    fun effectiveLongPressChars(alphabetical: Boolean = false): String = when {
        mergedChars.length >= 2 -> orderedMergedChars(alphabetical)
        else -> longPressChars
    }

    /**
     * Preferred under-thumb default index when the long-press popup opens:
     * - Merged keys default to the highest-frequency non-primary letter on the key (since plain
     *   tap already emits [primaryLetter]), keeping popup cell order strictly aligned with the keycap.
     * - Single keys default to index 0 (the corner hint character).
     */
    fun defaultLongPressIndex(alphabetical: Boolean = false): Int {
        val options = effectiveLongPressChars(alphabetical)
        if (options.length <= 1 || mergedChars.length < 2) return 0
        val primary = primaryLetter
        var bestIdx = 0
        var bestRank = -1
        for (i in options.indices) {
            val ch = options[i]
            if (ch == primary) continue
            val rank = MERGED_LETTER_FREQ_RANK[ch] ?: 0
            if (rank > bestRank) {
                bestRank = rank
                bestIdx = i
            }
        }
        return bestIdx
    }

    companion object {
        // Corpus letter frequency ranking (higher = more frequent in Ernest's real typing telemetry)
        // used to pick the most-needed non-primary letter as the zero-slide long-press default.
        private val MERGED_LETTER_FREQ_RANK: Map<Char, Int> = mapOf(
            'e' to 26, 't' to 25, 'a' to 24, 'o' to 23, 'i' to 22, 's' to 21, 'n' to 20,
            'h' to 19, 'r' to 18, 'l' to 17, 'd' to 16, 'u' to 15, 'w' to 14, 'm' to 13,
            'c' to 12, 'g' to 11, 'b' to 10, 'y' to 9, 'f' to 8, 'k' to 7, 'p' to 6,
            'v' to 5, 'j' to 4, 'x' to 3, 'z' to 2, 'q' to 1,
        )
    }
}

enum class KeyboardLayout {
    QWERTY,
    SYMBOLS_1,
    SYMBOLS_2,
    NUMBER,
    PHONE,
    NAV;

    fun getRows(
        includeNumberRow: Boolean = false,
        qwertyDesign: PrefsStore.QwertyDesign = PrefsStore.QwertyDesign.CLASSIC,
    ): List<List<KeyDef>> = when (this) {
        QWERTY -> {
            val base = when (qwertyDesign) {
                PrefsStore.QwertyDesign.C1_COMB_1 -> c1Comb1Rows
                PrefsStore.QwertyDesign.C2_COMB_2 -> c2Comb2Rows
                PrefsStore.QwertyDesign.C3_COMB_3 -> c3Comb3Rows
                PrefsStore.QwertyDesign.C3S_RARE_SUPER -> c3sRareSuperRows
                PrefsStore.QwertyDesign.C4_COMB_4 -> c4Comb4Rows
                PrefsStore.QwertyDesign.C6_COMB_6 -> c6Comb6Rows
                PrefsStore.QwertyDesign.C8_COMB_8 -> c8Comb8Rows
                PrefsStore.QwertyDesign.C9_SUPER_NAV -> c9SuperNavRows
                PrefsStore.QwertyDesign.C10_C9_6COL -> c10C9SixColRows
                PrefsStore.QwertyDesign.C11_C9_6COL_15K -> c11C9SixCol15kRows
                PrefsStore.QwertyDesign.C12_C9_6COL_14K -> c12C9SixCol14kRows
                PrefsStore.QwertyDesign.C13_C9_5COL_13K -> c13C9FiveCol13kRows
                PrefsStore.QwertyDesign.C14_C9_5COL_12K -> c14C9FiveCol12kRows
                PrefsStore.QwertyDesign.C15_C9_4COL_10K -> c15C9FourCol10kRows
                PrefsStore.QwertyDesign.C16_C9_10K -> c16C9TenKeyRows
                PrefsStore.QwertyDesign.C16_ASTRA_C -> c16AstraCRows
                PrefsStore.QwertyDesign.C16B_CENTERED -> c16bCenteredRows
                PrefsStore.QwertyDesign.C16C_ASTRA -> c16cAstraRows
                PrefsStore.QwertyDesign.C16D_DOWN -> c16dDownRows
                PrefsStore.QwertyDesign.C16L_LOW -> c16lLowRows
                PrefsStore.QwertyDesign.L10_LOW_DECK -> l10LowDeckRows
                PrefsStore.QwertyDesign.K12_VOWEL_SPLIT -> k12VowelSplitRows
                PrefsStore.QwertyDesign.C16X_LOCAL -> c16xLocalRows
                PrefsStore.QwertyDesign.C15R_SPLIT_R -> c15rSplitRRows
                PrefsStore.QwertyDesign.Q12_LOCAL -> q12LocalRows
                PrefsStore.QwertyDesign.C16R_RAISED -> c16rRaisedRows
                PrefsStore.QwertyDesign.Q11_VOWEL_ROW -> q11VowelRowRows
                PrefsStore.QwertyDesign.C17_C9_9K -> c17C9NineKeyRows
                PrefsStore.QwertyDesign.C18_C9_8K -> c18C9EightKeyRows
                PrefsStore.QwertyDesign.C19_C9_7K -> c19C9SevenKeyRows
                PrefsStore.QwertyDesign.C20_C9_6K -> c20C9SixKeyRows
                PrefsStore.QwertyDesign.C21_C9_5K -> c21C9FiveKeyRows
                PrefsStore.QwertyDesign.R1_BIG8_QUASI -> r1Big8QuasiRows
                PrefsStore.QwertyDesign.R2_MERGED_QWERTY -> r2MergedQwertyRows
                PrefsStore.QwertyDesign.R3_SPLIT_QWERTY -> r3SplitQwertyRows
                PrefsStore.QwertyDesign.R4_KALQ -> r4KalqRows
                PrefsStore.QwertyDesign.R5_ERNEST_SPLIT -> r5ErnestSplitRows
                PrefsStore.QwertyDesign.A1_INVERTED_T -> qwertyA1Rows
                PrefsStore.QwertyDesign.A2_NAV_STRIP -> qwertyA2Rows
                PrefsStore.QwertyDesign.A3_ONE_HANDED -> qwertyA3Rows
                PrefsStore.QwertyDesign.CLASSIC -> qwertyRows
            }
            if (includeNumberRow) {
                val numRow = if (qwertyDesign == PrefsStore.QwertyDesign.A3_ONE_HANDED) {
                    numberTopRowOneHanded
                } else {
                    numberTopRow
                }
                if (qwertyDesign == PrefsStore.QwertyDesign.A2_NAV_STRIP) {
                    listOf(base.first(), numRow) + base.drop(1)
                } else {
                    listOf(numRow) + base
                }
            } else {
                base
            }
        }
        SYMBOLS_1 -> symbols1Rows
        SYMBOLS_2 -> symbols2Rows
        NUMBER -> numberPadRows
        PHONE -> phonePadRows
        NAV -> navRows
    }

    companion object {
        private val geometryCache = HashMap<PrefsStore.QwertyDesign, KeyGeometry>()
        private val geometryIdCache = HashMap<PrefsStore.QwertyDesign, String>()

        /** Height of a painted row as a multiple of the key height, before the bottom row's extra touch paint. */
        fun rowHeightScale(qwertyDesign: PrefsStore.QwertyDesign?, row: List<KeyDef>, isLastRow: Boolean): Float {
            if (row.isNotEmpty() && row.all { it.code in KeyCode.NAV_STRIP_CODES }) return NAV_STRIP_HEIGHT_MULT
            val base = if (qwertyDesign in FIVE_ROW_DESIGNS) FIVE_ROW_HEIGHT_MULT else 1.0f
            return if (isLastRow) base * BOTTOM_ROW_HEIGHT_MULT else base
        }

        const val NAV_STRIP_HEIGHT_MULT = 0.76f
        const val BOTTOM_ROW_HEIGHT_MULT = 1.08f
        private const val FIVE_ROW_HEIGHT_MULT = 0.90f
        private val FIVE_ROW_DESIGNS = setOf(
            PrefsStore.QwertyDesign.R1_BIG8_QUASI,
            PrefsStore.QwertyDesign.R4_KALQ,
            PrefsStore.QwertyDesign.R5_ERNEST_SPLIT,
        )

        /**
         * Names one revision of [qwertyDesign]'s painted letter layout and its canonical geometry: the
         * design id, then a digest of every key's label, code, width, spacer flag and merged letters,
         * each row's height scale, and the canonical key positions and Space spans. A revision that
         * moves or resizes a key, or places canonical centers differently, gets a new id, so taps
         * recorded under an earlier revision are never pooled with the current one.
         */
        @Synchronized
        fun geometryId(qwertyDesign: PrefsStore.QwertyDesign): String =
            geometryIdCache.getOrPut(qwertyDesign) {
                val rows = QWERTY.getRows(includeNumberRow = false, qwertyDesign = qwertyDesign)
                geometryIdOf(
                    designId = qwertyDesign.id,
                    rows = rows,
                    rowHeightScales = rows.mapIndexed { i, row -> rowHeightScale(qwertyDesign, row, isLastRow = i == rows.lastIndex) },
                    geometry = computeKeyGeometry(qwertyDesign),
                )
            }

        /** [geometryId] of a layout given as its parts. */
        fun geometryIdOf(
            designId: String,
            rows: List<List<KeyDef>>,
            rowHeightScales: List<Float>,
            geometry: KeyGeometry,
        ): String {
            require(rowHeightScales.size == rows.size) { "one height scale per row" }
            fun StringBuilder.bits(v: Float) = append(Integer.toHexString(java.lang.Float.floatToIntBits(v))).append(' ')
            val text = StringBuilder().apply {
                append("v1")
                for ((i, row) in rows.withIndex()) {
                    append("\nrow ").bits(rowHeightScales[i])
                    for (k in row) {
                        append('[').append(k.label).append('|').append(k.code).append('|').bits(k.width)
                            .append(k.isSpacer).append('|').append(k.mergedChars).append(']')
                    }
                }
                append("\nx ")
                for (i in 0 until 26) bits(geometry.keyX(i))
                append("\ny ")
                for (i in 0 until 26) bits(geometry.keyY(i))
                append("\ngroups ").append(geometry.mergedGroups.joinToString(","))
                append("\nmaxRow ").bits(geometry.maxLetterRowY)
                append("\nspace ")
                geometry.spaceBelowX.forEach { bits(it) }
            }.toString()
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            return "$designId:" + digest.joinToString("") { "%02x".format(it) }.take(16)
        }

        /**
         * Returns the canonical 2D [KeyGeometry] for [qwertyDesign] so spatial typo decoding,
         * merged-key zero-cost disambiguation, and per-layout touch calibration stay aligned. Every
         * design's centers come from its own rows (x in median letter widths across the row, y one
         * [SwipeGeometry.ROW_ASPECT] per letter row), which is where [CanonicalKeyMapper] puts a press
         * on a painted key's middle.
         */
        @Synchronized
        fun computeKeyGeometry(qwertyDesign: PrefsStore.QwertyDesign): KeyGeometry {
            geometryCache[qwertyDesign]?.let { return it }
            val rows = QWERTY.getRows(includeNumberRow = false, qwertyDesign = qwertyDesign)
            val built = buildGeometryFromRows(rows)
            geometryCache[qwertyDesign] = built
            return built
        }

        /**
         * Median normalized letter key width fraction for a row-list layout: one canonical x unit,
         * used identically by [computeKeyGeometry] and [CanonicalKeyMapper].
         */
        fun medianLetterWidthFraction(rows: List<List<KeyDef>>): Float {
            val fracs = ArrayList<Float>(26)
            for (row in rows) {
                val totalW = row.sumOf { it.width.toDouble() }.toFloat().coerceAtLeast(1f)
                for (k in row) {
                    if (k.isLetterKey) {
                        fracs.add(k.width / totalW)
                    }
                }
            }
            if (fracs.isEmpty()) return 0.1f
            fracs.sort()
            return fracs[fracs.size / 2].coerceAtLeast(0.05f)
        }

        /**
         * For each letter on a key whose horizontal span overlaps a Space key in the row directly
         * below, that Space key's span in canonical x ([toCanonicalX] maps a row fraction), the most
         * overlapped one if several (`KeyGeometry.spaceBelowX` layout). Covers one, shifted, or
         * split Space keys, in their own row (classic, C16) or inside a letter row (R3, KALQ), and
         * every letter a merged key represents. Keys that only share an edge do not overlap.
         */
        internal fun spaceBelowSpans(rows: List<List<KeyDef>>, toCanonicalX: (Float) -> Float): FloatArray {
            val out = FloatArray(52) { Float.NaN }
            val bestOverlap = FloatArray(26)
            for (r in 1 until rows.size) {
                val spaces = rowSpans(rows[r]).filter { it.first.code == KeyCode.SPACE }.map { it.second }
                if (spaces.isEmpty()) continue
                for ((key, span) in rowSpans(rows[r - 1])) {
                    if (!key.isLetterKey) continue
                    for (s in spaces) {
                        val overlap = minOf(span.second, s.second) - maxOf(span.first, s.first)
                        if (overlap <= SPAN_EPSILON) continue
                        for (ch in key.representedLetters()) {
                            if (ch !in 'a'..'z') continue
                            val i = ch - 'a'
                            if (overlap <= bestOverlap[i]) continue
                            bestOverlap[i] = overlap
                            out[2 * i] = toCanonicalX(s.first)
                            out[2 * i + 1] = toCanonicalX(s.second)
                        }
                    }
                }
            }
            return out
        }

        /** Key spans as fractions of the row, with the row total of at least 1 that key centers above use. */
        private fun rowSpans(row: List<KeyDef>): List<Pair<KeyDef, Pair<Float, Float>>> {
            val total = row.sumOf { it.width.toDouble() }.toFloat().coerceAtLeast(1f)
            var left = 0f
            return row.map { key ->
                val right = left + key.width / total
                (key to (left to right)).also { left = right }
            }
        }

        // Float tolerance, so a key that only shares an edge with Space does not count as overlapping it.
        private const val SPAN_EPSILON = 1e-4f

        private fun buildGeometryFromRows(rows: List<List<KeyDef>>): KeyGeometry {
            val refUnit = medianLetterWidthFraction(rows)
            val kx = FloatArray(26) { SwipeGeometry.keyX(it) }
            val ky = FloatArray(26) { SwipeGeometry.keyY(it) }
            val groups = Array(26) { "" }
            val letterRows = rows.filter { row -> row.any { it.isLetterKey } }
            var maxY = 0f
            for ((lrIdx, row) in letterRows.withIndex()) {
                val totalW = row.sumOf { it.width.toDouble() }.toFloat().coerceAtLeast(1f)
                val y = lrIdx * SwipeGeometry.ROW_ASPECT
                if (y > maxY) maxY = y
                var xFrac = 0f
                for (key in row) {
                    val wFrac = key.width / totalW
                    val centerX = (xFrac + 0.5f * wFrac) / refUnit
                    val letters = key.representedLetters()
                    if (letters.isNotEmpty()) {
                        val valid = buildString {
                            for (ch in letters) {
                                if (ch in 'a'..'z' && ch !in this) append(ch)
                            }
                        }
                        for (ch in valid) {
                            kx[ch - 'a'] = centerX
                            ky[ch - 'a'] = y
                            if (valid.length >= 2) {
                                groups[ch - 'a'] = valid
                            }
                        }
                    }
                    xFrac += wFrac
                }
            }
            return KeyGeometry(
                keyX = kx,
                keyY = ky,
                mergedGroups = groups,
                maxLetterRowY = maxY,
                spaceBelowX = spaceBelowSpans(rows) { frac -> frac / refUnit },
            )
        }
    }
}

private val numberTopRow = listOf(
    KeyDef("1"), KeyDef("2"), KeyDef("3"), KeyDef("4"), KeyDef("5"),
    KeyDef("6"), KeyDef("7"), KeyDef("8"), KeyDef("9"), KeyDef("0"),
)

private val numberTopRowOneHanded = listOf(
    KeyDef("", code = 0, width = 1.15f, isSpacer = true),
    KeyDef("1", width = 0.885f), KeyDef("2", width = 0.885f), KeyDef("3", width = 0.885f),
    KeyDef("4", width = 0.885f), KeyDef("5", width = 0.885f), KeyDef("6", width = 0.885f),
    KeyDef("7", width = 0.885f), KeyDef("8", width = 0.885f), KeyDef("9", width = 0.885f),
    KeyDef("0", width = 0.885f),
)

/**
 * C1: Progressive Combinable QWERTY — Step 1 (1 pair: q·w; row weight = 9.0u, 25 letter keys).
 * 0.000% CV error on Ernest's 34,280-word corpus. Widens Row 0 by +11%, eliminates A-row dead
 * spacers for 1.44u Del (16.0%) directly above 1.85u Backspace (20.6%).
 */
private val c1Comb1Rows = listOf(
    listOf(
        KeyDef("qw", code = 'w'.code, width = 1.0f, mergedChars = "qw"),
        KeyDef("e", longPressChars = "3éèêë"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("y", longPressChars = "6"),
        KeyDef("u", longPressChars = "7úùûü"),
        KeyDef("i", longPressChars = "8íìîï"),
        KeyDef("o", longPressChars = "9óòôö"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("a", width = 0.84f, longPressChars = "@àáâä"),
        KeyDef("s", width = 0.84f, longPressChars = "ß$"),
        KeyDef("d", width = 0.84f),
        KeyDef("f", width = 0.84f),
        KeyDef("g", width = 0.84f),
        KeyDef("h", width = 0.84f),
        KeyDef("j", width = 0.84f),
        KeyDef("k", width = 0.84f),
        KeyDef("l", width = 0.84f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.44f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.95f, isSpecial = true),
        KeyDef("z", width = 0.85f),
        KeyDef("x", width = 0.85f),
        KeyDef("c", width = 0.90f, longPressChars = "ç"),
        KeyDef("v", width = 0.90f),
        KeyDef("b", width = 0.90f),
        KeyDef("n", width = 0.90f, longPressChars = "ñ"),
        KeyDef("m", width = 0.90f),
        KeyDef("\u232b", KeyCode.DELETE, 1.85f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.10f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.80f),
        KeyDef(" ", KeyCode.SPACE, 4.95f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.85f),
        KeyDef("\u21b5", KeyCode.ENTER, 1.30f, isSpecial = true),
    ),
)

/**
 * C2: Progressive Combinable QWERTY — Step 2 (2 pairs: q·w, z·x; row weight = 9.0u, 24 letter keys).
 * 0.000% CV error. Expands Backspace to 2.15u (23.9%), widens c..m to full 1.0u, keeps 1.44u Del
 * flush-right above Backspace, and promotes ? and ! onto the bottom row.
 */
private val c2Comb2Rows = listOf(
    listOf(
        KeyDef("qw", code = 'w'.code, width = 1.0f, mergedChars = "qw"),
        KeyDef("e", longPressChars = "3éèêë"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("y", longPressChars = "6"),
        KeyDef("u", longPressChars = "7úùûü"),
        KeyDef("i", longPressChars = "8íìîï"),
        KeyDef("o", longPressChars = "9óòôö"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("a", width = 0.84f, longPressChars = "@àáâä"),
        KeyDef("s", width = 0.84f, longPressChars = "ß$"),
        KeyDef("d", width = 0.84f),
        KeyDef("f", width = 0.84f),
        KeyDef("g", width = 0.84f),
        KeyDef("h", width = 0.84f),
        KeyDef("j", width = 0.84f),
        KeyDef("k", width = 0.84f),
        KeyDef("l", width = 0.84f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.44f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 1.00f, isSpecial = true),
        KeyDef("zx", code = 'x'.code, width = 0.85f, mergedChars = "zx"),
        KeyDef("c", width = 1.00f, longPressChars = "ç"),
        KeyDef("v", width = 1.00f),
        KeyDef("b", width = 1.00f),
        KeyDef("n", width = 1.00f, longPressChars = "ñ"),
        KeyDef("m", width = 1.00f),
        KeyDef("\u232b", KeyCode.DELETE, 2.15f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.10f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.75f),
        KeyDef("?", longPressChars = "/:", width = 0.75f),
        KeyDef(" ", KeyCode.SPACE, 3.75f),
        KeyDef("!", longPressChars = "\"'-", width = 0.75f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.75f),
        KeyDef("\u21b5", KeyCode.ENTER, 1.15f, isSpecial = true),
    ),
)

/**
 * C3: Progressive Combinable QWERTY — Step 3 (3 pairs: q·w, i·j, z·x; row weight = 9.0u, 23 letter keys).
 * 0.000% CV error. One QWERTY-adjacent merge per row (i·j is V+C vertically adjacent), widening
 * ALL three letter rows while providing 1.56u Del (17.3%) stacked directly above 2.15u Backspace (23.9%).
 */
private val c3Comb3Rows = listOf(
    listOf(
        KeyDef("qw", code = 'w'.code, width = 1.0f, mergedChars = "qw"),
        KeyDef("e", longPressChars = "3éèêë"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("y", longPressChars = "6"),
        KeyDef("u", longPressChars = "7úùûü"),
        KeyDef("ij", code = 'i'.code, width = 1.0f, mergedChars = "ij"),
        KeyDef("o", longPressChars = "9óòôö"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("a", width = 0.93f, longPressChars = "@àáâä"),
        KeyDef("s", width = 0.93f, longPressChars = "ß$"),
        KeyDef("d", width = 0.93f),
        KeyDef("f", width = 0.93f),
        KeyDef("g", width = 0.93f),
        KeyDef("h", width = 0.93f),
        KeyDef("k", width = 0.93f),
        KeyDef("l", width = 0.93f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.56f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 1.05f, isSpecial = true),
        KeyDef("zx", code = 'x'.code, width = 0.90f, mergedChars = "zx"),
        KeyDef("c", width = 0.98f, longPressChars = "ç"),
        KeyDef("v", width = 0.98f),
        KeyDef("b", width = 0.98f),
        KeyDef("n", width = 0.98f, longPressChars = "ñ"),
        KeyDef("m", width = 0.98f),
        KeyDef("\u232b", KeyCode.DELETE, 2.15f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.10f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.75f),
        KeyDef("?", longPressChars = "/:", width = 0.75f),
        KeyDef(" ", KeyCode.SPACE, 3.75f),
        KeyDef("!", longPressChars = "\"'-", width = 0.75f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.75f),
        KeyDef("\u21b5", KeyCode.ENTER, 1.15f, isSpecial = true),
    ),
)

/**
 * C3S: Rare-Letter 4-Way Superkey QWERTY ({j,q,x,z}; row weight = 9.0u, 23 keys / 22 pure letters).
 * 0.000% CV error across 34,280 words. Zero pairs to memorize: one dedicated superkey handles all
 * four rare letters (j·q·x·z), keeping every other letter 100% pure + wider with 1.56u Del & 2.15u Backspace.
 */
private val c3sRareSuperRows = listOf(
    listOf(
        KeyDef("w", longPressChars = "12"),
        KeyDef("e", longPressChars = "3éèêë"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("y", longPressChars = "6"),
        KeyDef("u", longPressChars = "7úùûü"),
        KeyDef("i", longPressChars = "8íìîï"),
        KeyDef("o", longPressChars = "9óòôö"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("a", width = 0.93f, longPressChars = "@àáâä"),
        KeyDef("s", width = 0.93f, longPressChars = "ß$"),
        KeyDef("d", width = 0.93f),
        KeyDef("f", width = 0.93f),
        KeyDef("g", width = 0.93f),
        KeyDef("h", width = 0.93f),
        KeyDef("k", width = 0.93f),
        KeyDef("l", width = 0.93f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.56f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 1.05f, isSpecial = true),
        KeyDef("jqxz", code = 'j'.code, width = 0.95f, mergedChars = "jqxz"),
        KeyDef("c", width = 0.97f, longPressChars = "ç"),
        KeyDef("v", width = 0.97f),
        KeyDef("b", width = 0.97f),
        KeyDef("n", width = 0.97f, longPressChars = "ñ"),
        KeyDef("m", width = 0.97f),
        KeyDef("\u232b", KeyCode.DELETE, 2.15f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.10f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.75f),
        KeyDef("?", longPressChars = "/:", width = 0.75f),
        KeyDef(" ", KeyCode.SPACE, 3.75f),
        KeyDef("!", longPressChars = "\"'-", width = 0.75f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.75f),
        KeyDef("\u21b5", KeyCode.ENTER, 1.15f, isSpecial = true),
    ),
)

/**
 * C4: 8-Column Big-Key QWERTY — Step 4 (4 QWERTY-adjacent pairs: a·q, i·j, y·u, z·x; row weight = 8.0u, 22 keys).
 * 0.000% CV error on Ernest's corpus! Cuts physical thumb slips by 65% (26.4% -> 9.2%) with +25%
 * wider top keys (8.85mm) while preserving 3 standard QWERTY rows, 1.36u Del (17%), and 1.90u Backspace (23.8%).
 */
private val c4Comb4Rows = listOf(
    listOf(
        KeyDef("w", longPressChars = "12"),
        KeyDef("e", longPressChars = "3éèêë"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("yu", code = 'u'.code, width = 1.0f, mergedChars = "yu"),
        KeyDef("ij", code = 'i'.code, width = 1.0f, mergedChars = "ij"),
        KeyDef("o", longPressChars = "9óòôö"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("aq", code = 'a'.code, width = 0.83f, mergedChars = "aq"),
        KeyDef("s", width = 0.83f, longPressChars = "ß$"),
        KeyDef("d", width = 0.83f),
        KeyDef("f", width = 0.83f),
        KeyDef("g", width = 0.83f),
        KeyDef("h", width = 0.83f),
        KeyDef("k", width = 0.83f),
        KeyDef("l", width = 0.83f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.36f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.95f, isSpecial = true),
        KeyDef("zx", code = 'x'.code, width = 0.80f, mergedChars = "zx"),
        KeyDef("c", width = 0.87f, longPressChars = "ç"),
        KeyDef("v", width = 0.87f),
        KeyDef("b", width = 0.87f),
        KeyDef("n", width = 0.87f, longPressChars = "ñ"),
        KeyDef("m", width = 0.87f),
        KeyDef("\u232b", KeyCode.DELETE, 1.90f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.00f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.68f),
        KeyDef("?", longPressChars = "/:", width = 0.68f),
        KeyDef(" ", KeyCode.SPACE, 3.28f),
        KeyDef("!", longPressChars = "\"'-", width = 0.68f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.68f),
        KeyDef("\u21b5", KeyCode.ENTER, 1.00f, isSpecial = true),
    ),
)

/**
 * C6: 7-Column Mega-Key QWERTY — Step 5 (6 QWERTY-adjacent pairs: a·q, w·e, i·j, o·k, y·u, z·x; row weight = 7.0u, 20 keys).
 * 99.97% CV accuracy (10 errors / 34,280 words). Cuts physical thumb slips by 86% (10.1mm top pitch,
 * +43% wider keys!) with 1.26u Del (18.0%) stacked directly over 1.65u Backspace (23.6%).
 */
private val c6Comb6Rows = listOf(
    listOf(
        KeyDef("we", code = 'e'.code, width = 1.0f, mergedChars = "we"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("yu", code = 'u'.code, width = 1.0f, mergedChars = "yu"),
        KeyDef("ij", code = 'i'.code, width = 1.0f, mergedChars = "ij"),
        KeyDef("ok", code = 'o'.code, width = 1.0f, mergedChars = "ok"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("aq", code = 'a'.code, width = 0.82f, mergedChars = "aq"),
        KeyDef("s", width = 0.82f, longPressChars = "ß$"),
        KeyDef("d", width = 0.82f),
        KeyDef("f", width = 0.82f),
        KeyDef("g", width = 0.82f),
        KeyDef("h", width = 0.82f),
        KeyDef("l", width = 0.82f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.26f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.85f, isSpecial = true),
        KeyDef("zx", code = 'x'.code, width = 0.70f, mergedChars = "zx"),
        KeyDef("c", width = 0.76f, longPressChars = "ç"),
        KeyDef("v", width = 0.76f),
        KeyDef("b", width = 0.76f),
        KeyDef("n", width = 0.76f, longPressChars = "ñ"),
        KeyDef("m", width = 0.76f),
        KeyDef("\u232b", KeyCode.DELETE, 1.65f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 0.88f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.60f),
        KeyDef("?", longPressChars = "/:", width = 0.60f),
        KeyDef(" ", KeyCode.SPACE, 2.84f),
        KeyDef("!", longPressChars = "\"'-", width = 0.60f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.60f),
        KeyDef("\u21b5", KeyCode.ENTER, 0.88f, isSpecial = true),
    ),
)

/**
 * C8: 18-Key Super-QWERTY — Step 6 (7-col with 3-way y·u·h + a·q, w·e, g·v, i·j, o·k, z·x; row weight = 7.0u).
 * 99.92% CV accuracy (26 errors / 34,280 words). Every row drops to 6-7 mega keys (8.9-10.1mm pitch),
 * unlocking 1.48u Del (21.1%), 1.81u Backspace (25.9%), AND 1-tap bottom-row word-delete (✕w).
 */
private val c8Comb8Rows = listOf(
    listOf(
        KeyDef("we", code = 'e'.code, width = 1.0f, mergedChars = "we"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 1.0f, mergedChars = "yuh"),
        KeyDef("ij", code = 'i'.code, width = 1.0f, mergedChars = "ij"),
        KeyDef("ok", code = 'o'.code, width = 1.0f, mergedChars = "ok"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("aq", code = 'a'.code, width = 0.92f, mergedChars = "aq"),
        KeyDef("s", width = 0.92f, longPressChars = "ß$"),
        KeyDef("d", width = 0.92f),
        KeyDef("f", width = 0.92f),
        KeyDef("gv", code = 'g'.code, width = 0.92f, mergedChars = "gv"),
        KeyDef("l", width = 0.92f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.48f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.85f, isSpecial = true),
        KeyDef("zx", code = 'x'.code, width = 0.82f, mergedChars = "zx"),
        KeyDef("c", width = 0.88f, longPressChars = "ç"),
        KeyDef("b", width = 0.88f),
        KeyDef("n", width = 0.88f, longPressChars = "ñ"),
        KeyDef("m", width = 0.88f),
        KeyDef("\u232b", KeyCode.DELETE, 1.81f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 0.85f, isSpecial = true),
        KeyDef("\u2715w", KeyCode.DEL_WORD, 0.75f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.55f),
        KeyDef("?", longPressChars = "/:", width = 0.55f),
        KeyDef(" ", KeyCode.SPACE, 2.35f),
        KeyDef("!", longPressChars = "\"'-", width = 0.55f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.55f),
        KeyDef("\u21b5", KeyCode.ENTER, 0.85f, isSpecial = true),
    ),
)

/**
 * Shared bottom action/navigation row for C9-C21 with side-by-side word-jump arrows (`\u25c0W W\u25b6`)
 * left of Space and side-by-side character arrows (`\u2190 \u2192`) right of Space, keeping the 38%
 * Spacebar centered (31%..69%, 99.72% historical Space coverage).
 */
private fun c9BottomRow(rowWeight: Float): List<KeyDef> = listOf(
    KeyDef("?123", KeyCode.SYMBOLS, rowWeight * 0.11f, isSpecial = true),
    KeyDef("\u25c0W", KeyCode.WORD_LEFT, rowWeight * 0.10f, isSpecial = true),
    KeyDef("W\u25b6", KeyCode.WORD_RIGHT, rowWeight * 0.10f, isSpecial = true),
    KeyDef(" ", KeyCode.SPACE, rowWeight * 0.38f),
    KeyDef("\u2190", KeyCode.LEFT, rowWeight * 0.10f, isSpecial = true),
    KeyDef("\u2192", KeyCode.RIGHT, rowWeight * 0.10f, isSpecial = true),
    KeyDef("\u21b5", KeyCode.ENTER, rowWeight * 0.11f, isSpecial = true),
)

/**
 * C9: 18-Key Uniform 8/8/8 Super-QWERTY (row weight = 8.0u).
 * Compact 10% Shift on Row 2, `qzx` rare corner keeping `we` inward, and paired `\u25c0W W\u25b6` / `\u2190 \u2192` on Row 3.
 */
private val c9SuperNavRows = listOf(
    listOf(
        KeyDef("qzx", code = 'x'.code, width = 0.96f, mergedChars = "qzx"),
        KeyDef("we", code = 'e'.code, width = 0.96f, mergedChars = "we"),
        KeyDef("r", width = 0.96f, longPressChars = "4"),
        KeyDef("t", width = 0.96f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 0.96f, mergedChars = "yuh"),
        KeyDef("ok", code = 'o'.code, width = 0.96f, mergedChars = "ok"),
        KeyDef("p", width = 0.96f, longPressChars = "0"),
        KeyDef("\u232b", KeyCode.DELETE, 1.28f, isSpecial = true),
    ),
    listOf(
        KeyDef("a", width = 1.0f, longPressChars = "@àáâä"),
        KeyDef("s", width = 1.0f, longPressChars = "ß$"),
        KeyDef("d", width = 1.0f),
        KeyDef("f", width = 1.0f),
        KeyDef("gv", code = 'g'.code, width = 1.0f, mergedChars = "gv"),
        KeyDef("ij", code = 'i'.code, width = 1.0f, mergedChars = "ij"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.80f, isSpecial = true),
        KeyDef("c", width = 1.04f, longPressChars = "ç"),
        KeyDef("b", width = 1.04f),
        KeyDef("n", width = 1.04f, longPressChars = "ñ"),
        KeyDef("m", width = 1.04f),
        KeyDef("l", width = 1.04f),
        KeyDef(",", longPressChars = "'\"-", width = 1.00f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 1.00f),
    ),
    c9BottomRow(8.0f),
)

/**
 * C10: 16-Key Uniform 8/7/7 Super-QWERTY (row weight = 8.0u).
 * Compact 10% Shift on Row 2 with enlarged lower letters and paired `\u25c0W W\u25b6` / `\u2190 \u2192` on Row 3.
 */
private val c10C9SixColRows = listOf(
    listOf(
        KeyDef("qzx", code = 'x'.code, width = 0.96f, mergedChars = "qzx"),
        KeyDef("we", code = 'e'.code, width = 0.96f, mergedChars = "we"),
        KeyDef("r", width = 0.96f, longPressChars = "4"),
        KeyDef("t", width = 0.96f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 0.96f, mergedChars = "yuh"),
        KeyDef("ok", code = 'o'.code, width = 0.96f, mergedChars = "ok"),
        KeyDef("p", width = 0.96f, longPressChars = "0"),
        KeyDef("\u232b", KeyCode.DELETE, 1.28f, isSpecial = true),
    ),
    listOf(
        KeyDef("a", width = 8f / 7f, longPressChars = "@àáâä"),
        KeyDef("s", width = 8f / 7f, longPressChars = "ß$"),
        KeyDef("d", width = 8f / 7f),
        KeyDef("f", width = 8f / 7f),
        KeyDef("ijgv", code = 'i'.code, width = 8f / 7f, mergedChars = "ijgv"),
        KeyDef("?", longPressChars = "!/:;", width = 8f / 7f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 8f / 7f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.80f, isSpecial = true),
        KeyDef("c", width = 1.25f, longPressChars = "ç"),
        KeyDef("b", width = 1.25f),
        KeyDef("n", width = 1.25f, longPressChars = "ñ"),
        KeyDef("ml", code = 'l'.code, width = 1.25f, mergedChars = "ml"),
        KeyDef(",", longPressChars = "'\"-", width = 1.10f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 1.10f),
    ),
    c9BottomRow(8.0f),
)

/**
 * C11: 15-Key Uniform 7/7/7 Super-QWERTY (row weight = 7.0u).
 * Balanced 1-3 letters/key (zero 2-line keys) with compact 10% Shift achieving 97.93% clean top-1 / 100.00% top-3.
 */
private val c11C9SixCol15kRows = listOf(
    listOf(
        KeyDef("qw", code = 'w'.code, width = 1.0f, mergedChars = "qw"),
        KeyDef("e", width = 1.0f, longPressChars = "3éèêë"),
        KeyDef("r", width = 1.0f, longPressChars = "4"),
        KeyDef("t", width = 1.0f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 1.0f, mergedChars = "yuh"),
        KeyDef("okp", code = 'o'.code, width = 1.0f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("a", width = 1.0f, longPressChars = "@àáâä"),
        KeyDef("s", width = 1.0f, longPressChars = "ß$"),
        KeyDef("df", code = 'd'.code, width = 1.0f, mergedChars = "df"),
        KeyDef("gv", code = 'g'.code, width = 1.0f, mergedChars = "gv"),
        KeyDef("ij", code = 'i'.code, width = 1.0f, mergedChars = "ij"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.70f, isSpecial = true),
        KeyDef("zx", code = 'x'.code, width = 1.075f, mergedChars = "zx"),
        KeyDef("cb", code = 'c'.code, width = 1.075f, mergedChars = "cb"),
        KeyDef("n", width = 1.075f, longPressChars = "ñ"),
        KeyDef("ml", code = 'l'.code, width = 1.075f, mergedChars = "ml"),
        KeyDef(",", longPressChars = "'\"-", width = 1.00f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 1.00f),
    ),
    c9BottomRow(7.0f),
)

/**
 * C12: 14-Key Uniform 7/7/6 Super-QWERTY (row weight = 7.0u).
 * Compact 10% Shift on Row 2 (ac, fb, ijgv, okl).
 */
private val c12C9SixCol14kRows = listOf(
    listOf(
        KeyDef("qzx", code = 'x'.code, width = 1.0f, mergedChars = "qzx"),
        KeyDef("we", code = 'e'.code, width = 1.0f, mergedChars = "we"),
        KeyDef("r", width = 1.0f, longPressChars = "4"),
        KeyDef("t", width = 1.0f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 1.0f, mergedChars = "yuh"),
        KeyDef("p", width = 1.0f, longPressChars = "0"),
        KeyDef("\u232b", KeyCode.DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("ac", code = 'a'.code, width = 1.0f, mergedChars = "ac"),
        KeyDef("s", width = 1.0f, longPressChars = "ß$"),
        KeyDef("d", width = 1.0f),
        KeyDef("fb", code = 'f'.code, width = 1.0f, mergedChars = "fb"),
        KeyDef("ijgv", code = 'i'.code, width = 1.0f, mergedChars = "ijgv"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.70f, isSpecial = true),
        KeyDef("n", width = 1.40f, longPressChars = "ñ"),
        KeyDef("m", width = 1.40f),
        KeyDef("okl", code = 'o'.code, width = 1.40f, mergedChars = "okl"),
        KeyDef(",", longPressChars = "'\"-", width = 1.05f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 1.05f),
    ),
    c9BottomRow(7.0f),
)

/**
 * C13: 13-Key Uniform 7/6/6 Super-QWERTY (row weight = 7.0u).
 * Compact 10% Shift on Row 2 (dfb, ijgv, okl).
 */
private val c13C9FiveCol13kRows = listOf(
    listOf(
        KeyDef("qzx", code = 'x'.code, width = 1.0f, mergedChars = "qzx"),
        KeyDef("we", code = 'e'.code, width = 1.0f, mergedChars = "we"),
        KeyDef("r", width = 1.0f, longPressChars = "4"),
        KeyDef("t", width = 1.0f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 1.0f, mergedChars = "yuh"),
        KeyDef("p", width = 1.0f, longPressChars = "0"),
        KeyDef("\u232b", KeyCode.DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("ac", code = 'a'.code, width = 7f / 6f, mergedChars = "ac"),
        KeyDef("s", width = 7f / 6f, longPressChars = "ß$"),
        KeyDef("dfb", code = 'd'.code, width = 7f / 6f, mergedChars = "dfb"),
        KeyDef("ijgv", code = 'i'.code, width = 7f / 6f, mergedChars = "ijgv"),
        KeyDef("?", longPressChars = "!/:;", width = 7f / 6f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 7f / 6f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.70f, isSpecial = true),
        KeyDef("n", width = 1.40f, longPressChars = "ñ"),
        KeyDef("m", width = 1.40f),
        KeyDef("okl", code = 'o'.code, width = 1.40f, mergedChars = "okl"),
        KeyDef(",", longPressChars = "'\"-", width = 1.05f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 1.05f),
    ),
    c9BottomRow(7.0f),
)

/**
 * C14: 12-Key Uniform 6/6/6 Mega Super-QWERTY (row weight = 6.0u).
 * Balanced 1-3 letters/key (zero 2-line keys) with compact 10% Shift reaching 97.32% clean top-1 / 99.64% top-3.
 */
private val c14C9FiveCol12kRows = listOf(
    listOf(
        KeyDef("qwe", code = 'e'.code, width = 1.0f, mergedChars = "qwe"),
        KeyDef("r", width = 1.0f, longPressChars = "4"),
        KeyDef("t", width = 1.0f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 1.0f, mergedChars = "yuh"),
        KeyDef("okp", code = 'o'.code, width = 1.0f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("a", width = 1.0f, longPressChars = "@àáâä"),
        KeyDef("s", width = 1.0f, longPressChars = "ß$"),
        KeyDef("dfb", code = 'd'.code, width = 1.0f, mergedChars = "dfb"),
        KeyDef("ijg", code = 'i'.code, width = 1.0f, mergedChars = "ijg"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.60f, isSpecial = true),
        KeyDef("zxc", code = 'c'.code, width = 1.20f, mergedChars = "zxc"),
        KeyDef("vn", code = 'n'.code, width = 1.20f, mergedChars = "vn"),
        KeyDef("ml", code = 'l'.code, width = 1.20f, mergedChars = "ml"),
        KeyDef(",", longPressChars = "'\"-", width = 0.90f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.90f),
    ),
    c9BottomRow(6.0f),
)

/**
 * C15: 11-Key Uniform 6/6/5 Giant Super-QWERTY (row weight = 6.0u).
 * Compact 10% Shift on Row 2, balanced max 4 letters/key (96.83% clean top-1 / 99.55% top-3).
 */
private val c15C9FourCol10kRows = listOf(
    listOf(
        KeyDef("qzx", code = 'x'.code, width = 1.0f, mergedChars = "qzx"),
        KeyDef("wer", code = 'e'.code, width = 1.0f, mergedChars = "wer"),
        KeyDef("t", width = 1.0f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 1.0f, mergedChars = "yuh"),
        KeyDef("okp", code = 'o'.code, width = 1.0f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("ac", code = 'a'.code, width = 1.0f, mergedChars = "ac"),
        KeyDef("s", width = 1.0f, longPressChars = "ß$"),
        KeyDef("dfb", code = 'd'.code, width = 1.0f, mergedChars = "dfb"),
        KeyDef("ijgv", code = 'i'.code, width = 1.0f, mergedChars = "ijgv"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.60f, isSpecial = true),
        KeyDef("n", width = 1.70f, longPressChars = "ñ"),
        KeyDef("ml", code = 'l'.code, width = 1.70f, mergedChars = "ml"),
        KeyDef(",", longPressChars = "'\"-", width = 1.00f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 1.00f),
    ),
    c9BottomRow(6.0f),
)

/**
 * C16: 10-Key Uniform 5/6/5 Giant Super-QWERTY (row weight = 5.0u).
 * Compact 10% Shift on Row 2, balanced max 4 letters/key (96.62% clean top-1 / 99.54% top-3),
 * and paired `\u25c0W W\u25b6` / `\u2190 \u2192` arrows on Row 3.
 */
private val c16C9TenKeyRows = listOf(
    listOf(
        KeyDef("qwer", code = 'e'.code, width = 1.0f, mergedChars = "qwer"),
        KeyDef("t", width = 1.0f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 1.0f, mergedChars = "yuh"),
        KeyDef("okp", code = 'o'.code, width = 1.0f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("aczx", code = 'a'.code, width = 5f / 6f, mergedChars = "aczx"),
        KeyDef("s", width = 5f / 6f, longPressChars = "ß$"),
        KeyDef("dfb", code = 'd'.code, width = 5f / 6f, mergedChars = "dfb"),
        KeyDef("ijgv", code = 'i'.code, width = 5f / 6f, mergedChars = "ijgv"),
        KeyDef("?", longPressChars = "!/:;", width = 5f / 6f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 5f / 6f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.50f, isSpecial = true),
        KeyDef("n", width = 1.45f, longPressChars = "ñ"),
        KeyDef("ml", code = 'l'.code, width = 1.45f, mergedChars = "ml"),
        KeyDef(",", longPressChars = "'\"-", width = 0.80f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.80f),
    ),
    c9BottomRow(5.0f),
)

/**
 * C16 Astra: 10-Key Balanced Super-QWERTY with exact percentage touch intervals (row weight = 100.0u).
 * Updated with side-by-side `\u25c0W W\u25b6` on R2, side-by-side `\u2190 \u2192` on R3, compact 10% Shift,
 * and 43% Space ([25%, 68%], 99.55% historical Space coverage).
 */
private val c16AstraCRows = listOf(
    listOf(
        KeyDef("qwer", code = 'e'.code, width = 20.5f, mergedChars = "qwer"),
        KeyDef("t", width = 20.5f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 20.5f, mergedChars = "yuh"),
        KeyDef("okp", code = 'o'.code, width = 20.5f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 18.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("aczx", code = 'a'.code, width = 18.25f, mergedChars = "aczx"),
        KeyDef("s", width = 18.25f, longPressChars = "ß$"),
        KeyDef("dfb", code = 'd'.code, width = 18.25f, mergedChars = "dfb"),
        KeyDef("ijgv", code = 'i'.code, width = 18.25f, mergedChars = "ijgv"),
        KeyDef("?", longPressChars = "!/:;", width = 13.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 14.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("\u25c0W", KeyCode.WORD_LEFT, 13.0f, isSpecial = true),
        KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 13.0f, isSpecial = true),
        KeyDef("n", width = 22.0f, longPressChars = "ñ"),
        KeyDef("ml", code = 'l'.code, width = 22.0f, mergedChars = "ml"),
        KeyDef(",", longPressChars = "'\"-", width = 15.0f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 15.0f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 15.0f, isSpecial = true),
        KeyDef("Shift", KeyCode.SHIFT, 10.0f, isSpecial = true),
        KeyDef(" ", KeyCode.SPACE, 43.0f),
        KeyDef("\u2190", KeyCode.LEFT, 10.0f, isSpecial = true),
        KeyDef("\u2192", KeyCode.RIGHT, 10.0f, isSpecial = true),
        KeyDef("\u21b5", KeyCode.ENTER, 12.0f, isSpecial = true),
    ),
)

/**
 * C16b: 10-Key Centered-Letters Super-QWERTY (row weight = 100.0u; 1% = 0.708 mm on Pixel 9 Pro XL).
 *
 * Centers all 10 letter keys (49.2% average center, 13.63-15.58 mm widths, 1.143x ratio) by trimming
 * punctuation, Del, Backspace, and Shift onto the outer flanks while keeping top-right \u232b and mid-right Del:
 * - R0: ? (10%) | qwer / t / yuh / okp (19.25% each) | \u232b (13%)
 * - R1: Shift (10%) | aczx / s / dfb / ijgv (19.75% each) | Del (11%)
 * - R2: \u25c0W / W\u25b6 (14% each) | n / ml (22% each, 50% centered) | \u2190 / \u2192 (14% each)
 * - R3: ?123 (16%) | , (12%) | Space (44%, 28%..72%, 99.93% coverage) | . (12%) | \u21b5 (16%)
 */
private val c16bCenteredRows = listOf(
    listOf(
        KeyDef("?", longPressChars = "!/:;", width = 10.0f),
        KeyDef("qwer", code = 'e'.code, width = 19.25f, mergedChars = "qwer"),
        KeyDef("t", width = 19.25f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 19.25f, mergedChars = "yuh"),
        KeyDef("okp", code = 'o'.code, width = 19.25f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 13.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 10.0f, isSpecial = true),
        KeyDef("aczx", code = 'a'.code, width = 19.75f, mergedChars = "aczx"),
        KeyDef("s", width = 19.75f, longPressChars = "ß$"),
        KeyDef("dfb", code = 'd'.code, width = 19.75f, mergedChars = "dfb"),
        KeyDef("ijgv", code = 'i'.code, width = 19.75f, mergedChars = "ijgv"),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 11.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("\u25c0W", KeyCode.WORD_LEFT, 14.0f, isSpecial = true),
        KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 14.0f, isSpecial = true),
        KeyDef("n", width = 22.0f, longPressChars = "ñ"),
        KeyDef("ml", code = 'l'.code, width = 22.0f, mergedChars = "ml"),
        KeyDef("\u2190", KeyCode.LEFT, 14.0f, isSpecial = true),
        KeyDef("\u2192", KeyCode.RIGHT, 14.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 16.0f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"-", width = 12.0f),
        KeyDef(" ", KeyCode.SPACE, 44.0f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 12.0f),
        KeyDef("\u21b5", KeyCode.ENTER, 16.0f, isSpecial = true),
    ),
)

/**
 * C16c (Astra 6.3): Pure 4-Column Centered 10-Key Super-QWERTY (row weight = 100.0u).
 *
 * Independently designed by Astra 6.3 (xhigh) against telemetry:
 * - R0/R1: Full-width 4 equal 25% (17.70 mm) letter targets (+29.6% letter touch area over C16),
 *   with every letter row independently centered at exact 50.0%.
 * - R2: Del (9%) | \u25c0W / W\u25b6 (10% each) | n / ml (21% each, 29%..71%) | \u2190 / \u2192 (8% each) | \u232b (13%)
 * - R3: ?123 (11.5%) | Shift (7.5%) | , (10%) | Space (42%, 29%..71%, 99.93% coverage) | ? (8.5%) | . (9%) | \u21b5 (11.5%)
 */
private val c16cAstraRows = listOf(
    listOf(
        KeyDef("qwer", code = 'e'.code, width = 25f, mergedChars = "qwer"),
        KeyDef("t", width = 25f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 25f, mergedChars = "yuh"),
        KeyDef("okp", code = 'o'.code, width = 25f, mergedChars = "okp"),
    ),
    listOf(
        KeyDef("aczx", code = 'a'.code, width = 25f, mergedChars = "aczx"),
        KeyDef("s", width = 25f, longPressChars = "ß$"),
        KeyDef("dfb", code = 'd'.code, width = 25f, mergedChars = "dfb"),
        KeyDef("ijgv", code = 'i'.code, width = 25f, mergedChars = "ijgv"),
    ),
    listOf(
        KeyDef("Del", KeyCode.FORWARD_DELETE, 9f, isSpecial = true),
        KeyDef("\u25c0W", KeyCode.WORD_LEFT, 10f, isSpecial = true),
        KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 10f, isSpecial = true),
        KeyDef("n", width = 21f, longPressChars = "ñ"),
        KeyDef("ml", code = 'l'.code, width = 21f, mergedChars = "ml"),
        KeyDef("\u2190", KeyCode.LEFT, 8f, isSpecial = true),
        KeyDef("\u2192", KeyCode.RIGHT, 8f, isSpecial = true),
        KeyDef("\u232b", KeyCode.DELETE, 13f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 11.5f, isSpecial = true),
        KeyDef("Shift", KeyCode.SHIFT, 7.5f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"-", width = 10f),
        KeyDef(" ", KeyCode.SPACE, 42f),
        KeyDef("?", longPressChars = "!/:;", width = 8.5f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 9f),
        KeyDef("\u21b5", KeyCode.ENTER, 11.5f, isSpecial = true),
    ),
)

private fun mergedPctKey(chars: String, primary: Char, width: Float) =
    KeyDef(label = chars, code = primary.code, width = width, mergedChars = chars)

private fun c16UpperPctRow(w: Float) = listOf(
    mergedPctKey("qwer", 'e', w),
    KeyDef("t", width = w, longPressChars = "5"),
    mergedPctKey("yuh", 'h', w),
    mergedPctKey("okp", 'o', w),
)

private fun c16MiddlePctRow(w: Float) = listOf(
    mergedPctKey("aczx", 'a', w),
    KeyDef("s", width = w, longPressChars = "ß$"),
    mergedPctKey("dfb", 'd', w),
    mergedPctKey("ijgv", 'i', w),
)

private val c16LowTopRow = listOf(
    KeyDef("Shift", KeyCode.SHIFT, 9f, isSpecial = true),
    KeyDef("\u25c0W", KeyCode.WORD_LEFT, 10f, isSpecial = true),
    KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 10f, isSpecial = true),
    KeyDef("n", width = 21f, longPressChars = "ñ"),
    mergedPctKey("ml", 'l', 21f),
    KeyDef("\u2190", KeyCode.LEFT, 8.5f, isSpecial = true),
    KeyDef("\u2192", KeyCode.RIGHT, 8.5f, isSpecial = true),
    KeyDef("Del", KeyCode.FORWARD_DELETE, 12f, isSpecial = true),
)

private val lowGravityBottomRow = listOf(
    KeyDef("?123", KeyCode.SYMBOLS, 14f, isSpecial = true),
    KeyDef(",", longPressChars = "'\"-", width = 13f),
    KeyDef(" ", KeyCode.SPACE, 46f),
    KeyDef("?", longPressChars = "!/:;", width = 8f),
    KeyDef(".", longPressChars = "!?,-;:/", width = 8f),
    KeyDef("\u21b5", KeyCode.ENTER, 11f, isSpecial = true),
)

/**
 * 16D (C16 Down): Low-gravity C16 retaining all 10 familiar C16 groups and vertical order of R0/R1,
 * shifted down onto R1 (49.8% of letters, 25% wide) and R2 (36.3% of letters + 16% Backspace),
 * moving light `n`/`ml` and rare controls upstairs to R0 (10.7% all-tap load).
 */
private val c16dDownRows = listOf(
    c16LowTopRow,
    c16UpperPctRow(25f),
    c16MiddlePctRow(21f) + KeyDef("\u232b", KeyCode.DELETE, 16f, isSpecial = true),
    lowGravityBottomRow,
)

/**
 * 16L (C16 Low): Bottom-heavy C16 keeping identical groups and controls to 16D while placing the
 * heaviest row (`qwer / t / yuh / okp` + 16% Backspace = 48.9% of all taps) directly above Space
 * on R2, cutting letter-to-Space vertical travel by 34% vs C16.
 */
private val c16lLowRows = listOf(
    c16LowTopRow,
    c16MiddlePctRow(25f),
    c16UpperPctRow(21f) + KeyDef("\u232b", KeyCode.DELETE, 16f, isSpecial = true),
    lowGravityBottomRow,
)

/**
 * L10 (Low Deck): Pure 2-row letter deck (0.0% top-row letters, 3.0% R0 all-tap load).
 * Ten uniform 20% (14.16 mm) letter keys on R1 and R2 with vowels ordered AEI / OU on the left
 * and consonants BCD / N / R S T on the right (96.8% phone top-1, 65.9% alternation, 0.790 mean jump).
 */
private val l10LowDeckRows = listOf(
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 8f, isSpecial = true),
        KeyDef("\u25c0W", KeyCode.WORD_LEFT, 13f, isSpecial = true),
        KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 13f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 13f, isSpecial = true),
        KeyDef("\u2192", KeyCode.RIGHT, 13f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"-", width = 13f),
        KeyDef("?", longPressChars = "!/:;", width = 13f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 14f, isSpecial = true),
    ),
    listOf(
        mergedPctKey("ak", 'a', 20f),
        mergedPctKey("ef", 'e', 20f),
        mergedPctKey("ijy", 'i', 20f),
        mergedPctKey("bcd", 'd', 20f),
        mergedPctKey("np", 'n', 20f),
    ),
    listOf(
        mergedPctKey("ogq", 'o', 20f),
        mergedPctKey("uhvx", 'u', 20f),
        mergedPctKey("rm", 'r', 20f),
        mergedPctKey("swz", 's', 20f),
        mergedPctKey("tl", 't', 20f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 14f, isSpecial = true),
        KeyDef("\u21b5", KeyCode.ENTER, 12f, isSpecial = true),
        KeyDef(" ", KeyCode.SPACE, 48f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 10f),
        KeyDef("\u232b", KeyCode.DELETE, 16f, isSpecial = true),
    ),
)

/**
 * K12 (Vowel Split): Astra 6.3's 12-key 2/5/5 bottom-weighted ergonomic layout (max 3 letters/key).
 * Left thumb owns all 5 vowels bottom-up (`ak ef ijy` on R2, `od uhx` on R1); right thumb owns
 * alphabetical consonant anchors (`lw nc rbz` on R1, `sv t` + 15% Backspace on R2, `gpq m` on R0).
 * Delivers 98.5% phone top-1 (99.98% top-3), 67.5% alternation, 4.9% same-key, and 7.6% R0 all-tap load.
 */
private val k12VowelSplitRows = listOf(
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 9f, isSpecial = true),
        KeyDef("\u25c0W", KeyCode.WORD_LEFT, 11f, isSpecial = true),
        KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 11f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 9f, isSpecial = true),
        KeyDef("\u2192", KeyCode.RIGHT, 9f, isSpecial = true),
        mergedPctKey("gpq", 'g', 19f),
        KeyDef("m", width = 19f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 13f, isSpecial = true),
    ),
    listOf(
        mergedPctKey("od", 'o', 22f),
        mergedPctKey("uhx", 'u', 23f),
        mergedPctKey("lw", 'l', 18f),
        mergedPctKey("nc", 'n', 19f),
        mergedPctKey("rbz", 'r', 18f),
    ),
    listOf(
        mergedPctKey("ak", 'a', 17f),
        mergedPctKey("ef", 'e', 17f),
        mergedPctKey("ijy", 'i', 17f),
        mergedPctKey("sv", 's', 17f),
        KeyDef("t", width = 17f, longPressChars = "5"),
        KeyDef("\u232b", KeyCode.DELETE, 15f, isSpecial = true),
    ),
    lowGravityBottomRow,
)

/**
 * 16X (C16 Local): Minimal 5-letter collision correction on 16L keeping identical key rectangles
 * and 21/26 letters on the exact same physical keys as 16L (R->razx, C->cn, B->tb, F->yuf, H->dh).
 * Cuts same-key transitions from 10.4% to 7.7% and lifts phone Top-1 from 95.7% to 96.5%.
 */
private val c16xLocalRows = listOf(
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 9f, isSpecial = true),
        KeyDef("\u25c0W", KeyCode.WORD_LEFT, 10f, isSpecial = true),
        KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 10f, isSpecial = true),
        mergedPctKey("cn", 'n', 21f),
        mergedPctKey("ml", 'l', 21f),
        KeyDef("\u2190", KeyCode.LEFT, 8.5f, isSpecial = true),
        KeyDef("\u2192", KeyCode.RIGHT, 8.5f, isSpecial = true),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 12f, isSpecial = true),
    ),
    listOf(
        mergedPctKey("razx", 'a', 25f),
        KeyDef("s", width = 25f, longPressChars = "ß$"),
        mergedPctKey("dh", 'd', 25f),
        mergedPctKey("ijgv", 'i', 25f),
    ),
    listOf(
        mergedPctKey("qwe", 'e', 21f),
        mergedPctKey("tb", 't', 21f),
        mergedPctKey("yuf", 'u', 21f),
        mergedPctKey("okp", 'o', 21f),
        KeyDef("\u232b", KeyCode.DELETE, 16f, isSpecial = true),
    ),
    lowGravityBottomRow,
)

/**
 * 15R (C15 Split R): 11-key low-gravity C16 splitting `qwer` into `qwe` + dedicated `r` (+285
 * recovered phone words with zero newly introduced collisions vs C16) while moving `?`, `.`, `,`
 * upstairs away from every letter, Backspace, and Space seam.
 */
private val c15rSplitRRows = listOf(
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 9f, isSpecial = true),
        KeyDef("?", longPressChars = "!/:;", width = 13f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 13f),
        KeyDef(",", longPressChars = "'\"-", width = 13f),
        KeyDef("n", width = 24f, longPressChars = "ñ"),
        mergedPctKey("ml", 'l', 28f),
    ),
    listOf(
        mergedPctKey("aczx", 'a', 21f),
        KeyDef("s", width = 18f, longPressChars = "ß$"),
        mergedPctKey("dfb", 'd', 20f),
        mergedPctKey("ijgv", 'i', 22f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 19f, isSpecial = true),
    ),
    listOf(
        mergedPctKey("qwe", 'e', 17f),
        KeyDef("r", width = 17f, longPressChars = "4"),
        KeyDef("t", width = 17f, longPressChars = "5"),
        mergedPctKey("yuh", 'h', 17f),
        mergedPctKey("okp", 'o', 17f),
        KeyDef("\u232b", KeyCode.DELETE, 15f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 12f, isSpecial = true),
        KeyDef("\u25c0W", KeyCode.WORD_LEFT, 8f, isSpecial = true),
        KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 8f, isSpecial = true),
        KeyDef(" ", KeyCode.SPACE, 46f),
        KeyDef("\u2190", KeyCode.LEFT, 8f, isSpecial = true),
        KeyDef("\u2192", KeyCode.RIGHT, 8f, isSpecial = true),
        KeyDef("\u21b5", KeyCode.ENTER, 10f, isSpecial = true),
    ),
)

/**
 * Q12 (Q12 Local): 12-key QWERTY-local low-gravity deck (26/26 letters within 2 QWERTY columns,
 * max 3 letters/key, all 5 vowels separated). Achieves 98.37% phone Top-1 (99.35% bundled phone,
 * 97.61% English 10k), resolves all 18 reported C16 collisions, and keeps R0 all-tap load at 9.4%.
 */
private val q12LocalRows = listOf(
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 9f, isSpecial = true),
        KeyDef("\u25c0W", KeyCode.WORD_LEFT, 11f, isSpecial = true),
        KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 11f, isSpecial = true),
        mergedPctKey("rb", 'r', 22f),
        KeyDef("\u2190", KeyCode.LEFT, 8f, isSpecial = true),
        KeyDef("\u2192", KeyCode.RIGHT, 8f, isSpecial = true),
        KeyDef("m", width = 18f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 13f, isSpecial = true),
    ),
    listOf(
        mergedPctKey("aw", 'a', 20f),
        mergedPctKey("dxc", 'd', 21f),
        mergedPctKey("yhv", 'h', 20f),
        mergedPctKey("ijg", 'i', 18f),
        mergedPctKey("kp", 'p', 21f),
    ),
    listOf(
        mergedPctKey("qsz", 's', 16f),
        mergedPctKey("ef", 'e', 19f),
        KeyDef("t", width = 16f, longPressChars = "5"),
        mergedPctKey("un", 'n', 17f),
        mergedPctKey("ol", 'o', 17f),
        KeyDef("\u232b", KeyCode.DELETE, 15f, isSpecial = true),
    ),
    lowGravityBottomRow,
)

/**
 * 16R (C16 Raised): Directly tests raising the Spacebar center +12.4 mm onto R2 alongside Enter
 * and Backspace, keeping all 10 familiar C16 groups on R0–R1 with telemetry-tuned `qwer 18%` / `t 22%`
 * seam and moving rare punctuation, arrows, and Del onto R3 (2.8% all-tap load, 0.72% 3-row jumps).
 */
private val c16rRaisedRows = listOf(
    listOf(
        mergedPctKey("aczx", 'a', 20f),
        KeyDef("s", width = 18f, longPressChars = "ß$"),
        mergedPctKey("dfb", 'd', 20f),
        mergedPctKey("ijgv", 'i', 22f),
        mergedPctKey("ml", 'l', 20f),
    ),
    listOf(
        mergedPctKey("qwer", 'e', 18f),
        KeyDef("t", width = 22f, longPressChars = "5"),
        mergedPctKey("yuh", 'h', 22f),
        KeyDef("n", width = 17f, longPressChars = "ñ"),
        mergedPctKey("okp", 'o', 21f),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 9f, isSpecial = true),
        KeyDef("?123", KeyCode.SYMBOLS, 15f, isSpecial = true),
        KeyDef(" ", KeyCode.SPACE, 48f),
        KeyDef("\u21b5", KeyCode.ENTER, 12f, isSpecial = true),
        KeyDef("\u232b", KeyCode.DELETE, 16f, isSpecial = true),
    ),
    listOf(
        KeyDef(",", longPressChars = "'\"-", width = 8f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 8f),
        KeyDef("?", longPressChars = "!/:;", width = 8f),
        KeyDef("\u2190", KeyCode.LEFT, 24f, isSpecial = true),
        KeyDef("\u2192", KeyCode.RIGHT, 24f, isSpecial = true),
        KeyDef("\u25c0W", KeyCode.WORD_LEFT, 8f, isSpecial = true),
        KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 8f, isSpecial = true),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 12f, isSpecial = true),
    ),
)

/**
 * Q11 (Q11 Vowel Row): 11-key 2-row QWERTY-local deck with 0.0% top-row letters (2.6% R0 all-tap),
 * max 3 letters/key, all 26 letters in their QWERTY horizontal zone, all 5 vowels across R2 in
 * QWERTY order (`aw ef tu ijg ol`), 52% Space, and 97.77% phone Top-1 (99.98% Top-3).
 */
private val q11VowelRowRows = listOf(
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 9f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"-", width = 15f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 15f),
        KeyDef("?", longPressChars = "!/:;", width = 15f),
        KeyDef("\u25c0W", KeyCode.WORD_LEFT, 14f, isSpecial = true),
        KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 14f, isSpecial = true),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 18f, isSpecial = true),
    ),
    listOf(
        mergedPctKey("qsz", 's', 16f),
        mergedPctKey("dxc", 'd', 16f),
        mergedPctKey("rb", 'r', 16f),
        mergedPctKey("yhv", 'h', 16f),
        KeyDef("m", width = 16f),
        mergedPctKey("nkp", 'n', 20f),
    ),
    listOf(
        mergedPctKey("aw", 'a', 18f),
        mergedPctKey("ef", 'e', 19f),
        mergedPctKey("tu", 't', 16f),
        mergedPctKey("ijg", 'i', 16f),
        mergedPctKey("ol", 'o', 16f),
        KeyDef("\u232b", KeyCode.DELETE, 15f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 22f, isSpecial = true),
        KeyDef(" ", KeyCode.SPACE, 52f),
        KeyDef("\u2190", KeyCode.LEFT, 8f, isSpecial = true),
        KeyDef("\u2192", KeyCode.RIGHT, 8f, isSpecial = true),
        KeyDef("\u21b5", KeyCode.ENTER, 10f, isSpecial = true),
    ),
)

/**
 * C17: 9-Key Uniform 5/5/5 Giant Super-QWERTY (row weight = 5.0u).
 * Compact 10% Shift on Row 2, balanced max 4 letters/key (95.22% clean top-1 / 99.38% top-3).
 */
private val c17C9NineKeyRows = listOf(
    listOf(
        KeyDef("qwer", code = 'e'.code, width = 1.0f, mergedChars = "qwer"),
        KeyDef("t", width = 1.0f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 1.0f, mergedChars = "yuh"),
        KeyDef("okp", code = 'o'.code, width = 1.0f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("aczx", code = 'a'.code, width = 1.0f, mergedChars = "aczx"),
        KeyDef("s", width = 1.0f, longPressChars = "ß$"),
        KeyDef("ijgv", code = 'i'.code, width = 1.0f, mergedChars = "ijgv"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.50f, isSpecial = true),
        KeyDef("dfb", code = 'd'.code, width = 1.45f, mergedChars = "dfb"),
        KeyDef("nml", code = 'n'.code, width = 1.45f, mergedChars = "nml"),
        KeyDef(",", longPressChars = "'\"-", width = 0.80f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.80f),
    ),
    c9BottomRow(5.0f),
)

/**
 * C18: 8-Key Uniform 5/4/5 T9-Killer QWERTY (row weight = 5.0u).
 * Compact 10% Shift on Row 2, all 5 vowels separated, beating classic 8-key T9 by +2.0%
 * (93.93% clean top-1 / 99.19% top-3 vs T9's 91.94% / 98.78%).
 */
private val c18C9EightKeyRows = listOf(
    listOf(
        KeyDef("qwer", code = 'e'.code, width = 1.0f, mergedChars = "qwer"),
        KeyDef("t", width = 1.0f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 1.0f, mergedChars = "yuh"),
        KeyDef("okp", code = 'o'.code, width = 1.0f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("asczx", code = 'a'.code, width = 5f / 4f, mergedChars = "asczx"),
        KeyDef("ijfgv", code = 'i'.code, width = 5f / 4f, mergedChars = "ijfgv"),
        KeyDef("?", longPressChars = "!/:;", width = 5f / 4f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 5f / 4f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.50f, isSpecial = true),
        KeyDef("dbn", code = 'n'.code, width = 1.45f, mergedChars = "dbn"),
        KeyDef("ml", code = 'l'.code, width = 1.45f, mergedChars = "ml"),
        KeyDef(",", longPressChars = "'\"-", width = 0.80f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.80f),
    ),
    c9BottomRow(5.0f),
)

/**
 * C19: 7-Key Uniform 5/4/4 Ultra Giant QWERTY (row weight = 5.0u).
 * Compact 10% Shift on Row 2, balanced max 5 letters/key (`okpl`, `zxacs`, `fijgv`, `dbnm`; 90.16% clean top-1 / 98.66% top-3).
 */
private val c19C9SevenKeyRows = listOf(
    listOf(
        KeyDef("qwer", code = 'e'.code, width = 1.0f, mergedChars = "qwer"),
        KeyDef("t", width = 1.0f, longPressChars = "5"),
        KeyDef("yuh", code = 'h'.code, width = 1.0f, mergedChars = "yuh"),
        KeyDef("okpl", code = 'o'.code, width = 1.0f, mergedChars = "okpl"),
        KeyDef("\u232b", KeyCode.DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("asczx", code = 'a'.code, width = 5f / 4f, mergedChars = "asczx"),
        KeyDef("ijfgv", code = 'i'.code, width = 5f / 4f, mergedChars = "ijfgv"),
        KeyDef("?", longPressChars = "!/:;", width = 5f / 4f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 5f / 4f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.50f, isSpecial = true),
        KeyDef("dbnm", code = 'n'.code, width = 2.70f, mergedChars = "dbnm"),
        KeyDef(",", longPressChars = "'\"-", width = 0.90f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.90f),
    ),
    c9BottomRow(5.0f),
)

/**
 * C20: 6-Key Uniform 4/4/4 Mega QWERTY (row weight = 4.0u).
 * Compact 10% Shift on Row 2, ultra-balanced 4-5 letters on every key with all 5 vowels separated
 * (87.32% clean top-1 / 97.54% top-3).
 */
private val c20C9SixKeyRows = listOf(
    listOf(
        KeyDef("qwer", code = 'e'.code, width = 1.0f, mergedChars = "qwer"),
        KeyDef("tyuh", code = 't'.code, width = 1.0f, mergedChars = "tyuh"),
        KeyDef("okpl", code = 'o'.code, width = 1.0f, mergedChars = "okpl"),
        KeyDef("\u232b", KeyCode.DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("asczx", code = 'a'.code, width = 1.0f, mergedChars = "asczx"),
        KeyDef("ijfgv", code = 'i'.code, width = 1.0f, mergedChars = "ijfgv"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.40f, isSpecial = true),
        KeyDef("dbnm", code = 'n'.code, width = 2.16f, mergedChars = "dbnm"),
        KeyDef(",", longPressChars = "'\"-", width = 0.72f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.72f),
    ),
    c9BottomRow(4.0f),
)

/**
 * C21: 5-Key Uniform 3/4/4 Five-Vowel Paddle (row weight = 4.0u).
 * Compact 10% Shift on Row 2, keeping all 5 vowels strictly isolated (`qzxwer`, `tyuh`, `acsvb`, `okpml`, `dijgfn`;
 * 82.53% clean top-1 / 96.06% top-3).
 */
private val c21C9FiveKeyRows = listOf(
    listOf(
        KeyDef("werqzx", code = 'e'.code, width = 4f / 3f, mergedChars = "werqzx"),
        KeyDef("tyuh", code = 't'.code, width = 4f / 3f, mergedChars = "tyuh"),
        KeyDef("\u232b", KeyCode.DELETE, 4f / 3f, isSpecial = true),
    ),
    listOf(
        KeyDef("ascvb", code = 'a'.code, width = 1.0f, mergedChars = "ascvb"),
        KeyDef("okpml", code = 'o'.code, width = 1.0f, mergedChars = "okpml"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.40f, isSpecial = true),
        KeyDef("ijdfgn", code = 'i'.code, width = 2.16f, mergedChars = "ijdfgn"),
        KeyDef(",", longPressChars = "'\"-", width = 0.72f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.72f),
    ),
    c9BottomRow(4.0f),
)

/**
 * R1: 8-Column, 4-Row Big-Key Quasi-QWERTY (row weight = 8.0u).
 * Widens every core letter by +25% (8.85mm pitch on Pixel 9 Pro XL), groups rare q/z/x/j with
 * promoted ? and ! on Row 3, puts a 2.0u Backspace flush-right, and moves 1.45u Del to the left thumb.
 */
private val r1Big8QuasiRows = listOf(
    listOf(
        KeyDef("w", longPressChars = "2"),
        KeyDef("e", longPressChars = "3éèêë"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("y", longPressChars = "6"),
        KeyDef("u", longPressChars = "7úùûü"),
        KeyDef("i", longPressChars = "8íìîï"),
        KeyDef("o", longPressChars = "9óòôö"),
    ),
    listOf(
        KeyDef("a", longPressChars = "@àáâä"),
        KeyDef("s", longPressChars = "ß$"),
        KeyDef("d"),
        KeyDef("f"),
        KeyDef("g"),
        KeyDef("h"),
        KeyDef("k"),
        KeyDef("l"),
    ),
    listOf(
        KeyDef("c", longPressChars = "ç"),
        KeyDef("v"),
        KeyDef("b"),
        KeyDef("n", longPressChars = "ñ"),
        KeyDef("m"),
        KeyDef("p", longPressChars = "0"),
        KeyDef("\u232b", KeyCode.DELETE, 2.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.65f, isSpecial = true),
        KeyDef("Shift", KeyCode.SHIFT, 1.00f, isSpecial = true),
        KeyDef("q", width = 0.70f, longPressChars = "1"),
        KeyDef("z", width = 0.70f),
        KeyDef("x", width = 0.70f),
        KeyDef("j", width = 0.85f),
        KeyDef("?", width = 1.20f, longPressChars = "/:"),
        KeyDef("!", width = 1.20f, longPressChars = "\"'-"),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.1f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.8f),
        KeyDef(" ", KeyCode.SPACE, 4.0f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.9f),
        KeyDef("\u21b5", KeyCode.ENTER, 1.2f, isSpecial = true),
    ),
)

/**
 * R2: Smart-Merged 9-Col QWERTY (row weight = 9.0u).
 * Merges three empirically near-zero-collision QWERTY-adjacent pairs (q·w = 5.8 ppm, z·x = 1.9 ppm,
 * j·k = 78 ppm), eliminating dead A-row spacers while giving Backspace 2.15u flush-right and Del 1.48u left.
 */
private val r2MergedQwertyRows = listOf(
    listOf(
        KeyDef("qw", code = 'w'.code, width = 1.0f, mergedChars = "qw"),
        KeyDef("e", longPressChars = "3éèêë"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("y", longPressChars = "6"),
        KeyDef("u", longPressChars = "7úùûü"),
        KeyDef("i", longPressChars = "8íìîï"),
        KeyDef("o", longPressChars = "9óòôö"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.48f, isSpecial = true),
        KeyDef("a", width = 0.94f, longPressChars = "@àáâä"),
        KeyDef("s", width = 0.94f, longPressChars = "ß$"),
        KeyDef("d", width = 0.94f),
        KeyDef("f", width = 0.94f),
        KeyDef("g", width = 0.94f),
        KeyDef("h", width = 0.94f),
        KeyDef("jk", code = 'k'.code, width = 0.94f, mergedChars = "jk"),
        KeyDef("l", width = 0.94f),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 1.05f, isSpecial = true),
        KeyDef("zx", code = 'x'.code, width = 0.90f, mergedChars = "zx"),
        KeyDef("c", width = 0.98f, longPressChars = "ç"),
        KeyDef("v", width = 0.98f),
        KeyDef("b", width = 0.98f),
        KeyDef("n", width = 0.98f, longPressChars = "ñ"),
        KeyDef("m", width = 0.98f),
        KeyDef("\u232b", KeyCode.DELETE, 2.15f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.10f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.75f),
        KeyDef("?", longPressChars = "/:", width = 0.75f),
        KeyDef(" ", KeyCode.SPACE, 3.75f),
        KeyDef("!", longPressChars = "\"'-", width = 0.75f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.75f),
        KeyDef("\u21b5", KeyCode.ENTER, 1.15f, isSpecial = true),
    ),
)

/**
 * R3: Split-Center Two-Thumb QWERTY (row weight = 9.6u).
 * Splits familiar left/right QWERTY blocks around a 1.80u center editing column (Del / ⌫ / ✕w)
 * reachable by either thumb, with zero-collision q·z merged on the bottom left.
 */
private val r3SplitQwertyRows = listOf(
    listOf(
        KeyDef("w", width = 0.975f, longPressChars = "2"),
        KeyDef("e", width = 0.975f, longPressChars = "3éèêë"),
        KeyDef("r", width = 0.975f, longPressChars = "4"),
        KeyDef("t", width = 0.975f, longPressChars = "5"),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.80f, isSpecial = true),
        KeyDef("y", width = 0.975f, longPressChars = "6"),
        KeyDef("u", width = 0.975f, longPressChars = "7úùûü"),
        KeyDef("i", width = 0.975f, longPressChars = "8íìîï"),
        KeyDef("o", width = 0.975f, longPressChars = "9óòôö"),
    ),
    listOf(
        KeyDef("a", width = 0.975f, longPressChars = "@àáâä"),
        KeyDef("s", width = 0.975f, longPressChars = "ß$"),
        KeyDef("d", width = 0.975f),
        KeyDef("f", width = 0.975f),
        KeyDef("\u232b", KeyCode.DELETE, 1.80f, isSpecial = true),
        KeyDef("h", width = 0.975f),
        KeyDef("j", width = 0.975f),
        KeyDef("k", width = 0.975f),
        KeyDef("l", width = 0.975f),
    ),
    listOf(
        KeyDef("g", width = 0.975f),
        KeyDef("c", width = 0.975f, longPressChars = "ç"),
        KeyDef("v", width = 0.975f),
        KeyDef("b", width = 0.975f),
        KeyDef("\u2715w", KeyCode.DEL_WORD, 1.80f, isSpecial = true),
        KeyDef("n", width = 0.975f, longPressChars = "ñ"),
        KeyDef("m", width = 0.975f),
        KeyDef("p", width = 0.975f, longPressChars = "0"),
        KeyDef("?", width = 0.975f, longPressChars = "/:"),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 1.05f, isSpecial = true),
        KeyDef("qz", code = 'z'.code, width = 0.85f, mergedChars = "qz"),
        KeyDef("x", width = 0.80f),
        KeyDef(",", longPressChars = "'\"", width = 0.70f),
        KeyDef(" ", KeyCode.SPACE, 3.00f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.75f),
        KeyDef("!", longPressChars = "\"'-", width = 0.70f),
        KeyDef("?123", KeyCode.SYMBOLS, 0.85f, isSpecial = true),
        KeyDef("\u21b5", KeyCode.ENTER, 0.90f, isSpecial = true),
    ),
)

/**
 * R4: Authentic KALQ Split Two-Thumb Layout (Oulasvirta et al., ACM CHI 2013; row weight = 8.5u).
 * Left 16-key consonant block + 0.5u center split + right 12-key vowel block ending in K-A-L-Q,
 * with dual home-row Space keys, massive 2.4u right-thumb Backspace, and separated 1.4u left-thumb Del.
 */
private val r4KalqRows = listOf(
    listOf(
        KeyDef("m"),
        KeyDef("b"),
        KeyDef("w", longPressChars = "1"),
        KeyDef("h", longPressChars = "2"),
        KeyDef("", code = 0, width = 0.5f, isSpacer = true),
        KeyDef("g", longPressChars = "3"),
        KeyDef("t", longPressChars = "4"),
        KeyDef("o", longPressChars = "5óòôö"),
        KeyDef("j", longPressChars = "6"),
    ),
    listOf(
        KeyDef("p", longPressChars = "@"),
        KeyDef("\u2423", KeyCode.SPACE, 1.0f),
        KeyDef("x"),
        KeyDef("c", longPressChars = "ç"),
        KeyDef("", code = 0, width = 0.5f, isSpacer = true),
        KeyDef("i", longPressChars = "7íìîï"),
        KeyDef("e", longPressChars = "8éèêë"),
        KeyDef("\u2423", KeyCode.SPACE, 1.0f),
        KeyDef("u", longPressChars = "9úùûü"),
    ),
    listOf(
        KeyDef("r"),
        KeyDef("y"),
        KeyDef("s", longPressChars = "ß$"),
        KeyDef("z"),
        KeyDef("", code = 0, width = 0.5f, isSpacer = true),
        KeyDef("k"),
        KeyDef("a", longPressChars = "0àáâä"),
        KeyDef("l"),
        KeyDef("q"),
    ),
    listOf(
        KeyDef("d"),
        KeyDef("n", longPressChars = "ñ"),
        KeyDef("f"),
        KeyDef("v"),
        KeyDef("", code = 0, width = 0.5f, isSpacer = true),
        KeyDef("\u232b", KeyCode.DELETE, 2.55f, isSpecial = true),
        KeyDef("\u21b5", KeyCode.ENTER, 1.45f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 1.15f, isSpecial = true),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.65f, isSpecial = true),
        KeyDef("?123", KeyCode.SYMBOLS, 1.10f, isSpecial = true),
        KeyDef("\u2715w", KeyCode.DEL_WORD, 1.00f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.90f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.90f),
        KeyDef("?", longPressChars = "/:", width = 0.90f),
        KeyDef("!", longPressChars = "\"'-", width = 0.90f),
    ),
)

/**
 * R5: Personal Split Two-Thumb Layout optimized on Ernest's 195k Android+PC bigram corpus (row weight = 8.4u).
 * 70.6% thumb alternation, 50/50 left-right load balance, zero-collision q·z merge (3.4 ppm),
 * 2.5u right-thumb Backspace, 1.7u left-thumb Del, promoted ? and !, and wide Space clear of v/b/n.
 */
private val r5ErnestSplitRows = listOf(
    listOf(
        KeyDef("j", longPressChars = "1"),
        KeyDef("b", longPressChars = "2"),
        KeyDef("m", longPressChars = "3"),
        KeyDef("w", longPressChars = "4"),
        KeyDef("", code = 0, width = 0.4f, isSpacer = true),
        KeyDef("p", longPressChars = "5"),
        KeyDef("o", longPressChars = "6óòôö"),
        KeyDef("u", longPressChars = "7úùûü"),
        KeyDef("qz", code = 'z'.code, width = 1.0f, mergedChars = "qz"),
    ),
    listOf(
        KeyDef("x"),
        KeyDef("l"),
        KeyDef("t"),
        KeyDef("s", longPressChars = "ß$"),
        KeyDef("", code = 0, width = 0.4f, isSpacer = true),
        KeyDef("a", longPressChars = "@àáâä"),
        KeyDef("e", longPressChars = "9éèêë"),
        KeyDef("i", longPressChars = "0íìîï"),
        KeyDef("?", longPressChars = "/:"),
    ),
    listOf(
        KeyDef("v"),
        KeyDef("c", longPressChars = "ç"),
        KeyDef("n", longPressChars = "ñ"),
        KeyDef("r"),
        KeyDef("", code = 0, width = 0.4f, isSpacer = true),
        KeyDef("y"),
        KeyDef("h"),
        KeyDef("g"),
        KeyDef("!", longPressChars = "\"'-"),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 1.0f, isSpecial = true),
        KeyDef("k"),
        KeyDef("d"),
        KeyDef("f"),
        KeyDef("", code = 0, width = 0.4f, isSpacer = true),
        KeyDef("\u232b", KeyCode.DELETE, 2.50f, isSpecial = true),
        KeyDef("\u21b5", KeyCode.ENTER, 1.50f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.05f, isSpecial = true),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.70f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.80f),
        KeyDef(" ", KeyCode.SPACE, 3.95f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.90f),
    ),
)

private val qwertyA1Rows = listOf(
    listOf(
        KeyDef("q", longPressChars = "1"),
        KeyDef("w", longPressChars = "2"),
        KeyDef("e", longPressChars = "3éèêë"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("y", longPressChars = "6"),
        KeyDef("u", longPressChars = "7úùûü"),
        KeyDef("i", longPressChars = "8íìîï"),
        KeyDef("o", longPressChars = "9óòôö"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("a", width = 0.95f, longPressChars = "@àáâä"),
        KeyDef("s", width = 0.95f, longPressChars = "ß$"),
        KeyDef("d", width = 0.95f),
        KeyDef("f", width = 0.95f),
        KeyDef("g", width = 0.95f),
        KeyDef("h", width = 0.95f),
        KeyDef("j", width = 0.95f),
        KeyDef("k", width = 0.95f),
        KeyDef("l", width = 0.95f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.45f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.90f, isSpecial = true),
        KeyDef("z", width = 0.90f),
        KeyDef("x", width = 0.90f),
        KeyDef("c", width = 0.95f, longPressChars = "ç"),
        KeyDef("v", width = 0.95f),
        KeyDef("b", width = 0.95f),
        KeyDef("n", width = 1.00f, longPressChars = "ñ"),
        KeyDef("m", width = 1.05f),
        KeyDef("\u2191", KeyCode.UP, 0.95f, isSpecial = true, flickHint = "\u21e4", flickActionCode = KeyCode.HOME),
        KeyDef("\u232b", KeyCode.DELETE, 1.45f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.05f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.70f),
        KeyDef(" ", KeyCode.SPACE, 3.55f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.70f),
        KeyDef("\u2190", KeyCode.LEFT, 0.90f, isSpecial = true, flickHint = "\u00ab", flickActionCode = KeyCode.WORD_LEFT),
        KeyDef("\u2193", KeyCode.DOWN, 0.90f, isSpecial = true, flickHint = "\u21e5", flickActionCode = KeyCode.END),
        KeyDef("\u2192", KeyCode.RIGHT, 0.90f, isSpecial = true, flickHint = "\u00bb", flickActionCode = KeyCode.WORD_RIGHT),
        KeyDef("\u21b5", KeyCode.ENTER, 1.30f, isSpecial = true),
    ),
)

private val qwertyA2Rows = listOf(
    listOf(
        KeyDef("\u21e4", KeyCode.HOME, 1.10f, isSpecial = true),
        KeyDef("\u25c0W", KeyCode.WORD_LEFT, 1.45f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 1.25f, isSpecial = true),
        KeyDef("\u2191", KeyCode.UP, 1.20f, isSpecial = true),
        KeyDef("\u2193", KeyCode.DOWN, 1.20f, isSpecial = true),
        KeyDef("\u2192", KeyCode.RIGHT, 1.25f, isSpecial = true),
        KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 1.45f, isSpecial = true),
        KeyDef("\u21e5", KeyCode.END, 1.10f, isSpecial = true),
    ),
    listOf(
        KeyDef("q", longPressChars = "1"),
        KeyDef("w", longPressChars = "2"),
        KeyDef("e", longPressChars = "3éèêë"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("y", longPressChars = "6"),
        KeyDef("u", longPressChars = "7úùûü"),
        KeyDef("i", longPressChars = "8íìîï"),
        KeyDef("o", longPressChars = "9óòôö"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("a", width = 0.95f, longPressChars = "@àáâä"),
        KeyDef("s", width = 0.95f, longPressChars = "ß$"),
        KeyDef("d", width = 0.95f),
        KeyDef("f", width = 0.95f),
        KeyDef("g", width = 0.95f),
        KeyDef("h", width = 0.95f),
        KeyDef("j", width = 0.95f),
        KeyDef("k", width = 0.95f),
        KeyDef("l", width = 0.95f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.45f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.95f, isSpecial = true),
        KeyDef("z", width = 0.95f),
        KeyDef("x", width = 0.95f),
        KeyDef("c", width = 1.05f, longPressChars = "ç"),
        KeyDef("v", width = 1.05f),
        KeyDef("b", width = 1.05f),
        KeyDef("n", width = 1.10f, longPressChars = "ñ"),
        KeyDef("m", width = 1.05f),
        KeyDef("\u232b", KeyCode.DELETE, 1.85f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.2f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.8f),
        KeyDef(" ", KeyCode.SPACE, 5.7f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.9f),
        KeyDef("\u21b5", KeyCode.ENTER, 1.4f, isSpecial = true),
    ),
)

private val qwertyA3Rows = listOf(
    listOf(
        KeyDef("\u25c0W", KeyCode.WORD_LEFT, 1.15f, isSpecial = true),
        KeyDef("q", width = 0.885f, longPressChars = "1"),
        KeyDef("w", width = 0.885f, longPressChars = "2"),
        KeyDef("e", width = 0.885f, longPressChars = "3éèêë"),
        KeyDef("r", width = 0.885f, longPressChars = "4"),
        KeyDef("t", width = 0.885f, longPressChars = "5"),
        KeyDef("y", width = 0.885f, longPressChars = "6"),
        KeyDef("u", width = 0.885f, longPressChars = "7úùûü"),
        KeyDef("i", width = 0.885f, longPressChars = "8íìîï"),
        KeyDef("o", width = 0.885f, longPressChars = "9óòôö"),
        KeyDef("p", width = 0.885f, longPressChars = "0"),
    ),
    listOf(
        KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 1.15f, isSpecial = true),
        KeyDef("a", width = 0.885f, longPressChars = "@àáâä"),
        KeyDef("s", width = 0.885f, longPressChars = "ß$"),
        KeyDef("d", width = 0.885f),
        KeyDef("f", width = 0.885f),
        KeyDef("g", width = 0.885f),
        KeyDef("h", width = 0.885f),
        KeyDef("j", width = 0.885f),
        KeyDef("k", width = 0.885f),
        KeyDef("l", width = 0.885f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 0.885f, isSpecial = true),
    ),
    listOf(
        KeyDef("Sel", KeyCode.SELECT_TOGGLE, 1.15f, isSpecial = true),
        KeyDef("Shift", KeyCode.SHIFT, 0.885f, isSpecial = true),
        KeyDef("z", width = 0.885f),
        KeyDef("x", width = 0.885f),
        KeyDef("c", width = 0.885f, longPressChars = "ç"),
        KeyDef("v", width = 0.885f),
        KeyDef("b", width = 0.885f),
        KeyDef("n", width = 0.885f, longPressChars = "ñ"),
        KeyDef("m", width = 0.885f),
        KeyDef("\u2191", KeyCode.UP, 0.885f, isSpecial = true, flickHint = "\u21e4", flickActionCode = KeyCode.HOME),
        KeyDef("\u232b", KeyCode.DELETE, 0.885f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.15f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.65f),
        KeyDef(" ", KeyCode.SPACE, 3.55f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.65f),
        KeyDef("\u2190", KeyCode.LEFT, 0.90f, isSpecial = true, flickHint = "\u00ab", flickActionCode = KeyCode.WORD_LEFT),
        KeyDef("\u2193", KeyCode.DOWN, 0.90f, isSpecial = true, flickHint = "\u21e5", flickActionCode = KeyCode.END),
        KeyDef("\u2192", KeyCode.RIGHT, 0.90f, isSpecial = true, flickHint = "\u00bb", flickActionCode = KeyCode.WORD_RIGHT),
        KeyDef("\u21b5", KeyCode.ENTER, 1.30f, isSpecial = true),
    ),
)

private val qwertyRows = listOf(
    listOf(
        KeyDef("q", longPressChars = "1"),
        KeyDef("w", longPressChars = "2"),
        KeyDef("e", longPressChars = "3éèêë"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("y", longPressChars = "6"),
        KeyDef("u", longPressChars = "7úùûü"),
        KeyDef("i", longPressChars = "8íìîï"),
        KeyDef("o", longPressChars = "9óòôö"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("", code = 0, width = 0.5f, isSpacer = true),
        KeyDef("a", longPressChars = "@àáâä"),
        KeyDef("s", longPressChars = "ß$"),
        KeyDef("d"),
        KeyDef("f"),
        KeyDef("g"),
        KeyDef("h"),
        KeyDef("j"),
        KeyDef("k"),
        KeyDef("l"),
        KeyDef("", code = 0, width = 0.5f, isSpacer = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 1.15f, isSpecial = true),
        KeyDef("z", width = 0.95f),
        KeyDef("x", width = 0.95f),
        KeyDef("c", width = 1.05f, longPressChars = "ç"),
        KeyDef("v", width = 1.05f),
        KeyDef("b", width = 1.05f),
        KeyDef("n", width = 1.00f, longPressChars = "ñ"),
        KeyDef("m", width = 1.00f),
        KeyDef("\u232b", KeyCode.DELETE, 1.80f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.10f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.75f),
        KeyDef(" ", KeyCode.SPACE, 4.55f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.75f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.45f, isSpecial = true),
        KeyDef("\u21b5", KeyCode.ENTER, 1.40f, isSpecial = true),
    ),
)

private val symbols1Rows = listOf(
    listOf(
        KeyDef("1"), KeyDef("2"), KeyDef("3"), KeyDef("4"), KeyDef("5"),
        KeyDef("6"), KeyDef("7"), KeyDef("8"), KeyDef("9"), KeyDef("0"),
    ),
    listOf(
        KeyDef("@"), KeyDef("#"), KeyDef("$"), KeyDef("%"), KeyDef("&"),
        KeyDef("-", longPressChars = "\u2014\u2013_"), KeyDef("+"), KeyDef("("), KeyDef(")"),
    ),
    listOf(
        KeyDef("=\\<", KeyCode.SYMBOLS, 1.5f, isSpecial = true),
        KeyDef("*"), KeyDef("\""), KeyDef("'"), KeyDef(":"),
        KeyDef(";"), KeyDef("!"), KeyDef("?"),
        KeyDef("\u232b", KeyCode.DELETE, 1.5f, isSpecial = true),
    ),
    listOf(
        KeyDef("ABC", KeyCode.LETTERS, 1.3f, isSpecial = true),
        KeyDef(",", width = 0.9f),
        KeyDef(" ", KeyCode.SPACE, 4.5f),
        KeyDef(".", width = 0.9f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.1f, isSpecial = true),
        KeyDef("\u21b5", KeyCode.ENTER, 1.3f, isSpecial = true),
    ),
)

private val symbols2Rows = listOf(
    listOf(
        KeyDef("~"), KeyDef("`"), KeyDef("|"), KeyDef("\u2022"), KeyDef("^"),
        KeyDef("{"), KeyDef("}"), KeyDef("["), KeyDef("]"), KeyDef("\\"),
    ),
    listOf(
        KeyDef("_"), KeyDef("/"), KeyDef("<"), KeyDef(">"), KeyDef("="),
        KeyDef("\u2014"), KeyDef("\u2026"), KeyDef("\u201c"), KeyDef("\u201d"),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.5f, isSpecial = true),
        KeyDef("!"), KeyDef("@"), KeyDef("#"), KeyDef("$"),
        KeyDef("%"), KeyDef("&"), KeyDef("?"),
        KeyDef("\u232b", KeyCode.DELETE, 1.5f, isSpecial = true),
    ),
    listOf(
        KeyDef("ABC", KeyCode.LETTERS, 1.3f, isSpecial = true),
        KeyDef(",", width = 0.9f),
        KeyDef(" ", KeyCode.SPACE, 4.5f),
        KeyDef(".", width = 0.9f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.1f, isSpecial = true),
        KeyDef("\u21b5", KeyCode.ENTER, 1.3f, isSpecial = true),
    ),
)

private val numberPadRows = listOf(
    listOf(KeyDef("7"), KeyDef("8"), KeyDef("9"), KeyDef("-")),
    listOf(KeyDef("4"), KeyDef("5"), KeyDef("6"), KeyDef(",")),
    listOf(KeyDef("1"), KeyDef("2"), KeyDef("3"), KeyDef("\u232b", KeyCode.DELETE, 1f, isSpecial = true)),
    listOf(
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1f, isSpecial = true),
        KeyDef("0"),
        KeyDef("."),
        KeyDef("\u21b5", KeyCode.ENTER, 1f, isSpecial = true),
    ),
)

private val phonePadRows = listOf(
    listOf(KeyDef("1"), KeyDef("2"), KeyDef("3")),
    listOf(KeyDef("4"), KeyDef("5"), KeyDef("6")),
    listOf(KeyDef("7"), KeyDef("8"), KeyDef("9")),
    listOf(
        KeyDef("+"),
        KeyDef("0"),
        KeyDef("\u232b", KeyCode.DELETE, 1f, isSpecial = true),
    ),
)

private val navRows = listOf(
    listOf(
        KeyDef("Select", KeyCode.SELECT_TOGGLE, isSpecial = true),
        KeyDef("Home", KeyCode.HOME, isSpecial = true),
        KeyDef("\u2191", KeyCode.UP, isSpecial = true),
        KeyDef("End", KeyCode.END, isSpecial = true),
        KeyDef("\u25c0 Err", KeyCode.ERR_PREV, isSpecial = true),
    ),
    listOf(
        KeyDef("\u25c0 Word", KeyCode.WORD_LEFT, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, isSpecial = true),
        KeyDef("\u2193", KeyCode.DOWN, isSpecial = true),
        KeyDef("\u2192", KeyCode.RIGHT, isSpecial = true),
        KeyDef("Word \u25b6", KeyCode.WORD_RIGHT, isSpecial = true),
    ),
    listOf(
        KeyDef("\u2190\u2715", KeyCode.DEL_WORD_BEFORE, isSpecial = true),
        KeyDef("\u2715w", KeyCode.DEL_WORD, isSpecial = true),
        KeyDef("\u2715\u2192", KeyCode.DEL_WORD_AFTER, isSpecial = true),
        KeyDef("Err \u25b6", KeyCode.ERR_NEXT, isSpecial = true),
        KeyDef("\u232b", KeyCode.DELETE, isSpecial = true),
    ),
    listOf(
        KeyDef("ABC", KeyCode.LETTERS, 1.3f, isSpecial = true),
        KeyDef(" ", KeyCode.SPACE, 5.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
        KeyDef("\u21b5", KeyCode.ENTER, 1.4f, isSpecial = true),
    ),
)
