package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyDef
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Which letters may stand in for a missed Space: those on keys directly above a Space key. */
class SpaceNeighborLettersTest {

    @Test
    fun eachLayoutsSpaceNeighborsAreTheLettersDirectlyAboveItsSpaceKeys() {
        val expected = mapOf(
            // Classic Space runs under z..n; `m` sits right of it, over `.` and Del.
            PrefsStore.QwertyDesign.CLASSIC to "bcnvxz",
            PrefsStore.QwertyDesign.A2_NAV_STRIP to "bcmnvx",
            // C16: `n` and the merged `ml` key sit over Space; `b` is on the middle row's `dfb` key.
            PrefsStore.QwertyDesign.C16_C9_10K to "lmn",
            PrefsStore.QwertyDesign.C16C_ASTRA to "lmn",
            PrefsStore.QwertyDesign.C16X_LOCAL to "bfkoptuy",
            PrefsStore.QwertyDesign.C15R_SPLIT_R to "hkoprtuy",
            PrefsStore.QwertyDesign.Q12_LOCAL to "eflnotu",
            // 16R and Q11 have two letter rows, so Space sits under the upper keys' row.
            PrefsStore.QwertyDesign.C16R_RAISED to "hntuy",
            PrefsStore.QwertyDesign.Q11_VOWEL_ROW to "efgijlotu",
            // Space inside a letter row: R3's one Space, KALQ's two split Space keys.
            PrefsStore.QwertyDesign.R3_SPLIT_QWERTY to "bn",
            PrefsStore.QwertyDesign.R4_KALQ to "bo",
        )
        for ((design, letters) in expected) {
            assertEquals(design.id, letters, KeyboardLayout.computeKeyGeometry(design).spaceNeighbors)
        }
    }

    @Test
    fun enginesStartOnTheClassicLayoutsOwnGeometry() {
        // Same instance, so the swipe decoder's prebuilt templates serve classic users.
        assertSame(KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.CLASSIC), SwipeGeometry.DEFAULT_GEOMETRY)
        assertEquals("bcnvxz", SwipeGeometry.DEFAULT_GEOMETRY.spaceNeighbors)
    }

    /** Letters with a Space key below, from row fractions as they are. */
    private fun letters(rows: List<List<KeyDef>>): String {
        val spans = KeyboardLayout.spaceBelowSpans(rows) { it }
        return (0 until 26).filter { !spans[2 * it].isNaN() }.joinToString("") { ('a' + it).toString() }
    }

    @Test
    fun splitShiftedAndMissingSpaceKeysAndSharedEdges() {
        val letters = listOf(KeyDef("a"), KeyDef("b"), KeyDef("c"), KeyDef("d"))
        fun special(width: Float) = KeyDef("?123", KeyCode.SYMBOLS, width, isSpecial = true)
        fun space(width: Float) = KeyDef(" ", KeyCode.SPACE, width)

        // Split Space: one under `a`, one under `d`.
        assertEquals("ad", letters(listOf(letters, listOf(space(1f), special(2f), space(1f)))))
        // Shifted Space under `b` and `c`; `a` and `d` only share an edge with it.
        assertEquals("bc", letters(listOf(letters, listOf(special(1f), space(2f), special(1f)))))
        // No Space row below the letters.
        assertEquals("", letters(listOf(letters, listOf(special(4f)))))
        // Every letter a merged key represents counts, not only the one it types.
        val merged = listOf(KeyDef("qz", code = 'z'.code, mergedChars = "qz"), KeyDef("e"))
        assertEquals("qz", letters(listOf(merged, listOf(space(1f), special(1f)))))
    }
}
