package com.fuseki.mcpheekeyboard.mcphee

/**
 * The log line for a selection the keyboard neither made nor expected: where the editor put the caret,
 * as offsets from the caret the keyboard knew, and never any text. A late echo of an earlier edit shows
 * as an awaited or earlier caret, an edit of the app's own as something else. A position of -1 is the
 * editor's or the keyboard's "none", so it is logged as `none`, never as an offset.
 */
object UnexpectedSelectionLog {
    fun line(
        knownCaret: Int,
        oldSelStart: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
        awaitedCarets: Collection<Int>,
        composing: Boolean,
    ): String {
        fun offset(pos: Int): String = if (pos < 0 || knownCaret < 0) NONE else (pos - knownCaret).toString()
        val span = if (candidatesStart < 0 || candidatesEnd < 0) NONE else "${offset(candidatesStart)},${offset(candidatesEnd)}"
        val awaited = awaitedCarets.sorted().joinToString(",", "[", "]") { offset(it) }
        return "UNEXPECTED_SELECTION start=${offset(newSelStart)} end=${offset(newSelEnd)} old=${offset(oldSelStart)} " +
            "span=$span awaited=$awaited composing=$composing"
    }

    private const val NONE = "none"
}
