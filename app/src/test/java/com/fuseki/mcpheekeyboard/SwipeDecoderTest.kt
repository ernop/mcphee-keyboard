package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import com.fuseki.mcpheekeyboard.mcphee.ShiftMode
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeCandidate
import com.fuseki.mcpheekeyboard.swipe.SwipeDecoder
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.swipe.SwipeTextHelper
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.Random
import kotlin.math.hypot

class SwipeDecoderTest {

    @Test
    fun switchingThroughEveryLayoutBuildsNoTemplatesUntilASwipe() {
        val local = SwipeDecoder.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        local.updateUserLists(listOf("Zorblax"), listOf("Lovelace"), emptySet())
        local.updatePersonalModel(learnedModel("glimmerbox"))
        assertNull(local.builtTemplatesForTest())
        for (design in PrefsStore.QwertyDesign.entries) {
            val geom = KeyboardLayout.computeKeyGeometry(design)
            local.updateLayoutGeometry(geom)
            assertSame(geom, local.activeGeometryForTest())
        }
        assertNull(local.builtTemplatesForTest())
        assertNull(local.builtOverlayPositionsForTest())
        // A path too short to be a swipe builds nothing either.
        assertTrue(local.decode(listOf(SwipePoint(1f, 0f), SwipePoint(1.1f, 0f))).isEmpty())
        assertNull(local.builtTemplatesForTest())
    }

    @Test
    fun keepsOneLayoutsTemplatesAcrossLayoutsNobodySwipesOn() {
        val local = SwipeDecoder.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        local.updateUserLists(listOf("Zorblax"), emptyList(), emptySet())
        val classic = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
        val c16 = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16)
        assertFalse(c16.samePositions(classic))

        local.updateLayoutGeometry(c16)
        val onC16 = local.decode(simulateHumanSwipeOnGeometry(c16, "keyboard", 0f, 0f, 0f, 0f, 1L))
        val c16Templates = local.builtTemplatesForTest() ?: error("a swipe builds templates")
        // A detour through Classic without a swipe, as in a password field, keeps C16's templates.
        local.updateLayoutGeometry(classic)
        assertSame(c16Templates, local.builtTemplatesForTest())
        local.updateLayoutGeometry(c16)
        assertEquals(onC16, local.decode(simulateHumanSwipeOnGeometry(c16, "keyboard", 0f, 0f, 0f, 0f, 1L)))
        assertSame(c16Templates, local.builtTemplatesForTest())

        // A swipe on Classic replaces them.
        local.updateLayoutGeometry(classic)
        assertEquals("keyboard", topWord(local, classic, "keyboard"))
        val classicTemplates = local.builtTemplatesForTest() ?: error("a swipe builds templates")
        assertNotSame(c16Templates, classicTemplates)

