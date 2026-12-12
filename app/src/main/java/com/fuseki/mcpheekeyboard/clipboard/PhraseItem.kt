package com.fuseki.mcpheekeyboard.clipboard

data class PhraseItem(
    val id: Long = 0L,
    val shortcut: String = "",
    val body: String,
    val isPinned: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    fun preview(maxLength: Int = 60): String =
        ClipItem.formatPreview(body, ClipItem.CATEGORY_TEXT, maxLength)
}
