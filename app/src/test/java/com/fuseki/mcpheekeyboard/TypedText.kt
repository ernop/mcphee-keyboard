package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import java.util.concurrent.atomic.AtomicLong

private val sessionsOfTheirOwn = AtomicLong(1_000_000L)

/**
 * [PersonalTypingModel.Builder.addSessionText] for a text typed on the keyboard: each of its words is
 * first written in the session, ended by Space, as the key records show it. A text given no session
 * gets one of its own.
 */
internal fun PersonalTypingModel.Builder.addTypedText(
    text: String,
    sessionId: Long? = null,
    source: PersonalTypingModel.TextSource = PersonalTypingModel.TextSource.DRAFT_COMMIT,
    messageId: String? = null,
    fieldCaps: PersonalTypingModel.FieldCaps = PersonalTypingModel.FieldCaps.SENTENCES,
) {
    val sid = sessionId ?: sessionsOfTheirOwn.getAndIncrement()
    for (word in text.split(' ', '\t', '\n')) if (word.isNotEmpty()) addKeyPress(sid, "boundary", " ", word)
    addSessionText(text, sid, source, messageId, fieldCaps)
}

/**
 * The key presses of typing [keys] key by key in session [sessionId], with the word being typed
 * before each as `key_events.active_word_before` records it: a letter is a tap, `\b` a Backspace,
 * `\n` Enter, anything else a Space or punctuation press.
 */
internal fun PersonalTypingModel.Builder.pressKeys(sessionId: Long, keys: String) {
    var word = ""
    for (ch in keys) {
        val before = word.ifEmpty { null }
        when {
            ch == '\b' -> {
                addKeyPress(sessionId, "backspace", "⌫", before)
                word = word.dropLast(1)
            }
            ch.isLetter() -> {
                addKeyPress(sessionId, "tap", ch.toString(), before)
                word += ch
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
