package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.TapSurvivalTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which taps survive a finished word, on keys that type one letter and on merged keys. */
class TapSurvivalTrackerTest {

    private fun TapSurvivalTracker.taps(vararg keys: Pair<Char, String>): List<Int> =
        keys.map { (ch, letters) -> recordCharTap(ch, letters) }

    private fun TapSurvivalTracker.SurvivalUpdate.assertKept(tokens: List<Int>) {
        assertEquals(tokens, keptTokens)
        assertTrue(failedTokens.isEmpty())
    }

    private fun TapSurvivalTracker.SurvivalUpdate.assertFailed(tokens: List<Int>) {
        assertTrue(keptTokens.isEmpty())
        assertEquals(tokens, failedTokens)
    }

    @Test
    fun aMergedKeyTapHitsWhenTheFinalWordHasAnyOfThatKeysLetters() {
        val tracker = TapSurvivalTracker()
        // C16 Astra: one key types q·w·e·r and emits `e`, so "we" is typed as "ee".
        val ee = tracker.taps('e' to "qwer", 'e' to "qwer")
        tracker.onWordFinalized(typedWord = "ee", finalWord = "we", isAutoCorrect = true).assertKept(ee)

        // An accepted suggestion may also finish the word: "ho" on y·u·h and o·k·p becomes "you".
        val ho = tracker.taps('h' to "yuh", 'o' to "okp")
        tracker.onWordFinalized(typedWord = "ho", finalWord = "you", isAutoCorrect = false).assertKept(ho)

        // Shifted taps and a capitalized final word compare in lowercase.
        val capital = tracker.taps('E' to "QWER", 'e' to "qwer")
        tracker.onWordFinalized(typedWord = "Ee", finalWord = "We", isAutoCorrect = true).assertKept(capital)
    }

    @Test
    fun aMergedKeyTapMissesWhenTheFinalLetterIsOnAnotherKey() {
        val tracker = TapSurvivalTracker()
        val ee = tracker.taps('e' to "qwer", 'e' to "qwer")
        tracker.onWordFinalized(typedWord = "ee", finalWord = "as", isAutoCorrect = true).assertFailed(ee)

        // One missed key fails the word's taps, as on a layout without merged keys.
        val te = tracker.taps('t' to "t", 'e' to "qwer")
        tracker.onWordFinalized(typedWord = "te", finalWord = "to", isAutoCorrect = true).assertFailed(te)
    }

    @Test
    fun anAutoCorrectionThatLengthensTheWordFailsItsTapsOnMergedKeysToo() {
        val tracker = TapSurvivalTracker()
        val ee = tracker.taps('e' to "qwer", 'e' to "qwer")
        tracker.onWordFinalized(typedWord = "ee", finalWord = "were", isAutoCorrect = true).assertFailed(ee)
    }

    @Test
    fun keysWithOneLetterKeepTheExactLetterRule() {
        val tracker = TapSurvivalTracker()
        val teh = tracker.taps('t' to "t", 'e' to "e", 'h' to "h")
        tracker.onWordFinalized(typedWord = "teh", finalWord = "the", isAutoCorrect = true).assertFailed(teh)

        val th = tracker.taps('t' to "t", 'h' to "h")
        tracker.onWordFinalized(typedWord = "th", finalWord = "thought", isAutoCorrect = false).assertKept(th)

        val the = tracker.taps('t' to "t", 'h' to "h", 'e' to "e")
        tracker.onWordFinalized(typedWord = "the", finalWord = "the", isAutoCorrect = true).assertKept(the)
    }

    @Test
    fun keyLettersCountOnlyWhenTheTrackedTapsTypedTheWholeWord() {
        val tracker = TapSurvivalTracker()
        // The word's first letter was there before these taps, so no tap can be matched to a position.
        val oneTap = tracker.taps('e' to "qwer")
        tracker.onWordFinalized(typedWord = "ee", finalWord = "we", isAutoCorrect = true).assertFailed(oneTap)

        // An unchanged word still keeps its taps.
        val again = tracker.taps('e' to "qwer")
        tracker.onWordFinalized(typedWord = "ee", finalWord = "ee", isAutoCorrect = true).assertKept(again)
    }

    @Test
    fun aBackspacedTapLeavesTheRemainingTapsMatchedToTheirLetters() {
        val tracker = TapSurvivalTracker()
        val first = tracker.recordCharTap('e', "qwer")
        val slip = tracker.recordCharTap('t', "t")
        assertEquals(slip, tracker.onSingleBackspace())
        val second = tracker.recordCharTap('e', "qwer")
        tracker.onWordFinalized(typedWord = "ee", finalWord = "we", isAutoCorrect = true).assertKept(listOf(first, second))
    }
}
