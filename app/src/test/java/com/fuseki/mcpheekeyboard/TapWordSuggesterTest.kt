package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.measureNanoTime

class TapWordSuggesterTest {

    @Test
    fun aLowPressCountsAsASpacePressOnlyOnAKeyAboveSpace() {
        fun geometry(design: PrefsStore.QwertyDesign) = com.fuseki.mcpheekeyboard.ui.KeyboardLayout.computeKeyGeometry(design)
        assertTrue(geometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC).isLowOnKey('v', 2.75f))
        assertFalse(geometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC).isLowOnKey('v', 2.70f))
        assertTrue(geometry(PrefsStore.QwertyDesign.COMPACT_16_RAISED).isLowOnKey('n', 1.50f))

        val local = TapWordSuggester.fromAssets(TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter)
        fun inTheAutoCommits(design: PrefsStore.QwertyDesign, nDrop: Float): Boolean {
            val g = geometry(design)
            local.updateLayoutGeometry(g)
            val taps = "inthe".mapIndexed { i, ch -> SwipePoint(g.keyX(ch - 'a'), g.keyY(ch - 'a') + if (i == 1) nDrop else 0f) }
            val out = local.suggestForBoundary("inthe", tapPoints = taps, maxResults = 4)
            assertEquals("in the", out.first().word)
            return out.first().autoCommit
        }
        // On 3-row QWERTY and on C16H, `n` sits directly above Space: a press low on it may be a missed
        // Space, so "in the" waits for a choice. On ES, `n` is two rows above Space and not a Space
        // neighbor; a low press is just a low `n`, and "in the" commits as for a centered press.
        assertTrue(inTheAutoCommits(PrefsStore.QwertyDesign.QWERTY_CLASSIC, 0f))
        assertFalse(inTheAutoCommits(PrefsStore.QwertyDesign.QWERTY_CLASSIC, 0.35f))
        assertFalse(inTheAutoCommits(PrefsStore.QwertyDesign.COMPACT_16_RAISED, 0.35f))
        assertTrue(inTheAutoCommits(PrefsStore.QwertyDesign.ERGO_PERSONAL, 0.35f))
    }

    @Test
    fun recoversContractionsAndStandaloneI() {
        val im = suggester.suggest("im")
        assertEquals("I'm", im.first().word)
        assertTrue("'im' should autoCommit to I'm", im.first().autoCommit)

        val imCap = suggester.suggest("Im")
        assertEquals("I'm", imCap.first().word)
        assertTrue("'Im' should autoCommit to I'm", imCap.first().autoCommit)

        val imAllCaps = suggester.suggest("IM")
        assertEquals("I'm", imAllCaps.first().word)
        assertFalse("ALLCAPS 'IM' must not autoCommit", imAllCaps.first().autoCommit)

        for ((raw, expected) in listOf(
            "ive" to "I've",
            "thats" to "that's",
            "youre" to "you're",
            "dont" to "don't",
            "wont" to "won't",
        )) {
            val res = suggester.suggest(raw)
            assertEquals("Expected $expected first for $raw", expected, res.first().word)
            assertTrue("Expected autoCommit for $raw -> $expected", res.first().autoCommit)
        }

        val cant = suggester.suggest("cant")
        assertEquals("can't", cant.first().word)
        assertTrue(cant.first().autoCommit)
        assertTrue("Expected literal 'cant' kept as runner-up", cant.any { it.word == "cant" })

        val iStd = suggester.suggest("i", profile = "standard")
        assertEquals("I", iStd.first().word)
        assertTrue("Standalone 'i' should autoCommit in standard profile", iStd.first().autoCommit)

        val iCasual = suggester.suggest("i", profile = "casual")
        assertEquals("I", iCasual.first().word)
        assertFalse("Standalone 'i' must stay manual in casual profile", iCasual.first().autoCommit)
    }

    @Test
    fun prioritizesAmbiguousContractionsByGrammarAndFrequencyAndAlwaysOffersApostrophe() {
        for ((raw, contr) in listOf(
            "its" to "it's",
            "ill" to "I'll",
            "id" to "I'd",
            "were" to "we're",
            "well" to "we'll",
            "lets" to "let's",
        )) {
            val res = suggester.suggest(raw)
            assertTrue("Expected contraction '$contr' always offered in $res", res.any { it.word == contr })
            assertTrue("Expected boundary auto-correct check for '$raw'", suggester.needsBoundaryAutoCorrectCheck(raw))
        }

        // Grammar/context chooses contraction when clause-introductory, and literal when grammatically required
        val afterThink = suggester.suggestForBoundary("its", previousWord = "think")
        assertEquals("it's", afterThink.first().word)
        assertTrue("Expected 'think its' to auto-commit \"it's\"", afterThink.first().autoCommit)

        val afterIn = suggester.suggestForBoundary("its", previousWord = "in")
        assertEquals("its", afterIn.first().word)
        assertFalse("Expected 'in its' to stay literal 'its'", afterIn.first().autoCommit)
        assertTrue("Expected contraction \"it's\" kept as visual suggestion after 'in'", afterIn.any { it.word == "it's" })

        val afterThey = suggester.suggestForBoundary("were", previousWord = "they")
        assertEquals("were", afterThey.first().word)
        assertFalse(afterThey.first().autoCommit)
        assertTrue(afterThey.any { it.word == "we're" })

        val afterNow = suggester.suggestForBoundary("were", previousWord = "now")
        assertEquals("we're", afterNow.first().word)
        assertTrue(afterNow.first().autoCommit)

        val afterMy = suggester.suggestForBoundary("id", previousWord = "my")
        assertEquals("id", afterMy.first().word)
        assertFalse(afterMy.first().autoCommit)
        assertTrue(afterMy.any { it.word == "I'd" })

        val afterSoIll = suggester.suggestForBoundary("ill", previousWord = "so")
        assertEquals("I'll", afterSoIll.first().word)
        assertTrue(afterSoIll.first().autoCommit)

        val afterFeelIll = suggester.suggestForBoundary("ill", previousWord = "feel")
        assertEquals("ill", afterFeelIll.first().word)
        assertFalse(afterFeelIll.first().autoCommit)
        assertTrue(afterFeelIll.any { it.word == "I'll" })

        val afterHeLets = suggester.suggestForBoundary("lets", previousWord = "he")
        assertEquals("lets", afterHeLets.first().word)
        assertFalse(afterHeLets.first().autoCommit)
        assertTrue(afterHeLets.any { it.word == "let's" })

        val startLets = suggester.suggestForBoundary("lets")
        assertEquals("let's", startLets.first().word)
        assertTrue(startLets.first().autoCommit)

        val afterVeryWell = suggester.suggestForBoundary("well", previousWord = "very")
        assertEquals("well", afterVeryWell.first().word)
        assertFalse(afterVeryWell.first().autoCommit)
        assertTrue(afterVeryWell.any { it.word == "we'll" })

        // Standalone "u" never stays bare "u" — resolves to "I" or "you" based on context
        assertTrue(suggester.needsBoundaryAutoCorrectCheck("u"))
        val bareU = suggester.suggestForBoundary("u")
        assertEquals("I", bareU.first().word)
        assertTrue(bareU.first().autoCommit)
        assertTrue(bareU.any { it.word == "you" })
        val thankU = suggester.suggestForBoundary("u", previousWord = "thank")
        assertEquals("you", thankU.first().word)
        assertTrue(thankU.first().autoCommit)
        assertTrue(thankU.any { it.word == "I" })

        // Exact two-word non-word compounds auto-split cleanly ("toprow" -> "top row")
        val toprow = suggester.suggestForBoundary("toprow")
        assertEquals("top row", toprow.first().word)
        assertTrue("Expected exact 0-edit split 'toprow' -> 'top row' to autoCommit", toprow.first().autoCommit)

        // 2-edit contractions & possessive stems recover cleanly
        val dudbt = suggester.suggestForBoundary("dudbt")
        assertTrue("Expected didn't for 'dudbt', got $dudbt", dudbt.any { it.word == "didn't" })
        val theews = suggester.suggestForBoundary("theews")
        assertTrue("Expected there's for 'theews', got $theews", theews.any { it.word == "there's" })
        val micgaels = suggester.suggestForBoundary("micgaels")
        assertTrue("Expected Michael's for 'micgaels', got $micgaels", micgaels.any { it.word.equals("Michael's", ignoreCase = true) })
        val sarahs = suggester.suggestForBoundary("sarahs")
        assertTrue("Expected Sarah's for 'sarahs', got $sarahs", sarahs.any { it.word.equals("Sarah's", ignoreCase = true) })
        // Contrasting negative case: typo of a standard plural must resolve to the plural, never "<stem>'s"
        val plwces = suggester.suggestForBoundary("plwces")
        assertEquals("Expected 'places' (not 'place's') for 'plwces', got $plwces", "places", plwces.first().word)
    }

    @Test
    fun usesSpatialTouchCoordinatesToResolveKeyBorderTypos() {
        fun keyPt(ch: Char, dx: Float = 0f, dy: Float = 0f): SwipePoint {
            val idx = ch - 'a'
            return SwipePoint(SwipeGeometry.keyX(idx) + dx, SwipeGeometry.keyY(idx) + dy)
        }

        // Typed "hellp" with last tap near border between 'o' and 'p'
        val hellpPts = listOf(
            keyPt('h'),
            keyPt('e'),
            keyPt('l'),
            keyPt('l'),
            SwipePoint(SwipeGeometry.keyX('o' - 'a') + 0.35f, SwipeGeometry.keyY('o' - 'a') + 0.05f),
        )
        val hellpRes = suggester.suggest("hellp", tapPoints = hellpPts)
        assertEquals("hello", hellpRes.first().word)
        assertTrue(hellpRes.first().autoCommit)

        // Typed "om" with first tap shifted strongly toward 'i'
        val omShiftedToI = listOf(
            SwipePoint(SwipeGeometry.keyX('i' - 'a') + 0.15f, SwipeGeometry.keyY('i' - 'a') + 0.05f),
            keyPt('m'),
        )
        val omWords = suggester.suggest("om", tapPoints = omShiftedToI, maxResults = 4).map { it.word }
        val iOrImIdx = omWords.indexOfFirst { it == "I'm" || it == "in" }
        val onIdx = omWords.indexOf("on")
        assertTrue("Expected I'm or in in top candidates for 'om' near 'i': $omWords", iOrImIdx >= 0)
        assertTrue("Expected I'm/in ahead of 'on': $omWords", onIdx == -1 || iOrImIdx < onIdx)
    }

    @Test
    fun handlesSpaceMissSplitsPrefixCompletionsAndUserLists() {
        assertEquals("of the", suggester.suggest("ofthe").first().word)
        assertEquals("the cat", suggester.suggest("thecat").first().word)
        val fatFingerSpace = suggester.suggest("inbthe")
        assertEquals("in the", fatFingerSpace.first().word)
        assertTrue(fatFingerSpace.first().autoCommit)

        assertTrue("Expected tomorrow completion for 'tomor'", suggester.suggest("tomor").any { it.word == "tomorrow" })
        assertTrue("Expected define completion for 'defi'", suggester.suggest("defi").any { it.word == "define" })
        assertTrue("Expected definitely completion for 'definit'", suggester.suggest("definit").any { it.word == "definitely" })
        val definately = suggester.suggest("definately")
        assertEquals("definitely", definately.first().word)
        assertTrue(definately.first().autoCommit)
        assertTrue("Expected because completion for 'becu'", suggester.suggest("becu").any { it.word == "because" })

        val local = TapWordSuggester.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        local.updateUserLists(customWords = listOf("McPhee"), ignoredWords = listOf("teh"))
        val mcp = local.suggest("mcphee")
        assertEquals("McPhee", mcp.first().word)
        assertTrue("Lowercase custom proper noun must auto-restore canonical casing", mcp.first().autoCommit)
        val mcpExact = local.suggest("McPhee")
        assertFalse("Already-canonical custom proper noun needs no autoCommit", mcpExact.firstOrNull()?.autoCommit == true)
        val mcpReverted = local.suggest("mcphee", sessionReverted = setOf("mcphee"))
        assertFalse("Session-reverted custom word must not autoCommit", mcpReverted.firstOrNull()?.autoCommit == true)
        val tehIgnored = local.suggest("teh")
        assertFalse("Ignored word must not autoCommit away", tehIgnored.firstOrNull()?.autoCommit == true)
    }

    @Test
    fun supportsOneLetterCompletionsFrequencyPrefixAndDocumentContext() {
        val singleB = suggester.suggest("b", previousWord = "a", maxResults = 4)
        assertTrue("Expected 1-letter prefix completions for 'b'", singleB.isNotEmpty())
        assertTrue(
            "Expected common 'b' completion after 'a': $singleB",
            singleB.any { it.word in setOf("bit", "big", "book", "bus", "but") },
        )
        assertFalse("1-letter prefix completions must not autoCommit", singleB.any { it.autoCommit })

        val singleA = suggester.suggest("a", maxResults = 4)
        assertEquals("a", singleA.first().word)
        assertFalse(singleA.first().autoCommit)

        val coWords = suggester.suggest("co", maxResults = 4).map { it.word }
        assertTrue("Frequency-ranked prefix scan must include high-rank 'could' for 'co': $coWords", "could" in coWords)

        val sentencePrefix = "I walked over to the bus stop and waited but in the end I never saw a "
        val ctx = TapWordSuggester.extractContextWords(sentencePrefix)
        assertTrue("Expected 'bus' in context words: $ctx", "bus" in ctx)
        assertTrue("Expected 'stop' in context words: $ctx", "stop" in ctx)
        assertTrue("Expected 'walked' in context words: $ctx", "walked" in ctx)
        assertTrue("Expected 'waited' in context words: $ctx", "waited" in ctx)
        assertFalse("Stopword 'the' must be filtered from context words", "the" in ctx)
        assertFalse("Stopword 'and' must be filtered from context words", "and" in ctx)
        assertFalse("Stopword 'over' must be filtered from context words", "over" in ctx)

        val boostedB = suggester.suggest("b", previousWord = "a", recentContextWords = ctx, maxResults = 4)
        assertEquals("Topic word 'bus' from earlier in field should rank #1 for 'b'", "bus", boostedB.first().word)

        val walkeWords = suggester.suggest("walke", previousWord = "I", maxResults = 4).map { it.word }
        assertTrue("Expected 'walked' in top suggestions for 'walke': $walkeWords", "walked" in walkeWords)
    }

    @Test
    fun extractsActiveWordSafelyAndMeetsLatencyBudget() {
        assertEquals("im", TapWordSuggester.extractActiveWord("hello im", "")?.word)
        assertEquals("hello", TapWordSuggester.extractActiveWord("hello im", "")?.previousWord)
        assertEquals("im", TapWordSuggester.extractActiveWord("hello im", "!")?.word)
        assertEquals("don't", TapWordSuggester.extractActiveWord("we don't", " go")?.word)
        val midSlice = TapWordSuggester.extractActiveWord("ragibf", "s")
        assertNotNull("Mid-word cursor extracts full word (Issue 11)", midSlice)
        assertEquals("ragibfs", midSlice!!.word)
        assertEquals(6, midSlice.charsBeforeCursor)
        assertEquals(1, midSlice.charsAfterCursor)
        assertTrue(midSlice.isMidWord)
        assertNull("After space returns null", TapWordSuggester.extractActiveWord("hello ", ""))
        assertNull("Identifier with underscore returns null", TapWordSuggester.extractActiveWord("foo_im", ""))
        assertNull("Numeric prefix returns null", TapWordSuggester.extractActiveWord("v2im", ""))

        // Warm JIT
        suggester.suggest("because")

        val queries = listOf("im", "ive", "thats", "youre", "hellp", "inbthe", "tomor", "becu", "its", "cant")
        val iterations = 50
        val nanos = measureNanoTime {
            repeat(iterations) {
                for (q in queries) {
                    suggester.suggest(q, previousWord = "think", maxResults = 4)
                }
            }
        }
        val avgMs = (nanos / (iterations * queries.size)) / 1_000_000.0
        val warmParsedMs = measureNanoTime {
            TapWordSuggester.fromParsed(rawWords, bigrams, TestLexiconAssets.lexiconFilter)
        } / 1_000_000L
        println("TapWordSuggester JVM coldInit=${initMs}ms warmFromParsed=${warmParsedMs}ms avgQuery=${"%.3f".format(avgMs)}ms")
        assertTrue("Expected TapWordSuggester cold init < 1000ms, got ${initMs}ms", initMs < 1000L)
        assertTrue("Expected TapWordSuggester warm fromParsed < 250ms, got ${warmParsedMs}ms", warmParsedMs < 250L)
        assertTrue("Expected avg tap suggestion latency < 2ms, got ${avgMs}ms", avgMs < 2.0)
        assertNotNull(en30kText)
        assertNotNull(bigramsText)
    }

    @Test
    fun boundaryFastPathSkipsValidWordsAndMatchesFullAutoCorrect() {
        // Common valid words must skip boundary lexicon scans in O(1)
        for (valid in listOf("the", "software", "testing", "event", "today", "baseball", "NASA")) {
            assertFalse(
                "Valid word '$valid' should skip boundary auto-correct scan",
                suggester.needsBoundaryAutoCorrectCheck(valid, profile = "standard"),
            )
        }
        // Curated & ambiguous contractions, standalone 'i'/'u', and unknown typos must still check
        for (needsCheck in listOf("i", "u", "im", "dont", "cant", "its", "well", "ill", "id", "lets", "were", "teh", "hellp", "inbthe", "walke")) {
            assertTrue(
                "Expected '$needsCheck' to require boundary auto-correct check",
                suggester.needsBoundaryAutoCorrectCheck(needsCheck, profile = "standard"),
            )
        }
        assertFalse("Casual profile skips standalone 'i' auto-cap", suggester.needsBoundaryAutoCorrectCheck("i", profile = "casual"))
        assertFalse("Session-reverted word skips boundary check", suggester.needsBoundaryAutoCorrectCheck("teh", sessionReverted = setOf("teh")))

        // Boundary-only lookup produces the same auto-commit decisions as full suggest() without completions
        for (typo in listOf("teh", "dont", "hellp", "inbthe", "readyti", "oshuld", "i")) {
            val fullAuto = suggester.suggest(typo, previousWord = "we").firstOrNull { it.autoCommit }?.word
            val boundaryRes = suggester.suggestForBoundary(typo, previousWord = "we")
            val boundaryAuto = boundaryRes.firstOrNull { it.autoCommit }?.word
            assertEquals("Boundary auto-commit mismatch for '$typo'", fullAuto, boundaryAuto)
            assertTrue(
                "Boundary lookup must not spend work on prefix completions for '$typo'",
                boundaryRes.none { it.kind == TapSuggestion.Kind.COMPLETION },
            )
        }

        // Spatial tap-point scoring benchmark with precomputed distance-squared table
        val sampleWord = "hellp"
        val tapsTowardsO = sampleWord.mapIndexed { pos, ch ->
            val idx = ch - 'a'
            if (pos == 4) {
                val oIdx = 'o' - 'a'
                // Slight slip right of 'o' onto 'p' key edge
                SwipePoint(
                    SwipeGeometry.keyX(oIdx) * 0.6f + SwipeGeometry.keyX(idx) * 0.4f,
                    SwipeGeometry.keyY(idx),
                )
            } else {
                SwipePoint(SwipeGeometry.keyX(idx), SwipeGeometry.keyY(idx))
            }
        }
        suggester.suggest(sampleWord, tapPoints = tapsTowardsO)
        val spatialNs = measureNanoTime {
            repeat(100) {
                val res = suggester.suggest(sampleWord, tapPoints = tapsTowardsO)
                assertEquals("hello", res.firstOrNull()?.word)
            }
        }
        val spatialAvgMs = (spatialNs / 100.0) / 1_000_000.0
        println("TapWordSuggester spatialTapAvg=${"%.3f".format(spatialAvgMs)}ms")
        assertTrue("Expected spatial tap query < 2.0ms, got ${spatialAvgMs}ms", spatialAvgMs < 2.0)
    }

    @Test
    fun recoversFieldTestGarbleSplitsDriftSingleSAndNextWord() {
        // Issue 01: compound typo + bottom-row spacebar miss & dual-half fuzzy missing space
        val oiecebof = suggester.suggest("oiecebof", maxResults = 4).map { it.word }
        assertTrue("Expected 'piece of' for 'oiecebof', got $oiecebof", "piece of" in oiecebof)
        val onkyslightky = suggester.suggest("onkyslightky", maxResults = 4).map { it.word }
        assertTrue("Expected 'only slightly' for 'onkyslightky', got $onkyslightky", "only slightly" in onkyslightky)

        // Issue 04: multi-word spacebar-miss chain while still typing
        val ibjustvjee = suggester.suggest("Ibjustvjee", maxResults = 4).map { it.word }
        assertTrue("Expected 'I just need' for 'Ibjustvjee', got $ibjustvjee", "I just need" in ibjustvjee)

        // Issue 09: 3+ correlated neighbor slips beyond old edit-2 cliff
        val ragibfs = suggester.suggest("ragibfs", maxResults = 4).map { it.word }
        assertTrue("Expected 'ratings' for 'ragibfs', got $ragibfs", "ratings" in ragibfs)
        val rhabj = suggester.suggest("rhabj", maxResults = 4).map { it.word }
        assertTrue("Expected 'thank' for 'rhabj', got $rhabj", "thank" in rhabj)

        // Issue 02: unresolved typos in context cache must never leak into autocomplete
        val withBadCtx = suggester.suggest("oie", recentContextWords = setOf("oiecebof", "zxqgarbage"), maxResults = 4)
        assertFalse("Unresolved typo must not appear in completions: $withBadCtx", withBadCtx.any { it.word == "oiecebof" })

        // Issue 10: standalone lowercase 's' -> 'a' on boundary Space, and 'that id' boosts "I'd"
        assertTrue(suggester.needsBoundaryAutoCorrectCheck("s"))
        val sBoundary = suggester.suggestForBoundary("s", previousWord = "got")
        assertEquals("a", sBoundary.firstOrNull()?.word)
        assertTrue(sBoundary.first().autoCommit)
        val thatId = suggester.suggest("id", previousWord = "that")
        assertEquals("I'd", thatId.first().word)

        // Issue 08: bigram next-word prediction between words
        val afterBaseball = suggester.predictNextWords("baseball", 3)
        assertTrue("Expected bigram next-word predictions after 'baseball', got $afterBaseball", afterBaseball.isNotEmpty())

        // Issue 12: modern everyday words recognized
        assertTrue(suggester.isKnownWord("pickleball"))
        assertFalse(suggester.isKnownWord("Snithee"))
    }

    @Test
    fun avoidsFalsePositiveFuzzySplitsOverSingleWordsAndPreservesExactSplitHalves() {
        // Real v32 reverts: single-word 1-letter slips must beat ungrammatical fuzzy splits
        val freshmab = suggester.suggest("freshmab", maxResults = 4)
        assertEquals("Expected 'freshman' top for 'freshmab', got $freshmab", "freshman", freshmab.firstOrNull()?.word)

        val stranhe = suggester.suggest("stranhe", maxResults = 4)
        assertEquals("Expected 'strange' top for 'stranhe', got $stranhe", "strange", stranhe.firstOrNull()?.word)

        // Exact lexicon split halves (> rank 3000) must not be mutated into commoner wrong words
        val sayvrude = suggester.suggest("sayvrude", maxResults = 4)
        assertEquals("Expected 'say rude' (not 'say ride') for 'sayvrude', got $sayvrude", "say rude", sayvrude.firstOrNull()?.word)

        // Ungrammatical fuzzy splits must never falsely auto-commit
        val itartedAuto = suggester.suggestForBoundary("itarted").firstOrNull { it.autoCommit }
        assertFalse("Should not auto-commit 'it rated' for 'itarted', got $itartedAuto", itartedAuto?.word == "it rated")

        val feemwnAuto = suggester.suggestForBoundary("feemwn").firstOrNull { it.autoCommit }
        assertFalse("Should not auto-commit 'fee man' for 'feemwn', got $feemwnAuto", feemwnAuto?.word == "fee man")

        val isineAuto = suggester.suggestForBoundary("isine").firstOrNull { it.autoCommit }
        assertFalse("Should not auto-commit 'is one' for 'isine', got $isineAuto", isineAuto?.word == "is one")

        // Real v34 telemetry leaks: outer 'c'/'m' must not split words, fuzzy splits lose to edit-1 single words,
        // 1-letter 'a'/'i' splits require common partners, and exact 2-word splits beat 3-word chains.
        val outcone = suggester.suggest("outcone", maxResults = 4)
        assertEquals("Expected 'outcome' top for 'outcone', got $outcone", "outcome", outcone.firstOrNull()?.word)

        val outcine = suggester.suggest("outcine", maxResults = 4)
        assertEquals("Expected 'outcome' top for 'outcine', got $outcine", "outcome", outcine.firstOrNull()?.word)

        val ibfo = suggester.suggest("ibfo", maxResults = 4)
        assertEquals("Expected 'info' top for 'ibfo', got $ibfo", "info", ibfo.firstOrNull()?.word)

        val bossws = suggester.suggest("bossws", maxResults = 4)
        assertEquals("Expected 'bosses' top for 'bossws', got $bossws", "bosses", bossws.firstOrNull()?.word)

        val bosa = suggester.suggest("bosa", maxResults = 4)
        assertEquals("Expected 'boss' top for 'bosa', got $bosa", "boss", bosa.firstOrNull()?.word)

        val mynaive = suggester.suggest("mynaive", maxResults = 4)
        assertEquals("Expected 'my naive' top for 'mynaive', got $mynaive", "my naive", mynaive.firstOrNull()?.word)

        // Unknown 2-letter and 6+-letter everyday typos auto-commit cleanly on Space instead of leaving garble.
        val anither = suggester.suggestForBoundary("anither")
        assertEquals("Expected 'another' top for 'anither', got $anither", "another", anither.firstOrNull()?.word)
        assertTrue("Expected autoCommit for 'anither' -> 'another', got $anither", anither.firstOrNull()?.autoCommit == true)

        val wantTi = suggester.suggestForBoundary("ti", previousWord = "want")
        assertEquals("Expected 'to' top for 'want ti', got $wantTi", "to", wantTi.firstOrNull()?.word)
        assertTrue("Expected autoCommit for 'want ti' -> 'to', got $wantTi", wantTi.firstOrNull()?.autoCommit == true)

        val ia = suggester.suggestForBoundary("ia")
        assertEquals("Expected 'is' top for 'ia', got $ia", "is", ia.firstOrNull()?.word)
        assertTrue("Expected autoCommit for 'ia' -> 'is', got $ia", ia.firstOrNull()?.autoCommit == true)

        // 2-adjacent-slip word with tapPoints (e.g. "outcine" with slight slip toward 'o'/'m' -> "outcome") auto-commits.
        val outcinePts = "outcine".mapIndexed { pos, ch ->
            val idx = ch - 'a'
            when (pos) {
                4 -> SwipePoint(SwipeGeometry.keyX(idx) + 0.35f, SwipeGeometry.keyY(idx)) // 'i' drifted toward 'o'
                5 -> SwipePoint(SwipeGeometry.keyX(idx) + 0.35f, SwipeGeometry.keyY(idx)) // 'n' drifted toward 'm'
                else -> SwipePoint(SwipeGeometry.keyX(idx), SwipeGeometry.keyY(idx))
            }
        }
        val outcineAuto = suggester.suggestForBoundary("outcine", tapPoints = outcinePts)
        assertEquals("Expected 'outcome' top for 'outcine' with tapPoints, got $outcineAuto", "outcome", outcineAuto.firstOrNull()?.word)
        assertTrue("Expected autoCommit for 'outcine' -> 'outcome', got $outcineAuto", outcineAuto.firstOrNull()?.autoCommit == true)
    }

    @Test
    fun predictNextWordsResolvesContractionBigramIdsAndDropsNoise() {
        val syntheticWords = listOf(
            "i",
            "dont",
            "im",
            "didnt",
            "helpsearchmemberscalendar",
            "know",
        )
        // Base-36 IDs: 0=i, 1=dont, 2=im, 3=didnt, 4=helpsearchmemberscalendar, 5=know
        val syntheticBigrams = SwipeBigramTable.parse(
            """
            0 4:1 1:2 2:3 3:4
            1 5:2
            """.trimIndent(),
        )
        val local = TapWordSuggester.fromParsed(syntheticWords, syntheticBigrams, TestLexiconAssets.lexiconFilter)
        val afterI = local.predictNextWords("I", maxResults = 3)
        assertEquals(listOf("don't", "I'm", "didn't"), afterI)
        val afterDont = local.predictNextWords("don't", maxResults = 3)
        assertEquals(listOf("know"), afterDont)
    }

    @Test
    fun recognizesExtendedHunspellWordsFixesContractionDistanceAndSplitRanking() {
        // 1. Valid 5+ letter Hunspell words outside 2005 en-30k are recognized without clobbering 4-letter typo fixes.
        for (valid in listOf("hamstring", "blurbs", "guava", "barista", "overseer", "trespassing", "preinstalled")) {
            assertTrue("Expected extended Hunspell word '$valid' to be known", suggester.isKnownWord(valid))
            assertFalse(
                "Extended Hunspell word '$valid' must not trigger boundary auto-correct",
                suggester.needsBoundaryAutoCorrectCheck(valid),
            )
        }
        assertFalse("Archaic 4-letter Hunspell stem 'dint' must stay correctable", suggester.isKnownWord("dint"))
        assertEquals("don't", suggester.suggestForBoundary("dint").firstOrNull()?.word)
        assertEquals("good", suggester.suggestForBoundary("goos").firstOrNull()?.word)
        assertEquals("into", suggester.suggestForBoundary("inti").firstOrNull()?.word)

        // 2. QWERTY-weighted OSA-1 stripped contractions: "Ehats" (E->W=1.0) beats "That's" (E->T=2.0) and auto-commits.
        val ehats = suggester.suggestForBoundary("Ehats")
        assertEquals("ehats=$ehats", "What's", ehats.firstOrNull()?.word)
        assertTrue("Expected 'Ehats' -> 'What's' auto-commit, got $ehats", ehats.firstOrNull()?.autoCommit == true)

        // 3. Non-bigram letter-for-Space split ("can age") must not outrank 1-key neighbor typo ("cabbage").
        val canbage = suggester.suggest("canbage")
        assertEquals("cabbage", canbage.firstOrNull()?.word)

        // 4. Exact low-space-hit split ("Onlybslight") auto-commits "Only slight" when 'b' lands low near Spacebar.
        fun keyCenter(ch: Char): SwipePoint {
            val idx = ch.lowercaseChar() - 'a'
            return SwipePoint(SwipeGeometry.keyX(idx), SwipeGeometry.keyY(idx))
        }
        val onlybslightPts = "onlybslight".mapIndexed { i, ch ->
            if (i == 4) SwipePoint(SwipeGeometry.keyX('b' - 'a'), 3.10f) else keyCenter(ch)
        }
        val onlySplit = suggester.suggestForBoundary("Onlybslight", tapPoints = onlybslightPts)
        assertEquals("Only slight", onlySplit.firstOrNull()?.word)
        assertTrue("Expected low-space-hit 'Onlybslight' -> 'Only slight' auto-commit", onlySplit.firstOrNull()?.autoCommit == true)

        val onlySplitCenter = suggester.suggestForBoundary("Onlybslight", tapPoints = "onlybslight".map { keyCenter(it) })
        assertEquals("Only slight", onlySplitCenter.firstOrNull()?.word)
        assertTrue("Expected center-tap 'Onlybslight' -> 'Only slight' auto-commit", onlySplitCenter.firstOrNull()?.autoCommit == true)

        // 5. Boundary suggestions exclude fuzzy prefix completions so exact corrections ("doctor", "leg", "a") auto-commit.
        val dictorPts = "dictor".map { keyCenter(it) }
        val dictorLive = suggester.suggest("dictor", tapPoints = dictorPts)
        assertEquals("doctor", dictorLive.firstOrNull()?.word)
        val dictorBoundary = suggester.suggestForBoundary("dictor", tapPoints = dictorPts)
        assertEquals("doctor", dictorBoundary.firstOrNull()?.word)
        assertTrue("Expected 'dictor' -> 'doctor' auto-commit", dictorBoundary.firstOrNull()?.autoCommit == true)

        val lsgPts = listOf(
            keyCenter('l'),
            SwipePoint(SwipeGeometry.keyX('s' - 'a') + 0.15f, SwipeGeometry.keyY('s' - 'a') - 0.35f),
            keyCenter('g'),
        )
        val lsgBoundary = suggester.suggestForBoundary("lsg", previousWord = "left", tapPoints = lsgPts)
        assertEquals("leg", lsgBoundary.firstOrNull()?.word)
        assertTrue("Expected 'lsg' -> 'leg' auto-commit, got $lsgBoundary", lsgBoundary.firstOrNull()?.autoCommit == true)

        // 6. Long 8+ char adjacent double-slip ("haooening" -> "happening") auto-commits.
        val haooeningPts = "haooening".map { keyCenter(it) }
        val haooening = suggester.suggestForBoundary("haooening", tapPoints = haooeningPts)
        assertEquals("happening", haooening.firstOrNull()?.word)
        assertTrue("Expected 'haooening' -> 'happening' auto-commit", haooening.firstOrNull()?.autoCommit == true)
    }

    companion object {
        private lateinit var en30kText: String
        private lateinit var bigramsText: String
        private lateinit var rawWords: List<String>
        private lateinit var bigrams: SwipeBigramTable
        private lateinit var suggester: TapWordSuggester
        private var initMs: Long = 0L

        /** Where Space presses landed on classic QWERTY at normal height (405 presses, pulled 2026-12-21). */
        internal val MEASURED_CLASSIC_SPACE_REACH = TouchCalibration.SpaceReach(count = 405, meanX = 5.89f, stdX = 0.42f)

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            en30kText = TestLexiconAssets.en30kText
            bigramsText = TestLexiconAssets.bigramsText
            val filter = TestLexiconAssets.lexiconFilter
            val nanos = measureNanoTime {
                suggester = TapWordSuggester.fromAssets(en30kText, bigramsText, filter)
            }
            suggester.updateTouchCalibration(TouchCalibration.Profile(spaceReach = MEASURED_CLASSIC_SPACE_REACH))
            initMs = nanos / 1_000_000L
            rawWords = LexiconConstants.parseWordList(en30kText)
            bigrams = SwipeBigramTable.parse(bigramsText)
        }
    }
}
