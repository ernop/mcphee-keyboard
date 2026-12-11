package com.fuseki.mcpheekeyboard.clipboard

data class ClipItem(
    val id: Long = 0L,
    val content: String,
    val timestamp: Long = System.currentTimeMillis(),
    val category: String = detectCategory(content),
    val isPinned: Boolean = false,
    val sourceApp: String? = null,
) {
    fun preview(maxLength: Int = 36): String {
        val singleLine = content.replace('\n', ' ').replace('\r', ' ').trim()
        return if (singleLine.length <= maxLength) singleLine else singleLine.take(maxLength - 1) + "\u2026"
    }

    companion object {
        const val CATEGORY_TEXT = "text"
        const val CATEGORY_URL = "url"
        const val CATEGORY_CODE = "code"

        fun detectCategory(content: String): String {
            val trimmed = content.trim()
            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return CATEGORY_URL
            }
            if ((trimmed.contains("{") && trimmed.contains("}")) ||
                trimmed.contains("fun ") ||
                trimmed.contains("function ") ||
                trimmed.contains("import ") ||
                trimmed.contains("=>")
            ) {
                return CATEGORY_CODE
            }
            return CATEGORY_TEXT
        }
    }
}
