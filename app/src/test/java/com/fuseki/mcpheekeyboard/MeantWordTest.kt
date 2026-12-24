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
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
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

    private fun engine(rule: MeantWordRule = this.rule) = TapWordSuggester.fromAssets(
        TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, rule, TestLexiconAssets.commonNamesText,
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
            val o = TouchCalibration.KeyCalibration('o', sampleCount = 500, biasX = 0.3f, biasY = 0f, stdX = 0.3f, widthWeight = 1f)
            updateLayoutGeometry(classic, TouchCalibration.Profile(mapOf('o' to o), totalSamples = 500, calibratedKeys = 1))
        }
        val chances = listOf(tap, moved).map { local ->
            // From where the user presses each key.
            val middles = ('a'..'z').map(local::calibratedKeyCenterForTest)
            val touches = TouchChances(classic, FloatArray(26) { middles[it].x }, FloatArray(26) { middles[it].y }, rule)
            fun chance(word: String) = word.indices.sumOf { i ->
                FloatArray(26).also { touches.ofPoint(checkNotNull(pressed[i].point), it, 0) }[word[i] - 'a'].toDouble()
            }.toFloat()
            val found = weighed("wprld", presses = pressed, tap = local)
            for (word in listOf("wprld", "world")) assertEquals(word, chance(word), found.getValue(word)[Evidence.TOUCH], 1e-3f)
            chance("world") - chance("wprld")
        }
        assertTrue("this press is likelier an o where that key is pressed to the right: $chances", chances[1] > chances[0] + 0.5f)
        val touches = TouchChances(classic, FloatArray(26) { classic.keyX(it) }, FloatArray(26) { classic.keyY(it) }, rule)
        // Without places the mean chance of the keys typed takes their part.
        val unknown = weighed("wprld", presses = emptyList())
        fun onKeys(word: String) = word.indices.sumOf { FloatArray(26).also { of -> touches.ofKey("wprld"[it], of, 0) }[word[it] - 'a'].toDouble() }.toFloat()
        for (word in listOf("wprld", "world")) assertEquals(word, onKeys(word), unknown.getValue(word)[Evidence.TOUCH], 1e-3f)
    }

    @Test
    fun theLettersTypedSpeakForThemselves() {
        val typedOnly = listOf(Evidence.TYPED, Evidence.TYPED_UNKNOWN, Evidence.TYPED_UNKNOWN_LETTERS, Evidence.TYPED_UNKNOWN_SPELLING, Evidence.TYPED_OWN_USES)
        val local = engine()
        local.updatePersonalModel(
            PersonalTypingModel.Builder(local::isVerifiedWord).apply {
                addOrdinaryText()
                addThreeUses("fox", "zorbax")
            }.build(),
        )
        val spelled = ln(local.oddsEstimates("wrold", "").last())
        for ((typed, expected) in listOf(
            "wrold" to listOf(1f, 1f, 5f, spelled / 6, 0f),
            // Of the dictionary, and learned.
            "fox" to listOf(1f, 0f, 0f, 0f, ln(4f)),
            "zorbax" to listOf(1f, 0f, 0f, 0f, ln(4f)),
        )) {
            val found = weighed(typed, tap = local)
            for ((kind, value) in typedOnly zip expected) assertEquals("$typed: $kind", value, found.getValue(typed)[kind], 1e-4f)
            for ((word, evidence) in found) if (word != typed) for (kind in typedOnly) assertEquals("$word for $typed: $kind", 0f, evidence[kind], 0f)
        }
    }

    @Test
    fun theOddsAreThoseAfterTheWordBefore() {
        val shares = with(rule.odds) { listOf(ownPair, ownWord, generalPair, generalWord, rareWord, spelling) }
        assertEquals("the shares are of one whole", 1f, shares.sum(), 1e-3f)
        for (before in listOf("I was", "to")) {
            val found = weighed("tyrn", before = before)
            for (word in listOf("tyrn", "turn", "torn")) {
                val estimates = tap.oddsEstimates(word, before)
                val odds = ln(shares.indices.sumOf { (shares[it] * estimates[it]).toDouble() }).toFloat()
                assertEquals("$word after $before", odds, found.getValue(word)[Evidence.ODDS], 1e-3f)
            }
        }
        fun turn(before: String) = weighed("tyrn", before = before).getValue("turn")[Evidence.ODDS]
        assertTrue("`to turn` is common", turn("to") > turn("I was") + 1)
    }

    @Test
    fun aContractionHasThePairsOfItsLettersUnlessTheyAreAWord() {
        fun pairs(word: String, before: String) = tap.oddsEstimates(word, before)[WordOdds.ESTIMATES.indexOf("general pair of words")]
        assertTrue("the list writes `i dont`", pairs("don't", "I") > 0.001f)
        assertTrue(pairs("were", "they") > 0.001f)
        assertEquals("`they were` is no pair of `we're`", 0f, pairs("we're", "they"), 0f)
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
        // Three letters are no two words that ran together.
        assertTrue(weighed("isit").keys.any { ' ' in it })
        for (typed in listOf("ifi", "ibi")) assertTrue(typed, weighed(typed).keys.none { ' ' in it })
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
            assertEquals(typed, numbers[best] - numbers[0] - rule.lead, verdict.margin!!.toDouble(), 1e-3)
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
            "a share is missing" to text.replaceFirst(Regex("\"rare word\": [-0-9.]+,"), ""),
            "the lead is missing" to text.replaceFirst(Regex("\"lead\": [-0-9.]+,"), ""),
        )) {
            assertNotEquals(why, text, broken)
            val error = assertThrows(why, IllegalArgumentException::class.java) { MeantWordRule.parse(broken) }
            assertTrue("$why: $error", error is SerializationException || error.message.orEmpty().startsWith("MEANT_WORD_WEIGHT"))
        }
        assertFalse(rule.fitted.isEmpty())
    }
}
