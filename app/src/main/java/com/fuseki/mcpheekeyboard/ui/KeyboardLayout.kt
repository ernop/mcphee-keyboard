package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.PrefsStore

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
)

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
        KeyDef("a", longPressChars = "@àáâä"),
        KeyDef("s", longPressChars = "ß$"),
        KeyDef("d"),
        KeyDef("f"),
        KeyDef("g"),
        KeyDef("h"),
        KeyDef("j"),
        KeyDef("k"),
        KeyDef("l"),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
    ),
    listOf(
        KeyDef("Shift", KeyCode.SHIFT, 1.0f, isSpecial = true),
        KeyDef("z"),
        KeyDef("x"),
        KeyDef("c", longPressChars = "ç"),
        KeyDef("v"),
        KeyDef("b"),
        KeyDef("n", longPressChars = "ñ"),
        KeyDef("m"),
        KeyDef("\u2191", KeyCode.UP, 1.0f, isSpecial = true, flickHint = "\u21e4"),
        KeyDef("\u232b", KeyCode.DELETE, 1.0f, isSpecial = true),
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
        KeyDef("Shift", KeyCode.SHIFT, 1.0f, isSpecial = true),
        KeyDef("z"),
        KeyDef("x"),
        KeyDef("c", longPressChars = "ç"),
        KeyDef("v"),
        KeyDef("b"),
        KeyDef("n", longPressChars = "ñ"),
        KeyDef("m"),
        KeyDef("\u232b", KeyCode.DELETE, 1.0f, isSpecial = true),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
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
        KeyDef("Shift", KeyCode.SHIFT, 1.5f, isSpecial = true),
        KeyDef("z"),
        KeyDef("x"),
        KeyDef("c", longPressChars = "ç"),
        KeyDef("v"),
        KeyDef("b"),
        KeyDef("n", longPressChars = "ñ"),
        KeyDef("m"),
        KeyDef("\u232b", KeyCode.DELETE, 1.5f, isSpecial = true),
    ),
    listOf(
        KeyDef("?123", KeyCode.SYMBOLS, 1.2f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.8f),
        KeyDef(" ", KeyCode.SPACE, 4.9f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.8f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.0f, isSpecial = true),
        KeyDef("\u21b5", KeyCode.ENTER, 1.3f, isSpecial = true),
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
