package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeSnapshot
import com.fuseki.mcpheekeyboard.knowledge.PersonalShorthandRule
import com.fuseki.mcpheekeyboard.knowledge.PreferredFormRule
import com.fuseki.mcpheekeyboard.suggest.KeptWords
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordReading
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.ListedWords
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.swipe.forEachIndexedWord
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * What no evidence changes. The [eager] rule writes another word whenever it may, the [idle] one never does, so
 * that only what is certain is left of the letters typed, or changed in them.
 */
class CertainWordsTest {
    private val classic = SwipeGeometry.DEFAULT_GEOMETRY
    private val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

    private fun engine(lead: Float) = TapWordSuggester.fromAssets(
        TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, ruleWith(lead = lead), TestLexiconAssets.commonNamesText,
        TestLexiconAssets.webListText, TestLexiconAssets.oneLetterWordsText,
    )

    private val eager by lazy { engine(-1_000f) }
    private val idle by lazy { engine(1_000f) }

    private fun type(word: String, board: KeyGeometry = classic, picked: Set<Int> = emptySet()) = typedOn(board, word, picked)

    private fun TapWordSuggester.space(
        presses: List<TapStreamBuffer.Entry>,
        kept: Boolean = false,
        forms: PersonalFormIndex = PersonalFormIndex.EMPTY,
    ): String = written(presses.joinToString("") { it.ch.toString() }, presses = presses, kept = kept, forms = forms)

    private fun whole(word: String): List<TapStreamBuffer.Entry> = TapStreamBuffer().run {
        putWhole(word)
        pressesOf(word)
    }

    @Test
    fun theTwoRulesDoWhatTheirNamesSay() {
        for (word in listOf("form", "house", "teh", "zorbax")) {
            assertNotEquals(word, eager.space(type(word)))
            assertEquals(word, idle.space(type(word)))
        }
    }

    /** Taken back or tapped once: words that every dictionary has as well as others, however they are capitalized. */
    @Test
    fun whatIsKeptInThisFieldStays() {
        val kept = KeptWords().apply { listOf("teh", "form", "House").forEach(::add) }
        for (word in listOf("teh", "Teh", "form", "Form", "house", "House")) {
            assertNotEquals(word, eager.space(type(word)))
            val stays = eager.decide(word, presses = type(word), kept = word in kept)
            assertEquals(word, stays.written)
            assertTrue("$word: nothing is marked", stays.row.none { it.autoCommit })
        }
        assertFalse("another word", "forms" in kept)
    }

    @Test
    fun aKeptWordIsKeptWithAnyCapitalsAndApostrophe() {
        val words = KeptWords()
        words.add("Zorbax\u2019s")
        assertTrue("zorbax's" in words && "ZORBAX\u2019S" in words && "'zorbax's'" in words)
        assertFalse("zorbax" in words)
        assertTrue(listOf("z", "Zorb", "'zorbax").all(words::anyBeginsWith))
        assertFalse(words.anyBeginsWith("orbax"))
        words.clear()
        assertFalse("another field", "zorbax's" in words)
    }

    @Test
    fun aLetterPickedFromAPopupStaysAndNoSlipIsCorrectedAroundIt() {
        assertEquals("on a board with one letter on each key", "tesk", eager.space(type("tesk", picked = setOf(3))))
        eager.updateLayoutGeometry(astra)
        for (at in 0..3) {
            val written = eager.space(type("year", astra, picked = setOf(at)))
            assertEquals("the picked letter", "year"[at], written[at])
            assertEquals("the same keys", "year".map(astra::tapLetterOf), written.map(astra::tapLetterOf))
        }
        assertEquals("spelled out", "hokol", eager.space(type("hokol", astra, picked = setOf(0, 1, 2, 3, 4))))
    }

    @Test
    fun capitalsInsideAWordAndWordsInCapitalsStay() {
        for (word in listOf("tEh", "teH", "TeH", "TEH", "NASA", "WORLD", "DONT", "OBRIEN")) assertEquals(word, eager.space(type(word)))
        assertNotEquals("only the first letter", "Teh", eager.space(type("Teh")))
        // Where a tap only names a key, the capitals stay and the letters are worked out.
        eager.updateLayoutGeometry(astra)
        val shouted = eager.space(type("WORK", astra))
        assertEquals(shouted, shouted.uppercase())
        val inner = eager.space(type("woRk", astra))
        assertEquals("$inner", listOf(false, false, true, false), inner.map { it.isUpperCase() })
        assertEquals("work".map(astra::tapLetterOf), inner.lowercase().map(astra::tapLetterOf))
    }

