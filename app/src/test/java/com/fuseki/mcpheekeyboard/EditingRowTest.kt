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

    /** Digits bring no suggestions, whose refresh would tell that the field is not empty any more. */
    @Test fun textThatWasPutInIsKnownAtOnce() {
        assertTrue("if (accepted) currentFieldLooksEmpty = false" in ServiceSource.function("onTextPutIn"))
        val typed = ServiceSource.function("onKeyPress").substringAfter("commitTextWithUndoClear(ic, text)")
        assertTrue(Regex("""cursorWordContext = null\n\s*clearActiveSuggestions\(\)\n\s*renderStrip\(\)""").containsMatchIn(typed))
    }
}
