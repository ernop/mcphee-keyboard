package com.fuseki.mcpheekeyboard.mcphee

/**
 * An [enter] that did not reach its field. Some apps begin their input anew at a change of the text: that closes the
 * connection, and Enter follows the change of the word before it to [word]. [sent] is what the keyboard had sent then.
 */
internal class HeldEnter(val enter: WordEnd.Enter, val word: String, private val sent: EditMeter.Mark) {

    /**
     * Whether Enter still means what it did when it was pressed: the same field shows [shown] before the caret, and
     * its Enter does [enterNow]. Null once the keyboard has written something else, which leaves nothing to say of it.
     */
    fun actsAt(shown: String, enterNow: WordEnd.Enter, sentNow: EditMeter.Mark): Boolean? =
        if (sentNow != sent) null else shown.endsWith(word, ignoreCase = true) && enterNow == enter
}
