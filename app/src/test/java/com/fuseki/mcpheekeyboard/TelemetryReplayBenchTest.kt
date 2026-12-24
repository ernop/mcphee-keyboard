package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.LexiconFilter
import com.fuseki.mcpheekeyboard.swipe.SwipeDecoder
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyHitBox
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Offline A/B replay harness over real exported telemetry (when `-Dmcphee.replay.dir=...` is passed
 * by `eval/run_replay_ab.sh`), plus a deterministic synthetic sanity check when run standalone.
 *
 * Evaluates TWO live models on chronological held-out data:
 * 1. Uniform QWERTY hitboxes vs 2D Voronoi Adaptive Hitboxes (`TouchCalibration.buildVoronoiLayout`)
 *    trained on the first 70% of taps and tested on the held-out last 30%.
 * 2. Real erased-word -> retyped-word recovery rates (Top-1, Top-4, Auto-Commit) of
 *    `TapWordSuggester` on mined backspace episodes.
 */
class TelemetryReplayBenchTest {

    @Test
    fun runsChronologicalVoronoiAndTypoRecoveryReplay() {
        val replayDirProp = System.getProperty("mcphee.replay.dir")?.takeIf { it.isNotBlank() }
            ?: System.getenv("MCPHEE_REPLAY_DIR")?.takeIf { it.isNotBlank() }
        if (replayDirProp == null) {
            runSyntheticSanity()
            return
        }

        val dir = Path.of(replayDirProp)
        val tapsFile = dir.resolve("taps.tsv")
        val episodesFile = dir.resolve("episodes.tsv")
        val sessionsFile = dir.resolve("sessions.tsv")
        val correctionsFile = dir.resolve("corrections.tsv")
        val swipesFile = dir.resolve("swipes.tsv")

        val trainedProfile = if (Files.isRegularFile(tapsFile)) {
            evaluateChronologicalTaps(tapsFile)
        } else {
            TouchCalibration.EMPTY
        }
        if (Files.isRegularFile(episodesFile)) {
            evaluateErasedEpisodes(episodesFile, sessionsFile, correctionsFile, trainedProfile)
        }
        if (Files.isRegularFile(swipesFile)) {
            evaluateRealSwipes(swipesFile, sessionsFile, correctionsFile)
        }
    }

