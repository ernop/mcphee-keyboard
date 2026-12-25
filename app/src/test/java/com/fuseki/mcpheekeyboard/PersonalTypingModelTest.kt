package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class PersonalTypingModelTest {

    private fun loadSuggester(): TapWordSuggester =
        TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            TestLexiconAssets.meantWordRule,
        )

    @Test
    fun learnsPersonalVocabularyBigramsConfusionsAndSuppressesGarbageOrReverts() {
        val suggester = loadSuggester()
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isKnownWord(w) })

        // Clean repeated sessions teach personal vocabulary & bigrams; single-session gibberish is rejected.
        builder.addTypedText("Meeting for pickleball lanes with friends today.")
        builder.addTypedText("Checking traffic lanes and speeds before driving.")
        builder.addTypedText("One-off typo xyzqwk should never enter unigrams.")
        builder.addTypedText("Checking traffic lanes again.")

        // Repeatedly accepting k->l slips teaches the 26x26 confusion matrix generally.
        repeat(4) {
            builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "kike", "like"))
            builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "pkan", "plan"))
        }
        // An accepted pair that gets reverted later must be suppressed.
        builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "teh", "the"))
        builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct_reverted", "the", "teh"))

        val model = builder.build()
        assertTrue(model.isReady)
        assertTrue(model.unigramBoostBits("lanes") > 0.4f)
        assertEquals(0f, model.unigramBoostBits("xyzqwk"), 1e-4f)
        assertTrue(model.bigramBoostBits("traffic", "lanes") > 0.5f)
        assertTrue(model.topNextWords("traffic", 2).contains("lanes"))
        assertTrue("k->l confusion discount should generalize", model.substitutionCostDiscount('k', 'l') > 0.25f)
        assertNull("Reverted correction must be suppressed", model.verifiedCorrection("teh"))
        assertEquals("like", model.verifiedCorrection("kike")?.target)
    }

    @Test
    fun personalModelContextAndFuzzyPrefixesImproveGeneralTypoRecovery() {
        val suggester = loadSuggester()
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isKnownWord(w) })
        repeat(4) {
            builder.addTypedText("Checking highway lanes and traffic speeds.")
        }
        repeat(3) {
            builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "kike", "like"))
            builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "bice", "nice"))
        }
        suggester.updatePersonalModel(builder.build())

        // Weighted OSA-2 adjacent slips + duplicate deletion (zero word hardcoding)
        val gerssWords = suggester.suggest("gerss", maxResults = 4).map { it.word.lowercase() }
        assertTrue("Expected 'gets' for 'gerss', got $gerssWords", "gets" in gerssWords)

        val kabesWords = suggester.suggest("kabes", textBefore = "highway", seenWords = setOf("lanes"), maxResults = 4)
            .map { it.word.lowercase() }
        assertTrue("Expected 'lanes' for 'kabes' in context, got $kabesWords", "lanes" in kabesWords)

        // General keyboard-neighbor fuzzy prefix completion
        val hapoenWords = suggester.suggest("hapoen", maxResults = 4).map { it.word.lowercase() }
        assertTrue("Expected 'happening' or 'happen' for 'hapoen', got $hapoenWords", "happen" in hapoenWords || "happening" in hapoenWords)

        val lwtWords = suggester.suggest("lwt", maxResults = 4).map { it.word.lowercase() }
        assertTrue("Expected 'later' or 'let' for 'lwt', got $lwtWords", "later" in lwtWords || "let" in lwtWords)

        // The learned aim points move the word check to where the user presses.
        val samples = mutableListOf<Triple<Char, Float, Float>>()
        for (ch in 'a'..'z') {
            val idx = ch - 'a'
            val kx = SwipeGeometry.keyX(idx)
            val ky = SwipeGeometry.keyY(idx)
            // User systematically taps 0.22u left of every key center.
            repeat(30) { samples.add(Triple(ch, kx - 0.22f, ky)) }
        }
        suggester.updateTouchCalibration(learnedFrom(samples))
        val biasedPts = "test".map { c ->
            val idx = c - 'a'
            SwipePoint(SwipeGeometry.keyX(idx) - 0.22f, SwipeGeometry.keyY(idx))
        }
        val spatial = suggester.suggest("test", presses = pressesAt("test", biasedPts), maxResults = 3)
        assertEquals("test", spatial.first().word.lowercase())
    }

    @Test
    fun revertedCorrectionRemovesUnigramConfusionAndPairTraining() {
        val suggester = loadSuggester()
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isKnownWord(w) })

        // Accept then revert: Audit #662 repro (`thos -> this` must not leak o->i confusion or unigram boost).
        builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "thos", "this"))
        builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct_reverted", "this", "thos"))

        // Undo in opposite arrival order (edit_undone recorded before or after acceptance).
        builder.addCorrection(PersonalTypingModel.CorrectionSample("edit_undone", "barn", "bark"))
        builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "bark", "barn"))

        val revertedOnlyModel = builder.build()
        assertNull("Reverted pair must not become a verified correction", revertedOnlyModel.verifiedCorrection("thos"))
        assertEquals("Reverted o->i confusion must not leak", 0f, revertedOnlyModel.substitutionCostDiscount('o', 'i'), 1e-6f)
        assertEquals("Reverted target unigram boost must not leak", 0f, revertedOnlyModel.unigramBoostBits("this"), 1e-6f)
        assertEquals("Undone k->n confusion must not leak", 0f, revertedOnlyModel.substitutionCostDiscount('k', 'n'), 1e-6f)
        assertEquals("Undone target unigram boost must not leak", 0f, revertedOnlyModel.unigramBoostBits("barn"), 1e-6f)
        assertEquals(0, revertedOnlyModel.totalTokens)

        // Unreverted accepts still train cleanly, and calling build() twice does not double-count.
        builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "kike", "like"))
        val firstBuild = builder.build()
        val secondBuild = builder.build()
        assertEquals("like", firstBuild.verifiedCorrection("kike")?.target)
        assertTrue(firstBuild.substitutionCostDiscount('k', 'l') > 0f)
        assertEquals("the texts say how often a word was written", 0, firstBuild.uses("like"))
        assertEquals(firstBuild.totalTokens, secondBuild.totalTokens)
        assertEquals(firstBuild.unigramBoostBits("like"), secondBuild.unigramBoostBits("like"), 1e-6f)
    }

    @Test
    fun causalOperationIdRevertCancelsOnlyRevertedInstanceWithoutGlobalPermanentBan() {
        val suggester = loadSuggester()
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isKnownWord(w) })

        // Two valid accepts and one reverted auto-correct sharing the same word pair.
        builder.addCorrection(
            PersonalTypingModel.CorrectionSample(
                kind = "tap_suggestion_accepted",
                beforeWord = "kike",
                afterWord = "like",
                operationId = "op_1",
            ),
        )
        builder.addCorrection(
            PersonalTypingModel.CorrectionSample(
                kind = "auto_correct",
                beforeWord = "kike",
                afterWord = "like",
                operationId = "op_2",
            ),
        )
        builder.addCorrection(
            PersonalTypingModel.CorrectionSample(
                kind = "auto_correct_reverted",
                beforeWord = "like",
                afterWord = "kike",
                operationId = "op_3",
                targetOperationId = "op_2",
            ),
        )
        builder.addCorrection(
            PersonalTypingModel.CorrectionSample(
                kind = "tap_suggestion_accepted",
                beforeWord = "kike",
                afterWord = "like",
                operationId = "op_4",
            ),
        )
        // Non-applied / aborted edits must never train the personal model.
        builder.addCorrection(
            PersonalTypingModel.CorrectionSample(
                kind = "auto_correct",
                beforeWord = "zzfake",
                afterWord = "planet",
                operationId = "op_5",
                outcome = "aborted_stale",
            ),
        )

        val model = builder.build()
        val learned = model.verifiedCorrection("kike")
        assertEquals("like", learned?.target)
        assertEquals("Only op_2 should be cancelled, leaving op_1 and op_4 intact", 2, learned?.count)
        assertNull("Aborted event must not train personal model", model.verifiedCorrection("zzfake"))
    }

    @Test
    fun deduplicatesSameSessionDraftAndFinalTextAndHonorsSuggestionReverts() {
        val suggester = loadSuggester()
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isKnownWord(w) })

        // Same text logged both as draft_commits(enter_send), draft_commits(session_close), and
        // typing_sessions.final_text inside session 42 MUST count as ONE session, never promoting
        // an unknown token (`zxqvty`) past the 3-distinct-session threshold!
        builder.addTypedText("Checking zxqvty route now.", sessionId = 42L)
        builder.addTypedText("Checking zxqvty route now.", sessionId = 42L)
        builder.addTypedText("Checking zxqvty route now.", sessionId = 42L)
        // Even a second distinct draft in the SAME session 42 is still only 1 distinct session.
        builder.addTypedText("Another zxqvty note.", sessionId = 42L)

        // Manual suggestion revert (`suggestion_reverted`) cancels its target operation_id cleanly.
        builder.addCorrection(
            PersonalTypingModel.CorrectionSample(
                kind = "tap_suggestion_accepted",
                beforeWord = "florb",
                afterWord = "floor",
                operationId = "ts_1",
            ),
        )
        builder.addCorrection(
            PersonalTypingModel.CorrectionSample(
                kind = "suggestion_reverted",
                beforeWord = "floor",
                afterWord = "florb",
                operationId = "rv_1",
                targetOperationId = "ts_1",
            ),
        )

        val model = builder.build()
        assertEquals("Multiple drafts in session 42 must count as 1 session", 1, model.sessionCount)
        assertEquals(
            "Single-session unknown word must NOT promote via draft+final_text duplication",
            0f,
            model.unigramBoostBits("zxqvty"),
            1e-6f,
        )
        assertNull("Reverted manual suggestion must not become a verified correction", model.verifiedCorrection("florb"))

        // Adding genuinely distinct sessions 43 and 44 DOES promote the repeated word cleanly.
        builder.addTypedText("Talking about zxqvty today.", sessionId = 43L)
        builder.addTypedText("More zxqvty details.", sessionId = 44L)
        val promoted = builder.build()
        assertEquals(3, promoted.sessionCount)
        assertTrue("Word repeated cleanly across 3 distinct sessions should promote", promoted.unigramBoostBits("zxqvty") > 0f)
    }

    @Test
    fun draftRowsSharingAMessageIdCountOnceButSeparateMessagesWithTheSameWordsCountTwice() {
        val known = setOf("see", "you", "soon", "there")
        fun tokensFor(build: PersonalTypingModel.Builder.() -> Unit): Int =
            PersonalTypingModel.Builder(isVerifiedWord = { it in known }).apply(build).build().totalTokens

        // Rejected send, then the unchanged text still in the field at close: one message.
        assertEquals(
            3,
            tokensFor {
                addTypedText("see you soon", sessionId = 7L, messageId = "msg_a")
                addTypedText("see you soon", sessionId = 7L, messageId = "msg_a")
            },
        )
        // A retained Search/Next send that is then revised: only the message's last text counts.
        assertEquals(
            4,
            tokensFor {
                addTypedText("see you soon", sessionId = 7L, messageId = "msg_a")
                addTypedText("see you there soon", sessionId = 7L, messageId = "msg_a")
            },
        )
        // The same words sent as two separate messages: both count.
        assertEquals(
            6,
            tokensFor {
                addTypedText("see you soon", sessionId = 7L, messageId = "msg_a")
                addTypedText("see you soon", sessionId = 7L, messageId = "msg_b")
            },
        )
        // Focus changes can produce several legacy or final snapshots of one message.
        assertEquals(
            2,
            tokensFor {
                addTypedText("see you soon", 7L, PersonalTypingModel.TextSource.LEGACY_SESSION_CLOSE_DRAFT, "a")
                addTypedText("see you soon ", 7L, PersonalTypingModel.TextSource.SESSION_FINAL_TEXT, "a")
                addTypedText("see you", 8L, PersonalTypingModel.TextSource.SESSION_FINAL_TEXT, "a")
            },
        )
        // A new draft after a send cannot replace it using a stale focus-time message ID.
        assertEquals(
            4,
            tokensFor {
                addTypedText("see you", 7L, messageId = "a")
                addTypedText("there soon", 7L, PersonalTypingModel.TextSource.SESSION_FINAL_TEXT, "a")
            },
        )
        // Pre-v5 rows without a message id each count, as before.
        assertEquals(
            6,
            tokensFor {
                addTypedText("see you soon", sessionId = 7L)
                addTypedText("see you soon", sessionId = 7L)
            },
        )
        // A message continued in a later session (keyboard hidden and reopened) still counts once,
        // and the session-end final_text mirror of the last draft is skipped.
        assertEquals(
            3,
            tokensFor {
                addTypedText("see you soon", sessionId = 7L, messageId = "msg_a")
                addTypedText("see you soon", sessionId = 8L, messageId = "msg_a")
                addTypedText("see you soon", sessionId = 8L, source = PersonalTypingModel.TextSource.SESSION_FINAL_TEXT)
            },
        )
    }

    @Test
    fun inferredVocabularyIsSelectableWithoutBecomingADurableSave() {
        val tap = loadSuggester()
        fun train(): PersonalTypingModel {
            val builder = PersonalTypingModel.Builder(tap::isVerifiedWord)
            for (context in listOf("new", "a", "the")) {
                builder.addTypedText("$context glimmerbox test teh dont https://linktoken.test")
                builder.addTypedText("same garblish context $context")
            }
            return builder.build()
        }
        val model = train()
        assertEquals(setOf("glimmerbox"), model.learnedWords)
        tap.updatePersonalModel(model)
        assertTrue(tap.isKnownWord("glimmerbox"))
        assertFalse(tap.isVerifiedWord("glimmerbox"))
        assertEquals("glimmerbox", tap.written("glimmerbox"))
        assertTrue(tap.suggest("glimmerbo").any { it.word == "glimmerbox" })
        assertEquals(model.learnedWords, train().learnedWords)
        val geom = com.fuseki.mcpheekeyboard.ui.KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16)
        tap.updateLayoutGeometry(geom)
        val code = "glimmerbox".map { geom.tapLetterOf(it) }.joinToString("")
        // Its keys spell no other word, so Space writes it, as it writes any other word.
        assertTrue(tap.suggestForBoundary(code).first().let { it.word == "glimmerbox" && it.autoCommit })
        tap.updateUserLists(listOf("GlimmerBox"), emptyList())
        assertTrue(tap.isVerifiedWord("glimmerbox"))
        assertEquals("GlimmerBox", tap.suggestForBoundary(code).first().word)
        assertFalse("glimmerbox" in train().learnedWords)
    }

    /** The texts still have the word, so it is the model that forgets it. A word of the dictionary keeps its uses. */
    @Test
    fun aRemovedWordCountsNoLonger() {
        val model = PersonalTypingModel.Builder { it !in setOf("zorblax", "quorlex") }.apply {
            addThreeUses("zorblax", "river")
            repeat(3) { addTypedText("only quorlex here", sessionId = 7L + it) }
        }.build()
        assertEquals("one was seen in one context only", setOf("zorblax"), model.learnedWords)
        val left = model.without(setOf("zorblax", "quorlex", "river"))
        for (word in listOf("zorblax", "quorlex")) {
            assertEquals(word, 3 to 0, model.uses(word) to left.uses(word))
            assertEquals(word, 0f, left.wordShare(word), 0f)
        }
        assertEquals(model.words - setOf("zorblax", "quorlex"), left.words)
        assertEquals(model.totalTokens - 6, left.totalTokens)
        assertEquals(emptySet<String>(), left.learnedWords)
        assertEquals(3, left.uses("river"))
        assertEquals("but the recognizer gets it no more", model.wordsOfSeveralTexts - setOf("zorblax", "river"), left.wordsOfSeveralTexts)
        assertTrue("river" in model.wordsOfSeveralTexts)
        assertSame("nothing to forget", model, model.without(setOf("zorbax")))
    }

    @Test
    fun appliedUndoCanCorroborateRepeatedTextButAnAcceptedRepairCannot() {
        fun model(outcome: String): PersonalTypingModel {
            val builder = PersonalTypingModel.Builder { it == "word" }
            repeat(3) { builder.addTypedText("word florpix word zorbix word") }
            builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "florpix", "word", "op"))
            builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct_reverted", "word", "florpix",
                targetOperationId = "op", outcome = outcome))
            builder.addTypedText("zorbix word")
            builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "zorbix", "word", "pick"))
            return builder.build()
        }
        assertEquals(setOf("florpix"), model("applied").learnedWords)
        assertTrue(model("editor_rejected").learnedWords.isEmpty())
        assertNull(model("applied").verifiedCorrection("florpix"))
        assertEquals("word", model("applied").verifiedCorrection("zorbix")?.target)
    }

    /** The row of a correction has the letters touched; the one that takes it back has those that were on the screen, and they are the ones meant. */
    @Test
    fun theWordGivenBackIsTheOneThatStoodOnTheScreen() {
        val listed = setOf("word", "hear", "year")
        val builder = PersonalTypingModel.Builder { it in listed }
        repeat(3) { builder.addTypedText("word florpix word") }
        builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "dloepix", "word", "one"))
        builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct_reverted", "word", "florpix", targetOperationId = "one"))
        repeat(3) {
            builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "heae", "hear", "two$it"))
            builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct_reverted", "hear", "year", targetOperationId = "two$it"))
        }
        val model = builder.build()
        assertEquals("seen in one context only, but given back", setOf("florpix"), model.learnedWords)
        assertTrue(model.signedPairwisePreferenceBits("year", "hear") > 0f)
    }

    @Test
    fun keptAutomaticCorrectionsMustBeOutnumberedBySentCopies() {
        fun model(kept: Int, reverted: Int = 0): PersonalTypingModel {
            val builder = PersonalTypingModel.Builder { it == "word" }
            for (context in listOf("a", "the", "new")) builder.addTypedText("$context florpix word")
            repeat(kept + reverted) {
                builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "florpix", "word", "ac$it"))
            }
            repeat(reverted) {
                builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct_reverted", "word", "florpix",
                    targetOperationId = "ac$it"))
            }
            return builder.build()
        }
        // Sent three times, corrected and kept twice: a word the keyboard keeps getting wrong.
        assertEquals(setOf("florpix"), model(kept = 2).learnedWords)
        assertNull(model(kept = 2).verifiedCorrection("florpix"))
        // Corrected and kept as often as it was sent: a typo, which stays correctable.
        assertTrue(model(kept = 3).learnedWords.isEmpty())
        assertEquals(PersonalTypingModel.VerifiedCorrection("word", "word", 3), model(kept = 3).verifiedCorrection("florpix"))
        // Undone corrections are not votes for the typo.
        assertEquals(setOf("florpix"), model(kept = 1, reverted = 4).learnedWords)

        // Legacy closing snapshots that differ from the send record one message twice per session.
        val twice = PersonalTypingModel.Builder { it == "word" || it == "now" }
        for ((sid, context) in listOf(1L to "a", 2L to "the", 3L to "new")) {
            twice.addTypedText("$context florpix word", sid, messageId = "m$sid")
            twice.addTypedText("$context florpix word now", sid,
                PersonalTypingModel.TextSource.LEGACY_SESSION_CLOSE_DRAFT, "m$sid")
        }
        repeat(3) { twice.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "florpix", "word", "ac$it")) }
        assertTrue(twice.build().learnedWords.isEmpty())
    }

    @Test
    fun aCorrectionCopiesTheTypedCapitalWithoutLearningItAsTheWordsCasing() {
        val suggester = loadSuggester()
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isKnownWord(w) })
        // Two corrections at sentence starts, where the typed word and so the correction had a capital.
        repeat(2) { builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "Calnedar", "Calendar")) }
        builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "CALNEDAR", "CALENDAR"))
        // A capital chosen for a lowercase typed word is the word's own.
        repeat(2) { builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "tuesdya", "Tuesday")) }
        val model = builder.build()
        assertEquals("one word, its accepts counted together, casing unknown", PersonalTypingModel.VerifiedCorrection("calendar", null, 3), model.verifiedCorrection("calnedar"))
        assertEquals(PersonalTypingModel.VerifiedCorrection("tuesday", "Tuesday", 2), model.verifiedCorrection("tuesdya"))

        suggester.updatePersonalModel(model)
        assertEquals("calendar", suggester.suggestForBoundary("calnedar", textBefore = "my").first().word)
        assertEquals("Calendar", suggester.suggestForBoundary("Calnedar").first().word)
    }


    @Test
    fun aCorrectionsCasingIsItsOwnAndASavedSpellingWinsOverTheLexicon() {
        val knowledge = com.fuseki.mcpheekeyboard.knowledge.InMemoryPersonalKnowledge()
        knowledge.addCustomWord("McPhee")
        knowledge.addCustomWord("May")
        val snap = knowledge.snapshot()
        val suggester = loadSuggester()
        suggester.updateUserLists(snap.customWords.values, snap.ignoredWords)
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isVerifiedWord(w) })
        // A typed capital put on a word with inner capitals: the first letter's case is unknown.
        repeat(2) { builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "Mcphe", "McPhee")) }
        // Two typos of one word, accepted in different casings: each keeps its own.
        repeat(2) { builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "polsih", "polish")) }
        repeat(3) { builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "polsihh", "Polish")) }
        // Accepted only at sentence starts: written as the user saved it.
        repeat(2) { builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "Mya", "May")) }
        val model = builder.build()
        assertEquals(PersonalTypingModel.VerifiedCorrection("mcphee", null, 2), model.verifiedCorrection("mcphe"))
        assertEquals(PersonalTypingModel.VerifiedCorrection("polish", "polish", 2), model.verifiedCorrection("polsih"))
        assertEquals(PersonalTypingModel.VerifiedCorrection("polish", "Polish", 3), model.verifiedCorrection("polsihh"))
        assertEquals(PersonalTypingModel.VerifiedCorrection("may", null, 2), model.verifiedCorrection("mya"))

        suggester.updatePersonalModel(model)
        assertEquals("McPhee", suggester.suggestForBoundary("mcphe", textBefore = "dear").first().word)
        assertEquals("May", suggester.suggestForBoundary("mya", textBefore = "since").first().word)
    }


    @Test
    fun aContactSpellsALearnedCorrectionOnlyWhenNoOrdinaryWordHasItsLetters() {
        val suggester = loadSuggester()
        suggester.updateUserLists(emptyList(), emptySet(), contactNames = listOf("Will", "D'Zelvik"))
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isVerifiedWord(w) })
        repeat(2) { builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "Wlil", "Will")) }
        repeat(2) { builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "Dzelvki", "Dzelvik")) }
        val model = builder.build()
        assertEquals(PersonalTypingModel.VerifiedCorrection("will", null, 2), model.verifiedCorrection("wlil"))
        assertEquals(PersonalTypingModel.VerifiedCorrection("dzelvik", null, 2), model.verifiedCorrection("dzelvki"))
        suggester.updatePersonalModel(model)
        assertEquals("will", suggester.suggestForBoundary("wlil", textBefore = "we").first().word)
        assertEquals("D'Zelvik", suggester.suggestForBoundary("dzelvki", textBefore = "with").first().word)
    }


    @Test
    fun anAcceptedFormWritesTheWordOverTheDictionaryButNotOverASavedOne() {
        val knowledge = com.fuseki.mcpheekeyboard.knowledge.InMemoryPersonalKnowledge()
        knowledge.addCustomWord("May")
        val snap = knowledge.snapshot()
        val suggester = loadSuggester()
        suggester.updateUserLists(snap.customWords.values, snap.ignoredWords)
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isVerifiedWord(w) })
        // Accepted in lowercase, typed in lowercase: a form like any other, for a name of the dictionary too.
        repeat(2) { builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "mya", "may")) }
        repeat(2) { builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "lodnon", "london")) }
        // A built-in correction (`teh` -> `the`) offers the same word; the accepted form is kept.
        repeat(2) { builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "teh", "THE")) }
        val model = builder.build()
        assertEquals(PersonalTypingModel.VerifiedCorrection("may", "may", 2), model.verifiedCorrection("mya"))
        assertEquals("London", suggester.suggestForBoundary("lodnon", textBefore = "in").first().word)
        suggester.updatePersonalModel(model)
        assertEquals("May", suggester.suggestForBoundary("mya", textBefore = "it").first().word)
        assertEquals("london", suggester.suggestForBoundary("lodnon", textBefore = "in").first().word)
        assertEquals("THE", suggester.suggestForBoundary("teh", textBefore = "on").first().word)
    }


    @Test
    fun anUnresolvedCasingIsUnknownAndASavedSpellingOutranksAScoredDuplicate() {
        val knowledge = com.fuseki.mcpheekeyboard.knowledge.InMemoryPersonalKnowledge()
        knowledge.addCustomWord("McPhee")
        knowledge.addCustomWord("THE")
        val snap = knowledge.snapshot()
        val suggester = loadSuggester()
        suggester.updateUserLists(snap.customWords.values, snap.ignoredWords)
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isVerifiedWord(w) })
        // Three casings, none accepted by most: unresolved, so the saved spelling writes it.
        for (form in listOf("McPhee", "Mcphee", "MCPHEE")) {
            builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", "mcphe", form))
        }
        // Only capitals copied from the typed word: unknown, so the saved `THE` writes it, though the
        // built-in `teh` -> `the` scores the word better.
        repeat(2) { builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "Teh", "The")) }
        val model = builder.build()
        assertEquals(PersonalTypingModel.VerifiedCorrection("mcphee", null, 3), model.verifiedCorrection("mcphe"))
        assertEquals(PersonalTypingModel.VerifiedCorrection("the", null, 2), model.verifiedCorrection("teh"))
        suggester.updatePersonalModel(model)
        assertEquals("McPhee", suggester.suggestForBoundary("mcphe", textBefore = "dear").first().word)
        assertEquals("THE", suggester.suggestForBoundary("teh", textBefore = "on").first().word)
    }


    @Test
    fun aSavedSpellingWritesARecoveredWordBeforeAndAfterItsFirstCorrection() {
        val knowledge = com.fuseki.mcpheekeyboard.knowledge.InMemoryPersonalKnowledge()
        knowledge.addCustomWord("THE")
        val snap = knowledge.snapshot()
        val suggester = loadSuggester()
        suggester.updateUserLists(snap.customWords.values, snap.ignoredWords, contactNames = listOf("Will", "D'Zelvik"))
        // No correction history: the built-in `teh` -> `the` and the saved-word recovery offer the
        // same word, and the saved spelling writes it.
        val first = suggester.suggestForBoundary("teh", textBefore = "on").first()
        assertEquals("THE", first.word)
        // The kept correction records the saved spelling as its casing.
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isVerifiedWord(w) })
        repeat(2) { builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", "teh", first.word)) }
        val model = builder.build()
        assertEquals(PersonalTypingModel.VerifiedCorrection("the", "THE", 2), model.verifiedCorrection("teh"))
        suggester.updatePersonalModel(model)
        assertEquals("THE", suggester.suggestForBoundary("teh", textBefore = "on").first().word)
        // A contact spells a recovered word only when no ordinary word has its letters.
        suggester.updatePersonalModel(PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isVerifiedWord(w) }).build())
        assertEquals("will", suggester.suggestForBoundary("wlil", textBefore = "we").first().word)
        // The typed letters keep their own display: an exact ordinary word is not rewritten.
        assertEquals(emptyList<String>(), suggester.suggestForBoundary("will", textBefore = "we").map { it.word }.filter { it == "Will" })
    }


    @Test
    fun aSavedSpellingIsFoundForALexiconNameShownWithAnApostrophe() {
        // With the bundled names, whose `O'Brien` is keyed `obrien`.
        val suggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            TestLexiconAssets.meantWordRule,
            TestLexiconAssets.commonNamesText,
        )
        // A contact of the same name does not outrank the saved word.
        suggester.updateUserLists(listOf("OBRIEN"), emptySet(), contactNames = listOf("O'Brien"))
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isVerifiedWord(w) })
        // Typos, each kept twice with only capitals copied from the typed word: the casing is unknown, so
        // the saved word spells the learned correction though the lexicon shows `O'Brien`, and Space applies it.
        for (typo in listOf("Onrien", "Ibrian")) {
            repeat(2) {
                builder.addCorrection(PersonalTypingModel.CorrectionSample("auto_correct", typo, "Obrien"))
                builder.addTypedText("with Obrien")
            }
        }
        val model = builder.build()
        assertEquals(PersonalTypingModel.VerifiedCorrection("obrien", null, 2), model.verifiedCorrection("onrien"))
        suggester.updatePersonalModel(model)
        for (typo in listOf("onrien", "ibrian")) {
            val first = suggester.suggestForBoundary(typo, textBefore = "with").first()
            assertEquals(typo, "OBRIEN", first.word)
            assertTrue(typo, first.autoCommit)
        }
    }

    @Test
    fun aSavedSpellingWithAnApostropheWritesTheLexiconNameForTheTypedLetters() {
        val suggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            TestLexiconAssets.meantWordRule,
            TestLexiconAssets.commonNamesText,
        )
        suggester.updateUserLists(listOf("O'BRIEN"), emptySet())
        // The lexicon's `O'Brien` for typed `obrien` is another key than the typed letters, so the
        // saved spelling writes it.
        val words = suggester.suggestForBoundary("obrien", textBefore = "with").map { it.word }
        assertEquals("O'BRIEN", words.first())
        assertFalse(words.toString(), "O'Brien" in words)
    }


    @Test
    fun aSavedFormWritesTheWordUnderEitherKeyBeforeAnAcceptedOne() {
        val suggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            TestLexiconAssets.meantWordRule,
            TestLexiconAssets.commonNamesText,
        )
        // Saved `OBRIEN` (keyed `obrien`), and accepts, typed in lowercase, that chose `O'Brien`.
        suggester.updateUserLists(listOf("OBRIEN"), emptySet())
        val builder = PersonalTypingModel.Builder(isVerifiedWord = { w -> suggester.isVerifiedWord(w) })
        for (typo in listOf("ibrian", "onrien")) {
            repeat(2) {
                builder.addCorrection(PersonalTypingModel.CorrectionSample("tap_suggestion_accepted", typo, "O'Brien"))
                builder.addTypedText("with O'Brien")
            }
        }
        val model = builder.build()
        assertEquals(PersonalTypingModel.VerifiedCorrection("o'brien", "O'Brien", 2), model.verifiedCorrection("ibrian"))
        suggester.updatePersonalModel(model)
        for (typo in listOf("ibrian", "onrien")) {
            val out = suggester.suggestForBoundary(typo, textBefore = "with")
            assertEquals(typo, "OBRIEN", out.first().word)
            assertTrue(typo, out.first().autoCommit)
            assertFalse("one suggestion for the word: $out", out.any { it.word == "O'Brien" })
        }
    }

}
