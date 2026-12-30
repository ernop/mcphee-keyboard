package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.EditCommand
import com.fuseki.mcpheekeyboard.ui.EditingRowState
import com.fuseki.mcpheekeyboard.ui.UtilityTool
import org.junit.Assert.*
import org.junit.Test

class EditingRowTest {
    private val state = EditingRowState(
        editable = true, password = false, hasText = true, hasSelection = false,
        hasClipboard = true, hasUndo = false, sensitive = false,
    )

    @Test fun fixedSlotsDoNotOverlapTheTools() {
        assertEquals(listOf("Copy All", "All", "Copy", "Paste", "Cut", "Undo", "Clear"), EditCommand.entries.map { it.label })
        assertEquals(listOf("MCP", "WRITER", "AI", "CLIP", "MIC", "NAV"), UtilityTool.entries.map { it.name })
        assertEquals(7, EditCommand.entries.map { it.controlId }.distinct().size)
        assertTrue(UtilityTool.entries.none { tool -> EditCommand.entries.any { it.name == tool.name } })
    }

    @Test fun availabilityDoesNotChangeSlots() {
        fun enabled(s: EditingRowState) = EditCommand.entries.filter(s::enabled)
        assertEquals(listOf(EditCommand.COPY_ALL, EditCommand.ALL, EditCommand.PASTE, EditCommand.CLEAR), enabled(state))
        assertEquals(EditCommand.entries, enabled(state.copy(hasSelection = true, hasUndo = true)))
        assertEquals(listOf(EditCommand.UNDO), enabled(state.copy(hasText = false, hasClipboard = false, hasUndo = true)))
        assertTrue(enabled(state.copy(editable = false, hasSelection = true, hasUndo = true)).isEmpty())
        assertTrue(enabled(state.copy(password = true, sensitive = true, hasSelection = true, hasUndo = true)).isEmpty())
        assertFalse(state.copy(sensitive = true, hasUndo = true).enabled(EditCommand.UNDO))
        assertTrue(state.copy(sensitive = true).enabled(EditCommand.COPY_ALL))
    }

    @Test fun aWordCanBeDeletedWhereverThereIsText() {
        assertTrue(state.canDeleteWord)
        assertTrue(state.copy(password = true, sensitive = true).canDeleteWord)
        assertFalse(state.copy(hasText = false).canDeleteWord)
        assertFalse(state.copy(editable = false).canDeleteWord)
        val view = ServiceSource.main.resolve("ui/UnifiedToolAreaView.kt").readText()
        assertEquals(
            "off until the first state is known, and then by this alone",
            listOf("false", "editing.canDeleteWord"),
            Regex("""delWordBtn\.isEnabled = (.*)""").findAll(view).map { it.groupValues[1] }.toList(),
        )
    }

    /** Digits and a line break bring no suggestions, whose refresh would tell that the field is not empty any more. What was selected is gone with it. */
    @Test fun textThatWasPutInIsKnownAtOnce() {
        val known = ServiceSource.function("onWritten").substringAfter("if (!accepted) return\n")
        val broken = ServiceSource.function("performEnter").substringAfter("enterApplied = ic.commitText(\"\\n\", 1)\n")
        for (fact in listOf("currentFieldLooksEmpty = false", "hasSelection = false")) assertTrue(fact, fact in known && fact in broken)
        val typed = ServiceSource.function("typeText").substringAfter("putInAsTouched(ic, text, letter)")
        assertTrue(Regex("""cursorWordContext = null\n\s*clearActiveSuggestions\(\)\n\s*renderStrip\(\)""").containsMatchIn(typed))
    }

    /** The app can still report a selection from before the edit, as that of all the text which Clear took out. */
    @Test fun whatAnEditOfThisRowLeftSelectedIsKnownAtOnce() {
        val edits = ServiceSource.function("onEditCommand")
        for (left in listOf("ALL && outcome == EditOutcome.APPLIED -> hasSelection = true",
            "CUT && outcome == EditOutcome.APPLIED -> hasSelection = false", "PASTE && outcome == EditOutcome.DISPATCHED -> hasSelection = false")) {
            assertTrue(left, "command == EditCommand.$left" in edits)
        }
        assertTrue(
            "an Undo can bring a selection back",
            "if (outcome == EditOutcome.APPLIED) {\n            hasSelection = record.restoreCaretStart != record.restoreCaretEnd" in ServiceSource.function("undoCurrent"),
        )
    }
}
