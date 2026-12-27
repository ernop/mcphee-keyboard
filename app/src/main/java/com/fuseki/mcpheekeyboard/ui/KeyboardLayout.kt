package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.board.BoardGeometry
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
        qwertyDesign: PrefsStore.QwertyDesign = PrefsStore.QwertyDesign.QWERTY_CLASSIC,
    ): List<List<KeyDef>> = when (this) {
        QWERTY -> {
            val base = when (qwertyDesign) {
                PrefsStore.QwertyDesign.COMPACT_16_ASTRA -> c16AstraCRows
                PrefsStore.QwertyDesign.COMPACT_15_ARC -> c15ArcRows
                PrefsStore.QwertyDesign.COMPACT_16_ARC -> c16ArcRows
                PrefsStore.QwertyDesign.COMPACT_16_LOCAL -> c16xLocalRows
                PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R -> c15rSplitRRows
                PrefsStore.QwertyDesign.COMPACT_14_LOCAL -> q12LocalRows
                PrefsStore.QwertyDesign.QWERTY_INVERTED -> qwertyA1Rows
                PrefsStore.QwertyDesign.QWERTY_NAV -> qwertyA2Rows
                PrefsStore.QwertyDesign.QWERTY_CLASSIC -> qwertyRows
                PrefsStore.QwertyDesign.COMPACT_16 -> c16C9TenKeyRows
                PrefsStore.QwertyDesign.MERGE_03_JK -> r2MergedQwertyRows
                PrefsStore.QwertyDesign.MERGE_06 -> c6Comb6Rows
                PrefsStore.QwertyDesign.MERGE_08_NAV -> c9SuperNavRows
                PrefsStore.QwertyDesign.MERGE_10 -> c10C9SixColRows
                PrefsStore.QwertyDesign.MERGE_13 -> c13C9FiveCol13kRows
                PrefsStore.QwertyDesign.COMPACT_14_VOWEL -> k12VowelSplitRows
                PrefsStore.QwertyDesign.COMPACT_15_VOWEL -> q11VowelRowRows
                PrefsStore.QwertyDesign.COMPACT_16_RAISED -> c16rRaisedRows
                PrefsStore.QwertyDesign.ULTRA_17 -> c17C9NineKeyRows
                PrefsStore.QwertyDesign.ULTRA_18 -> c18C9EightKeyRows
                PrefsStore.QwertyDesign.ERGO_PERSONAL -> r5ErnestSplitRows
                else -> listOf(checkNotNull(qwertyDesign.board) { "LAYOUT_WITHOUT_KEYS id=${qwertyDesign.id}" }.row)
            }
            if (includeNumberRow) {
                if (qwertyDesign == PrefsStore.QwertyDesign.QWERTY_NAV) {
                    listOf(base.first(), numberTopRow) + base.drop(1)
                } else {
                    listOf(numberTopRow) + base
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
        private const val GEOMETRY_ID_SCHEME = "g1:"
        private const val FIVE_ROW_HEIGHT_MULT = 0.90f
        private val FIVE_ROW_DESIGNS = setOf(
            PrefsStore.QwertyDesign.ERGO_PERSONAL,
        )

        /**
         * Geometry-only digest (`g1:<16hex>`) of [qwertyDesign]'s painted letter layout and
         * canonical coordinates: every key's label, code, width, spacer flag and merged letters,
         * each row's height scale, and the canonical key positions and Space spans. Independent of
         * the layout's display name or enum ID so renaming a layout preserves touch calibration,
         * while moving or resizing keys creates a distinct revision. A board from a file has the
         * digest of that file ([com.fuseki.mcpheekeyboard.board.FreeBoard.geometryId]).
         */
        @Synchronized
        fun geometryId(qwertyDesign: PrefsStore.QwertyDesign): String =
            qwertyDesign.board?.geometryId ?: geometryIdCache.getOrPut(qwertyDesign) {
                val rows = QWERTY.getRows(includeNumberRow = false, qwertyDesign = qwertyDesign)
                geometryIdOf(
                    rows = rows,
                    rowHeightScales = rows.mapIndexed { i, row -> rowHeightScale(qwertyDesign, row, isLastRow = i == rows.lastIndex) },
                    geometry = computeKeyGeometry(qwertyDesign),
                )
            }

        /** Each painted row's height as a multiple of the key height, top to bottom ([rowHeightScale]). */
        fun rowHeightScales(qwertyDesign: PrefsStore.QwertyDesign): List<Float> {
            val rows = QWERTY.getRows(includeNumberRow = false, qwertyDesign = qwertyDesign)
            return rows.mapIndexed { i, row -> rowHeightScale(qwertyDesign, row, isLastRow = i == rows.lastIndex) }
        }

        /**
         * Every `geometry_id` that presses on [qwertyDesign]'s current revision were recorded under:
         * its [geometryId], and the `<designId>:<digest>` form build 134 (801c292) wrote under each
         * historical design id. That build hashed the same text, so an equal digest is the same
         * geometry, whatever the layout was called then.
         */
        fun recordedGeometryIds(qwertyDesign: PrefsStore.QwertyDesign): List<String> {
            val current = geometryId(qwertyDesign)
            // A board from a file has never had another name for the same keys.
            if (qwertyDesign.board != null) return listOf(current)
            val digest = current.removePrefix(GEOMETRY_ID_SCHEME)
            check(digest != current) { "geometry id without the $GEOMETRY_ID_SCHEME scheme: $current" }
            return listOf(current) + PrefsStore.LayoutLineage.allEntries().map { "${it.recordedDesign}:$digest" }
        }

        /** Geometry-only [geometryId] of a layout given as its parts. */
        fun geometryIdOf(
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
            return GEOMETRY_ID_SCHEME + digest.joinToString("") { "%02x".format(it) }.take(16)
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
            val built = qwertyDesign.board?.let(BoardGeometry::of)
                ?: buildGeometryFromRows(QWERTY.getRows(includeNumberRow = false, qwertyDesign = qwertyDesign))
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
            val tapLetters = CharArray(26) { 'a' + it }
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
                                tapLetters[ch - 'a'] = key.primaryLetter!!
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
                rowWidth = 1f / refUnit,
                spaceBelowX = spaceBelowSpans(rows) { frac -> frac / refUnit },
                tapLetters = tapLetters,
            )
        }
    }
}

private val numberTopRow = listOf(
    KeyDef("1"), KeyDef("2"), KeyDef("3"), KeyDef("4"), KeyDef("5"),
    KeyDef("6"), KeyDef("7"), KeyDef("8"), KeyDef("9"), KeyDef("0"),
)

/**
 * C6: 7-Column Mega-Key QWERTY (6 QWERTY-adjacent pairs: a·q, w·e, i·j, o·k, y·u, z·x; row weight = 7.0u, 20 letter keys).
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
 * Shared bottom action/navigation row for uniform Lab boards with side-by-side word-jump arrows
 * (`\u25c0W W\u25b6`) left of Space and character arrows (`\u2190 \u2192`) right of Space.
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
 * C8N: 18-Key Uniform 8/8/8 Super-QWERTY (row weight = 8.0u).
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
        KeyDef(".", longPressChars = ":-;/!?", width = 1.00f),
    ),
    c9BottomRow(8.0f),
)

/**
 * C10: 16-Key Uniform 8/7/7 Super-QWERTY (row weight = 8.0u).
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
        KeyDef(".", longPressChars = ":-;/!?", width = 1.10f),
    ),
    c9BottomRow(8.0f),
)

/**
 * C13: 13-Key Uniform 7/6/6 Super-QWERTY (row weight = 7.0u).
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
        KeyDef(".", longPressChars = ":-;/!?", width = 1.05f),
    ),
    c9BottomRow(7.0f),
)

/**
 * C16: 10-Key Uniform 5/6/5 Giant Super-QWERTY (row weight = 5.0u).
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
        KeyDef(".", longPressChars = ":-;/!?", width = 0.80f),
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
        KeyDef(".", longPressChars = ":-;/!?", width = 15.0f),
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

private fun mergedPctKey(chars: String, primary: Char, width: Float) =
    KeyDef(label = chars, code = primary.code, width = width, mergedChars = chars)

private val lowGravityBottomRow = listOf(
    KeyDef("?123", KeyCode.SYMBOLS, 14f, isSpecial = true),
    KeyDef(",", longPressChars = "'\"-", width = 13f),
    KeyDef(" ", KeyCode.SPACE, 46f),
    KeyDef("?", longPressChars = "!/:;", width = 8f),
    KeyDef(".", longPressChars = ":-;/!?", width = 8f),
    KeyDef("\u21b5", KeyCode.ENTER, 11f, isSpecial = true),
)

/**
 * C14V (Vowel Split): 12-key 2/5/5 bottom-weighted ergonomic layout (max 3 letters/key).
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

/** The Arc layouts' bottom row: arrows and Shift on the left, so Space sits right of center. */
private val rightThumbArcBottomRow = listOf(
    KeyDef("?123", KeyCode.SYMBOLS, 14f, isSpecial = true),
    KeyDef("\u2190", KeyCode.LEFT, 10f, isSpecial = true),
    KeyDef("\u2192", KeyCode.RIGHT, 10f, isSpecial = true),
    KeyDef("Shift", KeyCode.SHIFT, 13f, isSpecial = true),
    KeyDef(" ", KeyCode.SPACE, 39f),
    KeyDef("\u21b5", KeyCode.ENTER, 14f, isSpecial = true),
)

/**
 * C15E (C15 Arc): 11 letter keys grouped and placed by `scripts/optimize-ergonomic-layout.py` to move
 * letters right and down (all 5 vowels on separate keys, `E` alone, at most 3 letters a key, a left
 * rail of `?`, `Del`, `,` and `.`, Backspace at the right of Row 2). Simulated accuracy and placement
 * against C16 Astra: docs/COMBINABLE-LETTERS-RESEARCH.md section 3.
 */
private val c15ArcRows = listOf(
    listOf(
        KeyDef("?", longPressChars = "!/:;", width = 15f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 19f, isSpecial = true),
        mergedPctKey("um", 'u', 22f),
        mergedPctKey("rc", 'r', 22f),
        mergedPctKey("svz", 's', 22f),
    ),
    listOf(
        KeyDef(",", longPressChars = "'\"-", width = 16f),
        mergedPctKey("nb", 'n', 21f),
        mergedPctKey("olq", 'o', 21f),
        KeyDef("e", width = 21f),
        mergedPctKey("hd", 'h', 21f),
    ),
    listOf(
        KeyDef(".", longPressChars = ":-;/!?", width = 12.5f),
        mergedPctKey("gwp", 'g', 17.5f),
        mergedPctKey("iyj", 'i', 17.5f),
        mergedPctKey("afx", 'a', 17.5f),
        mergedPctKey("tk", 't', 17.5f),
        KeyDef("\u232b", KeyCode.DELETE, 17.5f, isSpecial = true),
    ),
    rightThumbArcBottomRow,
)

/**
 * C16E (C16 Arc): 10 equal letter keys (4, 4 and 3 a row) grouped and placed by
 * `scripts/optimize-ergonomic-layout.py` to move letters right and down (all 5 vowels on separate
 * keys, at most 3 letters a key, the same left rail and Backspace as C15E). Simulated accuracy and
 * placement against C16 Astra: docs/COMBINABLE-LETTERS-RESEARCH.md section 3.
 */
private val c16ArcRows = listOf(
    listOf(
        KeyDef("?", longPressChars = "!/:;", width = 16f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 18f, isSpecial = true),
        mergedPctKey("nb", 'n', 22f),
        mergedPctKey("afx", 'a', 22f),
        mergedPctKey("cm", 'c', 22f),
    ),
    listOf(
        KeyDef(",", longPressChars = "'\"-", width = 16f),
        mergedPctKey("svz", 's', 21f),
        mergedPctKey("iyp", 'i', 21f),
        mergedPctKey("olq", 'o', 21f),
        mergedPctKey("rgw", 'r', 21f),
    ),
    listOf(
        KeyDef(".", longPressChars = ":-;/!?", width = 16f),
        mergedPctKey("tk", 't', 21f),
        mergedPctKey("uhd", 'u', 21f),
        mergedPctKey("ej", 'e', 21f),
        KeyDef("\u232b", KeyCode.DELETE, 21f, isSpecial = true),
    ),
    rightThumbArcBottomRow,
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
        KeyDef(".", longPressChars = ":-;/!?", width = 13f),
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
        KeyDef(".", longPressChars = ":-;/!?", width = 8f),
        KeyDef("?", longPressChars = "!/:;", width = 8f),
        KeyDef("\u2190", KeyCode.LEFT, 24f, isSpecial = true),
        KeyDef("\u2192", KeyCode.RIGHT, 24f, isSpecial = true),
        KeyDef("\u25c0W", KeyCode.WORD_LEFT, 8f, isSpecial = true),
        KeyDef("W\u25b6", KeyCode.WORD_RIGHT, 8f, isSpecial = true),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 12f, isSpecial = true),
    ),
)

