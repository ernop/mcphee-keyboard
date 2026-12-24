package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.SpaceCleaner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpaceCleanerTest {

    @Test
    fun cleansRepeatedSpacesNbspStrayAndMissingPunctuationSpaces() {
        val messy = "  Hello\u00A0\u00A0,   world ! This  is ( nice ) .Next line,here\u200B  \n  Second\t\tline . "
        val res = SpaceCleaner.clean(messy)
        assertEquals(
            "Hello, world! This is (nice). Next line, here\nSecond line.",
            res.text,
        )
        assertTrue("Expected positive changeCount, got ${res.changeCount}", res.changeCount > 0)
    }

    @Test
    fun preservesUrlsEmailsDecimalsEllipsesAndFilenames() {
        val clean = "Check https://github.com/ernop/mcphee-keyboard and KeyboardView.kt or test@example.com for 3.14 ... ok."
        val res = SpaceCleaner.clean(clean)
        assertEquals(clean, res.text)
        assertEquals(0, res.changeCount)
    }

    @Test
    fun preservesZwjEmojiAndZwnjWhileStrippingZwspAndBom() {
        val withEmojiAndZwnj = "\uFEFFHello  \uD83D\uDC69\u200D\uD83D\uDCBB and \uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66 and \u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u0645\u200B !"
        val res = SpaceCleaner.clean(withEmojiAndZwnj)
        assertEquals(
            "Hello \uD83D\uDC69\u200D\uD83D\uDCBB and \uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66 and \u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u0645!",
            res.text,
        )
        assertTrue(res.changeCount > 0)
    }

    @Test
    fun preservesLiteralPrivateUseCharactersAlongsideProtectedUrls() {
        val text = "Marker \uE0000\uE001 and \uE000\uE001\uE010\uE003  plus https://example.com/a,b and \uE000\u200B\uE001  ok."
        val res = SpaceCleaner.clean(text)
        assertEquals(
            "Marker \uE0000\uE001 and \uE000\uE001\uE010\uE003 plus https://example.com/a,b and \uE000\uE001 ok.",
            res.text,
        )
        assertTrue(res.changeCount > 0)

        // Already-clean text with literal PUA markers and a URL must report zero changes.
        val alreadyClean = "Keep \uE0000\uE001 with https://fuseki.net and user@example.com."
        val cleanRes = SpaceCleaner.clean(alreadyClean)
        assertEquals(alreadyClean, cleanRes.text)
        assertEquals(0, cleanRes.changeCount)
    }

    @Test
    fun preservesBacktickCodeAndDeliberateTwoSpaceSentenceGaps() {
        val text = "Run `foo  bar , baz` now.  Second sentence stays intact.   Third collapses."
        val res = SpaceCleaner.clean(text)
        assertEquals(
            "Run `foo  bar , baz` now.  Second sentence stays intact.  Third collapses.",
            res.text,
        )
        assertTrue(res.changeCount > 0)
    }

    /** With something attached on its right a mark begins something new; the space before it is no slip. */
    @Test
    fun keepsTheSpaceBeforeAMarkThatBeginsSomething() {
        val texts = listOf(
            // Faces
            "ok :)", "ok :-) see you", "I lost it :( so sad", "no :(( why", "no :'( why", "no ): why",
            "fun :D", "nice ;P", "love you :*", "hm :/ maybe",
            // File names, numbers, paths, ellipses
            "the .env file", "a .50 bolt", "run ./gradlew or ../x", "the .NET one", "wait ... ok", "wait .. ok",
            // Code and short codes
            "use !important here", "use \"!important\" here", "!important", "a != b", "x := 5",
            "done :tada: today", "on :8080",
            // Marks that close no word: an empty box, a mark behind a separator
            "- [ ] task", "- [x] task", "f( )", "yes / ? / no", "- ? maybe", "Time: ? Place: ?", "one, ?, three",
            // Never part of the pass
            "either / or", "he said \"hi\" there",
        )
        for (text in texts) {
            assertEquals(SpaceCleaner.CleanResult(text, 0), SpaceCleaner.clean(text))
        }
    }

    @Test
    fun removesTheSpaceBeforeAMarkThatClosesTheWordBefore() {
        val slips = listOf(
            "hello , world" to "hello, world",
            "hello ,world" to "hello, world",
            "world !" to "world!",
            "really ?! yes" to "really?! yes",
            "really ? ! yes" to "really?! yes",
            "note : this" to "note: this",
            "wait ; then" to "wait; then",
            "\"the end .\" he said" to "\"the end.\" he said",
            "**wow !** yes" to "**wow!** yes",
            "( really ?), yes" to "(really?), yes",
            "a ) first" to "a) first",
            "👍 !" to "👍!",
            "great !👍" to "great!👍",
            "you know who :😀" to "you know who:😀",
            // Behind a bracket that was opened before, the colon makes no face.
            "( nice ): yes" to "(nice): yes",
            "see [ 1 ]: here" to "see [1]: here",
            "see https://example.com/x ." to "see https://example.com/x.",
        )
        for ((typed, expected) in slips) {
            assertEquals(expected, SpaceCleaner.clean(typed).text)
        }
    }

    /** A sentence end typed after the space: the space goes to its other side, it does not vanish. */
    @Test
    fun movesTheSpaceBehindASentenceEndThatTouchesTheNextSentence() {
        assertEquals("done. Next one", SpaceCleaner.clean("done .Next one").text)
        assertEquals("done. I'm off", SpaceCleaner.clean("done .I'm off").text)
        assertEquals("at 5? Then go", SpaceCleaner.clean("at 5 ?Then go").text)
        assertEquals("at 5. Then go", SpaceCleaner.clean("at 5 .Then go").text)
    }

    /** The pass runs on the main thread; searched again from each bracket, this run took many seconds. */
    @Test(timeout = 5_000)
    fun aLongRunOfBracketsIsReadOnce() {
        val run = "(".repeat(50_000)
        assertEquals(SpaceCleaner.CleanResult(run, 0), SpaceCleaner.clean(run))
    }
}
