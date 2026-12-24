package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import java.util.concurrent.atomic.AtomicLong

private val sessionsOfTheirOwn = AtomicLong(1_000_000L)

/**
 * [PersonalTypingModel.Builder.addSessionText] for a text typed on the keyboard: it is first typed key
 * by key in the session, then Space ([pressKeys]). A text given no session gets one of its own.
 */
internal fun PersonalTypingModel.Builder.addTypedText(
    text: String,
    sessionId: Long? = null,
    source: PersonalTypingModel.TextSource = PersonalTypingModel.TextSource.DRAFT_COMMIT,
    messageId: String? = null,
    fieldCaps: PersonalTypingModel.FieldCaps = PersonalTypingModel.FieldCaps.SENTENCES,
) {
    val sid = sessionId ?: sessionsOfTheirOwn.getAndIncrement()
    pressKeys(sid, "$text ")
    addSessionText(text, sid, source, messageId, fieldCaps)
}

/**
 * The key presses of typing [keys] key by key in session [sessionId], with the word the editor shows
 * as being typed before each, as `key_events.active_word_before` records it. A letter or apostrophe
 * is a tap that continues that word, a digit or hyphen a tap that ends it, `\b` a Backspace, `\n`
 * Enter, text in [brackets] enters the field with no press (a paste), and anything else a Space or
 * punctuation press.
 */
internal fun PersonalTypingModel.Builder.pressKeys(sessionId: Long, keys: String) {
    var word = ""
    var pasting = false
    for (ch in keys) {
        val before = word.ifEmpty { null }
        when {
            ch == '[' || ch == ']' -> pasting = ch == '['
            pasting -> word += ch
            ch == '\b' -> {
                addKeyPress(sessionId, "backspace", "⌫", before)
                word = word.dropLast(1)
            }
            ch in 'a'..'z' || ch in 'A'..'Z' || ch == '\'' -> {
                addKeyPress(sessionId, "tap", ch.toString(), before)
                word += ch
            }
            ch in '0'..'9' || ch == '-' -> {
                addKeyPress(sessionId, "tap", ch.toString(), before)
                word = ""
            }
            ch == '\n' -> {
                addKeyPress(sessionId, "enter", "\n", before)
                word = ""
            }
            else -> {
                addKeyPress(sessionId, "boundary", ch.toString(), before)
                word = ""
            }
        }
    }
}
