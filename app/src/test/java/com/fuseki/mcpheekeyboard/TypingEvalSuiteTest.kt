package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeAssetLoader
import com.fuseki.mcpheekeyboard.mcphee.McPheeEngine
import com.fuseki.mcpheekeyboard.mcphee.McPheeLogger
import com.fuseki.mcpheekeyboard.mcphee.McPheeStorage
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random
import kotlin.system.measureNanoTime

class TypingEvalSuiteTest {

    @Test
    fun bandedOsaDistanceMax2MatchesFullReferenceDp() {
        val fixedPairs = listOf(
            "" to "",
            "" to "a",
            "a" to "ab",
            "abc" to "",
            "ab" to "ba",
            "ca" to "ac",
            "aab" to "aba",
            "oshuld" to "should",
            "should" to "oshuld",
            "hpone" to "phone",
            "legnth" to "length",
            "toosl" to "tools",
            "otehr" to "other",
            "stlye" to "style",
            "typs" to "typos",
            "walke" to "walked",
            "ggreat" to "great",
            "aftert" to "after",
            "hightlight" to "highlight",
            "abcdef" to "abcfde",
            "abcdef" to "fedcba",
            "shhouuld" to "should",
            "abcdefg" to "abcfgde",
            "kitten" to "sitting",
            "flaw" to "lawn",
        )
        for ((a, b) in fixedPairs) {
            val ref = minOf(fullReferenceOsaDistance(a, b), 3)
            val got = TapWordSuggester.osaDistanceMax2(a, b)
            assertEquals("Mismatch for '$a' vs '$b'", ref, got)
            assertEquals("Symmetric mismatch for '$b' vs '$a'", ref, TapWordSuggester.osaDistanceMax2(b, a))
        }

        // Randomized fuzz across lengths 1..14 with 0..4 mutations
        val rng = Random(20261211)
        val alphabet = "abcdelnostu"
        repeat(2_000) {
            val baseLen = rng.nextInt(1, 13)
            val a = buildString {
                repeat(baseLen) { append(alphabet[rng.nextInt(alphabet.length)]) }
            }
            var cur = StringBuilder(a)
            val ops = rng.nextInt(0, 5)
            repeat(ops) {
                when (rng.nextInt(4)) {
                    0 -> if (cur.isNotEmpty()) cur[rng.nextInt(cur.length)] = alphabet[rng.nextInt(alphabet.length)]
                    1 -> if (cur.length < 14) cur.insert(rng.nextInt(cur.length + 1), alphabet[rng.nextInt(alphabet.length)])
                    2 -> if (cur.length > 1) cur.deleteCharAt(rng.nextInt(cur.length))
                    else -> if (cur.length >= 2) {
                        val p = rng.nextInt(cur.length - 1)
                        val tmp = cur[p]
                        cur[p] = cur[p + 1]
                        cur[p + 1] = tmp
                    }
                }
            }
            val b = cur.toString()
            val ref = minOf(fullReferenceOsaDistance(a, b), 3)
            val got = TapWordSuggester.osaDistanceMax2(a, b)
            assertEquals("Fuzz OSA mismatch for '$a' vs '$b'", ref, got)
        }
    }

