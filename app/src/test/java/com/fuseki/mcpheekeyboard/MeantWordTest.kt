package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.Evidence
import com.fuseki.mcpheekeyboard.suggest.MeantWordRule
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.RuleVerdict
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.TouchChances
import com.fuseki.mcpheekeyboard.suggest.WordOdds
import com.fuseki.mcpheekeyboard.suggest.WordReading
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.ListedWords
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.swipe.forEachIndexedWord
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.ln

/** The evidence for every word that could be meant, and the choice between them. */
class MeantWordTest {
    private val classic = SwipeGeometry.DEFAULT_GEOMETRY
    private val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
    private val rule = TestLexiconAssets.meantWordRule

    private fun engine(rule: MeantWordRule = this.rule, webListText: String = TestLexiconAssets.webListText) = TapWordSuggester.fromAssets(
        TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, rule, TestLexiconAssets.commonNamesText, webListText, TestLexiconAssets.oneLetterWordsText,
    )

    private val tap by lazy { engine() }

    /** Each letter pressed in the middle of its key, moved there by [off]. */
    private fun presses(typed: String, board: KeyGeometry = classic, off: Map<Int, SwipePoint> = emptyMap()): List<TapStreamBuffer.Entry> =
        pressesAt(typed, typed.lowercase().mapIndexed { i, ch ->
            if (ch == '\'') null else SwipePoint(board.keyX(ch - 'a') + (off[i]?.x ?: 0f), board.keyY(ch - 'a') + (off[i]?.y ?: 0f))
        })

    /** Every word weighed for [typed], as it would be written, the letters typed first. */
    private fun weighed(typed: String, before: String = "", presses: List<TapStreamBuffer.Entry> = presses(typed), tap: TapWordSuggester = this.tap): Map<String, FloatArray> {
        val readings = ArrayList<WordReading>()
        tap.suggestForBoundary(typed, textBefore = before, presses = presses, readings = readings)
        assertEquals("each word once", readings.size, readings.map { it.word }.toSet().size)
        assertEquals(typed, readings.first().word)
        return readings.associate { it.word to it.evidence }
    }

    private operator fun FloatArray.get(kind: Evidence): Float = this[kind.ordinal]

    /** The kinds of evidence that say how the presses read as the word. */
    private val slips = listOf(Evidence.SWAPPED, Evidence.EXTRA, Evidence.MISSED, Evidence.SLIPS_PER_LETTER, Evidence.TWO_WORDS, Evidence.SPACE_ON_LETTER)

    @Test
    fun howThePressesReadAsAWord() {
        for ((typed, word, expected) in listOf(
            Triple("world", "world", emptyMap()),
            Triple("wprld", "world", emptyMap()),
            Triple("wrold", "world", mapOf(Evidence.SWAPPED to 1f, Evidence.SLIPS_PER_LETTER to 1f / 5)),
            Triple("helllo", "hello", mapOf(Evidence.EXTRA to 1f, Evidence.SLIPS_PER_LETTER to 1f / 6)),
            Triple("helo", "hello", mapOf(Evidence.MISSED to 1f, Evidence.SLIPS_PER_LETTER to 1f / 4)),
            Triple("dont", "don't", emptyMap()),
            Triple("ofthe", "of the", mapOf(Evidence.TWO_WORDS to 1f)),
            // A press above the Space key, and the same with another letter beside its key.
            Triple("ofbthe", "of the", mapOf(Evidence.TWO_WORDS to 1f, Evidence.SPACE_ON_LETTER to 1f)),
            Triple("ofbtge", "of the", mapOf(Evidence.TWO_WORDS to 1f, Evidence.SPACE_ON_LETTER to 1f)),
        )) {
            val found = weighed(typed)
            val evidence = checkNotNull(found[word]) { "$word is not among ${found.keys}" }
            for (kind in slips) assertEquals("$typed as $word: $kind", expected[kind] ?: 0f, evidence[kind], 1e-6f)
        }
    }

