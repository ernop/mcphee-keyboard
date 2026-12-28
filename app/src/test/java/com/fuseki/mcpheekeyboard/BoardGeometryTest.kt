package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.board.BoardCells
import com.fuseki.mcpheekeyboard.board.BoardGeometry
import com.fuseki.mcpheekeyboard.board.FreeBoard
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.AimLearning
import com.fuseki.mcpheekeyboard.ui.CanonicalKeyMapper
import com.fuseki.mcpheekeyboard.ui.KeyCell
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.ln

/** What the engine hears of a board without rows. */
class BoardGeometryTest {
    private val painted = List(26) { Aim.PAINTED }

    private fun rows(board: FreeBoard, numberRow: Boolean = false) = KeyboardLayout.QWERTY.getRows(numberRow, PrefsStore.QwertyDesign.of(board))

    /** The shape of every key in the units of the engine. */
    private fun shapes(board: FreeBoard): Map<Int, KeyCell> =
        BoardCells(board, rows(board), painted, width = 10.0, keyHeight = 1.25).cells(0f, 0f).mapKeys { it.key.second }

    private fun shapeOf(board: FreeBoard, letter: Char) = shapes(board).getValue(board.keys.indexOfFirst { letter in it.letters })

    private fun FreeBoard.spaces() = shapes(this).filterKeys { keys[it].does == "space" }.values

    @Test
    fun aBoardIsTenUnitsWideAndOneRowHighForEachKeyHeight() {
        for (board in TestBoards.all) {
            val geometry = BoardGeometry.of(board)
            assertEquals(10f, geometry.rowWidth)
            for (key in board.keys) for (letter in key.letters) {
                val i = letter - 'a'
                assertEquals(key.x * 10, geometry.keyX(i).toDouble(), 1e-5)
                assertEquals(key.y * 1.25, geometry.keyY(i).toDouble(), 1e-5)
                assertEquals(key.letters.first(), geometry.tapLetterOf(letter))
                assertEquals(if (key.letters.length > 1) key.letters else "", geometry.mergedGroups[i])
            }
            val design = PrefsStore.QwertyDesign.of(board)
            assertEquals(geometry, KeyboardLayout.computeKeyGeometry(design))
        }
    }

    /** On any screen, at any height and with or without the digits, a press has the place that the engine gives the key under it. */
    @Test
    fun aPressOnTheScreenHasItsPlaceOnTheBoard() {
        for (board in TestBoards.all) for (numberRow in listOf(false, true)) for ((width, keyHeight) in listOf(1008.0 to 162.0, 1344.0 to 150.0, 2244.0 to 98.5)) {
            val cells = BoardCells(board, rows(board, numberRow), painted, width, keyHeight)
            val mapper = CanonicalKeyMapper.of(cells)
            val geometry = BoardGeometry.of(board)
            for (key in board.keys) for (letter in key.letters) {
                val (x, y) = mapper.toCanonical((key.x * width).toFloat(), (cells.boardTop + key.y * keyHeight).toFloat())
                assertEquals("$letter", geometry.keyX(letter - 'a'), x, 1e-3f)
                assertEquals("$letter", geometry.keyY(letter - 'a'), y, 1e-3f)
            }
            // Also at the edges, and in the strip of the digits above.
            val corner = mapper.toCanonical(width.toFloat(), cells.height.toFloat())
            assertEquals(10f, corner.x, 1e-3f)
            assertEquals(board.height.toFloat() * 1.25f, corner.y, 1e-3f)
            assertEquals(if (numberRow) -1.25f else 0f, mapper.toCanonical(0f, 0f).y, 1e-5f)
        }
    }

    @Test
    fun distancesCountInTheWidthOfTheLetterKeys() {
        val classic = SwipeGeometry.DEFAULT_GEOMETRY
        val free = BoardGeometry.of(TestBoards.withoutRows(PrefsStore.QwertyDesign.QWERTY_CLASSIC))
        assertEquals(1f, free.keyWidth, 0.06f)
        val astra = KeyboardLayout.computeKeyGeometry(PrefsStore.QwertyDesign.COMPACT_16_ASTRA)
        val freeAstra = BoardGeometry.of(TestBoards.withoutRows(PrefsStore.QwertyDesign.COMPACT_16_ASTRA))
        assertEquals(10 / astra.rowWidth, freeAstra.keyWidth, 0.1f)
        for ((rows, board) in listOf(classic to free, astra to freeAstra)) for (a in 'a'..'z') for (b in 'a'..'z') {
            assertEquals("$a $b", rows.distance(a, b), board.distance(a, b), 0.06f * rows.distance(a, b) + 0.001f)
        }
        assertTrue(BoardGeometry.of(TestBoards.hugeCells).keyWidth > 2.5f)
    }

