package com.fuseki.mcpheekeyboard.mcphee

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.HandwritingGesture
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputContentInfo
import android.view.inputmethod.TextAttribute
import androidx.annotation.RequiresApi
import java.util.concurrent.Executor
import java.util.function.IntConsumer

/** The app's connection, with every call that can change its text counted before it is sent. */
internal class MeteredInputConnection(val host: InputConnection, private val meter: EditMeter) :
    InputConnectionWrapper(host, false) {

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        meter.onCompose(text)
        return super.setComposingText(text, newCursorPosition)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
        meter.onCompose(text)
        return super.setComposingText(text, newCursorPosition, textAttribute)
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        meter.onComposingRegion(start, end)
        return super.setComposingRegion(start, end)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun setComposingRegion(start: Int, end: Int, textAttribute: TextAttribute?): Boolean {
        meter.onComposingRegion(start, end)
        return super.setComposingRegion(start, end, textAttribute)
    }

    override fun finishComposingText(): Boolean {
        meter.onComposingFinished()
        return super.finishComposingText()
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        meter.onCommit(text)
        return super.commitText(text, newCursorPosition)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
        meter.onCommit(text)
        return super.commitText(text, newCursorPosition, textAttribute)
    }

    override fun commitCompletion(text: CompletionInfo?): Boolean {
        meter.onUnknownEdit()
        return super.commitCompletion(text)
    }

    override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean {
        meter.onUnknownEdit()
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
        meter.onReplace(start, end, text)
        return super.replaceText(start, end, text, newCursorPosition, textAttribute)
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        meter.onDelete(beforeLength.toLong() + afterLength)
        return super.deleteSurroundingText(beforeLength, afterLength)
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
        meter.onDelete((beforeLength.toLong() + afterLength) * 2)
        return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
    }

    override fun setSelection(start: Int, end: Int): Boolean {
        meter.onSelection(start, end)
        return super.setSelection(start, end)
    }

    override fun performContextMenuAction(id: Int): Boolean {
        when (id) {
            android.R.id.copy -> Unit
            android.R.id.selectAll -> meter.onEverythingSelected()
            else -> meter.onUnknownEdit()
        }
        return super.performContextMenuAction(id)
    }

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_ENTER -> meter.onEnterKey()
            in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT -> Unit
            else -> meter.onUnknownEdit()
        }
        return super.sendKeyEvent(event)
    }

    override fun performPrivateCommand(action: String?, data: Bundle?): Boolean {
        meter.onUnknownEdit()
        return super.performPrivateCommand(action, data)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    override fun performHandwritingGesture(gesture: HandwritingGesture, executor: Executor?, consumer: IntConsumer?) {
        meter.onUnknownEdit()
        super.performHandwritingGesture(gesture, executor, consumer)
    }
}
