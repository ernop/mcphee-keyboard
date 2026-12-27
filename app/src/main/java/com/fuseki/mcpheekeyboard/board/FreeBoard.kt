package com.fuseki.mcpheekeyboard.board

import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyDef
import java.security.MessageDigest

/**
 * A board whose keys stand anywhere: a rectangle as wide as the screen and [height] key heights high, and a point for each key.
 * Which press belongs to which key follows from the points and the [Key.room] of the keys ([BoardCells]). [BoardFile] reads and
 * writes it; docs/FREE-BOARDS.md describes it.
 *
 * One key height is the distance between two rows of letters on the other layouts, at the height that is set for the keyboard.
 */
data class FreeBoard(
    val id: String,
    val name: String,
    val code: String,
    val height: Double,
    /** From the top down, keys of the same height from left to right: the order in a file says nothing. */
    val keys: List<Key>,
    /** Cell geometry mode: `voronoi` (default), `rectilinear` (stepped bands), or `rect` (uniform rows). */
    val shape: String = SHAPE_VORONOI,
    /** Multi-letter key-face layout style: `plain` (default), `hero`, `compass`, `flow`, or `spectrum`. */
    val face: String = FACE_PLAIN,
    /** Optional explicit center-dot toggle (`true`/`false`); null defers to phone setting / styled face default. */
    val centerDot: Boolean? = null,
    /** Optional Tool Row height in dp (`32..96`); 0 defers to phone setting / default 64 dp. */
    val toolRowDp: Int = 0,
    /** Optional per-row heights in key-height units (for rectilinear/rect modes). Empty = auto. */
    val rowHeights: List<Double> = emptyList(),
) {
    /** What it does is said by one of [letters], [does] and [types]; the other two are empty. */
    data class Key(
        /** Share of the board's width. */
        val x: Double,
        /** Key heights from the top edge. */
        val y: Double,
        /** Its letters, `a`..`z`; a tap types the first one. */
        val letters: String = "",
        /** The name of a function in [FUNCTIONS]. */
        val does: String = "",
        /** One character that is no letter from a to z. */
        val types: String = "",
        /** The characters that a long press offers. A key with several letters offers those. */
        val long: String = "",
        /** Added to the weight that the key has by what it does ([com.fuseki.mcpheekeyboard.ui.KeyBorders]). */
        val room: Double = 0.0,
        /** Optional explicit relative width weight in rectilinear/rect modes (0 = auto). */
        val w: Double = 0.0,
    ) {
        /** The key as every layout has it. */
        val def: KeyDef
            get() = when {
                letters.length > 1 -> KeyDef(letters, code = letters.first().code, mergedChars = letters)
                letters.isNotEmpty() -> KeyDef(letters, longPressChars = long)
                types.isNotEmpty() -> KeyDef(types, longPressChars = long)
                else -> FUNCTIONS.getValue(does)
            }
    }

    init {
        require(keys == keys.sortedWith(FROM_THE_TOP)) { "KEYS_NOT_IN_ORDER board=$id" }
    }

    /** All its keys in one row, for everything that asks a layout for its rows; where they stand is in [keys]. */
    val row: List<KeyDef> by lazy { keys.map { it.def } }

    /**
     * Names where the keys stand and what they do, whatever the board is called: a digest of the content without [id], [name] and
     * [code]. Presses are recorded under it, so a moved key makes another one. Numbers go into it bit by bit, as they are the
     * same on every machine.
     */
    val geometryId: String by lazy {
        val text = buildString {
            fun bits(number: Double) = append(java.lang.Long.toHexString(java.lang.Double.doubleToLongBits(number))).append(' ')
            bits(height)
            for (key in keys) {
                append('\n')
                bits(key.x)
                bits(key.y)
                bits(key.room)
                append(key.letters).append('|').append(key.does).append('|').append(key.types).append('|').append(key.long)
                if (key.w > 0.0) {
                    append("|w=")
                    bits(key.w)
                }
            }
            if (shape != SHAPE_VORONOI) append("\nshape=").append(shape)
            if (rowHeights.isNotEmpty()) {
                append("\nrows=")
                for (rh in rowHeights) bits(rh)
            }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        GEOMETRY_ID_SCHEME + digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    companion object {
        /** Says that a geometry id names a board that has a file. */
        const val GEOMETRY_ID_SCHEME = "b1:"

        const val SHAPE_VORONOI = "voronoi"
        const val SHAPE_RECTILINEAR = "rectilinear"
        const val SHAPE_RECT = "rect"
        val SHAPES: Set<String> = setOf(SHAPE_VORONOI, SHAPE_RECTILINEAR, SHAPE_RECT)

        const val FACE_PLAIN = "plain"
        const val FACE_HERO = "hero"
        const val FACE_COMPASS = "compass"
        const val FACE_FLOW = "flow"
        const val FACE_SPECTRUM = "spectrum"
        val FACES: Set<String> = setOf(FACE_PLAIN, FACE_HERO, FACE_COMPASS, FACE_FLOW, FACE_SPECTRUM)

        const val DEFAULT_TOOL_ROW_DP = 64
        const val MIN_TOOL_ROW_DP = 32
        const val MAX_TOOL_ROW_DP = 96

        internal val FROM_THE_TOP: Comparator<Key> = compareBy({ it.y }, { it.x })

        /**
         * The keys that neither have letters nor type a mark, by the name of their [KeyCode] in lowercase. `LETTERS` is missing:
         * it leads from other pages back to the letters. The arrows move farther with a flick, as on the layouts with a row of
         * arrows.
         */
        val FUNCTIONS: Map<String, KeyDef> = mapOf(
            "space" to KeyDef(" ", KeyCode.SPACE),
            "delete" to KeyDef("\u232b", KeyCode.DELETE, isSpecial = true),
            "forward_delete" to KeyDef("Del", KeyCode.FORWARD_DELETE, isSpecial = true),
            "shift" to KeyDef("Shift", KeyCode.SHIFT, isSpecial = true),
            "enter" to KeyDef("\u21b5", KeyCode.ENTER, isSpecial = true),
            "symbols" to KeyDef("?123", KeyCode.SYMBOLS, isSpecial = true),
            "nav" to KeyDef("Nav", KeyCode.NAV, isSpecial = true),
            "left" to KeyDef("\u2190", KeyCode.LEFT, isSpecial = true, flickHint = "\u00ab", flickActionCode = KeyCode.WORD_LEFT),
            "right" to KeyDef("\u2192", KeyCode.RIGHT, isSpecial = true, flickHint = "\u00bb", flickActionCode = KeyCode.WORD_RIGHT),
            "up" to KeyDef("\u2191", KeyCode.UP, isSpecial = true, flickHint = "\u21e4", flickActionCode = KeyCode.HOME),
            "down" to KeyDef("\u2193", KeyCode.DOWN, isSpecial = true, flickHint = "\u21e5", flickActionCode = KeyCode.END),
            "word_left" to KeyDef("\u25c0W", KeyCode.WORD_LEFT, isSpecial = true),
            "word_right" to KeyDef("W\u25b6", KeyCode.WORD_RIGHT, isSpecial = true),
            "home" to KeyDef("\u21e4", KeyCode.HOME, isSpecial = true),
            "end" to KeyDef("\u21e5", KeyCode.END, isSpecial = true),
            "select_toggle" to KeyDef("Select", KeyCode.SELECT_TOGGLE, isSpecial = true),
            "select_all" to KeyDef("All", KeyCode.SELECT_ALL, isSpecial = true),
            "cut" to KeyDef("Cut", KeyCode.CUT, isSpecial = true),
            "copy" to KeyDef("Copy", KeyCode.COPY, isSpecial = true),
            "paste" to KeyDef("Paste", KeyCode.PASTE, isSpecial = true),
            "err_prev" to KeyDef("\u25c0 Err", KeyCode.ERR_PREV, isSpecial = true),
            "err_next" to KeyDef("Err \u25b6", KeyCode.ERR_NEXT, isSpecial = true),
            "del_word_before" to KeyDef("\u2190\u2715", KeyCode.DEL_WORD_BEFORE, isSpecial = true),
            "del_word" to KeyDef("\u2715w", KeyCode.DEL_WORD, isSpecial = true),
            "del_word_after" to KeyDef("\u2715\u2192", KeyCode.DEL_WORD_AFTER, isSpecial = true),
        )
    }
}