    /** From one key's room to the next there is nothing between, and all of it is the room of the letters. */
    @Test
    fun theRoomOfAKeyIsItsShape() {
        for (board in TestBoards.all) {
            val geometry = BoardGeometry.of(board)
            var all = 0f
            for (key in board.keys.filter { it.letters.isNotEmpty() }) {
                val shape = shapeOf(board, key.letters[0])
                val room = geometry.roomOf(key.letters[0] - 'a')
                assertEquals("${board.id} ${key.letters}", KeyCell.areaOf(shape.shape), room.area, 0.01f * room.area)
                assertEquals(shape.top, room.strips.first().top, 1e-4f)
                assertEquals(shape.bottom, room.strips.last().bottom, 1e-4f)
                for ((above, below) in room.strips.zipWithNext()) assertEquals(above.bottom, below.top, 1e-4f)
                all += room.area
            }
            assertEquals(board.id, all, geometry.lettersArea, 0.01f * all)
        }
    }

    /** A press known only by its letter can have been anywhere on that key: its chances are the mean of those of all places on it. */
    @Test
    fun aPressOfUnknownPlaceCanBeAnywhereOnItsKey() {
        for (board in TestBoards.all) {
            val geometry = BoardGeometry.of(board)
            val sampledKeys = board.keys.filter { it.letters.isNotEmpty() }.take(6)
            val keyPoints = sampledKeys.map { key ->
                val shape = shapeOf(board, key.letters[0])
                val pts = ArrayList<SwipePoint>(4096)
                for (i in 0 until 120) for (j in 0 until 120) {
                    val x = shape.left + (shape.right - shape.left) * (i + 0.5f) / 120
                    val y = shape.top + (shape.bottom - shape.top) * (j + 0.5f) / 120
                    if (shape.contains(x, y)) pts.add(SwipePoint(x, y))
                }
                pts
            }
            val allPoints = keyPoints.flatten()
            val eval = evalTouchChances(
                board = geometry,
                points = allPoints,
                keys = sampledKeys.map { it.letters[0] },
            )
            var offset = 0
            for ((kIdx, key) in sampledKeys.withIndex()) {
                val count = keyPoints[kIdx].size
                val sums = DoubleArray(26)
                for (p in offset until offset + count) {
                    val at = eval.points[p]
                    for (letter in 0 until 26) sums[letter] += exp(at[letter].toDouble())
                }
                offset += count
                val keyChances = eval.keys[kIdx]
                for (letter in 0 until 26) {
                    assertEquals("${board.id} ${key.letters} ${'a' + letter}", ln(sums[letter] / count), keyChances[letter].toDouble(), 0.05)
                }
            }
        }
    }