    @Test
    fun theTouchesOfAWordAreThoseOfItsLetters() {
        // The o of `world` landed on p, near the edge between the two.
        val pressed = presses("wprld", off = mapOf(1 to SwipePoint(-0.4f, 0.1f)))
        val moved = engine().apply {
            val aims = List(26) { Aim.PAINTED.copy(shiftX = if ('a' + it == 'o') 0.03 else 0.0) }
            updateLayoutGeometry(classic, TouchCalibration.Profile(aims))
        }
        val chances = listOf(tap, moved).map { local ->
            // From where the user presses each key.
            val middles = ('a'..'z').map(local::calibratedKeyCenterForTest)
            val touches = TouchChances(classic, FloatArray(26) { middles[it].x }, FloatArray(26) { middles[it].y }, rule.spread, rule.strayPresses)
            fun chance(word: String) = word.indices.sumOf { i ->
                FloatArray(26).also { touches.ofPoint(checkNotNull(pressed[i].point), it, 0) }[word[i] - 'a'].toDouble()
            }.toFloat()
            val found = weighed("wprld", presses = pressed, tap = local)
            for (word in listOf("wprld", "world")) assertEquals(word, chance(word), found.getValue(word)[Evidence.TOUCH], 1e-3f)
            chance("world") - chance("wprld")
        }
        assertTrue("this press is likelier an o where that key is pressed to the right: $chances", chances[1] > chances[0] + 0.5f)
        val touches = touchesOn(classic)
        // Without places the mean chance of the keys typed takes their part.
        val unknown = weighed("wprld", presses = emptyList())
        fun onKeys(word: String) = word.indices.sumOf { FloatArray(26).also { of -> touches.ofKey("wprld"[it], of, 0) }[word[it] - 'a'].toDouble() }.toFloat()
        for (word in listOf("wprld", "world")) assertEquals(word, onKeys(word), unknown.getValue(word)[Evidence.TOUCH], 1e-3f)
    }

    @Test
    fun theLettersTypedSpeakForThemselves() {
        val typedOnly = listOf(Evidence.TYPED, Evidence.TYPED_UNKNOWN, Evidence.TYPED_UNKNOWN_LETTERS, Evidence.TYPED_UNKNOWN_SPELLING)
        val local = engine()
        local.updatePersonalModel(
            PersonalTypingModel.Builder(local::isVerifiedWord).apply {
                addOrdinaryText()
                addThreeUses("zorbax")
            }.build(),
        )
        val spelled = ln(local.oddsEstimates("wrold", "").last())
        for ((typed, expected) in listOf(
            "wrold" to listOf(1f, 1f, 5f, spelled / 6),
            // Of the dictionary, and learned.
            "fox" to listOf(1f, 0f, 0f, 0f),
            "zorbax" to listOf(1f, 0f, 0f, 0f),
        )) {
            val found = weighed(typed, tap = local)
            for ((kind, value) in typedOnly zip expected) assertEquals("$typed: $kind", value, found.getValue(typed)[kind], 1e-4f)
            for ((word, evidence) in found) if (word != typed) for (kind in typedOnly) assertEquals("$word for $typed: $kind", 0f, evidence[kind], 0f)
        }
    }

    @Test
    fun theOddsAreThoseAfterTheWordBefore() {
        val shares = with(rule.odds) { listOf(ownPair, ownWord, generalPair, generalWord, knownWord, webWord, spelling) }
        assertEquals("the shares are of one whole", 1f, shares.sum(), 1e-3f)
        for (before in listOf("I was", "to")) {
            for ((typed, words) in listOf("tyrn" to listOf("tyrn", "turn", "torn"), "spatuka" to listOf("spatuka", "spatula"), "wikimedia" to listOf("wikimedia", "Wikipedia"))) {
                val found = weighed(typed, before = before)
                for (word in words) {
                    val estimates = tap.oddsEstimates(word, before)
                    val odds = ln(shares.indices.sumOf { (shares[it] * estimates[it]).toDouble() }).toFloat()
                    assertEquals("$word after $before", odds, found.getValue(word)[Evidence.ODDS], 1e-3f)
                }
            }
        }
        fun turn(before: String) = weighed("tyrn", before = before).getValue("turn")[Evidence.ODDS]
        assertTrue("`to turn` is common", turn("to") > turn("I was") + 1)
    }

    @Test
    fun aContractionHasThePairsOfTheTwoWordsItIsShortFor() {
        fun pairs(word: String, before: String) = tap.oddsEstimates(word, before)[WordOdds.ESTIMATES.indexOf("general pair of words")]
        assertTrue("as `I do`", pairs("don't", "I") > 0.001f)
        assertTrue("as `because we`", pairs("we're", "because") > 0.001f)
        assertTrue("as `are not`", pairs("not", "we're") > 0.01f)
        assertTrue(pairs("were", "they") > 0.001f)
        assertEquals("`they were` is no pair of \"we're\"", 0f, pairs("we're", "they"), 0f)
    }

