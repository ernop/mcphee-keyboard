package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * On merged keys the typed letters are only one reading of the keys pressed, so a saved spelling that
 * equals them protects that spelling, not the keys: another reading that clearly wins is written.
 */
class SavedWordOnMergedKeysTest {

    private fun suggester(design: PrefsStore.QwertyDesign): Pair<TapWordSuggester, KeyGeometry> {
        val geom = KeyboardLayout.computeKeyGeometry(design)
        val s = TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule)
        s.updateLayoutGeometry(geom, TouchCalibration.EMPTY)
        return s to geom
    }

    /** The letters [design] writes for [word] pressed at its keys' centers, and those presses. */
    private fun type(design: PrefsStore.QwertyDesign, geom: KeyGeometry, word: String): Pair<String, List<SwipePoint>> {
        val typed = HashMap<Char, Char>()
        for (k in KeyboardLayout.QWERTY.getRows(false, design).flatten()) {
            val p = k.primaryLetter ?: continue
            for (ch in k.representedLetters()) typed[ch] = p
        }
        return word.map { typed.getValue(it) }.joinToString("") to word.map { SwipePoint(geom.keyX(it - 'a'), geom.keyY(it - 'a')) }
    }

    private fun spaceWrites(s: TapWordSuggester, raw: String, taps: List<SwipePoint>, previous: String): String {
        val res = s.suggestForBoundary(raw, textBefore = previous, presses = pressesAt(raw, taps))
        return res.firstOrNull()?.takeIf { it.autoCommit }?.word ?: raw
    }

    @Test
    fun anIgnoredSpellingOfTheTypedLettersDoesNotHoldBackTheWordTheKeysMean() {
        val design = PrefsStore.QwertyDesign.COMPACT_16_ASTRA
        val (s, geom) = suggester(design)
        val (raw, taps) = type(design, geom, "shop")
        assertTrue("the fixture needs letters that spell another word", raw != "shop" && s.isVerifiedWord(raw))
        assertEquals("shop", spaceWrites(s, raw, taps, previous = "oh"))
        s.updateUserLists(customWords = emptyList(), ignoredWords = listOf(raw))
        assertEquals("shop", spaceWrites(s, raw, taps, previous = "oh"))
    }

    @Test
    fun aLearnedSpellingOfTheTypedLettersCompetesAsOneReading() {
        val design = PrefsStore.QwertyDesign.COMPACT_16_ASTRA
        val (s, geom) = suggester(design)
        val (raw, taps) = type(design, geom, "you")
        val learned = PersonalTypingModel.Builder(s::isVerifiedWord).apply {
            addOrdinaryText()
            for ((i, before) in listOf("well", "and", "so", "but").withIndex()) {
                addTypedText("$before $raw ${listOf("then", "now", "too", "again")[i]}", sessionId = i + 1L)
            }
        }.build()
        assertTrue("the fixture needs a learned spelling", raw in learned.learnedWords)
        s.updatePersonalModel(learned)
        assertEquals("you", spaceWrites(s, raw, taps, previous = "oh"))
    }

    @Test
    fun aSavedSpellingTypedOnSeparateKeysStaysAsTyped() {
        val design = PrefsStore.QwertyDesign.QWERTY_CLASSIC
        val (s, geom) = suggester(design)
        val (raw, taps) = type(design, geom, "heh")
        assertEquals("heh", raw)
        s.updateUserLists(customWords = listOf("heh"), ignoredWords = emptyList())
        assertEquals("heh", spaceWrites(s, raw, taps, previous = "oh"))
    }

    @Test
    fun aSavedSpellingTheWriterUsesOftenStillWinsOnMergedKeys() {
        val design = PrefsStore.QwertyDesign.COMPACT_16_ASTRA
        val (s, geom) = suggester(design)
        val (raw, taps) = type(design, geom, "hey")
        s.updateUserLists(customWords = listOf(raw), ignoredWords = emptyList())
        val often = PersonalTypingModel.Builder(s::isVerifiedWord).apply {
            for (i in 1..40) addTypedText("oh $raw that is funny", sessionId = i.toLong())
        }.build()
        s.updatePersonalModel(often)
        assertEquals(raw, spaceWrites(s, raw, taps, previous = "oh"))
    }
}
