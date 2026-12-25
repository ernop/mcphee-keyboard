package com.fuseki.mcpheekeyboard.mcphee

/**
 * The private texts that were put into fields: clips that their app marked as private, private snippets, dictations
 * from fields that withhold their content. A field withholds its content too while it shows one of them, also when it is
 * entered again. They are kept in memory only.
 */
internal class PrivateTexts {
    private val byField = HashMap<String, HashSet<String>>()

    fun putInto(field: String, text: String) {
        val signs = signsOf(text)
        if (signs.isNotEmpty()) byField.getOrPut(field, ::HashSet).add(signs)
    }

    /** Whether [text], as [field] shows it, holds one, or the current private [clip], which its app can paste by itself. */
    fun standIn(field: String, text: String, clip: String?): Boolean {
        if (clip == null && field !in byField) return false
        val shown = signsOf(text)
        if (clip != null && signsOf(clip) in shown) putInto(field, clip)
        return byField[field]?.any { it in shown } == true
    }

    /** An app may break the lines of a pasted text elsewhere, or leave out blanks at its ends. */
    private fun signsOf(text: String): String = text.filterNot(Char::isWhitespace)
}