        // Classic's letters with a different Space: the same letter positions, so the same templates.
        val otherSpace = KeyGeometry(
            keyX = FloatArray(26) { classic.keyX(it) },
            keyY = FloatArray(26) { classic.keyY(it) },
            mergedGroups = classic.mergedGroups.toTypedArray(),
            maxLetterRowY = classic.maxLetterRowY,
            rowWidth = classic.rowWidth,
            spaceBelowX = FloatArray(52) { Float.NaN },
        )
        local.updateLayoutGeometry(otherSpace)
        assertEquals("Zorblax", topWord(local, otherSpace, "zorblax"))
        assertSame(classicTemplates, local.builtTemplatesForTest())
        assertSame(classic, local.builtOverlayPositionsForTest())
    }

    @Test
    fun decodesAfterEverySwitchAsAFreshBuildWould() {
        val local = SwipeDecoder.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        val fresh = SwipeDecoder.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        for (d in listOf(local, fresh)) {
            d.updateUserLists(listOf("Zorblax"), listOf("Lovelace"), emptySet())
            d.updatePersonalModel(learnedModel("glimmerbox"))
        }
        val walk = PrefsStore.QwertyDesign.entries + listOf(
            PrefsStore.QwertyDesign.COMPACT_16,
            PrefsStore.QwertyDesign.QWERTY_CLASSIC,
            PrefsStore.QwertyDesign.COMPACT_16,
        )
        var previous: KeyGeometry? = null
        var previousTemplates: FloatArray? = null
        for (design in walk) {
            val geom = KeyboardLayout.computeKeyGeometry(design)
            local.updateLayoutGeometry(geom)
            fresh.updateLayoutGeometry(geom)
            fresh.releaseTemplates()
            var decoded = 0
            for (word in listOf("keyboard", "zorblax", "lovelace", "glimmerbox", "the")) {
                val points = word.map { geom.keyX(it - 'a') to geom.keyY(it - 'a') }.toSet()
                if (points.size < 2) continue
                val pts = simulateHumanSwipeOnGeometry(geom, word, 0.10f, 0.15f, 0f, 0f, 3L)
                assertEquals("${design.id} $word", fresh.decode(pts), local.decode(pts))
                decoded++
            }
            assertTrue(design.id, decoded > 0)
            val built = local.builtTemplatesForTest() ?: error("${design.id}: a swipe builds templates")
            if (previous != null && previous.samePositions(geom)) {
                assertSame(design.id, previousTemplates, built)
            } else {
                assertNotSame(design.id, previousTemplates, built)
            }
            previous = geom
            previousTemplates = built
        }
    }

    @Test
    fun releasedTemplatesAreRebuiltByTheNextSwipe() {
        val local = SwipeDecoder.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        local.updateUserLists(listOf("Zorblax"), emptyList(), emptySet())
        val classic = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
        local.updateLayoutGeometry(classic)
        val pts = simulateHumanSwipeOnGeometry(classic, "zorblax", 0.10f, 0.15f, 0f, 0f, 5L)
        val before = local.decode(pts)
        assertEquals("Zorblax", before.first().word)
        val first = local.builtTemplatesForTest() ?: error("a swipe builds templates")
        local.releaseTemplates()
        assertNull(local.builtTemplatesForTest())
        assertNull(local.builtOverlayPositionsForTest())
        assertEquals(before, local.decode(pts))
        assertNotSame(first, local.builtTemplatesForTest())
    }

    @Test
    fun userListChangesReachTheNextSwipeWithoutRebuildingTheLexicon() {
        val local = SwipeDecoder.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        val classic = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
        local.updateLayoutGeometry(classic)
        // Set before anything is built.
        local.updateUserLists(listOf("Zorblax"), emptyList(), emptySet())
        assertEquals("Zorblax", topWord(local, classic, "zorblax"))
        val templates = local.builtTemplatesForTest() ?: error("a swipe builds templates")

        // Changed after the build: the next swipe sees the new list on the same lexicon templates.
        local.updateUserLists(listOf("Quixblot"), emptyList(), emptySet())
        assertNull(local.builtOverlayPositionsForTest())
        assertEquals("Quixblot", topWord(local, classic, "quixblot"))
        assertFalse(swipe(local, classic, "zorblax").any { it.word == "Zorblax" })
        assertSame(templates, local.builtTemplatesForTest())

        local.updatePersonalModel(learnedModel("glimmerbox"))
        assertTrue(swipe(local, classic, "glimmerbox").any { it.word == "glimmerbox" })
        // A model with the same learned words keeps the built custom-word templates.
        local.updatePersonalModel(learnedModel("glimmerbox"))
        assertSame(classic, local.builtOverlayPositionsForTest())
        local.updatePersonalModel(com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel.EMPTY)
        assertFalse(swipe(local, classic, "glimmerbox").any { it.word == "glimmerbox" })
        assertSame(templates, local.builtTemplatesForTest())
    }

    @Test
    fun decodesDuringSwitchesAndListUpdatesFromAnotherThreadMatchOneConsistentState() {
        val designs = listOf(
            PrefsStore.QwertyDesign.QWERTY_CLASSIC,
            PrefsStore.QwertyDesign.QWERTY_INVERTED,
            PrefsStore.QwertyDesign.COMPACT_16,
        )
        val geoms = designs.map { KeyboardLayout.computeKeyGeometry(it) }
        val lists = listOf(listOf("Zorblax"), listOf("Quixblot"))
        val classic = geoms[0]
        val inputs = listOf("keyboard", "zorblax", "quixblot").map {
            simulateHumanSwipeOnGeometry(classic, it, 0.10f, 0.15f, 0f, 0f, 9L)
        }
        // Every result a decode may give: one geometry with one list, never a mix.
        val reference = SwipeDecoder.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        val allowed = inputs.map { pts ->
            geoms.flatMap { geom ->
                lists.map { list ->
                    reference.updateLayoutGeometry(geom)
                    reference.updateUserLists(list, emptyList(), emptySet())
                    reference.decode(pts)
                }
            }.toSet()
        }
        assertTrue(allowed.all { it.size > 1 })

        val local = SwipeDecoder.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        local.updateUserLists(lists[0], emptyList(), emptySet())
        val failures = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val writer = Thread {
            var i = 0
            while (running.get()) {
                local.updateLayoutGeometry(geoms[i % geoms.size])
                if (i % 2 == 0) local.updateUserLists(lists[(i / 2) % lists.size], emptyList(), emptySet())
                if (i % 7 == 0) local.releaseTemplates()
                i++
                Thread.sleep(1)
            }
        }
        val readers = List(2) { r ->
            Thread {
                repeat(30) { k ->
                    val which = (k + r) % inputs.size
                    val result = local.decode(inputs[which])
                    if (result !in allowed[which]) failures.add("reader $r decode $k: $result")
                }
            }
        }
        val uncaught = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        (readers + writer).forEach { t -> t.setUncaughtExceptionHandler { _, e -> uncaught.add(e) } }
        writer.start()
        readers.forEach { it.start() }
        readers.forEach { it.join() }
        running.set(false)
        writer.join()
        assertTrue(uncaught.joinToString(), uncaught.isEmpty())
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun swipe(decoder: SwipeDecoder, geom: KeyGeometry, word: String): List<SwipeCandidate> =
        decoder.decode(simulateHumanSwipeOnGeometry(geom, word, 0f, 0f, 0f, 0f, 1L))

    private fun topWord(decoder: SwipeDecoder, geom: KeyGeometry, word: String): String? =
        swipe(decoder, geom, word).firstOrNull()?.word

    private fun learnedModel(word: String): com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel {
        val builder = com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel.Builder { false }
        for (prev in listOf("this", "new", "the")) builder.addTypedText("$prev $word")
        return builder.build()
    }

    @Test
    fun decodesCleanAndNoisyHumanSwipesWithHighAccuracyAndLowLatency() {
        val expectedBySwipe = mapOf(
            "dont" to "don't",
            "im" to "I'm",
            "youre" to "you're",
            "cant" to "can't",
            "thats" to "that's",
        )
        val cases: List<Pair<String, String?>> = listOf(
            "the" to null,
            "and" to null,
            "hello" to null,
            "world" to null,
            "word" to null,
            "quick" to null,
            "keyboard" to null,
            "people" to null,
            "because" to null,
            "coffee" to null,
            "running" to null,
            "apple" to null,
            "there" to null,
            "three" to null,
            "to" to "want",
            "too" to "me",
            "good" to "a",
            "this" to null,
            "that" to null,
            "with" to null,
            "from" to null,
            "about" to null,
            "would" to null,
            "should" to null,
            "could" to null,
            "think" to null,
            "right" to null,
            "going" to null,
            "something" to null,
            "important" to null,
            "different" to null,
            "tomorrow" to null,
            "actually" to null,
            "in" to null,
            "on" to null,
            "we" to null,
            "all" to null,
            "see" to null,
            "have" to null,
            "dont" to null,
            "im" to null,
            "youre" to null,
            "cant" to null,
            "thats" to null,
        )

        var cleanTop1 = 0
        var cleanTop3 = 0
        for ((idx, pair) in cases.withIndex()) {
            val (letters, prev) = pair
            val expected = expectedBySwipe[letters] ?: letters
            val pts = simulateHumanSwipe(
                word = letters,
                jitter = 0.08f,
                cornerRadius = 0.15f,
                driftX = 0f,
                driftY = 0f,
                seed = 10L + idx,
            )
            val cands = decoder.decode(pts, previousWord = prev, maxResults = 5)
            val words = cands.map { it.word }
            if (words.firstOrNull() == expected) cleanTop1++
            if (expected in words.take(3)) cleanTop3++
        }

        // Warm JIT slightly, then measure realistic noisy decode accuracy & latency.
        decoder.decode(simulateHumanSwipe("keyboard", 0.22f, 0.30f, 0.15f, 0.12f, 1L), null)

        var noisyTop1 = 0
        var noisyTop3 = 0
        val totalNanos = ComputingTime.nanosOf {
            for ((idx, pair) in cases.withIndex()) {
                val (letters, prev) = pair
                val expected = expectedBySwipe[letters] ?: letters
                val pts = simulateHumanSwipe(
                    word = letters,
                    jitter = 0.22f,
                    cornerRadius = 0.30f,
                    driftX = 0.15f,
                    driftY = 0.12f,
                    seed = 100L + idx,
                )
                val cands = decoder.decode(pts, previousWord = prev, maxResults = 5)
                val words = cands.map { it.word }
                if (words.firstOrNull() == expected) noisyTop1++
                if (expected in words.take(3)) noisyTop3++
            }
        }

        val avgMs = (totalNanos / cases.size) / 1_000_000.0
        val cleanTop1Pct = 100.0 * cleanTop1 / cases.size
        val cleanTop3Pct = 100.0 * cleanTop3 / cases.size
        val noisyTop1Pct = 100.0 * noisyTop1 / cases.size
        val noisyTop3Pct = 100.0 * noisyTop3 / cases.size
        println(
            "SwipeDecoder JVM init=${initMs}ms words=${decoder.wordCount} bigrams=${decoder.bigramCount} " +
                "clean=${cleanTop1}/${cases.size} (${cleanTop1Pct.toInt()}%)/top3=${cleanTop3}/${cases.size} " +
                "noisy=${noisyTop1}/${cases.size} (${noisyTop1Pct.toInt()}%)/top3=${noisyTop3}/${cases.size} " +
                "avg=${"%.2f".format(avgMs)}ms",
        )

        assertTrue("Expected clean top-1 >= 90%, got $cleanTop1/${cases.size}", cleanTop1Pct >= 90.0)
        assertTrue("Expected clean top-3 >= 98%, got $cleanTop3/${cases.size}", cleanTop3Pct >= 98.0)
        assertTrue("Expected noisy top-1 >= 80%, got $noisyTop1/${cases.size}", noisyTop1Pct >= 80.0)
        assertTrue("Expected noisy top-3 >= 93%, got $noisyTop3/${cases.size}", noisyTop3Pct >= 93.0)
        assertTrue("Expected avg JVM decode < 15ms, got $avgMs", avgMs < 15.0)
    }

    @Test
    fun decodesCleanAndNoisySwipesOnC9SuperQwertyWithPhysicalKeyEndpoints() {
        val c9Geom = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.MERGE_08_NAV)
        // Verify nearestKeyIndices counts distinct physical keys so superkeys (y·u·h, i·j, o·k)
        // never starve out nearby vertical/horizontal neighbors like f/t/g·v.
        val nearYuh = c9Geom.nearestKeyIndices(
            c9Geom.keyX('u' - 'a'),
            c9Geom.keyY('u' - 'a'),
            maxRadius = 1.85f,
            maxCount = 6,
        ).map { ('a' + it) }.toSet()
        assertTrue("Expected all 3 y·u·h letters", setOf('y', 'u', 'h').all { it in nearYuh })
        assertTrue("Expected neighbors t, o, k, f within 6 physical keys, got $nearYuh", setOf('t', 'o', 'k', 'f').all { it in nearYuh })

        val localDecoder = SwipeDecoder.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        localDecoder.updateLayoutGeometry(c9Geom)

        val expectedBySwipe = mapOf(
            "dont" to "don't",
            "im" to "I'm",
            "youre" to "you're",
            "cant" to "can't",
            "thats" to "that's",
        )
        // Multi-key benchmark words on C9 (excluding single-key "we" whose letters share w·e).
        val cases: List<Pair<String, String?>> = listOf(
            "the" to null,
            "and" to null,
            "hello" to null,
            "world" to null,
            "word" to null,
            "quick" to null,
            "keyboard" to null,
            "people" to null,
            "because" to null,
            "coffee" to null,
            "running" to null,
            "apple" to null,
            "there" to null,
            "three" to null,
            "to" to "want",
            "too" to "me",
            "good" to "a",
            "this" to null,
            "that" to null,
            "with" to null,
            "from" to null,
            "about" to null,
            "would" to null,
            "should" to null,
            "could" to null,
            "think" to null,
            "right" to null,
            "going" to null,
            "something" to null,
            "important" to null,
            "different" to null,
            "tomorrow" to null,
            "actually" to null,
            "in" to null,
            "on" to null,
            "all" to null,
            "see" to null,
            "have" to null,
            "everything" to null,
            "very" to null,
            "zero" to null,
            "box" to null,
            "dont" to null,
            "im" to null,
            "youre" to null,
            "cant" to null,
            "thats" to null,
        )

        var cleanTop1 = 0
        var cleanTop3 = 0
        val cleanMisses = ArrayList<String>()
        for ((idx, pair) in cases.withIndex()) {
            val (letters, prev) = pair
            val expected = expectedBySwipe[letters] ?: letters
            val pts = simulateHumanSwipeOnGeometry(
                geom = c9Geom,
                word = letters,
                jitter = 0.08f,
                cornerRadius = 0.15f,
                driftX = 0f,
                driftY = 0f,
                seed = 10L + idx,
            )
            val words = localDecoder.decode(pts, previousWord = prev, maxResults = 5).map { it.word }
            if (words.firstOrNull() == expected) cleanTop1++ else cleanMisses.add("$expected->${words.take(3)}")
            if (expected in words.take(3)) cleanTop3++
        }

        // Warm JIT then measure noisy accuracy + latency on C9
        localDecoder.decode(simulateHumanSwipeOnGeometry(c9Geom, "keyboard", 0.20f, 0.25f, 0.12f, 0.10f, 1L), null)
        var noisyTop1 = 0
        var noisyTop3 = 0
        val totalNanos = ComputingTime.nanosOf {
            for ((idx, pair) in cases.withIndex()) {
                val (letters, prev) = pair
                val expected = expectedBySwipe[letters] ?: letters
                val pts = simulateHumanSwipeOnGeometry(
                    geom = c9Geom,
                    word = letters,
                    jitter = 0.20f,
                    cornerRadius = 0.25f,
                    driftX = 0.12f,
                    driftY = 0.10f,
                    seed = 100L + idx,
                )
                val words = localDecoder.decode(pts, previousWord = prev, maxResults = 5).map { it.word }
                if (words.firstOrNull() == expected) noisyTop1++
                if (expected in words.take(3)) noisyTop3++
            }
        }
        val avgMs = (totalNanos / cases.size) / 1_000_000.0
        val cleanTop1Pct = 100.0 * cleanTop1 / cases.size
        val cleanTop3Pct = 100.0 * cleanTop3 / cases.size
        val noisyTop1Pct = 100.0 * noisyTop1 / cases.size
        val noisyTop3Pct = 100.0 * noisyTop3 / cases.size
        println(
            "SwipeDecoder C9 clean=$cleanTop1/${cases.size} (${cleanTop1Pct.toInt()}%)/top3=$cleanTop3/${cases.size} " +
                "noisy=$noisyTop1/${cases.size} (${noisyTop1Pct.toInt()}%)/top3=$noisyTop3/${cases.size} " +
                "avg=${"%.2f".format(avgMs)}ms misses=$cleanMisses",
        )
        assertTrue("Expected C9 clean top-1 >= 80%, got $cleanTop1/${cases.size} ($cleanMisses)", cleanTop1Pct >= 80.0)
        assertTrue("Expected C9 clean top-3 >= 93%, got $cleanTop3/${cases.size} ($cleanMisses)", cleanTop3Pct >= 93.0)
        assertTrue("Expected C9 noisy top-1 >= 70%, got $noisyTop1/${cases.size}", noisyTop1Pct >= 70.0)
        assertTrue("Expected C9 avg JVM decode < 15ms, got $avgMs", avgMs < 15.0)
    }

    @Test
    fun decodesSwipesAcrossDeeperC9FamilyC10ToC15() {
        val localDecoder = SwipeDecoder.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        val expectedBySwipe = mapOf(
            "dont" to "don't",
            "im" to "I'm",
            "youre" to "you're",
            "cant" to "can't",
            "thats" to "that's",
        )
        val words = listOf(
            "the" to null,
            "and" to null,
            "hello" to null,
            "world" to null,
            "word" to null,
            "quick" to null,
            "keyboard" to null,
            "people" to null,
            "because" to null,
            "running" to null,
            "apple" to null,
            "there" to null,
            "to" to "want",
            "good" to "a",
            "this" to null,
            "that" to null,
            "with" to null,
            "from" to null,
            "about" to null,
            "would" to null,
            "should" to null,
            "could" to null,
            "think" to null,
            "right" to null,
            "going" to null,
            "something" to null,
            "important" to null,
            "different" to null,
            "tomorrow" to null,
            "actually" to null,
            "have" to null,
            "everything" to null,
            "very" to null,
            "zero" to null,
            "box" to null,
            "dont" to null,
            "youre" to null,
            "cant" to null,
            "thats" to null,
        )
        val specs = listOf(
            PrefsStore.QwertyDesign.MERGE_10 to 75.0,
            PrefsStore.QwertyDesign.MERGE_13 to 65.0,
            PrefsStore.QwertyDesign.COMPACT_16 to 50.0,
            PrefsStore.QwertyDesign.COMPACT_16_ASTRA to 50.0,
            PrefsStore.QwertyDesign.COMPACT_14_VOWEL to 50.0,
            PrefsStore.QwertyDesign.COMPACT_16_LOCAL to 50.0,
            PrefsStore.QwertyDesign.COMPACT_15_SPLIT_R to 50.0,
            PrefsStore.QwertyDesign.COMPACT_14_LOCAL to 50.0,
            PrefsStore.QwertyDesign.COMPACT_16_RAISED to 45.0,
            PrefsStore.QwertyDesign.COMPACT_15_VOWEL to 50.0,
            PrefsStore.QwertyDesign.ULTRA_17 to 45.0,
            PrefsStore.QwertyDesign.ULTRA_18 to 45.0,
        )
        for ((design, minCleanTop1Pct) in specs) {
            val geom = KeyboardLayout.computeKeyGeometry(design)
            localDecoder.updateLayoutGeometry(geom)
            var cleanTop1 = 0
            var cleanTop3 = 0
            var noisyTop1 = 0
            var noisyTop3 = 0
            var tested = 0
            for ((idx, pair) in words.withIndex()) {
                val (letters, prev) = pair
                // Skip any word whose collapsed letters all sit on a single physical key (0 swipe distance).
                val uniquePts = letters.map { ch -> geom.keyX(ch - 'a') to geom.keyY(ch - 'a') }.toSet()
                if (uniquePts.size < 2) continue
                tested++
                val expected = expectedBySwipe[letters] ?: letters
                val cleanPts = simulateHumanSwipeOnGeometry(geom, letters, 0.08f, 0.15f, 0f, 0f, 10L + idx)
                val cleanOut = localDecoder.decode(cleanPts, previousWord = prev, maxResults = 5).map { it.word }
                if (cleanOut.firstOrNull() == expected) cleanTop1++
                if (expected in cleanOut.take(3)) cleanTop3++

                val noisyPts = simulateHumanSwipeOnGeometry(geom, letters, 0.18f, 0.22f, 0.10f, 0.08f, 100L + idx)
                val noisyOut = localDecoder.decode(noisyPts, previousWord = prev, maxResults = 5).map { it.word }
                if (noisyOut.firstOrNull() == expected) noisyTop1++
                if (expected in noisyOut.take(3)) noisyTop3++
            }
            val cleanPct = 100.0 * cleanTop1 / tested
            val cleanT3Pct = 100.0 * cleanTop3 / tested
            val noisyPct = 100.0 * noisyTop1 / tested
            val noisyT3Pct = 100.0 * noisyTop3 / tested
            println(
                "SwipeDecoder ${design.chipCode}: clean=$cleanTop1/$tested (${cleanPct.toInt()}%)/top3=${cleanT3Pct.toInt()}% " +
                    "noisy=$noisyTop1/$tested (${noisyPct.toInt()}%)/top3=${noisyT3Pct.toInt()}%",
            )
            assertTrue("${design.chipCode} clean top-1 $cleanPct% < $minCleanTop1Pct%", cleanPct >= minCleanTop1Pct)
            assertTrue("${design.chipCode} clean top-3 $cleanT3Pct% < 80%", cleanT3Pct >= 80.0)
        }
    }

    @Test
    fun filtersJunkTwoLetterCodesAndSupportsBigramBoost() {
        val wantId = wordToId.getValue("want")
        val toId = wordToId.getValue("to")
        val thankId = wordToId.getValue("thank")
        val youId = wordToId.getValue("you")
        val aId = wordToId.getValue("a")
        val goodId = wordToId.getValue("good")

        val stats = McpheeNativeBridge.typingUtil(
            "bigramStats",
            buildJsonObject {
                put("bigramsText", JsonPrimitive(bigramsText))
                put(
                    "pairs",
                    JsonArray(
                        listOf(wantId to toId, thankId to youId, aId to goodId).map { (first, second) ->
                            JsonArray(listOf(JsonPrimitive(first), JsonPrimitive(second)))
                        },
                    ),
                )
            },
        )?.jsonObject ?: error("bigramStats returned null")
        val bigramSize = stats.getValue("size").jsonPrimitive.int
        val lookups = McpheeNativeBridge.json.decodeFromJsonElement<List<Int>>(stats.getValue("lookups"))

        assertTrue("Expected >95k clean bigrams, got $bigramSize", bigramSize > 95_000)
        assertTrue("Expected positive half-bits for want->to", lookups[0] > 0)
        assertTrue("Expected positive half-bits for thank->you", lookups[1] > 0)
        assertTrue("Expected positive half-bits for a->good", lookups[2] > 0)

        for (target in listOf("all", "see", "the")) {
            val pts = simulateHumanSwipe(target, 0.10f, 0.15f, 0f, 0f, seed = 7L)
            val topWords = decoder.decode(pts, maxResults = 5).map { it.word }
            assertEquals("Expected '$target' at rank 1, got $topWords", target, topWords.first())
            assertFalse("Junk 2-letter token 'al' must not appear", "al" in topWords)
            assertFalse("Junk 2-letter token 'se' must not appear", "se" in topWords)
            assertFalse("Junk 2-letter token 'th' must not appear", "th" in topWords)
        }
    }

    @Test
    fun includesCustomDictionaryWordsAndPreservesCasing() {
        val localDecoder = SwipeDecoder.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        localDecoder.updateUserLists(listOf("McPhee", "Fuseki", "obstreperous", "invalid word", "1234", "x"))
        assertEquals(3, localDecoder.customWordCount)

        for (custom in listOf("McPhee", "Fuseki", "obstreperous")) {
            val pts = simulateHumanSwipe(custom.lowercase(), 0.12f, 0.20f, 0.05f, 0.05f, seed = 21L)
            val cands = localDecoder.decode(pts, maxResults = 5)
            val words = cands.map { it.word }
            assertEquals("Expected custom word '$custom' first, got $words", custom, words.firstOrNull())
            assertEquals(
                "Candidates must be case-insensitively deduplicated",
                words.size,
                words.map { it.lowercase() }.toSet().size,
            )
        }
    }

    @Test
    fun swipeUsesTheSharedVocabularyAndRefreshesInferredWordsWithGeometry() {
        val local = SwipeDecoder.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        val builder = com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel.Builder { false }
        for (word in listOf("this", "new", "the")) builder.addTypedText("$word glimmerbox")
        local.updatePersonalModel(builder.build())
        assertEquals(0, local.customWordCount)
        for (geom in listOf(SwipeGeometry.DEFAULT_GEOMETRY,
            KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16))) {
            local.updateLayoutGeometry(geom)
            for (word in listOf("Cupertino", "Anthropic", "GitHub", "dumpsys", "glimmerbox", "slay", "gunk")) {
                val pts = simulateHumanSwipeOnGeometry(geom, word.lowercase(), 0f, 0f, 0f, 0f, 1L)
                val results = local.decode(pts)
                assertTrue("$word: $results", results.any { it.word == word })
            }
        }
        local.updatePersonalModel(com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel.EMPTY)
        local.updateLayoutGeometry(SwipeGeometry.DEFAULT_GEOMETRY)
        val pts = simulateHumanSwipe("glimmerbox", 0f, 0f, 0f, 0f, 1L)
        assertFalse(local.decode(pts).any { it.word == "glimmerbox" })
    }

    @Test
    fun rejectsShortOrEmptyPaths() {
        assertTrue(decoder.decode(emptyList()).isEmpty())
        assertTrue(decoder.decode(listOf(SwipePoint(1.0f, 0.0f))).isEmpty())
        assertTrue(
            decoder.decode(
                listOf(
                    SwipePoint(1.0f, 0.0f),
                    SwipePoint(1.15f, 0.05f),
                    SwipePoint(1.25f, 0.08f),
                ),
            ).isEmpty(),
        )
    }

    @Test
    fun formatsSpacingCasingPreviousWordAndAlternatives() {
        assertFalse(SwipeTextHelper.needsLeadingSpace(""))
        assertFalse(SwipeTextHelper.needsLeadingSpace("hello "))
        assertFalse(SwipeTextHelper.needsLeadingSpace("hello\n"))
        assertFalse(SwipeTextHelper.needsLeadingSpace("("))
        assertFalse(SwipeTextHelper.needsLeadingSpace("\""))
        assertFalse(SwipeTextHelper.needsLeadingSpace("@"))
        assertTrue(SwipeTextHelper.needsLeadingSpace("hello"))
        assertTrue(SwipeTextHelper.needsLeadingSpace("hello,"))
        assertTrue(SwipeTextHelper.needsLeadingSpace("done."))

        assertEquals("hello", SwipeTextHelper.applyShiftMode("hello", ShiftMode.OFF))
        assertEquals("I'm", SwipeTextHelper.applyShiftMode("I'm", ShiftMode.OFF))
        assertEquals("McPhee", SwipeTextHelper.applyShiftMode("McPhee", ShiftMode.OFF))
        assertEquals("Hello", SwipeTextHelper.applyShiftMode("hello", ShiftMode.SHIFTED))
        assertEquals("Don't", SwipeTextHelper.applyShiftMode("don't", ShiftMode.SHIFTED))
        assertEquals("McPhee", SwipeTextHelper.applyShiftMode("McPhee", ShiftMode.SHIFTED))
        assertEquals("HELLO", SwipeTextHelper.applyShiftMode("hello", ShiftMode.CAPS_LOCK))
        assertEquals("MCPHEE", SwipeTextHelper.applyShiftMode("McPhee", ShiftMode.CAPS_LOCK))

        assertEquals("want", SwipeTextHelper.extractPreviousWord("I want "))
        assertEquals("hello", SwipeTextHelper.extractPreviousWord("hello"))
        assertNull(SwipeTextHelper.extractPreviousWord(""))
        assertNull(SwipeTextHelper.extractPreviousWord("   "))
        assertNull(SwipeTextHelper.extractPreviousWord("line one\n"))
        assertNull(SwipeTextHelper.extractPreviousWord("Sentence. "))
        assertNull(SwipeTextHelper.extractPreviousWord("Wait, "))

        val inserted = SwipeTextHelper.formatSwipeInsertion("don't", "Hello", ShiftMode.SHIFTED)
        assertEquals("Don't", inserted.committedWord)
        assertEquals(" Don't", inserted.fullText)
        assertTrue(inserted.hadLeadingSpace)

        val noSpace = SwipeTextHelper.formatSwipeInsertion("world", "Hello (", ShiftMode.OFF)
        assertEquals("world", noSpace.committedWord)
        assertEquals("world", noSpace.fullText)
        assertFalse(noSpace.hadLeadingSpace)

        val alts = SwipeTextHelper.buildAlternatives(
            candidates = listOf(
                SwipeCandidate("hello", 0.1f),
                SwipeCandidate("help", 0.3f),
                SwipeCandidate("HELL", 0.4f),
                SwipeCandidate("hell", 0.45f),
                SwipeCandidate("hero", 0.5f),
                SwipeCandidate("here", 0.6f),
            ),
            chosenWord = "Hello",
            shiftMode = ShiftMode.SHIFTED,
            maxAlternatives = 4,
        )
        assertEquals(listOf("Help", "HELL", "Hero", "Here"), alts)
    }

    @Test
    fun aStraightQuoteClosesAfterAWordAndOpensElsewhere() {
        for (closed in listOf("say \"hello\"", "\"done.\"", "(\"hello\"", "the dogs'", "'hello'", "'done.'")) {
            assertEquals(closed, " word", SwipeTextHelper.formatSwipeInsertion("word", closed, ShiftMode.OFF).fullText)
        }
        for (opened in listOf("\"", "say \"", "say '", "(\"", "line\n'", "say \"'")) {
            assertEquals(opened, "word", SwipeTextHelper.formatSwipeInsertion("word", opened, ShiftMode.OFF).fullText)
        }
        // An apostrophe after a lone letter waits for the rest of its word.
        for ((begun, rest) in listOf("at ten o'" to "clock", "y'" to "all", "Mr. O'" to "Brien")) {
            assertEquals(begun, rest, SwipeTextHelper.formatSwipeInsertion(rest, begun, ShiftMode.OFF).fullText)
        }
    }

    @Test
    fun appliesPersonalModelAndDocumentContextWithoutStopWordHijack() {
        val localDecoder = SwipeDecoder.fromAssets(en30kText, bigramsText, TestLexiconAssets.lexiconFilter)
        val personalBuilder = com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel.Builder(
            isVerifiedWord = { w -> w in wordToId },
        )
        repeat(8) {
            personalBuilder.addTypedText("hey man this result is pretty great")
        }
        localDecoder.updatePersonalModel(personalBuilder.build())

        // Ambiguous swipe between 'great' and 'guest' after 'pretty': bigram + personal history lifts 'great' to #1.
        val ambiguousGreat = simulateHumanSwipe("great", jitter = 0.20f, cornerRadius = 0.25f, driftX = 0.15f, driftY = 0.08f, seed = 42L)
        val resGreat = localDecoder.decode(
            points = ambiguousGreat,
            previousWord = "pretty",
            recentContextWords = setOf("great", "pretty"),
            maxResults = 4,
        )
        assertEquals("Expected 'great' first with context/personal boost, got $resGreat", "great", resGreat.firstOrNull()?.word)

        // Stop words in document context ("the") must not hijack neighboring swipes like "these".
        val swipeThese = simulateHumanSwipe("these", jitter = 0.10f, cornerRadius = 0.15f, driftX = 0f, driftY = 0f, seed = 17L)
        val resThese = localDecoder.decode(
            points = swipeThese,
            previousWord = "translate",
            recentContextWords = setOf("the", "and", "for"),
            maxResults = 4,
        )
        assertEquals("Expected 'these' first despite stop words in context, got $resThese", "these", resThese.firstOrNull()?.word)
    }

    private fun simulateHumanSwipe(
        word: String,
        jitter: Float,
        cornerRadius: Float,
        driftX: Float,
        driftY: Float,
        seed: Long,
    ): List<SwipePoint> = simulateHumanSwipeOnGeometry(
        geom = SwipeGeometry.DEFAULT_GEOMETRY,
        word = word,
        jitter = jitter,
        cornerRadius = cornerRadius,
        driftX = driftX,
        driftY = driftY,
        seed = seed,
    )

    private fun simulateHumanSwipeOnGeometry(
        geom: KeyGeometry,
        word: String,
        jitter: Float,
        cornerRadius: Float,
        driftX: Float,
        driftY: Float,
        seed: Long,
    ): List<SwipePoint> {
        val rng = Random(seed)
        val col = SwipeGeometry.collapseLetters(word)
        // Collapse consecutive letters that land on the same physical superkey (e.g. w·e, y·u·h).
        val raw = ArrayList<Pair<Float, Float>>(col.length)
        for (ch in col) {
            val idx = ch - 'a'
            val pt = geom.keyX(idx) to geom.keyY(idx)
            if (raw.isEmpty() || raw.last() != pt) {
                raw.add(pt)
            }
        }
        val noisy = raw.mapIndexed { i, (baseX, baseY) ->
            var x = baseX
            var y = baseY
            if (i in 1 until raw.lastIndex) {
                val (px, py) = raw[i - 1]
                val (nx, ny) = raw[i + 1]
                val v1x = px - x
                val v1y = py - y
                val v2x = nx - x
                val v2y = ny - y
                val l1 = hypot(v1x, v1y).coerceAtLeast(1e-4f)
                val l2 = hypot(v2x, v2y).coerceAtLeast(1e-4f)
                val bx = v1x / l1 + v2x / l2
                val by = v1y / l1 + v2y / l2
                val bl = hypot(bx, by)
                if (bl > 1e-4f) {
                    x += (bx / bl) * cornerRadius
                    y += (by / bl) * cornerRadius
                }
            }
            val jx = (rng.nextFloat() * 2f - 1f) * jitter
            val jy = (rng.nextFloat() * 2f - 1f) * jitter
            SwipePoint(x + driftX + jx, y + driftY + jy)
        }
        val out = ArrayList<SwipePoint>(noisy.size * 6)
        for (i in 0 until noisy.lastIndex) {
            val a = noisy[i]
            val b = noisy[i + 1]
            for (s in 0 until 6) {
                val t = s / 6f
                out.add(SwipePoint(a.x + t * (b.x - a.x), a.y + t * (b.y - a.y)))
            }
        }
        out.add(noisy.last())
        return out
    }

    companion object {
        private lateinit var en30kText: String
        private lateinit var bigramsText: String
        private lateinit var wordToId: Map<String, Int>
        private lateinit var decoder: SwipeDecoder
        private var initMs: Long = 0L

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            en30kText = TestLexiconAssets.en30kText
            bigramsText = TestLexiconAssets.bigramsText
            val filter = TestLexiconAssets.lexiconFilter

            val map = HashMap<String, Int>(45_000)
            var idx = 0
            for (line in en30kText.lineSequence()) {
                val w = line.trim()
                if (w.isNotEmpty()) {
                    map[w] = idx++
                }
            }
            wordToId = map

            val nanos = ComputingTime.nanosOf {
                decoder = SwipeDecoder.fromAssets(en30kText, bigramsText, filter)
            }
            initMs = nanos / 1_000_000L
        }
    }
}
