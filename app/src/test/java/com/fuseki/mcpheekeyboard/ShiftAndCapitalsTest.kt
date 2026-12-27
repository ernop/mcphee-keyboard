package com.fuseki.mcpheekeyboard

import android.text.InputType
import com.fuseki.mcpheekeyboard.mcphee.ShiftMode
import com.fuseki.mcpheekeyboard.mcphee.ShiftStateMachine
import com.fuseki.mcpheekeyboard.mcphee.resolveShiftUpLevel
import com.fuseki.mcpheekeyboard.ui.KeyCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Capitals as the user sets them on Shift, and as the text calls for them. */
class ShiftAndCapitalsTest {

    @Test
    fun shiftStateMachineTransitionsCleanly() {
        val sm = ShiftStateMachine(doubleTapWindowMs = 350L)
        assertEquals(ShiftMode.OFF, sm.mode)

        // Single tap -> SHIFTED, char commit -> OFF
        assertEquals(ShiftMode.SHIFTED, sm.onShiftTap(100L))
        assertEquals(ShiftMode.OFF, sm.onCharacterCommitted())

        // Double tap within window -> CAPS_LOCK, char commit stays CAPS_LOCK, tap turns OFF
        assertEquals(ShiftMode.SHIFTED, sm.onShiftTap(1000L))
        assertEquals(ShiftMode.CAPS_LOCK, sm.onShiftTap(1200L))
        assertEquals(ShiftMode.CAPS_LOCK, sm.onCharacterCommitted())
        assertEquals(ShiftMode.CAPS_LOCK, sm.applyAutoShift(ShiftMode.OFF))
        assertEquals(ShiftMode.OFF, sm.onShiftTap(2000L))

        // Slow 3-state manual cycle: OFF -> SHIFTED -> CAPS_LOCK -> OFF at any tap interval
        assertEquals(ShiftMode.SHIFTED, sm.onShiftTap(3000L))
        assertEquals(ShiftMode.CAPS_LOCK, sm.onShiftTap(3600L))
        assertEquals(ShiftMode.CAPS_LOCK, sm.onCharacterCommitted())
        assertEquals(ShiftMode.CAPS_LOCK, sm.onShiftUpLevelAction(consumeOneShot = true))
        assertEquals(ShiftMode.OFF, sm.onShiftTap(5000L))
        assertEquals(ShiftMode.SHIFTED, sm.onShiftTap(6000L))
    }

    @Test
    fun aLateAutomaticCapitalReadLeavesAShiftSetByHandAlone() {
        // After "hello " the text calls for no capital, and that answer arrives after the tap.
        val on = ShiftStateMachine()
        on.onShiftTap(1_000L)
        assertEquals("the caret of the tap is not known yet", ShiftMode.SHIFTED, on.applyAutoShift(ShiftMode.OFF, caret = 6))
        on.onTapCaretRead(6)
        assertEquals(ShiftMode.SHIFTED, on.applyAutoShift(ShiftMode.OFF, caret = 6))
        assertEquals("nor is a caret that the editor does not tell a move", ShiftMode.SHIFTED, on.applyAutoShift(ShiftMode.OFF, caret = null))
        assertEquals("used by the letter", ShiftMode.OFF, on.onCharacterCommitted())

        // At a sentence start the capital was turned off by hand.
        val off = ShiftStateMachine()
        assertEquals(ShiftMode.SHIFTED, off.applyAutoShift(ShiftMode.SHIFTED))
        assertEquals(ShiftMode.OFF, off.onShiftTap(1_000L))
        off.onTapCaretRead(12)
        assertEquals(ShiftMode.OFF, off.applyAutoShift(ShiftMode.SHIFTED, caret = 12))
    }

    @Test
    fun automaticCapitalsComeBackAfterACharacterACaretMoveOrAnotherField() {
        fun tapped() = ShiftStateMachine().apply {
            onShiftTap(1_000L)
            onTapCaretRead(6)
        }
        assertEquals("the caret moved", ShiftMode.OFF, tapped().applyAutoShift(ShiftMode.OFF, caret = 2))
        assertEquals("a sentence start typed since", ShiftMode.SHIFTED, tapped().run {
            onCharacterCommitted()
            applyAutoShift(ShiftMode.SHIFTED, caret = 6)
        })
        assertEquals("another field", ShiftMode.OFF, tapped().run {
            onStartInput(sameField = false)
            applyAutoShift(ShiftMode.OFF, caret = 6)
        })
        // The caret read of an earlier tap says nothing about the next one.
        val again = tapped()
        again.onCharacterCommitted()
        again.onShiftTap(9_000L)
        assertEquals(ShiftMode.SHIFTED, again.applyAutoShift(ShiftMode.OFF, caret = 7))
        // Nobody touched Shift: the text decides.
        assertEquals(ShiftMode.SHIFTED, ShiftStateMachine().applyAutoShift(ShiftMode.SHIFTED, caret = 6))
        assertEquals(ShiftMode.OFF, ShiftStateMachine().run {
            applyAutoShift(ShiftMode.SHIFTED, caret = 6)
            applyAutoShift(ShiftMode.OFF, caret = 6)
        })
    }

