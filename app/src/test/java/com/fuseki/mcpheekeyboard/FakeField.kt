package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.EditMeter
import com.fuseki.mcpheekeyboard.telemetry.EnteredText
import com.fuseki.mcpheekeyboard.telemetry.FieldReading

/**
 * An app's text field with a session on it. The keyboard's edits are counted the way
 * `MeteredInputConnection` counts them; the app's are not. Every change is followed by a reading,
 * unless the test holds readings back.
 */
internal class FakeField(var text: String = "", private var caret: IntRange? = null, private val whole: Boolean = true) {
    val meter = EditMeter()
    val left = ArrayList<String>()
    var from = caret?.first ?: text.length
        private set
    private var to = caret?.last ?: text.length
    private var composing = 0
    private var hidden = 0
    var entered = EnteredText(meter.mark)
        private set

    init {
        read()
    }

    /** The keyboard is closed and opened again on the same field. */
    fun newSession() {
        entered = EnteredText(meter.mark)
        read()
    }

    /** The app reports its selection, and the field is read. */
    fun read(asked: EditMeter.Mark = meter.mark) {
        meter.onReport(from, to, composingStart = if (composing > 0) from - composing else -1)
        observe(reading(asked))
    }

    /** A slow app answers with the text it had when it was asked, after [meanwhile]. */
    fun readDuring(meanwhile: () -> Unit) {
        val shown = reading(asked = meter.mark)
        meanwhile()
        observe(shown.copy(answered = meter.mark))
    }

    /** An app that applies [edits] late answers a read asked for after them without them. */
    fun readBefore(edits: () -> Unit) {
        val shown = reading(asked = meter.mark)
        edits()
        observe(shown.copy(asked = meter.mark, answered = meter.mark))
    }

    private fun reading(asked: EditMeter.Mark) =
        FieldReading(text.substring(hidden), hidden, from - hidden, to - hidden, whole && hidden == 0, asked, meter.mark)

    private fun observe(reading: FieldReading) {
        entered.observe(reading)?.let { left += it }
    }

    /** The read that follows one during which something was sent. */
    fun readIfBehind() {
        if (!entered.isCurrent(meter.mark)) read()
    }

    /** Only the field's text from [offset] on can be read from now. */
    fun hideBefore(offset: Int) {
        hidden = offset
        read()
    }

    fun type(letters: String) = letters.forEach { commit(it.toString()) }

    fun commit(put: String, seen: Boolean = true) {
        meter.onCommit(put)
        replace(from - composing, to, put)
        composing = 0
        if (seen) read()
    }

    /** One word written letter by letter as a composing span, as the keyboard does. */
    fun compose(word: String) = (1..word.length).forEach { composeAs(word.take(it)) }

    /** The word being composed is written again as [word]. */
    fun composeAs(word: String, seen: Boolean = true) {
        meter.onCompose(word)
        replace(from - composing, to, word)
        composing = word.length
        if (seen) read()
    }

    /** A slow app's report from before the word was begun arrives while it is written. */
    fun reportFromBeforeTheWord() = meter.onReport(from - composing, from - composing, composingStart = -1)

    fun backspace(times: Int = 1, seen: Boolean = true) = repeat(times) {
        finishComposing()
        if (from != to) {
            commit("", seen)
        } else {
            meter.onDelete(1)
            replace(from - 1, to, "")
            if (seen) read()
        }
    }

    fun select(start: Int, end: Int) {
        finishComposing()
        meter.onSelection(start, end)
        from = start
        to = end
        read()
    }

    fun caretAt(at: Int) = select(at, at)

    private fun finishComposing() {
        meter.onComposingFinished()
        composing = 0
    }

    /** The app's own paste, asked for by the keyboard. */
    fun paste(clip: String, seen: Boolean = true) {
        meter.onUnknownEdit()
        replace(from, to, clip)
        if (seen) read()
    }

    /** The keyboard replaces [old] in place, as a correction or a rewrite does, with the caret after it. */
    fun correct(old: String, new: String) {
        val at = text.indexOf(old)
        val after = text.length - from
        meter.onReplace(at, at + old.length, new)
        replace(at, at + old.length, new)
        from = text.length - after
        to = from
        read()
    }

    /** The keyboard's Undo puts a cleared text back into the blank field. */
    fun undoClear(cleared: String) {
        entered.onUndo(cleared)
        correct("", cleared)
    }

    /** The keyboard hands the app a picture, which the app keeps outside its text. */
    fun givePicture() {
        meter.onPicture()
        read()
    }

    /** The app changes the text without the keyboard, which then finishes its word. */
    fun app(new: String, seen: Boolean = true) {
        text = new
        from = new.length
        to = new.length
        finishComposing()
        if (seen) read()
    }

    /** The app puts [put] in at [at] without the keyboard; the caret stays in its place in the text. */
    fun appInserts(at: Int, put: String) {
        finishComposing()
        val caretAt = if (from < at) from else from + put.length
        text = text.replaceRange(at, at, put)
        from = caretAt
        to = caretAt
        read()
    }

    private fun replace(start: Int, end: Int, put: String) {
        text = text.replaceRange(start, end, put)
        from = start + put.length
        to = from
    }

    fun end() = entered.end(meter.mark)
}
