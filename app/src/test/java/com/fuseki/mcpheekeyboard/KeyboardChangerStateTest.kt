package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.KeyboardChangerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardChangerStateTest {

    @Test
    fun everyDesignHasUniqueCompactChipCodeAndSummary() {
        val all = KeyboardChangerState.orderedDesigns()
        assertEquals(41, all.size)
        val codes = all.map { it.chipCode }
        assertEquals("chipCode must be unique per layout", all.size, codes.toSet().size)
        for (d in all) {
            assertTrue("chipCode too wide for side toggle: ${d.chipCode}", d.chipCode.length in 2..3)
            assertTrue("shortLabel blank for ${d.id}", d.shortLabel.isNotBlank())
            assertTrue("summary blank for ${d.id}", d.summary.isNotBlank())
        }
    }

    @Test
    fun designGroupsPartitionAllEntriesWithoutOverlap() {
        val (combinable, experimental, standard) = KeyboardChangerState.designTiers()
        assertEquals(
            listOf(
                PrefsStore.QwertyDesign.C1_COMB_1,
                PrefsStore.QwertyDesign.C2_COMB_2,
                PrefsStore.QwertyDesign.C3_COMB_3,
                PrefsStore.QwertyDesign.C3S_RARE_SUPER,
                PrefsStore.QwertyDesign.C4_COMB_4,
                PrefsStore.QwertyDesign.C6_COMB_6,
                PrefsStore.QwertyDesign.C8_COMB_8,
                PrefsStore.QwertyDesign.C9_SUPER_NAV,
                PrefsStore.QwertyDesign.C10_C9_6COL,
                PrefsStore.QwertyDesign.C11_C9_6COL_15K,
                PrefsStore.QwertyDesign.C12_C9_6COL_14K,
                PrefsStore.QwertyDesign.C13_C9_5COL_13K,
                PrefsStore.QwertyDesign.C14_C9_5COL_12K,
                PrefsStore.QwertyDesign.C15_C9_4COL_10K,
                PrefsStore.QwertyDesign.C16_C9_10K,
                PrefsStore.QwertyDesign.C16_ASTRA_C,
                PrefsStore.QwertyDesign.C16B_CENTERED,
                PrefsStore.QwertyDesign.C16C_ASTRA,
                PrefsStore.QwertyDesign.C16D_DOWN,
                PrefsStore.QwertyDesign.C16L_LOW,
                PrefsStore.QwertyDesign.L10_LOW_DECK,
                PrefsStore.QwertyDesign.K12_VOWEL_SPLIT,
                PrefsStore.QwertyDesign.C16X_LOCAL,
                PrefsStore.QwertyDesign.C15R_SPLIT_R,
                PrefsStore.QwertyDesign.Q12_LOCAL,
                PrefsStore.QwertyDesign.C16R_RAISED,
                PrefsStore.QwertyDesign.Q11_VOWEL_ROW,
                PrefsStore.QwertyDesign.C17_C9_9K,
                PrefsStore.QwertyDesign.C18_C9_8K,
                PrefsStore.QwertyDesign.C19_C9_7K,
                PrefsStore.QwertyDesign.C20_C9_6K,
                PrefsStore.QwertyDesign.C21_C9_5K,
            ),
            combinable,
        )
        assertEquals(
            listOf(
                PrefsStore.QwertyDesign.R1_BIG8_QUASI,
                PrefsStore.QwertyDesign.R2_MERGED_QWERTY,
                PrefsStore.QwertyDesign.R3_SPLIT_QWERTY,
                PrefsStore.QwertyDesign.R4_KALQ,
                PrefsStore.QwertyDesign.R5_ERNEST_SPLIT,
            ),
            experimental,
        )
        assertEquals(
            listOf(
                PrefsStore.QwertyDesign.A1_INVERTED_T,
                PrefsStore.QwertyDesign.A2_NAV_STRIP,
                PrefsStore.QwertyDesign.A3_ONE_HANDED,
                PrefsStore.QwertyDesign.CLASSIC,
            ),
            standard,
        )
        assertEquals(PrefsStore.QwertyDesign.entries.size, combinable.size + experimental.size + standard.size)
    }

    @Test
    fun stepDesignWrapsCleanlyForwardAndBackward() {
        val all = KeyboardChangerState.orderedDesigns()
        assertEquals(all.last(), KeyboardChangerState.stepDesign(all.first(), -1))
        assertEquals(all.first(), KeyboardChangerState.stepDesign(all.last(), +1))
        assertEquals(PrefsStore.QwertyDesign.R2_MERGED_QWERTY, KeyboardChangerState.stepDesign(PrefsStore.QwertyDesign.R1_BIG8_QUASI, +1))
        assertEquals(PrefsStore.QwertyDesign.R4_KALQ, KeyboardChangerState.stepDesign(PrefsStore.QwertyDesign.R5_ERNEST_SPLIT, -1))
        assertEquals(all.first(), KeyboardChangerState.stepDesign(all.first(), all.size))
        assertEquals(all.first(), KeyboardChangerState.stepDesign(all.first(), -all.size))
    }

    @Test
    fun swapTargetOnlyEnabledWhenPreviousDiffersFromCurrent() {
        assertNull(KeyboardChangerState.swapTargetFor(PrefsStore.QwertyDesign.A1_INVERTED_T, null))
        assertNull(
            KeyboardChangerState.swapTargetFor(
                PrefsStore.QwertyDesign.R2_MERGED_QWERTY,
                PrefsStore.QwertyDesign.R2_MERGED_QWERTY,
            ),
        )
        assertEquals(
            PrefsStore.QwertyDesign.A1_INVERTED_T,
            KeyboardChangerState.swapTargetFor(
                PrefsStore.QwertyDesign.R5_ERNEST_SPLIT,
                PrefsStore.QwertyDesign.A1_INVERTED_T,
            ),
        )

        val snap = KeyboardChangerState.Snapshot(
            design = PrefsStore.QwertyDesign.R5_ERNEST_SPLIT,
            previousDesign = PrefsStore.QwertyDesign.R2_MERGED_QWERTY,
            heightPreset = PrefsStore.HeightPreset.TALL,
            numberRowEnabled = true,
            touchAdaptMode = PrefsStore.TouchAdaptMode.VISIBLE,
            slideTypingEnabled = true,
            autoCorrectEnabled = true,
            autoCapEnabled = true,
            hapticsEnabled = true,
        )
        assertEquals(PrefsStore.QwertyDesign.R2_MERGED_QWERTY, snap.swapTarget)
    }

    @Test
    fun headerSummaryReflectsSwipeCapabilityHonestly() {
        val r5 = KeyboardChangerState.headerSummary(
            PrefsStore.QwertyDesign.R5_ERNEST_SPLIT,
            slideTypingEnabled = true,
        )
        assertTrue("Expected Tap-only on R5, got: $r5", r5.contains("Tap-only"))
        assertTrue("Expected position 37/41, got: $r5", r5.contains("(37/41)"))

        val r2On = KeyboardChangerState.headerSummary(
            PrefsStore.QwertyDesign.R2_MERGED_QWERTY,
            slideTypingEnabled = true,
        )
        assertTrue("Expected Swipe ON on R2, got: $r2On", r2On.contains("Swipe ON"))

        val r2Off = KeyboardChangerState.headerSummary(
            PrefsStore.QwertyDesign.R2_MERGED_QWERTY,
            slideTypingEnabled = false,
        )
        assertTrue("Expected Swipe OFF on R2, got: $r2Off", r2Off.contains("Swipe OFF"))
    }
}