    @Test
    fun anAppThatRestartsInputInTheSameFieldLeavesAShiftSetByHandAlone() {
        fun shifted() = ShiftStateMachine().apply {
            onShiftTap(1_000L)
            onTapCaretRead(6)
            onStartInput(sameField = true)
        }
        assertEquals("nothing moved", ShiftMode.SHIFTED, shifted().applyAutoShift(ShiftMode.OFF, caret = 6))
        assertEquals("the app changed the text", ShiftMode.OFF, shifted().applyAutoShift(ShiftMode.OFF, caret = 2))

        val locked = ShiftStateMachine()
        locked.onShiftTap(1_000L)
        locked.onShiftTap(1_100L)
        locked.onStartInput(sameField = true)
        assertEquals(ShiftMode.CAPS_LOCK, locked.applyAutoShift(ShiftMode.OFF, caret = 0))
        locked.onStartInput(sameField = false)
        assertEquals(ShiftMode.OFF, locked.mode)

        // A capital nobody asked for by hand still follows the text.
        val automatic = ShiftStateMachine()
        automatic.applyAutoShift(ShiftMode.SHIFTED, caret = 0)
        automatic.onStartInput(sameField = true)
        assertEquals(ShiftMode.OFF, automatic.applyAutoShift(ShiftMode.OFF, caret = 6))
    }

    /** At a sentence start the first tap turns the automatic capital off, and still counts as the first of two. */
    @Test
    fun twoQuickTapsLockTheCapitalsWhateverTheFirstDid() {
        val atSentenceStart = ShiftStateMachine()
        atSentenceStart.applyAutoShift(ShiftMode.SHIFTED)
        assertEquals(ShiftMode.OFF, atSentenceStart.onShiftTap(1_000L))
        assertEquals(ShiftMode.CAPS_LOCK, atSentenceStart.onShiftTap(1_200L))
        assertEquals("until the next tap", ShiftMode.OFF, atSentenceStart.onShiftTap(1_300L))
        assertEquals("that tap ended the lock and begins nothing", ShiftMode.SHIFTED, atSentenceStart.onShiftTap(1_400L))

        // Two capitals typed fast are two single taps.
        val twoWords = ShiftStateMachine()
        twoWords.onShiftTap(1_000L)
        twoWords.onCharacterCommitted()
        assertEquals(ShiftMode.SHIFTED, twoWords.onShiftTap(1_200L))
    }

    @Test
    fun aFieldThatAsksForAllCapitalsKeepsThemOnUntilTheUserOrTheFieldSaysOtherwise() {
        val field = ShiftStateMachine()
        field.applyAutoShift(ShiftMode.CAPS_LOCK)
        repeat(3) { assertEquals(ShiftMode.CAPS_LOCK, field.onCharacterCommitted()) }
        assertEquals("one tap", ShiftMode.OFF, field.onShiftTap(1_000L))
        assertEquals("for the word at hand", ShiftMode.OFF, field.onCharacterCommitted())
        assertEquals("the next word", ShiftMode.CAPS_LOCK, field.applyAutoShift(ShiftMode.CAPS_LOCK))
        assertEquals("the field asks for none now", ShiftMode.OFF, field.applyAutoShift(ShiftMode.OFF))

        val byHand = ShiftStateMachine()
        byHand.onShiftTap(1_000L)
        byHand.onShiftTap(1_100L)
        byHand.onCharacterCommitted()
        assertEquals("a lock set by hand stays", ShiftMode.CAPS_LOCK, byHand.applyAutoShift(ShiftMode.OFF, caret = 3))
    }

