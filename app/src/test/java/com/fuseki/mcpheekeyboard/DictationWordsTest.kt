package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeSnapshot
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.mcphee.forEachMatch
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.voice.DictationWordPicker
import com.fuseki.mcpheekeyboard.voice.DictationWords
import com.fuseki.mcpheekeyboard.voice.WordSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The list of the user's words that the recognizer gets. All names and unusual words here are made up. */
class DictationWordsTest {

    private companion object {
        val suggester: TapWordSuggester by lazy {
            TapWordSuggester.fromAssets(
                TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter,
                TestLexiconAssets.meantWordRule, TestLexiconAssets.commonNamesText,
            )
        }
    }

    private fun saved(vararg words: String) = PersonalKnowledgeSnapshot(customWords = words.associateBy { it.lowercase() })

    private fun pick(
        spoken: String = "",
        before: String = "",
        after: String = "",
        knowledge: PersonalKnowledgeSnapshot = PersonalKnowledgeSnapshot(),
        model: PersonalTypingModel = PersonalTypingModel.EMPTY,
    ): DictationWords =
        DictationWordPicker(suggester::isCommonWord, suggester::dictionaryFormOf, knowledge, model).pick(spoken, before, after)

    private fun model(texts: PersonalTypingModel.Builder.() -> Unit): PersonalTypingModel =
        PersonalTypingModel.Builder { suggester.isCommonWord(it) || suggester.dictionaryFormOf(it) != null }.apply(texts).build()

    @Test
    fun theListBeginsWithTheNewestWordsOfTheTextAndEndsWithTheLearnedOnes() {
        val model = model {
            // Twice over a dictated word, the later one last.
            for ((sid, meant) in listOf(1L to "Plimrose", 2L to "vantor")) {
                addDictation(sid, "we saw the other one today", inDoubt = emptyList(), before = "", after = "")
                pressKeys(sid, "$meant ")
                addSessionText("we saw the $meant one today", sid)
            }
            addThreeUses("korvel")
            repeat(4) { addTypedText("an okapi and a word", sessionId = 100L + it) }
        }
        val words = pick(
            spoken = "then Drelmo met Quasnir",
            before = "The first Belvory. Now with Tarnwick",
            after = "and Marzolin, later Ostrevel",
            knowledge = saved("Snorvax", "Zindle"),
            model = model,
        )
        assertEquals(
            listOf(
                "Quasnir", "Drelmo", "Tarnwick", "Belvory", "Marzolin", "Ostrevel",
                "vantor", "Plimrose",
                "Snorvax", "Zindle",
                "okapi", "korvel",
            ),
            words.list,
        )
        assertEquals(WordSources(text = 6, mended = 2, saved = 2, learned = 2), words.sources)
    }

    @Test
    fun aWordStandsOnceWhereItComesFirstAndAsSaved() {
        val model = model {
            addDictation(1L, "we saw the other one today", inDoubt = emptyList(), before = "", after = "")
            pressKeys(1L, "zindle ")
            addSessionText("we saw the zindle one today", 1L)
        }
        val words = pick(spoken = "QUASNIR and quasnir", before = "Quasnir's snorvax", knowledge = saved("SnorVax", "Zindle"), model = model)
        assertEquals(listOf("quasnir", "SnorVax", "Zindle"), words.list)
        assertEquals(WordSources(text = 2, mended = 1), words.sources)
    }

    @Test
    fun ordinaryWordsStayOutAlsoWhenTheyAreNames() {
        val ordinary = "Mark and Rose will meet at 10am on the 2nd, won't they? They're sure it's Grace's idea; y'all shouldn't re-enter the co-pilot's NATO office!"
        assertEquals(DictationWords(), pick(before = ordinary))
        assertEquals("saved ones as well", DictationWords(), pick(knowledge = saved("Rose", "will", "NATO")))
        assertEquals("shouted", DictationWords(), pick(before = "THIS IS LOUD"))
        assertEquals("mistyped or drawn out", DictationWords(), pick(before = "teh woudl hmmm sooooo"))
    }

    @Test
    fun aCapitalOrDigitInsideMakesAWordUnusual() {
        // All of these are among the common words in lowercase, or a common word with something put to it.
        val words = pick(before = "GitHub on an iPhone, mp3 and covid19, a word-DocX file")
        assertEquals(listOf("word-DocX", "covid19", "mp3", "iPhone", "GitHub"), words.list)
        assertEquals("a part decides for the whole", listOf("zorbix-based"), pick(before = "the zorbix-based one").list)
        assertEquals("also with a short part", listOf("Q-17"), pick(before = "a Q-17 flew by").list)
        assertEquals("letters are no words", DictationWords(), pick(before = "plan b, x or y, an \u00f6 and a \u017e"))
    }

