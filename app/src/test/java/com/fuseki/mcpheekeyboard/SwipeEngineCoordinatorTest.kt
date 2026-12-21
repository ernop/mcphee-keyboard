package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.swipe.SwipeEngineCoordinator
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

    private fun buildTouchProfile(dx: Float): TouchCalibration.Profile =
        TouchCalibration.Profile(
            byLetter = mapOf(
                'a' to TouchCalibration.KeyCalibration(
                    ch = 'a',
                    sampleCount = 40,
                    biasX = dx,
                    biasY = 0f,
                    stdX = 0.28f,
                    widthWeight = 1.0f,
                ),
            ),
            totalSamples = 40,
            calibratedKeys = 1,
        )

    private fun buildPersonalModel(word: String): PersonalTypingModel =
        PersonalTypingModel.Builder(isVerifiedWord = { true }).apply {
            repeat(5) { addSessionText(word) }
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
        val touch1 = buildTouchProfile(0.05f)
        val model1 = buildPersonalModel("alpha")
        coord.updateUserLists(listOf("McPhee"), listOf("teh"), listOf("Zhiwei"))
        coord.updatePersonalization(touch1, CLASSIC, model1)
        coord.updateCustomWords(listOf("McPhee", "Fuseki"))

        val touch2 = buildTouchProfile(0.12f)
        val model2 = buildPersonalModel("beta")
        coord.updatePersonalization(touch2, CLASSIC, model2)

        val builtDec = FakeEngine("dec-1")
        val builtSug = FakeEngine("sug-1")
        var publishedCallbackRan = false
        assertTrue(coord.publishIfCurrent(gen!!, builtDec, builtSug) { publishedCallbackRan = true })
        assertTrue(publishedCallbackRan)
        assertSame(builtDec, coord.decoderOrNull())
        assertSame(builtSug, coord.suggesterOrNull())

        // Published instances must carry the latest updates (never clobbered by older snapshots)
        // and updateCustomWords must preserve pendingIgnoredWords and pendingContactNames.
        assertEquals(listOf("McPhee", "Fuseki"), builtDec.customWords)
        assertEquals(listOf("McPhee", "Fuseki"), builtSug.customWords)
        assertEquals(listOf("teh"), builtSug.ignoredWords)
        assertEquals(listOf("Zhiwei"), builtDec.contactNames)
        assertEquals(listOf("Zhiwei"), builtSug.contactNames)
        assertSame(touch2, builtSug.touchProfile)
        assertSame(model2, builtDec.personalModel)
        assertSame(model2, builtSug.personalModel)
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
                val oldTouch = buildTouchProfile(0.01f)
                val oldModel = buildPersonalModel("old$round")
                coord.updatePersonalization(oldTouch, CLASSIC, oldModel)

                val newTouch = buildTouchProfile(0.09f)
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
        val r2Geom = com.fuseki.mcpheekeyboard.ui.KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.R2_MERGED_QWERTY)
        val c3Geom = com.fuseki.mcpheekeyboard.ui.KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.C3_COMB_3)

        // Geometry set before startup completes must be applied to BOTH engines at publish time.
        coord.updateLayoutGeometry(r2Geom)
        val dec = FakeEngine("dec")
        val sug = FakeEngine("sug")
        assertTrue(coord.publishIfCurrent(gen, dec, sug) {})
        assertSame(r2Geom, dec.geometry)
        assertSame(r2Geom, sug.geometry)

        // Live layout switch must update BOTH engines immediately.
        coord.updateLayoutGeometry(c3Geom)
        assertSame(c3Geom, dec.geometry)
        assertSame(c3Geom, sug.geometry)
    }

    @Test
    fun aProfileComesBackWithTheGeometryItWasMeasuredOn() {
        val coord = SwipeEngineCoordinator<FakeEngine, FakeEngine>(
            applyUserLists = { _, _, _, _, _ -> },
            applyPersonalization = { _, sug, touch, _ -> sug.touchProfile = touch },
            applyGeometry = { _, sug, geom -> sug.geometry = geom },
        )
        val gen = coord.beginStart {}!!
        val r2 = com.fuseki.mcpheekeyboard.ui.KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.R2_MERGED_QWERTY)
        val measuredOnR2 = buildTouchProfile(0.07f)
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
        coord.updateTouchCalibration(buildTouchProfile(0.2f), CLASSIC)
        assertSame(TouchCalibration.EMPTY, sug.touchProfile)
    }
}
