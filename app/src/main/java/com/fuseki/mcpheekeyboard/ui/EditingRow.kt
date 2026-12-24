package com.fuseki.mcpheekeyboard.ui

/** Declaration order is the layout. No command is conditional on the selection. */
enum class EditCommand(val label: String, val controlId: String, val action: String) {
    COPY_ALL("Copy All", "utility_copy_all", "copy"),
    ALL("All", "utility_select_all", "select_all"),
    COPY("Copy", "utility_copy", "copy"),
    PASTE("Paste", "utility_paste", "paste"),
    CUT("Cut", "utility_cut", "cut"),
    UNDO("Undo", "utility_undo", "undo"),
    CLEAR("Clear", "utility_clear_all", "clear"),
}

enum class UtilityTool { MCP, WRITER, AI, CLIP, MIC, NAV }

data class EditingRowState(
    val editable: Boolean,
    val password: Boolean,
    val hasText: Boolean,
    val hasSelection: Boolean,
    val hasClipboard: Boolean,
    val hasUndo: Boolean,
    val sensitive: Boolean,
) {
    fun enabled(command: EditCommand): Boolean = editable && !password && when (command) {
        EditCommand.COPY_ALL, EditCommand.ALL, EditCommand.CLEAR -> hasText
        EditCommand.COPY, EditCommand.CUT -> hasSelection
        EditCommand.PASTE -> hasClipboard
        EditCommand.UNDO -> hasUndo && !sensitive
    }

    /** Also in a password field, as Backspace is. */
    val canDeleteWord: Boolean get() = editable && hasText
}
