package com.fuseki.mcpheekeyboard

import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import com.fuseki.mcpheekeyboard.mcphee.EditMeter
import com.fuseki.mcpheekeyboard.mcphee.EditMeter.Companion.ANY_AMOUNT
import com.fuseki.mcpheekeyboard.mcphee.EditMeter.Mark
import com.fuseki.mcpheekeyboard.mcphee.FieldEditClock
import com.fuseki.mcpheekeyboard.mcphee.MeteredInputConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** What the keyboard's own calls can have changed is never counted too low. */
class EditMeterTest {

    private fun counted(vararg calls: EditMeter.() -> Unit): Mark {
        val meter = EditMeter()
        calls.forEach { it(meter) }
        return meter.mark
    }

    @Test
    fun aComposedWordCountsEachLetterOnce() {
        assertEquals(Mark(3, 3, 0), counted({ onCompose("t") }, { onCompose("te") }, { onCompose("teh") }))
        assertEquals(
            "the correction replaces two letters", Mark(2, 5, 2),
            counted({ onCompose("teh") }, { onCommit("the ") }),
        )
        assertEquals("a shortened word", Mark(2, 3, 1), counted({ onCompose("teh") }, { onCompose("te") }))
        assertEquals(
            "a finished word is not replaced", Mark(2, 6, 0),
            counted({ onCompose("teh") }, { onComposingFinished() }, { onCommit("the") }),
        )
    }

    @Test
    fun aWordOfTheFieldBeforeIsNotReplacedInTheNextOne() {
        assertEquals(Mark(2, 6, 0), counted({ onCompose("hello") }, { onInputStart(0, 0) }, { onCommit("h") }))
        assertEquals("over the new field's selection", Mark(2, 6, 4), counted({ onCompose("hello") }, { onInputStart(2, 6) }, { onCommit("h") }))
        assertEquals(
            "its first span is exact again", Mark(3, 7, 0),
            counted({ onCompose("hello") }, { onReport(5, 5, -1) }, { onInputStart(0, 0) }, { onCompose("h") }, { onCompose("he") }),
        )
    }

    /** The app dropped the span: the next write is new text, not a longer word. */
    @Test
    fun aWordTheAppNoLongerComposesIsNotReplaced() {
        assertEquals(
            Mark(2, 2, 0, sure = 1),
            counted({ onCompose("h") }, { onReport(1, 1, composingStart = -1) }, { onCommit("h") }),
        )
        assertEquals(
            "still composed", Mark(2, 2, 0),
            counted({ onCompose("h") }, { onReport(1, 1, composingStart = 0) }, { onCompose("he") }),
        )
    }

    @Test
    fun aReportFromBeforeTheLastWriteDoesNotHideWhatTheNextOneReplaces() {
        assertEquals(
            "a word composed, then replaced, with the report of the blank before it in between", Mark(3, 3, 1),
            counted({ onCommit(" ") }, { onCompose("a") }, { onReport(1, 1, composingStart = -1) }, { onCommit("to ") }),
        )
        assertEquals(
            "the report that follows shows the span", Mark(2, 2, 0),
            counted({ onCompose("a") }, { onReport(0, 0, -1) }, { onReport(1, 1, composingStart = 0) }, { onCompose("ab") }),
        )
    }

    @Test
    fun blanksAreNoVisibleCharacters() {
        assertEquals(Mark(2, 2, 0), counted({ onCommit("a b") }, { onCommit(" \n\u200b") }))
    }

    @Test
    fun aWriteOverASelectionTakesItOutOnce() {
        assertEquals(Mark(2, 2, 5), counted({ onSelection(9, 4) }, { onCommit("a") }, { onCommit("b") }))
        assertEquals(Mark(1, 0, ANY_AMOUNT), counted({ onEverythingSelected() }, { onCommit("") }))
        assertEquals(
            "the report of the real selection replaces the guess", Mark(1, 0, 3),
            counted({ onEverythingSelected() }, { onSelection(0, 3) }, { onCommit("") }),
        )
        assertEquals(Mark(1, 1, 0), counted({ onSelection(-1, -1) }, { onCommit("a") }))
        assertEquals(Mark(1, 1, 3), counted({ onComposingRegion(2, 5) }, { onCompose("a") }))
    }

