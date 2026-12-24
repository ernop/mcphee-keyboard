package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.trainer.TrainerEngine
import com.fuseki.mcpheekeyboard.trainer.TrainerLiveBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TrainerEngineTest {

    @Test
    fun privateImeOptionsRoundTripAndRejectForeignPackages() {
        val ownPkg = "com.fuseki.mcpheekeyboard"
        val raw = TrainerEngine.formatPrivateImeOptions(
            runId = "tr_abc12345",
            design = PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R,
            freezeCalibration = true,
        )
        val parsed = TrainerEngine.parsePrivateImeOptions(raw, callerPackage = ownPkg, ownPackage = ownPkg)
        assertNotNull(parsed)
        assertEquals("tr_abc12345", parsed!!.runId)
        assertEquals(PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R, parsed.design)
        assertTrue(parsed.freezeCalibration)

        // Foreign packages must NEVER be allowed to override layout or calibration.
        assertNull(TrainerEngine.parsePrivateImeOptions(raw, callerPackage = "com.other.app", ownPackage = ownPkg))
        assertNull(TrainerEngine.parsePrivateImeOptions(raw, callerPackage = null, ownPackage = ownPkg))
        assertNull(TrainerEngine.parsePrivateImeOptions("mcphee.drill=bad id!;layout=compact_16_astra", callerPackage = ownPkg, ownPackage = ownPkg))
        assertNull(TrainerEngine.parsePrivateImeOptions("mcphee.drill=tr_valid;layout=nonexistent_layout", callerPackage = ownPkg, ownPackage = ownPkg))
    }

    @Test
    fun collisionLabDerivesGenuinePhysicalCollisionsForMergedLayoutsAndContrastsWithQwerty() {
        val lexLines = TestLexiconAssets.en30kText.lineSequence().toList()

        for (design in listOf(
            PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
            PrefsStore.QwertyDesign.COMPACT_16_LOCAL,
            PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R,
            PrefsStore.QwertyDesign.COMPACT_14_LOCAL,
        )) {
            val res = TrainerEngine.findLayoutCollisions(design, lexLines.asSequence())
            assertTrue("$design must report merged collisions", res.hasMergedCollisions)
            assertTrue("$design should find >= 12 real collision groups, got ${res.groups.size}", res.groups.size >= 12)
            val pmap = TrainerEngine.charToPrimaryKeyMap(design)
            for (g in res.groups) {
                assertTrue("$design group ${g.signature} needs >=2 words", g.words.size >= 2)
                for (w in g.words) {
                    assertEquals(
                        "$design word '$w' must truly share physical signature ${g.signature}",
                        g.signature,
                        TrainerEngine.physicalSignature(w, pmap),
                    )
                }
            }
        }

        // 26-key QWERTY has zero merged keys and reports hasMergedCollisions = false honestly.
        val qwRes = TrainerEngine.findLayoutCollisions(PrefsStore.QwertyDesign.QWERTY_CLASSIC, lexLines.asSequence())
        assertFalse(qwRes.hasMergedCollisions)
        assertTrue(qwRes.groups.isNotEmpty())
    }

    @Test
    fun theCollisionLabReadsAWordListThatIsInTheApp() {
        val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val screen = File(root, "java/com/fuseki/mcpheekeyboard/trainer/KeyboardTrainerActivity.kt").readText()
        val path = Regex("""readText\("([^"]+)"\)""").findAll(screen).single().groupValues[1]
        val lines = File(root, "assets/mcphee/$path").readText().lineSequence()
        val plan = TrainerEngine.buildDrillPlan(
            TrainerEngine.DrillMode.COLLISION_LAB, PrefsStore.QwertyDesign.COMPACT_16_ASTRA, seed = 3L, lexiconLines = lines,
        )
        assertEquals(24, plan.items.size)
    }

    @Test
    fun abTrialIsCounterbalancedWithMatchedHalvesAndFrozenCalibration() {
        val plan = TrainerEngine.buildDrillPlan(
            mode = TrainerEngine.DrillMode.AB_TRIAL,
            layoutA = PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
            layoutB = PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R,
            seed = 42L,
        )
        assertTrue("A/B trial must freeze calibration", plan.freezeCalibration)
        assertEquals(48, plan.items.size)
        val b0 = plan.items.filter { it.blockIndex == 0 }
        val b1 = plan.items.filter { it.blockIndex == 1 }
        val b2 = plan.items.filter { it.blockIndex == 2 }
        val b3 = plan.items.filter { it.blockIndex == 3 }
        assertEquals(12, b0.size)
        assertEquals(12, b1.size)
        assertEquals(12, b2.size)
        assertEquals(12, b3.size)

        // Counterbalanced order: A/H1 -> B/H2 -> B/H1 -> A/H2
        assertTrue(b0.all { it.design == PrefsStore.QwertyDesign.COMPACT_16_ASTRA })
        assertTrue(b1.all { it.design == PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R })
        assertTrue(b2.all { it.design == PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R })
        assertTrue(b3.all { it.design == PrefsStore.QwertyDesign.COMPACT_16_ASTRA })

        assertEquals(b0.map { it.target }, b2.map { it.target })
        assertEquals(b1.map { it.target }, b3.map { it.target })
        assertTrue((b0.map { it.target }.toSet() intersect b1.map { it.target }.toSet()).isEmpty())
        assertEquals(
            "H1 and H2 must have matched total character length",
            b0.sumOf { it.target.length },
            b1.sumOf { it.target.length },
        )
    }

    @Test
    fun missCauseClassifierDistinguishesEveryCause() {
        val astra = PrefsStore.QwertyDesign.COMPACT_16_ASTRA
        val verify: (String) -> Boolean = { it != "xyzzyplugh" }
        fun cause(target: String, typed: String, raw: String, offered: List<String> = emptyList()) =
            TrainerEngine.classifyOutcome(astra, target, typed, raw, offered, verify)

        assertEquals(TrainerEngine.MissCause.EXACT, cause("hear", "hear", "heae", listOf("hear", "year")))
        // Same physical merged-key taps on C16A (`yuh` + `qwer` + `aczx` + `qwer`) -> decoder picked 'year' instead of 'hear'
        assertEquals(TrainerEngine.MissCause.DECODER_RANKING, cause("hear", "year", "heae", listOf("year", "hear")))
        // The same mistake in a word with punctuation is still the decoder's.
        assertEquals(TrainerEngine.MissCause.DECODER_RANKING, cause("hear.", "year.", "heae"))
        // Wrong physical key (tapped 't' instead of 'h/y/u')
        assertEquals(TrainerEngine.MissCause.WRONG_KEY, cause("hear", "tear", "teae", listOf("tear", "team")))
        // Punctuation/case slip on matching letters
        assertEquals(TrainerEngine.MissCause.CONTROL_SLIP, cause("don't", "dont", "dont", listOf("dont")))
        assertEquals(TrainerEngine.MissCause.MISSING_VOCAB, cause("xyzzyplugh", "something", "x"))
        assertEquals(TrainerEngine.MissCause.SKIPPED, cause("hear", "", ""))
    }

    @Test
    fun liveBridgeDeliversAndUnregistersCleanly() {
        val seen = ArrayList<String>()
        val listener = object : TrainerLiveBridge.Listener {
            override fun onTrainerKey(key: TrainerLiveBridge.KeyInput) {
                seen.add(key.text)
            }

            override fun onTrainerWord(word: TrainerLiveBridge.FinishedWord) {
                seen.add(word.committedText)
            }

            override fun onTrainerReplacement(change: TrainerLiveBridge.ReplacedWord) {
                seen.add(change.to)
            }
        }
        val key = TrainerLiveBridge.KeyInput("tr_1", "compact_16_astra", 'h'.code, "h", repeatIndex = 0, downMs = 1L)
        val word = TrainerLiveBridge.FinishedWord("tr_1", "compact_16_astra", "heae", "hear", "hear", listOf("hear", "year"), null)
        val change = TrainerLiveBridge.ReplacedWord("tr_1", "compact_16_astra", "hear", "year", tapMs = 2L)
        fun publishAll() {
            TrainerLiveBridge.publishKey(key)
            TrainerLiveBridge.publishWord(word)
            TrainerLiveBridge.publishReplacement(change)
        }
        TrainerLiveBridge.register(listener)
        publishAll()
        TrainerLiveBridge.unregister(listener)
        publishAll()
        assertEquals(listOf("h", "hear", "year"), seen)
    }
}
