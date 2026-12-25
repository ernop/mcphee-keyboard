package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.InMemoryPersonalKnowledge
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeSnapshot
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.SwipeDecoder
import com.fuseki.mcpheekeyboard.swipe.SwipeEngineCoordinator
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SwipeEngineCoordinatorTest {
    /** The coordinator's starting geometry. */
    private val CLASSIC = com.fuseki.mcpheekeyboard.swipe.SwipeGeometry.DEFAULT_GEOMETRY

    private class FakeEngine(val name: String) {
        @Volatile
        var customWords: List<String> = emptyList()

        @Volatile
        var ignoredWords: List<String> = emptyList()

        @Volatile
        var contactNames: List<String> = emptyList()

        @Volatile
        var touchProfile: TouchCalibration.Profile = TouchCalibration.EMPTY

        @Volatile
        var personalModel: PersonalTypingModel = PersonalTypingModel.EMPTY

        @Volatile
        var geometry: com.fuseki.mcpheekeyboard.swipe.KeyGeometry? = null
    }

    private fun buildTouchProfile(shiftX: Double): TouchCalibration.Profile =
        TouchCalibration.Profile(aims = List(26) { Aim.PAINTED.copy(shiftX = shiftX) }, presses = 40)

    private fun buildPersonalModel(word: String): PersonalTypingModel =
        PersonalTypingModel.Builder(isVerifiedWord = { true }).apply {
            repeat(5) { addTypedText(word) }
        }.build()

    @Test
    fun appliesLatestPersonalizationAndUserListsAtomicallyBeforePublish() {
        val coord = SwipeEngineCoordinator<FakeEngine, FakeEngine>(
            applyUserLists = { dec, sug, custom, ignored, contacts ->
                dec.customWords = custom
                dec.contactNames = contacts
                sug.customWords = custom
                sug.ignoredWords = ignored
                sug.contactNames = contacts
            },
            applyPersonalization = { dec, sug, touch, personal ->
                dec.personalModel = personal
                sug.touchProfile = touch
                sug.personalModel = personal
            },
        )

        var startedCount = 0
        val gen = coord.beginStart { startedCount++ }
        assertEquals(1L, gen)
        assertNull("Second beginStart must be ignored once started", coord.beginStart { startedCount++ })
        assertEquals(1, startedCount)

        // Personalization and user lists arrive while background initialization is still building.
        val touch1 = buildTouchProfile(0.005)
        val model1 = buildPersonalModel("alpha")
        val before = PersonalKnowledgeSnapshot(
            customWords = mapOf("mcphee" to "McPhee"), ignoredWords = setOf("teh"), contactNames = mapOf("zhiwei" to "Zhiwei"),
        )
        coord.updateKnowledge(before)
        coord.updatePersonalization(touch1, CLASSIC, model1)
        coord.updateKnowledge(before.copy(customWords = before.customWords + ("fuseki" to "Fuseki")))

        val touch2 = buildTouchProfile(0.012)
        val model2 = buildPersonalModel("beta")
        coord.updatePersonalization(touch2, CLASSIC, model2)

        val builtDec = FakeEngine("dec-1")
        val builtSug = FakeEngine("sug-1")
        var publishedCallbackRan = false
        assertTrue(coord.publishIfCurrent(gen!!, builtDec, builtSug) { publishedCallbackRan = true })
        assertTrue(publishedCallbackRan)
        assertSame(builtDec, coord.decoderOrNull())
        assertSame(builtSug, coord.suggesterOrNull())

        // Published instances must carry the latest updates (never clobbered by older snapshots).
        assertEquals(listOf("McPhee", "Fuseki"), builtDec.customWords)
        assertEquals(listOf("McPhee", "Fuseki"), builtSug.customWords)
        assertEquals(listOf("teh"), builtSug.ignoredWords)
        assertEquals(listOf("Zhiwei"), builtDec.contactNames)
        assertEquals(listOf("Zhiwei"), builtSug.contactNames)
        assertSame(touch2, builtSug.touchProfile)
        assertSame(model2, builtDec.personalModel)
        assertSame(model2, builtSug.personalModel)
    }

    private fun realEngines() = SwipeEngineCoordinator<SwipeDecoder, TapWordSuggester>(
        applyUserLists = { dec, sug, custom, ignored, contacts ->
            dec.updateUserLists(custom, contacts, ignored)
            sug.updateUserLists(custom, ignored, contacts)
        },
        applyPersonalization = { dec, sug, _, personal ->
            dec.updatePersonalModel(personal)
            sug.updatePersonalModel(personal)
        },
    )

    private fun tapEngine() =
        TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule)

    private fun swipeEngine() =
        SwipeDecoder.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter)

    private fun SwipeDecoder.swiped(word: String) =
        decode(word.map { SwipePoint(CLASSIC.keyX(it - 'a'), CLASSIC.keyY(it - 'a')) }).map { it.word }

    /** A contact handed on among the saved words, by its lowercase key, was written `zhiwei` until the next change. */
    @Test
    fun namesKeepTheirCapitalsWhicheverIsReadyFirst() {
        val old = InMemoryPersonalKnowledge().apply { addCustomWord("McPhee") }.snapshot()
        val now = InMemoryPersonalKnowledge().apply { addCustomWord("McPhee"); addContactName("Zhiwei") }.snapshot()
        for (order in listOf("store, engines", "engines, store", "older, store, engines", "older, engines, store", "store, engines, retry, engines")) {
            val coord = realEngines()
            var generation = coord.beginStart {}!!
            for (step in order.split(", ")) {
                when (step) {
                    "older" -> coord.updateKnowledge(old)
                    "store" -> coord.updateKnowledge(now)
                    "retry" -> generation = coord.beginRetry {}
                    "engines" -> assertTrue(coord.publishIfCurrent(generation, swipeEngine(), tapEngine()) {})
                }
            }
            val tap = coord.suggesterOrNull()!!
            for ((typed, written) in listOf("zhiwei" to "Zhiwei", "mcphee" to "McPhee")) {
                assertEquals("$order: typed", written, tap.suggestForBoundary(typed).first { it.autoCommit }.word)
                val swiped = coord.decoderOrNull()!!.swiped(typed).filter { it.equals(typed, ignoreCase = true) }
                assertEquals("$order: swiped", listOf(written), swiped)
            }
        }
    }

    @Test
    fun aRemovedWordStaysUnknownWhateverSentTextTeachesUntilItIsSavedAgain() {
        val knowledge = InMemoryPersonalKnowledge()
        val coord = realEngines()
        val tap = tapEngine()
        val swipe = swipeEngine()
        assertTrue(coord.publishIfCurrent(coord.beginStart {}!!, swipe, tap) {})

        fun publishKnowledge() = coord.updateKnowledge(knowledge.snapshot())
        // What the keyboard learns from the same sent messages, every time it reads them again.
        fun learn() {
            val builder = PersonalTypingModel.Builder(tap::isVerifiedWord)
            listOf("a", "the", "new", "my").forEachIndexed { i, before ->
                builder.addTypedText("$before zorblax there", sessionId = i + 1L)
                builder.addTypedText("$before quixblot there", sessionId = i + 11L)
            }
            coord.updatePersonalization(TouchCalibration.EMPTY, CLASSIC, builder.build())
        }
        fun known(word: String): Boolean {
            assertEquals("tap and swipe agree about $word", tap.isKnownWord(word), word in swipe.swiped(word))
            return tap.isKnownWord(word)
        }

        knowledge.addCustomWord("zorblax")
        publishKnowledge()
        learn()
        assertTrue(known("zorblax"))

        knowledge.removeCustomWord("zorblax")
        publishKnowledge()
        assertFalse(known("zorblax"))
        learn()
        assertFalse("sent text still contains it", known("zorblax"))
        assertTrue("never removed", known("quixblot"))

        // A word that was only learned is gone at once, before the text is read again.
        knowledge.removeCustomWord("quixblot")
        publishKnowledge()
        assertFalse(known("quixblot"))

        knowledge.addCustomWord("zorblax")
        publishKnowledge()
        assertTrue(known("zorblax"))
        learn()
        assertTrue(known("zorblax"))
        assertFalse(known("quixblot"))
    }

    /** The engines keep what they have made of a model for as long as they are given the same one. */
    @Test
    fun whatWasRemovedIsTakenOutOfEachModelOnce() {
        val coord = SwipeEngineCoordinator<FakeEngine, FakeEngine>(
            applyUserLists = { _, _, _, _, _ -> },
            applyPersonalization = { _, sug, _, personal -> sug.personalModel = personal },
        )
        val tap = FakeEngine("tap")
        assertTrue(coord.publishIfCurrent(coord.beginStart {}!!, FakeEngine("swipe"), tap) {})
        fun model() = PersonalTypingModel.Builder { it != "zorblax" && it != "quixblot" }.apply { addThreeUses("zorblax", "quixblot") }.build()
        val (first, second) = model() to model()
        val astra = com.fuseki.mcpheekeyboard.ui.KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)

        coord.updatePersonalization(buildTouchProfile(0.05), CLASSIC, first)
        assertSame("nothing is removed", first, tap.personalModel)
        coord.updateKnowledge(PersonalKnowledgeSnapshot(removedWords = setOf("zorblax")))
        val given = tap.personalModel
        assertEquals(setOf("quixblot"), given.learnedWords)
        coord.updateTouchCalibration(buildTouchProfile(0.1), CLASSIC)
        coord.updateLayoutGeometry(astra)
        coord.updatePersonalization(buildTouchProfile(0.12), astra, first)
        coord.updateKnowledge(PersonalKnowledgeSnapshot(customWords = mapOf("fuseki" to "Fuseki"), removedWords = setOf("zorblax")))
        assertSame("neither has changed", given, tap.personalModel)

        coord.updatePersonalization(buildTouchProfile(0.12), astra, second)
        assertEquals("another model", setOf("quixblot"), tap.personalModel.learnedWords)
        coord.updateKnowledge(PersonalKnowledgeSnapshot(removedWords = setOf("zorblax", "quixblot")))
        assertEquals("another word", emptySet<String>(), tap.personalModel.learnedWords)
        coord.updateKnowledge(PersonalKnowledgeSnapshot())
        assertSame("saved again", second, tap.personalModel)
    }

    @Test
    fun aRemovedWordIsNeitherPredictedNorWrittenForATypoBeforeTheTextIsReadAgain() {
        val tap = TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule)
        fun save(vararg words: String) = tap.updateUserLists(words.toList(), emptyList())
        fun afterSpace(typo: String) = tap.suggestForBoundary(typo).firstOrNull { it.autoCommit }?.word
        save("zorblax", "London")
        val builder = PersonalTypingModel.Builder(tap::isVerifiedWord)
        repeat(3) { builder.addTypedText("dear zorblax or dear london", sessionId = it + 1L) }
        for ((typo, word) in listOf("zorblxa" to "zorblax", "lodnon" to "London")) {
            repeat(2) { builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", typo, word)) }
        }
        tap.updatePersonalModel(builder.build())
        assertEquals(setOf("zorblax", "London"), tap.predictNextWords("dear", 2).toSet())
        assertEquals("zorblax", afterSpace("zorblxa"))
        assertEquals("London", afterSpace("lodnon"))

        // Both are removed from the saved words; one of them is still a word of the dictionary.
        save()
        assertEquals("London", tap.predictNextWords("dear", 1).single())
        assertFalse("zorblax" in tap.predictNextWords("dear", 5))
        assertNull(afterSpace("zorblxa"))
        assertFalse(tap.suggestForBoundary("zorblxa", maxResults = 8).any { it.word == "zorblax" })
        assertEquals("London", afterSpace("lodnon"))

        save("Zorblax")
        assertTrue("Zorblax" in tap.predictNextWords("dear", 2))
        assertEquals("Zorblax", afterSpace("zorblxa"))
    }

    @Test
    fun staleGenerationFromSupersededRetryCannotOverwriteNewerState() {
        val coord = SwipeEngineCoordinator<FakeEngine, FakeEngine>(
            applyUserLists = { dec, sug, custom, ignored, _ ->
                dec.customWords = custom
                sug.customWords = custom
                sug.ignoredWords = ignored
            },
            applyPersonalization = { dec, sug, touch, personal ->
                dec.personalModel = personal
                sug.touchProfile = touch
                sug.personalModel = personal
            },
        )

        val gen1 = coord.beginStart {}!!
        val gen2 = coord.beginRetry {}
        assertTrue(gen2 > gen1)

        var stalePublished = false
        assertFalse(
            coord.publishIfCurrent(gen1, FakeEngine("stale-d"), FakeEngine("stale-s")) {
                stalePublished = true
            },
        )
        assertFalse(stalePublished)
        assertNull(coord.decoderOrNull())

        var staleFailed = false
        assertFalse(coord.reportFailureIfCurrent(gen1) { staleFailed = true })
        assertFalse(staleFailed)

        val freshDec = FakeEngine("fresh-d")
        val freshSug = FakeEngine("fresh-s")
        assertTrue(coord.publishIfCurrent(gen2, freshDec, freshSug) {})
        assertSame(freshDec, coord.decoderOrNull())
        assertSame(freshSug, coord.suggesterOrNull())

        // Another late stale publish still cannot replace the live generation.
        assertFalse(coord.publishIfCurrent(gen1, FakeEngine("late-d"), FakeEngine("late-s")) {})
        assertSame(freshDec, coord.decoderOrNull())
    }

    @Test
    fun concurrentStartupAndPersonalizationUpdatesNeverLeaveStaleModel() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(50) { round ->
                val coord = SwipeEngineCoordinator<FakeEngine, FakeEngine>(
                    applyUserLists = { dec, sug, custom, ignored, _ ->
                        dec.customWords = custom
                        sug.customWords = custom
                        sug.ignoredWords = ignored
                    },
                    applyPersonalization = { dec, sug, touch, personal ->
                        dec.personalModel = personal
                        sug.touchProfile = touch
                        sug.personalModel = personal
                    },
                )
                val gen = coord.beginStart {}!!
                val oldTouch = buildTouchProfile(0.001)
                val oldModel = buildPersonalModel("old$round")
                coord.updatePersonalization(oldTouch, CLASSIC, oldModel)

                val newTouch = buildTouchProfile(0.009)
                val newModel = buildPersonalModel("new$round")
                val gate = CountDownLatch(1)
                val done = CountDownLatch(2)
                val builtDec = FakeEngine("dec-$round")
                val builtSug = FakeEngine("sug-$round")

                pool.execute {
                    gate.await()
                    coord.publishIfCurrent(gen, builtDec, builtSug) {}
                    done.countDown()
                }
                pool.execute {
                    gate.await()
                    coord.updatePersonalization(newTouch, CLASSIC, newModel)
                    done.countDown()
                }
                gate.countDown()
                assertTrue(done.await(5, TimeUnit.SECONDS))

                assertSame("Round $round: decoder must hold newest model", newModel, builtDec.personalModel)
                assertSame("Round $round: suggester must hold newest model", newModel, builtSug.personalModel)
                assertSame("Round $round: suggester must hold newest touch calibration", newTouch, builtSug.touchProfile)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun updateLayoutGeometryAppliesToBothDecoderAndSuggesterBeforeAndAfterPublish() {
        val coord = SwipeEngineCoordinator<FakeEngine, FakeEngine>(
            applyUserLists = { _, _, _, _, _ -> },
            applyPersonalization = { _, _, _, _ -> },
            applyGeometry = { dec, sug, geom ->
                dec.geometry = geom
                sug.geometry = geom
            },
        )
        val gen = coord.beginStart {}!!
        val r2Geom = com.fuseki.mcpheekeyboard.ui.KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.MERGE_03_JK)
        val c6Geom = com.fuseki.mcpheekeyboard.ui.KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.MERGE_06)

        // Geometry set before startup completes must be applied to BOTH engines at publish time.
        coord.updateLayoutGeometry(r2Geom)
        val dec = FakeEngine("dec")
        val sug = FakeEngine("sug")
        assertTrue(coord.publishIfCurrent(gen, dec, sug) {})
        assertSame(r2Geom, dec.geometry)
        assertSame(r2Geom, sug.geometry)

        // Live layout switch must update BOTH engines immediately.
        coord.updateLayoutGeometry(c6Geom)
        assertSame(c6Geom, dec.geometry)
        assertSame(c6Geom, sug.geometry)
    }

    @Test
    fun aProfileComesBackWithTheGeometryItWasMeasuredOn() {
        val coord = SwipeEngineCoordinator<FakeEngine, FakeEngine>(
            applyUserLists = { _, _, _, _, _ -> },
            applyPersonalization = { _, sug, touch, _ -> sug.touchProfile = touch },
            applyGeometry = { _, sug, geom -> sug.geometry = geom },
        )
        val gen = coord.beginStart {}!!
        val r2 = com.fuseki.mcpheekeyboard.ui.KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.MERGE_03_JK)
        val measuredOnR2 = buildTouchProfile(0.007)
        coord.updateLayoutGeometry(r2)
        coord.updatePersonalization(measuredOnR2, r2, PersonalTypingModel.EMPTY)
        val sug = FakeEngine("sug")
        assertTrue(coord.publishIfCurrent(gen, FakeEngine("dec"), sug) {})
        assertSame(measuredOnR2, sug.touchProfile)

        // A password field shows the classic layout in place of merged keys.
        coord.updateLayoutGeometry(CLASSIC)
        assertSame(TouchCalibration.EMPTY, sug.touchProfile)
        // Back in an ordinary field, before any reload of the profile.
        coord.updateLayoutGeometry(r2)
        assertSame(measuredOnR2, sug.touchProfile)

        // A profile measured on another geometry never reaches the current one.
        coord.updateTouchCalibration(buildTouchProfile(0.02), CLASSIC)
        assertSame(TouchCalibration.EMPTY, sug.touchProfile)
    }
}
