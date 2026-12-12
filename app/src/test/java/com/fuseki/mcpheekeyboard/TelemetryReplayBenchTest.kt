package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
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

        if (Files.isRegularFile(tapsFile)) {
            evaluateChronologicalTaps(tapsFile)
        }
        if (Files.isRegularFile(episodesFile)) {
            evaluateErasedEpisodes(episodesFile)
        }
    }

    private fun evaluateChronologicalTaps(tapsFile: Path) {
        val rows = Files.readAllLines(tapsFile).mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 3 || parts[0].length != 1) return@mapNotNull null
            val ch = parts[0][0].lowercaseChar()
            val cx = parts[1].toFloatOrNull() ?: return@mapNotNull null
            val cy = parts[2].toFloatOrNull() ?: return@mapNotNull null
            if (ch !in 'a'..'z' || cy > TouchCalibration.SPACEBAR_OUTLIER_Y) return@mapNotNull null
            Triple(ch, cx, cy)
        }
        if (rows.size < 100) return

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
    }

    private fun evaluateErasedEpisodes(episodesFile: Path) {
        val wordfreqRoot = Path.of("src/main/assets/mcphee/vendor/wordfreq")
        val suggester = TapWordSuggester.fromAssets(
            Files.readString(wordfreqRoot.resolve("en-30k.txt")),
            Files.readString(wordfreqRoot.resolve("en-bigrams.txt")),
        )

        var total = 0
        var trueTypoTotal = 0
        var top1 = 0
        var top4 = 0
        var autoHit = 0
        val misses = ArrayList<String>()

        for (line in Files.readAllLines(episodesFile)) {
            val parts = line.split('\t')
            if (parts.size < 3) continue
            val erased = parts[0].trim()
            val target = parts[1].trim()
            val prev = parts[2].trim().ifEmpty { null }
            val ptsRaw = parts.getOrNull(3).orEmpty().trim()
            if (erased.length < 2 || target.length < 2 || erased.equals(target, ignoreCase = true)) continue

            val tapPoints: List<SwipePoint?>? = if (ptsRaw.isNotEmpty()) {
                val parsed = ptsRaw.split(';').mapNotNull { pair ->
                    val xy = pair.split(',')
                    if (xy.size == 2) {
                        val x = xy[0].toFloatOrNull()
                        val y = xy[1].toFloatOrNull()
                        if (x != null && y != null) SwipePoint(x, y) else null
                    } else null
                }
                if (parsed.size == erased.length) parsed else null
            } else {
                null
            }

            total++
            val tLow = target.lowercase()
            val eLow = erased.lowercase()
            // Filter out sentence rephrasings ("nis -> aggro", "euubtle -> wmall"): keep episodes where
            // target is a valid dictionary word and erased shares >= 50% char overlap or prefix with target.
            val targetKnown = suggester.isKnownWord(tLow)
            val sharedChars = eLow.count { it in tLow }
            val isTrueTypoRetype = targetKnown && !suggester.isKnownWord(eLow) &&
                (sharedChars * 2 >= minOf(eLow.length, tLow.length))
            if (!isTrueTypoRetype) continue
            trueTypoTotal++

            val res = suggester.suggest(erased, previousWord = prev, tapPoints = tapPoints, maxResults = 4)
            val words = res.map { it.word.lowercase() }
            if (words.firstOrNull() == tLow) top1++
            if (tLow in words) {
                top4++
            } else if (misses.size < 8) {
                misses.add("$erased -> $target (got ${words.take(3)})")
            }
            if (res.firstOrNull()?.autoCommit == true && res.first().word.equals(target, ignoreCase = true)) {
                autoHit++
            }
        }
        if (trueTypoTotal == 0) return
        println(
            "=== Offline Replay A/B: Real True-Typo Erased Episodes (trueTypos=$trueTypoTotal / raw=$total) ===\n" +
                "  Top-1 recovery      : $top1 / $trueTypoTotal (${"%.1f".format(100.0 * top1 / trueTypoTotal)}%)\n" +
                "  Top-4 recovery      : $top4 / $trueTypoTotal (${"%.1f".format(100.0 * top4 / trueTypoTotal)}%)\n" +
                "  Auto-commit exact   : $autoHit / $trueTypoTotal (${"%.1f".format(100.0 * autoHit / trueTypoTotal)}%)\n" +
                "  Sample remaining misses (${misses.size}): ${misses.joinToString(" | ")}",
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
