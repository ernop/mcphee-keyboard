package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every correction's row says what the field showed afterwards, not what the editor returned. */
class CorrectionOutcomeWiringTest {

    /** The calls of [callee] in the service: function that makes it to its arguments. */
    private fun calls(callee: String): List<Pair<String, String>> =
        ServiceSource.functions.filterKeys { it != callee }.flatMap { (name, body) ->
            Regex("""\b$callee\(""").findAll(body).map { call ->
                var depth = 1
                val end = (call.range.last + 1 until body.length).first { i ->
                    when (body[i]) { '(' -> depth++; ')' -> depth-- }
                    depth == 0
                }
                name to body.substring(call.range.last + 1, end)
            }
        }

    private fun argument(name: String, arguments: String): String? =
        Regex("""\b$name = ([^,\n]+)""").find(arguments)?.groupValues?.get(1)?.trim()

    /** Rows of no edit: a dictionary change, recorded once it is done, and a suggestion passed over. */
    private val noEdit = setOf("dict_add", "dict_ignore", "dict_not_rare", "suggestion_ignored")

    @Test
    fun everyEditsRowCarriesTheObservedOutcome() {
        val rows = calls("recordCorrectionTelemetry")
        assertTrue("${rows.size} rows", rows.size > 20)
        val withoutOutcome = rows.filter { (_, arguments) -> argument("outcome", arguments) == null }
        for ((function, arguments) in withoutOutcome) {
            val kind = argument("kind", arguments)!!.trim('"')
            assertTrue("$function records $kind without an outcome", kind in noEdit)
        }
        // The letters that were read for those touched stand in the text already: whatever ends the word writes only itself.
        val writesNoWord = setOf("recordWordAsRead" to "if (stands) \"applied\" else \"editor_rejected\"")
        for ((function, arguments) in rows - withoutOutcome.toSet()) {
            val outcome = argument("outcome", arguments)!!
            if (function to outcome in writesNoWord) continue
            assertFalse("$function claims $outcome", "\"applied\"" in outcome)
            if (outcome.startsWith("\"")) assertTrue("$function: $outcome", Regex("\"(aborted\\w*|unverified)\"").matches(outcome))
        }
    }

    @Test
    fun aDictionaryChangeIsRecordedOnceItIsMade() {
        for ((function, change) in mapOf("onAddCustomWord" to "addCustomWord", "onIgnoreWord" to "ignoreWord", "onMarkNotRare" to "markNotRare")) {
            val body = ServiceSource.function(function)
            assertTrue(function, body.indexOf("changeSavedWords({ it.$change(word) }) {") in 0 until body.indexOf("recordCorrectionTelemetry("))
        }
        val change = ServiceSource.function("changeSavedWords")
        assertTrue(change.indexOf("change(store)") in 0 until change.indexOf("saved()"))
    }

    @Test
    fun everyReplacementReadsTheFieldBack() {
        assertEquals(setOf("replacePlannedVerified"), calls("commitPlannedReplacement").map { it.first }.toSet())
        assertTrue("classifyPlannedReadback(" in ServiceSource.function("replacePlannedVerified"))
        assertTrue("classifyReplacementReadback(" in ServiceSource.function("replaceAroundCaretVerified"))
        assertTrue("judgeVoiceInsert(" in ServiceSource.function("commitVoiceDictation"))
    }

    @Test
    fun undoIsOfferedOnlyForAnEditTheFieldMayHold() {
        for (function in listOf("applySpanEdit", "applyFullRewrite", "applyAiPreview", "handleWordDelete", "onSwipeAlternativeClicked")) {
            val body = ServiceSource.function(function)
            val accepted = body.indexOf(".editorAccepted", body.indexOf("replacePlannedVerified("))
            assertTrue(function, accepted in 0 until body.indexOf("setUndoRecord(plan.undoRecord").let { if (it < 0) body.indexOf("setUndoRecord(") else it })
        }
    }
}
