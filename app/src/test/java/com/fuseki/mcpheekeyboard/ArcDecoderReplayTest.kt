package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * The app's Space check ([TapWordSuggester.suggestForBoundary]) over real sentences on the merged
 * layouts the ergonomic optimizer compares (`scripts/optimize-ergonomic-layout.py`, which simulates a
 * stand-in decoder). Each word is typed as its keys' primary letters at the keys' centers, after the
 * true previous word, with no personal data. The app also passes the sentence before the word and a
 * grammar tie-break; the sentences here lack case and punctuation, so neither is given, and the
 * figures describe the check without them. Opt-in: set MCPHEE_ARC_SENTENCES to a file the script
 * writes with --write-later-sentences (private text; keep it outside git).
 */
class ArcDecoderReplayTest {

    @Test
    fun replayLaterSessionsOnMergedLayouts() {
        val path = System.getenv("MCPHEE_ARC_SENTENCES")?.takeIf { it.isNotBlank() }
        assumeTrue("MCPHEE_ARC_SENTENCES not set: replay skipped", path != null)
        val sentences = File(path!!).readLines().map { line -> line.split(' ').filter { it.isNotEmpty() } }
        val suggester = TapWordSuggester.fromAssets(
            en30kText = TestLexiconAssets.en30kText,
            bigramsText = TestLexiconAssets.bigramsText,
            lexiconFilter = TestLexiconAssets.lexiconFilter,
            rule = TestLexiconAssets.meantWordRule,
            commonNamesText = TestLexiconAssets.commonNamesText,
        )
        val boards = listOf(
            PrefsStore.QwertyDesign.COMPACT_16_ASTRA,
            PrefsStore.QwertyDesign.COMPACT_15_ARC,
            PrefsStore.QwertyDesign.COMPACT_16_ARC,
        )
        for (design in boards) {
            val geom = KeyboardLayout.computeKeyGeometry(design)
            suggester.updateLayoutGeometry(geom)
            val primary = CharArray(26) { ('a' + it) }
            for (row in KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = design)) {
                for (key in row) {
                    val typed = key.primaryLetter ?: continue
                    for (ch in key.representedLetters()) if (ch in 'a'..'z') primary[ch - 'a'] = typed
                }
            }
            var words = 0
            var skipped = 0
            var top1 = 0
            var top3 = 0
            var space = 0
            var offered = 0
            for (sentence in sentences) {
                var prev = ""
                for (word in sentence) {
                    if (word == "_") {
                        skipped++
                        prev = ""
                        continue
                    }
                    val raw = String(CharArray(word.length) { primary[word[it] - 'a'] })
                    val taps = word.map { ch -> SwipePoint(geom.keyX(ch - 'a'), geom.keyY(ch - 'a')) }
                    val res = suggester.suggestForBoundary(raw, textBefore = prev, presses = pressesAt(raw, taps))
                    val shown = res.map { it.word.lowercase(Locale.US) }
                    val committed = res.firstOrNull()?.takeIf { it.autoCommit }?.word?.lowercase(Locale.US) ?: raw
                    words++
                    if (shown.firstOrNull() == word) top1++
                    if (word in shown.take(3)) top3++
                    if (word in shown) offered++
                    if (committed == word) space++
                    prev = word
                }
            }
            fun pct(n: Int) = String.format(Locale.US, "%.2f%%", 100.0 * n / words)
            println(
                "ARC_REPLAY ${design.id}: $words words scored, $skipped outside the frequency list skipped within " +
                    "the exported sentences (the export reports those it left out whole); " +
                    "first suggestion ${pct(top1)}, top 3 ${pct(top3)}, among the up to 4 suggestions ${pct(offered)}, " +
                    "Space leaves the word ${pct(space)}",
            )
        }
    }
}