    @Test
    fun whatAnEditorAsksForAtTheCaret() {
        assertEquals(ShiftMode.OFF, ShiftMode.ofCapsMode(0))
        assertEquals(ShiftMode.SHIFTED, ShiftMode.ofCapsMode(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))
        assertEquals(ShiftMode.SHIFTED, ShiftMode.ofCapsMode(InputType.TYPE_TEXT_FLAG_CAP_WORDS))
        assertEquals(ShiftMode.CAPS_LOCK, ShiftMode.ofCapsMode(InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_CAP_WORDS))
    }

    @Test
    fun everyLetterTypedWhileShiftIsHeldIsACapital() {
        fun held(before: ShiftMode) = ShiftStateMachine().apply {
            applyAutoShift(before)
            onShiftTap(1_000L)
            onShiftHeld()
        }
        for (before in listOf(ShiftMode.OFF, ShiftMode.SHIFTED)) {
            val shift = held(before)
            repeat(3) {
                assertTrue("$before letter $it", shift.isUpperCase)
                shift.onCharacterCommitted()
                shift.applyAutoShift(ShiftMode.OFF, caret = it + 1)
            }
            assertEquals("$before", ShiftMode.OFF, shift.onShiftReleased())
            assertEquals("the text decides again", ShiftMode.SHIFTED, shift.applyAutoShift(ShiftMode.SHIFTED, caret = 4))
        }
    }

    /** With two thumbs the letter often lands before the other thumb has left Shift: that is a tap. */
    @Test
    fun aLetterThatLandsBeforeShiftIsReleasedAndLiftsAfterItFollowsTheTap() {
        val capital = ShiftStateMachine()
        capital.onShiftTap(1_000L)
        capital.onShiftHeld()
        assertEquals(ShiftMode.SHIFTED, capital.onShiftReleased())
        assertEquals("one capital", ShiftMode.OFF, capital.onCharacterCommitted())

        val turnedOff = ShiftStateMachine()
        turnedOff.applyAutoShift(ShiftMode.SHIFTED)
        turnedOff.onShiftTap(1_000L)
        turnedOff.onShiftHeld()
        assertEquals("the automatic capital was turned off", ShiftMode.OFF, turnedOff.onShiftReleased())
        assertEquals(ShiftMode.OFF, turnedOff.applyAutoShift(ShiftMode.SHIFTED, caret = null))

        val locked = ShiftStateMachine()
        locked.onShiftTap(1_000L)
        locked.onShiftTap(1_100L)
        locked.onShiftHeld()
        locked.onCharacterCommitted()
        assertEquals(ShiftMode.CAPS_LOCK, locked.onShiftReleased())
    }

    /** The caret can leave a sentence start for the middle of a word, and a selection is typed over at its start. */
    @Test
    fun everyReadOfTheFieldAsksWhichCapitalsItWants() {
        val refresh = ServiceSource.function("runSuggestionRefresh")
        val asks = Regex("""(?m)^( *)maybeAutoShiftAsync\(\)$""").findAll(refresh).map { it.groupValues[1].length }.toList()
        assertEquals("with a selection, and at the end whatever word is at the caret", listOf(12, 8), asks)
        assertTrue("maybeAutoShiftAsync()" in refresh.substringAfter("if (snap.hasSelection) {").substringBefore("return"))
        assertTrue("ShiftMode.ofCapsMode(capsMode)" in ServiceSource.function("maybeAutoShiftAsync"))
        assertTrue("-> ShiftMode.CAPS_LOCK" in ServiceSource.function("applyLocalAutoShiftAfterBoundary"))
    }

    @Test
    fun theViewTellsWhenAFingerStaysOnShiftAndWhenItLeaves() {
        val view = ServiceSource.main.resolve("ui/KeyboardView.kt").readText()
        fun between(from: String, to: String) = view.substringAfter(from).substringBefore(to)
        val typed = between("PressOutcome.TypeKey -> {", "is PressOutcome.TypePopupCharacter ->")
        assertTrue("the tap first", typed.indexOf("commitPressedKey(") in 0 until typed.indexOf("holdShift("))
        assertTrue("if (rollover && " in typed && "KeyCode.SHIFT) holdShift(" in typed)
        assertTrue("if (lifted == heldShiftPointerId) releaseHeldShift()" in between("ACTION_POINTER_UP -> {", "ACTION_UP -> {"))
        for ((from, to) in listOf(
            "MotionEvent.ACTION_DOWN -> {" to "MotionEvent.ACTION_POINTER_DOWN -> {",
            "MotionEvent.ACTION_UP -> {" to "MotionEvent.ACTION_CANCEL -> {",
            "MotionEvent.ACTION_CANCEL -> {" to "return super.onTouchEvent(event)",
            "override fun onDetachedFromWindow() {" to "super.onDetachedFromWindow()",
            "fun dismissPopups() {" to "private fun holdShift(",
        )) assertTrue(from, "releaseHeldShift()" in between(from, to))
        assertFalse("a press ended by its own lift holds nothing", "holdShift(" in between("ACTION_POINTER_UP -> {", "ACTION_UP -> {"))
    }