    /** As the model learns a word: one that stands often in a single text may be a slip or a passing name. */
    @Test
    fun aTypedWordIsListedOnceItStandsInThreeTexts() {
        fun listed(vararg texts: String) = pick(model = model { texts.forEachIndexed { i, text -> addTypedText(text, sessionId = 1L + i) } }).list
        assertEquals(emptyList<String>(), listed("an okapi and one okapi more, that okapi"))
        assertEquals(emptyList<String>(), listed("an okapi and one okapi more", "the okapi"))
        assertEquals(listOf("okapi"), listed("an okapi", "the okapi", "one okapi more"))
    }

    @Test
    fun aMistypedWordPutInForADictatedOneIsNotListed() {
        val model = model {
            for ((sid, meant) in listOf(1L to "teh", 2L to "hmmm", 3L to "korvel")) {
                addDictation(sid, "we saw the other one today", inDoubt = emptyList(), before = "", after = "")
                pressKeys(sid, "$meant ")
                addSessionText("we saw the $meant one today", sid)
            }
        }
        assertEquals(listOf("korvel", "hmmm", "teh"), model.mendedWords)
        assertEquals(listOf("korvel"), pick(model = model).list)
    }

    @Test
    fun aCloudSetupCannotInheritPersonalTerms() {
        val engine = ServiceSource.main.resolve("voice/GeminiTranscribeLiveEngine.kt").readText()
        assertTrue("withheld() || words.isNotEmpty()" in engine)
        assertTrue("customVocabulary = words" !in engine)
    }

    @Test
    fun aWordIsWrittenAsTheUserWritesIt() {
        // A capital at the start of a sentence is the keyboard's; the dictionary knows better, if it knows the word.
        assertEquals(listOf("Zorbix", "okapi"), pick(before = "Okapi. We saw Zorbix").list)
        assertEquals(listOf("Reykjavik", "Zorbix"), pick(before = "Zorbix is in reykjavik").list)
        val model = model { repeat(3) { addTypedText(listOf("the KorVel is here", "one KorVel more", "about KorVel again")[it], sessionId = 1L + it) } }
        assertEquals(listOf("KorVel"), pick(before = "KORVEL now", model = model).list)
        assertEquals(WordSources(learned = 1), pick(model = model).sources)
        assertEquals("letters beyond a to z", listOf("Zörbix"), pick(before = "with Zörbix’s").list)
        // Words that the dictionary writes otherwise, with a capital of the user's own.
        assertEquals(listOf("Okapi"), pick(before = "We met Okapi").list)
        assertEquals(listOf("oKapi"), pick(before = "oKapi it is").list)
        assertEquals("put in for a misheard one, where a sentence may start", listOf("okapi"), pick(model = mendedModel("Okapi")).list)
        assertEquals("a short one", listOf("Zq"), pick(before = "ask Zq").list)
    }

    /** [meant] was typed over a dictated word. */
    private fun mendedModel(meant: String) = model {
        addDictation(1L, "we saw the other one today", inDoubt = emptyList(), before = "", after = "")
        pressKeys(1L, "$meant ")
        addSessionText("we saw the $meant one today", 1L)
    }

    @Test
    fun syncedContactNamesAreIncludedWithCanonicalCaseAndPriorityAfterLearnedWords() {
        val contacts = PersonalKnowledgeSnapshot(
            customWords = mapOf("snorvax" to "Snorvax"),
            contactNames = mapOf("marzolin" to "Marzolin", "drelmo" to "Drelmo", "mark" to "Mark"),
            ignoredWords = setOf("drelmo"),
        )
        // Synced unusual contact names are included after saved/learned words; ordinary names ("Mark") and ignored names stay out.
        val fromContactsOnly = pick(knowledge = contacts)
        assertEquals(listOf("Snorvax", "Marzolin"), fromContactsOnly.list)
        assertEquals(WordSources(saved = 2), fromContactsOnly.sources)

        // A contact name typed across 3+ texts is prioritized in the learned tier with its contact capitalization.
        val typedOften = PersonalTypingModel.Builder { true }.apply { addThreeUses("marzolin"); addThreeUses("korvel") }.build()
        val withLearned = pick(
            knowledge = PersonalKnowledgeSnapshot(contactNames = mapOf("marzolin" to "Marzolin", "portner" to "Portner")),
            model = typedOften,
        )
        assertEquals(listOf("korvel", "Marzolin", "Portner"), withLearned.list)
        assertEquals(WordSources(saved = 1, learned = 2), withLearned.sources)

        // When written lowercase in the field, the canonical contact capitalization is preserved.
        assertEquals(
            listOf("Marzolin"),
            pick(before = "see marzolin", knowledge = PersonalKnowledgeSnapshot(contactNames = mapOf("marzolin" to "Marzolin"))).list,
        )
    }

