package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.KeyCell
import com.fuseki.mcpheekeyboard.ui.KeyLabels
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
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

    /** A key drawn within its borders has the round corners of the painted keys, also where a border cuts off only the tip of a corner. */
    @Test
    fun everyCornerIsAsRoundAsOnThePaintedKeys() = forEachBoard { board, case, aims ->
        for ((place, cell) in board.letters(aims).cells()) {
            val key = "$case ${board.key(place).label}"
            val corners = cell.roundCorners(CORNER_RADIUS)
            assertEquals("$key goes round once", 360.0, corners.sumOf { it.sweep.toDouble() }, 0.1)
            for (corner in corners) {
                assertEquals("$key $corner", CORNER_RADIUS, corner.radius, 0.01f)
                for (part in 0..4) {
                    val towards = Math.toRadians((corner.from + corner.sweep * part / 4).toDouble())
                    val x = corner.x + (corner.radius - 0.05f) * cos(towards).toFloat()
                    val y = corner.y + (corner.radius - 0.05f) * sin(towards).toFloat()
                    assertTrue("$key is drawn beyond its border at $corner", cell.contains(x, y))
                }
            }
        }
    }

    @Test
    fun aNarrowKeyHasSmallerCornersAndAnyKeyIsRoundedOnlyAtItsCorners() {
        fun corners(vararg shape: Pair<Float, Float>) =
            KeyCell(shape.map { (x, y) -> KeyCell.Point(x, y) }, KeyCell.Point(0f, 0f)).roundCorners(18f)
                .map { it.copy(x = (it.x * 100).roundToInt() / 100f, y = (it.y * 100).roundToInt() / 100f) }
        // An edge that rounding has broken in two is still one edge.
        val key = corners(0f to 0f, 50f to 0.00001f, 100f to 0f, 100f to 60f, 0f to 60f)
        assertEquals(listOf(18f to 18f, 82f to 18f, 82f to 42f, 18f to 42f), key.filter { it.sweep > 1f }.map { it.x to it.y })
        // 20 px wide: a disc of 18 px has no room, one of 1200 / 160 px has.
        val narrow = corners(0f to 0f, 20f to 0f, 20f to 60f, 0f to 60f)
        assertEquals(listOf(7.5f to 7.5f, 12.5f to 7.5f, 12.5f to 52.5f, 7.5f to 52.5f), narrow.map { it.x to it.y })
        assertEquals(setOf(7.5f to 90f), narrow.map { it.radius to it.sweep }.toSet())
        // Exactly as wide as the disc: half a circle at each end.
        assertEquals(listOf(180f, 180f), corners(0f to 0f, 36f to 0f, 36f to 90f, 0f to 90f).map { it.sweep })
    }

    /** Roughly the room that the capital letters of the phone's font take across, in parts of the text size; no small one takes more. */
    private val capitals = mapOf(
        'a' to 0.65f, 'b' to 0.62f, 'c' to 0.65f, 'd' to 0.66f, 'e' to 0.57f, 'f' to 0.55f, 'g' to 0.68f, 'h' to 0.71f, 'i' to 0.27f,
        'j' to 0.55f, 'k' to 0.63f, 'l' to 0.54f, 'm' to 0.87f, 'n' to 0.71f, 'o' to 0.69f, 'p' to 0.63f, 'q' to 0.69f, 'r' to 0.62f,
        's' to 0.59f, 't' to 0.60f, 'u' to 0.65f, 'v' to 0.64f, 'w' to 0.89f, 'x' to 0.63f, 'y' to 0.60f, 'z' to 0.60f,
    )

    /** The letters of a board as the view paints them on the painted keys, and the size of the text. */
    private fun paintedLetters(board: PaintedBoard): Pair<Map<Pair<Int, Int>, KeyLabels.Label>, Float> {
        val keys = board.middles.keys.filter { board.key(it).isLetterKey }
        fun box(place: Pair<Int, Int>) = board.boxes[place.first][place.second]
        fun lines(place: Pair<Int, Int>) =
            KeyboardHitTester.formatMergedKeyLines(board.key(place).representedLetters(), uppercase = false).toList().filterNotNull()
        // Several letters on one key stand a little apart.
        fun apart(place: Pair<Int, Int>) = if (board.key(place).mergedChars.isEmpty()) 0f else 0.05f
        fun widest(place: Pair<Int, Int>) = lines(place).maxOf { line -> line.map { capitals.getValue(it) + apart(place) }.sum() }
        val ceiling = KeyboardHitTester.resolveBoardLetterCeilingPx(
            minLetterWidthPx = keys.minOf { box(it).right - box(it).left },
            minLetterHeightPx = keys.minOf { box(it).bottom - box(it).top },
            baseTextSizePx = 24 * PaintedBoard.DP,
            hasTwoLineKeys = keys.any { lines(it).size == 2 },
        )
        val size = min(ceiling, keys.minOf { (box(it).right - box(it).left - 6 * PaintedBoard.DP) / widest(it) })
        return keys.associateWith { place ->
            // A little of the room of a letter is free on both sides of it.
            val half = (widest(place) - apart(place) - 0.08f) / 2 * size
            val down = if (lines(place).last().any { it in "gjpqy" }) 0.56f else 0.36f
            val line = if (lines(place).size == 2) KeyboardHitTester.resolveTwoLineHalfOffsetPx(0f, size, spread = false) else 0f
            val middle = box(place).run { KeyCell.Point((left + right) / 2, (top + bottom) / 2) }
            KeyLabels.Label(middle, KeyCell.Ink(left = -half, top = -0.41f * size - line, right = half, bottom = down * size + line))
        } to size
    }

    private fun lettersOn(board: PaintedBoard, cells: Map<Pair<Int, Int>, KeyCell>): KeyLabels =
        paintedLetters(board).let { (labels, size) -> KeyLabels(cells, labels, size, PaintedBoard.DP) }

    @Test
    fun lettersStayWithinTheirDrawnKeys() = forEachBoard { board, case, aims ->
        val cells = board.letters(aims).cells()
        val (labels, _) = paintedLetters(board)
        val letters = lettersOn(board, cells)
        for ((place, cell) in cells) {
            val at = letters.places.getValue(place)
            val ink = labels.getValue(place).ink
            for (x in listOf(ink.left, ink.right)) for (y in listOf(ink.top, ink.bottom)) {
                val within = cell.contains(at.x + x * letters.scale, at.y + y * letters.scale)
                assertTrue("$case ${board.key(place).label}, ${letters.scale} as large at $at", within)
            }
        }
    }

    /** With nothing learned they are as large as in the Standard setting, and with the usual borders not visibly smaller. */
    @Test
    fun drawnBordersDoNotMakeTheLettersSmaller() {
        for (board in PaintedBoard.everyOne()) {
            assertEquals(board.name, 1f, lettersOn(board, board.letters(painted).cells()).scale)
        }
        for (design in listOf(PrefsStore.QwertyDesign.QWERTY_CLASSIC, PrefsStore.QwertyDesign.COMPACT_16_ASTRA)) for (seed in 1..20) {
            val board = PaintedBoard.of(design)
            val aims = Random(seed).run { List(26) { Aim.PAINTED.copy(shiftX = -0.01 + nextDouble(-0.01, 0.01), shiftY = nextDouble(-0.1, 0.1)) } }
            val scale = lettersOn(board, board.letters(List(26) { aims[board.geometry.keyIndexOf('a' + it)] }).cells()).scale
            assertTrue("${board.name}, aim points $seed: $scale", scale > 0.93f)
        }
    }

    @Test
    fun lettersStandAsNearToTheirPlaceAsTheyHaveRoom() {
        fun placed(label: KeyLabels.Label, vararg cells: KeyCell) =
            KeyLabels(cells.indices.associate { (0 to it) to cells[it] }, cells.indices.associate { (0 to it) to label }, paintedSize = 25f, density = 1f)
        val key = KeyCell(KeyCell.rectangle(0f, 0f, 40f, 60f), KeyCell.Point(20f, 30f))
        val ink = KeyCell.Ink(-10f, -8f, 10f, 8f)
        // A quarter of the way from the painted middle to that of the drawn key.
        assertEquals(KeyCell.Point(23f, 30f), placed(KeyLabels.Label(KeyCell.Point(24f, 30f), ink), key).places[0 to 0])
        // There the letters would cross the border; 2 dp away from it they do not.
        assertEquals(KeyCell.Point(28f, 30f), placed(KeyLabels.Label(KeyCell.Point(34f, 30f), ink), key).places[0 to 0])
        // With a key that has moved far they go as far as its middle.
        val moved = placed(KeyLabels.Label(KeyCell.Point(-10f, 30f), ink), KeyCell(KeyCell.rectangle(0f, 0f, 60f, 60f), KeyCell.Point(30f, 30f)))
        assertEquals(KeyCell.Point(12f, 30f) to 1f, moved.places[0 to 0] to moved.scale)
        // This one lies where it is painted and has room only at its right end. The letters do not go there, they are smaller.
        val wedge = KeyCell(listOf(0f to 0f, 200f to 0f, 200f to 30f, 0f to 4f).map { (x, y) -> KeyCell.Point(x, y) }, KeyCell.Point(125f, 9f))
        val smaller = placed(KeyLabels.Label(wedge.middle, KeyCell.Ink(-10f, -10f, 10f, 10f)), wedge)
        assertEquals(0.8f, smaller.scale, 0.001f)
        assertEquals(wedge.middle.x, smaller.places.getValue(0 to 0).x, 8f)
        // One narrow key makes the letters of all keys smaller.
        val narrow = KeyCell(KeyCell.rectangle(50f, 0f, 68.2f, 60f), KeyCell.Point(59f, 30f))
        val both = KeyLabels(
            mapOf((0 to 0) to key, (0 to 1) to narrow),
            mapOf((0 to 0) to KeyLabels.Label(KeyCell.Point(20f, 30f), ink), (0 to 1) to KeyLabels.Label(KeyCell.Point(59.1f, 30f), ink)),
            paintedSize = 25f, density = 1f,
        )
        assertEquals(0.7f, both.scale, 0.001f)
        assertEquals(listOf(KeyCell.Point(20f, 30f), KeyCell.Point(59.1f, 30f)), both.places.values.toList())
        // Not even the smallest letters, 10 dp high, have room in this one.
        val sliver = placed(KeyLabels.Label(KeyCell.Point(59f, 30f), ink), KeyCell(KeyCell.rectangle(56f, 0f, 60f, 60f), KeyCell.Point(58f, 30f)))
        assertEquals(0.4f, sliver.scale, 0.001f)
        assertEquals(KeyCell.Point(58f, 30f), sliver.places[0 to 0])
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

    private companion object {
        /** `key_corner_radius` in dimens.xml. */
        const val CORNER_RADIUS = 8 * PaintedBoard.DP
    }
}
