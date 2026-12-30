package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.InMemoryPersonalKnowledge
import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.knowledge.PersonalShorthandRule
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.TypingShadow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the keyboard keeps while typing forward matches what a field read of the same text finds. */
class TypingShadowTest {
    private val noForms = PersonalFormIndex.EMPTY

    /** Types [text] one character at a time into a shadow that read [synced] from the field. */
    private fun typed(synced: String, text: String, check: (field: String, shadow: TypingShadow) -> Unit) {
        val shadow = TypingShadow()
        shadow.syncFrom(synced)
        var field = synced
        check(field, shadow)
        for (ch in text) {
            shadow.type(ch.toString())
            field += ch
            check(field, shadow)
        }
    }

    private fun binding(word: String, beforeSuffix: String?, caret: Int) = TextEditPlanner.ActiveSuggestionBinding(
        sourceWord = word,
        charsBeforeCursor = word.length,
        charsAfterCursor = 0,
        caret = caret,
        expectedBeforeSuffix = beforeSuffix,
        generation = 1L,
        offeredWords = listOf("hello"),
    )

    /** Whether a tap on "hello" offered for the shadow's word is taken when the field has [field]. */
    private fun tapIsTaken(shadow: TypingShadow, field: String): Boolean {
        val live = TapWordSuggester.extractActiveWord(field, "")!!
        val word = shadow.activeWord()!!
        return binding(word, shadow.bindingBeforeSuffix(noForms), field.length).verifyForAcceptance(
            clickedGeneration = 1L,
            currentGeneration = 1L,
            liveWord = live.word,
            liveCharsBeforeCursor = live.charsBeforeCursor,
            liveCharsAfterCursor = live.charsAfterCursor,
            liveBeforePrefix = field.dropLast(live.word.length),
            liveCaret = field.length,
            liveHasSelection = false,
            candidateWord = "hello",
        )
    }

    @Test
    fun aLetterTypedAfterDigitsIsNoWord() {
        // On 39c99fb "1999s " auto-corrected `s` to `a`, because the shadow called `s` a word.
        for (decade in listOf("1999", "1990", "²", "Ⅷ")) {
            typed("Born in the ", "${decade}s") { _, shadow -> assertNull(shadow.activeWord()) }
        }
        typed("the ", "x_s") { field, shadow -> assertEquals(if (field.endsWith(" x")) "x" else null, shadow.activeWord()) }
        typed("", "mp3s") { field, shadow ->
            assertEquals(if (field == "m" || field == "mp") field else null, shadow.activeWord())
        }
    }

    @Test
    fun aRunReadAfterDigitsStaysNoWordAsMoreLettersFollow() {
        // A field read leaves the caret after "1990s"; the next taps make "1990sth", still no word.
        typed("Back in the 1990s", "th") { _, shadow -> assertNull(shadow.activeWord()) }
    }

    /** The letters behind an accent were changed as if they were a word: `mañana` became `mañAnd`. */
    @Test
    fun aPieceOfAWordWithAnAccentIsNoWord() {
        for (word in listOf("mañana", "cafés", "naïve", "straße", "Åland")) {
            typed("See ", word) { field, shadow ->
                val live = TapWordSuggester.extractActiveWord(field, "")?.word
                assertEquals("after <$field>", live, shadow.activeWord())
                assertTrue("after <$field>: $live", live == null || field.substringAfter(' ').all { it in 'a'..'z' })
            }
            assertNull("the caret before the accent", TapWordSuggester.extractActiveWord(word.takeWhile { it in 'a'..'z' }, word.dropWhile { it in 'a'..'z' }))
        }
        // Scripts that are written without spaces end a word.
        for (before in listOf("我用", "これは")) assertEquals("hello", TapWordSuggester.extractActiveWord(before + "hello", "")?.word)
        assertTrue(listOf('a', '’', 'ñ', '7', '_').all(TapWordSuggester::continuesWord))
        assertTrue(listOf(' ', '.', '-', '用').none(TapWordSuggester::continuesWord))
    }

    @Test
    fun theShadowAgreesWithAFieldReadAfterEveryCharacter() {
        val texts = listOf(
            "In 1999s and 1990s, the 3rd x_y was mp3 rock'n'roll 'em",
            "abcdefghijklmnopqrstuvwx abcdefghijklmnopqrstuvwxy z",
            "'' ' 'a a' 9a a9 _a a_ __ a.b a-b",
            "Hello  there,\tWorld! It is well-known that (Quite) a lot / of words follow",
        )
        for (text in texts) {
            for (cut in text.indices) {
                typed(text.substring(0, cut), text.substring(cut)) { field, shadow ->
                    val live = TapWordSuggester.extractActiveWord(field, "")
                    assertEquals("word after \"$field\"", live?.word, shadow.activeWord())
                    val captured = live?.let { TextEditPlanner.ActiveSuggestionBinding.captureBeforeSuffix(field, it.charsBeforeCursor) }
                    assertEquals("text before the word after \"$field\"", captured, shadow.bindingBeforeSuffix(noForms))
                }
            }
        }
    }

