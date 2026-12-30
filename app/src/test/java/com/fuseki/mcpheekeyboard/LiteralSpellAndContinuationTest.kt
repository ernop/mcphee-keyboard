package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.mcphee.LiteralChoiceTracker
import com.fuseki.mcpheekeyboard.mcphee.LiteralQwertySession
import com.fuseki.mcpheekeyboard.mcphee.WordEnd
import com.fuseki.mcpheekeyboard.suggest.FieldTyping
import com.fuseki.mcpheekeyboard.suggest.LetterInputOrigin
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordRules
import com.fuseki.mcpheekeyboard.swipe.LexiconFilter
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteralSpellAndContinuationTest {

    @Test
    fun literalQwertySessionCoversEmptyMidWordToggleBackspaceAndCapsLock() {
        val s = LiteralQwertySession()
        assertFalse(s.isBoardActive)
        assertFalse(s.isLiteralWhileTyping)
        assertFalse(s.isLiteralAtBoundary)

        // 1. Enter on empty word -> ARMED; toggle off before typing -> cancel (no lingering lock)
        s.enter(PrefsStore.QwertyDesign.COMPACT_16_ASTRA, hasActiveWord = false, operationId = "lq1", nowMonoMs = 100L)
        assertEquals(LiteralQwertySession.State.ARMED, s.state)
        assertTrue(s.isBoardActive)
        assertTrue(s.isLiteralWhileTyping)
        val cancel = s.exitByToggle()
        assertEquals("cancel", cancel?.action)
        assertFalse(s.isBoardActive)
        assertFalse(s.isLiteralWhileTyping)

        // 2. Enter on empty -> type letter -> ACTIVE -> Backspace to empty -> ARMED -> type -> toggle off mid-word keeps token locked until boundary
        s.enter(PrefsStore.QwertyDesign.COMPACT_16_ASTRA, hasActiveWord = false, operationId = "lq2", nowMonoMs = 200L)
        s.onLetterTyped(inCapsLockOnMergedBoard = false)
        assertEquals(LiteralQwertySession.State.ACTIVE, s.state)
        s.onBackspace(activeWordNowEmpty = true)
        assertEquals(LiteralQwertySession.State.ARMED, s.state)
        s.onLetterTyped(inCapsLockOnMergedBoard = false)
        assertEquals(LiteralQwertySession.State.ACTIVE, s.state)
        val midExit = s.exitByToggle()
        assertEquals("exit_toggle", midExit?.action)
        assertFalse(s.isBoardActive)
        assertTrue("literal intent must survive manual toggle mid-word until word ends", s.isLiteralWhileTyping)
        assertNull(s.onWordBoundaryCommitted()) // board already exited, clears lock
        assertFalse(s.isLiteralWhileTyping)

        // 3. Mid-word enter -> ACTIVE -> boundary commit emits exit_boundary
        s.enter(PrefsStore.QwertyDesign.COMPACT_16_ASTRA, hasActiveWord = true, operationId = "lq3", nowMonoMs = 300L)
        assertEquals(LiteralQwertySession.State.ACTIVE, s.state)
        s.onLetterTyped(inCapsLockOnMergedBoard = false)
        val bnd = s.onWordBoundaryCommitted()
        assertEquals("exit_boundary", bnd?.action)
        assertEquals("lq3", bnd?.entryOperationId)
        assertFalse(s.isBoardActive)
        assertFalse(s.isLiteralAtBoundary)

        // 4. Caps Lock on merged board keeps composing non-literal, locks boundary verbatim
        s.onLetterTyped(inCapsLockOnMergedBoard = true)
        assertFalse(s.isLiteralWhileTyping)
        assertTrue(s.isLiteralAtBoundary)
        s.onWordBoundaryCommitted()
        assertFalse(s.isLiteralAtBoundary)
    }

    @Test
    fun literalChoiceTrackerAttributesRemovedReplacedRetainedAndUnknown() {
        val tracker = LiteralChoiceTracker()
        tracker.recordLetter('a', "lc1", "literal_flick")
        tracker.recordLetter('d', null, null)
        tracker.recordLetter('b', "lc2", "literal_qwerty")

        // Delete last char -> only lc2 removed
        val del = tracker.onSingleBackspace(applied = true)
        assertEquals(LiteralChoiceTracker.ChoiceOutcome("removed", "lc2", "literal_qwerty"), del)

        // Retype 'b' as lc3 and finalize as "adb" -> lc1 and lc3 retained
        tracker.recordLetter('b', "lc3", "long_press")
        val kept = tracker.onWordFinalized(applied = true, finalWord = "adb")
        assertEquals(
            listOf(
                LiteralChoiceTracker.ChoiceOutcome("retained", "lc1", "literal_flick"),
                LiteralChoiceTracker.ChoiceOutcome("retained", "lc3", "long_press"),
            ),
            kept,
        )

        // Replaced word -> replaced
        tracker.recordLetter('x', "lc4", "literal_flick")
        val rep = tracker.onWordFinalized(applied = true, finalWord = "z")
        assertEquals(listOf(LiteralChoiceTracker.ChoiceOutcome("replaced", "lc4", "literal_flick")), rep)

        // External move drops attribution cleanly without emitting false counts
        tracker.recordLetter('q', "lc5", "literal_flick")
        tracker.clearUnknown()
        assertTrue(tracker.onWordFinalized(applied = true, finalWord = "q").isEmpty())
    }

    @Test
    fun rustJniHonorsLiteralFlagContinuationAdviceAndMergedVarlenTailSplits() {
        val suggester = TapWordSuggester.fromAssets(
            en30kText = "the\nmap\nthem\ngame\nplayer\nplay\nplaying\nplanet\nplant\nhello\nworld\n",
            bigramsText = "",
            lexiconFilter = LexiconFilter.UNFILTERED,
            rule = TestLexiconAssets.meantWordRule,
        )
        try {
            val c16a = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
            suggester.updateLayoutGeometry(c16a)
            val typing = FieldTyping({}, { suggester })
            typing.useBoard(c16a)
            val baseRules = WordRules(
                autoCorrects = true,
                autoCapitalizes = false,
                policy = FieldPolicy.DEFAULT,
                contentWithheld = false,
                isDrill = false,
                lettersFollow = true,
                profile = "standard",
                forms = PersonalFormIndex.EMPTY,
            )

            // 1. Token-level literalWord suppresses read(), auto-correct, and continuation
            val litRules = baseRules.copy(literalWord = true)
            for (ch in "teh") typing.typed("$ch", null, origin = LetterInputOrigin.SPELL)
            assertNull(typing.read("teh", "", litRules, mayChangeEarlier = true))
            val litDec = suggester.decide(typing.question("teh", "", litRules), emptySet(), includeRow = true)
            assertNull(litDec.change)
            assertNull(litDec.verdict)
            assertNull(litDec.continuation)

            // 2. Freeze active prefix across C16A -> QWERTY_CLASSIC switch preserves exact letters
            typing.typed(" ", null)
            typing.typed("e", SwipePoint(c16a.keyX('e' - 'a'), c16a.keyY('e' - 'a')), origin = LetterInputOrigin.TAP)
            typing.freezeActiveToken("e", 1)
            val classic = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
            suggester.updateLayoutGeometry(classic)
            typing.useBoard(classic)
            typing.typed("x", null, origin = LetterInputOrigin.SPELL)
            typing.typed("p", null, origin = LetterInputOrigin.SPELL)
            val frozenQ = typing.question("exp", "", litRules)
            assertTrue(frozenQ.presses.all { it.chosen })
            val frozenDec = suggester.decide(frozenQ, emptySet(), includeRow = true)
            assertNull(frozenDec.change)
            assertEquals("exp", frozenDec.written)

            // 3. ContinuationAdvice on C16A at 4 letters ("play" via primary key taps -> "player", "playing")
            suggester.updateLayoutGeometry(c16a)
            typing.useBoard(c16a)
            typing.typed(" ", null)
            val playKeys = "play".map { c16a.tapLetterOf(it) }.joinToString("")
            for (ch in playKeys) typing.typed("$ch", SwipePoint(c16a.keyX(ch - 'a'), c16a.keyY(ch - 'a')))
            val contDec = suggester.decide(typing.question(playKeys, "", baseRules), emptySet(), includeRow = true)
            val cont = contDec.continuation
            assertNotNull(cont)
            assertEquals(2, cont!!.exactLongerCount)
            assertTrue(cont.isExact(c16a.keyIndexOf('e')))
            assertTrue(cont.isExact(c16a.keyIndexOf('i')))

            // 4. Merged varlen OSA==1 and unfinished-tail splits -> manual chip "game player", never auto-committed
            for (target in listOf("gameplayrr", "gameplyer", "gamepla")) {
                val raw = target.map { c16a.tapLetterOf(it) }.joinToString("")
                typing.typed(" ", null)
                val q = typing.question(raw, "", baseRules)
                val dec = suggester.decide(q, emptySet(), includeRow = true)
                assertTrue(
                    "expected manual 'game player' chip for $target ($raw), got ${dec.row}",
                    dec.row.any { it.word == "game player" && !it.autoCommit },
                )
                val bnd = typing.atEnd(WordEnd.Typed(" "), raw, "", baseRules, emptySet())
                assertFalse("varlen/tail split must not auto-commit", bnd?.change?.word == "game player")
            }
        } finally {
            suggester.close()
        }
    }
}