    @Test
    fun deletionsAndReplacementsCount() {
        assertEquals(Mark(1, 0, 3), counted({ onDelete(3) }))
        assertEquals(Mark(1, 5, 4), counted({ onReplace(10, 14, "hello") }))
        assertEquals(Mark(1, ANY_AMOUNT, ANY_AMOUNT, sure = 0), counted({ onUnknownEdit() }))
    }

    @Test
    fun keysThatOnlyMoveTheCaretAreNoEdits() {
        val moves = listOf(
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END,
        )
        for (key in moves) assertEquals("key $key", Mark(), counted({ onKey(key) }))
        assertEquals(Mark(1, 0, 0), counted({ onKey(KeyEvent.KEYCODE_ENTER) }))
        assertEquals("not known", Mark(1, ANY_AMOUNT, ANY_AMOUNT, sure = 0), counted({ onKey(KeyEvent.KEYCODE_DEL) }))
    }

    private val host = Proxy.newProxyInstance(
        InputConnection::class.java.classLoader, arrayOf(InputConnection::class.java),
    ) { _, _, _ -> null } as InputConnection

    @Test
    fun theKeyboardsCallsAreCountedAndItsReadsAreNot() {
        val meter = EditMeter()
        val ic = MeteredInputConnection(host, meter, FieldEditClock())
        ic.getTextBeforeCursor(10, 0)
        ic.getExtractedText(null, 0)
        ic.beginBatchEdit()
        ic.setSelection(2, 6)
        ic.finishComposingText()
        ic.performContextMenuAction(android.R.id.copy)
        ic.performEditorAction(0)
        ic.endBatchEdit()
        assertEquals(Mark(), meter.mark)
        ic.commitText("ab", 1)
        assertEquals(Mark(1, 2, 4), meter.mark)
        ic.setComposingText("c", 1)
        ic.deleteSurroundingText(2, 1)
        assertEquals(Mark(3, 3, 7), meter.mark)
        ic.performContextMenuAction(android.R.id.selectAll)
        ic.commitText("", 1)
        assertTrue(meter.mark.removed >= ANY_AMOUNT)
        ic.performContextMenuAction(android.R.id.paste)
        assertTrue(meter.mark.inserted >= ANY_AMOUNT)
    }

    /** A method added to the platform's connection must be looked at before the keyboard may use it. */
    @Test
    fun everyCallThatCanChangeTextIsForwardedAndCounted() {
        val reads = setOf(
            "getTextBeforeCursor", "getTextAfterCursor", "getSelectedText", "getSurroundingText", "getCursorCapsMode",
            "getExtractedText", "requestCursorUpdates", "requestTextBoundsInfo", "takeSnapshot", "getHandler",
        )
        val noChange = setOf(
            "beginBatchEdit", "endBatchEdit", "clearMetaKeyStates", "reportFullscreenMode", "closeConnection",
            "setImeConsumesInput", "performSpellCheck", "previewHandwritingGesture",
        )
        val changing = InputConnection::class.java.methods
            .filter { it.name !in reads && it.name !in noChange }
            .map { it.name to it.parameterTypes.toList() }.toSet()
        val counted = MeteredInputConnection::class.java.declaredMethods
            .map { it.name to it.parameterTypes.toList() }.toSet()
        assertEquals(emptySet<Any>(), changing - counted)

        val source = ServiceSource.main.resolve("mcphee/MeteredInputConnection.kt").readText()
        val overrides = source.split("override fun ").drop(1)
        val names = overrides.map { it.substringBefore("(") }
        val forwards = Regex("""super\.(\w+)\(""").findAll(source).map { it.groupValues[1] }.toList()
        assertEquals("each call goes on to the app", names, forwards)
        for (call in overrides) assertTrue(call.substringBefore("("), "        sending {" in call.substringBefore("super."))
    }
}