    private fun shorthand(trigger: String, expansion: String, isPrivate: Boolean = false) = PersonalShorthandRule(
        id = "sh_$trigger",
        trigger = trigger,
        expansion = expansion,
        activation = PersonalShorthandRule.ACTIVATION_AUTO,
        isPrivate = isPrivate,
    )

    @Test
    fun aSavedShorthandIsAlwaysWrittenOut() {
        val forms = PersonalKnowledgeSnapshot(
            shorthands = listOf(shorthand("omw", "on my way"), shorthand("w/", "with"), shorthand("zdoor", "1234", isPrivate = true)),
        ).formIndex
        for (engine in listOf(eager, idle)) {
            assertEquals("on my way", engine.space(type("omw"), forms = forms))
            assertEquals("a mark in it is no end of it", "with", engine.written("w/", forms = forms))
            for ((why, stays) in listOf(
                "taken back" to engine.decide("omw", presses = type("omw"), forms = forms, kept = true),
                "put in whole" to engine.decide("omw", presses = whole("omw"), forms = forms),
                "where nothing may change" to engine.decide("omw", presses = type("omw"), forms = forms, mayChange = false),
            )) {
                assertEquals(why, "omw", stays.written)
                assertTrue(why, stays.row.none { it.autoCommit })
            }
            assertNotEquals("not saved", "on my way", engine.space(type("omw")))
            // A private one is never written or shown unasked.
            assertTrue(engine.decide("zdoor", presses = type("zdoor"), forms = forms).row.none { "1234" in it.word })
        }
    }

    /** `Zor/Bax` is one word only while it is saved: the engine judges it by the forms that cut it out of the text. */
    @Test
    fun aSavedFormWithAMarkStaysInItsForm() {
        val forms = PersonalKnowledgeSnapshot(customWords = mapOf("zor/bax" to "Zor/Bax", "to'" to "to'")).formIndex
        for (engine in listOf(eager, idle)) {
            for (typed in listOf("zor/bax", "Zor/bax")) {
                val decision = engine.decide(typed, forms = forms)
                assertEquals("Zor/Bax", decision.written)
                assertEquals("marked", listOf("Zor/Bax"), decision.row.filter { it.autoCommit }.map { it.word })
                for (stays in listOf(engine.decide(typed, forms = forms, kept = true), engine.decide(typed, forms = forms, mayChange = false))) {
                    assertEquals(typed, stays.written)
                    assertTrue("nothing is marked", stays.row.none { it.autoCommit })
                }
            }
            for (typed in listOf("Zor/Bax", "ZOR/BAX", "to'")) assertEquals(typed, engine.written(typed, forms = forms))
        }
    }

    @Test
    fun theSpellingThatTheUserPrefersStays() {
        val forms = PersonalKnowledgeSnapshot(preferredForms = listOf(PreferredFormRule("p", from = "zorbax", to = "zorblat"))).formIndex
        assertEquals("zorblat", eager.space(type("zorblat"), forms = forms))
        assertNotEquals("zorblat", eager.space(type("zorblat")))
    }

    @Test
    fun aSavedWordTypedOnKeysOfItsOwnStaysInItsForm() {
        eager.updateUserLists(listOf("teh", "eBay"), emptyList())
        idle.updateUserLists(listOf("teh", "eBay"), emptyList())
        for (engine in listOf(eager, idle)) {
            assertEquals("teh", engine.space(type("teh")))
            assertEquals("its capitals are certain too", "eBay", engine.space(type("ebay")))
        }
        // On keys with several letters it is one of the words they can mean.
        eager.updateUserLists(listOf("hoh"), emptyList())
        eager.updateLayoutGeometry(astra)
        assertNotEquals("hoh", eager.space(type("hoh", astra)))
    }

