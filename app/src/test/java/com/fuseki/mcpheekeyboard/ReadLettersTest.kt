package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeSnapshot
import com.fuseki.mcpheekeyboard.knowledge.PersonalShorthandRule
import com.fuseki.mcpheekeyboard.knowledge.PreferredFormRule
import com.fuseki.mcpheekeyboard.suggest.Evidence
import com.fuseki.mcpheekeyboard.suggest.KeptWords
import com.fuseki.mcpheekeyboard.suggest.MeantWordRule
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordQuestion
import com.fuseki.mcpheekeyboard.suggest.WordReading
import com.fuseki.mcpheekeyboard.suggest.joinsLetter
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.hypot

/**
 * The letters on the screen while a word is typed, read with the app's own words, and what Space makes of a word that
 * stands there otherwise than the keys were touched. [LiveReadingTest] has the rule itself.
 */
class ReadLettersTest {
    private val classic = SwipeGeometry.DEFAULT_GEOMETRY
    private val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

    private fun engine(rule: MeantWordRule = TestLexiconAssets.meantWordRule) = TapWordSuggester.fromAssets(
        TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, rule, TestLexiconAssets.commonNamesText,
        TestLexiconAssets.webListText, TestLexiconAssets.oneLetterWordsText,
    )

    private val tap by lazy { engine() }

    /** The [word] typed in the middle of its keys, but for the letters at [beside], where the finger goes most of the way to another key. */
    private fun type(word: String, beside: Map<Int, Char> = emptyMap(), way: Float = 0.6f): List<TapStreamBuffer.Entry> = word.mapIndexed { i, ch ->
        val meant = ch.lowercaseChar()
        if (meant !in 'a'..'z') return@mapIndexed TapStreamBuffer.Entry(ch, SwipePoint(9f, 2.5f), isSpace = false)
        val to = beside[i] ?: meant
        val at = SwipePoint(classic.keyX(meant - 'a') + way * (classic.keyX(to - 'a') - classic.keyX(meant - 'a')), classic.keyY(meant - 'a') + way * (classic.keyY(to - 'a') - classic.keyY(meant - 'a')))
        TapStreamBuffer.Entry(if (ch.isUpperCase()) to.uppercaseChar() else to, at, isSpace = false)
    }

    private fun neighbours(letter: Char): List<Char> =
        ('a'..'z').filter { it != letter && hypot(classic.keyX(it - 'a') - classic.keyX(letter - 'a'), classic.keyY(it - 'a') - classic.keyY(letter - 'a')) < 1.2f }

    private fun List<TapStreamBuffer.Entry>.touched() = String(CharArray(size) { this[it].key })

    private fun question(
        onScreen: String,
        presses: List<TapStreamBuffer.Entry>,
        before: String = "",
        kept: KeptWords = KeptWords(),
        profile: String = "standard",
        forms: PersonalFormIndex = PersonalFormIndex.EMPTY,
    ) = WordQuestion(
        onScreen, PersonalTypingModel.contextOf(before), joinsLetter(before), onScreen.mapIndexed { i, ch -> presses[i].copy(ch = ch) }, mayChange = true,
        lettersFollow = true, kept = onScreen in kept, automaticCapitals = false, expandsShorthands = true, profile = profile, forms = forms,
    )

    /** What stands on the screen after each of the [presses]. */
    private fun TapWordSuggester.strings(
        presses: List<TapStreamBuffer.Entry>,
        before: String = "",
        kept: KeptWords = KeptWords(),
        forms: PersonalFormIndex = PersonalFormIndex.EMPTY,
    ): List<String> = presses.fold(emptyList()) { shown, press ->
        shown + checkNotNull(read(question(shown.lastOrNull().orEmpty() + press.key, presses, before, kept, forms = forms), kept))
    }

    // --- the letters on the screen ---

    @Test
    fun theLettersFollowTheWholeWord() {
        assertEquals(listOf("p", "ov", "ove", "over"), tap.strings(type("over", mapOf(0 to 'p'))))
        assertEquals("with its capital", listOf("P", "Ov", "Ove", "Over"), tap.strings(type("Over", mapOf(0 to 'p'))))
        assertEquals("which belongs to its place in the word", "Pver", question("Over", type("over", mapOf(0 to 'p'))).touched)
        // A word that no list says how frequent it is.
        assertEquals("porpoise", tap.strings(type("porpoise", mapOf(3 to 'o', 7 to 'r'))).last())
        // At the end of the word a press may be anywhere; before it, far from its key, it takes a clearer word than one between two keys.
        assertEquals(listOf("h", "hd", "hdu", "hdus", "house"), tap.strings(type("hduse")))
    }