    @Test
    fun aTapIsTakenAfterACapitalizedWordATabOrAHyphen() {
        // The binding used to expect the lowercased previous word and one space ("hello ").
        for ((read, typedAfter) in listOf("Hello he" to "l", "Hello\the" to "l", "Hello  he" to "l", "well-he" to "l")) {
            val shadow = TypingShadow()
            shadow.syncFrom(read)
            shadow.type(typedAfter)
            assertTrue("after \"$read$typedAfter\"", tapIsTaken(shadow, read + typedAfter))
        }
    }

    @Test
    fun backspacingAnOverlongRunIntoAWordOffersSuggestionsThatCanBeTaken() {
        for (lead in listOf("", "say ")) {
            // 25 letters are no word; one Backspace makes them a 24-letter word without a field read.
            val field = lead + "helo" + "x".repeat(21)
            val shadow = TypingShadow()
            shadow.syncFrom(field)
            assertNull(shadow.activeWord())
            shadow.deleteLast()
            val liveBefore = field.dropLast(1)
            val live = TapWordSuggester.extractActiveWord(liveBefore, "")!!
            assertEquals(live.word, shadow.activeWord())
            assertTrue("lead \"$lead\"", tapIsTaken(shadow, liveBefore))
        }
    }

    @Test
    fun backspacingPastTheKeptTextAsksForAFieldRead() {
        // Typing pushes `say ` out of the kept text; Backspace then trims the run back toward it.
        val shadow = TypingShadow()
        shadow.syncFrom("say ")
        var field = "say "
        for (ch in "helo" + "x".repeat(60)) {
            shadow.type(ch.toString())
            field += ch
            assertTrue(shadow.isSettled(noForms))
        }
        while (shadow.isSettled(noForms)) {
            shadow.deleteLast()
            field = field.dropLast(1)
        }
        // Unsettled once the run is short enough to be a word (24 letters) and the text before it is gone.
        assertEquals("say helo" + "x".repeat(20), field)
        shadow.syncFrom(field.takeLast(TypingShadow.TAIL_CHARS))
        assertTrue(shadow.isSettled(noForms))
        assertTrue(tapIsTaken(shadow, field))
    }

    @Test
    fun theKeptTextHoldsALongestWordAndTheTextBeforeIt() {
        assertTrue(
            TypingShadow.TAIL_CHARS >
                TapWordSuggester.MAX_ACTIVE_WORD_CHARS + TextEditPlanner.ActiveSuggestionBinding.BEFORE_SUFFIX_MAX_CHARS,
        )
    }

    private val forms = listOf("w/o", "to'", "/sig", "w/o/x/w/o/x/w/o/x/w/o")

    private fun formIndex(): PersonalFormIndex {
        val knowledge = InMemoryPersonalKnowledge()
        for (form in forms.filter { !it.startsWith("/") }) knowledge.addCustomWord(form)
        assertTrue(
            knowledge.upsertShorthand(
                PersonalShorthandRule(
                    id = "sh_sig",
                    trigger = "/sig",
                    expansion = "Best regards",
                    activation = PersonalShorthandRule.ACTIVATION_AUTO,
                    profiles = PersonalShorthandRule.ALL_PROFILES,
                ),
            ).valid,
        )
        return knowledge.snapshot().formIndex.also { idx ->
            assertEquals(forms.toSet(), idx.punctuatedProtectedForms().toSet())
        }
    }

    @Test
    fun aPunctuatedPersonalFormIsOneWordAtTheCaretAsInAFieldRead() {
        val idx = formIndex()
        typed("", "see you /sig") { field, shadow ->
            assertEquals("word after \"$field\"", TapWordSuggester.extractActiveWord(field, "", idx)?.word, shadow.activeWord(idx))
        }
        val shadow = TypingShadow()
        shadow.syncFrom("see you /sig")
        assertEquals("/sig", shadow.activeWord(idx))
        assertEquals("sig", shadow.activeWord())
        assertEquals("see you ", shadow.textBeforeActiveWord(idx))
        assertTrue(TypingShadow.matchesLiveText("/sig", "you /sig", "", idx))
        assertFalse(TypingShadow.matchesLiveText("/sig", "you /sig", "", noForms))
        assertFalse("a form joined to a letter is not that form", TypingShadow.matchesLiveText("/sig", "x/sig", "", idx))
        shadow.replaceWord("/sig", "Best regards ", idx)
        assertEquals("see you Best regards ", shadow.textBeforeActiveWord(idx))
    }