    /** No key was left out for the apostrophe, so the presses say as much for one of the two as for the other. */
    @Test
    fun onlyTheOddsTellAContractionFromTheWordOfItsLetters() {
        for (board in listOf(classic, astra)) {
            tap.updateLayoutGeometry(board)
            val weights = rule.weights(MeantWordRule.Keys.of(board))
            for ((letters, both) in listOf("its" to listOf("its", "it's"), "were" to listOf("were", "we're"), "wrll" to listOf("well", "we'll"))) for (before in listOf("because", "in", "")) {
                val presses = typedOn(board, letters)
                val typed = presses.joinToString("") { it.ch.toString() }
                val readings = ArrayList<WordReading>()
                val decision = tap.decide(typed, before, presses = presses, readings = readings)
                val evidence = both.map { word -> readings.first { it.word.equals(word, ignoreCase = true) }.evidence }
                for (kind in Evidence.entries) if (kind != Evidence.ODDS) assertEquals("$before $letters: $kind", evidence[0][kind], evidence[1][kind], 1e-6f)
                // The lead is for another reading of the touches. Between these two the likelier one is written, by however little.
                if (typed != both[0]) continue
                val likelier = both[evidence.map { it[Evidence.ODDS] }.let { (plain, marked) -> if (marked > plain) 1 else 0 }]
                val numbers = readings.associate { reading -> reading.word to reading.evidence.zip(weights) { e, w -> e * w }.sum() }
                assertEquals("they are the two best: $numbers", both.toSet(), numbers.entries.sortedByDescending { it.value }.take(2).map { it.key.lowercase() }.toSet())
                assertTrue("$before $letters", decision.written.equals(likelier, ignoreCase = true))
            }
        }
        tap.updateLayoutGeometry(classic)
    }

    @Test
    fun aNameIsKnownAsOne() {
        val found = weighed("sarha", before = "with")
        for ((word, evidence) in found) assertEquals(word, if (word in TestLexiconAssets.commonNames) 1f else 0f, evidence[Evidence.PERSON], 0f)
        assertEquals(1f, found.getValue("Sarah")[Evidence.PERSON], 0f)
        val typed = weighed("Sarah", before = "with").getValue("Sarah")
        assertEquals("the letters typed are one too", 1f, typed[Evidence.PERSON], 0f)
        assertEquals("and no unknown word", 0f, typed[Evidence.TYPED_UNKNOWN], 0f)
        val local = engine().apply { updateUserLists(listOf("Sarah"), emptyList(), contactNames = listOf("Zorblat")) }
        assertEquals("a contact's is one", 1f, weighed("zorblst", tap = local).getValue("Zorblat")[Evidence.PERSON], 0f)
        assertEquals("a word the user saved is a word", 0f, weighed("sarha", tap = local).getValue("Sarah")[Evidence.PERSON], 0f)
    }

    @Test
    fun thePlaceThatTheScorerGivesAWord() {
        val places = listOf(Evidence.SCORED_FIRST, Evidence.SCORED_SECOND, Evidence.SCORED_LATER)
        val found = weighed("wrold")
        assertEquals(1f, found.getValue("world")[Evidence.SCORED_FIRST], 0f)
        assertEquals(0f, found.getValue("world")[Evidence.SCORED_BEHIND], 0f)
        assertEquals("one first and one second", listOf(1, 1), places.take(2).map { kind -> found.values.count { it[kind] == 1f } })
        assertTrue(found.values.all { evidence -> places.sumOf { evidence[it].toDouble() } <= 1 })
        val behind = found.values.filter { it[Evidence.SCORED_LATER] == 1f }.map { it[Evidence.SCORED_BEHIND] }
        assertTrue("$behind", behind.isNotEmpty() && behind.all { it > 0f && it <= 12f })
        // A name the scorer found and its rules for names left out of the order: no place, but how far behind it is.
        val jon = weighed("jhon").getValue("Jon")
        assertTrue(places.all { jon[it] == 0f } && jon[Evidence.SCORED_BEHIND] > 0f)
        // Words that only the search near the touches found have no place.
        val searched = found.values.filter { evidence -> places.all { evidence[it] == 0f } && evidence[Evidence.SCORED_BEHIND] == 0f }
        assertTrue("${searched.size}", searched.size > 20)
    }