    @Test
    fun listedCountsMatchTheActualVocabularyIncludingPriorityExclusions() {
        val n = com.fuseki.mcpheekeyboard.voice.GeminiTranscribeProtocol.MAX_CUSTOM_VOCABULARY
        val words = pick(before = "UnlistedZ", knowledge = PersonalKnowledgeSnapshot(
            customWords = (1..n + 1).associate { "extra$it" to "Extra$it" },
            ignoredWords = setOf("extra1", "unlistedz"),
        ))
        assertEquals(n, words.list.size)
        assertEquals("Extra2", words.list.first())
        assertEquals(WordSources(saved = n), words.sources)
    }

    @Test
    fun aRemovedOrIgnoredWordIsNotOffered() {
        val model = model {
            addThreeUses("korvel", "zindle")
            addDictation(1L, "we saw the other one today", inDoubt = emptyList(), before = "", after = "")
            pressKeys(1L, "quasnir ")
            addSessionText("we saw the quasnir one today", 1L)
        }
        assertEquals(listOf("quasnir", "korvel", "zindle"), pick(model = model).list)
        val knowledge = PersonalKnowledgeSnapshot(removedWords = setOf("korvel", "quasnir"), ignoredWords = setOf("zindle"))
        assertEquals(DictationWords(), pick(knowledge = knowledge, model = model))
    }

    @Test
    fun linksAddressesAndCodeGiveNoWords() {
        assertEquals(
            listOf("Quasnir"),
            pick(before = "https://zorbix.example/korvel me.drelmo@belvory.example `val snorvax = 1` Quasnir").list,
        )
    }

    /**
     * On Android each matcher copies the text it searches. Kotlin's `findAll` and `replace` make a new one for every match,
     * and with a long text in the field the keyboard stood still while the microphone opened.
     */
    @Test
    fun aLongTextIsSearchedWithOneMatcher() {
        class Text(private val text: String) : CharSequence by text {
            /** Once for each matcher that takes the text. */
            var measured = 0
            override val length: Int get() = text.length.also { measured++ }
        }
        fun measured(words: Int): Int {
            val text = Text("word ".repeat(words))
            var found = 0
            Regex("""\w+""").forEachMatch(text) { start, end -> found += (end - start) / 4 }
            assertEquals(words, found)
            return text.measured
        }
        assertEquals(measured(words = 10), measured(words = 10_000))
        for (file in ServiceSource.main.resolve("voice").listFiles()!!) {
            assertFalse(file.name, Regex("""findAll\(|egex\.replace\(""").containsMatchIn(file.readText()))
        }
    }

    /** The target window used for a dictation. */
    @Test
    fun theTextAroundTheCursorIsReadWithoutCutWords() {
        fun shown(target: TextEditPlanner.VoiceTargetSnapshot?) = target!!.textToCursor to target.textFromCursor
        assertEquals("one two" to " three", shown(TextEditPlanner.buildVoiceTargetFromExtracted("one two three", 0, 7, 7)))
        assertEquals("a selection counts as before", "one two" to " three", shown(TextEditPlanner.buildVoiceTargetFromExtracted("one two three", 0, 4, 7)))
        assertEquals("a window into a long text", " two" to " three", shown(TextEditPlanner.buildVoiceTargetFromExtracted("one two three", 900, 7, 7)))
        assertEquals("one two" to " ", shown(TextEditPlanner.buildVoiceTargetFromSurrounding("one two three", 0, 7, 7)))
        assertEquals(" two" to "", shown(TextEditPlanner.buildVoiceTargetFromSurrounding("one two", 50, 7, 7)))
    }

    // ---- Which words were put in for misheard ones ----

