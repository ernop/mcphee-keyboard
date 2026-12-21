package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.SwipeDecoder
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class CommonNamesTest {

    companion object {
        private lateinit var suggester: TapWordSuggester
        private lateinit var decoder: SwipeDecoder

        @BeforeClass
        @JvmStatic
        fun setUpClass() {
            suggester = TapWordSuggester.fromAssets(
                TestLexiconAssets.en30kText,
                TestLexiconAssets.bigramsText,
                TestLexiconAssets.lexiconFilter,
                TestLexiconAssets.commonNamesText,
            )
            decoder = SwipeDecoder.fromAssets(
                TestLexiconAssets.en30kText,
                TestLexiconAssets.bigramsText,
                TestLexiconAssets.lexiconFilter,
                TestLexiconAssets.commonNamesText,
            )
        }

        private fun synthesizeSwipe(word: String, geom: com.fuseki.mcpheekeyboard.swipe.KeyGeometry): List<SwipePoint> {
            val pts = ArrayList<SwipePoint>(word.length * 6)
            for (i in word.indices) {
                val c0 = word[i] - 'a'
                val x0 = geom.keyX(c0)
                val y0 = geom.keyY(c0)
                if (i == 0) {
                    pts.add(SwipePoint(x0, y0))
                } else {
                    val prev = word[i - 1] - 'a'
                    val px = geom.keyX(prev)
                    val py = geom.keyY(prev)
                    for (step in 1..6) {
                        val f = step / 6f
                        pts.add(SwipePoint(px + (x0 - px) * f, py + (y0 - py) * f))
                    }
                }
            }
            return pts
        }
    }

    @Test
    fun bundledCommonNamesAssetContainsTopFirstAndLastNames() {
        val names = TestLexiconAssets.commonNames
        assertTrue("Expected >= 8000 unique top 5k+5k first+last names, got ${names.size}", names.size >= 8000)
        val set = names.toSet()
        for (expected in listOf(
            "James", "Mary", "Ernest", "Sarah", "Jennifer", "Liam", "Olivia", "Aiden", "Mateo",
            "Mila", "Isla", "Maverick", "Lainey", "Nova", "Willow", "Valentina", "Grayson", "Delilah",
            "Smith", "Johnson", "Garcia", "Hernandez", "Nguyen", "Patel", "Rodriguez", "McDonald", "O'Brien",
            "Kowalski", "O'Reilly",
        )) {
            assertTrue("Expected $expected in common-names-en.txt", expected in set)
        }
    }

    @Test
    fun commonEnglishWordsSharingNameSpellingsRemainStandardLowercase() {
        suggester.updateLayoutGeometry(SwipeGeometry.DEFAULT_GEOMETRY)
        for (word in listOf("will", "may", "green", "brown", "good", "king", "mark", "park", "young", "long")) {
            assertTrue("Expected $word known", suggester.isKnownWord(word))
            assertFalse(
                "Standard word '$word' must not trigger boundary auto-correct into capitalized name",
                suggester.needsBoundaryAutoCorrectCheck(word),
            )
        }
    }

    @Test
    fun c16StandardWordsAlwaysBeatCollidingNamesAndKeepAutoCommit() {
        val c16Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.C16_C9_10K)
        suggester.updateLayoutGeometry(c16Geom)

        // "began" (dfb+qwer+ijgv+aczx+n -> raw "deian") collides on C16 with "Brian".
        val beganBoundary = suggester.suggestForBoundary("deian", maxResults = 4)
        assertTrue("Expected suggestions for 'deian'", beganBoundary.isNotEmpty())
        assertEquals("Standard word 'began' must win slot 0 over 'Brian'", "began", beganBoundary[0].word)
        assertTrue("Standard word 'began' must retain autoCommit despite colliding 'Brian'", beganBoundary[0].autoCommit)
        val brianPick = beganBoundary.firstOrNull { it.word == "Brian" }
        assertTrue("Expected 'Brian' to remain available as secondary visual pick, got $beganBoundary", brianPick != null)
        assertFalse("'Brian' must never autoCommit when 'began' matches", brianPick!!.autoCommit)

        // "come" (aczx+okp+ml+qwer -> raw "aole") collides on C16 with "Cole".
        val comeBoundary = suggester.suggestForBoundary("aole", maxResults = 4)
        assertEquals("come", comeBoundary.first().word)
        assertTrue(comeBoundary.first().autoCommit)
        assertFalse(comeBoundary.any { it.word == "Cole" && it.autoCommit })

        // "like" (ml+ijgv+okp+qwer -> raw "lioe") collides on C16 with "Mike".
        val likeActive = suggester.suggest("lioe", maxResults = 6)
        assertTrue("Standard word must take slot 0, got $likeActive", likeActive.first().word in setOf("like", "mile", "pike", "lime", "live", "line"))
        assertFalse("'Mike' must never take slot 0", likeActive.first().word == "Mike")
    }

    @Test
    fun c16NamesSurfaceWhenNothingElseMatches() {
        val c16Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.C16_C9_10K)
        suggester.updateLayoutGeometry(c16Geom)

        // "Jennifer" -> ijgv(i) + qwer(e) + n + n + ijgv(i) + dfb(d) + qwer(e) + qwer(e) = "iennidee"
        val jenn = suggester.suggestForBoundary("iennidee", maxResults = 4)
        assertEquals("Jennifer", jenn.firstOrNull()?.word)
        assertTrue("Expected autoCommit when only 'Jennifer' matches", jenn.first().autoCommit)

        // "Ernest" -> qwer(e) + qwer(e) + n + qwer(e) + s + t = "eenest"
        val ernest = suggester.suggestForBoundary("eenest", maxResults = 4)
        assertEquals("Ernest", ernest.firstOrNull()?.word)
        assertTrue("Expected autoCommit when only 'Ernest' matches", ernest.first().autoCommit)

        // "Sarah" -> s + aczx(a) + qwer(e) + aczx(a) + yuh(h) = "saeah"
        val sarah = suggester.suggestForBoundary("saeah", maxResults = 4)
        assertEquals("Sarah", sarah.firstOrNull()?.word)
        assertTrue("Expected autoCommit when only 'Sarah' matches", sarah.first().autoCommit)

        // Brand-new names absent from en-30k: "Alvarado", "O'Brien", "Hernandez"
        // "Alvarado" -> aczx(a) + ml(l) + ijgv(i) + aczx(a) + qwer(e) + aczx(a) + dfb(d) + okp(o) = "aliaeado"
        val alvarado = suggester.suggestForBoundary("aliaeado", maxResults = 4)
        assertEquals("Alvarado", alvarado.firstOrNull()?.word)
        assertTrue(alvarado.first().autoCommit)

        // "O'Brien" -> okp(o) + dfb(d) + qwer(e) + ijgv(i) + qwer(e) + n = "odeien"
        val obrien = suggester.suggestForBoundary("odeien", maxResults = 4)
        assertEquals("O'Brien", obrien.firstOrNull()?.word)
        assertTrue(obrien.first().autoCommit)
    }

    @Test
    fun activePrefixesAndNextWordDoNotSpamNamesWhileUniqueNamePrefixesWork() {
        suggester.updateLayoutGeometry(SwipeGeometry.DEFAULT_GEOMETRY)

        val miActive = suggester.suggest("mi", maxResults = 4)
        assertTrue("Expected standard completions for 'mi', got $miActive", miActive.isNotEmpty())
        assertFalse("Names must not crowd out 'mi' completions: $miActive", miActive.any { it.word in setOf("Michael", "Michelle", "Miller", "Mike") })

        // Unique name prefixes with no standard English prefix completions
        val hernand = suggester.suggest("hernand", maxResults = 4)
        assertTrue("Expected 'Hernandez' visual completion for 'hernand', got $hernand", hernand.any { it.word == "Hernandez" && !it.autoCommit })

        val jennif = suggester.suggest("jennif", maxResults = 4)
        assertTrue("Expected 'Jennifer' visual completion for 'jennif', got $jennif", jennif.any { it.word == "Jennifer" && !it.autoCommit })

        val nguy = suggester.suggest("nguy", maxResults = 4)
        assertTrue("Expected 'Nguyen' visual completion behind 'guy' for 'nguy', got $nguy", nguy.any { it.word == "Nguyen" && !it.autoCommit })
        assertFalse("'Nguyen' must not outrank 1-edit standard word 'guy' on 'nguy'", nguy.first().word == "Nguyen")

        // Exact lowercase surname with zero standard English words: "nguyen" -> "Nguyen" at slot 0
        val nguyen = suggester.suggestForBoundary("nguyen", maxResults = 4)
        assertEquals("Nguyen", nguyen.firstOrNull()?.word)
        assertTrue("Expected auto-capitalization when only 'Nguyen' matches", nguyen.first().autoCommit)

        // QWERTY typo hitting a rare name ('dona' -> 'do a' / 'done') still fixes to standard English, never 'Dona'
        val dona = suggester.suggestForBoundary("dona", maxResults = 4)
        assertEquals("do a", dona.firstOrNull()?.word)
        assertFalse("Rare name 'Dona' must not win slot 0 over standard English", dona.first().word == "Dona")
        assertFalse("Rare name 'Dona' must never autoCommit when standard English matches", dona.any { it.word == "Dona" && it.autoCommit })

        // Literal 'ernest' on QWERTY must NOT auto-corrupt to rare 'earnest'
        val ernestQwerty = suggester.suggestForBoundary("ernest", maxResults = 4)
        assertFalse(
            "Literal 'ernest' must not auto-replace with 'earnest': $ernestQwerty",
            ernestQwerty.any { it.word.equals("earnest", ignoreCase = true) && it.autoCommit },
        )
        assertTrue("Expected 'Ernest' available visually on QWERTY: $ernestQwerty", ernestQwerty.any { it.word == "Ernest" })

        // Next-word predictions must never emit stock person names
        val nextAfterHello = suggester.predictNextWords("hello", maxResults = 3)
        assertFalse(nextAfterHello.any { it in setOf("James", "John", "Michael", "Sarah", "David") })
    }

    @Test
    fun fullHunspellDictionaryDisambiguatesOutsideEn30kOnC16() {
        val c16Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.C16_C9_10K)
        suggester.updateLayoutGeometry(c16Geom)

        // Exact C16 keystroke sequences (using each merged key's primary letter) for everyday
        // English words outside the 2005 en-30k slice ("rearrange", "backspace", "swipe",
        // "unplugged", "abbreviate", "screenshot", "autocorrect", "overseer").
        fun encodeC16(word: String): String = buildString(word.length) {
            for (ch in word) {
                val grp = c16Geom.mergedGroupOf(ch)
                append(grp[0])
            }
        }

        for (target in listOf(
            "rearrange",
            "rearranged",
            "backspace",
            "swipe",
            "swiping",
            "autocorrect",
            "unplugged",
            "abbreviate",
            "screenshot",
            "overseer",
        )) {
            val typed = encodeC16(target)
            val res = suggester.suggestForBoundary(typed, maxResults = 4)
            assertEquals(
                "Expected full Hunspell C16 disambiguation for '$target' (typed '$typed'), got $res",
                target,
                res.firstOrNull()?.word,
            )
            assertTrue("Expected autoCommit for '$target', got $res", res.first().autoCommit)
        }
    }

    @Test
    fun midSentenceExplicitShiftPromotesPersonNamesWhileSentenceStartAndLowercaseProtectRegularWords() {
        val c16Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.C16_C9_10K)
        suggester.updateLayoutGeometry(c16Geom)

        // Lowercase mid-sentence: "with deian" -> regular word "began" wins, "Brian" stays visual pick.
        val lowerMid = suggester.suggestForBoundary("deian", previousWord = "with", maxResults = 4)
        assertEquals("began", lowerMid.firstOrNull()?.word)
        assertTrue(lowerMid.first().autoCommit)
        assertTrue(lowerMid.any { it.word == "Brian" && !it.autoCommit })

        // Sentence-start auto-cap (previousWord == null): "Deian" -> "Began" wins, "Brian" stays visual pick.
        val sentenceStart = suggester.suggestForBoundary("Deian", previousWord = null, maxResults = 4)
        assertEquals("Began", sentenceStart.firstOrNull()?.word)
        assertTrue(sentenceStart.first().autoCommit)
        assertTrue(sentenceStart.any { it.word == "Brian" && !it.autoCommit })

        // Deliberate mid-sentence Shift (previousWord != null): "with Deian" -> "Brian" takes slot 0!
        val explicitShiftBrian = suggester.suggestForBoundary("Deian", previousWord = "with", maxResults = 4)
        assertEquals("Deliberate mid-sentence Shift should promote 'Brian', got $explicitShiftBrian", "Brian", explicitShiftBrian.firstOrNull()?.word)
        assertTrue("Expected 'Brian' to autoCommit on deliberate mid-sentence Shift, got $explicitShiftBrian", explicitShiftBrian.first().autoCommit)
        assertTrue("Regular word 'Began' should remain available as fallback, got $explicitShiftBrian", explicitShiftBrian.any { it.word == "Began" })

        // Deliberate mid-sentence Shift: "tell Lioe" -> "Mike" takes slot 0 over "Like",
        // and "ask Aole" -> "Cole" takes slot 0 over "Come"!
        val explicitShiftMike = suggester.suggestForBoundary("Lioe", previousWord = "tell", maxResults = 4)
        assertEquals("Deliberate mid-sentence Shift should promote 'Mike', got $explicitShiftMike", "Mike", explicitShiftMike.firstOrNull()?.word)
        assertTrue(explicitShiftMike.first().autoCommit)

        val explicitShiftCole = suggester.suggestForBoundary("Aole", previousWord = "ask", maxResults = 4)
        assertEquals("Deliberate mid-sentence Shift should promote 'Cole', got $explicitShiftCole", "Cole", explicitShiftCole.firstOrNull()?.word)
        assertTrue(explicitShiftCole.first().autoCommit)

        // A field that capitalizes every word produced that capital, so it is not a deliberate Shift.
        val autoCapped = suggester.suggestForBoundary("Deian", previousWord = "with", maxResults = 4, leadingCapsAreAutomatic = true)
        assertEquals("Auto-capitalized 'Deian' must keep 'Began' first, got $autoCapped", "Began", autoCapped.firstOrNull()?.word)
        assertTrue(autoCapped.first().autoCommit)
        assertTrue(autoCapped.any { it.word == "Brian" && !it.autoCommit })
    }

    @Test
    fun syncedContactNamesBeatGenericNamesWithoutDisplacingLowercaseEnglishWords() {
        val localSuggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            TestLexiconAssets.commonNamesText,
        )
        val localDecoder = SwipeDecoder.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            TestLexiconAssets.commonNamesText,
        )
        val contacts = listOf("Zhiwei", "Katarzyna", "Drian", "Brian", "Will", "May")
        localSuggester.updateUserLists(emptyList(), emptyList(), contacts)
        localDecoder.updateUserLists(emptyList(), contacts)

        // Standard lowercase words sharing a contact name ("will", "may") stay 100% untouched.
        localSuggester.updateLayoutGeometry(SwipeGeometry.DEFAULT_GEOMETRY)
        assertFalse(localSuggester.needsBoundaryAutoCorrectCheck("will"))
        assertFalse(localSuggester.needsBoundaryAutoCorrectCheck("may"))

        // Contact name NOT in Census list ("Zhiwei") works on QWERTY (auto-cap, prefix, typo recovery) and swipe!
        val zhiweiExact = localSuggester.suggestForBoundary("zhiwei", maxResults = 4)
        assertEquals("Zhiwei", zhiweiExact.firstOrNull()?.word)
        assertTrue(zhiweiExact.first().autoCommit)

        val zhiweiPrefix = localSuggester.suggest("zhiw", maxResults = 4)
        assertTrue("Expected 'Zhiwei' prefix completion, got $zhiweiPrefix", zhiweiPrefix.any { it.word == "Zhiwei" })

        val zhiweiTypo = localSuggester.suggest("Zhiwie", previousWord = "with", maxResults = 4)
        assertTrue("Expected 'Zhiwei' typo recovery on explicit Shift, got $zhiweiTypo", zhiweiTypo.any { it.word == "Zhiwei" })

        val katarzynaSwipe = localDecoder.decode(synthesizeSwipe("katarzyna", SwipeGeometry.DEFAULT_GEOMETRY), maxResults = 4)
        assertEquals("Katarzyna", katarzynaSwipe.firstOrNull()?.word)

        // On C16: even when "Brian" is in Contacts, lowercase "deian" STILL resolves to "began"!
        val c16Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.C16_C9_10K)
        localSuggester.updateLayoutGeometry(c16Geom)
        val lowerDeian = localSuggester.suggestForBoundary("deian", previousWord = "with", maxResults = 4)
        assertEquals("Contact 'Brian' must never hijack lowercase 'began', got $lowerDeian", "began", lowerDeian.firstOrNull()?.word)
        assertTrue(lowerDeian.first().autoCommit)

        // When only a rarer contact name ("Drian") is in Contacts (removing "Brian" from contacts),
        // deliberate mid-sentence Shift on "with Deian" promotes Contact "Drian" over Census "Brian"!
        localSuggester.updateUserLists(emptyList(), emptyList(), listOf("Drian", "Zhiwei"))
        val shiftDrian = localSuggester.suggestForBoundary("Deian", previousWord = "with", maxResults = 4)
        assertEquals("Synced contact 'Drian' should outrank generic Census 'Brian', got $shiftDrian", "Drian", shiftDrian.firstOrNull()?.word)
        assertTrue(shiftDrian.first().autoCommit)
    }

    @Test
    fun swipeDecoderKeepsRegularWordsFirstAndSupportsUniqueNames() {
        decoder.updateLayoutGeometry(SwipeGeometry.DEFAULT_GEOMETRY)

        val likeHits = decoder.decode(synthesizeSwipe("like", SwipeGeometry.DEFAULT_GEOMETRY), maxResults = 4)
        assertEquals("like", likeHits.firstOrNull()?.word)

        val hernandezHits = decoder.decode(synthesizeSwipe("hernandez", SwipeGeometry.DEFAULT_GEOMETRY), maxResults = 4)
        assertEquals("Hernandez", hernandezHits.firstOrNull()?.word)

        val jenniferHits = decoder.decode(synthesizeSwipe("jennifer", SwipeGeometry.DEFAULT_GEOMETRY), maxResults = 4)
        assertEquals("Jennifer", jenniferHits.firstOrNull()?.word)
    }

    @Test
    fun ignoredContactNameIsOfferedByNeitherTapNorSwipe() {
        val localSuggester = TapWordSuggester.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            TestLexiconAssets.commonNamesText,
        )
        val localDecoder = SwipeDecoder.fromAssets(
            TestLexiconAssets.en30kText,
            TestLexiconAssets.bigramsText,
            TestLexiconAssets.lexiconFilter,
            TestLexiconAssets.commonNamesText,
        )
        localSuggester.updateLayoutGeometry(SwipeGeometry.DEFAULT_GEOMETRY)
        localDecoder.updateLayoutGeometry(SwipeGeometry.DEFAULT_GEOMETRY)
        val contacts = listOf("Katarzyna", "Zhiwei")
        val swipe = synthesizeSwipe("katarzyna", SwipeGeometry.DEFAULT_GEOMETRY)
        localSuggester.updateUserLists(emptyList(), emptyList(), contacts)
        localDecoder.updateUserLists(emptyList(), contacts, emptyList())
        assertEquals("Katarzyna", localDecoder.decode(swipe, maxResults = 4).firstOrNull()?.word)
        assertTrue(localSuggester.suggest("katarzy", maxResults = 4).any { it.word == "Katarzyna" })

        localSuggester.updateUserLists(emptyList(), listOf("katarzyna"), contacts)
        localDecoder.updateUserLists(emptyList(), contacts, listOf(" Katarzyna"))
        val swiped = localDecoder.decode(swipe, maxResults = 4)
        assertFalse("Ignored contact must not be swiped, got $swiped", swiped.any { it.word.equals("katarzyna", true) })
        val tapped = localSuggester.suggest("katarzy", maxResults = 4)
        assertFalse("Ignored contact must not be tapped, got $tapped", tapped.any { it.word.equals("katarzyna", true) })
        assertEquals("Zhiwei", localSuggester.suggestForBoundary("zhiwei", maxResults = 4).firstOrNull()?.word)
    }
}