/**
 * C15V (Vowel Row): 11-key 2-row QWERTY-local deck with vowels across R2 (`aw ef tu ijg ol`).
 */
private val q11VowelRowRows = listOf(
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 9f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"-", width = 15f),
        KeyDef(".", longPressChars = ":-;/!?", width = 15f),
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
        KeyDef(".", longPressChars = ":-;/!?", width = 0.80f),
    ),
    c9BottomRow(5.0f),
)

/**
 * C18: 8-Key Uniform 5/4/5 Super-QWERTY (row weight = 5.0u).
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
        KeyDef(".", longPressChars = ":-;/!?", width = 0.80f),
    ),
    c9BottomRow(5.0f),
)

/**
 * C3J: Smart-Merged 9-Col QWERTY (row weight = 9.0u; q·w, z·x, j·k).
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
 * ES: Personal Split Two-Thumb Layout (row weight = 8.4u, q·z merged).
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

/**
 * Combined punctuation + large-key vertical computer numpad (`7 8 9` / `4 5 6` / `1 2 3` / `0 .`).
 * Every row sums to 10.0 units split cleanly across three aligned vertical zones:
 * - Left (4.0): high-frequency punctuation & layer switchers (`@ # $ -`, `( ) : /`, `=\< " ' !`, `ABC , Space`)
 * - Center-right (4.35): large-key 3x4 vertical computer numpad (1.45-wide digits, 2.90 double-wide `0`, `.`)
 * - Far-right (1.65): stacked editing & punctuation rail (`⌫`, `Del`, `?`, `↵`)
 */
