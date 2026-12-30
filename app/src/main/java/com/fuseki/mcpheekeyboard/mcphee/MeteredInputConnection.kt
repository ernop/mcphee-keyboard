package com.fuseki.mcpheekeyboard.mcphee

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.HandwritingGesture
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputContentInfo
import android.view.inputmethod.TextAttribute
import androidx.annotation.RequiresApi
import java.util.concurrent.Executor
import java.util.function.IntConsumer

/**
 * The app's connection as the keyboard uses it, and the one list of the calls that can change the field. Each
 * ticks [clock], and [meter] counts what it can change of the text, before it is sent and whatever the app
 * answers. Reads pass through unchanged.
 */
internal class MeteredInputConnection(
    val host: InputConnection,
    private val meter: EditMeter,
    private val clock: FieldEditClock,
) : InputConnectionWrapper(host, false) {

    internal var undoSession: EditSession? = null

    private inline fun sending(count: EditMeter.() -> Unit) {
        clock.edited()
        meter.count()
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        sending { onCompose(text) }
        return super.setComposingText(text, newCursorPosition).also { if (it) undoSession?.writesFor(this)?.write(text, newCursorPosition, composing = true) }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
        sending { onCompose(text) }
        return super.setComposingText(text, newCursorPosition, textAttribute).also { if (it) undoSession?.writesFor(this)?.write(text, newCursorPosition, composing = true) }
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        sending { onComposingRegion(start, end) }
        return super.setComposingRegion(start, end).also { if (it) undoSession?.writesFor(this)?.composingRegion(start, end) }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun setComposingRegion(start: Int, end: Int, textAttribute: TextAttribute?): Boolean {
        sending { onComposingRegion(start, end) }
        return super.setComposingRegion(start, end, textAttribute).also { if (it) undoSession?.writesFor(this)?.composingRegion(start, end) }
    }

    override fun finishComposingText(): Boolean {
        sending { onComposingFinished() }
        return super.finishComposingText().also { if (it) undoSession?.writesFor(this)?.finishComposition() }
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        sending { onCommit(text) }
        return super.commitText(text, newCursorPosition).also { if (it) undoSession?.writesFor(this)?.write(text, newCursorPosition, composing = false) }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
        sending { onCommit(text) }
        return super.commitText(text, newCursorPosition, textAttribute).also { if (it) undoSession?.writesFor(this)?.write(text, newCursorPosition, composing = false) }
    }

    override fun commitCompletion(text: CompletionInfo?): Boolean {
        sending { onUnknownEdit() }
        return super.commitCompletion(text)
    }

    override fun commitCorrection(correctionInfo: CorrectionInfo?): Boolean {
        sending { }
        return super.commitCorrection(correctionInfo)
    }

    /** What the app does to its text at an action, such as emptying a sent message, is the app's own change. */
    override fun performEditorAction(editorAction: Int): Boolean {
        sending { }
        return super.performEditorAction(editorAction)
    }

    override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean {
        sending { onPicture() }
        return super.commitContent(inputContentInfo, flags, opts)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun replaceText(
        start: Int,
        end: Int,
        text: CharSequence,
        newCursorPosition: Int,
        textAttribute: TextAttribute?,
    ): Boolean {
        sending { onReplace(start, end, text) }
        return super.replaceText(start, end, text, newCursorPosition, textAttribute).also {
            if (it) undoSession?.writesFor(this)?.apply {
                finishComposition()
                select(start, end)
                write(text, newCursorPosition, false)
            }
        }
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        sending { onDelete(beforeLength.toLong() + afterLength) }
        return super.deleteSurroundingText(beforeLength, afterLength).also { if (it) undoSession?.writesFor(this)?.delete(beforeLength, afterLength) }
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
        sending { onDelete((beforeLength.toLong() + afterLength) * 2) }
        return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
    }

    override fun setSelection(start: Int, end: Int): Boolean {
        sending { onSelection(start, end) }
        return super.setSelection(start, end).also { if (it) undoSession?.writesFor(this)?.select(start, end) }
    }

    override fun performContextMenuAction(id: Int): Boolean {
        sending {
            when (id) {
                android.R.id.copy -> Unit
                android.R.id.selectAll -> onEverythingSelected()
                else -> onUnknownEdit()
            }
        }
        return super.performContextMenuAction(id)
    }

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        sending { if (event.action == KeyEvent.ACTION_DOWN) onKey(event.keyCode) }
        return super.sendKeyEvent(event)
    }

    override fun performPrivateCommand(action: String?, data: Bundle?): Boolean {
        sending { onUnknownEdit() }
        return super.performPrivateCommand(action, data)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun performHandwritingGesture(gesture: HandwritingGesture, executor: Executor?, consumer: IntConsumer?) {
        sending { onUnknownEdit() }
        super.performHandwritingGesture(gesture, executor, consumer)
    }
}
