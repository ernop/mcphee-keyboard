package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.HarperGrammarBridge
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel.FieldCaps
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.SwipeDecoder
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProperNounAndCollisionLearningTest {

    private fun newSuggester(): TapWordSuggester = TapWordSuggester.fromAssets(
        en30kText = TestLexiconAssets.en30kText,
        bigramsText = TestLexiconAssets.bigramsText,
        lexiconFilter = TestLexiconAssets.lexiconFilter,
        rule = TestLexiconAssets.meantWordRule,
        commonNamesText = TestLexiconAssets.commonNamesText,
    )

    private fun newSwipeDecoder(): SwipeDecoder = SwipeDecoder.fromAssets(
        en30kText = TestLexiconAssets.en30kText,
        bigramsText = TestLexiconAssets.bigramsText,
        lexiconFilter = TestLexiconAssets.lexiconFilter,
        commonNamesText = TestLexiconAssets.commonNamesText,
    )

    private fun c16AstraPrimaryString(word: String): Pair<String, List<SwipePoint>> {
        val geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
        val raw = StringBuilder(word.length)
        val pts = ArrayList<SwipePoint>(word.length)
        for (ch in word.lowercase()) {
            val idx = ch - 'a'
            raw.append(geom.tapLetterOf(ch))
            pts.add(SwipePoint(geom.keyX(idx), geom.keyY(idx)))
        }
        return raw.toString() to pts
    }

    @Test
    fun customProperNounAutoRestoresCasingDecodesMergedKeysTyposPrefixesAndSwipes() {
        val suggester = newSuggester()
        suggester.updateUserLists(customWords = listOf("SpaceX"), ignoredWords = emptyList())

        assertEquals("SpaceX", suggester.written("SpaceX"))
        // Space restores the capitals of the lowercase form.
        val restored = suggester.suggestForBoundary("spacex")
        assertEquals("SpaceX", restored.firstOrNull()?.word)
        assertTrue("spacex -> SpaceX should auto-commit", restored.first().autoCommit)

        // Contrasting cases: ALL-CAPS and session-reverted must NOT auto-commit.
        val allCaps = suggester.suggestForBoundary("SPACEX")
        assertFalse("SPACEX must not auto-commit to SpaceX", allCaps.any { it.autoCommit && it.word == "SpaceX" })
        val reverted = suggester.suggestForBoundary("spacex", kept = true)
        assertFalse("Session-reverted spacex must not auto-commit", reverted.any { it.autoCommit && it.word == "SpaceX" })

        // Fuzzy typo recovery and prefix completion.
        val typo = suggester.suggestForBoundary("spacx")
        assertTrue("Fuzzy typo spacx should suggest SpaceX, got $typo", typo.any { it.word == "SpaceX" })
        val prefix = suggester.suggest("spac")
        assertTrue("Prefix spac should suggest SpaceX, got $prefix", prefix.any { it.word == "SpaceX" })

        // Merged-key C16 Astra decoding + merged-key prefix completion.
        val c16Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
        suggester.updateLayoutGeometry(c16Geom)
        val (mergedRaw, mergedPts) = c16AstraPrimaryString("spacex")
        val mergedRes = suggester.suggestForBoundary(mergedRaw, presses = pressesAt(mergedRaw, mergedPts))
        assertTrue(
            "C16 Astra merged taps '$mergedRaw' should decode SpaceX, got $mergedRes",
            mergedRes.any { it.word == "SpaceX" },
        )
        val (mergedPrefixRaw, mergedPrefixPts) = c16AstraPrimaryString("spac")
        val mergedPrefix = suggester.suggest(mergedPrefixRaw, presses = pressesAt(mergedPrefixRaw, mergedPrefixPts))
        assertTrue(
            "C16 Astra merged prefix '$mergedPrefixRaw' should suggest SpaceX, got $mergedPrefix",
            mergedPrefix.any { it.word == "SpaceX" },
        )

        // SwipeDecoder preserves canonical "SpaceX" casing for both custom and organically learned words.
        val swipe = newSwipeDecoder()
        val path = buildList {
            val geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
            for (ch in "spacex") {
                val idx = ch - 'a'
                val x = geom.keyX(idx)
                val y = geom.keyY(idx)
                add(SwipePoint(x, y))
                add(SwipePoint(x, y))
            }
        }
        val freshSuggester = newSuggester()
        val builder = PersonalTypingModel.Builder { w -> freshSuggester.isVerifiedWord(w) }
        builder.addTypedText("I watched SpaceX launch today", 1L, PersonalTypingModel.TextSource.SESSION_FINAL_TEXT)
        builder.addTypedText("Then SpaceX landed boosters cleanly", 2L, PersonalTypingModel.TextSource.SESSION_FINAL_TEXT)
        builder.addTypedText("Every SpaceX rocket uses GPT-6 telemetry", 3L, PersonalTypingModel.TextSource.SESSION_FINAL_TEXT)
        builder.addTypedText("Our GPT-6 notes mention O'Brien", 4L, PersonalTypingModel.TextSource.SESSION_FINAL_TEXT)
        builder.addTypedText("Testing GPT-6 performance with SpaceX", 5L, PersonalTypingModel.TextSource.SESSION_FINAL_TEXT)
        val learnedModel = builder.build()

        assertTrue("SpaceX must be learned organically", "spacex" in learnedModel.learnedWords)
        assertEquals("SpaceX", learnedModel.displayForLearnedWord("spacex"))
        assertTrue("GPT-6 with digit/hyphen must be learned organically", "gpt-6" in learnedModel.learnedWords)
        assertEquals("GPT-6", learnedModel.displayForLearnedWord("gpt-6"))

        swipe.updatePersonalModel(learnedModel)
        val swipeRes = swipe.decode(path, maxResults = 5)
        assertTrue(
            "SwipeDecoder should return canonical SpaceX from learned model, got $swipeRes",
            swipeRes.any { it.word == "SpaceX" },
        )
    }

    @Test
    fun bayesianCollisionPreferenceReordersAndFlipsBackWithRecencyDecay() {
        val suggester = newSuggester()
        val c16Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
        suggester.updateLayoutGeometry(c16Geom)

        val (raw, pts) = c16AstraPrimaryString("year")
        // Verify 'year' and 'hear' truly collide on C16 Astra (H and Y share the HUY key).
        assertEquals(raw, c16AstraPrimaryString("hear").first)

        val baseline = suggester.suggestForBoundary(raw, presses = pressesAt(raw, pts))
        assertEquals("Baseline rank 0 on C16 Astra should be 'year', got $baseline", "year", baseline.firstOrNull()?.word)
        assertTrue("Baseline candidates must include 'hear', got $baseline", baseline.any { it.word == "hear" })

        // User chooses 'hear' (rank 1) over 'year' (rank 0) 3 times.
        val preferHearBuilder = PersonalTypingModel.Builder { w -> suggester.isVerifiedWord(w) }
        repeat(3) { i ->
            preferHearBuilder.addTypedText("hear")
            preferHearBuilder.addCorrection(
                PersonalTypingModel.CorrectionSample(
                    kind = "tap_suggestion_accepted",
                    beforeWord = raw,
                    afterWord = "hear",
                    operationId = "ts_$i",
                    offeredJson = """["year","hear"]""",
                    chosenRank = 1,
                    tsMs = 1_000L + i * 100L,
                ),
            )
        }
        val preferHearModel = preferHearBuilder.build()
        assertTrue(
            "Pairwise preference bits must favor hear over year (positive preference for winner)",
            preferHearModel.signedPairwisePreferenceBits("hear", "year") > 1.0f,
        )
        suggester.updatePersonalModel(preferHearModel)
        val reordered = suggester.suggestForBoundary(raw, presses = pressesAt(raw, pts))
        assertEquals("After 3 choices, 'hear' must move ahead of 'year', got $reordered", "hear", reordered.firstOrNull()?.word)

        // Now user later picks 'year' over 'hear' 5 times -> recency decay flips rank 0 back to 'year'.
        val flipBackBuilder = PersonalTypingModel.Builder { w -> suggester.isVerifiedWord(w) }
        repeat(3) { i ->
            flipBackBuilder.addTypedText("hear")
            flipBackBuilder.addCorrection(
                PersonalTypingModel.CorrectionSample(
                    kind = "tap_suggestion_accepted",
                    beforeWord = raw,
                    afterWord = "hear",
                    operationId = "old_$i",
                    offeredJson = """["year","hear"]""",
                    chosenRank = 1,
                    tsMs = 1_000L + i * 100L,
                ),
            )
        }
        repeat(5) { i ->
            flipBackBuilder.addTypedText("year")
            flipBackBuilder.addCorrection(
                PersonalTypingModel.CorrectionSample(
                    kind = "tap_suggestion_accepted",
                    beforeWord = raw,
                    afterWord = "year",
                    operationId = "new_$i",
                    offeredJson = """["hear","year"]""",
                    chosenRank = 1,
                    tsMs = 5_000L + i * 100L,
                ),
            )
        }
        val flipBackModel = flipBackBuilder.build()
        suggester.updatePersonalModel(flipBackModel)
        val flipped = suggester.suggestForBoundary(raw, presses = pressesAt(raw, pts))
        assertEquals("Recency decay must flip rank 0 back to 'year', got $flipped", "year", flipped.firstOrNull()?.word)

        // Auto-correct revert also teaches pairwise preference for the restored word.
        val revertBuilder = PersonalTypingModel.Builder { w -> suggester.isVerifiedWord(w) }
        repeat(3) { i ->
            val opId = "ac_rev_$i"
            revertBuilder.addCorrection(
                PersonalTypingModel.CorrectionSample(
                    kind = "auto_correct",
                    beforeWord = "hear",
                    afterWord = "year",
                    operationId = opId,
                    tsMs = 2_000L + i * 100L,
                ),
            )
            revertBuilder.addCorrection(
                PersonalTypingModel.CorrectionSample(
                    kind = "auto_correct_reverted",
                    beforeWord = "year",
                    afterWord = "hear",
                    targetOperationId = opId,
                    tsMs = 2_050L + i * 100L,
                ),
            )
        }
        val revertModel = revertBuilder.build()
        assertTrue(
            "Auto-correct reverts must boost restored word over replaced word",
            revertModel.signedPairwisePreferenceBits("hear", "year") > 1.0f,
        )
    }

    @Test
    fun theWordBeforeAndTheNextOneTellWordsOfTheSameKeysApart() {
        val ver = HarperGrammarBridge.ensureLoaded()
        assertTrue("Expected harper-core version, got $ver", ver.startsWith("harper-core-"))

        val direct = HarperGrammarBridge.scoreCandidates("take a", "", listOf("banana", "apple"))
        assertEquals(2, direct.size)
        assertTrue("take a banana (${direct[0]}) must beat take a apple (${direct[1]})", direct[0] < direct[1])

        val suggester = newSuggester()
        val c16Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
        suggester.updateLayoutGeometry(c16Geom)

        val (hyRaw, hyPts) = c16AstraPrimaryString("year")
        assertEquals("year", suggester.written(hyRaw, "this ", pressesAt(hyRaw, hyPts)))
        assertEquals("hear", suggester.written(hyRaw, "I can ", pressesAt(hyRaw, hyPts)))

        // The next word tells more, once it is typed (KeyboardService.updateRetrospectiveCollisionAfterSpace).
        assertEquals(c16AstraPrimaryString("wide").first, c16AstraPrimaryString("ride").first)
        val (ride, wide) = HarperGrammarBridge.scoreCandidates("a", "road", listOf("ride", "wide")).toList()
        assertTrue("a wide road ($wide) must beat a ride road ($ride)", wide < ride)
    }

    @Test
    fun aSentencesFirstCapitalIsNotAWordsOwnCasing() {
        val suggester = newSuggester()
        val builder = PersonalTypingModel.Builder { w -> suggester.isVerifiedWord(w) }
        var sid = 0L
        fun add(text: String) = builder.addTypedText(text, ++sid, PersonalTypingModel.TextSource.SESSION_FINAL_TEXT)
        // Capitalized only where a sentence starts, lowercase elsewhere: no casing of its own.
        add("Zorvex is ready now")
        add("Done. Zorvex works again")
        add("Is it fine?  \"Zorvex says yes\"")
        add("we shipped zorvex today")
        // Capitalized inside a sentence: a name.
        add("I met Kelbrin at noon")
        add("Kelbrin called me back")
        add("lunch with Kelbrin again")
        // Capitals inside the word count even where a sentence starts.
        add("McFlurb opened early")
        add("Later.\nMcFlurb closed")
        add("(McFlurb) was the name")
        val model = builder.build()
        for (w in listOf("zorvex", "kelbrin", "mcflurb")) assertTrue("$w learned", w in model.learnedWords)
        assertEquals("zorvex", model.displayForLearnedWord("zorvex"))
        assertEquals("Kelbrin", model.displayForLearnedWord("kelbrin"))
        assertEquals("McFlurb", model.displayForLearnedWord("mcflurb"))
    }

    @Test
    fun aWordAfterALinkOrInATitleFieldIsJudgedByWhatReallyCameBefore() {
        val suggester = newSuggester()
        val builder = PersonalTypingModel.Builder { w -> suggester.isVerifiedWord(w) }
        var sid = 0L
        fun add(text: String, caps: PersonalTypingModel.FieldCaps = PersonalTypingModel.FieldCaps.SENTENCES) =
            builder.addTypedText(text, ++sid, PersonalTypingModel.TextSource.SESSION_FINAL_TEXT, fieldCaps = caps)
        // A removed link does not make the next word a sentence start.
        add("https://example.test Quillon arrived")
        add("https://example.test/a Quillon left early")
        add("www.example.test Quillon again")
        // A field that capitalizes every word puts those capitals there itself.
        add("Notes On Vantrel Today", PersonalTypingModel.FieldCaps.WORDS)
        add("Vantrel Planning", PersonalTypingModel.FieldCaps.WORDS)
        add("the vantrel plan is fine")
        add("New McVantrex Draft", PersonalTypingModel.FieldCaps.WORDS)
        add("Old McVantrex Copy", PersonalTypingModel.FieldCaps.WORDS)
        add("a McVantrex sketch")
        val model = builder.build()
        for (w in listOf("quillon", "vantrel", "mcvantrex")) assertTrue("$w learned", w in model.learnedWords)
        assertEquals("Quillon", model.displayForLearnedWord("quillon"))
        assertEquals("vantrel", model.displayForLearnedWord("vantrel"))
        assertEquals("inner capitals are never automatic", "McVantrex", model.displayForLearnedWord("mcvantrex"))
    }

    @Test
    fun aFieldsOwnCapitalsFollowItsTypeAndTheAutomaticCapitalsSetting() {
        val text = android.text.InputType.TYPE_CLASS_TEXT
        val words = android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        val chars = android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        assertEquals(FieldCaps.WORDS, FieldCaps.of(text or words, autoCapEnabled = true))
        assertEquals("not recorded, so it may have been on", FieldCaps.WORDS, FieldCaps.of(text or words, autoCapEnabled = null))
        assertEquals(FieldCaps.SENTENCES, FieldCaps.of(text or words, autoCapEnabled = false))
        assertEquals(FieldCaps.CHARACTERS, FieldCaps.of(text or chars, autoCapEnabled = true))
        val signedNumber = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
        assertEquals("a signed number is not capitals", FieldCaps.SENTENCES, FieldCaps.of(signedNumber, autoCapEnabled = true))
        assertEquals(FieldCaps.UNKNOWN, FieldCaps.of(null, autoCapEnabled = true))

        // A sentence's first capital is no evidence in any field; an all-caps field's capitals are none either.
        for (mode in FieldCaps.entries) {
            assertTrue("$mode", PersonalTypingModel.isAutomaticCapitals("Zorvexa", sentenceStart = true, fieldCaps = mode))
            assertFalse("$mode", PersonalTypingModel.isAutomaticCapitals("McFlurb", sentenceStart = true, fieldCaps = mode))
            assertFalse("$mode", PersonalTypingModel.isAutomaticCapitals("zorvexa", sentenceStart = true, fieldCaps = mode))
        }
        assertTrue(PersonalTypingModel.isAutomaticCapitals("NASA", sentenceStart = false, fieldCaps = FieldCaps.CHARACTERS))
        assertFalse(PersonalTypingModel.isAutomaticCapitals("NASA", sentenceStart = false, fieldCaps = FieldCaps.SENTENCES))
        assertFalse(PersonalTypingModel.isAutomaticCapitals("Zorvexa", sentenceStart = false, fieldCaps = FieldCaps.CHARACTERS))
    }

    @Test
    fun theJoinedRuleOfTwoFieldsPutsTheCapitalsEitherWouldPut() {
        for (a in FieldCaps.entries) for (b in FieldCaps.entries) {
            for (surface in listOf("Zorvexa", "ZORVEXA", "zorvexa", "McFlurb", "Z")) for (start in listOf(true, false)) {
                assertEquals(
                    "$a + $b, $surface, start $start",
                    PersonalTypingModel.isAutomaticCapitals(surface, start, a) ||
                        PersonalTypingModel.isAutomaticCapitals(surface, start, b),
                    PersonalTypingModel.isAutomaticCapitals(surface, start, a.union(b)),
                )
            }
        }
    }

    @Test
    fun aMessageContinuedInAFieldWithOtherCapitalsRulesKeepsTheEarlierFieldsCapitalsAutomatic() {
        // The message's first part is typed in a field that capitalizes every word, the rest after a
        // restart that dropped that rule: the earlier part's capitals are still the field's own.
        fun learnedDisplay(firstPartCaps: FieldCaps): String? {
            val suggester = newSuggester()
            val builder = PersonalTypingModel.Builder { w -> suggester.isVerifiedWord(w) }
            var sid = 0L
            for ((m, verb) in listOf("Meet", "Call", "Ask").withIndex()) {
                val first = ++sid
                val second = ++sid
                builder.pressKeys(first, "$verb Zorbix ")
                builder.addSessionText("$verb Zorbix", first, PersonalTypingModel.TextSource.SESSION_FINAL_TEXT, "m$m", firstPartCaps)
                builder.pressKeys(second, "today ")
                builder.addSessionText(
                    "$verb Zorbix today", second, PersonalTypingModel.TextSource.SESSION_FINAL_TEXT, "m$m", FieldCaps.SENTENCES,
                )
            }
            val model = builder.build()
            assertTrue("zorbix learned", "zorbix" in model.learnedWords)
            return model.displayForLearnedWord("zorbix")
        }
        assertEquals("zorbix", learnedDisplay(FieldCaps.WORDS))
        assertEquals("typed under the same rule throughout, the capital is chosen", "Zorbix", learnedDisplay(FieldCaps.SENTENCES))
    }

    @Test
    fun aNameTheKeysSpellExactlyGivesWayToAWordTheUserWrites() {
        // On C16X Local, e and w share a key: "ees" pressed there spells the name Wes exactly, and "was" is one press away.
        val geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_LOCAL)
        assertTrue(geom.sameKey('e', 'w'))
        assertFalse(geom.sameKey('e', 'a'))
        val raw = "wes".map { geom.tapLetterOf(it) }.joinToString("")
        val presses = pressesAt(raw, "wes".map { SwipePoint(geom.keyX(it - 'a'), geom.keyY(it - 'a')) })

        // With nothing known of the user, the name the keys spell leads every ordinary word.
        val bare = newSuggester().also { it.updateLayoutGeometry(geom) }
        assertEquals("Wes", bare.written(raw, presses = presses))

        val suggester = newSuggester().also { it.updateLayoutGeometry(geom) }
        val builder = PersonalTypingModel.Builder { w -> suggester.isVerifiedWord(w) }
        val texts = listOf("we said it was late", "we knew it was here", "it was what we had", "we thought it was fine")
        for (i in 0 until 40) builder.addTypedText(texts[i % texts.size], i + 1L, PersonalTypingModel.TextSource.SESSION_FINAL_TEXT)
        suggester.updatePersonalModel(builder.build())
        for (before in listOf("", "with ")) {
            val decision = suggester.decide(raw, before, presses = presses)
            assertEquals("after '$before'", "was", decision.written)
            assertTrue("the name stays offered after '$before'", decision.row.any { it.word == "Wes" })
        }
    }
}