    @Test
    fun evaluatesTapWordSuggesterAndMcPheeEngineScorecard() = runBlocking {
        val rows = ArrayList<String>()
        val failures = ArrayList<String>()
        var passed = 0
        var total = 0
        var totalTapNs = 0L
        var tapQueries = 0

        fun queryTap(word: String, prev: String? = null, ctx: Set<String> = emptySet(), maxResults: Int = 4): List<TapSuggestion> {
            lateinit var res: List<TapSuggestion>
            totalTapNs += measureNanoTime {
                res = suggester.suggest(word, previousWord = prev, recentContextWords = ctx, maxResults = maxResults)
            }
            tapQueries++
            return res
        }

        fun checkTop1(bucket: String, input: String, expected: String, requireAuto: Boolean? = null, prev: String? = null) {
            total++
            val res = queryTap(input, prev = prev)
            val top = res.firstOrNull()
            val ok = top != null && top.word == expected && (requireAuto == null || top.autoCommit == requireAuto)
            if (ok) passed++ else failures.add("$bucket '$input': expected top1='$expected' auto=$requireAuto, got $res")
            rows.add(String.format("%-14s | %-18s -> %-14s | top=%-14s auto=%-5s | %s",
                bucket, input, expected, top?.word ?: "<none>", top?.autoCommit ?: false, if (ok) "PASS" else "FAIL ($res)"))
        }

        fun checkOffered(bucket: String, input: String, expected: String, prev: String? = null) {
            total++
            val res = queryTap(input, prev = prev)
            val rank = res.indexOfFirst { it.word == expected }
            val ok = rank >= 0
            if (ok) passed++ else failures.add("$bucket '$input': expected '$expected' offered, got $res")
            rows.add(String.format("%-14s | %-18s in %-14s | rank=%-13d top=%-14s | %s",
                bucket, input, expected, if (rank >= 0) rank + 1 else -1, res.firstOrNull()?.word ?: "<none>", if (ok) "PASS" else "FAIL ($res)"))
        }

        // 1. Unrestricted OSA<=2 transpositions and multi-edit scrambles
        checkTop1("OSA-2/Trans", "oshuld", "should", requireAuto = true)
        checkTop1("OSA-1/Trans", "hpone", "phone", requireAuto = true)
        checkTop1("OSA-1/Trans", "legnth", "length", requireAuto = true)
        checkTop1("OSA-1/Trans", "toosl", "tools", requireAuto = true)
        checkTop1("OSA-1/Trans", "otehr", "other", requireAuto = true)
        checkTop1("OSA-1/Trans", "stlye", "style", requireAuto = true)

        // 2. Dropped/doubled length-changing and adjacent-key typos
        checkOffered("LenChange/In", "typs", "typos")
        checkTop1("LenChange/In", "abou", "about", requireAuto = true)
        checkOffered("LenChange/In", "walke", "walked")
        checkTop1("LenChange/Ctx", "walke", "walked", requireAuto = true, prev = "he")
        checkTop1("LenChange/Del", "ggreat", "great", requireAuto = true)
        checkTop1("LenChange/Del", "aftert", "after", requireAuto = true)
        checkTop1("LenChange/Del", "hightlight", "highlight", requireAuto = true)
        checkTop1("LenChange/Del", "fgood", "good", requireAuto = false)
        checkTop1("NeighborSub", "jeys", "keys", requireAuto = false)
        checkOffered("NeighborSub", "usef", "user")
        total++
        val usefCtx = queryTap("usef", prev = "a")
        val userIdx = usefCtx.indexOfFirst { it.word == "user" }
        val usedIdx = usefCtx.indexOfFirst { it.word == "used" }
        val firstNonCompletion = usefCtx.firstOrNull { it.kind != TapSuggestion.Kind.COMPLETION }
        val usefCtxOk = userIdx >= 0 && (usedIdx < 0 || usedIdx > userIdx) && firstNonCompletion?.word == "user"
        if (usefCtxOk) passed++ else failures.add("NeighborSub/Ctx 'usef' after 'a': expected 'user' before 'used' and #1 correction, got $usefCtx")
        rows.add(String.format("%-14s | %-18s -> %-14s | corr=%-13s rank=%-5d | %s",
            "NeighborSub/Ctx", "a + usef", "user>used", firstNonCompletion?.word ?: "<none>", if (userIdx >= 0) userIdx + 1 else -1, if (usefCtxOk) "PASS" else "FAIL ($usefCtx)"))

        // 3. Single-token missing-space splits
        checkTop1("SpaceSplit", "delto", "del to", requireAuto = true)
        checkTop1("SpaceSplit", "toend", "to end", requireAuto = true)
        checkTop1("SpaceSplit", "thequick", "the quick", requireAuto = true)
        checkTop1("SpaceSplit/1", "readyti", "ready to", requireAuto = true)
        checkTop1("SpaceSplit/1", "onteh", "on the", requireAuto = true)

        // 4. Real-word neighbors: never silently overwrite valid typed words; surface plausible neighbors
        checkTop1("CleanWord", "cat", "cat", requireAuto = false)
        checkTop1("CleanWord", "house", "house", requireAuto = false)
        checkTop1("CleanWord", "laptop", "laptop", requireAuto = false)
        checkTop1("CleanWord", "stop", "stop", requireAuto = false)

        checkTop1("RealNeighbor", "hone", "hone", requireAuto = false)
        checkOffered("RealNeighbor", "hone", "phone")
        checkTop1("RealNeighbor", "bud", "bud", requireAuto = false, prev = "the")
        checkOffered("RealNeighbor", "bud", "bus", prev = "the")

        // 5. Document-context completion
        val prefix = "I walked over to the bus stop and waited but in the end I never saw a "
        val ctxWords = TapWordSuggester.extractContextWords(prefix)
        total++
        val busComp = queryTap("b", prev = "a", ctx = ctxWords)
        val busOk = busComp.firstOrNull()?.word == "bus" && !busComp.first().autoCommit
        if (busOk) passed++ else failures.add("DocContext 'b': got $busComp")
        rows.add(String.format("%-14s | %-18s -> %-14s | top=%-14s auto=%-5s | %s",
            "DocContext", "...saw a b", "bus", busComp.firstOrNull()?.word ?: "<none>", busComp.firstOrNull()?.autoCommit ?: false, if (busOk) "PASS" else "FAIL"))

        // 6. Full-document + Hunspell checks via canonical McPheeEngine
        val engine = createEngine(InMemoryStorage())
        try {
            engine.initialize()

            suspend fun checkEngineIssue(
                bucket: String,
                text: String,
                badToken: String,
                expectedFix: String,
                requireBestFix: Boolean,
            ) {
                total++
                val analysis = engine.analyze(text, profile = "standard", caret = null, includeFixes = true)
                val issue = analysis.issues.firstOrNull { it.value == badToken }
                val actual = issue?.bestFix?.to ?: issue?.suggestions?.firstOrNull()?.to
                val ok = issue != null && actual == expectedFix && (!requireBestFix || issue.bestFix?.to == expectedFix)
                if (ok) passed++ else failures.add("$bucket '$badToken' in '$text': got issue=$issue")
                rows.add(String.format("%-14s | %-18s -> %-14s | got=%-14s ms=%-5d | %s",
                    bucket, badToken, expectedFix, actual ?: "<none>", engine.lastAnalyzeDurationMs, if (ok) "PASS" else "FAIL"))
            }

            checkEngineIssue("McPhee/Hunsp", "missing underilnes here", "underilnes", "underlines", requireBestFix = true)
            checkEngineIssue("McPhee/Sent", "I walke over to the bus stop", "walke", "walked", requireBestFix = true)
            checkEngineIssue("McPhee/Split", "a beauti ful day", "beauti ful", "beautiful", requireBestFix = true)
            checkEngineIssue("McPhee/Split", "then cuta ll of them", "cuta ll", "cut all", requireBestFix = false)
        } finally {
            engine.close()
        }

        val avgTapMs = (totalTapNs.toDouble() / tapQueries.coerceAtLeast(1)) / 1_000_000.0
        println("=== TypingEvalSuite Scorecard ($passed/$total passed, avgTap=${"%.3f".format(avgTapMs)}ms) ===")
        for (line in rows) {
            println(line)
        }
        assertTrue("Failures:\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    companion object {
        private lateinit var suggester: TapWordSuggester

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            val wordfreqRoot = Path.of("src/main/assets/mcphee/vendor/wordfreq")
            val en30k = Files.readString(wordfreqRoot.resolve("en-30k.txt"))
            val bigrams = Files.readString(wordfreqRoot.resolve("en-bigrams.txt"))
            suggester = TapWordSuggester.fromAssets(en30k, bigrams)
        }

        private fun fullReferenceOsaDistance(a: String, b: String): Int {
            val m = a.length
            val n = b.length
            val dp = Array(m + 1) { IntArray(n + 1) }
            for (i in 0..m) dp[i][0] = i
            for (j in 0..n) dp[0][j] = j
            for (i in 1..m) {
                for (j in 1..n) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    var best = minOf(
                        dp[i - 1][j] + 1,
                        dp[i][j - 1] + 1,
                        dp[i - 1][j - 1] + cost,
                    )
                    if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                        best = minOf(best, dp[i - 2][j - 2] + 1)
                    }
                    dp[i][j] = best
                }
            }
            return dp[m][n]
        }

        private fun createEngine(store: McPheeStorage): McPheeEngine {
            val assetRoot = Path.of("src/main/assets")
            val loader = object : McPheeAssetLoader {
                override fun readText(relativePath: String): String {
                    val clean = relativePath.removePrefix("/").removePrefix("mcphee/")
                    val target = if (relativePath == "mcphee_bridge.js") {
                        assetRoot.resolve("mcphee_bridge.js")
                    } else {
                        assetRoot.resolve("mcphee").resolve(clean)
                    }
                    return Files.newInputStream(target).use { input ->
                        McPheeAssetLoader.readStream(input, relativePath)
                    }
                }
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
}