    @Test
    fun aLoneIIsCapital() {
        for (engine in listOf(eager, idle)) {
            assertEquals("I", engine.space(type("i")))
            assertEquals("I", engine.space(type("I")))
            for ((why, stays) in listOf(
                "taken back" to engine.decide("i", presses = type("i"), kept = true),
                "put in whole" to engine.decide("i", presses = whole("i")),
                "where nothing may change" to engine.decide("i", presses = type("i"), mayChange = false),
                "a profile without capitals" to engine.decide("i", presses = type("i"), profile = "casual"),
            )) {
                assertEquals(why, "i", stays.written)
                assertEquals("$why: the capital is offered", listOf("I" to false), stays.row.map { it.word to it.autoCommit })
            }
        }
    }

    @Test
    fun anIgnoredWordStaysWhenTypedAndIsNeverOffered() {
        fun offered(typed: String): Set<String> {
            val weighed = ArrayList<WordReading>()
            val row = eager.suggest(typed, maxResults = 8, presses = type(typed)) + eager.suggestForBoundary(typed, maxResults = 8, presses = type(typed), readings = weighed)
            return (row.map { it.word } + weighed.map { it.word }).toSet()
        }
        eager.updatePersonalModel(
            PersonalTypingModel.Builder(eager::isVerifiedWord).apply { repeat(3) { addTypedText("dear world", sessionId = it + 1L) } }.build(),
        )
        assertTrue("world" in offered("wrold") && "of the" in offered("ofthe"))
        assertTrue("the" in eager.predictNextWords("of", 3) && "world" in eager.predictNextWords("dear", 3))
        eager.updateUserLists(emptyList(), listOf("world", "the"))
        assertFalse("nor as the next word", "the" in eager.predictNextWords("of", 3))
        assertFalse("nor after a word of the user's", "world" in eager.predictNextWords("dear", 3))
        assertFalse("world" in offered("wrold"))
        assertTrue("nor in two words", offered("ofthe").none { "the" in it.split(' ') })
        assertEquals("world", eager.space(type("world")))
    }

    @Test
    fun aSavedWordThatWasRemovedIsNoLongerWritten() {
        eager.updateUserLists(listOf("zorblat"), emptyList())
        // Always between the same words, so that it is known only because it is saved.
        eager.updatePersonalModel(
            PersonalTypingModel.Builder(eager::isVerifiedWord).apply {
                addOrdinaryText()
                repeat(4) { addTypedText("the zorblat is here", sessionId = it + 1L) }
            }.build(),
        )
        assertEquals("zorblat", eager.space(type("zorblst")))
        eager.updateUserLists(emptyList(), emptyList())
        assertNotEquals("zorblat", eager.space(type("zorblst")))
    }

    @Test
    fun wordsTheAppKeepsToItselfAreNeverWritten() {
        fun isPlain(word: String) = word.length in 4..8 && word.all { it in 'a'..'z' }
        // The dictionary's words to accept and never to suggest, and the known typos of the word list.
        val flagged = Files.readAllLines(Path.of("src/main/assets/mcphee/vendor/typo/en_US_2026.dic"))
            .filter { '!' in it.substringAfter('/', "") }.map { it.substringBefore('/') }.filter(::isPlain)
        val typos = LexiconConstants.WEB_TYPO_TOKENS.filter(::isPlain).sorted().take(20)
        assertTrue("${flagged.size}", flagged.size > 5)
        // All of them stand in three messages of the user, like a word of his own.
        eager.updatePersonalModel(
            PersonalTypingModel.Builder(eager::isVerifiedWord).apply {
                addOrdinaryText()
                addThreeUses("zorbax", *flagged.toTypedArray(), *typos.toTypedArray())
            }.build(),
        )
        fun isWeighed(word: String): Boolean {
            // The last letter twice: one press too many, and nothing else is as near.
            val typed = word + word.last()
            val weighed = ArrayList<WordReading>()
            eager.suggestForBoundary(typed, presses = type(typed), readings = weighed)
            return weighed.any { it.word == word }
        }
        assertTrue(isWeighed("zorbax"))
        // Only recognized when typed: brands and short forms of the word list that no dictionary has, and spellings with
        // capitals or of the supplement that no list says how frequent they are. Of these one in ten, to save time.
        val lexicon = HashSet<String>()
        val exact = ArrayList<String>()
        val uncounted = ArrayList<String>()
        val listed = LexiconConstants.parseWordList(TestLexiconAssets.en30kText)
        TestLexiconAssets.lexiconFilter.forEachIndexedWord(ListedWords(listed, SwipeBigramTable.parse("")), TestLexiconAssets.commonNames, 20, includeLongLower = true) {
            lexicon += it.lower
            if (it.exactOnly && isPlain(it.lower)) (if (it.rank <= listed.size) exact else uncounted) += it.lower
        }
        assertTrue("${exact.size} and ${uncounted.size}", exact.size > 20 && uncounted.size > 1_000)
        for (word in exact + uncounted.filterIndexed { i, _ -> i % 10 == 0 }) assertFalse(word, isWeighed(word))
        // In no dictionary, only on the web.
        val web = LexiconConstants.parseWordList(TestLexiconAssets.webListText).filter { isPlain(it) && it !in lexicon }
        assertTrue("${web.size}", web.size > 1_000)
        for (word in web.filterIndexed { i, _ -> i % 10 == 0 }) assertFalse(word, isWeighed(word))
        flagged.forEachIndexed { i, word ->
            assertFalse("number $i of the dictionary", isWeighed(word))
            assertEquals("number $i of the dictionary stays when typed", word, eager.space(type(word)))
        }
        for (word in typos) assertFalse(word, isWeighed(word))
    }