    /** Every word the keyboard knows could be meant, however rare it is. */
    @Test
    fun aWordThatNobodyCountedIsFoundByItsTouches() {
        val scorer = listOf(Evidence.SCORED_FIRST, Evidence.SCORED_SECOND, Evidence.SCORED_LATER, Evidence.SCORED_BEHIND)
        // As many letters, two swapped, one press too many and one letter missed, and two more beside their keys.
        for ((typed, word) in listOf("oorpiuse" to "porpoise", "gsulmphwd" to "galumphed", "wjitkefisj" to "whitefish", "moxrobrw" to "microbrew")) {
            val evidence = checkNotNull(weighed(typed)[word]) { "$word for $typed" }
            assertTrue("the scorer has it too: $word", scorer.all { evidence[it] == 0f })
        }
        for ((typed, word) in listOf("gsulmphwd" to "galumphed", "wjitkefisj" to "whitefish")) assertEquals(word, tap.written(typed, presses = presses(typed)))
        // They have places of their own and push no common word out: so many of each with a letter fewer, as many and one more.
        val near = weighed("lantern").keys.filter { ' ' !in it }.groupBy { it.length }
        for ((letters, places) in listOf(6 to listOf(15, 6), 7 to listOf(30, 12), 8 to listOf(15, 6))) {
            val found = listOf("general word", "known word").map { kind ->
                near.getValue(letters).count { tap.oddsEstimates(it.lowercase(), "")[WordOdds.ESTIMATES.indexOf(kind)] > 0f }
            }
            assertTrue("$letters letters: $found", found.zip(places).all { (count, least) -> count >= least })
        }
    }

    /** Each word of the lexicon has one of two estimates, and a string of the web list the third. */
    @Test
    fun whatIsKnownOfAWordThatStandsAlone() {
        val names = listOf("general word", "known word", "word of the web list").map(WordOdds.ESTIMATES::indexOf)
        fun estimates(word: String) = tap.oddsEstimates(word, "").let { all -> names.map { all[it] } }
        val lexicon = HashSet<String>()
        val counted = ArrayList<String>()
        val uncounted = ArrayList<String>()
        val listed = LexiconConstants.parseWordList(TestLexiconAssets.en30kText)
        TestLexiconAssets.lexiconFilter.forEachIndexedWord(ListedWords(listed, SwipeBigramTable.parse("")), TestLexiconAssets.commonNames, 20, includeLongLower = true) {
            lexicon += it.lower
            if (!it.ambiguous) (if (it.rank <= listed.size) counted else uncounted) += it.lower
        }
        assertTrue("${counted.size} and ${uncounted.size}", counted.size > 20_000 && uncounted.size > 60_000)
        for (word in counted) assertTrue(word, estimates(word).let { it[0] > 0f && it[1] == 0f && it[2] == 0f })
        val share = estimates("porpoise")[1]
        assertEquals("one of them all", uncounted.size.toDouble(), 1.0 / share, uncounted.size / 100.0)
        for (word in uncounted) assertEquals(word, listOf(0f, share, 0f), estimates(word))

        val filter = TestLexiconAssets.lexiconFilter
        val (web, others) = LexiconConstants.parseWordList(TestLexiconAssets.webListText)
            .partition { it !in lexicon && !filter.isNoSuggest(it) && it.length >= 4 && it !in LexiconConstants.WEB_TYPO_TOKENS }
        for (word in web) assertEquals(word, listOf(0f, 0f, 1f / web.size), estimates(word))
        assertTrue("known typos, short pieces, and what a dictionary has", "definately" in others && others.any { it.length == 3 } && others.any(filter::isNoSuggest))
        for (word in others) assertEquals(word, 0f, estimates(word)[2], 0f)
    }

