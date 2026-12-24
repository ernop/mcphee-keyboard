package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words that may come next follow a word that the field shows, never one that the app refused. */
class NextWordsWiringTest {

    private val word = "offerNextWords("

    @Test
    fun aKeyOrAPickOffersThemAtOnePlace() {
        assertEquals(
            // The others work them out from the text of the field.
            setOf("offerNextWords", "clearActiveSuggestions", "updateActiveSuggestionsFromText", "scheduleLocalSuggestionRefresh", "runSuggestionRefresh"),
            ServiceSource.functions.filterValues { "nextWordPredictions = " in it }.keys - "renderStrip",
        )
        assertEquals(
            setOf("onActiveSuggestionClicked", "onNextWordClicked", "handleBoundaryCommit"),
            ServiceSource.functions.filterValues { word in it }.keys - "offerNextWords",
        )
        assertTrue("nextWordPredictions = if (stands) {" in ServiceSource.function("offerNextWords"))
    }

    @Test
    fun theyWaitForTheAnswerOfTheField() {
        for (function in listOf("onActiveSuggestionClicked", "onNextWordClicked")) {
            val body = ServiceSource.function(function)
            assertTrue(function, body.indexOf(word) > body.indexOf(".editorAccepted"))
            // Refused: the row goes back to what fits the word that is still there.
            assertTrue(function, Regex("""offerNextWords\(\w+(\.word)?, stands = (\w+) && addSpace\)\n\s*if \(!\2\) scheduleSuggestionRefresh\(delayMs = 0L\)""").containsMatchIn(body))
        }
        val end = ServiceSource.function("handleBoundaryCommit")
        val changed = end.indexOf("offerNextWords(candidate.word, stands = autoApplied && ")
        val asTyped = end.indexOf("offerNextWords(currentWord, stands = boundaryCommitted && ")
        assertTrue(changed > end.indexOf("val autoApplied = autoEdit.editorAccepted"))
        assertTrue(asTyped > end.indexOf("commitTextWithUndoClear(ic, boundaryText)\n            }\n        }"))
        assertTrue("scheduleSuggestionRefresh(delayMs = 0L)" in end.substringAfter("if (!autoApplied) {").substringBefore("}"))
    }
}
