package com.fuseki.mcpheekeyboard.mcphee

import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.HandwritingGesture
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputContentInfo
import android.view.inputmethod.TextAttribute
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import java.util.function.IntConsumer

/**
 * Counts the keyboard's edits sent to the editor ([EditCountingInputConnection]). A field read
 * reflects the edits sent before it, since the editor answers it after them, but an edit sent while
 * it runs may or may not show, so a read is applied only if the count did not change while it ran.
 * Selection changes the keyboard did not make advance inputGeneration instead; dropping what the
 * keyboard knew of the field is not an edit and does not count. Edits may be sent from a background
 * thread too, hence the atomic count.
 */
internal class FieldEditClock {
    private val count = AtomicLong()

    fun edited() {
        count.incrementAndGet()
    }

    fun mark(): Long = count.get()

    fun unchangedSince(mark: Long): Boolean = count.get() == mark
}

/**
 * The editor's connection as the keyboard uses it: every call that can change the field's text or
 * selection ticks [clock] before it is sent, whatever the editor answers, so no edit path can skip
 * it. Reads pass through unchanged. Code-point deletion is left out because the keyboard never
 * uses it (CaretDeletionTest).
 */
internal class EditCountingInputConnection(
    val target: InputConnection,
    private val clock: FieldEditClock,
) : InputConnectionWrapper(target, false) {
    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        clock.edited()
        return super.commitText(text, newCursorPosition)
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
        clock.edited()
        return super.commitText(text, newCursorPosition, textAttribute)
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        clock.edited()
        return super.setComposingText(text, newCursorPosition)
    }

    override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
        clock.edited()
        return super.setComposingText(text, newCursorPosition, textAttribute)
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        clock.edited()
        return super.setComposingRegion(start, end)
    }

    override fun setComposingRegion(start: Int, end: Int, textAttribute: TextAttribute?): Boolean {
        clock.edited()
        return super.setComposingRegion(start, end, textAttribute)
    }

    override fun finishComposingText(): Boolean {
        clock.edited()
        return super.finishComposingText()
    }

    override fun commitCompletion(text: CompletionInfo?): Boolean {
        clock.edited()
        return super.commitCompletion(text)
    }

    override fun commitCorrection(correctionInfo: CorrectionInfo?): Boolean {
        clock.edited()
        return super.commitCorrection(correctionInfo)
    }

    override fun setSelection(start: Int, end: Int): Boolean {
        clock.edited()
        return super.setSelection(start, end)
    }

    override fun performEditorAction(editorAction: Int): Boolean {
        clock.edited()
        return super.performEditorAction(editorAction)
    }

    override fun performContextMenuAction(id: Int): Boolean {
        clock.edited()
        return super.performContextMenuAction(id)
    }

    override fun sendKeyEvent(event: KeyEvent?): Boolean {
        clock.edited()
        return super.sendKeyEvent(event)
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        clock.edited()
        return super.deleteSurroundingText(beforeLength, afterLength)
    }

    override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean {
        clock.edited()
        return super.commitContent(inputContentInfo, flags, opts)
    }

    override fun replaceText(
        start: Int,
        end: Int,
        text: CharSequence,
        newCursorPosition: Int,
        textAttribute: TextAttribute?,
    ): Boolean {
        clock.edited()
        return super.replaceText(start, end, text, newCursorPosition, textAttribute)
    }

    override fun performHandwritingGesture(gesture: HandwritingGesture, executor: Executor?, consumer: IntConsumer?) {
        clock.edited()
        super.performHandwritingGesture(gesture, executor, consumer)
    }

    override fun performPrivateCommand(action: String?, data: Bundle?): Boolean {
        clock.edited()
        return super.performPrivateCommand(action, data)
    }
}
