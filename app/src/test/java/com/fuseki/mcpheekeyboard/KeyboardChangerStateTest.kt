package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.KeyboardChangerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardChangerStateTest {

    @Test
    fun everyDesignHasUniqueCompactChipCodeAccurateLetterKeyCountAndCleanSummary() {
        val all = KeyboardChangerState.orderedDesigns()
        assertEquals(21, all.size)
        val codes = all.map { it.chipCode }
        assertEquals("chipCode must be unique per layout", all.size, codes.toSet().size)
        for (d in all) {
            assertTrue("chipCode too wide for side toggle: ${d.chipCode}", d.chipCode.length in 2..4)
            assertTrue("shortLabel blank for ${d.id}", d.shortLabel.isNotBlank())
            assertTrue("summary blank for ${d.id}", d.summary.isNotBlank())
            val spec = KeyboardChangerState.geometrySpec(d)
            assertEquals("Declared letterKeyCount must match KeyboardLayout for ${d.id}", spec.letterKeyCount, d.letterKeyCount)
            if (d.chipCode.startsWith("C")) {
                val n = Regex("^C(\\d+)").find(d.chipCode)!!.groupValues[1].toInt()
                assertEquals(
                    "Naming invariant C<N> must equal 26 - letterKeyCount for ${d.id} (${d.chipCode})",
                    26 - d.letterKeyCount,
                    n,
                )
            }
        }
    }

    @Test
    fun tiersAndLineageAccountForAll19CanonicalAnd41HistoricalLayouts() {
        val active = KeyboardChangerState.activeDesigns()
        val lab = KeyboardChangerState.labDesigns()
        assertEquals(8, active.size)
        assertEquals(13, lab.size)
        assertEquals(PrefsStore.QwertyDesign.entries.size, active.size + lab.size)
        assertTrue((active.toSet() intersect lab.toSet()).isEmpty())

        val lineage = PrefsStore.LayoutLineage.allEntries()
        assertEquals("All 41 historical layout IDs must be tracked in lineage", 41, lineage.size)
        assertEquals(19, PrefsStore.LayoutLineage.LEGACY_TO_CANONICAL.size)
        assertEquals(22, PrefsStore.LayoutLineage.RETIRED_IDS.size)
        for ((oldId, newId) in PrefsStore.LayoutLineage.LEGACY_TO_CANONICAL) {
            val resolved = PrefsStore.QwertyDesign.findByIdOrNull(oldId)
            assertEquals("Legacy ID $oldId must resolve to $newId", newId, resolved?.id)
        }
        for (retiredId in PrefsStore.LayoutLineage.RETIRED_IDS) {
            assertNull("Retired ID $retiredId must not silently match a canonical design", PrefsStore.QwertyDesign.findByIdOrNull(retiredId))
        }
    }

    @Test
    fun stepDesignWrapsCleanlyForwardAndBackward() {
        val all = KeyboardChangerState.orderedDesigns()
        assertEquals(all.last(), KeyboardChangerState.stepDesign(all.first(), -1))
        assertEquals(all.first(), KeyboardChangerState.stepDesign(all.last(), +1))
        assertEquals(
            PrefsStore.QwertyDesign.COMPACT_15_ARC,
            KeyboardChangerState.stepDesign(PrefsStore.QwertyDesign.COMPACT_16_ASTRA, +1),
        )
        assertEquals(
            PrefsStore.QwertyDesign.ULTRA_18,
            KeyboardChangerState.stepDesign(PrefsStore.QwertyDesign.ERGO_PERSONAL, -1),
        )
        assertEquals(all.first(), KeyboardChangerState.stepDesign(all.first(), all.size))
        assertEquals(all.first(), KeyboardChangerState.stepDesign(all.first(), -all.size))
    }

    @Test
    fun swapTargetAndDockDesignsBehaveCleanly() {
        assertNull(KeyboardChangerState.swapTargetFor(PrefsStore.QwertyDesign.QWERTY_INVERTED, null))
        assertNull(
            KeyboardChangerState.swapTargetFor(
                PrefsStore.QwertyDesign.MERGE_03_JK,
                PrefsStore.QwertyDesign.MERGE_03_JK,
            ),
        )
        assertEquals(
            PrefsStore.QwertyDesign.QWERTY_INVERTED,
            KeyboardChangerState.swapTargetFor(
                PrefsStore.QwertyDesign.ERGO_PERSONAL,
                PrefsStore.QwertyDesign.QWERTY_INVERTED,
            ),
        )

        val snap = KeyboardChangerState.Snapshot(
            design = PrefsStore.QwertyDesign.ERGO_PERSONAL,
            previousDesign = PrefsStore.QwertyDesign.MERGE_03_JK,
            heightPreset = PrefsStore.HeightPreset.TALL,
            numberRowEnabled = true,
            touchAdaptMode = PrefsStore.TouchAdaptMode.VISIBLE,
            lettersFollow = false,
            slideTypingEnabled = true,
            autoCorrectEnabled = true,
            autoCapEnabled = true,
            hapticsEnabled = true,
            pinnedDesigns = KeyboardChangerState.activeDesigns(),
        )
        assertEquals(PrefsStore.QwertyDesign.MERGE_03_JK, snap.swapTarget)
        assertTrue("Unpinned active Lab design must appear in dockDesigns", PrefsStore.QwertyDesign.ERGO_PERSONAL in snap.dockDesigns)
        assertEquals(9, snap.dockDesigns.size)
    }

    @Test
    fun headerSummaryReflectsTierAndSwipeCapabilityHonestly() {
        val es = KeyboardChangerState.headerSummary(
            PrefsStore.QwertyDesign.ERGO_PERSONAL,
            slideTypingEnabled = true,
        )
        assertTrue("Expected Tap on ES, got: $es", es.contains("Tap"))
        assertTrue("Expected Lab tag on ES, got: $es", es.contains("Lab"))

        val c16aOn = KeyboardChangerState.headerSummary(
            PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
            slideTypingEnabled = true,
        )
        assertTrue("Expected Swipe on C16A, got: $c16aOn", c16aOn.contains("Swipe"))

        val c16aOff = KeyboardChangerState.headerSummary(
            PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
            slideTypingEnabled = false,
        )
        assertTrue("Expected No Swipe on C16A, got: $c16aOff", c16aOff.contains("No Swipe"))
    }
}