    /** [said] was inserted between [before] and [after]; then [typed] came by taps, and the text ended as [text]. */
    private fun mended(said: String, typed: String, text: String, before: String? = "", after: String? = ""): List<String> = model {
        addDictation(1L, said, emptyList(), before, after)
        pressKeys(1L, "$typed ")
        addSessionText(text, 1L)
    }.mendedWords

    @Test
    fun aWordTypedInPlaceOfADictatedOneIsMended() {
        assertEquals(listOf("Quasnir"), mended("ask quiz near about it", "Quasnir", "ask Quasnir about it"))
        assertEquals("two for one", listOf("vantor", "korvel"), mended("ask corridor about it", "korvel vantor", "ask korvel vantor about it"))
        // Also where other text stands around the dictation.
        val around = "Hello there. " to " And more"
        fun inside(said: String, now: String) = mended(said, "zorbix", "Hello there. $now And more", around.first, around.second)
        assertEquals("at the end", listOf("zorbix"), inside("we need the store bricks", "we need the zorbix"))
        assertEquals("at the start", listOf("zorbix"), inside("store bricks need work now", "zorbix need work now"))
    }

    @Test
    fun aDictatedWordWhoseLettersWereChangedIsMended() {
        // Backspaces and a few taps leave no typed word, only the new one in the place of the old.
        assertEquals(listOf("Quasnir"), mended("ask Quasners about it", "", "ask Quasnir about it"))
        assertEquals("two made one", listOf("zorbix"), mended("the zor bix is here", "", "the zorbix is here"))
        assertEquals("the last word", listOf("Quasnir"), mended("go and ask Quasners", "", "go and ask Quasnir about it"))
        assertEquals("the first word", listOf("Quasnir"), mended("Quasners is here", "", "Quasnir is here"))
        // With other text there, the word may be the one that stood beside the dictation.
        assertEquals(emptyList<String>(), mended("go and ask Quasners", "", "go and ask korvel", after = " korvel"))
        assertEquals("not known", emptyList<String>(), mended("go and ask Quasners", "", "go and ask korvel", after = null))
    }

    @Test
    fun otherWordsAreNotMended() {
        assertEquals("put beside", emptyList<String>(), mended("we need the bricks", "zorbix", "we need the zorbix bricks"))
        assertEquals("typed after", emptyList<String>(), mended("we need the bricks", "from korvel", "we need the bricks from korvel"))
        assertEquals("typed after a mended end", listOf("zorbix"), mended("we need the bricks", "zorbix from korvel", "we need the zorbix from korvel"))
        assertEquals("taken out", emptyList<String>(), mended("we need the bricks", "", "we need the"))
        assertEquals("another text", emptyList<String>(), mended("we need the bricks and stones", "korvel said the word", "korvel said the word"))
        assertEquals("a passage pasted over a word", emptyList<String>(), mended("we need the bricks today", "", "we need the korvel vantor zindle today"))
        assertEquals("half a word", emptyList<String>(), mended("we need the big old bricks today", "ller", "we need the Müller today"))
        assertEquals("the same word typed again", emptyList<String>(), mended("zorbix came home late", "zorbix", "zorbix came home late"))
        for (inDoubt in listOf(emptyList(), listOf(0))) {
            val saidAgain = model {
                addDictation(1L, "we need the store bricks", emptyList(), "", "")
                addDictation(1L, "zorbix", inDoubt, "we need the ", "")
                addSessionText("we need the zorbix", 1L)
            }
            assertEquals("said again, not typed", emptyList<String>(), saidAgain.mendedWords)
        }
    }

    @Test
    fun aWordPutInAgainIsTheNewest() {
        val model = model {
            for ((sid, meant) in listOf(1L to "Quasnir", 2L to "vantor", 3L to "quasnir")) {
                addDictation(sid, "we saw the other one today", inDoubt = emptyList(), before = "", after = "")
                pressKeys(sid, "$meant ")
                addSessionText("we saw the $meant one today", sid)
            }
        }
        assertEquals("as last written", listOf("quasnir", "vantor"), model.mendedWords)
    }

    @Test
    fun aMessageThatGoesOnInAnotherSessionIsReadAsOne() {
        val model = model {
            addDictation(1L, "ask quiz near about it", emptyList(), "", "")
            addSessionText("ask quiz near about it", 1L, messageId = "m")
            pressKeys(2L, "Quasnir ")
            addSessionText("ask Quasnir about it", 2L, messageId = "m")
        }
        assertEquals(listOf("Quasnir"), model.mendedWords)
    }
}
