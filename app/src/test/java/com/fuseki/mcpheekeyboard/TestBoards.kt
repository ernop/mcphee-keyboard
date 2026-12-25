package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.board.BoardFile
import com.fuseki.mcpheekeyboard.board.BoardReading
import com.fuseki.mcpheekeyboard.board.FreeBoard
import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyDef
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Boards without rows for the tests. */
internal object TestBoards {
    private val folder: Path = Path.of("src/test/resources/boards")

    /** Four boards with 8, 10, 10 and 12 letter keys and Space among them, as somebody would send them: the name of each file is the id. */
    val FILES = listOf("voronoi_8", "voronoi_10_a", "voronoi_10_b", "voronoi_12")

    fun text(id: String): String = Files.readString(folder.resolve("$id.json"))

    fun read(text: String): FreeBoard = when (val reading = BoardFile.read(text)) {
        is BoardReading.Good -> reading.board
        is BoardReading.Refused -> throw AssertionError(reading.why)
    }

    fun ofFile(id: String): FreeBoard = read(text(id))

    /** Goes through the file as well, so no test has a board that a file cannot have. */
    fun board(id: String, height: Double, keys: List<FreeBoard.Key>): FreeBoard =
        read(BoardFile.write(FreeBoard(id, name = id, code = "TEST", height, keys.sortedWith(FreeBoard.FROM_THE_TOP))))

    /**
     * The keys of a layout with rows where they stand there, each row one key height high. A wide Space is several beside each
     * other, one for each key that has room above it.
     */
    fun withoutRows(design: PrefsStore.QwertyDesign): FreeBoard {
        val rows = KeyboardLayout.QWERTY.getRows(qwertyDesign = design)
        val unit = KeyboardLayout.medianLetterWidthFraction(rows)
        val keys = rows.flatMapIndexed { r, row ->
            val total = row.sumOf { it.width.toDouble() }
            var left = 0.0
            row.flatMap { key ->
                val from = left / total
                left += key.width
                val share = key.width / total
                val beside = if (key.code == KeyCode.SPACE) (share / unit).roundToInt().coerceAtLeast(1) else 1
                if (key.isSpacer) emptyList() else List(beside) { key.at(x = from + share * (it + 0.5) / beside, y = r + 0.5) }
            }
        }
        return board("free_${design.id}", height = rows.size.toDouble(), keys)
    }

    private fun KeyDef.at(x: Double, y: Double): FreeBoard.Key {
        val letters = representedLetters()
        return when {
            letters.length > 1 -> FreeBoard.Key(x, y, letters = "$primaryLetter" + letters.filter { it != primaryLetter })
            letters.isNotEmpty() -> FreeBoard.Key(x, y, letters = letters, long = longPressChars)
            code < 0 -> FreeBoard.Key(x, y, does = FreeBoard.FUNCTIONS.entries.first { it.value.code == code }.key)
            else -> FreeBoard.Key(x, y, types = label, long = longPressChars)
        }
    }

    private fun does(what: String, x: Double, y: Double, room: Double = 0.0) = FreeBoard.Key(x, y, does = what, room = room)

    /** Eight letter keys that have nearly the whole board to themselves. */
    val hugeCells: FreeBoard = board(
        "huge_cells", height = 4.0,
        listOf("abc", "def", "ghi", "jkl", "mno", "pqrs", "tuv", "wxyz").mapIndexed { i, letters ->
            FreeBoard.Key(x = 0.14 + 0.24 * (i % 4), y = if (i < 4) 0.9 else 2.6, letters = letters, room = 10.0)
        } + listOf(does("space", 0.5, 3.8), does("delete", 0.9, 3.9), does("enter", 0.98, 3.4), does("shift", 0.02, 3.4), does("symbols", 0.1, 3.9)),
    )

    /** All letters in a circle, `a` at the top and on with the clock, with Space in the middle. */
    val circle: FreeBoard = board(
        "circle", height = 4.2,
        ('a'..'z').mapIndexed { i, letter ->
            val angle = 2 * PI * i / 26
            FreeBoard.Key(x = 0.5 + 0.42 * sin(angle), y = 2.1 - 1.75 * cos(angle), letters = "$letter")
        } + listOf(
            does("space", 0.5, 2.1, room = 20.0), does("shift", 0.05, 0.3), does("delete", 0.95, 0.3), does("symbols", 0.05, 3.9), does("enter", 0.95, 3.9),
        ),
    )

    /** The letters of QWERTY in two halves, each with a Space of its own beside them. */
    val twoSpaces: FreeBoard = board(
        "two_spaces", height = 4.0,
        listOf("qwert" to 0.05, "asdfg" to 0.07, "zxcvb" to 0.09).flatMapIndexed { r, (letters, left) ->
            letters.mapIndexed { c, letter -> FreeBoard.Key(left + 0.08 * c, 0.5 + r, letters = "$letter") }
        } + listOf("yuiop" to 0.63, "hjkl" to 0.61, "nm" to 0.63).flatMapIndexed { r, (letters, left) ->
            letters.mapIndexed { c, letter -> FreeBoard.Key(left + 0.08 * c, 0.5 + r, letters = "$letter") }
        } + listOf(
            does("space", 0.28, 3.5, room = 5.0), does("space", 0.67, 3.5, room = 5.0),
            does("shift", 0.05, 3.5), does("symbols", 0.13, 3.6), does("delete", 0.93, 2.5), does("enter", 0.93, 3.5),
            FreeBoard.Key(0.48, 3.5, types = ".", long = "?!,;:-/"), FreeBoard.Key(0.81, 2.5, types = ","),
        ),
    )

    val all: List<FreeBoard> = FILES.map(::ofFile) + listOf(hugeCells, circle, twoSpaces) +
        listOf(PrefsStore.QwertyDesign.QWERTY_CLASSIC, PrefsStore.QwertyDesign.COMPACT_16_ASTRA).map(::withoutRows)
}
