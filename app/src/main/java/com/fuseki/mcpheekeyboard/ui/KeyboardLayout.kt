package com.fuseki.mcpheekeyboard.ui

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
}

data class KeyDef(
    val label: String,
    val code: Int = label.firstOrNull()?.code ?: 0,
    val width: Float = 1f,
    val isSpecial: Boolean = false,
    val longPressChars: String = "",
    val isSpacer: Boolean = false,
)

enum class KeyboardLayout {
    QWERTY,
    SYMBOLS_1,
    SYMBOLS_2,
    NUMBER,
    PHONE,
    NAV;

    fun getRows(includeNumberRow: Boolean = false): List<List<KeyDef>> = when (this) {
        QWERTY -> if (includeNumberRow) listOf(numberTopRow) + qwertyRows else qwertyRows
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