    /** A string that only the web list has stands a little more readily; it takes the place of nothing. */
    @Test
    fun aStringOfTheWebListOnlySpeaksForItself() {
        val without = engine(webListText = "")
        for ((typed, other) in listOf("timeframe" to "time frame", "wikimedia" to "wiki media")) {
            assertEquals(other, without.written(typed, presses = presses(typed)))
            assertEquals(typed, tap.written(typed, presses = presses(typed)))
            assertEquals("no dictionary has it all the same", 1f, weighed(typed).getValue(typed)[Evidence.TYPED_UNKNOWN], 0f)
        }
        for (typed in listOf("timeframw", "itmeframe", "timeframme", "timefram", "wikimedoa")) {
            val words = weighed(typed).keys
            assertTrue("$typed: $words", "timeframe" !in words && "wikimedia" !in words)
        }
        // One that the user wrote is a word of his own, and has for other letters no more odds than that gives it.
        val webWord = WordOdds.ESTIMATES.indexOf("word of the web list")
        for (list in listOf(TestLexiconAssets.webListText, "")) {
            val local = engine(webListText = list)
            local.updatePersonalModel(PersonalTypingModel.Builder(local::isVerifiedWord).apply { addOrdinaryText(); addThreeUses("timeframe") }.build())
            assertEquals(list.isEmpty(), local.oddsEstimates("timeframe", "")[webWord] == 0f)
            assertEquals(ownOdds(local, "timeframe"), weighed("timeframw", tap = local).getValue("timeframe")[Evidence.ODDS], 1e-4f)
        }
    }

    /** The log of the odds of [word] at the start of a text, without the web list. */
    private fun ownOdds(tap: TapWordSuggester, word: String): Float {
        val shares = with(rule.odds) { listOf(ownPair, ownWord, generalPair, generalWord, knownWord, 0f, spelling) }
        return ln(tap.oddsEstimates(word, "").withIndex().sumOf { (i, estimate) -> (shares[i] * estimate).toDouble() }).toFloat()
    }

    /** Another word has to lead the letters on the screen, but not one with an apostrophe more, nor one that the same keys type. */
    @Test
    fun whatWasTypedJustAsMuchNeedsNoLead() {
        val local = engine()
        fun leads(board: KeyGeometry, word: String, picked: Set<Int> = emptySet()): Map<String, Float> {
            val presses = typedOn(board, word, picked)
            val readings = ArrayList<WordReading>()
            local.updateLayoutGeometry(board)
            local.decide(presses.joinToString("") { it.ch.toString() }, presses = presses, readings = readings)
            return readings.associate { it.word to it.lead }
        }
        leads(classic, "its").run {
            assertEquals(0f, getValue("it's"), 0f)
            for (word in listOf("is", "it", "kits")) assertEquals(word, rule.lead, getValue(word), 0f)
        }
        assertEquals("another key", rule.lead, leads(classic, "cool").getValue("cook"), 0f)
        assertTrue(astra.sameKey('k', 'p') && !astra.sameKey('k', 'l'))
        leads(astra, "cook").run {
            for (word in listOf("cook", "coop")) assertEquals("$word is on these keys", 0f, getValue(word), 0f)
            for (word in listOf("cool", "book")) assertEquals("$word is not", rule.lead, getValue(word), 0f)
        }
        assertFalse("a picked letter is meant", "coop" in leads(astra, "cook", picked = setOf(3)))
    }

    /** Words that general English lacks, or of which it only recognizes the spelling. */
    @Test
    fun theUsersOwnWordsCouldBeMeantToo() {
        val saved = engine().apply { updateUserLists(listOf("quorlex"), emptyList(), emptyList()) }
        val evidence = weighed("quotlsc", tap = saved).getValue("quorlex")
        assertEquals("too far from it for the scorer", 0f, evidence[Evidence.SCORED_FIRST], 0f)
        for (uses in 0..3) {
            val local = engine()
            local.updatePersonalModel(
                PersonalTypingModel.Builder(local::isVerifiedWord).apply {
                    addOrdinaryText()
                    addUses(uses, "Heineken")
                }.build(),
            )
            // A single use can be a slip itself.
            assertEquals("used $uses times", uses >= 2, "Heineken" in weighed("heinekem", tap = local))
            assertEquals(if (uses >= 2) "Heineken" else "heinekem", local.written("heinekem", presses = presses("heinekem")))
        }
    }

