package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.EditMeter
import com.fuseki.mcpheekeyboard.mcphee.FieldEditClock
import com.fuseki.mcpheekeyboard.mcphee.MeteredInputConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The caret the keyboard tracks (and anchors corrections to) comes only from a field read, the
 * editor's initial caret, or its own keystrokes. A selection report may be the late echo of an edit
 * made before one of the keyboard's own that it did not track: "th|" reported at 2, "e" typed, a
 * paste of " teh", then the late report of 3 arrives while the caret is at 7. Taking 3 would anchor
 * Space's correction of "teh" at 4 instead of 8, and a reported move to "the |the " would then let
 * Backspace revert the first "the".
 */
class CaretProvenanceTest {
    @Test
    fun theTrackedCaretIsNeverTakenFromASelectionReport() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val service = File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        val assignments = Regex("""expectedSelPos = ([^\n]+)""").findAll(service).map { it.groupValues[1].trim() }.toList()
        assertEquals(
            listOf(
                // A new field: the editor's initial caret, before any edit of the keyboard's there.
                "if (lastSelectionStart >= 0 && lastSelectionStart == lastSelectionEnd) lastSelectionStart else -1",
                "-1",
                "-1",
                "next",
                "syncCaret",
            ),
            assignments,
        )
    }

    private fun service(): String {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        return File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
    }

    private fun body(text: String, signature: String): String {
        val start = text.indexOf(signature)
        check(start >= 0) { signature }
        return text.substring(start, text.indexOf("\n    }\n", start))
    }

    @Test
    fun aReadOvertakenByAPasteOrAKeystrokeIsNotApplied() {
        // "teh|" read at 3 while " teh" is pasted (the paste drops the tracked caret) or a letter is
        // typed (it moves it): the read may not show the edit, so it must not sync typing.
        val clock = FieldEditClock()
        val beforePaste = clock.mark()
        clock.edited()
        assertFalse(clock.unchangedSince(beforePaste))
        val beforeKey = clock.mark()
        clock.edited()
        assertFalse(clock.unchangedSince(beforeKey))
        assertTrue(clock.unchangedSince(clock.mark()))
    }

    @Test
    fun everyEditTicksTheClockAndTheRefreshChecksItAfterEachWait() {
        val text = service()
        // Every edit goes through the counting connection. Dropping what the keyboard knew is no edit:
        // ticking there let a refresh that saw a selection discard a field check none replaced.
        assertTrue(body(text, "override fun getCurrentInputConnection()").contains("MeteredInputConnection(host, editMeter, fieldEdits)"))
        assertFalse(text.contains("fieldEdits.edited()"))
        // A selection the keyboard did not make or expect advances the generation the checks compare.
        val update = body(text, "override fun onUpdateSelection(")
        val unqueued = update.indexOf("recordUnqueuedSelection(oldSelStart, newSelStart, newSelEnd, candidatesStart, candidatesEnd)\n            composingWord.finish")
        assertTrue(unqueued >= 0 && update.indexOf("inputGeneration++", unqueued) > unqueued)
        val refresh = body(text, "private suspend fun runSuggestionRefresh()")
        val mark = refresh.indexOf("fieldEdits.mark()")
        val read = refresh.indexOf("withContext(icReadDispatcher)")
        assertTrue(mark in 0 until read)
        // Checked after the read and after the scoring wait, before anything is applied.
        val checks = Regex("""if \(gen != inputGeneration \|\| !fieldEdits\.unchangedSince\(editMark\)\) return""")
            .findAll(refresh).map { it.range.first }.toList()
        val waits = Regex("""withContext\(""").findAll(refresh).map { it.range.first }.toList()
        assertEquals(waits.size, checks.size)
        waits.zip(checks).forEach { (wait, check) -> assertTrue(check > wait) }
        // A running refresh stays cancellable by the next edit's schedule.
        assertFalse(refresh.contains("refreshJob = null"))
    }

    @Test
    fun everyCallThatCanChangeTheFieldTicksAndReadsDoNot() {
        // Unit tests run against stub Android classes, so only the ticks are observable here.
        val clock = FieldEditClock()
        val ic = MeteredInputConnection(
            android.view.inputmethod.BaseInputConnection(android.view.View(null), false),
            EditMeter(),
            clock,
        )
        fun ticks(call: () -> Unit): Boolean {
            val mark = clock.mark()
            call()
            return !clock.unchangedSince(mark)
        }
        assertTrue(ticks { ic.commitText(" teh", 1) })
        assertTrue(ticks { ic.setComposingText("te", 1) })
        assertTrue(ticks { ic.setComposingRegion(0, 2) })
        assertTrue(ticks { ic.finishComposingText() })
        assertTrue(ticks { ic.setSelection(3, 3) })
        assertTrue(ticks { ic.deleteSurroundingText(1, 0) })
        assertTrue(ticks { ic.sendKeyEvent(android.view.KeyEvent(0, 0)) })
        assertTrue(ticks { ic.performEditorAction(0) })
        assertTrue(ticks { ic.performContextMenuAction(android.R.id.paste) })
        assertTrue(ticks { ic.deleteSurroundingTextInCodePoints(1, 0) })
        assertTrue(ticks { ic.commitCorrection(null) })
        assertFalse(ticks { ic.getTextBeforeCursor(8, 0) })
        assertFalse(ticks { ic.getTextAfterCursor(8, 0) })
        assertFalse(ticks { ic.getExtractedText(null, 0) })
        assertFalse(ticks { ic.getSurroundingText(8, 8, 0) })
        assertFalse(ticks { ic.getSelectedText(0) })
        assertFalse(ticks { ic.beginBatchEdit() })
        assertFalse(ticks { ic.endBatchEdit() })
    }

    @Test
    fun everyBackgroundResultIsCheckedAgainstTheEditClockBeforeItIsShown() {
        // Suggestions, the field check and auto-shift each read the field or a snapshot of it and
        // publish later; an edit in between (a Writer rewrite at the same caret) makes them stale.
        val text = service()
        val checks = Regex("""\bgen(AtStart)? != inputGeneration[^\n]*""").findAll(text).map { it.value }.toList()
        assertTrue(checks.size >= 8)
        checks.forEach { assertTrue(it, it.contains("!fieldEdits.unchangedSince(editMark)")) }
        // A running local scoring job keeps its handle, so the next schedule cancels it.
        assertFalse(body(text, "private fun scheduleLocalSuggestionRefresh(").contains("refreshJob = null"))
    }

    @Test
    fun theLastReadingStandsForTheFieldOnlyIfNoEditFollowedIt() {
        // Closing after a same-length Writer rewrite at the same caret must read the field, not save
        // what was read before the rewrite.
        val close = body(service(), "private fun closeTelemetrySession(")
        assertTrue(close.contains("val readingIsCurrent = fieldReadJob?.isActive != true && enteredText.isCurrent(editMeter.mark)"))
        assertTrue(close.contains("if (captureFinalText && shouldRecordTelemetry() && ic != null && !readingIsCurrent) readFieldNow(ic)?.let(::observeField)"))
    }

    @Test
    fun aRestartInTheSameFieldMakesEarlierResultsAndReadingsStale() {
        // The host can change the text and restart input in the same field with no editor call from
        // the keyboard; closing before the next check must then read the field.
        val start = body(service(), "override fun onStartInput(")
        val sameField = start.substring(start.indexOf("        } else {\n            // A restart in the same field"))
            .substringBefore("clipboardRepository?.setAutomaticCaptureSuppressed")
        assertTrue(sameField.contains("inputGeneration++"))
        assertTrue(sameField.contains("resetAnalysisDedupe()"))
        assertTrue("a read under way makes the last reading old", sameField.contains("readFieldSoon()"))
    }

    @Test
    fun aRestartIsRecordedInTheSessionItInterruptsAndATypeChangeThenStartsANewOne() {
        // The restart's doubt belongs to the session whose presses it separates, so it is recorded
        // before a change of input type (whether the field capitalizes words) closes that session;
        // the next session takes the new type. With no session open there is nothing to separate.
        val start = body(service(), "override fun onStartInput(")
        val restart = start.indexOf("recordKeyTelemetry(\"input_restart\"")
        val closeOnChange = start.indexOf("closeTelemetrySession(ic = null, closeReason = \"input_type_change\")")
        val assign = start.indexOf("currentInputType = newInputType")
        assertTrue(start.lastIndexOf("if (!fieldChanged && telemetrySessionOpen)", restart) >= 0)
        assertTrue(restart in 0 until closeOnChange)
        assertTrue(closeOnChange in 0 until assign)
        assertEquals(1, Regex("""recordKeyTelemetry\("input_restart"""").findAll(start).count())
    }

    @Test
    fun aProfileChangeEndsTheSessionThatRecordedTheOldProfile() {
        val select = body(service(), "override fun onSelectProfile(")
        val close = select.indexOf("closeTelemetrySession(currentInputConnection, closeReason = \"profile_change\")")
        val assign = select.indexOf("currentProfile = nextProfile")
        val open = select.indexOf("openTelemetrySessionIfNeeded(openReason = \"profile_change\")")
        assertTrue(close in 0 until assign)
        assertTrue(assign in 0 until open)
    }
}
