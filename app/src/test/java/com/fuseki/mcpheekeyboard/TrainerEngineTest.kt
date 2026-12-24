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
    fun missCauseClassifierDistinguishesAllFiveCauses() {
        val astra = PrefsStore.QwertyDesign.COMPACT_16_ASTRA
        val verify: (String) -> Boolean = { it != "xyzzyplugh" }

        assertEquals(
            TrainerEngine.MissCause.EXACT,
            TrainerEngine.classifyOutcome(astra, "hear", "hear", "heae", "hear", listOf("hear", "year"), verify),
        )
        // Same physical merged-key taps on C16A (`yuh` + `qwer` + `aczx` + `qwer`) -> decoder picked 'year' instead of 'hear'
        assertEquals(
            TrainerEngine.MissCause.DECODER_RANKING,
            TrainerEngine.classifyOutcome(astra, "hear", "year", "heae", "year", listOf("year", "hear"), verify),
        )
        // Wrong physical key (tapped 't' instead of 'h/y/u')
        assertEquals(
            TrainerEngine.MissCause.WRONG_KEY,
            TrainerEngine.classifyOutcome(astra, "hear", "tear", "teae", "tear", listOf("tear", "team"), verify),
        )
        // Punctuation/case slip on matching letters
        assertEquals(
            TrainerEngine.MissCause.CONTROL_SLIP,
            TrainerEngine.classifyOutcome(astra, "don't", "dont", "dont", "dont", listOf("dont"), verify),
        )
        // Missing vocabulary target
        assertEquals(
            TrainerEngine.MissCause.MISSING_VOCAB,
            TrainerEngine.classifyOutcome(astra, "xyzzyplugh", "something", "x...", "something", emptyList(), verify),
        )
    }

    @Test
    fun scorecardComputesAbMetricsAndKeyFrictionAccurately() {
        val plan = TrainerEngine.DrillPlan(
            mode = TrainerEngine.DrillMode.AB_TRIAL,
            layoutA = PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
            layoutB = PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R,
            seed = 7L,
            freezeCalibration = true,
            items = listOf(
                TrainerEngine.DrillItem(0, "B1", 0, PrefsStore.QwertyDesign.COMPACT_16_ASTRA, "hear"),
                TrainerEngine.DrillItem(0, "B1", 1, PrefsStore.QwertyDesign.COMPACT_16_ASTRA, "year"),
                TrainerEngine.DrillItem(1, "B2", 2, PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R, "hear"),
                TrainerEngine.DrillItem(1, "B2", 3, PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R, "year"),
            ),
        )
        val outcomes = listOf(
            // A item 0: chip rescued
            TrainerEngine.ItemOutcome(
                item = plan.items[0], typedText = "hear", rawTyped = "heae", top1Candidate = "year",
                offeredCandidates = listOf("year", "hear"), matchedExact = true, top1Matched = false, chipRescued = true,
                cause = TrainerEngine.MissCause.EXACT, rawTaps = 4, expectedTaps = 4,
                backspaceTaps = 0, backspaceRepeats = 0, durationMs = 2_000L, touchedKeyLabels = listOf("yuh", "qwer", "aczx", "qwer"),
            ),
            // A item 1: missed due to wrong key + 1 backspace tap + 2 repeats
            TrainerEngine.ItemOutcome(
                item = plan.items[1], typedText = "tear", rawTyped = "teae", top1Candidate = "tear",
                offeredCandidates = listOf("tear"), matchedExact = false, top1Matched = false, chipRescued = false,
                cause = TrainerEngine.MissCause.WRONG_KEY, rawTaps = 5, expectedTaps = 4,
                backspaceTaps = 1, backspaceRepeats = 2, durationMs = 3_000L, touchedKeyLabels = listOf("t", "qwer"),
            ),
            // B items 2 & 3: both exact top-1
            TrainerEngine.ItemOutcome(
                item = plan.items[2], typedText = "hear", rawTyped = "hear", top1Candidate = "hear",
                offeredCandidates = listOf("hear"), matchedExact = true, top1Matched = true, chipRescued = false,
                cause = TrainerEngine.MissCause.EXACT, rawTaps = 4, expectedTaps = 4,
                backspaceTaps = 0, backspaceRepeats = 0, durationMs = 1_500L, touchedKeyLabels = listOf("yuh", "qwe", "aczx", "r"),
            ),
            TrainerEngine.ItemOutcome(
                item = plan.items[3], typedText = "year", rawTyped = "year", top1Candidate = "year",
                offeredCandidates = listOf("year"), matchedExact = true, top1Matched = true, chipRescued = false,
                cause = TrainerEngine.MissCause.EXACT, rawTaps = 4, expectedTaps = 4,
                backspaceTaps = 0, backspaceRepeats = 0, durationMs = 1_500L, touchedKeyLabels = listOf("yuh", "qwe", "aczx", "r"),
            ),
        )

        val sc = TrainerEngine.computeScorecard("tr_test1", plan, outcomes)
        assertEquals(50.0, sc.layoutAScore.finalWordAccPct, 0.1)
        assertEquals(0.0, sc.layoutAScore.decoderTop1Pct, 0.1)
        assertEquals(50.0, sc.layoutAScore.chipRescuePct, 0.1)
        assertEquals(1, sc.layoutAScore.backspaceTaps)
        assertEquals(2, sc.layoutAScore.backspaceRepeats)

        assertNotNull(sc.layoutBScore)
        assertEquals(100.0, sc.layoutBScore!!.finalWordAccPct, 0.1)
        assertEquals(100.0, sc.layoutBScore!!.decoderTop1Pct, 0.1)
        assertTrue(sc.layoutBScore!!.netWpm > sc.layoutAScore.netWpm)
        assertTrue(sc.keyStats.any { it.keyLabel == "qwer" && it.misses == 1 })
    }

    @Test
    fun liveBridgeDeliversAndUnregistersCleanly() {
        val seen = ArrayList<String>()
        val listener = object : TrainerLiveBridge.Listener {
            override fun onTrainerWordCommitted(event: TrainerLiveBridge.WordTelemetryEvent) {
                seen.add(event.committedText)
            }
        }
        TrainerLiveBridge.register(listener)
        TrainerLiveBridge.publishWordCommitted(
            TrainerLiveBridge.WordTelemetryEvent(
                runId = "tr_1",
                layoutId = PrefsStore.QwertyDesign.COMPACT_16_ASTRA.id,
                rawTyped = "heae",
                committedText = "hear",
                top1Candidate = "hear",
                offeredCandidates = listOf("hear", "year"),
                chipRescued = false,
                rawTaps = 4,
                backspaceTaps = 0,
                backspaceRepeats = 0,
                touchedKeyLabels = listOf("yuh", "qwer", "aczx", "qwer"),
            ),
        )
        TrainerLiveBridge.unregister(listener)
        TrainerLiveBridge.publishWordCommitted(
            TrainerLiveBridge.WordTelemetryEvent(
                runId = "tr_1",
                layoutId = PrefsStore.QwertyDesign.COMPACT_16_ASTRA.id,
                rawTyped = "heae",
                committedText = "year",
                top1Candidate = "year",
                offeredCandidates = listOf("year"),
                chipRescued = false,
                rawTaps = 4,
                backspaceTaps = 0,
                backspaceRepeats = 0,
                touchedKeyLabels = emptyList(),
            ),
        )
        assertEquals(listOf("hear"), seen)
    }
}