    @Test
    fun theWordsThatCouldBeMeantComeFromTheTouchesToo() {
        val local = engine()
        local.updatePersonalModel(
            PersonalTypingModel.Builder(local::isVerifiedWord).apply {
                addOrdinaryText()
                addThreeUses("zorbax")
            }.build(),
        )
        // One slip away each: as many letters, two swapped, one too many, one missed.
        for (typed in listOf("zorbsx", "zorabx", "zorrbax", "zorbx")) assertTrue(typed, "zorbax" in weighed(typed, tap = local))
        for (typed in listOf("houae", "hosue", "houuse", "hose")) assertTrue(typed, "house" in weighed(typed))
        // Neither the scorer nor the row has all of them.
        val number = weighed("houae").size
        assertTrue("$number", number > 40)
        // Several letters on a key: every word of the same keys.
        tap.updateLayoutGeometry(astra)
        val keys = "work".map { astra.tapLetterOf(it) }.joinToString("")
        assertTrue("work" in weighed(keys, presses = presses(keys, astra)))
        val ofThe = "ofthe".map { astra.tapLetterOf(it) }.joinToString("")
        assertTrue("two words there too", "of the" in weighed(ofThe, presses = presses(ofThe, astra)))
    }

    @Test
    fun twoWordsWithASlipInEachAreFoundByTheirPresses() {
        val places = listOf(Evidence.SCORED_FIRST, Evidence.SCORED_SECOND, Evidence.SCORED_LATER)
        // Also where rarer words are nearer to the presses, and where one of the two is not among the most frequent.
        val nearer = listOf("odtye" to "or the", "whkhe" to "who be", "howbd" to "now be")
        for ((typed, pair) in listOf("ogtge" to "of the", "ogbtge" to "of the", "imthus" to "in this", "tgeblanker" to "the blanket") + nearer) {
            val evidence = checkNotNull(weighed(typed)[pair]) { "$pair for $typed" }
            assertTrue("the scorer has it too: $pair", places.all { evidence[it] == 0f })
        }
        // However short they are, and however rare.
        val rare = listOf("tgelanterm" to "the lantern", "mypancale" to "my pancake", "lantermin" to "lantern in", "pancakwfor" to "pancake for")
        for ((typed, pair) in rare + ("ifi" to "if I")) assertTrue(pair, pair in weighed(typed))
    }

    @Test
    fun anotherWordNeedsTheLead() {
        fun written(typed: String, lead: Float) = engine(ruleWith(lead = lead)).written(typed, presses = presses(typed))
        assertEquals("world", written("wrold", lead = 1f))
        assertEquals("wrold", written("wrold", lead = 1_000f))
        assertEquals("form", written("form", lead = 1f))
        assertNotEquals("form", written("form", lead = -1_000f))
        // The lead is between the two numbers, to the point.
        val numbers = weighed("wrold").mapValues { (_, evidence) -> evidence.zip(rule.weights(MeantWordRule.Keys.ONE_LETTER)) { e, w -> e * w }.sum() }
        val ahead = numbers.getValue("world") - numbers.getValue("wrold")
        assertEquals("world", written("wrold", lead = ahead - 0.01f))
        assertEquals("wrold", written("wrold", lead = ahead + 0.01f))
        // Where nothing speaks for one word more than for another, the scorer's best is taken.
        assertEquals("world", engine(ruleWith(lead = -1f) { _, _ -> 0f }).written("wrold", presses = presses("wrold")))
    }

    /** What is recorded with a word: enough to compare the decision with a replay of the same typing. */
    @Test
    fun theVerdictSaysHowSureTheRuleWasAndWhatItWouldHaveLeft() {
        for (typed in listOf("wrold", "form", "teh", "Hte", "hojse", "ofthe", "zorbaxing", "sarah")) {
            val readings = ArrayList<WordReading>()
            val decision = tap.decide(typed, presses = presses(typed), readings = readings)
            val verdict = checkNotNull(decision.verdict) { typed }
            val numbers = readings.map { reading -> reading.evidence.zip(rule.weights(MeantWordRule.Keys.ONE_LETTER)) { e, w -> (e * w).toDouble() }.sum() }
            val best = (1 until numbers.size).maxBy { numbers[it] }
            assertEquals(rule.version, verdict.version)
            assertEquals("$typed: the letters, in the capitals of the word", readings[0].word, verdict.letters)
            assertEquals(typed, readings[best].word, verdict.other)
            assertEquals(typed, numbers[best] - numbers[0] - readings[best].lead, verdict.margin!!.toDouble(), 1e-3)
            assertEquals("$typed: two words that miss only their Space need none", if (typed == "ofthe") -rule.lead else rule.lead, readings[best].lead)
            val changes = verdict.margin > 0f
            assertEquals("$typed: above 0 the other word is written", if (changes) verdict.other else verdict.letters, decision.written)
            // The weights are fitted so that a word's share of all odds is the chance that it was meant.
            val most = numbers.max()
            val share = exp(numbers[if (changes) best else 0] - most) / numbers.sumOf { exp(it - most) }
            assertEquals(typed, share, verdict.chance.toDouble(), 1e-3)
        }
        assertEquals("Sarah", tap.decide("sarah", presses = presses("sarah")).verdict!!.letters)
        assertNull("what was taken back is not weighed", tap.decide("wrold", presses = presses("wrold"), kept = true).verdict)
        assertNull("nor a word in capitals further in", tap.decide("wrOld", presses = presses("wrOld")).verdict)
    }

