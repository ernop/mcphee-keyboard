package com.fuseki.mcpheekeyboard.ui

object KeyCode {
    const val DELETE = -1
    const val ENTER = -2
    const val SPACE = -3
    const val SHIFT = -4
    const val SYMBOLS = -5
    const val LETTERS = -6
    const val IME_SWITCH = -7
    const val FORWARD_DELETE = -8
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
    PHONE;

    fun getRows(includeNumberRow: Boolean = false): List<List<KeyDef>> = when (this) {
        QWERTY -> if (includeNumberRow) listOf(numberTopRow) + qwertyRows else qwertyRows
        SYMBOLS_1 -> symbols1Rows
        SYMBOLS_2 -> symbols2Rows
        NUMBER -> numberPadRows
        PHONE -> phonePadRows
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
        KeyDef("?123", KeyCode.SYMBOLS, 1.3f, isSpecial = true),
        KeyDef(",", longPressChars = "'\"", width = 0.9f),
        KeyDef("\u2328", KeyCode.IME_SWITCH, 0.9f, isSpecial = true),
        KeyDef(" ", KeyCode.SPACE, 3.6f),
        KeyDef(".", longPressChars = "?!,;:-/", width = 0.9f),
        KeyDef("Del", KeyCode.FORWARD_DELETE, 1.1f, isSpecial = true),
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
        KeyDef("\u2328", KeyCode.IME_SWITCH, 0.9f, isSpecial = true),
        KeyDef(" ", KeyCode.SPACE, 3.6f),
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
        KeyDef("\u2328", KeyCode.IME_SWITCH, 0.9f, isSpecial = true),
        KeyDef(" ", KeyCode.SPACE, 3.6f),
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
        KeyDef("\u2328", KeyCode.IME_SWITCH, 1f, isSpecial = true),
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
