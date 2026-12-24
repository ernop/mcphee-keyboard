package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.TypedLetters
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A tap on a key with several letters types the key's tap letter whichever was meant, so the letters
 * typed are evidence of the keys only, and a letter picked from the key's popup is the letter meant.
 */
class TypedLettersTest {

    private val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
    private val classic = SwipeGeometry.DEFAULT_GEOMETRY

    private val tap: TapWordSuggester by lazy {
        TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            commonNamesText = TestLexiconAssets.commonNamesText,
        ).also { it.updateLayoutGeometry(astra) }
    }

    /** Types [word] on [geometry]: a tap per letter, or a pick from the popup for the letters at [picked]. */
    private fun type(word: String, geometry: KeyGeometry = astra, picked: Set<Int> = emptySet()): List<TapStreamBuffer.Entry> {
        val stream = TapStreamBuffer()
        word.forEachIndexed { i, ch ->
            val low = ch.lowercaseChar()
            val letter = if (i in picked) low else geometry.tapLetterOf(low)
            val at = SwipePoint(geometry.keyX(low - 'a'), geometry.keyY(low - 'a'))
            stream.recordChar(if (ch.isUpperCase()) letter.uppercaseChar() else letter, at, chosen = i in picked)
        }
        return stream.snapshot()
    }

    private fun List<TapStreamBuffer.Entry>.text() = joinToString("") { it.ch.toString() }

    /** What Space leaves in the text for these presses. */
    private fun space(presses: List<TapStreamBuffer.Entry>, previous: String? = null, reverted: Set<String> = emptySet()): String {
        val raw = presses.text()
        if (!tap.needsBoundaryAutoCorrectCheck(raw, sessionReverted = reverted, presses = presses)) return raw
        return boundary(presses, previous, reverted).firstOrNull { it.autoCommit }?.word ?: raw
    }

    private fun boundary(
        presses: List<TapStreamBuffer.Entry>,
        previous: String? = null,
        reverted: Set<String> = emptySet(),
    ): List<TapSuggestion> = tap.suggestForBoundary(
        presses.text(), previousWord = previous, tapPoints = presses.map { it.point }, sessionReverted = reverted, presses = presses,
    )

    private fun live(presses: List<TapStreamBuffer.Entry>): List<TapSuggestion> =
        tap.suggest(presses.text(), tapPoints = presses.map { it.point }, presses = presses)

    private fun modelWithUses(word: String, uses: Int): PersonalTypingModel {
        val builder = PersonalTypingModel.Builder(tap::isVerifiedWord)
        repeat(uses) { builder.addSessionText("$word there", sessionId = it.toLong()) }
        return builder.build()
    }

    @Test
    fun onlyTheTapLetterOfAKeyWithSeveralLettersIsATapOnIt() {
        // Astra: `yuh` taps as h, `qwer` as e; s, t and n are alone on their keys.
        assertTrue(astra.isTapOnMergedKey('h'))
        assertTrue(astra.isTapOnMergedKey('E'))
        for (never in "yuqwrz") assertFalse("$never", astra.isTapOnMergedKey(never))
        for (alone in "stn") assertFalse("$alone", astra.isTapOnMergedKey(alone))
        assertEquals('h', astra.tapLetterOf('y'))
        assertEquals('s', astra.tapLetterOf('s'))
        for (ch in 'a'..'z') {
            assertEquals(ch, classic.tapLetterOf(ch))
            assertFalse(classic.isTapOnMergedKey(ch))
        }
    }

    @Test
    fun aWordIsOpenChosenOrTypedLetterByLetter() {
        fun letters(word: String, picked: Set<Int> = emptySet(), geometry: KeyGeometry = astra): TypedLetters {
            val presses = type(word, geometry, picked)
            return TypedLetters.of(presses.text(), presses, geometry)
        }
        assertTrue(letters("hey").hasOpen)
        assertFalse(letters("hey").isSpelledOut)
        assertTrue("one letter is still open", letters("hey", picked = setOf(0, 1)).hasOpen)
        val spelled = letters("hey", picked = setOf(0, 1, 2))
        assertFalse(spelled.hasOpen)
        assertTrue(spelled.isSpelledOut)
        assertTrue("s, t and n have keys of their own", letters("tents", picked = setOf(1)).isSpelledOut)
        assertFalse("typed on keys of their own", letters("nts").run { hasOpen || isSpelledOut })
        assertFalse(letters("hey", geometry = classic).hasOpen)
        assertFalse("no key of this board carries several letters", letters("hey", picked = setOf(0), geometry = classic).isSpelledOut)
    }

    @Test
    fun lettersWithoutAKnownPressAreOpenUnlessOneCannotComeFromATap() {
        fun open(word: String, presses: List<TapStreamBuffer.Entry> = emptyList()) = TypedLetters.of(word, presses, astra).hasOpen
        assertTrue("tap letters alone", open("heh"))
        assertFalse("y is never typed by a tap, so the word was put there", open("hey"))
        // `year` was put there; the letter tapped after it is open, the word before it is not.
        val added = TapStreamBuffer().apply { recordChar('a', SwipePoint(0f, 0f)) }
        assertTrue(open("yeara", added.pressesOf("yeara")))
        assertEquals("yearz", "yearz".takeIf { TypedLetters.of("yeara", added.pressesOf("yeara"), astra).reads(it, "yeara") })
        assertFalse(TypedLetters.of("yeara", added.pressesOf("yeara"), astra).reads("hears", "yeara"))
    }

    @Test
    fun chosenLettersStayInPlaceForSameLengthAndCompletionsAndInOrderOtherwise() {
        val presses = type("hear", picked = setOf(0, 2)) // h* e a* e
        val typed = TypedLetters.of(presses.text(), presses, astra)
        assertTrue(typed.keepsChosen("hear", presses.text(), completion = false))
        assertFalse("year", typed.keepsChosen("year", presses.text(), completion = false))
        assertTrue(typed.keepsChosen("heartily", presses.text(), completion = true))
        assertFalse(typed.keepsChosen("yearly", presses.text(), completion = true))
        assertTrue("one letter fewer", typed.keepsChosen("har", presses.text(), completion = false))
        assertTrue("one letter more", typed.keepsChosen("heart", presses.text(), completion = false))
        assertFalse("the a is gone", typed.keepsChosen("here", presses.text(), completion = false))
        assertTrue("an apostrophe is no letter", typed.keepsChosen("he'ar", presses.text(), completion = false))
    }

    @Test
    fun aSavedWordEqualToTheTapLettersCompetesInsteadOfWinning() {
        val you = type("you")
        assertEquals("hoh", you.text())
        assertEquals("you", space(you))
        tap.updateUserLists(listOf("hoh"), emptyList())
        assertEquals("saved, hardly used", "you", space(you))
        assertTrue("still offered", boundary(you).any { it.word == "hoh" })
        // Used far more than `you`, it is what these keys most likely mean.
        tap.updatePersonalModel(modelWithUses("hoh", 400))
        assertEquals("hoh", space(you))
        tap.updatePersonalModel(PersonalTypingModel.EMPTY)
        // Its letters typed as such are the word, on any board.
        assertEquals("hoh", space(type("hoh", picked = setOf(0, 1, 2))))
        tap.updateLayoutGeometry(classic)
        assertEquals("hoh", space(type("hoh", classic)))
    }

    @Test
    fun betweenASavedWordAndAWordOfTheSameKeysTheOneUsedMoreIsWritten() {
        assertEquals("heh", type("hey").text())
        tap.updateUserLists(listOf("heh"), emptyList())
        tap.updatePersonalModel(modelWithUses("hey", 5))
        assertEquals("hey", space(type("hey")))
        tap.updatePersonalModel(modelWithUses("heh", 5))
        assertEquals("heh", space(type("hey")))
    }

    @Test
    fun aSavedWordTheTapLettersDoNotSpellIsStillWritten() {
        tap.updateUserLists(listOf("Fuseki"), emptyList())
        assertEquals("Fuseki", space(type("fuseki")))
        assertEquals("another word on other keys", "hello", space(type("hello")))
    }

    @Test
    fun aLearnedWordEqualToTheTapLettersCompetesToo() {
        val builder = PersonalTypingModel.Builder(tap::isVerifiedWord)
        for (context in listOf("new", "a", "the")) builder.addSessionText("$context hoh there")
        val model = builder.build()
        assertEquals(setOf("hoh"), model.learnedWords)
        tap.updatePersonalModel(model)
        assertEquals("you", space(type("you")))
        tap.updateLayoutGeometry(classic)
        assertEquals("hoh", space(type("hoh", classic)))
    }

    @Test
    fun aLearnedWordOfTapLettersGetsItsCapitals() {
        fun learn(word: String) {
            val builder = PersonalTypingModel.Builder(tap::isVerifiedWord)
            for (context in listOf("new", "a", "the")) builder.addSessionText("$context $word there")
            tap.updatePersonalModel(builder.build())
            assertEquals(setOf(word.lowercase()), builder.build().learnedWords)
        }
        for (word in listOf("Tehdoh", "TehDoh")) {
            learn(word)
            assertEquals("a tap types each of its letters", "tehdoh", type("tehdoh").text())
            assertEquals(word, space(type("tehdoh")))
            assertEquals("changed back in this text", "tehdoh", space(type("tehdoh"), reverted = setOf("tehdoh")))
            tap.updateLayoutGeometry(classic)
            assertEquals("one letter on every key", word, space(type("tehdoh", classic)))
            tap.updateLayoutGeometry(astra)
        }
        learn("tehdoh")
        assertEquals("tehdoh", space(type("tehdoh")))
        assertEquals("the first of a sentence", "Tehdoh", space(type("Tehdoh")))
        // Its capitals do not make it likelier than another word of the same keys.
        learn("Hoh")
        assertEquals("you", space(type("you")))
    }

    @Test
    fun wordsInCapitalsAreWorkedOutFromTheKeysToo() {
        assertEquals("EOEO", type("WORK").text())
        assertEquals("WORK", space(type("WORK")))
        assertEquals("THANKS", space(type("THANKS")))
        assertEquals("letters typed as such stay", "TNT", space(type("TNT")))
        assertEquals("spelled out", "HEH", space(type("HEH", picked = setOf(0, 1, 2))))
        assertEquals("undone in this field", "EOEO", space(type("WORK"), reverted = setOf("eoeo")))
        // Where each key has one letter, capitals are the user's own and stay.
        tap.updateLayoutGeometry(classic)
        for (word in listOf("WORK", "NASA", "TEH")) assertEquals(word, space(type(word, classic)))
    }

    @Test
    fun aLetterPickedFromAPopupIsNeverChanged() {
        assertEquals("the same keys", type("year").text(), type("hear").text())
        assertEquals("year", boundary(type("year")).first().word)
        val picked = type("hear", picked = setOf(0))
        assertEquals("hear", space(picked))
        assertTrue(live(picked).toString(), live(picked).none { it.word.startsWith("y") })
        assertTrue(live(type("hea", picked = setOf(0))).none { it.word.startsWith("ye") })
        // The other letters are still worked out.
        assertEquals("work", space(type("work", picked = setOf(0))))
        assertEquals("work", space(type("work", picked = setOf(3))))
    }

    /** The presses of a word put in from a chip or by a swipe. */
    private fun chosen(word: String) = TapStreamBuffer().run {
        putWhole(word)
        pressesOf(word)
    }

    @Test
    fun theStripOffersTheOtherWordsOfTheKeysForAFinishedWord() {
        fun offers(presses: List<TapStreamBuffer.Entry>, other: String) {
            val strip = live(presses)
            assertTrue("$other in $strip", strip.any { it.word == other })
            assertTrue("$strip", strip.none { it.autoCommit })
        }
        // Space wrote one word of these keys where the other was meant, and the caret comes back to it.
        for ((written, meant) in listOf("home" to "hole", "Year" to "Hear", "top" to "too")) {
            val nothingKnown = written.map { TapStreamBuffer.Entry(it, null, isSpace = false) }
            offers(nothingKnown, meant)
            assertEquals("Space leaves it", written, space(nothingKnown))
        }
        offers(chosen("hole"), "home")
        // Tapped, the likelier word is the one Space writes.
        assertEquals("home", live(type("hole")).single { it.autoCommit }.word)
        // A picked letter is not up for change, and on a board with a key for each letter these are other keys.
        assertTrue(live(type("top", picked = setOf(2))).none { it.word == "too" })
        tap.updateLayoutGeometry(classic)
        assertTrue(live(type("home", classic)).none { it.word == "hole" })
    }

    @Test
    fun aWordChosenFromTheStripIsNotWorkedOutAgain() {
        assertEquals("the likelier word of these keys", "home", space(type("hole")))
        assertEquals("hole", space(chosen("hole")))
        assertEquals("HOLE", space(chosen("HOLE")))
        assertFalse(tap.isUndecidedWord("hole", chosen("hole"), listOf("home")))
        // Letters typed on after it are still worked out from their keys: `hole` + d·f·b, `as` + o·k·p.
        assertEquals("ask", space(chosen("as") + type("k")))
        assertEquals("holed", space(chosen("hole") + type("d")))
    }

    @Test
    fun aWordInNoDictionaryIsLeftAloneAndCanBeSavedOnceSpelledOut() {
        val all = type("hokol", picked = setOf(0, 1, 2, 3, 4))
        assertFalse(tap.isKnownWord("hokol"))
        assertFalse(tap.needsBoundaryAutoCorrectCheck("hokol", presses = all))
        assertEquals("hokol", space(all))
        assertFalse(tap.isUndecidedWord("hokol", all, live(all).map { it.word }))
        // Saved, its keys alone write it.
        tap.updateUserLists(listOf("hokol"), emptyList())
        assertEquals("hokol", space(type("hokol")))
    }

    @Test
    fun aWordPickedOnlyWhereATapTypesAnotherLetterIsLeftAloneToo() {
        // A tap already types the h, o and l of `hokol`, so only its k is picked.
        val spelled = type("hokol", picked = setOf(2))
        assertEquals("hokol", spelled.text())
        assertEquals("hokol", space(spelled))
        assertFalse(tap.isUndecidedWord("hokol", spelled, live(spelled).map { it.word }))
        // Nor is a word that would pass for a slip: Space changes only letters of the keys pressed.
        assertEquals("tesk", space(type("tesk", picked = setOf(3))))
        // `work` with its w picked still needs the r and k of its keys.
        val work = type("work", picked = setOf(0))
        assertEquals("woeo", work.text())
        assertTrue(tap.isUndecidedWord("woeo", work, live(work).map { it.word }))
        assertEquals("work", space(work))
        assertTrue("after undoing that correction", tap.isUndecidedWord("woeo", work, listOf("work")))
    }

    @Test
    fun onlyKeyLettersAreNeverAWordToSave() {
        for (word in listOf("you", "work", "hokol")) {
            val taps = type(word)
            assertTrue(word, tap.isUndecidedWord(taps.text(), taps, live(taps).map { it.word }))
            assertTrue("$word, after the caret moved", tap.isUndecidedWord(taps.text(), presses = emptyList()))
        }
        assertFalse("put there as a word", tap.isUndecidedWord("hokul", presses = emptyList()))
        assertFalse("s, t and n have keys of their own", tap.isUndecidedWord("tnts", type("tnts")))
        tap.updateLayoutGeometry(classic)
        assertFalse(tap.isUndecidedWord("hokol", type("hokol", classic)))
    }

    private fun tappedLetters(geometry: KeyGeometry): PersonalTypingModel.TappedLetters {
        val typed = ('a'..'z').mapTo(HashSet(), geometry::tapLetterOf)
        return PersonalTypingModel.TappedLetters(typed, typed.filterTo(HashSet(), geometry::isTapOnMergedKey))
    }

    /** The words learned from [word] sent in four messages with other words around it, typed on [board]. */
    private fun learnedFrom(word: String, board: KeyGeometry): Set<String> {
        val builder = PersonalTypingModel.Builder(tap::isVerifiedWord)
        listOf("see $word now", "the $word again", "my $word there", "that $word is it").forEachIndexed { i, text ->
            builder.addSessionText(text, sessionId = i + 1L, messageId = "m$i", board = tappedLetters(board))
        }
        return builder.build().learnedWords
    }

    @Test
    fun onlyKeyLettersAreNeverLearned() {
        for (raw in listOf("hoh", "eoeo", "tdot")) assertEquals(raw, emptySet<String>(), learnedFrom(raw, astra))
        assertEquals("k is typed by no tap", setOf("hokol"), learnedFrom("hokol", astra))
        assertEquals("s, t and n have keys of their own", setOf("tnts"), learnedFrom("tnts", astra))
        assertEquals("one letter on every key", setOf("eoeo"), learnedFrom("eoeo", classic))
    }

    @Test
    fun aMessageContinuedOnAnotherBoardStillTeachesNoKeyLetters() {
        val builder = PersonalTypingModel.Builder(tap::isVerifiedWord)
        listOf("see eoeo", "the eoeo", "my eoeo", "that eoeo").forEachIndexed { i, text ->
            builder.addSessionText(text, sessionId = 2L * i + 1, messageId = "m$i", board = tappedLetters(astra))
            builder.addSessionText("$text again", sessionId = 2L * i + 2, messageId = "m$i", board = tappedLetters(classic))
        }
        assertEquals(emptySet<String>(), builder.build().learnedWords)
    }

    @Test
    fun wordsOfTheDictionaryStillCountWhenTheirKeysCarrySeveralLetters() {
        val builder = PersonalTypingModel.Builder(tap::isVerifiedWord)
        repeat(3) { builder.addSessionText("the hello eoeo", sessionId = it + 1L, board = tappedLetters(astra)) }
        assertEquals("six uses of the two words", 6, builder.build().totalTokens)
    }

    @Test
    fun recordedTextIsReadLikeTheWordBeingTyped() {
        val words = TestLexiconAssets.en30kText.lineSequence().map { it.substringBefore('\t').substringBefore(' ').lowercase() }
            .filter { word -> word.length >= 2 && word.all { it in 'a'..'z' } }.toList()
        assertTrue(words.size > 20_000)
        for (design in PrefsStore.QwertyDesign.entries) {
            val geometry = KeyboardLayout.computeKeyGeometry(design)
            val tapped = tappedLetters(geometry)
            for (word in words) {
                for (text in listOf(word, word.map(geometry::tapLetterOf).joinToString(""))) {
                    assertEquals("$text on ${design.id}", TypedLetters.of(text, emptyList(), geometry).hasOpen, tapped.mayBeOnlyKeys(text))
                }
            }
        }
    }

    @Test
    fun everyDecodeInTheServiceGetsThePresses() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val text = File(src, "com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        val calls = Regex("""suggester\.(suggest|suggestForBoundary|needsBoundaryAutoCorrectCheck)\(""").findAll(text).toList()
        assertEquals(8, calls.size)
        for (call in calls) {
            var depth = 0
            val end = (call.range.last until text.length).first { i ->
                if (text[i] == '(') depth++ else if (text[i] == ')') depth--
                depth == 0
            }
            assertTrue(call.value, "presses = " in text.substring(call.range.first, end))
        }
    }

    @Test
    fun aMisspellingIsCorrectedWhenTappedAndLeftAloneWhenItsLettersArePicked() {
        val spelled = type("teh", picked = setOf(1, 2))
        assertEquals("teh", space(spelled))
        assertFalse("picked letters keep their places", live(spelled).any { it.word == "the" })
        // The same letters tapped on keys of their own are a slip like any other.
        tap.updateLayoutGeometry(classic)
        assertEquals("the", space(type("teh", classic)))
    }
}