    /** scripts/recorded_typing.py reads it by these names, from recordings of any age. */
    @Test
    fun aVerdictIsRecordedInThisForm() {
        assertEquals(
            """{"version":"0123456789ab","letters":"teh","other":"the","margin":2.5,"chance":0.75}""",
            Json.encodeToString(RuleVerdict("0123456789ab", letters = "teh", other = "the", margin = 2.5f, chance = 0.75f)),
        )
        assertEquals(
            """{"version":"0123456789ab","letters":"zorp","other":null,"margin":null,"chance":1.0}""",
            Json.encodeToString(RuleVerdict("0123456789ab", letters = "zorp", other = null, margin = null, chance = 1f)),
        )
    }

    @Test
    fun aVersionOfTheRuleHasTheNameThatGitGivesItsFile() {
        // `printf 'hello\n' | git hash-object --stdin`
        assertEquals("ce013625030b", MeantWordRule.versionOf("hello\n"))
        assertEquals(MeantWordRule.versionOf(TestLexiconAssets.meantWordRuleText), rule.version)
        assertNotEquals("other numbers, another version", rule.version, ruleWith(lead = 2f).version)
    }

    @Test
    fun eachKindOfBoardHasItsOwnWeights() {
        // Both words of `form` and `from` would do; the letters typed stay where their own weight is high.
        val staysOnClassic = engine(ruleWith(weight = { keys, kind -> if (kind == Evidence.TYPED) (if (keys == MeantWordRule.Keys.ONE_LETTER) 1_000f else -1_000f) else null }))
        assertEquals("wrold", staysOnClassic.written("wrold", presses = presses("wrold")))
        staysOnClassic.updateLayoutGeometry(astra)
        val keys = "wrold".map { astra.tapLetterOf(it) }.joinToString("")
        assertNotEquals(keys, staysOnClassic.written(keys, presses = presses(keys, astra)))
    }

    @Test
    fun theFileOfTheRuleIsReadWholeOrNotAtAll() {
        val text = TestLexiconAssets.meantWordRuleText
        MeantWordRule.parse(text)
        val touch = "\"touch\": "
        assertTrue(touch in text)
        for ((why, broken) in listOf(
            "a weight is missing" to text.replaceFirst(Regex("\"touch\": [-0-9.]+,"), ""),
            "a weight that nothing uses" to text.replaceFirst(touch, "\"tuch\": 1.0, $touch"),
            "a share is missing" to text.replaceFirst(Regex("\"known word\": [-0-9.]+,"), ""),
            "another share is missing" to text.replaceFirst(Regex("\"word of the web list\": [-0-9.]+,"), ""),
            "the lead is missing" to text.replaceFirst(Regex("\"lead\": [-0-9.]+,"), ""),
            "one kind of keys has no numbers for the letters while typing" to text.replaceFirst(Regex("\"several letters on a key\": \\{\\s*\"complete word\"[^}]*\\}"), "").replaceFirst(Regex("\\},\\s*\\},\\s*\"weights\""), "}},\"weights\""),
        )) {
            assertNotEquals(why, text, broken)
            val error = assertThrows(why, IllegalArgumentException::class.java) { MeantWordRule.parse(broken) }
            assertTrue("$why: $error", error is SerializationException || Regex("MEANT_WORD_WEIGHT|WHILE_TYPING_MISSING").matchesAt(error.message.orEmpty(), 0))
        }
        assertFalse(rule.fitted.isEmpty())
    }
}
