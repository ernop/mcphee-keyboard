package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.board.BoardCells
import com.fuseki.mcpheekeyboard.board.FreeBoard
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.KeyBorders
import com.fuseki.mcpheekeyboard.ui.KeyCell
import com.fuseki.mcpheekeyboard.ui.KeyDef
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.random.Random

/** The keys of a board without rows: which one a press belongs to, and what is drawn of them, by docs/FREE-BOARDS.md. */
class BoardCellsTest {
    private val painted = List(26) { Aim.PAINTED }

    private fun rows(board: FreeBoard, numberRow: Boolean = false): List<List<KeyDef>> =
        KeyboardLayout.QWERTY.getRows(numberRow, PrefsStore.QwertyDesign.of(board))

    /** As on a phone 1008 px wide with rows 162 px apart. */
    private fun cells(board: FreeBoard, numberRow: Boolean = false, aims: List<Aim> = painted) =
        BoardCells(board, rows(board, numberRow), aims, WIDTH, KEY_HEIGHT)

    /** Learned aim points, each key up to 3% of the width and a fifth of a key height off: more than anybody has been seen to need. */
    private fun learned(random: Random) = List(26) {
        Aim.PAINTED.copy(shiftX = random.nextDouble(-0.03, 0.03), shiftY = random.nextDouble(-0.2, 0.2))
    }

    @Test
    fun theKeysFillTheBoardAndAPressTypesTheOneItIsIn() {
        for (board in TestBoards.all) for (numberRow in listOf(false, true)) {
            val laid = cells(board, numberRow)
            val drawn = laid.cells(0f, 0f)
            val rows = rows(board, numberRow)
            assertEquals(rows.sumOf { it.size }, drawn.size)
            assertEquals("${board.id}: no hole and nothing twice", WIDTH * laid.height, drawn.values.sumOf { KeyCell.areaOf(it.shape).toDouble() }, 5.0)
            for (x in 7..1000 step 31) for (y in 5 until laid.height.toInt() step 17) {
                val key = laid.keyAt(x.toDouble(), y.toDouble())
                assertTrue("${board.id}: $x, $y is in ${rows[key.first][key.second].label}", drawn.getValue(key).distanceTo(KeyCell.Point(x.toFloat(), y.toFloat())) < 0.05f)
            }
        }
    }

    /** The rule of docs/FREE-BOARDS.md worked out the long way, without borders. */
    @Test
    fun aPressBelongsToTheNearestPointLessItsWeight() {
        val board = TestBoards.ofFile("voronoi_10_a")
        fun share(key: FreeBoard.Key) = when {
            key.letters.isNotEmpty() -> key.letters.sumOf { KeyBorders.SHARES[it - 'a'] }
            key.does == "space" -> 0.21
            key.does == "delete" -> 0.05
            key.does == "shift" -> 0.03
            key.does in setOf("enter", "symbols") || key.types in setOf(".", ",") -> 0.012
            else -> 0.004
        }
        val weights = board.keys.map { kotlin.math.ln(share(it)) + it.room }.toDoubleArray()
        do {
            var raised = false
            for ((i, key) in board.keys.withIndex()) for ((j, other) in board.keys.withIndex()) {
                val apart = hypot((other.x - key.x) / 0.0265, (other.y - key.y) / 0.18)
                val least = weights[j] + apart / 2 - apart * apart
                if (i != j && weights[i] < least - 1e-9) weights[i] = least.also { raised = true }
            }
        } while (raised)
        val laid = cells(board)
        for (i in 0..60) for (j in 0..40) {
            val x = i / 60.0
            val y = j / 40.0 * board.height
            val nearest = board.keys.indices.minBy { hypot((x - board.keys[it].x) / 0.0265, (y - board.keys[it].y) / 0.18).let { d -> d * d } - weights[it] }
            assertEquals("$x, $y", 0 to nearest, laid.keyAt(x * WIDTH, y * KEY_HEIGHT))
        }
    }