    @Test
    fun aWordInNoListStaysAsItIsTyped() {
        for (word in listOf("zorbax", "glimmerbox", "quorlex")) assertEquals(word.indices.map { word.take(it + 1) }, tap.strings(type(word)))
    }

    @Test
    fun theWordBeforeSaysWhatIsMeant() {
        val word = type("in", mapOf(0 to 'o'), way = 0.5f)
        for ((before, shown) in listOf("interested " to "in", "depends " to "on")) assertEquals(before, shown, tap.strings(word, before).last())
    }

    /** Used, saved, or the name of a contact; what is new counts from the next letter on. */
    @Test
    fun theUsersOwnWordsAreRead() {
        val word = type("quorlex", mapOf(4 to 'k'), way = 0.75f)
        fun knowing(change: TapWordSuggester.() -> Unit) = engine().apply {
            assertEquals("quorkex", strings(word).last())
            change()
        }
        val used = knowing { updatePersonalModel(PersonalTypingModel.Builder(::isVerifiedWord).apply { addOrdinaryText(); addThreeUses("quorlex") }.build()) }
        for (local in listOf(used, knowing { updateUserLists(listOf("Quorlex"), emptyList()) }, knowing { updateUserLists(emptyList(), emptyList(), listOf("Quorlex")) })) {
            assertEquals("quorlex", local.strings(word).last())
        }
        used.updatePersonalModel(PersonalTypingModel.EMPTY)
        assertEquals("what is taken away counts no longer", "quorkex", used.strings(word).last())
    }

    /** Until the texts are read again the model still counts it, as a word that was saved then or one that was learned. */
    @Test
    fun aWordThatTheUserRemovedIsReadNoLonger() {
        val word = type("quorlex", mapOf(4 to 'k'), way = 0.75f)
        fun TapWordSuggester.model() = PersonalTypingModel.Builder(::isVerifiedWord).apply { addOrdinaryText(); addThreeUses("quorlex") }.build()
        val saved = engine().apply { updateUserLists(listOf("quorlex"), emptyList()); updatePersonalModel(model()) }
        assertEquals("quorlex", saved.strings(word).last())
        saved.updateUserLists(emptyList(), emptyList())
        assertEquals("quorkex", saved.strings(word).last())
        val learned = engine().apply { updatePersonalModel(model()) }
        assertEquals("quorlex", learned.strings(word).last())
        learned.updatePersonalModel(learned.model().without(setOf("quorlex")))
        assertEquals("quorkex", learned.strings(word).last())
    }

    /** It is one word, whichever list has it. */
    @Test
    fun aSavedWordThatTheDictionaryHasIsNoLikelierForIt() {
        for (word in listOf("porpoise", "over", "sarah")) {
            // How far the first press may be from its key until another letter stands there.
            fun farthest(tap: TapWordSuggester) = (0..300).first { tap.strings(type(word, mapOf(0 to 'g'), way = it / 100f)).last() != word }
            val saved = engine().apply { updateUserLists(listOf(word), emptyList()) }
            assertEquals(word, farthest(tap), farthest(saved))
        }
    }

    /** There the letters are worked out from the word in any case, and one that is far from its key counts for less. */
    @Test
    fun aSlipHidesNoCommonWordOnKeysWithSeveralLetters() {
        tap.updateLayoutGeometry(astra)
        for (word in listOf("number", "another")) for (slip in 2 until word.length) {
            val farthest = ('a'..'z').maxBy { hypot(astra.keyX(it - 'a') - astra.keyX(word[slip] - 'a'), astra.keyY(it - 'a') - astra.keyY(word[slip] - 'a')) }
            assertEquals("$word, letter ${slip + 1}", word, tap.strings(typedOn(astra, word.replaceRange(slip, slip + 1, "$farthest"))).last())
        }
    }

    @Test
    fun aKeyWithSeveralLettersShowsTheOneThatIsMeant() {
        tap.updateLayoutGeometry(astra)
        var others = 0
        for (word in listOf("work", "house", "people", "something", "because", "porpoise")) {
            val presses = typedOn(astra, word)
            val shown = tap.strings(presses)
            assertEquals(word, shown.last())
            for (string in shown) assertEquals("letters of the same keys", string.map(astra::tapLetterOf), presses.touched().take(string.length).toList())
            if (presses.touched() != word) others++
        }
        assertTrue("$others", others >= 5)
        assertEquals("the capitals stay in their places", "wOrK", tap.strings(typedOn(astra, "wOrK")).last())
    }

