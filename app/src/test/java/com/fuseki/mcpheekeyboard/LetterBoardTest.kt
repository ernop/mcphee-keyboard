package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.KeyCell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** The borders on the painted keyboard: what is hit, and what is drawn. */
class LetterBoardTest {
    private val painted = List(26) { Aim.PAINTED }

    /** Aim points far off, each its own way: on a usual board up to three tenths of a key across and of a row down. */
    private fun farOff(seed: Int): List<Aim> = Random(seed).run {
        List(26) { Aim.PAINTED.copy(shiftX = nextDouble(-0.03, 0.03), shiftY = nextDouble(-0.3, 0.3)) }
    }

    private fun forEachBoard(check: (PaintedBoard, String, List<Aim>) -> Unit) {
        for (board in PaintedBoard.everyOne()) {
            // The letters of one key have one aim point.
            fun ofKeys(aims: List<Aim>) = List(26) { aims[board.geometry.keyIndexOf('a' + it)] }
            check(board, "${board.name}, painted", painted)
            for (seed in 1..4) check(board, "${board.name}, aim points $seed", ofKeys(farOff(seed)))
        }
    }

    @Test
    fun letterRowsAreAllEquallyFarApart() {
        for (board in PaintedBoard.everyOne()) {
            val middles = board.rows.indices.filter { r -> board.rows[r].any { it.isLetterKey } }
                .map { r -> (board.boxes[r].first().top + board.boxes[r].first().bottom) / 2 }
            for ((above, below) in middles.zipWithNext()) assertEquals(board.name, board.unitH, below - above, 0.01f)
        }
    }

    @Test
    fun paintedKeysDoNotOverlap() {
        for (board in PaintedBoard.everyOne()) {
            val keys = board.rows.flatMapIndexed { r, row -> row.indices.filterNot { row[it].isSpacer }.map { r to it } }
            for (one in keys) for (other in keys) {
                if (one == other) continue
                val (a, b) = listOf(one, other).map { (r, c) -> board.boxes[r][c] }
                val apart = a.right < b.left || b.right < a.left || a.bottom < b.top || b.bottom < a.top
                assertTrue("${board.name}: ${board.key(one).label} and ${board.key(other).label}", apart)
            }
        }
    }

    @Test
    fun aPressInThePaintedMiddleOfAKeyTypesThatKey() = forEachBoard { board, case, aims ->
        val letters = board.letters(aims)
        assertTrue(case, letters.borders.middlesHold)
        for ((r, row) in board.rows.withIndex()) for ((c, key) in row.withIndex()) {
            if (key.isSpacer) continue
            val box = board.boxes[r][c]
            val x = (box.left + box.right) / 2
            val y = (box.top + box.bottom) / 2
            assertEquals("$case ${key.label}", r to c, letters.keyAt(board.painted(x, y), x, y))
        }
    }

    @Test
    fun whatIsDrawnIsWhatIsHit() = forEachBoard { board, case, aims ->
        val letters = board.letters(aims)
        val cells = letters.cells()
        assertEquals(case, board.rows.flatten().count { it.isLetterKey }, cells.size)
        for ((place, cell) in cells) {
            val key = board.key(place).label
            val box = board.boxes[place.first][place.second]
            assertTrue("$case $key has its painted middle", cell.contains((box.left + box.right) / 2, (box.top + box.bottom) / 2))
            assertTrue("$case $key has its own middle", cell.contains(cell.middle.x, cell.middle.y))
            var y = cell.top
            while (y <= cell.bottom) {
                var x = cell.left
                while (x <= cell.right) {
                    if (cell.contains(x, y)) assertEquals("$case ($x, $y) in $key", place, letters.keyAt(board.painted(x, y), x, y))
                    x += 6f
                }
                y += 6f
            }
        }
    }

    /** Of the place where a key is painted, all is drawn that types it, up to the gap to the next key. */
    @Test
    fun whatIsHitWithinAPaintedKeyIsDrawn() = forEachBoard { board, case, aims ->
        val letters = board.letters(aims)
        fun types(place: Pair<Int, Int>, x: Float, y: Float) = letters.keyAt(board.painted(x, y), x, y) == place
        for ((place, cell) in letters.cells()) {
            val box = board.boxes[place.first][place.second]
            var y = box.top
            while (y <= box.bottom) {
                var x = box.left
                while (x <= box.right) {
                    val around = listOf(-1, 0, 1).flatMap { i -> listOf(-1, 0, 1).map { x + i * PaintedBoard.GAP_X to y + it * PaintedBoard.GAP_Y } }
                    if (around.all { (px, py) -> types(place, px, py) }) {
                        assertTrue("$case ($x, $y) in ${board.key(place).label}", cell.contains(x, y))
                    }
                    x += 6f
                }
                y += 6f
            }
        }
    }