    @Test
    fun aPressOnThePointOfAKeyAlwaysTypesIt() {
        val random = Random(2)
        // Nothing leaves the keys beside such a Space their points of itself.
        val crowded = TestBoards.board(
            "crowded", 4.0,
            TestBoards.hugeCells.keys.map { if (it.does == "space") it.copy(room = 1500.0) else it } + FreeBoard.Key(0.5, 3.69, types = "-") + FreeBoard.Key(0.485, 3.8, types = "+"),
        )
        for (board in TestBoards.all + crowded) for (numberRow in listOf(false, true)) for (aims in listOf(painted, learned(random))) {
            // Two points a millimetre apart cannot both be kept when each of them is aimed for far beyond the other.
            if (board == crowded && aims != painted) continue
            val laid = cells(board, numberRow, aims)
            assertTrue(board.id, laid.borders.middlesHold)
            val row = if (numberRow) 1 else 0
            for ((c, key) in board.keys.withIndex()) for ((dx, dy) in listOf(0.0 to 0.0, 0.24 to 0.0, -0.24 to 0.0, 0.0 to 0.24, 0.0 to -0.24, 0.17 to 0.17)) {
                val x = key.x * WIDTH + dx * KeyBorders.ACROSS * WIDTH
                val y = laid.boardTop + key.y * KEY_HEIGHT + dy * KeyBorders.DOWN * KEY_HEIGHT
                assertEquals("${board.id}: ${key.def.label} at $dx, $dy", row to c, laid.keyAt(x, y))
            }
        }
        // The key gets that much and no more.
        val space = crowded.keys.indexOfFirst { it.does == "space" }
        assertEquals(0 to space, cells(crowded).keyAt(0.5 * WIDTH, (3.69 + 0.26 * KeyBorders.DOWN) * KEY_HEIGHT))
    }

    /** Where the border between two keys is on the straight line from one point to the other, as a share of the width. */
    private fun borderBetween(board: FreeBoard, left: String, right: String): Double {
        val laid = cells(board)
        val from = board.keys.indexOfFirst { it.letters == left }
        val to = board.keys.indexOfFirst { it.letters == right }
        assertEquals(board.keys[from].y, board.keys[to].y, 0.0)
        var (inside, outside) = board.keys[from].x to board.keys[to].x
        repeat(40) {
            val middle = (inside + outside) / 2
            if (laid.keyAt(middle * WIDTH, board.keys[from].y * KEY_HEIGHT) == 0 to from) inside = middle else outside = middle
        }
        return inside
    }

    @Test
    fun roomMovesTheBordersOfAKeyOutwards() {
        val board = TestBoards.hugeCells
        fun with(room: Double) = board.copy(keys = board.keys.map { if (it.letters == "abc") it.copy(room = it.room + room) else it })
        val before = borderBetween(board, "abc", "def")
        // The points are 24% of the width apart.
        assertEquals(0.0265 * 0.0265 / (2 * 0.24), borderBetween(with(1.0), "abc", "def") - before, 1e-6)
        assertEquals(20 * 0.0265 * 0.0265 / (2 * 0.24), borderBetween(with(20.0), "abc", "def") - before, 1e-6)
        assertTrue(borderBetween(with(-20.0), "abc", "def") < before)
    }

    @Test
    fun onlyLetterKeysMoveWithWhereTheUserPresses() {
        val board = TestBoards.ofFile("voronoi_10_b")
        val moved = cells(board, aims = List(26) { Aim.PAINTED.copy(shiftX = 0.02, shiftY = -0.1) }).cells(0f, 0f)
        for ((c, key) in board.keys.withIndex()) {
            val (dx, dy) = if (key.letters.isEmpty()) 0.0 to 0.0 else 0.02 * WIDTH to -0.1 * KEY_HEIGHT
            val aim = moved.getValue(0 to c).aim
            assertEquals(key.def.label, key.x * WIDTH + dx, aim.x.toDouble(), 1e-3)
            assertEquals(key.def.label, key.y * KEY_HEIGHT + dy, aim.y.toDouble(), 1e-3)
        }
    }

    @Test
    fun theDigitsStandInAStripAboveTheBoard() {
        for (board in TestBoards.all) {
            val without = cells(board)
            val with = cells(board, numberRow = true)
            assertEquals(board.height * KEY_HEIGHT, without.height, 1e-9)
            assertEquals((board.height + 1) * KEY_HEIGHT, with.height, 1e-9)
            assertEquals(listOf(0.0, KEY_HEIGHT), listOf(without.boardTop, with.boardTop))
            val rows = rows(board, numberRow = true)
            for ((c, digit) in "1234567890".withIndex()) {
                assertEquals("$digit", rows[0][c].label)
                assertEquals(board.id, 0 to c, with.keyAt((c + 0.5) * WIDTH / 10, KEY_HEIGHT / 2))
            }
            // From the points of the keys down, the board is the same.
            for (x in 5..1000 step 45) for (y in (0.9 * KEY_HEIGHT).toInt() until without.height.toInt() step 20) {
                val key = without.keyAt(x.toDouble(), y.toDouble())
                assertEquals("${board.id}: $x, $y", 1 to key.second, with.keyAt(x.toDouble(), y + KEY_HEIGHT))
            }
        }
    }