private val symbols1Rows = listOf(
    listOf(
        KeyDef("@", width = 1.0f, longPressChars = "&~"),
        KeyDef("#", width = 1.0f, longPressChars = "%^"),
        KeyDef("$", width = 1.0f, longPressChars = "\u20ac\u00a3\u00a5\u00a2"),
        KeyDef("-", width = 1.0f, longPressChars = "\u2014\u2013_+"),
        KeyDef("7", width = 1.45f),
        KeyDef("8", width = 1.45f),
        KeyDef("9", width = 1.45f),
        KeyDef("\u232b", KeyCode.DELETE, 1.65f, isSpecial = true),
    ),
    listOf(
        KeyDef("(", width = 1.0f, longPressChars = "[{<"),
        KeyDef(")", width = 1.0f, longPressChars = "]}>"),
        KeyDef(":", width = 1.0f, longPressChars = ";"),
        KeyDef("/", width = 1.0f, longPressChars = "\\|*"),
        KeyDef("4", width = 1.45f),
        KeyDef("5", width = 1.45f),
        KeyDef("6", width = 1.45f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.65f, isSpecial = true),
    ),
    listOf(
        KeyDef("=\\<", KeyCode.SYMBOLS, 1.3f, isSpecial = true),
        KeyDef("\"", width = 0.9f, longPressChars = "\u201c\u201d"),
        KeyDef("'", width = 0.9f, longPressChars = "\u2018\u2019`"),
        KeyDef("!", width = 0.9f, longPressChars = "&+=*%"),
        KeyDef("1", width = 1.45f),
        KeyDef("2", width = 1.45f),
        KeyDef("3", width = 1.45f),
        KeyDef("?", width = 1.65f, longPressChars = "!;+"),
    ),
    listOf(
        KeyDef("ABC", KeyCode.LETTERS, 1.25f, isSpecial = true),
        KeyDef(",", width = 0.85f, longPressChars = ";'"),
        KeyDef(" ", KeyCode.SPACE, 1.9f),
        KeyDef("0", width = 2.9f, longPressChars = "+"),
        KeyDef(".", width = 1.45f, longPressChars = ":,?!"),
        KeyDef("\u21b5", KeyCode.ENTER, 1.65f, isSpecial = true),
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
        KeyDef("+"), KeyDef("*"), KeyDef(";"), KeyDef("%"),
        KeyDef("&"), KeyDef("\u20ac"), KeyDef("\u00a3"),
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

/** The digits in the order of a telephone; Backspace and Enter where [numberPadRows] has them. */
private val phonePadRows = listOf(
    listOf(KeyDef("1"), KeyDef("2"), KeyDef("3"), KeyDef("-")),
    listOf(KeyDef("4"), KeyDef("5"), KeyDef("6"), KeyDef("*")),
    listOf(KeyDef("7"), KeyDef("8"), KeyDef("9"), KeyDef("\u232b", KeyCode.DELETE, 1f, isSpecial = true)),
    listOf(
        KeyDef("+"),
        KeyDef("0"),
        KeyDef("#"),
        KeyDef("\u21b5", KeyCode.ENTER, 1f, isSpecial = true),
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