    @Test
    fun aNameTypedByItsLettersIsWrittenAsItIsSpelled() {
        idle.updateUserLists(emptyList(), emptyList(), contactNames = listOf("LeBlanc", "Zhiwei"))
        for ((typed, name) in listOf("obrien" to "O'Brien", "sarah" to "Sarah", "leblanc" to "LeBlanc", "zhiwei" to "Zhiwei")) {
            assertEquals(name, idle.space(type(typed)))
            assertEquals("taken back", typed, idle.space(type(typed), kept = true))
            assertEquals("put in whole", typed, idle.space(whole(typed)))
            assertEquals("a profile without capitals", typed, idle.decide(typed, presses = type(typed), profile = "casual").written)
            val inner = typed.replaceRange(1, 2, typed.substring(1, 2).uppercase())
            assertEquals("capitals typed inside it", inner, idle.space(type(inner)))
        }
        // Not where the letters are an ordinary word as well.
        idle.updateUserLists(emptyList(), emptyList(), contactNames = listOf("Will"))
        assertEquals("will", idle.space(type("will")))
    }

    /** By the evidence alone: names are rarer than the words beside them, and still what was typed. */
    @Test
    fun hardlyAnyListedNameBecomesAnotherWord() {
        val app = engine(TestLexiconAssets.meantWordRule.lead)
        // One in ten, to save time.
        val names = TestLexiconAssets.commonNames.map { name -> name.filter { it.isLetter() } }
            .filterIndexed { i, name -> i % 10 == 0 && name.lowercase().all { it in 'a'..'z' } }
        assertTrue("${names.size}", names.size > 900)
        val changed = names.filter { name ->
            val typed = name.lowercase().replaceFirstChar(Char::uppercase)
            app.space(type(typed)).filter { it.isLetter() }.lowercase() != name.lowercase()
        }
        assertTrue("$changed", changed.size <= 2)
    }

    @Test
    fun aTypedApostropheStays() {
        for (typed in listOf("it's", "dn't", "wel'l")) {
            val presses = pressesAt(typed, typed.map { if (it == '\'') null else SwipePoint(classic.keyX(it - 'a'), classic.keyY(it - 'a')) })
            val written = eager.written(typed, presses = presses)
            assertTrue("$typed became $written", '\'' in written)
        }
    }

    @Test
    fun aWordPutInWholeStays() {
        for (word in listOf("form", "teh", "zorbax")) assertEquals(word, eager.space(whole(word)))
        // Letters typed after it are open again, its own are not.
        eager.updateLayoutGeometry(astra)
        val written = eager.space(whole("hea") + type("r", astra))
        assertTrue(written, Regex("h.*e.*a.+").matches(written))
    }

    @Test
    fun withoutALetterThereIsNothingToChange() {
        for (typed in listOf("'", "''")) assertTrue(eager.suggestForBoundary(typed).isEmpty())
    }
}