    /**
     * What looks finished has to be right first of all, so a word that is complete counts for more than the beginning of
     * another. With as much as one that goes on, more common words are missing at their last letter than there may be here.
     */
    @Test
    fun fewCommonWordsAreMissingAtTheirLastLetter() {
        val words = LexiconConstants.parseWordList(TestLexiconAssets.en30kText).filter { it.length >= 2 && tap.isKnownWord(it) && !TestLexiconAssets.dict2026Hunspell.isNoSuggestLower(it) }.take(1_000)
        val rng = java.util.Random(7)
        /** With half as much scatter again as the rule expects. */
        fun careless(word: String) = word.map { ch ->
            val (x, y) = TestLexiconAssets.meantWordRule.spread.let { 1.5 * it.x * classic.rowWidth to 1.5 * it.y * SwipeGeometry.ROW_ASPECT }
            val at = SwipePoint((classic.keyX(ch - 'a') + x * rng.nextGaussian()).toFloat(), (classic.keyY(ch - 'a') + y * rng.nextGaussian()).toFloat())
            TapStreamBuffer.Entry(('a'..'z').minBy { hypot(classic.keyX(it - 'a') - at.x, classic.keyY(it - 'a') - at.y) }, at, isSpace = false)
        }
        val arc = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_15_ARC)
        fun check(most: Int, board: KeyGeometry, typed: (String) -> List<TapStreamBuffer.Entry>) {
            tap.updateLayoutGeometry(board)
            val missing = words.filter { tap.strings(typed(it)).last() != it }
            assertTrue("${missing.size}: $missing", missing.size <= most)
        }
        check(0, classic) { typedOn(classic, it) }
        check(87, classic, ::careless)
        check(52, astra) { typedOn(astra, it) }
        check(35, arc) { typedOn(arc, it) }
    }

    @Test
    fun aPickedLetterStays() {
        for (at in 0..3) {
            val presses = type("over", mapOf(at to 'q')).mapIndexed { i, press -> if (i == at) press.copy(chosen = true) else press }
            assertEquals('q', tap.strings(presses).last()[at])
        }
        tap.updateLayoutGeometry(astra)
        for (word in listOf("hear", "year")) {
            for (at in listOf(0, 3)) assertEquals("$word, letter $at", word[at], tap.strings(typedOn(astra, word, picked = setOf(at))).last()[at])
        }
    }

    @Test
    fun aMarkInTheWordStaysWhereItIsTyped() {
        // The letter behind an apostrophe, nearer to the r, is read with those before it.
        for (mark in listOf('\'', '\u2019')) {
            assertEquals(listOf("D", "Do", "Don", "Don$mark", "Don${mark}t"), tap.strings(type("Don${mark}t", mapOf(4 to 'r'), way = 0.55f)))
        }
        assertEquals("'", tap.strings(type("'")).single())
        assertEquals("only a saved form has another mark", listOf("p", "ov", "ov/", "ov/e", "ov/et"), tap.strings(type("ov/er", mapOf(0 to 'p', 4 to 't'))))
    }

    @Test
    fun nothingIsReadBehindLettersThatWereNotTypedHere() {
        val presses = type("over", mapOf(0 to 'p', 3 to 't'))
        val unknown = presses.mapIndexed { i, press -> if (i == 1) press.copy(point = null) else press }
        assertNull(tap.read(question("pvet", unknown), KeptWords()))
        assertEquals("over", tap.read(question("ovet", presses), KeptWords()))
        assertNull("nor where no press is known", tap.read(question("pvet", presses).copy(presses = emptyList()), KeptWords()))
    }

    /** As it is touched the new one would only name its key there, so the letters before it count as they stand. */
    @Test
    fun behindSuchLettersTheNextOneIsReadOnKeysWithSeveralLetters() {
        tap.updateLayoutGeometry(astra)
        val word = typedOn(astra, "worker")
        for (forgotten in listOf(false, true)) {
            fun read(there: String, unknown: Int, last: Int): String? {
                val presses = word.take(last).mapIndexed { i, press -> if (i < unknown) press.copy(point = null, typed = forgotten) else press }
                return tap.read(question(there + presses.last().key, presses), KeptWords())
            }
            assertEquals("work", read("wor", unknown = 3, last = 4))
            assertEquals("workers"[4], read("work", unknown = 2, last = 5)?.last())
            assertEquals("no other letters are put in their place", "wod", read("wo", unknown = 2, last = 3)?.take(2) + "d")
            assertNull("nothing says what the last one is", read("wor", unknown = 4, last = 4))
        }
    }

    /** What stands before the new letter may not be known yet: then only that one is read. */
    @Test
    fun theLettersBeforeStayWhileTheyMayNotChange() {
        val presses = type("over", mapOf(0 to 'p', 3 to 't'))
        assertEquals("ov", tap.read(question("pv", presses), KeptWords()))
        assertEquals("pv", tap.read(question("pv", presses), KeptWords(), mayChangeEarlier = false))
        assertEquals("the new one is read behind them", "over", tap.read(question("ovet", presses), KeptWords(), mayChangeEarlier = false))
        val kept = KeptWords().apply { add("pvet") }
        assertEquals("a word that stays as touched", "pvet", tap.read(question("ovet", presses), kept))
        assertEquals("ovet", tap.read(question("ovet", presses), kept, mayChangeEarlier = false))
    }

    /** They were typed here, but the caret was elsewhere since, or the board is another one. */
    @Test
    fun nothingIsReadBehindLettersWhosePlaceIsForgotten() {
        val presses = type("over", mapOf(0 to 'p', 3 to 't'))
        for (at in 0..2) for (there in listOf("ovet", "pvet")) {
            fun left(change: (TapStreamBuffer.Entry) -> TapStreamBuffer.Entry) = presses.mapIndexed { i, press -> if (i == at) change(press) else press }
            val typed = question(there, left { it.copy(point = null, typed = true) })
            assertEquals(true, typed.presses[at].isKnown)
            assertNull(tap.read(typed, KeptWords()))
            // A letter that is certain needs no place.
            val picked = question("ovet", left { it.copy(ch = "over"[at], key = "over"[at], point = null, chosen = true) })
            assertEquals("over", tap.read(picked, KeptWords()))
        }
        val marked = type("don't", mapOf(4 to 'r'), way = 0.55f).map { if (it.ch == '\'') it.copy(point = null, typed = true) else it }
        assertEquals("a mark says itself what it is", "don't", tap.read(question("don'r", marked), KeptWords()))
    }

    /** The letter is that of the key, and what was read before the setting changed or the caret went into the word stays. */
    @Test
    fun whereNoWordMayChangeNoLetterDoes() {
        val presses = type("over", mapOf(0 to 'p', 3 to 't'))
        for (there in listOf("ovet", "pvet")) {
            assertEquals("over", tap.read(question(there, presses), KeptWords()))
            assertNull(tap.read(question(there, presses).copy(mayChange = false), KeptWords()))
        }
    }

    /** The caret can go to another word and come back, and letters can be deleted: what counts is what stands before it. */
    @Test
    fun theReadingGoesOnFromTheLettersThatStandThere() {
        val word = type("overly", mapOf(0 to 'p'))
        val shown = tap.strings(word)
        assertEquals("overly", shown.last())
        for (left in 1..5) for (before in listOf("", "the ")) {
            tap.strings(type("houses", mapOf(1 to 'p')), before)
            assertEquals(shown[left], tap.read(question(shown[left - 1] + word[left].key, word), KeptWords()))
        }
        // `overl` without its last three letters, and then other ones.
        val other = word.take(2) + type("oval").drop(2)
        assertEquals("oval", other.indices.drop(2).fold("ov") { before, i -> checkNotNull(tap.read(question(before + other[i].key, other), KeptWords())) })
    }

    @Test
    fun theKeysAreWhereTheUserPressesThem() {
        val press = type("p", mapOf(0 to 'o'), way = 0.4f)
        assertEquals("p", tap.strings(press).single())
        val aims = List(26) { Aim.PAINTED.copy(shiftX = if ('a' + it == 'o') 0.04 else 0.0) }
        tap.updateLayoutGeometry(classic, TouchCalibration.Profile(aims))
        assertEquals("o", tap.strings(press).single())
    }

    // --- what stays as touched ---

    /** Space leaves these as they are typed or writes them out, so the letters touched stand on the screen before it too. */
    @Test
    fun whatIsCertainStandsThereAsItWasTouched() {
        val word = type("over", mapOf(0 to 'p'))
        val shorthand = PersonalKnowledgeSnapshot(
            shorthands = listOf(PersonalShorthandRule(id = "s", trigger = "pver", expansion = "past the river", activation = PersonalShorthandRule.ACTIVATION_AUTO)),
        ).formIndex
        fun check(why: String, tap: TapWordSuggester, written: String = "pver", kept: KeptWords = KeptWords(), forms: PersonalFormIndex = PersonalFormIndex.EMPTY, before: String = "ov") {
            val shown = tap.strings(word, kept = kept, forms = forms)
            assertEquals(why, listOf("p", before, before + "e", "pver"), shown)
            assertEquals(why, written, tap.decide(question(shown.last(), word, kept = kept, forms = forms), emptySet()).written)
        }
        check("given back in this field, from its first letter on", tap, kept = KeptWords().apply { add("pver") }, before = "pv")
        check("saved", engine().apply { updateUserLists(listOf("pver"), emptyList()) })
        check("ignored", engine().apply { updateUserLists(emptyList(), listOf("pver")) })
        check("a spelling to prefer", tap, forms = PersonalKnowledgeSnapshot(preferredForms = listOf(PreferredFormRule("p", from = "zorbax", to = "pver"))).formIndex)
        check("a shorthand", tap, written = "past the river", forms = shorthand)
        assertEquals("where none is written out", "over", tap.read(question("over", word, forms = shorthand).copy(expandsShorthands = false), KeptWords()))
        assertEquals("capitals further in", listOf("p", "pV", "pVe", "pVer"), tap.strings(type("oVer", mapOf(0 to 'p'))))
        // Where letters only name keys, a saved word is one among those of the same keys.
        val merged = engine().apply { updateUserLists(listOf("eoeo"), emptyList()); updateLayoutGeometry(astra) }
        assertEquals("eoeo", typedOn(astra, "work").touched())
        assertEquals("work", merged.strings(typedOn(astra, "work")).last())
    }

    @Test
    fun anIgnoredWordOrOneNeverSuggestedStandsThereOnlyWhenItWasTouched() {
        val local = engine().apply { updateUserLists(emptyList(), listOf("over", "well")) }
        assertEquals(listOf("p", "ov", "ove", "pver"), local.strings(type("over", mapOf(0 to 'p'))))
        assertEquals("over", local.strings(type("over")).last())
        assertEquals("in a longer word it is only a beginning", "overly", local.strings(type("overly", mapOf(0 to 'p'))).last())
        assertEquals("and with a mark in it another word", listOf("we'll", "welk"), listOf("we'll" to 4, "well" to 3).map { (word, last) -> local.strings(type(word, mapOf(last to 'k'))).last() })
        // Words that touch another one because of one press beside its key: one that the dictionary accepts and never suggests.
        val listed = LexiconConstants.parseWordList(TestLexiconAssets.en30kText).toSet()
        val slips = Files.readAllLines(Path.of("src/main/assets/mcphee/vendor/typo/en_US_2026.dic"))
            .filter { '!' in it.substringAfter('/', "") }.map { it.substringBefore('/') }.filter { word -> word.length in 3..8 && word.all { it in 'a'..'z' } }
            .flatMap { word -> word.indices.flatMap { i -> neighbours(word[i]).map { word.replaceRange(i, i + 1, "$it") }.filter { it in listed }.map { it to type(it, mapOf(i to word[i])) } } }
        assertTrue("${slips.size}", slips.size > 5)
        for ((meant, presses) in slips) {
            assertEquals(presses.touched(), tap.strings(presses).last())
            assertNull("and Space leaves it", tap.decide(question(presses.touched(), presses), emptySet()).verdict)
            assertNotNull("but weighs what was read in its place", tap.decide(question(meant, presses), emptySet()).verdict)
        }
    }

    /** The user deleted another letter that was shown for the key and touched it again ([TapStreamBuffer.recordChar]). */
    @Test
    fun aKeyTouchedAgainShowsItsLetter() {
        val again = type("over", mapOf(0 to 'p')).mapIndexed { i, press -> if (i == 0) press.copy(again = true) else press }
        assertEquals(listOf("p", "pv", "pve", "pver"), tap.strings(again))
        val eager = engine(ruleWith(lead = -1_000f))
        assertEquals("at Space the letter keeps its place too", 'p', eager.space("pver", again).first())
        assertNotEquals("the others are read as ever", "pver", eager.space("pver", again))
    }

    // --- what Space makes of it ---

    private fun TapWordSuggester.space(onScreen: String, presses: List<TapStreamBuffer.Entry>, profile: String = "standard", kept: KeptWords = KeptWords()): String =
        decide(question(onScreen, presses, profile = profile, kept = kept), emptySet()).written

    /** However unlikely it is, it is weighed too, and the lead is one over it, not over the letters touched. */
    @Test
    fun whatStandsOnTheScreenStaysUnlessAnotherWordLeadsIt() {
        val rule = TestLexiconAssets.meantWordRule
        val word = type("over", mapOf(0 to 'p'))
        val written = listOf("over", "pver", "ocer", "lver", "oved", "qzxv").associateWith { onScreen ->
            val readings = ArrayList<WordReading>()
            val decision = tap.decide(question(onScreen, word), emptySet(), readings = readings)
            assertEquals("the letters touched come first", "pver", readings.first().word)
            assertEquals("each word once", readings.size, readings.map { it.word }.toSet().size)
            val numbers = readings.associate { reading -> reading.word to reading.evidence.zip(rule.weights(MeantWordRule.Keys.ONE_LETTER)) { evidence, weight -> evidence * weight }.sum() }
            val (other, most) = (numbers - onScreen).maxBy { it.value }
            val margin = most - rule.lead - numbers.getValue(onScreen)
            val verdict = checkNotNull(decision.verdict)
            assertEquals(listOf(onScreen, other), listOf(verdict.letters, verdict.other))
            assertEquals(onScreen, margin, checkNotNull(verdict.margin), 1e-3f)
            assertEquals(if (margin > 0) other else onScreen, decision.written)
            decision.written
        }
        assertEquals(setOf("over"), written.values.toSet())
        for (onScreen in written.keys) assertEquals(onScreen, engine(ruleWith(lead = 1_000f)).space(onScreen, word))
        assertNotEquals("over", engine(ruleWith(lead = -1_000f)).space("over", word))
    }

    /** Letters that are certain where they were typed as they are say nothing when the keyboard has read others in their place. */
    @Test
    fun whatWasReadWasTypedByNobody() {
        val word = type("over", mapOf(0 to 'p'))
        fun space(change: TapWordSuggester.() -> Unit = {}, forms: PersonalFormIndex = PersonalFormIndex.EMPTY, onScreen: String = "over", presses: List<TapStreamBuffer.Entry> = word) =
            engine(ruleWith(lead = 1_000f)).apply(change).decide(question(onScreen, presses, forms = forms), emptySet()).also { checkNotNull(it.verdict) }.written
        assertEquals("over", space({ updateUserLists(listOf("pver"), emptyList()) }))
        assertEquals("over", space({ updateUserLists(emptyList(), listOf("pver")) }))
        val shorthand = PersonalShorthandRule(id = "s", trigger = "pver", expansion = "past the river", activation = PersonalShorthandRule.ACTIVATION_AUTO)
        assertEquals("over", space(forms = PersonalKnowledgeSnapshot(shorthands = listOf(shorthand)).formIndex))
        assertEquals("o", space(onScreen = "o", presses = type("o", mapOf(0 to 'i'))))
    }

    @Test
    fun onlyTheLettersTouchedSpeakAsTyped() {
        val readings = ArrayList<WordReading>()
        tap.decide(question("quorkex", type("quorlex", mapOf(4 to 'j'))), emptySet(), readings = readings)
        val typed = readings.associate { it.word to it.evidence[Evidence.TYPED.ordinal] }
        assertEquals(1f, typed.getValue("quorjex"), 0f)
        assertEquals("read, and no word either", 0f, typed.getValue("quorkex"), 0f)
        assertEquals("the letters touched can come back", "over", tap.space("ocer", type("over")))
    }

    /** The web list says that people type a string, and nobody typed this one. */
    @Test
    fun theWebListDoesNotSpeakForLettersThatWereRead() {
        fun odds(presses: List<TapStreamBuffer.Entry>): Float {
            val readings = ArrayList<WordReading>()
            tap.decide(question("timeframe", presses), emptySet(), readings = readings)
            return readings.single { it.word == "timeframe" }[Evidence.ODDS]
        }
        val (typed, read) = odds(type("timeframe")) to odds(type("timeframe", mapOf(0 to 'r')))
        assertTrue("$typed $read", typed > read + 3)
    }

    /** What the keyboard has found gets the form in which it writes any word it finds, and what was touched stays as it is. */
    @Test
    fun aWordThatWasReadIsWrittenInItsForm() {
        val word = type("monday", mapOf(4 to 's'))
        assertEquals("monday", tap.strings(word).last())
        assertEquals("Monday", tap.space("monday", word))
        assertEquals("where capitals are left as they are typed", "monday", tap.space("monday", word, profile = "casual"))
        assertEquals("the letters touched come back as they are typed", "monday", tap.space("mondsy", type("monday")))
        val i = type("i", mapOf(0 to 'o'), way = 0.5f)
        assertEquals(listOf("I", "i"), listOf("standard", "casual").map { tap.space("i", i, profile = it) })
    }

    /** On some boards the first letters of the keys spell a word that is never suggested, though none was typed. */
    @Test
    fun keysThatSpellAWordNeverSuggestedAreStillOnlyKeys() {
        var found = 0
        for (design in PrefsStore.QwertyDesign.entries) {
            val board = KeyboardLayout.computeKeyGeometry(design)
            tap.updateLayoutGeometry(board)
            for (word in listOf("bigger", "moon", "moons", "suit", "suits")) {
                val presses = typedOn(board, word)
                val touched = presses.touched()
                if (!TestLexiconAssets.dict2026Hunspell.isNoSuggestLower(touched)) continue
                found++
                val row = tap.decide(question(touched, presses), emptySet()).row
                assertEquals("$design", listOf(word to true, null), listOf(row.first().let { it.word to it.autoCommit }, row.find { it.word == touched }))
                val picked = typedOn(board, touched, picked = touched.indices.toSet())
                assertEquals("$design, each letter picked", touched, tap.space(touched, picked))
            }
        }
        assertTrue("$found", found > 5)
    }

    // --- words with an apostrophe ---

    /** Typed in the middle of the keys. No list has them with their marks, but what stands in front of these is known. */
    @Test
    fun aKnownWordStaysWithAnApostropheAndInQuoteMarks() {
        for (word in listOf("technology's", "example's", "man's", "weather'll", "y'all's", "teachers'", "'house'", "'one'", "'watches'", "'house", "don't'", "man\u2019s")) {
            val presses = type(word)
            assertEquals(word.indices.map { word.take(it + 1) }, tap.strings(presses))
            assertEquals(word, tap.space(word, presses))
        }
    }

    @Test
    fun theLettersOnBothSidesOfAnApostropheAreRead() {
        for ((word, presses) in listOf(
            "example's" to type("example's", mapOf(2 to 's')), "example's" to type("example's", mapOf(8 to 'a'), way = 0.52f),
            "'example's" to type("'example's", mapOf(3 to 's')), "they're" to type("they're", mapOf(2 to 'r', 6 to 'w')),
        )) {
            assertNotEquals(word, presses.touched())
            assertEquals(word, tap.strings(presses).last())
            assertEquals("right as it stands there", word, tap.space(word, presses))
        }
        tap.updateLayoutGeometry(astra)
        for (word in listOf("work's", "house's", "people's", "something's", "'because'", "we're", "you're")) {
            val presses = typedOn(astra, word)
            assertNotEquals(word, presses.touched())
            assertEquals(word, tap.strings(presses).last())
            assertEquals(listOf(word, word), listOf(word, presses.touched()).map { tap.space(it, presses) })
        }
    }

    /** What stands in front of the mark, or between quote marks, is decided like any other word, and gets the form that it has alone. */
    @Test
    fun aWordWithAnApostropheIsWrittenLikeTheOneInFrontOfIt() {
        val local = engine().apply { updateUserLists(listOf("McPhee"), listOf("quorble")) }
        for ((typed, written) in listOf(
            "hosue's" to "house's", "'hosue'" to "'house'", "Hosue\u2019s" to "House\u2019s", "wnidows'" to "windows'", "'hosue's'" to "'house's'",
            "mcphee's" to "McPhee's", "sarah's" to "Sarah's", "quorble's" to "quorble's", "monday's" to local.space("monday", type("monday")) + "'s",
        )) {
            val presses = type(typed)
            assertEquals(written, local.space(typed, presses))
            val row = local.decide(question(typed, presses), emptySet()).row
            if (written != typed) assertEquals(listOf(written to true, typed to false), row.take(2).map { it.word to it.autoCommit })
        }
        val shorthand = PersonalShorthandRule(id = "s", trigger = "omw", expansion = "on my way", activation = PersonalShorthandRule.ACTIVATION_AUTO)
        val forms = PersonalKnowledgeSnapshot(shorthands = listOf(shorthand)).formIndex
        for (typed in listOf("omw's", "'omw'")) assertEquals(typed, tap.decide(question(typed, type(typed), forms = forms), emptySet()).written)
        assertEquals("ignored in front of it too", "quorble's", local.strings(type("quorble's")).last())
    }

    /** A word that is listed with an apostrophe is still found where the mark or a letter is out of its place. */
    @Test
    fun aListedWordTakesTheMarkThatWasMeantForIt() {
        for ((typed, written) in listOf("dont'" to "don't", "do'nt" to "don't", "dom't" to "don't", "'dont'" to "'don't'", "youre'" to "you're", "were'nt" to "weren't")) {
            assertEquals(written, tap.space(typed, type(typed)))
        }
        assertEquals("a name", "O'Brien", tap.space("o'brien", type("o'brien")))
    }

    /** Neither an ending nor a listed word: nothing speaks for other letters far from the finger. */
    @Test
    fun otherLettersBehindAnApostropheStay() {
        for (word in listOf("rock'n'roll", "l'amour", "gov't")) {
            assertEquals(word, tap.strings(type(word)).last())
            assertEquals(word, tap.space(word, type(word)))
        }
    }

    /** With a rule that writes another word whenever it may. */
    @Test
    fun whatIsCertainOnTheScreenStays() {
        val eager = engine(ruleWith(lead = -1_000f))
        val word = type("over", mapOf(0 to 'p'))
        assertNotEquals("over", eager.space("over", word))
        assertEquals("over", eager.space("over", word, kept = KeptWords().apply { add("over") }))
        assertNotEquals("kept is what stood there, not what was touched", "over", eager.space("over", word, kept = KeptWords().apply { add("pver") }))
        assertEquals("with the capitals it had", "monday", eager.space("monday", type("monday", mapOf(4 to 's')), kept = KeptWords().apply { add("monday") }))
        // A picked letter is certain in every word that is weighed.
        val picked = word.mapIndexed { i, press -> if (i == 1) press.copy(chosen = true) else press }
        assertEquals('v', eager.space("over", picked)[1])
        // A saved form with a mark in it is one word only as it stands there.
        val forms = PersonalKnowledgeSnapshot(customWords = mapOf("zor/bax" to "Zor/Bax")).formIndex
        assertEquals("Zor/Bax", eager.decide(question("zor/bax", type("zor/bax", mapOf(5 to 's')), forms = forms), emptySet()).written)
        // Where letters only name keys, what was found keeps the capitals.
        eager.updateLayoutGeometry(astra)
        val inner = eager.space("wOrK", typedOn(astra, "wOrK"))
        assertEquals(inner, listOf(false, true, false, true), inner.map { it.isUpperCase() })
        assertEquals("wOrK", engine().apply { updateLayoutGeometry(astra) }.space("wOrK", typedOn(astra, "wOrK")))
        fun marked(letters: String) = typedOn(astra, letters).toMutableList().apply { add(2, TapStreamBuffer.Entry('\'', SwipePoint(9f, 2.5f), isSpace = false)) }
        assertEquals("also behind a mark", listOf("WE'RE", 'E'), listOf(eager.space("WR'RE", marked("WERE")), eager.space("wr'rE", marked("werE")).last()))
    }

    /** So a word that the keyboard does not know costs one tap. */
    @Test
    fun theRowBeginsWithTheLettersTouchedWhereOthersStandOnTheScreen() {
        fun row(onScreen: String, presses: List<TapStreamBuffer.Entry>, tap: TapWordSuggester = this.tap, kept: KeptWords = KeptWords()) =
            tap.decide(question(onScreen, presses, kept = kept), emptySet()).row.map { it.word to it.autoCommit }
        val word = type("over", mapOf(0 to 'p'))
        assertEquals("pver" to false, row("over", word).first())
        assertEquals("behind the one that Space writes", listOf("over" to true, "pver" to false, "ocer" to false), row("ocer", word).take(3))
        assertEquals("only once", listOf("pver" to true, "over" to false), row("over", word, engine(ruleWith(lead = -1_000f))).take(2))
        assertEquals("also where the word stays whatever fits", "pver" to false, row("over", word, kept = KeptWords().apply { add("over") }).first())
        assertEquals("with its marks", "'pver'" to false, row("'over'", type("'over'", mapOf(1 to 'p'))).first())
        assertTrue("no other letters were read", row("zorbax", type("zorbax")).none { (word, _) -> word == "zorbax" })
        tap.updateLayoutGeometry(astra)
        for (typed in listOf("year", "house")) assertTrue("letters that only name keys", row(typed, typedOn(astra, typed)).none { (word, _) -> word == typedOn(astra, typed).touched() })
    }

    @Test
    fun theRowOffersWhatStandsOnTheScreenBesideTheWordThatTakesItsPlace() {
        val row = tap.decide(question("ocer", type("over")), emptySet()).row
        assertEquals(listOf("over" to true, "ocer" to false), row.take(2).map { it.word to it.autoCommit })
        assertTrue(tap.decide(question("over", type("over", mapOf(0 to 'p'))), emptySet()).row.none { it.autoCommit })
        // Where letters only name keys, those touched are not worth a place there, but those read are.
        tap.updateLayoutGeometry(astra)
        val merged = tap.decide(question("wprk", typedOn(astra, "work")), emptySet()).row
        assertEquals(listOf("work" to true, "wprk" to false), merged.take(2).map { it.word to it.autoCommit })
    }
}
