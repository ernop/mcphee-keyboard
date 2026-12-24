package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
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
    board: PersonalTypingModel.TappedLetters? = null,
) {
    val sid = sessionId ?: sessionsOfTheirOwn.getAndIncrement()
    pressKeys(sid, "$text ")
    addSessionText(text, sid, source, messageId, fieldCaps, board)
}

/**
 * The key presses of typing [keys] key by key in session [sessionId], each with the word before the
 * caret as the phone finds it ([TapWordSuggester.extractActiveWord]) and as `key_events.active_word_before`
 * records it when the keyboard knows the field at once. A letter, digit, apostrophe or hyphen is a
 * tap, `\b` a Backspace, `\n` Enter, text in [brackets] enters the field with no press (a paste), and
 * anything else a Space or punctuation press.
 */
internal fun PersonalTypingModel.Builder.pressKeys(sessionId: Long, keys: String) {
    val field = StringBuilder()
    var pasting = false
    for (ch in keys) {
        if (ch == '[' || ch == ']') {
            pasting = ch == '['
            continue
        }
        if (pasting) {
            field.append(ch)
            continue
        }
        val before = TapWordSuggester.extractActiveWord(field.toString(), "")?.word
        when {
            ch == '\b' -> {
                addKeyEvent(sessionId, "backspace", "⌫", before)
                field.setLength(field.length - 1)
            }
            ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '\'' || ch == '-' -> {
                addKeyEvent(sessionId, "tap", ch.toString(), before)
                field.append(ch)
            }
            else -> {
                addKeyEvent(sessionId, if (ch == '\n') "enter" else "boundary", ch.toString(), before)
                field.append(ch)
            }
        }
    }
}