    /** More of the text may be known one time than the other; an app may turn its letters into capitals. */
    @Test
    fun aPlaceIsKnownByTheTextBeforeIt() {
        fun part(end: String) = TypingShadow.Snapshot(end, isAll = false)
        fun all(end: String) = TypingShadow.Snapshot(end, isAll = true)
        for ((one, other) in listOf(all("one two ") to all("One two "), all("one two ") to part("two "), part("one two ") to part("two "))) {
            assertTrue("$one, $other", one.isSamePlace(other) && other.isSamePlace(one))
        }
        for ((one, other) in listOf(all("one two ") to all("two "), part("one two ") to all("two "), part("one ") to part("two "), all("") to all("one "))) {
            assertFalse("$one, $other", one.isSamePlace(other) || other.isSamePlace(one))
        }
        val shadow = TypingShadow()
        shadow.syncFrom("one two ")
        assertEquals(all("one two "), shadow.snapshot)
        assertTrue(shadow.endsText("ONE TWO ") && !shadow.endsText("one two"))
        shadow.syncFrom("x".repeat(TypingShadow.TAIL_CHARS))
        assertEquals("there may be more in front of it", part("x".repeat(TypingShadow.TAIL_CHARS)), shadow.snapshot)
        assertTrue(shadow.snapshot.isIn("y" + "x".repeat(TypingShadow.TAIL_CHARS)))
        assertFalse(all("one ").isIn("the one "))
    }

    @Test
    fun aLongWordReplacedByAShortOneCanLeaveTheShadowUnsettled() {
        val trigger = "/" + "a".repeat(59)
        val knowledge = InMemoryPersonalKnowledge()
        assertTrue(
            knowledge.upsertShorthand(
                PersonalShorthandRule(
                    id = "sh_long",
                    trigger = trigger,
                    expansion = "ok",
                    activation = PersonalShorthandRule.ACTIVATION_AUTO,
                    profiles = PersonalShorthandRule.ALL_PROFILES,
                ),
            ).valid,
        )
        val idx = knowledge.snapshot().formIndex
        val shadow = TypingShadow()
        shadow.syncFrom("x".repeat(100) + " " + trigger)
        assertEquals(trigger, shadow.activeWord(idx))
        shadow.replaceWord(trigger, "ok ", idx)
        assertFalse("the keyboard must read the field before the next word", shadow.isSettled(idx))
        // The service reads the field again after such a replacement.
        val after = ServiceSource.function("handleBoundaryCommit").substringAfter("localShadow.replaceWord(").substringBefore("} else {")
        assertTrue("if (!localShadow.isSettled(rules.forms)) invalidateLocalTypingState()" in after)
    }