    @Test
    fun shiftUpLevelingTriggersOnlyForManualShiftAndNeverForAutoCap() {
        // Auto-cap at sentence start must NEVER count as manually shifted
        val autoCap = ShiftStateMachine()
        autoCap.applyAutoShift(ShiftMode.SHIFTED, caret = 0)
        assertTrue(autoCap.isUpperCase)
        assertFalse(autoCap.isManuallyShifted)
        assertEquals(null, resolveShiftUpLevel(KeyCode.LEFT, autoCap.isManuallyShifted, shiftUpLevelsArrows = true, shiftUpLevelsDelete = true))
        assertEquals(null, resolveShiftUpLevel(KeyCode.DELETE, autoCap.isManuallyShifted, shiftUpLevelsArrows = true, shiftUpLevelsDelete = true))

        // Manual one-shot Shift tap up-levels arrows and delete when enabled, and clears cleanly after use
        val manualTap = ShiftStateMachine()
        manualTap.onShiftTap(1_000L)
        assertTrue(manualTap.isManuallyShifted)
        assertEquals(KeyCode.WORD_LEFT, resolveShiftUpLevel(KeyCode.LEFT, manualTap.isManuallyShifted, shiftUpLevelsArrows = true, shiftUpLevelsDelete = false))
        assertEquals(KeyCode.WORD_RIGHT, resolveShiftUpLevel(KeyCode.RIGHT, manualTap.isManuallyShifted, shiftUpLevelsArrows = true, shiftUpLevelsDelete = false))
        assertEquals(KeyCode.HOME, resolveShiftUpLevel(KeyCode.UP, manualTap.isManuallyShifted, shiftUpLevelsArrows = true, shiftUpLevelsDelete = false))
        assertEquals(KeyCode.END, resolveShiftUpLevel(KeyCode.DOWN, manualTap.isManuallyShifted, shiftUpLevelsArrows = true, shiftUpLevelsDelete = false))
        assertEquals(null, resolveShiftUpLevel(KeyCode.DELETE, manualTap.isManuallyShifted, shiftUpLevelsArrows = true, shiftUpLevelsDelete = false))
        assertEquals(KeyCode.DEL_WORD_BEFORE, resolveShiftUpLevel(KeyCode.DELETE, manualTap.isManuallyShifted, shiftUpLevelsArrows = false, shiftUpLevelsDelete = true))
        assertEquals(KeyCode.DEL_WORD_AFTER, resolveShiftUpLevel(KeyCode.FORWARD_DELETE, manualTap.isManuallyShifted, shiftUpLevelsArrows = false, shiftUpLevelsDelete = true))
        assertEquals(null, resolveShiftUpLevel(KeyCode.LEFT, manualTap.isManuallyShifted, shiftUpLevelsArrows = false, shiftUpLevelsDelete = true))

        assertEquals(ShiftMode.OFF, manualTap.onShiftUpLevelAction(consumeOneShot = true))
        assertFalse(manualTap.isManuallyShifted)

        // Holding Shift stays active across repeated arrow/delete taps and clears on release
        val held = ShiftStateMachine()
        held.applyAutoShift(ShiftMode.SHIFTED, caret = 0)
        held.onShiftTap(1_000L)
        held.onShiftHeld()
        assertTrue(held.isManuallyShifted)
        assertEquals(ShiftMode.SHIFTED, held.onShiftUpLevelAction(consumeOneShot = true))
        assertTrue(held.isManuallyShifted)
        assertEquals(ShiftMode.OFF, held.onShiftReleased())
        assertFalse(held.isManuallyShifted)

        // Caps Lock stays active across repeated up-leveled actions until tapped off
        val caps = ShiftStateMachine()
        caps.onShiftTap(1_000L)
        caps.onShiftTap(1_150L)
        assertTrue(caps.isManuallyShifted)
        assertEquals(ShiftMode.CAPS_LOCK, caps.onShiftUpLevelAction(consumeOneShot = true))
        assertTrue(caps.isManuallyShifted)
        assertEquals(ShiftMode.OFF, caps.onShiftTap(2_000L))
        assertFalse(caps.isManuallyShifted)
    }
}
