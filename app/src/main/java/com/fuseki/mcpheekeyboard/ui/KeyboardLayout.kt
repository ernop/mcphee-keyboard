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
     * Authoritative long-press popup options for this key:
     * - Merged keys expose ONLY the letters printed on the keycap, in exact keycap left-to-right
     *   reading order (no hidden digits or diacritics).
     * - Single keys expose their declared [longPressChars].
     */
    fun effectiveLongPressChars(): String = when {
        mergedChars.length >= 2 -> mergedChars.lowercase()
        else -> longPressChars
    }

    /**
     * Preferred under-thumb default index when the long-press popup opens:
     * - Merged keys default to the highest-frequency non-primary letter on the key (since plain
     *   tap already emits [primaryLetter]), keeping popup cell order strictly aligned with the keycap.
     * - Single keys default to index 0 (the corner hint character).
     */
    fun defaultLongPressIndex(): Int {
        val options = effectiveLongPressChars()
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

        /**
         * Returns the canonical 2D [KeyGeometry] for [qwertyDesign] so spatial typo decoding,
         * merged-key zero-cost disambiguation, and per-layout touch calibration stay aligned.
         */
        @Synchronized
        fun computeKeyGeometry(qwertyDesign: PrefsStore.QwertyDesign): KeyGeometry {
            geometryCache[qwertyDesign]?.let { return it }
            val built = when (qwertyDesign) {
                PrefsStore.QwertyDesign.CLASSIC,
                PrefsStore.QwertyDesign.A1_INVERTED_T,
                PrefsStore.QwertyDesign.A2_NAV_STRIP,
                PrefsStore.QwertyDesign.A3_ONE_HANDED,
                -> SwipeGeometry.DEFAULT_GEOMETRY
                else -> buildGeometryFromRows(QWERTY.getRows(includeNumberRow = false, qwertyDesign = qwertyDesign))
            }
            geometryCache[qwertyDesign] = built
            return built
        }

        /**
         * Median normalized letter key width fraction for a row-list layout, used identically by
         * [computeKeyGeometry] and `KeyboardView.buildCoordMapper`.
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
        KeyDef("q\u00b7w", code = 'w'.code, width = 1.0f, mergedChars = "qw"),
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
        KeyDef("q\u00b7w", code = 'w'.code, width = 1.0f, mergedChars = "qw"),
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
        KeyDef("z\u00b7x", code = 'x'.code, width = 0.85f, mergedChars = "zx"),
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
        KeyDef("q\u00b7w", code = 'w'.code, width = 1.0f, mergedChars = "qw"),
        KeyDef("e", longPressChars = "3éèêë"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("y", longPressChars = "6"),
        KeyDef("u", longPressChars = "7úùûü"),
        KeyDef("i\u00b7j", code = 'i'.code, width = 1.0f, mergedChars = "ij"),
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
        KeyDef("z\u00b7x", code = 'x'.code, width = 0.90f, mergedChars = "zx"),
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
        KeyDef("j\u00b7q\u00b7x\u00b7z", code = 'j'.code, width = 0.95f, mergedChars = "jqxz"),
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
        KeyDef("y\u00b7u", code = 'u'.code, width = 1.0f, mergedChars = "yu"),
        KeyDef("i\u00b7j", code = 'i'.code, width = 1.0f, mergedChars = "ij"),
        KeyDef("o", longPressChars = "9óòôö"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("a\u00b7q", code = 'a'.code, width = 0.83f, mergedChars = "aq"),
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
        KeyDef("z\u00b7x", code = 'x'.code, width = 0.80f, mergedChars = "zx"),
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
        KeyDef("w\u00b7e", code = 'e'.code, width = 1.0f, mergedChars = "we"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("y\u00b7u", code = 'u'.code, width = 1.0f, mergedChars = "yu"),
        KeyDef("i\u00b7j", code = 'i'.code, width = 1.0f, mergedChars = "ij"),
        KeyDef("o\u00b7k", code = 'o'.code, width = 1.0f, mergedChars = "ok"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("a\u00b7q", code = 'a'.code, width = 0.82f, mergedChars = "aq"),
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
        KeyDef("z\u00b7x", code = 'x'.code, width = 0.70f, mergedChars = "zx"),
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
        KeyDef("w\u00b7e", code = 'e'.code, width = 1.0f, mergedChars = "we"),
        KeyDef("r", longPressChars = "4"),
        KeyDef("t", longPressChars = "5"),
        KeyDef("y\u00b7u\u00b7h", code = 'h'.code, width = 1.0f, mergedChars = "yuh"),
        KeyDef("i\u00b7j", code = 'i'.code, width = 1.0f, mergedChars = "ij"),
        KeyDef("o\u00b7k", code = 'o'.code, width = 1.0f, mergedChars = "ok"),
        KeyDef("p", longPressChars = "0"),
    ),
    listOf(
        KeyDef("a\u00b7q", code = 'a'.code, width = 0.92f, mergedChars = "aq"),
        KeyDef("s", width = 0.92f, longPressChars = "ß$"),
        KeyDef("d", width = 0.92f),
        KeyDef("f", width = 0.92f),
        KeyDef("g\u00b7v", code = 'g'.code, width = 0.92f, mergedChars = "gv"),
        KeyDef("l", width = 0.92f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.48f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.85f, isSpecial = true),
        KeyDef("z\u00b7x", code = 'x'.code, width = 0.82f, mergedChars = "zx"),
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
 * C9: 18-Key Balanced 8/8/8 Super-QWERTY (row weight = 8.0u; Option A + l down + ? up + ← Space →).
 * - Row 0 (8 keys): q·z·x rare corner (0.38% freq) shifts w·e inward to x=18% under the natural
 *   left-thumb arc, ending with wide 19.5% ⌫ flush right.
 * - Row 1 (8 equal 1.0u keys): pure a s d f g·v i·j + promoted ? + normal-width 1.0u Del right below ⌫.
 * - Row 2 (8 keys): half-width Shift + c b n m l + , . right below ?/Del.
 * - Row 3 (symmetric 5 keys): ?123 | ← | centered 50% Space (25%..75%, covering 100% of Ernest's
 *   measured 0.50..0.63 landing band) | → | ↵ (! stays in ?123 + long-press of ?/.).
 */
private val c9SuperNavRows = listOf(
    listOf(
        KeyDef("q\u00b7z\u00b7x", code = 'x'.code, width = 0.85f, mergedChars = "qzx"),
        KeyDef("w\u00b7e", code = 'e'.code, width = 1.00f, mergedChars = "we"),
        KeyDef("r", width = 0.92f, longPressChars = "4"),
        KeyDef("t", width = 0.92f, longPressChars = "5"),
        KeyDef("y\u00b7u\u00b7h", code = 'h'.code, width = 0.95f, mergedChars = "yuh"),
        KeyDef("o\u00b7k", code = 'o'.code, width = 0.92f, mergedChars = "ok"),
        KeyDef("p", width = 0.88f, longPressChars = "0"),
        KeyDef("\u232b", KeyCode.DELETE, 1.56f, isSpecial = true),
    ),
    listOf(
        KeyDef("a", width = 1.0f, longPressChars = "@àáâä"),
        KeyDef("s", width = 1.0f, longPressChars = "ß$"),
        KeyDef("d", width = 1.0f),
        KeyDef("f", width = 1.0f),
        KeyDef("g\u00b7v", code = 'g'.code, width = 1.0f, mergedChars = "gv"),
        KeyDef("i\u00b7j", code = 'i'.code, width = 1.0f, mergedChars = "ij"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.72f, isSpecial = true),
        KeyDef("c", width = 1.04f, longPressChars = "ç"),
        KeyDef("b", width = 1.04f),
        KeyDef("n", width = 1.04f, longPressChars = "ñ"),
        KeyDef("m", width = 1.04f),
        KeyDef("l", width = 1.04f),
        KeyDef(",", longPressChars = "'\"-", width = 1.04f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 1.04f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.05f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 0.95f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef(" ", KeyCode.SPACE, 4.00f),
        KeyDef("\u2192", KeyCode.RIGHT, 0.95f, isSpecial = true, flickHint = "\u00bb"),
        KeyDef("\u21b5", KeyCode.ENTER, 1.05f, isSpecial = true),
    ),
)

/**
 * C10: 16-Key 8/7/7 C9 (row weight = 8.0u).
 * Adds two adjacent horizontal merges to C9 (`g·v + i·j -> i·j·g·v` on Row 1, `m + l -> m·l` on Row 2):
 * 99.71% online top-1 / 100.00% top-3 on 24.6k real tokens while widening Row 1 to 10.2mm and Row 2 to 11.0mm.
 */
private val c10C9SixColRows = listOf(
    listOf(
        KeyDef("q\u00b7z\u00b7x", code = 'x'.code, width = 0.85f, mergedChars = "qzx"),
        KeyDef("w\u00b7e", code = 'e'.code, width = 1.00f, mergedChars = "we"),
        KeyDef("r", width = 0.92f, longPressChars = "4"),
        KeyDef("t", width = 0.92f, longPressChars = "5"),
        KeyDef("y\u00b7u\u00b7h", code = 'h'.code, width = 0.95f, mergedChars = "yuh"),
        KeyDef("o\u00b7k", code = 'o'.code, width = 0.92f, mergedChars = "ok"),
        KeyDef("p", width = 0.88f, longPressChars = "0"),
        KeyDef("\u232b", KeyCode.DELETE, 1.56f, isSpecial = true),
    ),
    listOf(
        KeyDef("a", width = 1.15f, longPressChars = "@àáâä"),
        KeyDef("s", width = 1.15f, longPressChars = "ß$"),
        KeyDef("d", width = 1.15f),
        KeyDef("f", width = 1.15f),
        KeyDef("i\u00b7j\u00b7g\u00b7v", code = 'i'.code, width = 1.20f, mergedChars = "ijgv"),
        KeyDef("?", longPressChars = "!/:;", width = 1.10f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.10f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.72f, isSpecial = true),
        KeyDef("c", width = 1.24f, longPressChars = "ç"),
        KeyDef("b", width = 1.24f),
        KeyDef("n", width = 1.24f, longPressChars = "ñ"),
        KeyDef("m\u00b7l", code = 'l'.code, width = 1.28f, mergedChars = "ml"),
        KeyDef(",", longPressChars = "'\"-", width = 1.14f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 1.14f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.05f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 0.95f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef(" ", KeyCode.SPACE, 4.00f),
        KeyDef("\u2192", KeyCode.RIGHT, 0.95f, isSpecial = true, flickHint = "\u00bb"),
        KeyDef("\u21b5", KeyCode.ENTER, 1.05f, isSpecial = true),
    ),
)

/**
 * C11: 15-Key Symmetric 7/7/7 C9 (row weight = 7.0u; 10.1mm keys across all 3 rows, 23.6% top ⌫!).
 * Merges `o·k + l -> o·k·l` (Row 2 beside m), `g·v + i·j -> i·j·g·v` (Row 1), and `c + b -> c·b` (Row 2):
 * 99.60% online top-1 / 100.00% top-3 on 24.6k real tokens.
 */
private val c11C9SixCol15kRows = listOf(
    listOf(
        KeyDef("q\u00b7z\u00b7x", code = 'x'.code, width = 0.78f, mergedChars = "qzx"),
        KeyDef("w\u00b7e", code = 'e'.code, width = 0.95f, mergedChars = "we"),
        KeyDef("r", width = 0.90f, longPressChars = "4"),
        KeyDef("t", width = 0.90f, longPressChars = "5"),
        KeyDef("y\u00b7u\u00b7h", code = 'h'.code, width = 0.92f, mergedChars = "yuh"),
        KeyDef("p", width = 0.90f, longPressChars = "0"),
        KeyDef("\u232b", KeyCode.DELETE, 1.65f, isSpecial = true),
    ),
    listOf(
        KeyDef("a", width = 1.0f, longPressChars = "@àáâä"),
        KeyDef("s", width = 1.0f, longPressChars = "ß$"),
        KeyDef("d", width = 1.0f),
        KeyDef("f", width = 1.0f),
        KeyDef("i\u00b7j\u00b7g\u00b7v", code = 'i'.code, width = 1.0f, mergedChars = "ijgv"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.64f, isSpecial = true),
        KeyDef("c\u00b7b", code = 'c'.code, width = 1.10f, mergedChars = "cb"),
        KeyDef("n", width = 1.10f, longPressChars = "ñ"),
        KeyDef("m", width = 1.10f),
        KeyDef("o\u00b7k\u00b7l", code = 'o'.code, width = 1.10f, mergedChars = "okl"),
        KeyDef(",", longPressChars = "'\"-", width = 0.98f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.98f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 0.92f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 0.83f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef(" ", KeyCode.SPACE, 3.50f),
        KeyDef("\u2192", KeyCode.RIGHT, 0.83f, isSpecial = true, flickHint = "\u00bb"),
        KeyDef("\u21b5", KeyCode.ENTER, 0.92f, isSpecial = true),
    ),
)

/**
 * C12: 14-Key 7/7/6 C9 (row weight = 7.0u; 23.6% top ⌫ + giant 14.4mm Row 2 letters!).
 * Folds `c` up into `a·c` and `b` up into `f·b` from C11 (99.44% online top-1 / 100.00% top-3),
 * leaving only n/m/o·k·l on Row 2 beside wide , and .
 */
private val c12C9SixCol14kRows = listOf(
    listOf(
        KeyDef("q\u00b7z\u00b7x", code = 'x'.code, width = 0.78f, mergedChars = "qzx"),
        KeyDef("w\u00b7e", code = 'e'.code, width = 0.95f, mergedChars = "we"),
        KeyDef("r", width = 0.90f, longPressChars = "4"),
        KeyDef("t", width = 0.90f, longPressChars = "5"),
        KeyDef("y\u00b7u\u00b7h", code = 'h'.code, width = 0.92f, mergedChars = "yuh"),
        KeyDef("p", width = 0.90f, longPressChars = "0"),
        KeyDef("\u232b", KeyCode.DELETE, 1.65f, isSpecial = true),
    ),
    listOf(
        KeyDef("a\u00b7c", code = 'a'.code, width = 1.0f, mergedChars = "ac"),
        KeyDef("s", width = 1.0f, longPressChars = "ß$"),
        KeyDef("d", width = 1.0f),
        KeyDef("f\u00b7b", code = 'f'.code, width = 1.0f, mergedChars = "fb"),
        KeyDef("i\u00b7j\u00b7g\u00b7v", code = 'i'.code, width = 1.0f, mergedChars = "ijgv"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.64f, isSpecial = true),
        KeyDef("n", width = 1.42f, longPressChars = "ñ"),
        KeyDef("m", width = 1.42f),
        KeyDef("o\u00b7k\u00b7l", code = 'o'.code, width = 1.42f, mergedChars = "okl"),
        KeyDef(",", longPressChars = "'\"-", width = 1.05f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 1.05f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 0.92f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 0.83f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef(" ", KeyCode.SPACE, 3.50f),
        KeyDef("\u2192", KeyCode.RIGHT, 0.83f, isSpecial = true, flickHint = "\u00bb"),
        KeyDef("\u21b5", KeyCode.ENTER, 0.92f, isSpecial = true),
    ),
)

/**
 * C13: 13-Key 7/6/6 C9 (row weight = 6.0u; 11.8mm Row 1 + 14.2mm Row 2 + 23.3% top ⌫!).
 * Merges adjacent `d + f·b -> d·f·b` on Row 1 of C12 (99.18% online top-1 / 99.99% top-3; max 4 letters/key).
 */
private val c13C9FiveCol13kRows = listOf(
    listOf(
        KeyDef("q\u00b7z\u00b7x", code = 'x'.code, width = 0.68f, mergedChars = "qzx"),
        KeyDef("w\u00b7e", code = 'e'.code, width = 0.82f, mergedChars = "we"),
        KeyDef("r", width = 0.78f, longPressChars = "4"),
        KeyDef("t", width = 0.78f, longPressChars = "5"),
        KeyDef("y\u00b7u\u00b7h", code = 'h'.code, width = 0.80f, mergedChars = "yuh"),
        KeyDef("p", width = 0.74f, longPressChars = "0"),
        KeyDef("\u232b", KeyCode.DELETE, 1.40f, isSpecial = true),
    ),
    listOf(
        KeyDef("a\u00b7c", code = 'a'.code, width = 1.0f, mergedChars = "ac"),
        KeyDef("s", width = 1.0f, longPressChars = "ß$"),
        KeyDef("d\u00b7f\u00b7b", code = 'd'.code, width = 1.0f, mergedChars = "dfb"),
        KeyDef("i\u00b7j\u00b7g\u00b7v", code = 'i'.code, width = 1.0f, mergedChars = "ijgv"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.56f, isSpecial = true),
        KeyDef("n", width = 1.20f, longPressChars = "ñ"),
        KeyDef("m", width = 1.20f),
        KeyDef("o\u00b7k\u00b7l", code = 'o'.code, width = 1.20f, mergedChars = "okl"),
        KeyDef(",", longPressChars = "'\"-", width = 0.92f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.92f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 0.78f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 0.72f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef(" ", KeyCode.SPACE, 3.00f),
        KeyDef("\u2192", KeyCode.RIGHT, 0.72f, isSpecial = true, flickHint = "\u00bb"),
        KeyDef("\u21b5", KeyCode.ENTER, 0.78f, isSpecial = true),
    ),
)

/**
 * C14: 12-Key Symmetric 6/6/6 Mega C9 (row weight = 6.0u; 11.8mm+ keys across ALL 3 rows, 24% top ⌫!).
 * Adds `w·e + r -> w·e·r` on Row 0 of C13 (98.73% online top-1 / 99.98% top-3; max 4 letters/key),
 * creating an ultra-clean 6/6/6 grid with q·z·x still keeping e comfortably inward.
 */
private val c14C9FiveCol12kRows = listOf(
    listOf(
        KeyDef("q\u00b7z\u00b7x", code = 'x'.code, width = 0.76f, mergedChars = "qzx"),
        KeyDef("w\u00b7e\u00b7r", code = 'e'.code, width = 1.00f, mergedChars = "wer"),
        KeyDef("t", width = 0.94f, longPressChars = "5"),
        KeyDef("y\u00b7u\u00b7h", code = 'h'.code, width = 0.96f, mergedChars = "yuh"),
        KeyDef("p", width = 0.90f, longPressChars = "0"),
        KeyDef("\u232b", KeyCode.DELETE, 1.44f, isSpecial = true),
    ),
    listOf(
        KeyDef("a\u00b7c", code = 'a'.code, width = 1.0f, mergedChars = "ac"),
        KeyDef("s", width = 1.0f, longPressChars = "ß$"),
        KeyDef("d\u00b7f\u00b7b", code = 'd'.code, width = 1.0f, mergedChars = "dfb"),
        KeyDef("i\u00b7j\u00b7g\u00b7v", code = 'i'.code, width = 1.0f, mergedChars = "ijgv"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.56f, isSpecial = true),
        KeyDef("n", width = 1.20f, longPressChars = "ñ"),
        KeyDef("m", width = 1.20f),
        KeyDef("o\u00b7k\u00b7l", code = 'o'.code, width = 1.20f, mergedChars = "okl"),
        KeyDef(",", longPressChars = "'\"-", width = 0.92f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.92f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 0.78f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 0.72f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef(" ", KeyCode.SPACE, 3.00f),
        KeyDef("\u2192", KeyCode.RIGHT, 0.72f, isSpecial = true, flickHint = "\u00bb"),
        KeyDef("\u21b5", KeyCode.ENTER, 0.78f, isSpecial = true),
    ),
)

/**
 * C15: 11-Key 6/6/5 Giant C9 (row weight = 6.0u; 24% top ⌫, 11.8mm Rows 0-1, 20.8mm n & m·l!).
 * Extreme Option A evolution keeping q·z·x in Row 0 Col 0 so e stays inward, merging o·k·p, i·j·g·v·f·b,
 * and m·l while keeping all 5 vowels separate (98.51% online top-1 / 99.94% top-3).
 */
private val c15C9FourCol10kRows = listOf(
    listOf(
        KeyDef("q\u00b7z\u00b7x", code = 'x'.code, width = 0.76f, mergedChars = "qzx"),
        KeyDef("w\u00b7e\u00b7r", code = 'e'.code, width = 1.00f, mergedChars = "wer"),
        KeyDef("t", width = 0.94f, longPressChars = "5"),
        KeyDef("y\u00b7u\u00b7h", code = 'h'.code, width = 0.96f, mergedChars = "yuh"),
        KeyDef("o\u00b7k\u00b7p", code = 'o'.code, width = 0.90f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 1.44f, isSpecial = true),
    ),
    listOf(
        KeyDef("a\u00b7c", code = 'a'.code, width = 1.0f, mergedChars = "ac"),
        KeyDef("s", width = 1.0f, longPressChars = "ß$"),
        KeyDef("d", width = 1.0f),
        KeyDef("i\u00b7j\u00b7g\u00b7v\u00b7f\u00b7b", code = 'i'.code, width = 1.0f, mergedChars = "ijgvfb"),
        KeyDef("?", longPressChars = "!/:;", width = 1.0f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.56f, isSpecial = true),
        KeyDef("n", width = 1.76f, longPressChars = "ñ"),
        KeyDef("m\u00b7l", code = 'l'.code, width = 1.76f, mergedChars = "ml"),
        KeyDef(",", longPressChars = "'\"-", width = 0.96f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.96f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 0.78f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 0.72f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef(" ", KeyCode.SPACE, 3.00f),
        KeyDef("\u2192", KeyCode.RIGHT, 0.72f, isSpecial = true, flickHint = "\u00bb"),
        KeyDef("\u21b5", KeyCode.ENTER, 0.78f, isSpecial = true),
    ),
)

/**
 * C16: 10-Key 5/6/5 Giant C9 (row weight = 5.0u; 14mm Row 0 + 24% ⌫, 12mm Row 1, 21mm Row 2).
 * Folds rare q·z·x down into Row 1 Col 0 (`q·z·x·a·c`) for only -0.15% vs C15 (96.73% clean top-1 / 99.49% top-3),
 * widening Row 0 into 4 giant 14mm letter tiles while preserving all 5 vowels on separate keys.
 */
private val c16C9TenKeyRows = listOf(
    listOf(
        KeyDef("w\u00b7e\u00b7r", code = 'e'.code, width = 0.98f, mergedChars = "wer"),
        KeyDef("t", width = 0.92f, longPressChars = "5"),
        KeyDef("y\u00b7u\u00b7h", code = 'h'.code, width = 0.95f, mergedChars = "yuh"),
        KeyDef("o\u00b7k\u00b7p", code = 'o'.code, width = 0.95f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 1.20f, isSpecial = true),
    ),
    listOf(
        KeyDef("q\u00b7z\u00b7x\u00b7a\u00b7c", code = 'a'.code, width = 0.84f, mergedChars = "qzxac"),
        KeyDef("s", width = 0.84f, longPressChars = "ß$"),
        KeyDef("d", width = 0.84f),
        KeyDef("i\u00b7j\u00b7g\u00b7v\u00b7f\u00b7b", code = 'i'.code, width = 0.88f, mergedChars = "ijgvfb"),
        KeyDef("?", longPressChars = "!/:;", width = 0.80f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 0.80f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.48f, isSpecial = true),
        KeyDef("n", width = 1.46f, longPressChars = "ñ"),
        KeyDef("m\u00b7l", code = 'l'.code, width = 1.46f, mergedChars = "ml"),
        KeyDef(",", longPressChars = "'\"-", width = 0.80f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.80f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 0.65f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 0.60f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef(" ", KeyCode.SPACE, 2.50f),
        KeyDef("\u2192", KeyCode.RIGHT, 0.60f, isSpecial = true, flickHint = "\u00bb"),
        KeyDef("\u21b5", KeyCode.ENTER, 0.65f, isSpecial = true),
    ),
)

/**
 * C17: 9-Key Symmetric 5/5/5 Giant C9 (row weight = 5.0u; 14-21mm giant keys across ALL 3 rows!).
 * Drops `d` into `d·m·l` on Row 2 directly beneath it (95.61% clean top-1 / 99.43% top-3; max 6 letters/key),
 * creating a clean 5-5-5 grid with 24% top ⌫ and 17.6% Del.
 */
private val c17C9NineKeyRows = listOf(
    listOf(
        KeyDef("w\u00b7e\u00b7r", code = 'e'.code, width = 0.98f, mergedChars = "wer"),
        KeyDef("t", width = 0.92f, longPressChars = "5"),
        KeyDef("y\u00b7u\u00b7h", code = 'h'.code, width = 0.95f, mergedChars = "yuh"),
        KeyDef("o\u00b7k\u00b7p", code = 'o'.code, width = 0.95f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 1.20f, isSpecial = true),
    ),
    listOf(
        KeyDef("q\u00b7z\u00b7x\u00b7a\u00b7c", code = 'a'.code, width = 1.10f, mergedChars = "qzxac"),
        KeyDef("s", width = 1.00f, longPressChars = "ß$"),
        KeyDef("i\u00b7j\u00b7g\u00b7v\u00b7f\u00b7b", code = 'i'.code, width = 1.14f, mergedChars = "ijgvfb"),
        KeyDef("?", longPressChars = "!/:;", width = 0.88f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 0.88f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.48f, isSpecial = true),
        KeyDef("n", width = 1.46f, longPressChars = "ñ"),
        KeyDef("d\u00b7m\u00b7l", code = 'l'.code, width = 1.46f, mergedChars = "dml"),
        KeyDef(",", longPressChars = "'\"-", width = 0.80f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.80f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 0.65f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 0.60f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef(" ", KeyCode.SPACE, 2.50f),
        KeyDef("\u2192", KeyCode.RIGHT, 0.60f, isSpecial = true, flickHint = "\u00bb"),
        KeyDef("\u21b5", KeyCode.ENTER, 0.65f, isSpecial = true),
    ),
)

/**
 * C18: 8-Key 5/4/5 T9-Killer QWERTY (row weight = 5.0u; 23mm Row 1 + 21mm Row 2 mega tiles!).
 * Same 8-letter-key budget as classic T9, but QWERTY-ordered with all 5 vowels on separate keys and max 6 letters/key:
 * folds `s` into `q·z·x·a·c·s` (94.18% clean top-1 / 99.02% top-3 — beats classic 8-key T9 by +2.18%!).
 */
private val c18C9EightKeyRows = listOf(
    listOf(
        KeyDef("w\u00b7e\u00b7r", code = 'e'.code, width = 0.98f, mergedChars = "wer"),
        KeyDef("t", width = 0.92f, longPressChars = "5"),
        KeyDef("y\u00b7u\u00b7h", code = 'h'.code, width = 0.95f, mergedChars = "yuh"),
        KeyDef("o\u00b7k\u00b7p", code = 'o'.code, width = 0.95f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 1.20f, isSpecial = true),
    ),
    listOf(
        KeyDef("q\u00b7z\u00b7x\u00b7a\u00b7c\u00b7s", code = 'a'.code, width = 1.62f, mergedChars = "qzxacs"),
        KeyDef("i\u00b7j\u00b7g\u00b7v\u00b7f\u00b7b", code = 'i'.code, width = 1.62f, mergedChars = "ijgvfb"),
        KeyDef("?", longPressChars = "!/:;", width = 0.88f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 0.88f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.48f, isSpecial = true),
        KeyDef("n", width = 1.46f, longPressChars = "ñ"),
        KeyDef("d\u00b7m\u00b7l", code = 'l'.code, width = 1.46f, mergedChars = "dml"),
        KeyDef(",", longPressChars = "'\"-", width = 0.80f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.80f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 0.65f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 0.60f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef(" ", KeyCode.SPACE, 2.50f),
        KeyDef("\u2192", KeyCode.RIGHT, 0.60f, isSpecial = true, flickHint = "\u00bb"),
        KeyDef("\u21b5", KeyCode.ENTER, 0.65f, isSpecial = true),
    ),
)

/**
 * C19: 7-Key 5/4/4 Ultra Giant C9 (row weight = 5.0u; 23mm Row 1 + 42mm single Row 2 `n·m·l` paddle!).
 * Places `d` onto `d·i·j·g·v·f·b` so `d` stays separate from `n·m·l` (avoiding all/and collisions):
 * reaches 91.97% clean top-1 / 98.35% top-3 — virtually tying 8-key T9 with only 7 letter keys.
 */
private val c19C9SevenKeyRows = listOf(
    listOf(
        KeyDef("w\u00b7e\u00b7r", code = 'e'.code, width = 0.98f, mergedChars = "wer"),
        KeyDef("t", width = 0.92f, longPressChars = "5"),
        KeyDef("y\u00b7u\u00b7h", code = 'h'.code, width = 0.95f, mergedChars = "yuh"),
        KeyDef("o\u00b7k\u00b7p", code = 'o'.code, width = 0.95f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 1.20f, isSpecial = true),
    ),
    listOf(
        KeyDef("q\u00b7z\u00b7x\u00b7a\u00b7c\u00b7s", code = 'a'.code, width = 1.62f, mergedChars = "qzxacs"),
        KeyDef("d\u00b7i\u00b7j\u00b7g\u00b7v\u00b7f\u00b7b", code = 'i'.code, width = 1.62f, mergedChars = "dijgvfb"),
        KeyDef("?", longPressChars = "!/:;", width = 0.88f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 0.88f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.48f, isSpecial = true),
        KeyDef("n\u00b7m\u00b7l", code = 'n'.code, width = 2.92f, mergedChars = "nml"),
        KeyDef(",", longPressChars = "'\"-", width = 0.80f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.80f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 0.65f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 0.60f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef(" ", KeyCode.SPACE, 2.50f),
        KeyDef("\u2192", KeyCode.RIGHT, 0.60f, isSpecial = true, flickHint = "\u00bb"),
        KeyDef("\u21b5", KeyCode.ENTER, 0.65f, isSpecial = true),
    ),
)

/**
 * C20: 6-Key Symmetric 4/4/4 Mega C9 (row weight = 4.0u; 18-42mm giant keys across ALL 3 rows!).
 * Merges `t` into adjacent `t·y·u·h` from C19 while keeping all 5 vowels on separate keys
 * (87.70% clean top-1 / 97.41% top-3) in a completely symmetric 4-4-4 layout.
 */
private val c20C9SixKeyRows = listOf(
    listOf(
        KeyDef("w\u00b7e\u00b7r", code = 'e'.code, width = 1.00f, mergedChars = "wer"),
        KeyDef("t\u00b7y\u00b7u\u00b7h", code = 't'.code, width = 1.04f, mergedChars = "tyuh"),
        KeyDef("o\u00b7k\u00b7p", code = 'o'.code, width = 1.00f, mergedChars = "okp"),
        KeyDef("\u232b", KeyCode.DELETE, 0.96f, isSpecial = true),
    ),
    listOf(
        KeyDef("q\u00b7z\u00b7x\u00b7a\u00b7c\u00b7s", code = 'a'.code, width = 1.30f, mergedChars = "qzxacs"),
        KeyDef("d\u00b7i\u00b7j\u00b7g\u00b7v\u00b7f\u00b7b", code = 'i'.code, width = 1.30f, mergedChars = "dijgvfb"),
        KeyDef("?", longPressChars = "!/:;", width = 0.70f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 0.70f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.38f, isSpecial = true),
        KeyDef("n\u00b7m\u00b7l", code = 'n'.code, width = 2.34f, mergedChars = "nml"),
        KeyDef(",", longPressChars = "'\"-", width = 0.64f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.64f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 0.52f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 0.48f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef(" ", KeyCode.SPACE, 2.00f),
        KeyDef("\u2192", KeyCode.RIGHT, 0.48f, isSpecial = true, flickHint = "\u00bb"),
        KeyDef("\u21b5", KeyCode.ENTER, 0.52f, isSpecial = true),
    ),
)

/**
 * C21: 5-Key 4/3/4 Five-Vowel Paddle (row weight = 4.0u; ONE giant key per vowel E / U / O / A / I!).
 * Extreme experimental frontier: packs all 26 letters into 5 massive 18-46mm paddles keeping every
 * vowel strictly isolated (`w·e·r`, `t·y·u·h`, `o·k·p·m·l`, `q·z·x·a·c·s`, `d·i·j·g·v·f·b·n`;
 * 81.91% clean top-1 / 96.21% top-3).
 */
private val c21C9FiveKeyRows = listOf(
    listOf(
        KeyDef("w\u00b7e\u00b7r", code = 'e'.code, width = 1.00f, mergedChars = "wer"),
        KeyDef("t\u00b7y\u00b7u\u00b7h", code = 't'.code, width = 1.02f, mergedChars = "tyuh"),
        KeyDef("o\u00b7k\u00b7p\u00b7m\u00b7l", code = 'o'.code, width = 1.02f, mergedChars = "okpml"),
        KeyDef("\u232b", KeyCode.DELETE, 0.96f, isSpecial = true),
    ),
    listOf(
        KeyDef("q\u00b7z\u00b7x\u00b7a\u00b7c\u00b7s", code = 'a'.code, width = 2.60f, mergedChars = "qzxacs"),
        KeyDef("?", longPressChars = "!/:;", width = 0.70f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 0.70f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 0.38f, isSpecial = true),
        KeyDef("d\u00b7i\u00b7j\u00b7g\u00b7v\u00b7f\u00b7b\u00b7n", code = 'i'.code, width = 2.34f, mergedChars = "dijgvfbn"),
        KeyDef(",", longPressChars = "'\"-", width = 0.64f),
        KeyDef(".", longPressChars = "!?,-;:/", width = 0.64f),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 0.52f, isSpecial = true),
        KeyDef("\u2190", KeyCode.LEFT, 0.48f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef(" ", KeyCode.SPACE, 2.00f),
        KeyDef("\u2192", KeyCode.RIGHT, 0.48f, isSpecial = true, flickHint = "\u00bb"),
        KeyDef("\u21b5", KeyCode.ENTER, 0.52f, isSpecial = true),
    ),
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
        KeyDef("q\u00b7w", code = 'w'.code, width = 1.0f, mergedChars = "qw"),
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
        KeyDef("j\u00b7k", code = 'k'.code, width = 0.94f, mergedChars = "jk"),
        KeyDef("l", width = 0.94f),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 1.05f, isSpecial = true),
        KeyDef("z\u00b7x", code = 'x'.code, width = 0.90f, mergedChars = "zx"),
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
        KeyDef("q\u00b7z", code = 'z'.code, width = 0.85f, mergedChars = "qz"),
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
        KeyDef("q\u00b7z", code = 'z'.code, width = 1.0f, mergedChars = "qz"),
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
        KeyDef("\u2191", KeyCode.UP, 0.95f, isSpecial = true, flickHint = "\u21e4"),
        KeyDef("\u232b", KeyCode.DELETE, 1.45f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.05f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.70f),
        KeyDef(" ", KeyCode.SPACE, 3.55f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.70f),
        KeyDef("\u2190", KeyCode.LEFT, 0.90f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef("\u2193", KeyCode.DOWN, 0.90f, isSpecial = true, flickHint = "\u21e5"),
        KeyDef("\u2192", KeyCode.RIGHT, 0.90f, isSpecial = true, flickHint = "\u00bb"),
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
        KeyDef("\u2191", KeyCode.UP, 0.885f, isSpecial = true, flickHint = "\u21e4"),
        KeyDef("\u232b", KeyCode.DELETE, 0.885f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.15f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.65f),
        KeyDef(" ", KeyCode.SPACE, 3.55f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.65f),
        KeyDef("\u2190", KeyCode.LEFT, 0.90f, isSpecial = true, flickHint = "\u00ab"),
        KeyDef("\u2193", KeyCode.DOWN, 0.90f, isSpecial = true, flickHint = "\u21e5"),
        KeyDef("\u2192", KeyCode.RIGHT, 0.90f, isSpecial = true, flickHint = "\u00bb"),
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
