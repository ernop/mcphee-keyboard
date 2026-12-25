package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.UnifiedToolAreaPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A notice stands whole beside the chips, however many of them there are and wherever they are scrolled to. */
class ToolAreaNoticeTest {
    private val view = ServiceSource.main.resolve("ui/UnifiedToolAreaView.kt").readText()

    private fun assertInOrder(text: String, vararg parts: String) {
        val places = parts.map { part -> text.indexOf(part).also { assertTrue("no $part", it >= 0) } }
        assertEquals(parts.zip(places).joinToString("\n"), places.sorted(), places)
    }

    private companion object {
        const val PADDING = 30
        const val SPACE = 5
    }

    /** Letters of 10 pixels and spaces of [SPACE]. */
    private fun widthOf(words: List<Int>) = words.sumOf { it * 10 } + SPACE * (words.size - 1)

    private fun noticeWidth(words: List<Int>, free: Int) =
        UnifiedToolAreaPlanner.noticeWidth(widthOf(words), words.max() * 10, PADDING, free)

    /** The lines a text of [words] takes in [width] pixels, each word on the first line it fits on. */
    private fun lines(words: List<Int>, width: Int): Int {
        var lines = 1
        var used = 0
        for (word in words.map { it * 10 }) {
            val end = if (used == 0) word else used + SPACE + word
            if (end <= width) {
                used = end
            } else {
                lines++
                used = word
            }
        }
        return lines
    }

    @Test
    fun aShortNoticeTakesOneLineAndNoMoreRoomThanItNeeds() {
        val words = listOf(3, 5)
        assertEquals(widthOf(words) + PADDING, noticeWidth(words, free = 700))
    }

    @Test
    fun aNoticeTakesAtMostTwoLinesUntilTheRoomIsUsedUp() {
        val random = java.util.Random(7)
        var narrower = 0
        repeat(20_000) {
            val words = List(1 + random.nextInt(14)) { 1 + random.nextInt(12) }
            val free = 200 + random.nextInt(900)
            val width = noticeWidth(words, free)
            assertTrue("$words in $free: $width", width <= free)
            if (width < free) {
                narrower++
                val used = lines(words, width - PADDING)
                assertTrue("$words in $free: $used lines in $width", used <= 2)
                if (width < free / 2) assertEquals("$words in $free", 1, used)
            }
        }
        assertTrue("$narrower", narrower > 10_000)
    }

    @Test
    fun aNoticeIsNoneOfTheChips() {
        assertInOrder(view, "lowerBand.addView(noticeText,", "lowerChipRow = LinearLayout(context)")
        assertInOrder(
            view.substringAfter("override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {\n                fun widthOf("),
            "UnifiedToolAreaPlanner.noticeWidth(", "super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)",
        )
        assertFalse(Regex("""label = transientNotice""").containsMatchIn(view))
        assertTrue("setVis(noticeText, if (showVoiceBanner || transientNotice == null) View.GONE else View.VISIBLE)" in view)
    }

    /** What the row shows right after the keyboard opens is laid out with the widths of this pass, not of the last. */
    @Test
    fun theToolTilesAreSizedBeforeTheyAreMeasured() {
        assertInOrder(
            view.substringAfter("upperToolScroll = object : HorizontalScrollView(context) {").substringBefore("}.apply {"),
            "override fun onMeasure(", "applyLetterSizedTileWidths(MeasureSpec.getSize(widthMeasureSpec))", "super.onMeasure(widthMeasureSpec, heightMeasureSpec)",
        )
        assertEquals("one place sizes them", 2, view.split("applyLetterSizedTileWidths(").size - 1)
    }

    /** Each is as wide as its word at least, however few of them share the row, and they stand where the room of this pass has them seen. */
    @Test
    fun noChipOfTheSuggestionRowIsCut() {
        assertInOrder(
            view.substringAfter("lowerChipScroll = object : HorizontalScrollView(context) {").substringBefore("}.apply {"),
            "override fun onMeasure(", "if (width != lowerChipsWidth) placeLowerChips(width)", "super.onMeasure(widthMeasureSpec, heightMeasureSpec)",
        )
        assertTrue("lowerChipRow.addView(tv, LayoutParams(LayoutParams.WRAP_CONTENT, tileHeightPx))" in view)
        val placing = view.substringAfter("private fun placeLowerChips(width: Int) {").substringBefore("\n    }\n")
        assertInOrder(placing, "UnifiedToolAreaPlanner.wordPadding(", "UnifiedToolAreaPlanner.chipsBefore(", "drawChip(slot, chip, padOf(chip))", "lp.weight = weight")
        assertFalse("only the room left is shared out", "lp.width" in placing)
    }

    /** A draft from Writer that no field has taken yet can be reached at any time, also while a word is at the caret. */
    @Test
    fun aWaitingDraftKeepsItsChipBesideTheWordsChips() {
        val chip = view.substringAfter("fun bindWriterDraftChip() {").substringBefore("\n        }\n")
        assertTrue(chip, "if (pendingWriterDraftWords == null) return" in chip)
        val calls = Regex("""\n( *)bindWriterDraftChip\(\)\n""").findAll(view).map { it.groupValues[1].length }.toList()
        assertEquals("once in a field without suggestions, once in any other", listOf(12, 12), calls)
        assertEquals("nothing else shows it", 1, view.split("\"Apply Writer (").size - 1)
    }

    /** The row opens at its other end, so a full one does not show the chip by itself. */
    @Test
    fun aDraftThatDidNotArriveIsTold() {
        val body = ServiceSource.function("maybeApplyPendingWriterReturn")
        assertInOrder(body, "Rewrite.APPLIED -> Unit", "else -> {", "reportNotice(WRITER_DRAFT_KEPT)", "delay(WRITER_RETURN_SETTLE_MS)")
        assertInOrder(body.substringAfter("delay(WRITER_RETURN_SETTLE_MS)"), "confirmWriterReturn(pending)", "} else {", "reportNotice(WRITER_DRAFT_KEPT)")
        assertFalse("no other end", "Rewrite.DECLINED ->" in body)
        assertTrue("else WRITER_DRAFT_KEPT" in ServiceSource.function("onApplyPendingWriterDraft"))
    }
}
