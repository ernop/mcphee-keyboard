package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The text fields and texts of the app's own screens. */
class OwnTextFieldsTest {

    private fun source(path: String) = ServiceSource.main.resolve(path).readText()

    /** A field that does not ask for them gets no capitals at the beginning of a sentence. */
    @Test
    fun theFieldsForSentencesAskForCapitals() {
        val fields = mapOf(
            "writing/WritingComposerActivity.kt" to "editor = CaretEditText(this).apply {",
            "image/HandwritingOutputActivity.kt" to "sourceEdit = EditText(this).apply {",
        )
        for ((file, start) in fields) {
            val field = source(file).substringAfter("\n        $start").substringBefore("\n        }\n")
            assertTrue(file, "inputType = inputType or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES" in field)
        }
    }

    /** Beside the Writer's Undo there is room for one of these words on each of two lines. */
    @Test
    fun theWritersCountOfWordsAndIssuesFitsBesideUndo() {
        val writer = source("writing/WritingComposerActivity.kt")
        val badge = writer.substringAfter("statsBadge = TextView(this).apply {").substringBefore("\n        }\n")
        assertTrue("maxLines = 2" in badge)
        val texts = writer.substringAfter("private fun updateStatsBadge()").substringBefore("\n    }\n")
        val states = Regex("""w \u00b7 ([a-z ]+)"""").findAll(texts).map { it.groupValues[1] }.toList()
        assertEquals(listOf("partly checked", "clean"), states)
    }
}