    @Test
    fun aShadowWithPunctuatedFormsAgreesWithTheFieldWheneverItIsSettled() {
        val idx = formIndex()
        val rnd = java.util.Random(20261223L)
        val alphabet = "aostwx/'  \n.-"
        var compared = 0
        var reads = 0
        var formWords = 0
        repeat(300) {
            var field = buildString { repeat(rnd.nextInt(150)) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
            val shadow = TypingShadow()
            shadow.syncFrom(field.takeLast(TypingShadow.TAIL_CHARS))
            fun agree() {
                if (!shadow.isSettled(idx)) {
                    reads++
                    shadow.syncFrom(field.takeLast(TypingShadow.TAIL_CHARS))
                }
                val live = TapWordSuggester.extractActiveWord(field, "", idx)
                assertEquals("word after \"$field\"", live?.word, shadow.activeWord(idx))
                if (live != null) {
                    assertTrue(field.dropLast(live.charsBeforeCursor).endsWith(shadow.textBeforeActiveWord(idx)))
                    if (live.word in forms) formWords++
                }
                compared++
            }
            repeat(100) {
                val op = rnd.nextInt(10)
                when {
                    op < 3 -> alphabet[rnd.nextInt(alphabet.length)].toString().let { shadow.type(it); field += it }
                    op < 5 -> (" " + forms[rnd.nextInt(forms.size)]).let { shadow.type(it); field += it }
                    op < 6 -> "x".repeat(10 + rnd.nextInt(60)).let { shadow.type(it); field += it }
                    op < 9 -> repeat(1 + rnd.nextInt(50)) {
                        if (shadow.hasRun) {
                            shadow.deleteLast()
                            field = field.dropLast(1)
                            agree()
                        }
                    }
                    else -> shadow.activeWord(idx)?.let { word ->
                        shadow.replaceWord(word, "Word ", idx)
                        field = field.dropLast(word.length) + "Word "
                    }
                }
                agree()
            }
        }
        assertTrue("reads $reads", reads > 100)
        assertTrue("forms $formWords", formWords > 1_000)
        assertTrue("compared $compared", compared > 30_000)
    }

    @Test
    fun aShadowEditedAtRandomAgreesWithTheFieldWheneverItIsSettled() {
        val rnd = java.util.Random(20261222L)
        val alphabet = "abcdehlorswxHELOW'  \t\n_09.,-"
        var compared = 0
        var reads = 0
        repeat(300) {
            var field = buildString { repeat(rnd.nextInt(150)) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
            val shadow = TypingShadow()
            shadow.syncFrom(field.takeLast(TypingShadow.TAIL_CHARS))
            fun agree() {
                // The keyboard reads the field again whenever the shadow is not settled.
                if (!shadow.isSettled(noForms)) {
                    reads++
                    shadow.syncFrom(field.takeLast(TypingShadow.TAIL_CHARS))
                }
                val live = TapWordSuggester.extractActiveWord(field, "")
                assertEquals("word after \"$field\"", live?.word, shadow.activeWord())
                val captured = live?.let { TextEditPlanner.ActiveSuggestionBinding.captureBeforeSuffix(field, it.charsBeforeCursor) }
                assertEquals("text before the word after \"$field\"", captured, shadow.bindingBeforeSuffix(noForms))
                compared++
            }
            repeat(100) {
                val op = rnd.nextInt(10)
                when {
                    op < 4 -> alphabet[rnd.nextInt(alphabet.length)].toString().let { shadow.type(it); field += it }
                    op < 6 -> "x".repeat(10 + rnd.nextInt(60)).let { shadow.type(it); field += it }
                    op < 9 -> repeat(1 + rnd.nextInt(50)) {
                        if (shadow.hasRun) {
                            shadow.deleteLast()
                            field = field.dropLast(1)
                            agree()
                        }
                    }
                    else -> shadow.activeWord()?.let { word ->
                        shadow.replaceWord(word, "Word ", noForms)
                        field = field.dropLast(word.length) + "Word "
                    }
                }
                agree()
            }
        }
        assertTrue("reads $reads", reads > 100)
        assertTrue("compared $compared", compared > 30_000)
    }

    @Test
    fun anAutoCorrectionReplacesTheWordBeforeTheCaret() {
        val shadow = TypingShadow()
        shadow.syncFrom("I sed")
        shadow.replaceWord("sed", "said ", noForms)
        assertEquals(' ', shadow.lastChar)
        assertFalse(shadow.hasRun)
        shadow.type("x")
        assertEquals("x", shadow.activeWord())
        assertEquals("I said ", shadow.bindingBeforeSuffix(noForms))
    }

    @Test
    fun theRunKeepsItsLettersWhenItIsNoWord() {
        val shadow = TypingShadow()
        shadow.syncFrom("in 1990s")
        assertEquals("s", shadow.run)
        assertTrue(shadow.hasRun)
        shadow.deleteLast()
        assertFalse(shadow.hasRun)
        assertNull(shadow.activeWord())
        assertEquals('0', shadow.lastChar)
    }

    @Test
    fun aShadowWordMatchesTheFieldOnlyWhenTheFieldHasThatWordAtTheCaret() {
        fun matches(word: String, before: String, after: String) = TypingShadow.matchesLiveText(word, before, after, noForms)
        assertTrue(matches("the", " the", ""))
        assertTrue(matches("the", "the", " "))
        // A digit or `_` on either side joins the letters to a token.
        assertFalse(matches("s", "99s", ""))
        assertFalse(matches("the", "_the", ""))
        assertFalse(matches("the", " the", "1"))
        // The field's word is longer than the shadow's, or goes on after the caret.
        assertFalse(matches("he", " the", ""))
        assertFalse(matches("the", " the", "y"))
    }

    /** The letters typed were put back by a tap: the Space or mark that ended them still stands before the caret. */
    @Test
    fun aWordThatIsEndedIsFoundInFrontOfItsEnd() {
        fun matches(before: String, after: String, end: String) = TypingShadow.matchesLiveText("teh", before, after, noForms, end)
        assertTrue(matches("see teh ", "", " "))
        assertTrue("another word follows", matches("see teh ", "next", " "))
        assertTrue(matches("see teh.", "", "."))
        assertFalse("the Space is gone", matches("see teh", "", " "))
        assertFalse("typing went on", matches("see teh a ", "", " "))
        assertFalse("another word stands there", matches("see the ", "", " "))
    }
}
