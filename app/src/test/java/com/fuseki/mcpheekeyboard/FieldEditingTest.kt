package com.fuseki.mcpheekeyboard

import android.view.inputmethod.ExtractedText
import android.view.inputmethod.InputConnection
import com.fuseki.mcpheekeyboard.clipboard.ClipboardRepository
import com.fuseki.mcpheekeyboard.mcphee.*
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FieldEditingTest {
    /** No Android runtime needed. Every unexpected editor command fails the test. */
    private class Host(var text: String, val sdk: Int = 37) {
        var start = 0
        var end = 0
        var extract = true
        var prefix: Int? = null
        var selectionLimit: Int? = null
        var missingWindow = false
        var offsetUnknown = false
        var ignoreReplace = false
        /** The host takes the selection of a replacement but not its text. */
        var onlyMarks = false
        /** Every read sees at most this many leading characters, as a capping host would. */
        var cap: Int? = null
        /** What a whole-field deletion leaves behind (a host keeping a lone newline). */
        var residue = ""
        /** Where the caret stands in what is left; after it when null. */
        var residueCaret: Int? = null
        var afterReplace: () -> Unit = {}
        var selectRequests = 0
        var replaces = 0
        var commits = 0
        var clipboardWrites = 0
        var primary = "sentinel"
        val history = mutableListOf<String>()
        var privateClip = false
        var selectionEvent: (suspend (SelectAllObservation) -> Unit)? = null
        val probes = mutableListOf<Pair<Int, Int>>()
        private val lo get() = minOf(start, end)
        private val hi get() = maxOf(start, end)
        private fun change(a: Int, b: Int, replacement: String) {
            if (onlyMarks) {
                start = a
                end = b
            }
            if (ignoreReplace || onlyMarks) return
            val wipe = a == 0 && b == text.length && replacement.isEmpty()
            text = if (wipe) residue else text.replaceRange(a, b, replacement)
            start = if (wipe) residueCaret ?: residue.length else a + replacement.length
            end = start
            afterReplace()
        }
        private val visible get() = text.take(cap ?: text.length)

        private val ic = Proxy.newProxyInstance(
            InputConnection::class.java.classLoader, arrayOf(InputConnection::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getExtractedText" -> if (!extract) null else ExtractedText().also {
                    it.text = visible.take(prefix ?: text.length)
                    it.selectionStart = start
                    it.selectionEnd = end
                    it.startOffset = 0
                }
                "getTextBeforeCursor" -> text.substring(0, lo).takeLast(args[0] as Int)
                "getTextAfterCursor" -> text.substring(hi).take(args[0] as Int)
                "getSelectedText" -> text.substring(lo, hi).ifEmpty { null }
                "beginBatchEdit", "endBatchEdit", "finishComposingText" -> true
                "performContextMenuAction" -> {
                    assertEquals(android.R.id.selectAll, args[0])
                    selectRequests++
                    if (selectionEvent == null) {
                        start = 0
                        end = selectionLimit ?: text.length
                    }
                    true
                }
                "setSelection" -> {
                    // Editors clamp a selection to their text.
                    start = (args[0] as Int).coerceIn(0, text.length)
                    end = (args[1] as Int).coerceIn(0, text.length)
                    true
                }
                "replaceText" -> {
                    assertTrue(sdk >= 34)
                    assertEquals(1, args[3])
                    assertNull(args[4])
                    replaces++
                    change(args[0] as Int, args[1] as Int, args[2].toString())
                    true
                }
                "commitText" -> {
                    assertTrue(sdk < 34)
                    commits++
                    change(lo, hi, args[0].toString())
                    true
                }
                else -> error("Unexpected call: ${method.name}")
            }
        } as InputConnection

        var activeConnection: InputConnection? = ic
        val session = EditSession { activeConnection }

        private val border = InputBufferBorder(ic, null, sdk) { before, after ->
            probes += before to after
            val base = minOf(maxOf(0, lo - before), visible.length)
            if (missingWindow) null else EditorWindow(
                visible.substring(base, minOf(visible.length, hi + after)),
                if (offsetUnknown) -1 else base, start - base, end - base,
            )
        }

        fun editor(sensitive: Boolean = false): FieldEditing {
            val token = session.token()
            return FieldEditing(ic, border, null, sensitive, { session.active(token) }) {
                selectionEvent?.invoke(it)
                ic.getSelectedText(0)?.toString()
            }
        }

        fun write(content: String, sensitive: Boolean): Boolean {
            clipboardWrites++
            privateClip = sensitive
            primary = content
            if (!sensitive) history += content
            return true
        }

        fun assertNoClipboard() {
            assertEquals(0, clipboardWrites)
            assertEquals("sentinel", primary)
            assertTrue(history.isEmpty())
        }
    }

    @Test fun clipboardReadbackRequiresExactTextAndPrivacyFlag() {
        assertTrue(ClipboardRepository.matchesCopy("abc", true, StringBuilder("abc"), true))
        assertTrue(ClipboardRepository.matchesCopy("abc", false, "abc", false))
        assertFalse(ClipboardRepository.matchesCopy("abc", true, "abc", false))
        assertFalse(ClipboardRepository.matchesCopy("abc", false, null, false))
        assertFalse(ClipboardRepository.matchesCopy("abc", false, "ab", false))
    }

    @Test fun verifiedCopyPreservesReverseSelectionAndFlagsPrivateClip() = runBlocking {
        val h = Host("one\ntwo 🐈")
        h.start = 5
        h.end = 2
        assertEquals(EditOutcome.APPLIED, h.editor(true).copyAll(h::write))
        assertEquals(h.text, h.primary)
        assertTrue(h.privateClip)
        assertTrue(h.history.isEmpty())
        // A selection that ends before the text's end needs Select All, then gets put back.
        assertEquals(5 to 2, h.start to h.end)
        assertEquals(1, h.selectRequests)
        val failed = h.editor().copyAll { _, _ -> false }
        assertEquals(EditOutcome.CLIP_FAILED, failed)
        assertNotNull(failed.notice)
    }

    @Test fun allRequiresTheEntireSelectionAndNeverCopies() = runBlocking {
        val h = Host("first\nsecond")
        h.start = 2
        h.end = 3
        h.selectionLimit = 5
        assertEquals(EditOutcome.INCOMPLETE, h.editor().selectAll())
        assertEquals(2 to 3, h.start to h.end)
        h.selectionLimit = null
        assertEquals(EditOutcome.APPLIED, h.editor().selectAll())
        assertEquals(0 to h.text.length, h.start to h.end)
        h.assertNoClipboard()
    }

    @Test fun zeroOffsetPrefixWaitsForSelectionThenCopiesAll() = runBlocking {
        val h = Host("abc\nrest of field")
        h.prefix = 3
        val entered = CompletableDeferred<Unit>()
        val complete = CompletableDeferred<Unit>()
        h.selectionEvent = { event ->
            entered.complete(Unit)
            complete.await()
            h.end = h.text.length
            event.observe(0, h.end)
        }
        val result = async(start = CoroutineStart.UNDISPATCHED) { h.editor().copyAll(h::write) }
        assertTrue(entered.isCompleted)
        h.assertNoClipboard()
        complete.complete(Unit)
        assertEquals(EditOutcome.APPLIED, result.await())
        assertEquals(h.text, h.primary)
        assertEquals(listOf(h.text), h.history)
        assertTrue(h.probes.contains(1 to 1))
    }

    @Test fun partialOrContradictorySelectionCannotCopyOrDelete() = runBlocking {
        for (mode in listOf("prefix", "missing", "offset", "event", "restart")) {
            val h = Host("abcdef")
            h.prefix = 3
            when (mode) {
                "prefix" -> h.selectionLimit = 3
                "missing" -> h.missingWindow = true
                "offset" -> h.offsetUnknown = true
                "event" -> h.selectionEvent = { h.end = h.text.length; it.observe(0, 3) }
                "restart" -> h.selectionEvent = { h.end = h.text.length; h.session.begin() }
            }
            val copy = h.editor().copyAll(h::write)
            assertNotNull(mode, copy.notice)
            val result = h.editor().clear()
            assertNotNull(mode, result.outcome.notice)
            assertNull(result.undo)
            assertEquals(mode, "abcdef", h.text)
            assertEquals(0, h.replaces)
            h.assertNoClipboard()
        }
    }

    /** With everything left selected, the next key would replace the whole message. */
    @Test fun aLateCaretReportDoesNotLeaveTheFieldSelected() = runBlocking {
        for (sdk in listOf(28, 37)) {
            val h = Host("first second third", sdk)
            val steps = listOf<suspend () -> EditOutcome>({ h.editor().clear().outcome }, { h.editor().copyAll(h::write) })
            for (step in steps) {
                h.start = 6
                h.end = 6
                // The report of the key typed just before comes in while the field is being selected.
                h.selectionEvent = { h.start = 0; h.end = h.text.length; it.observe(6, 6) }
                assertEquals(EditOutcome.INCOMPLETE, step())
                assertEquals("sdk $sdk", 6 to 6, h.start to h.end)
                // What the user selected meanwhile stays.
                h.selectionEvent = { h.start = 13; h.end = h.text.length; it.observe(13, h.end) }
                assertEquals(EditOutcome.INCOMPLETE, step())
                assertEquals("sdk $sdk", 13 to h.text.length, h.start to h.end)
            }
            assertEquals("first second third", h.text)
            h.assertNoClipboard()
        }
    }

    @Test fun clearAndUndoWithoutClipboardAcrossApiBoundary() = runBlocking {
        for (sdk in listOf(28, 33, 34, 37)) {
            val original = "🌙\n".repeat(5000)
            val h = Host(original, sdk)
            h.start = 6000
            h.end = 6002
            val editor = h.editor()
            val cleared = editor.clear()
            assertEquals(EditOutcome.APPLIED, cleared.outcome)
            assertEquals("", h.text)
            assertEquals(if (sdk >= 34) 1 else 0, h.replaces)
            assertEquals(if (sdk < 34) 1 else 0, h.commits)
            assertEquals(1, h.selectRequests)
            assertEquals(EditOutcome.APPLIED, editor.undo(cleared.undo!!))
            assertEquals(original, h.text)
            assertEquals(6000 to 6002, h.start to h.end)
            h.assertNoClipboard()
        }
    }

    @Test fun nullExtractionSelectsAndChecksBothNeighborsBeforeClearing() = runBlocking {
        val h = Host("first\nsecond\nthird")
        h.extract = false
        h.start = 9
        h.end = 9
        val editor = h.editor()
        val result = editor.clear()
        assertEquals(EditOutcome.APPLIED, result.outcome)
        assertEquals(1, h.selectRequests)
        assertTrue(h.probes.all { it == 1 to 1 })
        assertEquals("", h.text)
        assertEquals(EditOutcome.APPLIED, editor.undo(result.undo!!))
        assertEquals("first\nsecond\nthird", h.text)
        assertEquals(9 to 9, h.start to h.end)
        h.assertNoClipboard()
    }

    @Test fun incompleteSelectionRestoresKnownCaretWhenExtractionMissing() = runBlocking {
        val h = Host("part plus more")
        h.extract = false
        h.start = 8
        h.end = 8
        h.selectionLimit = 4
        assertEquals(EditOutcome.INCOMPLETE, h.editor().clear().outcome)
        assertEquals(8 to 8, h.start to h.end)
        assertEquals("part plus more", h.text)
        assertEquals(0, h.replaces)
        h.assertNoClipboard()
    }

    @Test fun privateCopyKeepsItsFlagAfterHostSelectAll() = runBlocking {
        val h = Host("first\nsecond")
        h.extract = false
        assertEquals(EditOutcome.APPLIED, h.editor(true).copyAll(h::write))
        assertTrue(h.privateClip)
        assertEquals(h.text, h.primary)
        assertTrue(h.history.isEmpty())
        assertEquals(1, h.selectRequests)
    }

    @Test fun prefixCannotLimitClearOrItsUndo() = runBlocking {
        val h = Host("prefix and suffix")
        h.prefix = 6
        val editor = h.editor()
        val result = editor.clear()
        assertEquals(EditOutcome.APPLIED, result.outcome)
        assertEquals(1, h.selectRequests)
        assertEquals("", h.text)
        assertEquals(EditOutcome.APPLIED, editor.undo(result.undo!!))
        assertEquals("prefix and suffix", h.text)
        h.assertNoClipboard()
    }

    @Test fun privateClearRetainsNothingAndRejectedReplacementCannotClaimSuccess() = runBlocking {
        val h = Host("secret")
        h.ignoreReplace = true
        val rejected = h.editor().clear()
        assertEquals(EditOutcome.UNCONFIRMED, rejected.outcome)
        // Kept in case text was lost; it changes nothing while the field still holds text.
        assertEquals(EditOutcome.CHANGED, h.editor().undo(rejected.undo!!))
        assertEquals("secret", h.text)
        h.ignoreReplace = false
        val result = h.editor(true).clear()
        assertEquals(EditOutcome.APPLIED, result.outcome)
        assertNull(result.undo)
        assertEquals("", h.text)
        h.assertNoClipboard()
    }

    /** The next key would replace a text left all selected, and Undo writes only into a blank field. */
    @Test fun aRefusedClearLeavesNothingSelected() = runBlocking {
        for ((selectionStart, selectionEnd) in listOf(4 to 4, 7 to 2, 0 to 12)) for (extracts in listOf(true, false)) {
            val h = Host("a long draft").apply { onlyMarks = true; extract = extracts; start = selectionStart; end = selectionEnd }
            assertEquals(EditOutcome.UNCONFIRMED, h.editor().clear().outcome)
            assertEquals("a long draft", h.text)
            assertEquals(selectionStart to selectionEnd, h.start to h.end)
        }
    }

    @Test fun noUndoAcrossFieldBoundaryOrAfterNewInput() = runBlocking {
        val h = Host("a draft")
        val editor = h.editor()
        val record = editor.clear().undo!!
        h.text = " "
        assertNotEquals(EditOutcome.APPLIED, editor.undo(record))
        assertEquals(" ", h.text)
        h.text = ""
        h.session.remember(record, "clear", sensitive = true)
        assertNull(h.session.undo)
        assertNull(h.session.operationId)
        h.session.remember(record, "clear", sensitive = false)
        assertSame(record, h.session.undo)
        assertEquals("clear", h.session.operationId)
        h.activeConnection = Host("").activeConnection
        assertNull(h.session.undo)
        assertNull(h.session.operationId)
        h.session.begin()
        assertNull(h.session.undo)
        assertNull(h.session.operationId)
        assertEquals(EditOutcome.CHANGED, editor.undo(record))
        assertEquals("", h.text)
        h.assertNoClipboard()
    }

    @Test fun clearKeepsUndoWhenItsDeletionCannotBeReadBack() = runBlocking {
        val h = Host("a long draft")
        h.start = h.text.length
        h.end = h.text.length
        h.afterReplace = { h.extract = false; h.missingWindow = true }
        val editor = h.editor()
        val result = editor.clear()
        assertEquals(EditOutcome.UNCONFIRMED, result.outcome)
        assertEquals("", h.text)
        val record = result.undo!!
        assertEquals(EditOutcome.INCOMPLETE, editor.undo(record))
        h.extract = true
        h.missingWindow = false
        h.afterReplace = {}
        assertEquals(EditOutcome.APPLIED, editor.undo(record))
        assertEquals("a long draft", h.text)
        h.assertNoClipboard()
    }

    @Test fun clearReturnsNoUndoOnceItsSessionHasEnded() = runBlocking {
        val h = Host("a long draft")
        h.start = h.text.length
        h.end = h.text.length
        h.afterReplace = { h.session.begin() }
        val ended = h.editor().clear()
        assertEquals("", h.text)
        assertNull(ended.undo)
        assertNull(h.session.undo)
    }

    /** An app can restart input right after a Clear and leave a newline or its placeholder in the field. */
    @Test fun aClearIsUndoneExactlyAfterInputStartedAgainInItsField() = runBlocking {
        for (sdk in listOf(28, 37)) for (left in listOf("", "\n", "\u200bHelp me writeSwipe \u279e")) for (caret in setOf(0, left.length)) {
            val case = "sdk $sdk, ${left.length} left, caret $caret"
            val text = "Dear Sam,\nsee you \uD83C\uDF19 soon "
            val h = Host(text, sdk)
            h.start = 12
            h.end = 7
            h.residue = left
            h.residueCaret = caret
            val cleared = h.editor().clear()
            assertEquals(case, EditOutcome.APPLIED, cleared.outcome)
            assertEquals(case, left, h.text)
            h.session.remember(cleared.undo, "clear", sensitive = false)
            h.activeConnection = Host("").activeConnection
            h.session.begin(sameField = true)
            assertEquals(case, "clear", h.session.operationId)
            val outcome = h.editor().undo(h.session.undo!!)
            assertEquals(case, EditOutcome.APPLIED, outcome)
            assertEquals(case, text, h.text)
            assertEquals("$case: the selection as it was", 12 to 7, h.start to h.end)
            h.session.afterUndo(outcome)
            assertNull(case, h.session.undo)
            h.assertNoClipboard()
        }
    }

    /** What reads as blank at first can be the start of a text. */
    @Test fun aBlankStartOfATextIsNoClearedField() = runBlocking {
        for (blank in listOf("\n", "\u200b")) {
            val h = Host("a draft")
            val record = h.editor().clear().undo!!
            h.text = blank + "something new"
            h.prefix = blank.length
            assertEquals(EditOutcome.INCOMPLETE, h.editor().undo(record))
            assertEquals(blank + "something new", h.text)
        }
    }

    @Test fun sameFieldRestartsKeepUndoHistoryAndAnotherFieldClearsIt() {
        val clear = TextEditPlanner.UndoRecord("", "a draft", 0, 0, 7, 7, isFullFieldClear = true)
        val edit = TextEditPlanner.UndoRecord("a draught", "ft", 5, 9, 7, 7)
        fun left(record: TextEditPlanner.UndoRecord, step: EditSession.() -> Unit): Boolean {
            val h = Host("")
            h.session.remember(record, "id", sensitive = false)
            h.session.step()
            assertEquals(h.session.hasUndo, h.session.operationId != null)
            return h.session.hasUndo
        }
        val preserved = listOf<EditSession.() -> Unit>({ onCaretMoved() }, { begin(sameField = true) })
        for (step in preserved) {
            assertTrue(left(clear, step))
            assertTrue(left(edit, step))
        }
        assertFalse("another field clears Clear undo", left(clear) { begin() })
        assertFalse("another field clears edit undo", left(edit) { begin() })
        // An Undo that failed: the cleared text has not come back, and may be nowhere else.
        for (outcome in EditOutcome.entries) {
            assertEquals("$outcome", outcome != EditOutcome.APPLIED, left(clear) { afterUndo(outcome) })
            assertEquals("$outcome", outcome == EditOutcome.INCOMPLETE, left(edit) { afterUndo(outcome) })
        }
    }

    @Test fun aSecondClearKeepsTheUndoOfTheFirst() = runBlocking {
        val h = Host("note to self")
        h.start = h.text.length
        h.end = h.text.length
        h.residue = "\n"
        val first = h.editor().clear().undo!!
        h.residue = ""
        val second = h.editor().clear()
        assertEquals(EditOutcome.APPLIED, second.outcome)
        assertEquals("", h.text)
        assertNull("the line break it took out is no text", second.undo)
        assertEquals(EditOutcome.APPLIED, h.editor().undo(first))
        assertEquals("note to self", h.text)
    }

    @Test fun onlyAFieldReadShowingTextOrASelectionEndsClearUndo() {
        assertFalse(EditSession.clearOutlived(available = false, hasSelection = false, before = "", after = ""))
        assertFalse(EditSession.clearOutlived(available = true, hasSelection = false, before = "\n", after = " "))
        assertTrue(EditSession.clearOutlived(available = true, hasSelection = false, before = "", after = "x"))
        assertTrue(EditSession.clearOutlived(available = true, hasSelection = false, before = "typed", after = ""))
        assertTrue(EditSession.clearOutlived(available = true, hasSelection = true, before = "", after = ""))
    }

    @Test fun aLoneNewlineLeftByTheHostCountsAsCleared() = runBlocking {
        val h = Host("note to self")
        h.start = h.text.length
        h.end = h.text.length
        h.residue = "\n"
        val editor = h.editor()
        val result = editor.clear()
        assertEquals(EditOutcome.APPLIED, result.outcome)
        assertEquals(EditOutcome.APPLIED, editor.undo(result.undo!!))
        assertEquals("note to self", h.text)
    }

    @Test fun matchingCappedReadsCannotPassForTheWholeField() = runBlocking {
        val h = Host("abcdefgh")
        h.cap = 5
        h.start = 2
        h.end = 2
        assertEquals(EditOutcome.INCOMPLETE, h.editor().copyAll(h::write))
        assertEquals(EditOutcome.INCOMPLETE, h.editor().clear().outcome)
        assertEquals("abcdefgh", h.text)
        assertEquals(0, h.replaces)
        h.assertNoClipboard()
        // Uncapped, a caret at the end needs no Select All.
        h.cap = null
        h.start = 8
        h.end = 8
        h.selectRequests = 0
        assertEquals(EditOutcome.APPLIED, h.editor().copyAll(h::write))
        assertEquals(0, h.selectRequests)
    }

    @Test fun copyAllPutsBackTheSelectionThatSelectAllReplaced() = runBlocking {
        val h = Host("one two three")
        h.start = 4
        h.end = 4
        assertEquals(EditOutcome.APPLIED, h.editor().copyAll(h::write))
        assertEquals(h.text, h.primary)
        assertEquals(1, h.selectRequests)
        assertEquals(4 to 4, h.start to h.end)
        assertEquals(EditOutcome.CLIP_FAILED, h.editor().copyAll { _, _ -> false })
        assertEquals(4 to 4, h.start to h.end)
        // The command that asks for everything selected keeps it.
        assertEquals(EditOutcome.APPLIED, h.editor().selectAll())
        assertEquals(0 to h.text.length, h.start to h.end)
    }

    @Test fun selectionCopyNeedsTextAndCutAlsoNeedsAbsoluteOffsets() {
        val h = Host("abcdef")
        h.offsetUnknown = true
        h.start = 2
        h.end = 4
        assertEquals(EditOutcome.NO_SELECTION, h.editor().copySelection(true, h::write))
        h.assertNoClipboard()
        assertEquals(EditOutcome.APPLIED, h.editor().copySelection(false, h::write))
        assertEquals("cd", h.primary)
        assertEquals("abcdef", h.text)
    }

    @Test fun selectionCommandsNeverSendHostCutOrOperateOnEmptySelection() {
        val h = Host("abcdef")
        val editor = h.editor()
        for (cut in listOf(false, true)) assertEquals(EditOutcome.NO_SELECTION, editor.copySelection(cut, h::write))
        h.assertNoClipboard()
        h.start = 4
        h.end = 2
        assertEquals(EditOutcome.APPLIED, editor.copySelection(false, h::write))
        assertEquals("cd", h.primary)
        assertEquals(EditOutcome.CLIP_FAILED, editor.copySelection(true) { _, _ -> false })
        assertEquals("abcdef", h.text)
        assertEquals(EditOutcome.CHANGED, editor.copySelection(true) { _, _ -> h.end = h.start; true })
        assertEquals("abcdef", h.text)
        h.end = 2
        assertEquals(EditOutcome.APPLIED, editor.copySelection(true, h::write))
        assertEquals("abef", h.text)
        assertEquals("cd", h.primary)
    }

    @Test fun writerRewriteNeverReplacesAFieldItCouldReadOnlyInPart() = runBlocking {
        // The reported case: every read is capped, so a window starting at 0 is still a prefix.
        val h = Host("kept intro\nunseen tail")
        h.cap = 10
        h.start = 4
        h.end = 4
        for (passive in listOf(true, false)) {
            val result = h.editor().rewriteWhole("edited draft", passive) { true }
            assertEquals(Rewrite.INCOMPLETE, result.outcome)
            assertNull(result.undo)
        }
        assertEquals("kept intro\nunseen tail", h.text)
        assertEquals(0, h.replaces)
        assertEquals(4 to 4, h.start to h.end)
        assertNull(h.editor().readWhole())

        // Contrast: the same field read whole is replaced, with the caret after the draft.
        h.cap = null
        val applied = h.editor().rewriteWhole("kept intro\nedited tail") { true }
        assertEquals(Rewrite.APPLIED, applied.outcome)
        assertEquals("kept intro\nedited tail", h.text)
        assertEquals(h.text.length to h.text.length, h.start to h.end)
        assertEquals(1, h.replaces)
    }

    @Test fun writerRewriteReplacesOnlyTheChangedMiddleAndCanBeUndone() = runBlocking {
        for (sdk in listOf(28, 33, 34, 37)) {
            val original = "Dear Sam,\nthe old middle 🌙\nThanks"
            val target = "Dear Sam,\nthe new and longer middle 🌙\nThanks"
            val h = Host(original, sdk)
            h.start = original.length
            h.end = original.length
            val editor = h.editor()
            val result = editor.rewriteWhole(target) { it == original }
            assertEquals(Rewrite.APPLIED, result.outcome)
            assertEquals(target, h.text)
            assertEquals(0, h.selectRequests)
            val undo = result.undo!!
            assertEquals("old", undo.beforeSlice)
            assertEquals(EditOutcome.APPLIED, editor.undo(undo))
            assertEquals(original, h.text)
            assertEquals(original.length to original.length, h.start to h.end)
        }
    }

    @Test fun automaticWriterStepsNeverSelectTheField() = runBlocking {
        val h = Host("draft with caret inside")
        h.start = 5
        h.end = 5
        assertEquals(Rewrite.INCOMPLETE, h.editor().rewriteWhole("other", passive = true) { true }.outcome)
        assertNull(h.editor().readWhole(passive = true))
        assertEquals(0, h.selectRequests)
        assertEquals("draft with caret inside", h.text)
        // A tapped step proves the field through Select All and puts the caret back when it reads.
        assertEquals(WholeField(h.text, 5, 5), h.editor().readWhole())
        assertEquals(1, h.selectRequests)
        assertEquals(5 to 5, h.start to h.end)
        assertEquals(Rewrite.APPLIED, h.editor().rewriteWhole("other") { true }.outcome)
        assertEquals("other", h.text)
    }

    @Test fun writerRewriteChangesNothingTheTestRejectsOrThatAlreadyMatches() = runBlocking {
        val h = Host("typed after Writer opened")
        h.start = 3
        h.end = 3
        val declined = h.editor().rewriteWhole("draft") { it == "what Writer opened with" }
        assertEquals(Rewrite.DECLINED, declined.outcome)
        assertNull(declined.undo)
        assertEquals("typed after Writer opened", h.text)
        assertEquals(3 to 3, h.start to h.end)
        assertEquals(0, h.replaces)
        assertEquals(Rewrite.MATCHES, h.editor().rewriteWhole(h.text) { error("not asked when it matches") }.outcome)
        assertEquals(0, h.replaces)
    }

    @Test fun writerRewriteFillsAnEmptyFieldAtItsCaretAndReadsItBack() = runBlocking {
        for (extract in listOf(true, false)) {
            val h = Host("", sdk = 33)
            h.extract = extract
            val result = h.editor().rewriteWhole("hello from writer") { it.isEmpty() }
            assertEquals(Rewrite.APPLIED, result.outcome)
            assertEquals("hello from writer", h.text)
            assertEquals(0, h.selectRequests)
            assertEquals(1, h.commits)
        }
    }

    @Test fun aWriteTheHostIgnoresOrLosesIsNeverReportedAsDelivered() = runBlocking {
        val h = Host("old text")
        h.start = h.text.length
        h.end = h.text.length
        h.ignoreReplace = true
        val ignored = h.editor().rewriteWhole("new text") { true }
        assertEquals(Rewrite.MISMATCH, ignored.outcome)
        assertEquals("old text", h.text)
        // Its undo changes nothing while the field does not hold the draft.
        assertEquals(EditOutcome.CHANGED, h.editor().undo(ignored.undo!!))
        h.ignoreReplace = false
        h.afterReplace = { h.extract = false; h.missingWindow = true }
        assertEquals(Rewrite.UNCONFIRMED, h.editor().rewriteWhole("new text") { true }.outcome)
        assertEquals("new text", h.text)
    }

    @Test fun aWriterRewriteStopsWhenItsSessionEnds() = runBlocking {
        val h = Host("abc def")
        h.start = 2
        h.end = 2
        h.selectionEvent = { h.end = h.text.length; h.start = 0; it.observe(0, h.text.length); h.session.begin() }
        assertEquals(Rewrite.CHANGED, h.editor().rewriteWhole("xyz") { true }.outcome)
        assertEquals("abc def", h.text)
        assertEquals(0, h.replaces)
    }

    @Test fun aWriterReturnTheAppDidNotTakeLeavesTheUndoOfAClear() = runBlocking {
        val h = Host("a long draft", sdk = 33)
        h.start = h.text.length
        h.end = h.text.length
        h.session.remember(h.editor().clear().undo, "clear", sensitive = false)
        assertEquals("", h.text)
        h.ignoreReplace = true
        val result = h.editor().rewriteWhole("from Writer") { true }
        assertEquals("nothing was put in", "", h.text)
        assertEquals(Rewrite.MISMATCH, result.outcome)
        h.session.remember(result.undo, null, sensitive = false, proven = result.outcome == Rewrite.APPLIED)
        h.ignoreReplace = false
        assertEquals(EditOutcome.APPLIED, h.session.undo?.let(h.editor()::undo))
        assertEquals("a long draft", h.text)
    }

    /** The app may have refused the return and may not have: the text of the Clear is nowhere else, the draft is still in Writer. */
    @Test fun anEditInDoubtDoesNotTakeThePlaceOfAClearsUndo() = runBlocking {
        val h = Host("a long draft", sdk = 33)
        h.start = h.text.length
        h.end = h.text.length
        val clear = h.editor().clear().undo
        val writer = Host("a").editor().rewriteWhole("ab") { true }.undo
        assertNotNull(writer)
        h.session.remember(clear, "clear", sensitive = false)
        h.session.remember(writer, null, sensitive = false, proven = false)
        assertSame(clear, h.session.undo)
        h.session.remember(writer, null, sensitive = false, proven = true)
        assertSame(writer, h.session.undo)
        h.session.remember(clear, "clear", sensitive = false)
        h.session.afterWrite(accepted = false)
        assertSame("the app took nothing", clear, h.session.undo)
        h.session.afterWrite(accepted = true)
        assertSame("writes keep Clear reachable on the stack", clear, h.session.undo)
        h.session.remember(writer, null, sensitive = false)
        h.session.afterWrite(accepted = false)
        assertSame("a refused write leaves edit undo intact", writer, h.session.undo)
    }
}
