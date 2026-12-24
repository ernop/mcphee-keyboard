package com.fuseki.mcpheekeyboard

/**
 * The notices of the suggestion row, one at a time. An answer to what the user just did shows at once. A report,
 * which nobody asked for and which is said once, waits until the place is free and gets its whole time there: cut
 * short by an answer, by another field or by hiding the keyboard, it comes again.
 */
internal class NoticeLine {
    var shown: String? = null
        private set
    private var showsReport = false
    private val reports = ArrayDeque<String>()

    /** Nothing is shown, and nothing waits. */
    val isIdle: Boolean get() = shown == null && reports.isEmpty()

    fun answer(text: String) {
        takeAway()
        shown = text
    }

    fun report(text: String) {
        if (text in reports || showsReport && shown == text) return
        reports += text
    }

    /** What to show once the notice shown has had its time, or was tapped away. */
    fun next(): String? {
        showsReport = reports.isNotEmpty()
        shown = reports.removeFirstOrNull()
        return shown
    }

    /** Empties the place before the notice in it has had its time. */
    fun takeAway() {
        if (showsReport) shown?.let(reports::addFirst)
        showsReport = false
        shown = null
    }
}