    @Test
    fun aPressMayHaveBeenMeantForSpaceUpToSixMillimetresFromItsBorder() {
        for (board in TestBoards.all) {
            val geometry = BoardGeometry.of(board)
            val spaces = board.spaces()
            val near = sortedSetOf<Char>()
            for (key in board.keys.filter { it.letters.isNotEmpty() }) {
                val shape = shapeOf(board, key.letters[0])
                for (i in 0..24) for (j in 0..24) {
                    val x = shape.left + (shape.right - shape.left) * i / 24
                    val y = shape.top + (shape.bottom - shape.top) * j / 24
                    if (!shape.contains(x, y)) continue
                    // In spreads of a press: 2.65% of the width, 15.33% of a row.
                    val spreads = spaces.minOf { space -> nearest(space, x, y) }
                    if (spreads < 3.15) near += key.letters.toList()
                    if (spreads in 3.15..3.25) continue
                    assertEquals("${board.id} ${key.letters} $x $y: $spreads", spreads < 3.2, geometry.mayMeanSpace(key.letters[0], SwipePoint(x, y)))
                    val measured = geometry.spreadsFromSpace(key.letters[0], SwipePoint(x, y), aimX = 0f, reach = TouchCalibration.SpaceReach.NONE)
                    assertEquals(spreads, measured.toDouble(), 0.06)
                }
            }
            // Where the place is not known, it goes by whether the key comes that near.
            assertTrue("${board.id}: $near, ${geometry.spaceNeighbors}", geometry.spaceNeighbors.toSet().containsAll(near))
            for (letter in 'a'..'z') assertEquals("$letter", letter in geometry.spaceNeighbors, geometry.mayMeanSpace(letter, null))
        }
        // 3.2 spreads across are 8.48% of the width: 6 mm on a phone 70.8 mm wide.
        assertEquals(6.0, BoardGeometry.SPACE_REACH * 0.0265 * 70.8, 0.01)
        assertEquals(('a'..'z').joinToString(""), BoardGeometry.of(TestBoards.circle).spaceNeighbors)
        assertEquals("beside either Space", "bcmnvxz", BoardGeometry.of(TestBoards.twoSpaces).spaceNeighbors)
    }

    /** The distance from ([x], [y]) to a key in spreads of a press, tried out on many points of its border. */
    private fun nearest(key: KeyCell, x: Float, y: Float): Double {
        if (key.contains(x, y)) return 0.0
        return key.shape.indices.minOf { i ->
            val a = key.shape[i]
            val b = key.shape[(i + 1) % key.shape.size]
            (0..200).minOf { t -> kotlin.math.hypot((a.x + (b.x - a.x) * t / 200 - x) / 0.265, (a.y + (b.y - a.y) * t / 200 - y) / (0.1533 * 1.25)) }
        }
    }

    @Test
    fun theLowestRowForTheQuickShiftIsWhateverIsLessThanOneKeyHeightAboveTheLowestLetter() {
        fun movedBy(geometry: KeyGeometry, pressed: String): String {
            val learning = AimLearning(geometry)
            // The first presses move the keys themselves; later ones by how the phone is held.
            repeat(200) { i ->
                val letter = pressed[i % pressed.length]
                learning.add(letter, geometry.keyX(letter - 'a') + 0.02 * geometry.rowWidth, geometry.keyY(letter - 'a').toDouble())
            }
            val aims = learning.aims()
            val far = aims.maxOf { it.shiftX }
            // The keys that were not pressed have a share of the mean of all, and in the same quarter its quick shift too.
            return ('a'..'z').filter { it !in pressed && aims[it - 'a'].shiftX > 0.8 * far }.joinToString("")
        }
        val board = TestBoards.withoutRows(PrefsStore.QwertyDesign.QWERTY_CLASSIC)
        assertEquals(movedBy(SwipeGeometry.DEFAULT_GEOMETRY, "zx"), movedBy(BoardGeometry.of(board), "zx"))
        for (design in PrefsStore.QwertyDesign.BUILT_IN) {
            val geometry = KeyboardLayout.computeKeyGeometry(design)
            for (i in 0 until 26) {
                assertEquals("$design ${'a' + i}", geometry.keyY(i) == geometry.maxLetterRowY, geometry.keyY(i) > geometry.maxLetterRowY - SwipeGeometry.ROW_ASPECT)
            }
        }
    }

    @Test
    fun aMovedKeyIsAnotherGeometryAndARenamedBoardIsNot() {
        val board = TestBoards.ofFile("voronoi_8")
        val geometry = BoardGeometry.of(board)
        assertEquals(geometry, BoardGeometry.of(board.copy(id = "other", name = "Other", code = "O")))
        assertEquals(geometry.hashCode(), BoardGeometry.of(board.copy(id = "other")).hashCode())
        val moved = board.copy(keys = board.keys.map { if (it.does == "space") it.copy(room = 26.0) else it })
        // The letters are where they were, but not what is Space.
        assertNotEquals(geometry, BoardGeometry.of(moved))
        val classic = SwipeGeometry.DEFAULT_GEOMETRY
        val free = BoardGeometry.of(TestBoards.withoutRows(PrefsStore.QwertyDesign.QWERTY_CLASSIC))
        assertFalse(classic == free || free == classic)
    }
}