    @Test
    fun otherKeysKeepTheirPlaces() = forEachBoard { board, case, aims ->
        val letters = board.letters(aims)
        val cells = letters.cells().values
        for ((r, row) in board.rows.withIndex()) for ((c, key) in row.withIndex()) {
            if (key.isLetterKey || key.isSpacer) continue
            val box = board.boxes[r][c]
            for (x in listOf(box.left - 1f, box.left + 1f, (box.left + box.right) / 2, box.right - 1f, box.right + 1f)) {
                for (y in listOf(box.top - 1f, box.top + 1f, (box.top + box.bottom) / 2, box.bottom - 1f, box.bottom + 1f)) {
                    assertEquals("$case ${key.label}", r to c, letters.keyAt(board.painted(x, y), x, y))
                    for (cell in cells) assertFalse("$case ${key.label} is drawn over", cell.contains(x, y))
                }
            }
        }
    }

    @Test
    fun aKeyIsDrawnWhereTheUserAimsForIt() {
        val board = PaintedBoard.of(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
        val still = board.letters(painted).cells()
        val moved = board.letters(List(26) { Aim.PAINTED.copy(shiftX = 0.02, shiftY = -0.15) }).cells()
        val (g, _) = board.rows.indices.firstNotNullOf { r -> board.rows[r].indexOfFirst { it.label == "g" }.takeIf { it >= 0 }?.let { (r to it) to r } }
        val before = still.getValue(g)
        val after = moved.getValue(g)
        assertEquals(0.02f * PaintedBoard.WIDTH, after.middle.x - before.middle.x, 0.5f)
        assertEquals(-0.15f * board.unitH, after.middle.y - before.middle.y, 0.5f)
        assertEquals(0.02f * PaintedBoard.WIDTH, after.aim.x - before.aim.x, 0.01f)
        assertEquals(-0.15f * board.unitH, after.aim.y - before.aim.y, 0.01f)
        // One painted gap between two keys, at the border.
        val h = moved.getValue(g.first to g.second + 1)
        assertEquals(PaintedBoard.GAP_X, h.left - after.right, 3f)
    }

    /** `a` and `l` do not spread over the free half key beside them, nor any key over the free middle of a split board. */
    @Test
    fun freeSpaceStaysFree() {
        for (board in PaintedBoard.everyOne()) {
            val cells = board.letters(painted).cells()
            for ((place, cell) in cells) {
                val row = board.rows[place.first]
                val boxes = board.boxes[place.first]
                val letters = row.indices.filter { row[it].isLetterKey }.map { boxes[it] }
                val slack = board.unitW * 0.081f
                assertTrue(board.name, cell.left >= letters.first().left - slack && cell.right <= letters.last().right + slack)
                for (c in 1 until row.lastIndex) if (row[c].isSpacer) {
                    assertFalse(board.name, cell.contains((boxes[c].left + boxes[c].right) / 2, (boxes[c].top + boxes[c].bottom) / 2))
                }
            }
        }
    }

    @Test
    fun theHintStaysInsideTheKey() {
        for (seed in 0..3) {
            val board = PaintedBoard.of(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
            for (cell in board.letters(if (seed == 0) painted else farOff(seed)).cells().values) {
                val corner = cell.hintCorner(hintHeight = 22f, inset = 10f)
                assertTrue("$corner", corner.x in cell.left..cell.right && corner.y in cell.top..cell.bottom)
                assertTrue("$corner", cell.contains(corner.x, corner.y))
            }
        }
        // A key narrower than the space round the hint.
        val narrow = KeyCell(KeyCell.rectangle(10f, 20f, 16f, 60f), KeyCell.Point(13f, 40f))
        assertEquals(KeyCell.Point(13f, 30f), narrow.hintCorner(hintHeight = 12f, inset = 10f))
        assertTrue(abs(narrow.middle.x - 13f) < 0.01f && abs(narrow.middle.y - 40f) < 0.01f)
    }
}
