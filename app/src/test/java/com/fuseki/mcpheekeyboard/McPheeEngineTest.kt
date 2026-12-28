package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.knowledge.PersonalStyleBundle
import com.fuseki.mcpheekeyboard.knowledge.PreferredFormRule
import com.fuseki.mcpheekeyboard.mcphee.HunspellDictionary
import com.fuseki.mcpheekeyboard.mcphee.McPheeAssetLoader
import com.fuseki.mcpheekeyboard.mcphee.McPheeEngine
import com.fuseki.mcpheekeyboard.mcphee.McPheeLogger
import com.fuseki.mcpheekeyboard.mcphee.McPheeStorage
import com.fuseki.mcpheekeyboard.mcphee.McPheeThesaurus
import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class McPheeEngineTest {

    private lateinit var storage: InMemoryStorage
    private lateinit var engine: McPheeEngine

    @Before
    fun setUp() {
        storage = InMemoryStorage()
        engine = createEngine(storage)
    }

    @After
    fun tearDown() {
        engine.close()
    }

    @Test
    fun keyboardVocabularyDoesNotBecomeSpellingErrorsInTheEditor() = runBlocking {
        engine.initialize()
        val text = "Cupertino Palo Alto Los Gatos dumpsys nav cron vibecoders ADB pho botlike teh"
        val report = engine.analyze(text, profile = "standard", caret = null, includeFixes = true)
        assertEquals(listOf("teh"), report.issues.filter { it.classification == "misspelled" }.map { it.value })
    }

    @Test
    fun casedVocabularyNeverRecasesALowercaseDictionaryWord() = runBlocking {
        engine.initialize()
        val text = "I led the team past a walnut tree and a ram on my android phone using github and japanese"
        val culture = engine.analyze(text, profile = "standard", caret = null, includeFixes = true)
            .issues.filter { it.classification == "culture" }.associate { it.value to it.bestFix?.to }
        // Ordinary words keep their lowercase meaning; spellings with no lowercase meaning still get cased.
        assertEquals(mapOf("github" to "GitHub", "japanese" to "Japanese"), culture)
    }

    @Test
    fun initializesCanonicalMcpheeAndReportsTimings() = runBlocking {
        val info = engine.initialize()
        assertEquals(McPheeEngine.ENGINE_VERSION, info.version)
        assertTrue("Expected canonical spell2026 checker", info.checkers.contains("spell2026"))
        assertFalse("Inactive legacy en_US spell checker must not be loaded on Android", info.checkers.contains("spell"))
        assertTrue("Expected harper grammar checker", info.checkers.contains("harper"))
        assertEquals("Expected 64-char SHA-256 specDigest", 64, info.specDigest.length)
        println("McPhee Native Kotlin init=${engine.initDurationMs}ms version=${info.version}")
    }

    @Test
    fun analyzesSpellingViterbiRegionCultureDoublespaceAndRepetition() = runBlocking {
        engine.initialize()

        val text = "teh obstreperous cat went to thequick store in japanese and was obstreperous  today."
        val analysis = engine.analyze(text, profile = "standard", caret = null, includeFixes = true)
        val coldMs = engine.lastAnalyzeDurationMs
        engine.analyze(text, profile = "standard", caret = null, includeFixes = true)
        val warmMs = engine.lastAnalyzeDurationMs
        println("McPhee Native Kotlin analyze cold=${coldMs}ms warm=${warmMs}ms issues=${analysis.issues.size}")

        val teh = analysis.issues.first { it.value == "teh" }
        assertEquals("misspelled", teh.classification)
        assertEquals("the", teh.bestFix?.to)

        val runOn = analysis.issues.first { it.value == "thequick" }
        assertEquals("misspelled", runOn.classification)
        assertEquals("the quick", runOn.bestFix?.to)
        assertTrue(runOn.bestFix?.viterbi == true)

        val japanese = analysis.issues.first { it.value == "japanese" }
        assertEquals("culture", japanese.classification)
        assertEquals("Japanese", japanese.bestFix?.to)

        val dblSpace = analysis.issues.first { it.kind == "doublespace" }
        assertEquals(" ", dblSpace.bestFix?.to)

        val repeat = analysis.issues.first { it.value == "obstreperous" }
        assertTrue(repeat.kind == "echo" || repeat.kind == "obscure")
        assertNull("Repetition must never have auto bestFix", repeat.bestFix)
        assertTrue("Repetition must have no suggestions", repeat.suggestions.isEmpty())
        assertEquals(2, repeat.occurrences.size)
        assertEquals(2, repeat.count)

        val autoRegion = engine.analyze("a beauti ful day", profile = "standard")
        assertEquals(1, autoRegion.issues.size)
        assertEquals("beauti ful", autoRegion.issues.first().value)
        assertEquals("beautiful", autoRegion.issues.first().bestFix?.to)

        val manualRegion = engine.analyze("a pro blem here", profile = "standard")
        val problemIssue = manualRegion.issues.firstOrNull()
        assertNotNull("Expected region issue for 'pro blem'", problemIssue)
        assertNull("Non-automatic region fix must stay manual", problemIssue!!.bestFix)
        assertEquals("problem", problemIssue.suggestions.firstOrNull()?.to)
        assertEquals(2, problemIssue.suggestions.first().start)
        assertEquals(10, problemIssue.suggestions.first().end)
    }

    @Test
    fun handlesCaretTypingHidingAndUnicodeOffsets() = runBlocking {
        engine.initialize()

        val text = "😀 teh cat"
        // Caret inside "teh" (positions 3..6 in UTF-16: 😀 is length 2, space at 2, 't' at 3)
        val hidden = engine.analyze(text, profile = "standard", caret = 5)
        assertFalse("Word at caret must be hidden", hidden.issues.any { it.value == "teh" })

        // Caret outside "teh"
        val shown = engine.analyze(text, profile = "standard", caret = text.length)
        val teh = shown.issues.first { it.value == "teh" }
        assertEquals(3, teh.start)
        assertEquals(6, teh.end)
        assertEquals("teh", text.substring(teh.start, teh.end))
        assertEquals("the", teh.bestFix?.to)

        val backward = engine.nearestBackwardFix(text, text.length, profile = "standard")
        assertTrue(backward.found)
        assertEquals(3, backward.start)
        assertEquals(6, backward.end)
        assertEquals("teh", backward.from)
        assertEquals("the", backward.to)
        assertTrue(backward.automatic)
        assertTrue("Expected alternatives alongside primary Fix", backward.alternatives.isNotEmpty())
    }

    @Test
    fun fixesContractionsAndReturnsBackwardAlternativesForAmbiguousTypos() = runBlocking {
        engine.initialize()

        for ((typo, expected) in listOf(
            "im" to "I'm",
            "Im" to "I'm",
            "ive" to "I've",
            "Ive" to "I've",
            "thats" to "that's",
            "youre" to "you're",
            "havent" to "haven't",
            "arent" to "aren't",
            "hes" to "he's",
            "shes" to "she's",
            "theres" to "there's",
        )) {
            for (profile in listOf("standard", "casual")) {
                val analysis = engine.analyze("$typo ", profile = profile, caret = typo.length + 1)
                val issue = analysis.issues.firstOrNull { it.value == typo }
                assertNotNull("Expected issue for '$typo' ($profile)", issue)
                assertEquals("Expected auto bestFix for '$typo' ($profile)", expected, issue!!.bestFix?.to)
            }
        }

        val imBackward = engine.nearestBackwardFix("im ", caret = 3, profile = "standard")
        assertTrue(imBackward.found)
        assertEquals("im", imBackward.from)
        assertEquals("I'm", imBackward.to)
        assertTrue(imBackward.automatic)
        assertTrue("Expected runner-up alternatives for 'im'", imBackward.alternatives.isNotEmpty())

        val ambiguousText = "the trck sat "
        val trckBackward = engine.nearestBackwardFix(ambiguousText, caret = ambiguousText.length, profile = "standard")
        assertTrue("Ambiguous prior typo should still surface primary guess", trckBackward.found)
        assertFalse("Ambiguous tie should be marked automatic=false", trckBackward.automatic)
        assertEquals("trck", trckBackward.from)
        assertEquals("track", trckBackward.to)
        val altWords = trckBackward.alternatives.map { it.to }
        assertTrue("Expected runner-up like truck or trick in $altWords", "truck" in altWords || "trick" in altWords)
    }

    @Test
    fun persistsDictionaryAndSessionDismissalsMatchContract() = runBlocking {
        engine.initialize()

        val sample = "zxqword obstreperous cat and obstreperous dog"
        assertTrue(engine.analyze(sample, profile = "standard").issues.any { it.value == "zxqword" })

        engine.addCustomWord("zxqword")
        assertFalse(engine.analyze(sample, profile = "standard").issues.any { it.value == "zxqword" })

        // Session-only repeat dismissal
        engine.ignoreRepeat("obstreperous")
        val afterDismiss = engine.analyze(sample, profile = "standard")
        assertFalse(afterDismiss.issues.any { it.value == "obstreperous" })

        // Persistent ignore & markNotRare
        engine.ignoreWord("florb")
        assertFalse(engine.analyze("florb", profile = "standard").issues.any { it.value == "florb" })
        engine.markNotRare("deliberate")

        // Verify persistence across a fresh QuickJS + McPheeEngine restart with same storage
        engine.close()
        engine = createEngine(storage)
        engine.initialize()

        val summary = engine.dictSummary()
        assertTrue(summary.customWords.contains("zxqword"))
        assertTrue(summary.ignoredWords.contains("florb"))
        assertTrue(summary.notRareWords.contains("deliberate"))
        assertFalse(engine.analyze(sample, profile = "standard").issues.any { it.value == "zxqword" })
        assertTrue(
            "Session repeat dismissal must NOT persist across restarts",
            engine.analyze(sample, profile = "standard").issues.any { it.value == "obstreperous" },
        )
    }

    @Test
    fun supportsCapsOriginsAndLocalFixPlan() = runBlocking {
        engine.initialize()

        val caps = engine.convertCaps("hello. world.", "traditional", profile = "standard")
        assertEquals("Hello. World.", caps.text)
        assertEquals(2, caps.changeCount)

        val origins = engine.originReport("We should commence soon.", profile = "standard")
        val commence = origins.suggestions.firstOrNull { it.key == "commence" }
        assertNotNull("Expected Anglo-Saxon swap suggestion for commence", commence)
        assertTrue(commence!!.alternatives.isNotEmpty())

        val plan = engine.planLocalFix("teh  cat", profile = "standard")
        assertEquals("the cat", plan.text)
        assertEquals(1, plan.wordChangeCount)
        assertEquals(1, plan.spaceRuns)
    }

    @Test
    fun singlePassAnalyzeForImeMatchesAndInvalidatesCacheOnDictChange() = runBlocking {
        engine.initialize()

        val text = "zxqtest walked to teh "
        val check = engine.analyzeForIme(
            text = text,
            profile = "standard",
            caret = text.length,
            backwardCaret = text.length,
            includeCaps = false,
        )
        val coldImeMs = engine.lastAnalyzeDurationMs
        assertEquals("the", check.analysis.issues.first { it.value == "teh" }.bestFix?.to)
        assertTrue("Expected zxqtest flagged initially", check.analysis.issues.any { it.value == "zxqtest" })
        assertTrue("Expected backwardFix found", check.backwardFix.found)
        assertEquals("teh", check.backwardFix.from)
        assertEquals("the", check.backwardFix.to)
        assertEquals(
            "Single-pass backwardFix must match standalone nearestBackwardFix",
            engine.nearestBackwardFix(text, text.length, profile = "standard"),
            check.backwardFix,
        )
        assertTrue("Expected caps styles skipped when includeCaps=false", check.analysis.caps.styles.isEmpty())

        // Identical repeat hits cache immediately (same object / 0ms duration)
        val cached = engine.analyzeForIme(
            text = text,
            profile = "standard",
            caret = text.length,
            backwardCaret = text.length,
            includeCaps = false,
        )
        val cachedImeMs = engine.lastAnalyzeDurationMs
        assertEquals(check, cached)
        assertEquals("Expected cached analyzeForIme to take 0ms", 0L, cachedImeMs)
        println("McPhee Native Kotlin analyzeForIme cold=${coldImeMs}ms cached=${cachedImeMs}ms")

        // Adding custom word must invalidate cache so zxqtest clears immediately
        engine.addCustomWord("zxqtest")
        val afterDict = engine.analyzeForIme(
            text = text,
            profile = "standard",
            caret = text.length,
            backwardCaret = text.length,
            includeCaps = false,
        )
        assertFalse("Cache must invalidate after addCustomWord", afterDict.analysis.issues.any { it.value == "zxqtest" })
    }

    /** Web editors hold a picture as one character of the text, and put characters without a width behind it. */
    @Test
    fun aPictureNeedsNoEndMarkBehindIt() = runBlocking {
        engine.initialize()
        suspend fun missingAt(text: String): List<Int> =
            engine.analyzeForIme(text, "strict", caret = text.length).analysis.issues.filter { it.kind == "punctuation" }.map { it.start }
        val picture = "\uFFFC"
        val finished = listOf(
            "We saw the river. $picture", "We saw the river.$picture$picture\n", "We saw the river.\uFEFF",
            "We saw the river.\n$picture\u200B", picture, "$picture\n", "\u200B",
        )
        for (text in finished) assertEquals(text, emptyList<Int>(), missingAt(text))
        // A sentence without its mark is found with a picture behind it as without.
        for (text in listOf("We saw the river", "We saw the river ", "We saw the river $picture", "$picture We saw it\uFEFF")) {
            assertEquals(text, listOf(text.indexOfLast(Char::isLetter)), missingAt(text))
        }
    }

    @Test
    fun strictSentenceStartsKeepWordsWithACapitalFurtherIn() = runBlocking {
        engine.initialize()
        suspend fun fixed(text: String) = engine.planLocalFix(text, profile = "strict").text

        // The form of the word itself is what a sentence starts with.
        for (text in listOf(
            "iPhone sales rose.",
            "We compared them. iPhone sales rose. eBay did not change.",
            "\"iPhone\" is a name.\n\niPad is another.",
        )) {
            assertEquals(text, fixed(text))
            val flagged = engine.analyze(text, profile = "strict", caret = null, includeFixes = true).issues.filter { it.kind == "capitalization" }
            assertEquals("$text: $flagged", 0, flagged.size)
        }
        // A correction that puts such a word there keeps its form too.
        engine.setPersonalTypo("ifone", "iPhone")
        assertEquals("iPhone sales rose.", fixed("ifone sales rose."))
        // Every other word still gets its capital, typed or corrected.
        assertEquals("The phone rang. Nobody was there.", fixed("the phone rang. nobody was there."))
        assertEquals("The phone rang. The iPhone too.", fixed("teh phone rang. teh iPhone too."))
        assertEquals("I think so.", fixed("i think so."))
        // The other profiles never capitalize sentence starts.
        assertEquals("the phone rang.", engine.planLocalFix("the phone rang.", profile = "standard").text)
    }

    @Test
    fun spellingFixesWriteAWordAsTheUserDoes() = runBlocking {
        engine.initialize()
        fun lists(saved: List<String> = emptyList(), contacts: List<String> = emptyList()) = engine.applyPersonalKnowledge(
            custom = saved, contacts = contacts, ignored = emptySet(), notRare = emptySet(), typos = emptyMap(), repeatExempt = emptySet(),
        )
        suspend fun offered(text: String, typo: String): List<String> =
            engine.analyze(text, profile = "standard", caret = null, includeFixes = true).issues
                .single { it.value == typo }.suggestions.map { it.to }
        suspend fun fixed(text: String) = engine.planLocalFix(text, profile = "standard").text

        assertEquals("The kitchen is big.", fixed("The kitchne is big."))
        lists(saved = listOf("McPhee", "iPhone", "Kitchen"), contacts = listOf("LeBlanc", "Will"))
        assertEquals("McPhee", offered("Ask mcphe about it.", "mcphe").first())
        assertEquals("LeBlanc", offered("Ask leblnac about it.", "leblnac").first())
        assertEquals("The Kitchen is big.", fixed("The kitchne is big."))
        // The first capital of a sentence is copied, except onto a word with a capital further in.
        assertEquals("McPhee", offered("Mcphe knows about it.", "Mcphe").first())
        assertEquals(listOf("iPhone"), offered("Iphoen sales rose.", "Iphoen").filter { it.equals("iphone", ignoreCase = true) })
        assertEquals("The iPhone rang.", fixed("Teh iPhone rang."))
        // A contact does not respell an ordinary word with its letters.
        assertEquals("It will work.", fixed("It wlil work."))
        lists(contacts = listOf("Kitchen"))
        assertEquals("The kitchen is big.", fixed("The kitchne is big."))
        // A typo the user taught is written as it was taught.
        engine.setPersonalTypo("wil", "WILL")
        assertEquals("It WILL work.", fixed("It wil work."))
    }

    @Test
    fun catchesStandaloneSContextualIdAndAcceptsModernWords() = runBlocking {
        engine.initialize()

        val email = "I've got s pickleball event today and I know that id love to go. Bring your id card."
        val analysis = engine.analyze(email, profile = "standard", caret = null, includeFixes = true)

        assertFalse("Modern word 'pickleball' must not be flagged", analysis.issues.any { it.value == "pickleball" })
        val sIssue = analysis.issues.firstOrNull { it.value == "s" }
        assertNotNull("Standalone lowercase 's' should be flagged (Issue 10)", sIssue)
        assertEquals("a", sIssue!!.bestFix?.to)

        val idIssues = analysis.issues.filter { it.value == "id" }
        assertEquals("Only contextual 'that id love' should be flagged, not 'your id card'", 1, idIssues.size)
        assertEquals("I'd", idIssues.first().bestFix?.to)
    }

    @Test
    fun aLoneSIsASlipForAOnlyBetweenWordsThatAStandsBetween() = runBlocking {
        engine.initialize()
        suspend fun fixes(text: String, caret: Int? = null) =
            engine.analyze(text, profile = "standard", caret = caret, includeFixes = true).issues
                .filter { it.value == "s" && it.kind == "word" }.map { it.bestFix?.to }

        for (slip in listOf("I've got s pickleball event.", "We made s list of them.", "She turned into s great cook.")) {
            assertEquals(slip, listOf("a"), fixes(slip))
        }
        for (meant in listOf(
            "Add the file(s) to the list.", "The key (s) is broken.", "It took 10 s longer.", "The s key is broken.",
            "Press s to save it.", "We have s, t and n.", "This is s.", "The word s are here.", "\"s\" is a letter.", "s",
        )) {
            assertEquals(meant, emptyList<String?>(), fixes(meant))
            assertEquals(meant, engine.planLocalFix(meant, profile = "standard").text)
        }
        // The word after it is still being typed.
        val typing = "We made s list"
        assertEquals(emptyList<String?>(), fixes(typing, caret = typing.length))
        assertEquals(listOf("a"), fixes("$typing ", caret = typing.length + 1))
        engine.addCustomWord("s")
        assertEquals(emptyList<String?>(), fixes("We made s list of them."))
    }

    @Test
    fun catchesContextualItsContractionsWithoutFlaggingPossessives() = runBlocking {
        engine.initialize()

        val contractions = listOf(
            "Skin is a bit fluffy or something like its less dense." to "it's",
            "Its chilly out today." to "It's",
            "So its pretty great to have a chance." to "it's",
            "Second because its actually a hard problem." to "it's",
            "Yeah its nice!" to "it's",
            "Its been good." to "It's",
            "Wait, its not doing anything." to "it's",
        )
        for ((sentence, expected) in contractions) {
            val analysis = engine.analyze(sentence, profile = "standard", caret = null, includeFixes = true)
            val issue = analysis.issues.firstOrNull { it.value.equals("its", ignoreCase = true) }
            assertNotNull("Expected contextual its->it's issue in: $sentence", issue)
            assertEquals("Expected $expected in: $sentence", expected, issue!!.bestFix?.to)
            assertTrue("Expected automatic=true for contextual its in: $sentence", issue.bestFix?.automatic == true)
        }

        val possessives = listOf(
            "The system was noticeable for its very high correctness.",
            "It went back of its own accord.",
            "It inherits features from its predecessor.",
            "Tell it that its only goal is safety.",
            "How does mcphee store its words?",
            "It lost its cool factor with its less dense foam.",
            "Check its missing files and know its worth.",
        )
        for (sentence in possessives) {
            val analysis = engine.analyze(sentence, profile = "standard", caret = null, includeFixes = true)
            assertFalse(
                "Possessive 'its' must NOT be flagged in: $sentence",
                analysis.issues.any { it.value.equals("its", ignoreCase = true) },
            )
        }
    }

    @Test
    fun splitsBottomRowSpaceTyposIncludingTitleCaseOnlybslightAndCompoundOiecebof() = runBlocking {
        engine.initialize()

        val sample = "Skin is a bit fluffy or something like its less dense.\nOnlybslight "
        val check = engine.analyzeForIme(
            text = sample,
            profile = "standard",
            caret = sample.length,
            backwardCaret = sample.length,
            includeCaps = false,
        )
        val onlyIssue = check.analysis.issues.firstOrNull { it.value == "Onlybslight" }
        assertNotNull("Expected issue for 'Onlybslight'", onlyIssue)
        assertEquals("Only slight", onlyIssue!!.bestFix?.to)
        assertFalse("TitleCase unknown split must stay non-automatic so Fix All won't clobber proper names", onlyIssue.bestFix!!.automatic)
        assertTrue("Expected backwardFix to surface 'Onlybslight' -> 'Only slight'", check.backwardFix.found)
        assertEquals("Onlybslight", check.backwardFix.from)
        assertEquals("Only slight", check.backwardFix.to)

        // Fix All auto-fixes contextual 'its' -> 'it's' without clobbering TitleCase unknown tokens
        val plan = engine.planLocalFix(sample, profile = "standard")
        assertTrue(plan.text.contains("like it's less dense."))
        assertTrue(plan.text.contains("Onlybslight"))

        // Compound 1-key typo + v/b/n-for-Space ("oiecebof" -> "piece of")
        val oiece = engine.analyze("Testing a oiecebof software ", profile = "standard", caret = 28, includeFixes = true)
        val oieceIssue = oiece.issues.firstOrNull { it.value == "oiecebof" }
        assertNotNull("Expected issue for 'oiecebof'", oieceIssue)
        assertEquals("piece of", oieceIssue!!.bestFix?.to)

        // Proper names like Portner and Antigravity must NOT get false bestFix splits
        val names = engine.analyze("Portner met Antigravity today.", profile = "standard", caret = null, includeFixes = true)
        assertNull("Proper name Portner must not get a bestFix split", names.issues.firstOrNull { it.value == "Portner" }?.bestFix)
        assertNull("Proper name Antigravity must not get a bestFix split", names.issues.firstOrNull { it.value == "Antigravity" }?.bestFix)
    }

    @Test
    fun runsNativeHarperGrammarEngineAcrossRealEnglishGrammarClassesAndUtf16EmojiOffsets() = runBlocking {
        engine.initialize()

        val text = "😀 I would of gone to the the park with an cat because he don't care. Lets prepare for valentine's day."
        val analysis = engine.analyze(text, profile = "standard", caret = null, includeFixes = true)
        val grammar = analysis.issues.filter { it.kind == "grammar" }
        assertTrue("Expected Harper grammar issues, got $grammar", grammar.size >= 5)

        fun assertGrammarFix(expectedFrom: String, expectedTo: String) {
            val issue = grammar.firstOrNull { it.value == expectedFrom }
            assertNotNull("Expected Harper grammar issue for '$expectedFrom' in $grammar", issue)
            assertEquals("Expected UTF-16 span match for '$expectedFrom'", expectedFrom, text.substring(issue!!.start, issue.end))
            assertEquals("Expected fix '$expectedTo' for '$expectedFrom'", expectedTo, issue.bestFix?.to)
            assertFalse("Expected explanation message for '$expectedFrom'", issue.message.isNullOrBlank())
        }

        assertGrammarFix("would of", "would have")
        assertGrammarFix("the the", "the")
        assertGrammarFix("an", "a")
        assertGrammarFix("don't", "doesn't")
        assertGrammarFix("Lets", "Let's")
        assertGrammarFix("valentine's day", "Valentine's Day")

        // Verify Fix All fixes safe automatic grammar rules while leaving ambiguous RepeatedWords manual
        val plan = engine.planLocalFix(text, profile = "standard")
        assertTrue(plan.text.contains("would have gone"))
        assertTrue(plan.text.contains("a cat"))
        assertTrue(plan.text.contains("doesn't care"))
        assertTrue(plan.text.contains("Let's prepare"))
        assertTrue(plan.text.contains("Valentine's Day"))

        // Verify double-determiner catch ("eliminate the its threat") and "you guys" non-regression
        val doubleDet = engine.analyze("Failing to eliminate the its threat if you guys happen to go.", profile = "standard")
        assertTrue(
            "Expected Harper to flag 'the its'",
            doubleDet.issues.any { it.kind == "grammar" && it.value == "the its" },
        )
        assertFalse(
            "Benign 'you guys' must not be flagged",
            doubleDet.issues.any { it.value.equals("guys", ignoreCase = true) },
        )

        // Audit #989 regressions:
        // 1. Unpaired UTF-16 surrogate before a grammar issue must preserve exact UTF-16 offsets.
        val unpairedInput = "\uD800 could of gone home."
        val unpairedAnalysis = engine.analyze(unpairedInput, profile = "standard")
        val couldOf = unpairedAnalysis.issues.firstOrNull { it.bestFix?.to == "could have" }
        assertNotNull("Expected Harper to catch 'could of' after unpaired surrogate", couldOf)
        assertEquals("could of", unpairedInput.substring(couldOf!!.start, couldOf.end))
        assertEquals(2, couldOf.start)
        assertEquals(10, couldOf.end)

        // 2. Attributive possessive "its already impressive record" must NOT become "it's",
        // while predicative "Its already late." and double-determiner "Its already a problem." DO catch "It's".
        val possessive = engine.analyze("I admired its already impressive record.", profile = "standard")
        assertFalse(
            "Possessive 'its already impressive record' must not be rewritten to contraction",
            possessive.issues.any { it.value.equals("its", ignoreCase = true) && it.bestFix?.to?.equals("it's", ignoreCase = true) == true },
        )
        val predLate = engine.analyze("Its already late.", profile = "standard")
        assertTrue(
            "Predicative 'Its already late.' should flag It's",
            predLate.issues.any { it.bestFix?.to == "It's" },
        )
        val predDet = engine.analyze("Its already a problem.", profile = "standard")
        assertTrue(
            "Double-determiner 'Its already a problem.' should flag It's",
            predDet.issues.any { it.bestFix?.to == "It's" },
        )
    }

    @Test
    fun hardeningRegressionsCoverUnicodeSurrogatesCapsExclusionsBatchClassifyAndJniSafety() = runBlocking {
        engine.initialize()

        // 1. Non-ASCII / multibyte UTF-8 stemmer inputs never crash.
        assertNull(engine.wordOrigin("ab1\u1000s"))
        val nonAsciiReport = engine.originReport("The café and ab1\u1000s arrived.")
        assertTrue("Expected café counted in totalWords", nonAsciiReport.totalWords >= 3)

        // 2. Lone UTF-16 surrogates are preserved verbatim by planLocalFix and convertCaps.
        val fixPlan = engine.planLocalFix("\uD800 could of gone home.", profile = "standard")
        assertEquals("\uD800 could have gone home.", fixPlan.text)
        val capsConv = engine.convertCaps("hello. world \uD800. again.", styleId = "traditional", profile = "standard")
        assertEquals("Hello. World \uD800. Again.", capsConv.text)
        assertEquals(3, capsConv.changeCount)

        // 3. Core URL/email exclusions protect convertCaps and originReport.
        val urlCaps = engine.convertCaps("https://example.com/foo is live. bar.", styleId = "traditional", profile = "standard")
        assertEquals("https://example.com/foo is live. Bar.", urlCaps.text)
        val urlOrigin = engine.originReport("https://example.com/commence house.")
        assertEquals("URL words must be excluded from originReport", 1, urlOrigin.totalWords)

        // 4. Short 4-letter plurals ('owls'/'jugs'/'yaks') match Rust plural_key for repeat exemption.
        val repeatText = "The owls perched while owls watched silently."
        val beforeExempt = engine.analyze(repeatText, profile = "standard")
        assertTrue("Expected owls echo before exemption", beforeExempt.issues.any { it.kind == "echo" || it.kind == "obscure" })
        engine.markRepeatExempt("owls")
        val afterExempt = engine.analyze(repeatText, profile = "standard")
        assertFalse(
            "Expected markRepeatExempt('owls') to exempt owls cleanly",
            afterExempt.issues.any { (it.kind == "echo" || it.kind == "obscure") && it.value.equals("owls", ignoreCase = true) },
        )

        // 5. McPheeThesaurus title-case helper and unbounded prevWord extraction.
        assertEquals("Home", McPheeThesaurus.matchWordCase("House", "home"))
        assertEquals("HOME", McPheeThesaurus.matchWordCase("HOUSE", "home"))
        val longPrev = "supercalifragilisticexpialidociousmorethanthirtytwo"
        val span = McPheeThesaurus.extractTargetWordSpan("$longPrev house.", longPrev.length + 2, longPrev.length + 2)
        assertNotNull(span)
        assertEquals(longPrev, span!!.prevWord)

        // 6. Atomic configure: invalid style cycle throws and preserves prior custom words.
        engine.addCustomWord("zyxatomicword")
        val cyclicBundle = PersonalStyleBundle(
            schemaVersion = 1,
            preferredForms = listOf(
                PreferredFormRule(id = "p1", from = "gray", to = "grey", profiles = listOf("standard")),
                PreferredFormRule(id = "p2", from = "grey", to = "gray", profiles = listOf("standard")),
            ),
        )
        var configureFailed = false
        try {
            engine.setPersonalFormIndex(PersonalFormIndex.fromBundle(cyclicBundle))
        } catch (_: IllegalStateException) {
            configureFailed = true
        }
        assertTrue("Expected invalid cyclic personalStyle configure to throw", configureFailed)
        val afterFailedCfg = engine.analyze("zyxatomicword is still known.", profile = "standard")
        assertFalse(
            "Atomic failed configure must preserve prior custom words",
            afterFailedCfg.issues.any { it.value == "zyxatomicword" },
        )

        // 7. Deterministic Hunspell export order and classifyBatch parity with single-word calls.
        val dict = TestLexiconAssets.dict2026Hunspell
        val expA = ArrayList<Pair<String, String>>()
        val expB = ArrayList<Pair<String, String>>()
        dict.forEachCapitalizedWord { k, v -> expA.add(k to v) }
        dict.forEachCapitalizedWord { k, v -> expB.add(k to v) }
        assertEquals("Capitalized export must be deterministic", expA, expB)
        val probeWords = listOf("apple", "london", "github", "nonexistentxyzword", "the")
        val batch = dict.classifyBatch(probeWords)
        for (i in probeWords.indices) {
            val w = probeWords[i]
            val f = batch.flags[i].toInt()
            assertEquals("suggestable mismatch for $w", dict.isSuggestable(w), (f and HunspellDictionary.FLAG_SUGGESTABLE) != 0)
            assertEquals("hasCap mismatch for $w", dict.hasCapitalizedForm(w), (f and HunspellDictionary.FLAG_HAS_CAP) != 0)
            assertEquals("noSuggest mismatch for $w", dict.isNoSuggestLower(w), (f and HunspellDictionary.FLAG_NO_SUGGEST) != 0)
            assertEquals("hasLower mismatch for $w", dict.hasLowercaseWord(w), (f and HunspellDictionary.FLAG_HAS_LOWER) != 0)
            assertEquals("capDisplay mismatch for $w", dict.capitalizedDisplay(w), batch.capitalizedDisplays[i])
        }

        // 8. Monotonic non-recycled JNI handles and fail-loud invalid handles.
        val h1 = McpheeNativeBridge.createEngine()
        McpheeNativeBridge.destroyEngine(h1)
        val h2 = McpheeNativeBridge.createEngine()
        try {
            assertTrue("Handles must never recycle ($h2 > $h1)", h2 > h1)
            var threwInvalid = false
            try {
                McpheeNativeBridge.dispatch(h1, "stats")
            } catch (e: IllegalStateException) {
                threwInvalid = e.message.orEmpty().contains("MCPHEE_JNI_INVALID_HANDLE")
            }
            assertTrue("Destroyed handle must fail loudly with MCPHEE_JNI_INVALID_HANDLE", threwInvalid)
        } finally {
            McpheeNativeBridge.destroyEngine(h2)
        }

        // 9. Withheld fields bypass in-memory analysis caches completely.
        val (analyzeBefore, imeBefore) = engine.cacheSizesForTest()
        val withheldRes = engine.analyze("teh private draft secret", profile = "standard", withheld = true)
        assertTrue(withheldRes.issues.any { it.value == "teh" })
        val withheldIme = engine.analyzeForIme("teh private draft secret", profile = "standard", withheld = true)
        assertTrue(withheldIme.backwardFix.found)
        assertEquals(analyzeBefore to imeBefore, engine.cacheSizesForTest())
    }

    private fun createEngine(store: McPheeStorage): McPheeEngine {
        val assetRoot = Path.of("src/main/assets")
        check(Files.isDirectory(assetRoot)) {
            "Expected src/main/assets under working dir ${Path.of("").toAbsolutePath()}"
        }
        val loader = object : McPheeAssetLoader {
            override fun readBytes(relativePath: String): ByteArray {
                val clean = relativePath.removePrefix("/").removePrefix("mcphee/")
                return Files.readAllBytes(assetRoot.resolve("mcphee").resolve(clean))
            }

            override fun readText(relativePath: String): String =
                String(readBytes(relativePath), Charsets.UTF_8)
        }
        val logger = object : McPheeLogger {
            override fun info(msg: String) {}
            override fun error(msg: String, t: Throwable?) {
                t?.printStackTrace()
            }
        }
        return McPheeEngine(loader, store, logger)
    }

    private class InMemoryStorage : McPheeStorage {
        private val map = linkedMapOf<String, String>()
        override fun getItem(key: String): String? = map[key]
        override fun setItem(key: String, value: String) {
            map[key] = value
        }
        override fun removeItem(key: String) {
            map.remove(key)
        }
    }
}