    private fun evaluateChronologicalTaps(tapsFile: Path): TouchCalibration.Profile {
        val rows = Files.readAllLines(tapsFile).mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 3 || parts[0].length != 1) return@mapNotNull null
            val ch = parts[0][0].lowercaseChar()
            val cx = parts[1].toFloatOrNull() ?: return@mapNotNull null
            val cy = parts[2].toFloatOrNull() ?: return@mapNotNull null
            if (ch !in 'a'..'z' || cy > TouchCalibration.SPACEBAR_OUTLIER_Y) return@mapNotNull null
            Triple(ch, cx, cy)
        }
        if (rows.size < 100) return TouchCalibration.EMPTY

        val splitIdx = (rows.size * 0.70).toInt()
        val train = rows.subList(0, splitIdx)
        val test = rows.subList(splitIdx, rows.size)

        val profile = TouchCalibration.buildFromSamples(train)
        assertTrue("Expected ready calibration profile from ${train.size} train taps", profile.isReady)

        // Build Pixel 9 Pro XL geometry (1008px wide, 52dp @ 360dpi = 117px tall, 3dp = 6.75px margin)
        val qwerty = KeyboardLayout.QWERTY.getRows(includeNumberRow = false)
        val totalW = 1008f
        val keyH = 117f
        val margin = 6.75f
        var y = margin
        val baseBoxes = ArrayList<List<TouchCalibration.Box>>()
        val uniformHitBoxes = ArrayList<List<KeyHitBox>>()
        for (row in qwerty) {
            val totalWeight = row.sumOf { it.width.toDouble() }.toFloat()
            val nonSpacers = row.count { !it.isSpacer }
            val availW = totalW - margin * (nonSpacers + 1)
            var x = margin
            val bRow = ArrayList<TouchCalibration.Box>()
            val hRow = ArrayList<KeyHitBox>()
            for (def in row) {
                val w = (def.width / totalWeight) * availW
                bRow.add(TouchCalibration.Box(x, y, x + w, y + keyH))
                hRow.add(KeyHitBox(x, y, x + w, y + keyH, def.isSpacer))
                x += if (def.isSpacer) w else w + margin
            }
            baseBoxes.add(bRow)
            uniformHitBoxes.add(hRow)
            y += keyH + margin
        }
        val viewH = y
        val voronoi = TouchCalibration.buildVoronoiLayout(qwerty, baseBoxes, profile, margin)!!

        val qBox = baseBoxes[0][0]
        val pBox = baseBoxes[0][9]
        val zBox = baseBoxes[2][1]
        val unitW = (pBox.centerX - qBox.centerX) / 9f
        val unitH = (zBox.centerY - qBox.centerY) / 2f

        fun toScreen(cx: Float, cy: Float): Pair<Float, Float> {
            val px = qBox.centerX + (cx - SwipeGeometry.Q_CANONICAL_X) * unitW
            val py = qBox.centerY + (cy - SwipeGeometry.Q_CANONICAL_Y) * unitH / SwipeGeometry.ROW_ASPECT
            return px to py
        }

        // Evaluate margin-to-intended-center & misclassification rates on held-out 30% taps.
        var uniformExact = 0
        var voronoiExact = 0
        var uniformSumDist = 0.0
        var voronoiSumDist = 0.0
        for ((ch, cx, cy) in test) {
            val (px, py) = toScreen(cx, cy)
            val (ur, uc) = KeyboardHitTester.findNearestKey(uniformHitBoxes, px, py, viewH, margin)
            val uCh = qwerty.getOrNull(ur)?.getOrNull(uc)?.label?.firstOrNull()?.lowercaseChar()
            if (uCh == ch) uniformExact++

            val vHit = TouchCalibration.findVoronoiKey(voronoi, px, py, margin, exactPolygonFirst = true)
            val vCh = vHit?.let { (r, c) -> qwerty.getOrNull(r)?.getOrNull(c)?.label?.firstOrNull()?.lowercaseChar() }
            if (vCh == ch) voronoiExact++

            val cell = voronoi.cells.firstOrNull { it.ch == ch }
            val bBox = cell?.let { baseBoxes[it.rowIndex][it.colIndex] }
            if (cell != null && bBox != null) {
                uniformSumDist += kotlin.math.hypot((px - bBox.centerX).toDouble(), (py - bBox.centerY).toDouble()) / unitW
                voronoiSumDist += kotlin.math.hypot((px - cell.siteX).toDouble(), (py - cell.siteY).toDouble()) / unitW
            }
        }
        val n = test.size.toDouble()
        println(
            "=== Offline Replay A/B: Chronological Taps (train=${train.size}, heldOut=${test.size}) ===\n" +
                "  Uniform QWERTY : hitMatch=${"%.2f".format(100.0 * uniformExact / n)}%  avgDistToCenter=${"%.3f".format(uniformSumDist / n)}u\n" +
                "  2D Voronoi     : hitMatch=${"%.2f".format(100.0 * voronoiExact / n)}%  avgDistToSite=${"%.3f".format(voronoiSumDist / n)}u",
        )
        return profile
    }

    private fun evaluateErasedEpisodes(
        episodesFile: Path,
        sessionsFile: Path,
        correctionsFile: Path,
        trainedTouchProfile: TouchCalibration.Profile,
    ) {
        val wordfreqRoot = Path.of("src/main/assets/mcphee/vendor/wordfreq")
        val rawWords = Files.readString(wordfreqRoot.resolve("en-30k.txt"))
        val rawBigrams = Files.readString(wordfreqRoot.resolve("en-bigrams.txt"))
        val baselineSuggester = TapWordSuggester.fromAssets(rawWords, rawBigrams, LexiconFilter.UNFILTERED, TestLexiconAssets.meantWordRule)
        val personalSuggester = TapWordSuggester.fromAssets(rawWords, rawBigrams, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule)
        personalSuggester.updateTouchCalibration(trainedTouchProfile)

        // Load chronological sessions and correction events so PersonalTypingModel trains strictly BEFORE each episode.
        val sessions = if (Files.isRegularFile(sessionsFile)) {
            Files.readAllLines(sessionsFile).mapNotNull { line ->
                val p = line.split('\t', limit = 3)
                val sid = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
                val pkg = p.getOrNull(1).orEmpty().ifEmpty { null }
                val txt = TextEditPlanner.effectiveFieldText(p.getOrNull(2), pkg)
                if (txt.isEmpty()) null else sid to txt
            }
        } else {
            emptyList()
        }
        val corrections = if (Files.isRegularFile(correctionsFile)) {
            Files.readAllLines(correctionsFile).mapNotNull { line ->
                val p = line.split('\t', limit = 7)
                val sid = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
                val kind = p.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                sid to PersonalTypingModel.CorrectionSample(
                    kind = kind,
                    beforeWord = p.getOrNull(2),
                    afterWord = p.getOrNull(3),
                    operationId = p.getOrNull(4)?.takeIf { it.isNotEmpty() },
                    targetOperationId = p.getOrNull(5)?.takeIf { it.isNotEmpty() },
                    outcome = p.getOrNull(6)?.takeIf { it.isNotEmpty() } ?: "applied",
                )
            }
        } else {
            emptyList()
        }

        val personalBuilder = PersonalTypingModel.Builder(isVerifiedWord = { w -> personalSuggester.isKnownWord(w) })
        var sessCursor = 0
        var corrCursor = 0

        var total = 0
        var trueTypoTotal = 0
        var baseTop1 = 0
        var baseTop4 = 0
        var baseAuto = 0
        var persTop1 = 0
        var persTop4 = 0
        var persAuto = 0
        val misses = ArrayList<String>()

        for (line in Files.readAllLines(episodesFile)) {
            val parts = line.split('\t')
            if (parts.size < 4) continue
            val sid = parts[0].toLongOrNull() ?: 0L
            val erased = parts[1].trim()
            val target = parts[2].trim()
            val prev = parts[3].trim()
            val ptsRaw = parts.getOrNull(4).orEmpty().trim()
            val ctxRaw = parts.getOrNull(5).orEmpty().trim()
            if (erased.length < 2 || target.length < 2 || erased.equals(target, ignoreCase = true)) continue

            // Strictly causal training: feed only sessions & corrections from EARLIER sessions (< sid).
            var modelUpdated = false
            while (sessCursor < sessions.size && sessions[sessCursor].first < sid) {
                personalBuilder.addSessionText(sessions[sessCursor].second, sessionId = sessions[sessCursor].first)
                sessCursor++
                modelUpdated = true
            }
            while (corrCursor < corrections.size && corrections[corrCursor].first < sid) {
                personalBuilder.addCorrection(corrections[corrCursor].second)
                corrCursor++
                modelUpdated = true
            }
            if (modelUpdated) {
                personalSuggester.updatePersonalModel(personalBuilder.build())
            }

            val presses = if (ptsRaw.isNotEmpty()) {
                val parsed = ptsRaw.split(';').mapNotNull { pair ->
                    val xy = pair.split(',')
                    if (xy.size == 2) {
                        val x = xy[0].toFloatOrNull()
                        val y = xy[1].toFloatOrNull()
                        if (x != null && y != null) SwipePoint(x, y) else null
                    } else null
                }
                if (parsed.size == erased.length) pressesAt(erased, parsed) else emptyList()
            } else {
                emptyList()
            }
            val ctxWords = if (ctxRaw.isEmpty()) emptySet() else ctxRaw.split(',').filterTo(HashSet()) { it.isNotEmpty() }

            total++
            val tLow = target.lowercase()
            val eLow = erased.lowercase()
            val targetKnown = baselineSuggester.isKnownWord(tLow)
            val sharedChars = eLow.count { it in tLow }
            val isTrueTypoRetype = targetKnown && !baselineSuggester.isKnownWord(eLow) &&
                (sharedChars * 2 >= minOf(eLow.length, tLow.length))
            if (!isTrueTypoRetype) continue
            trueTypoTotal++

            val baseRes = baselineSuggester.suggest(erased, textBefore = prev, presses = presses, maxResults = 4)
            val baseWords = baseRes.map { it.word.lowercase() }
            if (baseWords.firstOrNull() == tLow) baseTop1++
            if (tLow in baseWords) baseTop4++
            if (baseRes.firstOrNull()?.autoCommit == true && baseRes.first().word.equals(target, ignoreCase = true)) {
                baseAuto++
            }

            val persRes = personalSuggester.suggest(
                rawWord = erased,
                textBefore = prev,
                presses = presses,
                recentContextWords = ctxWords,
                maxResults = 4,
            )
            val persWords = persRes.map { it.word.lowercase() }
            if (persWords.firstOrNull() == tLow) persTop1++
            if (tLow in persWords) {
                persTop4++
            } else if (misses.size < 8) {
                misses.add("$erased -> $target (got ${persWords.take(3)})")
            }
            if (persRes.firstOrNull()?.autoCommit == true && persRes.first().word.equals(target, ignoreCase = true)) {
                persAuto++
            }
            // Feed this episode's retype into the causal model only AFTER evaluating it.
            personalBuilder.addCorrection(PersonalTypingModel.CorrectionSample("erased_retype", erased, target))
        }
        if (trueTypoTotal == 0) return
        println(
            "=== Offline Replay A/B: Real True-Typo Erased Episodes (trueTypos=$trueTypoTotal / raw=$total) ===\n" +
                "  Baseline Generic    : Top-1=$baseTop1/$trueTypoTotal (${"%.1f".format(100.0 * baseTop1 / trueTypoTotal)}%)  " +
                "Top-4=$baseTop4/$trueTypoTotal (${"%.1f".format(100.0 * baseTop4 / trueTypoTotal)}%)  " +
                "Auto=$baseAuto/$trueTypoTotal (${"%.1f".format(100.0 * baseAuto / trueTypoTotal)}%)\n" +
                "  Personalized+Ctx    : Top-1=$persTop1/$trueTypoTotal (${"%.1f".format(100.0 * persTop1 / trueTypoTotal)}%)  " +
                "Top-4=$persTop4/$trueTypoTotal (${"%.1f".format(100.0 * persTop4 / trueTypoTotal)}%)  " +
                "Auto=$persAuto/$trueTypoTotal (${"%.1f".format(100.0 * persAuto / trueTypoTotal)}%)\n" +
                "  Sample remaining misses (${misses.size}): ${misses.joinToString(" | ")}",
        )
    }

    private fun evaluateRealSwipes(
        swipesFile: Path,
        sessionsFile: Path,
        correctionsFile: Path,
    ) {
        val wordfreqRoot = Path.of("src/main/assets/mcphee/vendor/wordfreq")
        val rawWords = Files.readString(wordfreqRoot.resolve("en-30k.txt"))
        val rawBigrams = Files.readString(wordfreqRoot.resolve("en-bigrams.txt"))
        val knownSuggester = TapWordSuggester.fromAssets(rawWords, rawBigrams, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule)
        val baselineDecoder = SwipeDecoder.fromAssets(rawWords, rawBigrams, LexiconFilter.UNFILTERED).apply {
            updateScoringConfig(SwipeDecoder.ScoringConfig.V34_BASELINE)
        }
        val personalDecoder = SwipeDecoder.fromAssets(rawWords, rawBigrams, TestLexiconAssets.lexiconFilter)

        val sessions = if (Files.isRegularFile(sessionsFile)) {
            Files.readAllLines(sessionsFile).mapNotNull { line ->
                val p = line.split('\t', limit = 3)
                val sid = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
                val pkg = p.getOrNull(1).orEmpty().ifEmpty { null }
                val txt = TextEditPlanner.effectiveFieldText(p.getOrNull(2), pkg)
                if (txt.isEmpty()) null else sid to txt
            }
        } else {
            emptyList()
        }
        val corrections = if (Files.isRegularFile(correctionsFile)) {
            Files.readAllLines(correctionsFile).mapNotNull { line ->
                val p = line.split('\t', limit = 7)
                val sid = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
                val kind = p.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                sid to PersonalTypingModel.CorrectionSample(
                    kind = kind,
                    beforeWord = p.getOrNull(2),
                    afterWord = p.getOrNull(3),
                    operationId = p.getOrNull(4)?.takeIf { it.isNotEmpty() },
                    targetOperationId = p.getOrNull(5)?.takeIf { it.isNotEmpty() },
                    outcome = p.getOrNull(6)?.takeIf { it.isNotEmpty() } ?: "applied",
                )
            }
        } else {
            emptyList()
        }

        val personalBuilder = PersonalTypingModel.Builder(isVerifiedWord = { w -> knownSuggester.isKnownWord(w) })
        var sessCursor = 0
        var corrCursor = 0

        var accTotal = 0
        var accBaseTop1 = 0
        var accBaseTop4 = 0
        var accPersTop1 = 0
        var accPersTop4 = 0
        var failTotal = 0
        var failBaseTop1 = 0
        var failBaseTop4 = 0
        var failPersTop1 = 0
        var failPersTop4 = 0
        val recoveredSamples = ArrayList<String>()
        val regressedSamples = ArrayList<String>()

        for (line in Files.readAllLines(swipesFile)) {
            val parts = line.split('\t')
            if (parts.size < 7) continue
            val sid = parts[0].toLongOrNull() ?: 0L
            val kind = parts[1].trim()
            val committed = parts[2].trim()
            val target = parts[3].trim()
            val prev = parts[4].trim().ifEmpty { null }
            val ctxRaw = parts[5].trim()
            val ptsRaw = parts[6].trim()
            val tLow = target.lowercase()
            if (target.length < 2 || !knownSuggester.isKnownWord(tLow)) continue

            var modelUpdated = false
            while (sessCursor < sessions.size && sessions[sessCursor].first < sid) {
                personalBuilder.addSessionText(sessions[sessCursor].second, sessionId = sessions[sessCursor].first)
                sessCursor++
                modelUpdated = true
            }
            while (corrCursor < corrections.size && corrections[corrCursor].first < sid) {
                personalBuilder.addCorrection(corrections[corrCursor].second)
                corrCursor++
                modelUpdated = true
            }
            if (modelUpdated) {
                personalDecoder.updatePersonalModel(personalBuilder.build())
            }

            val pts = ptsRaw.split(';').mapNotNull { pair ->
                val xy = pair.split(',')
                if (xy.size == 2) {
                    val x = xy[0].toFloatOrNull()
                    val y = xy[1].toFloatOrNull()
                    if (x != null && y != null) SwipePoint(x, y) else null
                } else null
            }
            if (pts.size < 2) continue
            val ctxWords = if (ctxRaw.isEmpty()) emptySet() else ctxRaw.split(',').filterTo(HashSet()) { it.isNotEmpty() }

            val baseRes = baselineDecoder.decode(pts, previousWord = prev, maxResults = 4).map { it.word.lowercase() }
            val persRes = personalDecoder.decode(
                points = pts,
                previousWord = prev,
                maxResults = 4,
                recentContextWords = ctxWords,
            ).map { it.word.lowercase() }

            if (kind == "accepted") {
                accTotal++
                if (baseRes.firstOrNull() == tLow) accBaseTop1++
                if (tLow in baseRes) accBaseTop4++
                if (persRes.firstOrNull() == tLow) {
                    accPersTop1++
                } else if (regressedSamples.size < 8) {
                    regressedSamples.add("${prev ?: "_"} '$target' -> ${persRes.take(3)}")
                }
                if (tLow in persRes) accPersTop4++
            } else {
                failTotal++
                if (baseRes.firstOrNull() == tLow) failBaseTop1++
                if (tLow in baseRes) failBaseTop4++
                if (persRes.firstOrNull() == tLow) {
                    failPersTop1++
                    if (recoveredSamples.size < 12) {
                        recoveredSamples.add("$committed -> $target")
                    }
                }
                if (tLow in persRes) failPersTop4++
            }
        }
        if (accTotal == 0 && failTotal == 0) return
        val accDen = accTotal.coerceAtLeast(1)
        val failDen = failTotal.coerceAtLeast(1)
        println(
            "=== Offline Replay A/B: Real Swipe Trajectories (verifiedAccepted=$accTotal, reverted/alt=$failTotal) ===\n" +
                "  Accepted Survival   : V34 Baseline Top-1=$accBaseTop1/$accTotal (${"%.1f".format(100.0 * accBaseTop1 / accDen)}%) Top-4=$accBaseTop4/$accTotal | " +
                "V35 Personal+Ctx Top-1=$accPersTop1/$accTotal (${"%.1f".format(100.0 * accPersTop1 / accDen)}%) Top-4=$accPersTop4/$accTotal\n" +
                "  Reverted Recovery   : V34 Baseline Top-1=$failBaseTop1/$failTotal (${"%.1f".format(100.0 * failBaseTop1 / failDen)}%) Top-4=$failBaseTop4/$failTotal | " +
                "V35 Personal+Ctx Top-1=$failPersTop1/$failTotal (${"%.1f".format(100.0 * failPersTop1 / failDen)}%) Top-4=$failPersTop4/$failTotal\n" +
                "  Recovered reverted (${recoveredSamples.size}): ${recoveredSamples.joinToString(" | ")}\n" +
                "  Regressed accepted (${regressedSamples.size}): ${regressedSamples.joinToString(" | ")}",
        )
    }

    private fun runSyntheticSanity() {
        val samples = mutableListOf<Triple<Char, Float, Float>>()
        for (ch in 'a'..'z') {
            val idx = ch - 'a'
            val kx = SwipeGeometry.keyX(idx)
            val ky = SwipeGeometry.keyY(idx)
            repeat(20) { samples.add(Triple(ch, kx - 0.12f, ky - 0.15f)) }
        }
        val profile = TouchCalibration.buildFromSamples(samples)
        assertTrue(profile.isReady)
    }
}