    /** The gaps of the other layouts: 5 dp across and 11 dp down, on a phone with 2.25 px to a dp. */
    @Test
    fun drawnKeysHaveTheGapsOfTheOtherLayouts() {
        for (board in TestBoards.all) {
            val laid = cells(board)
            val whole = laid.cells(0f, 0f)
            val drawn = laid.cells(GAP_X, GAP_Y)
            assertEquals(whole.keys, drawn.keys)
            for ((place, key) in drawn) {
                for (corner in key.shape) assertTrue("${board.id} $place", whole.getValue(place).distanceTo(corner) < 0.01f)
                assertTrue(key.left >= GAP_X / 2 - 0.01f && key.right <= WIDTH - GAP_X / 2 + 0.01f)
                assertTrue(key.top >= GAP_Y / 2 - 0.01f && key.bottom <= laid.height - GAP_Y / 2 + 0.01f)
                // Everywhere on the border of the key, the next one begins half a gap further on.
                for (i in key.shape.indices) {
                    val a = key.shape[i]
                    val b = key.shape[(i + 1) % key.shape.size]
                    val x = (a.x + b.x) / 2
                    val y = (a.y + b.y) / 2
                    val length = hypot(b.x - a.x, b.y - a.y)
                    if (length < 1f) continue
                    val (outX, outY) = (b.y - a.y) / length to (a.x - b.x) / length
                    // Half a gap is an oval round the place, flatter than high: this is its farthest point in the direction out of the key.
                    val far = hypot(outX * GAP_X, outY * GAP_Y)
                    fun keyAt(part: Float) = (x + part * outX * GAP_X * GAP_X / (2 * far) to y + part * outY * GAP_Y * GAP_Y / (2 * far)).let { (nearX, nearY) ->
                        if (nearX in 0f..WIDTH.toFloat() && nearY in 0f..laid.height.toFloat()) laid.keyAt(nearX.toDouble(), nearY.toDouble()) else null
                    }
                    assertEquals("${board.id} $place", place, keyAt(0.98f))
                    assertNotEquals("${board.id} $place", place, keyAt(1.02f))
                }
            }
        }
    }

    /** A key can be so small that the gaps would leave nothing of it. */
    @Test
    fun everyKeyIsDrawnHoweverSmallItIs() {
        val small = TestBoards.board(
            "small", 4.0, TestBoards.hugeCells.keys + listOf(FreeBoard.Key(0.3, 3.0, types = "-", room = -30.0), FreeBoard.Key(0.7, 1.75, types = "+", room = -100.0)),
        )
        val laid = cells(small)
        val whole = laid.cells(0f, 0f)
        for ((place, key) in laid.cells(GAP_X, GAP_Y)) {
            val (left, all) = KeyCell.areaOf(key.shape) to KeyCell.areaOf(whole.getValue(place).shape)
            assertTrue("${small.keys[place.second]}: $left of $all", left > all / 5)
        }
    }

    /**
     * Classic QWERTY and Astra written as boards without rows type the same letters as the layouts do with borders between their
     * letter keys. Only two things differ. Up to the middle of the gap round a key that is no letter, a press on a layout with
     * rows types that key, whatever its weight, and beside a row that is shorter than the others it types the nearest key. On a
     * board without rows these borders lie where the weights of both keys put them.
     */
    @Test
    fun aLayoutWrittenAsABoardWithoutRowsTypesTheSameLetters() {
        for ((design, shareOfDifferences) in listOf(PrefsStore.QwertyDesign.QWERTY_CLASSIC to 0.02, PrefsStore.QwertyDesign.COMPACT_16_ASTRA to 0.03)) {
            val withRows = PaintedBoard.of(design)
            val letters = withRows.letters(painted)
            val board = TestBoards.withoutRows(design)
            val free = BoardCells(board, rows(board), painted, PaintedBoard.WIDTH.toDouble(), withRows.unitH.toDouble())
            val firstRow = withRows.rows.indexOfFirst { row -> row.any { it.isLetterKey } }
            val (_, firstMiddle) = withRows.px(0.0, 0.0)
            val shift = (firstRow + 0.5) * withRows.unitH - firstMiddle
            var compared = 0
            var different = 0
            for (x in 1..1007 step 3) for (y in 0..(3.2 * withRows.unitH).toInt() step 3) {
                val old = withRows.key(letters.keyAt(withRows.painted(x.toFloat(), y.toFloat()), x.toFloat(), y.toFloat()))
                val new = board.keys[free.keyAt(x.toDouble(), y + shift.toDouble()).second].def
                compared++
                if (old.representedLetters().toSet() == new.representedLetters().toSet()) continue
                assertTrue("${design.id}: $x, $y is ${old.label} on the layout and ${new.label} on the board", !old.isLetterKey || !new.isLetterKey)
                different++
            }
            assertTrue("${design.id}: $different of $compared", different < shareOfDifferences * compared)
        }
    }

