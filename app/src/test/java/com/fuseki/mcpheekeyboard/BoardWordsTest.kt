package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.board.BoardCells
import com.fuseki.mcpheekeyboard.board.BoardGeometry
import com.fuseki.mcpheekeyboard.board.FreeBoard
import com.fuseki.mcpheekeyboard.suggest.Evidence
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.WordReading
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.CanonicalKeyMapper
import com.fuseki.mcpheekeyboard.ui.KeyBorders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.util.Random

/** Words typed on boards without rows. */
class BoardWordsTest {
    companion object {
        private lateinit var engine: TapWordSuggester
        private lateinit var words: List<String>

        @BeforeClass
        @JvmStatic
        fun loadEngine() {
            engine = TapWordSuggester.fromAssets(
                TestLexiconAssets.en30kText, TestLexiconAssets.bigramsText, TestLexiconAssets.lexiconFilter, TestLexiconAssets.meantWordRule, TestLexiconAssets.commonNamesText,
            )
            words = TestLexiconAssets.en30kText.lineSequence().filter { word -> word.length in 2..9 && word.all { it in 'a'..'z' } }.take(3000).toList()
        }

        private val painted = List(26) { Aim.PAINTED }
    }

    private fun decide(presses: List<TapStreamBuffer.Entry>, readings: MutableList<WordReading>? = null) =
        engine.decide(presses.joinToString("") { "${it.ch}" }, presses = presses, readings = readings)

    /**
     * Fingers that land beside the keys as real ones do. Only two things tell the layout from the board written like it. A press
     * at the edge of the letters can type another kind of key on one of them (see [BoardCellsTest]): such words are left out. And
     * the width of a key, by which the first scorer counts distances, is the middle one of the cells and not of the painted keys.
     */
    @Test
    fun aLayoutWrittenAsABoardWithoutRowsGivesTheSameWords() {
        for (design in listOf(PrefsStore.QwertyDesign.QWERTY_CLASSIC, PrefsStore.QwertyDesign.COMPACT_16_ASTRA)) {
            val withRows = PaintedBoard.of(design)
            val letters = withRows.letters(painted)
            val board = TestBoards.withoutRows(design)
            val cells = BoardCells(board, listOf(board.row), painted, PaintedBoard.WIDTH.toDouble(), withRows.unitH.toDouble())
            val mapper = CanonicalKeyMapper.of(cells)
            // The first row of letters is half a key height down on the board.
            val down = withRows.rows.indexOfFirst { row -> row.any { it.isLetterKey } }.plus(0.5f) * withRows.unitH - withRows.px(0.0, 0.0).second

            val random = Random(3)
            var leftOut = 0
            val typed = ArrayList<Triple<String, List<TapStreamBuffer.Entry>, List<TapStreamBuffer.Entry>>>()
            for (word in words.shuffled(Random(4)).take(200)) {
                val presses = word.map { letter ->
                    val i = letter - 'a'
                    val place = SwipePoint(
                        withRows.geometry.keyX(i) + (random.nextGaussian() * KeyBorders.ACROSS * withRows.geometry.rowWidth).toFloat(),
                        withRows.geometry.keyY(i) + (random.nextGaussian() * 0.1533 * SwipeGeometry.ROW_ASPECT).toFloat(),
                    )
                    val (x, y) = withRows.px(place.x.toDouble(), place.y.toDouble())
                    val inRows = withRows.key(letters.keyAt(withRows.painted(x, y), x, y)).primaryLetter
                    val free = board.keys[cells.keyAt(x.toDouble(), (y + down).toDouble()).second].def.primaryLetter
                    if (inRows == null || free == null) return@map null
                    TapStreamBuffer.Entry(inRows, place, isSpace = false) to TapStreamBuffer.Entry(free, mapper.toCanonical(x, y + down), isSpace = false)
                }
                if (null in presses) leftOut++ else typed += Triple(word, presses.map { it!!.first }, presses.map { it!!.second })
            }
            assertTrue("$design: $leftOut words left out", leftOut <= 4)

            engine.updateLayoutGeometry(withRows.geometry)
            val inRows = typed.map { (_, presses, _) -> decide(presses).written }
            engine.updateLayoutGeometry(BoardGeometry.of(board))
            val free = typed.map { (_, _, presses) -> decide(presses).written }
            for ((i, word) in typed.withIndex()) {
                assertEquals("${design.id}: letters of ${word.first}", word.second.map { it.ch }, word.third.map { it.ch })
            }
            val different = typed.indices.filter { inRows[it] != free[it] }.map { "${typed[it].first}: ${inRows[it]}, ${free[it]}" }
            assertTrue("${design.id}: $different", different.size <= typed.size / 100)
        }
    }

    @Test
    fun commonWordsAreFoundOnEveryBoard() {
        for (board in TestBoards.all) {
            val geometry = BoardGeometry.of(board)
            engine.updateLayoutGeometry(geometry)
            val wrong = words.take(80).map { it to decide(typedOn(geometry, it)).written }.filter { (word, written) -> word != written }
            assertTrue("${board.id}: $wrong", wrong.size <= 8)
        }
    }

    /** Presses for Space that land on a letter around it are told from letters on every side of it, and on either of two. */
    @Test
    fun aPressBesideSpaceCanHaveBeenMeantForIt() {
        for (board in listOf(TestBoards.ofFile("voronoi_12"), TestBoards.circle, TestBoards.twoSpaces)) {
            val geometry = BoardGeometry.of(board)
            engine.updateLayoutGeometry(geometry)
            val cells = BoardCells(board, listOf(board.row), painted, width = 10.0, keyHeight = 1.25)
            val around = HashSet<String>()
            for (space in board.keys.filter { it.does == "space" }) for (step in 0 until 16) {
                val angle = Math.PI * step / 8
                // Out from Space, over its border and one spread of a press further.
                fun at(spreads: Double) = SwipePoint(
                    (space.x * 10 + spreads * 0.265 * Math.cos(angle)).toFloat(),
                    (space.y * 1.25 + spreads * 0.1533 * 1.25 * Math.sin(angle)).toFloat(),
                )
                fun keyAt(place: SwipePoint): FreeBoard.Key? =
                    if (place.x in 0f..10f && place.y in 0f..(board.height * 1.25).toFloat()) board.keys[cells.keyAt(place.x.toDouble(), place.y.toDouble()).second] else null
                val border = generateSequence(0.0) { it + 0.05 }.first { keyAt(at(it))?.does != "space" }
                val place = at(border + 1)
                val key = keyAt(place)?.takeIf { it.letters.isNotEmpty() } ?: continue
                around += key.letters
                val presses = typedOn(geometry, "in") + TapStreamBuffer.Entry(key.letters[0], place, isSpace = false) + typedOn(geometry, "the")
                assertEquals("${board.id}: ${key.letters} at $place", "in the", decide(presses).written)
            }
            assertTrue("${board.id}: $around", around.size >= 5)
        }
    }

    @Test
    fun aPressFarFromSpaceIsNeverTakenForIt() {
        for (board in TestBoards.all) {
            val geometry: KeyGeometry = BoardGeometry.of(board)
            val far = ('a'..'z').filter { it !in geometry.spaceNeighbors }
            if (board == TestBoards.circle) assertTrue(far.isEmpty())
            engine.updateLayoutGeometry(geometry)
            for (letter in far) {
                val readings = ArrayList<WordReading>()
                decide(typedOn(geometry, "in${letter}the"), readings)
                assertTrue("${board.id}: $letter", readings.none { it.evidence[Evidence.SPACE_ON_LETTER.ordinal] > 0f && it.word == "in the" })
            }
        }
    }
}
