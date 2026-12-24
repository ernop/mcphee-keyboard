package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.ShiftMode
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.SwipeDecoder
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.swipe.SwipeTextHelper
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One rule decides how a word is written: saved, else learned, else a contact's name, else the dictionary's. */
class WordFormTest {

    private val classic = SwipeGeometry.DEFAULT_GEOMETRY
    private val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

    private val tap = TapWordSuggester.fromAssets(
        TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.commonNamesText,
    )
    private val swipe = SwipeDecoder.fromAssets(
        TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.commonNamesText,
    )

    private fun lists(saved: List<String> = emptyList(), ignored: List<String> = emptyList(), contacts: List<String> = emptyList()) {
        tap.updateUserLists(saved, ignored, contacts)
        swipe.updateUserLists(saved, contacts, ignored)
    }

    private fun model(model: PersonalTypingModel) {
        tap.updatePersonalModel(model)
        swipe.updatePersonalModel(model)
    }

    private fun swiped(word: String): List<String> {
        val pts = ArrayList<SwipePoint>()
        for (i in word.indices) {
            val x = classic.keyX(word[i] - 'a')
            val y = classic.keyY(word[i] - 'a')
            val from = pts.lastOrNull() ?: SwipePoint(x, y)
            for (step in 1..6) pts.add(SwipePoint(from.x + (x - from.x) * step / 6f, from.y + (y - from.y) * step / 6f))
        }
        return swipe.decode(pts, maxResults = 5).map { it.word }
    }

    private fun afterSpace(word: String): String =
        if (!tap.needsBoundaryAutoCorrectCheck(word)) word
        else tap.suggestForBoundary(word).firstOrNull()?.takeIf { it.autoCommit }?.word ?: word

    /** The forms [word] is offered in, by the way of typing it. */
    private fun offered(word: String, typo: String): Map<String, List<String>> {
        fun onBoard(geom: KeyGeometry, typed: () -> List<String>): List<String> {
            tap.updateLayoutGeometry(geom)
            return typed().filter { LexiconConstants.nameLettersKey(it) == word }
        }
        return linkedMapOf(
            "its letters" to onBoard(classic) { listOf(afterSpace(word)) },
            "a typo" to onBoard(classic) { tap.suggestForBoundary(typo, maxResults = 8).map { it.word } },
            "a prefix" to onBoard(classic) { tap.suggest(word.dropLast(1), maxResults = 8).map { it.word } },
            "merged keys" to onBoard(astra) {
                tap.suggestForBoundary(word.map { astra.tapLetterOf(it) }.joinToString(""), maxResults = 8).map { it.word }
            },
            "a swipe" to swiped(word).filter { LexiconConstants.nameLettersKey(it) == word },
        )
    }

    @Test
    fun everyWayOfTypingAWordWritesTheSameFormInTheSameOrder() {
        fun assertForm(form: String, why: String) {
            for ((way, forms) in offered("leblanc", typo = "lebalnc")) assertEquals("$why, typed by $way", listOf(form), forms)
        }
        assertForm("Leblanc", "the bundled name")
        lists(contacts = listOf("LeBlanc"))
        assertForm("LeBlanc", "a contact")
        // Learned before the name was a contact: no dictionary or list knows a word that is learned.
        val texts = listOf("dear LEBlanc you", "so dear LEBlanc is", "my dear LEBlanc has")
        model(PersonalTypingModel.Builder { false }.apply { texts.forEach { addSessionText(it) } }.build())
        assertForm("LEBlanc", "as the user's texts write it")
        lists(saved = listOf("LeBLANC"), contacts = listOf("LeBlanc"))
        assertForm("LeBLANC", "as the user saved it")
    }

    @Test
    fun aContactKeepsTheFormOfAnOrdinaryWordAndASavedFormReplacesIt() {
        for (word in listOf("will", "may")) assertEquals(word, swiped(word).first())
        lists(contacts = listOf("Will", "May"))
        for (word in listOf("will", "may")) {
            assertEquals(word, afterSpace(word))
            assertEquals(word, swiped(word).first())
        }
        lists(saved = listOf("May"), contacts = listOf("Will"))
        assertEquals("May", afterSpace("may"))
        assertEquals("a very common word too", "May", swiped("may").first())
        assertEquals("will", swiped("will").first())
        // Also where the word is one of two typed without a space, and not only offered alone.
        assertEquals("in May", tap.suggestForBoundary("inmay").first().word)
    }

    @Test
    fun spaceComparesABundledNameWithTheFormTheKeyboardWouldWrite() {
        assertEquals("Leblanc", afterSpace("Leblanc"))
        lists(contacts = listOf("LeBlanc"))
        assertTrue(tap.needsBoundaryAutoCorrectCheck("Leblanc"))
        assertEquals("LeBlanc", afterSpace("Leblanc"))
        assertFalse("written as the contact is", tap.needsBoundaryAutoCorrectCheck("LeBlanc"))
        // An ignored word stays as typed, whoever else has a form of it.
        lists(ignored = listOf("leblanc"), contacts = listOf("LeBlanc"))
        assertFalse(tap.needsBoundaryAutoCorrectCheck("leblanc"))
    }

    @Test
    fun aNameSavedWithoutItsApostropheIsOneSuggestion() {
        fun names(words: List<String>) = words.filter { LexiconConstants.nameLettersKey(it) == "obrien" }
        tap.updateLayoutGeometry(astra)
        val keys = "obrien".map { astra.tapLetterOf(it) }.joinToString("")
        assertEquals(listOf("O'Brien"), names(tap.suggestForBoundary(keys, maxResults = 8).map { it.word }))
        assertEquals(listOf("O'Brien"), names(swiped("obrien")))
        lists(saved = listOf("OBrien"))
        assertEquals(listOf("OBrien"), names(tap.suggestForBoundary(keys, maxResults = 8).map { it.word }))
        assertEquals(listOf("OBrien"), names(swiped("obrien")))
    }

    @Test
    fun theFirstCapitalOfASentenceLeavesAWordWithACapitalFurtherIn() {
        lists(saved = listOf("iPhone", "eBay", "May"))
        assertEquals("iPhone", afterSpace("Iphone"))
        assertEquals("eBay", afterSpace("Ebay"))
        assertEquals("eBay", SwipeTextHelper.applyShiftMode(swiped("ebay").first(), ShiftMode.SHIFTED))
        assertEquals("typed in capitals", "IPHONE", afterSpace("IPHONE"))
        // Every other word gets it, and of two words only the first counts.
        assertEquals("Don't", afterSpace("Dont"))
        assertEquals("The", afterSpace("Teh"))
        assertEquals("In May", tap.suggestForBoundary("Inmay").first().word)
        assertEquals("Hello", SwipeTextHelper.applyShiftMode("hello", ShiftMode.SHIFTED))
    }

    @Test
    fun nextWordsAndJoinedWordsAreWrittenAsTheUserWritesThem() {
        val known = PersonalTypingModel.Builder { true }
        repeat(3) { known.addSessionText("dear leblanc") }
        model(known.build())
        assertEquals("Leblanc", tap.predictNextWords("dear").first())
        lists(contacts = listOf("LeBlanc"))
        assertEquals("LeBlanc", tap.predictNextWords("dear").first())
        assertEquals("beautiful", tap.suggestCrossSpaceMerge("beauti", "ful"))
        lists(saved = listOf("LEBLANC", "BeautiFul"), contacts = listOf("LeBlanc"))
        assertEquals("LEBLANC", tap.predictNextWords("dear").first())
        assertEquals("BeautiFul", tap.suggestCrossSpaceMerge("beauti", "ful"))
    }
}