    @Test
    fun rectilinearAndRectShapesTileBoardAndMatchKeyAt() {
        val base = TestBoards.ofFile("voronoi_10_a")
        for (shape in listOf(FreeBoard.SHAPE_RECTILINEAR, FreeBoard.SHAPE_RECT)) {
            val board = base.copy(shape = shape)
            for (numberRow in listOf(false, true)) {
                val laid = cells(board, numberRow)
                val drawn = laid.cells(0f, 0f)
                val rows = rows(board, numberRow)
                assertEquals(rows.sumOf { it.size }, drawn.size)
                assertEquals("$shape/$numberRow full area", WIDTH * laid.height, drawn.values.sumOf { KeyCell.areaOf(it.shape).toDouble() }, 5.0)
                // Every cell is a clean 4-corner axis-aligned rectangle.
                drawn.values.forEach { cell -> assertEquals(4, cell.shape.size) }
                for (x in 7..1000 step 31) for (y in 5 until laid.height.toInt() step 17) {
                    val key = laid.keyAt(x.toDouble(), y.toDouble())
                    assertTrue("$shape: $x,$y in cell", drawn.getValue(key).distanceTo(KeyCell.Point(x.toFloat(), y.toFloat())) < 0.05f)
                }
            }
        }
    }

    @Test
    fun customRowHeightsAndKeyWidthsControlExactRectDimensions() {
        val base = TestBoards.ofFile("voronoi_10_a")
        val rowHeights = listOf(0.7, 1.4, 1.2, 1.0)
        // Put keys cleanly inside their 4 bands and give the first key double explicit width.
        val bandMids = listOf(0.35, 1.4, 2.7, 3.8)
        val sortedY = base.keys.sortedBy { it.y }
        val perRow = (sortedY.size + 3) / 4
        val placedRows = base.keys.map { k ->
            val rank = sortedY.indexOf(k)
            val r = (rank / perRow).coerceIn(0, 3)
            k.copy(y = bandMids[r])
        }.sortedWith(FreeBoard.FROM_THE_TOP)
        val rekeyed = placedRows.mapIndexed { idx, k -> k.copy(w = if (idx == 0) 2.5 else 1.0) }
        val custom = base.copy(shape = FreeBoard.SHAPE_RECT, height = 4.3, rowHeights = rowHeights, keys = rekeyed)
        val laid = cells(custom, numberRow = false)
        val drawn = laid.cells(0f, 0f)
        assertEquals(WIDTH * laid.height, drawn.values.sumOf { KeyCell.areaOf(it.shape).toDouble() }, 5.0)
        // Row 0 height should be ~0.7 * KEY_HEIGHT (half of Row 1's ~1.4 * KEY_HEIGHT)
        val row0Cell = drawn.getValue(0 to 0)
        assertEquals(0.7 * KEY_HEIGHT, (row0Cell.bottom - row0Cell.top).toDouble(), 1.0)
        // First key in row 0 has explicit w=2.5 vs 1.0 for its row-mates -> strictly wider than the second key in row 0
        val row0Second = drawn.getValue(0 to 1)
        assertTrue((row0Cell.right - row0Cell.left) > (row0Second.right - row0Second.left) * 2.0f)
    }

    private companion object {
        const val WIDTH = 1008.0
        const val KEY_HEIGHT = 162.0
        const val GAP_X = 11.25f
        const val GAP_Y = 24.75f
    }
}
