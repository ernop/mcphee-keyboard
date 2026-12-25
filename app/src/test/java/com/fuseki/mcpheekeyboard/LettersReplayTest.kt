package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.AimLearning
import com.fuseki.mcpheekeyboard.ui.KeyBorders
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.ln

/**
 * Asks the app's keys which of them each recorded press hits with each of the settings, given only what the keyboard had
 * learned when the field opened, and whether a press in the painted middle of a key always types that key.
 * `scripts/count-wrong-letters.py` writes the input (private; keep it outside git), runs this and counts. The input's first
 * line is a [Recording], every other line a [Group] of presses made with the same knowledge.
 */
class LettersReplayTest {

    @Serializable
    private class Recording(
        val boards: List<RecordedBoard>,
        /** For each of [boards] the layout of the app with the same painted keys; null where it has none any more. */
        val designs: List<String?>,
        /** For each layout and keyboard height, every press that says where its letter is pressed, oldest first. */
        val pressed: List<List<RecordedPress>>,
    )

    @Serializable
    private class Group(
        val board: Int,
        val height: String,
        /** When the keyboard last read its records, in milliseconds. */
        val readAt: Long,
        /** Its layout and height in [Recording.pressed], and how many of the presses there it knows. */
        val pressedOn: Int,
        val letterPresses: Int,
        /** Where the fingers went down, across and down in the units of the board. */
        val places: List<List<Double>>,
    )

    @Serializable
    private class Answer(
        /** By setting, the key that each of the places belongs to, as its first letter; a blank for a key that is no letter. */
        val keys: Map<String, String>,
        val middles: Middles,
    )

    /** What happens to the painted middles of the keys, for each time that the borders are drawn. */
    @Serializable
    private class Middles(
        val keys: Int,
        /** How many would type another key if each letter had only the room that its aim point and its share in English give it. */
        val crossed: Int,
        /** How many keys have more room than that. */
        val lifted: Int,
        /** How many do type another key. */
        val lost: Int,
    ) {
        operator fun plus(other: Middles) =
            Middles(keys + other.keys, crossed + other.crossed, lifted + other.lifted, lost + other.lost)
    }

    @Test
    fun answerForEveryRecordedPress() {
        val path = System.getenv("MCPHEE_LETTERS_REPLAY")?.takeIf { it.isNotBlank() }
        assumeTrue("MCPHEE_LETTERS_REPLAY not set: replay skipped", path != null)
        val (answers, layouts) = answer(File(path!!).readLines())
        File("$path.answers").writeText((answers.map { Json.encodeToString(it) } + Json.encodeToString(layouts)).joinToString("\n", postfix = "\n"))
    }

    /**
     * A made-up phone: `a_made_up_day` in scripts/test_count_wrong_letters.py says what is pressed there and why, and makes the
     * file. Each line has the keys painted at the places of one field's presses, then those that the learned borders give them;
     * `_` is a key without letters, whose walls nothing moves.
     */
    @Test
    fun aMadeUpRecordingIsAnsweredWithTheBordersOfItsTime() {
        val (answers, layouts) = answer(checkNotNull(javaClass.getResource("/letters-replay.jsonl")).readText().trim().lines())
        fun Answer.with(setting: PrefsStore.TouchAdaptMode) = keys.getValue(setting.label).replace(' ', '_')
        assertEquals(
            """
            erdseyjrm -> erdsethrm
            erdseyjrm -> wesawthem
            erdseyjrm -> erdsethrm
            asjajet_ah -> asjajet_ah
            acatsatatagate -> acatsatatagate
            acatsatatagate -> acatsatatagate
            acatsatatagate -> acatsatatagate
            acatsatatagate -> acatsatatagate
            _ah -> _sj
            """.trimIndent(),
            answers.joinToString("\n") { "${it.with(PrefsStore.TouchAdaptMode.OFF)} -> ${it.with(PrefsStore.TouchAdaptMode.VISIBLE)}" },
        )
        for (setting in listOf(PrefsStore.TouchAdaptMode.INVISIBLE, PrefsStore.TouchAdaptMode.DIAGNOSTIC)) {
            assertEquals(answers.map { it.with(PrefsStore.TouchAdaptMode.VISIBLE) }, answers.map { it.with(setting) })
        }
        assertEquals(PaintedBoard.everyOne().map { it.name }, layouts.keys.toList())
        for (middles in answers.map { it.middles } + layouts.values) assertEquals("painted middles that type another key", 0, middles.lost)
    }

    /** By group an [Answer], and what happens to the painted middles of every layout of the app, by its name. */
    private fun answer(lines: List<String>): Pair<List<Answer>, Map<String, Middles>> {
        val recording = Json.decodeFromString<Recording>(lines.first())
        val groups = lines.drop(1).map { Json.decodeFromString<Group>(it) }
        val boards = groups.map { it.board to it.height }.distinct().associateWith { (board, height) ->
            val painted = PrefsStore.HeightPreset.fromId(height)
            recording.designs[board]?.let { PaintedBoard.of(PrefsStore.QwertyDesign.fromId(it), height = painted) }
                ?: PaintedBoard.ofLetters(recording.boards[board].geometry(), painted)
        }
        val offsets = groups.associate { it.pressedOn to it.board }
            .flatMap { (pressed, board) -> offsets(recording.pressed[pressed], recording.boards[board].geometry()) }
            .sortedBy { it.session }
        val pool = Executors.newFixedThreadPool(8)
        return try {
            val answers = groups.map { group ->
                val board = boards.getValue(group.board to group.height)
                pool.submit(Callable { answer(group, board, recording.pressed[group.pressedOn]) })
            }
            val layouts = PaintedBoard.everyOne().map { board -> board.name to pool.submit(Callable { asIfTypedOn(board, offsets) }) }
            answers.map { it.get() } to layouts.associate { (name, middles) -> name to middles.get() }
        } finally {
            pool.shutdown()
        }
    }

    private fun answer(group: Group, board: PaintedBoard, pressed: List<RecordedPress>): Answer {
        val keys = Keys(board, pressed.subList(0, group.letterPresses).learnedAt(group.readAt, board.geometry).aims())
        val places = group.places.map { (x, y) -> board.px(x, y) }
        return Answer(
            keys = PrefsStore.TouchAdaptMode.entries.associate { mode ->
                mode.label to places.joinToString("") { (x, y) -> (board.key(keys.at(mode, x, y)).representedLetters().minOrNull() ?: ' ').toString() }
            },
            middles = keys.middles(),
        )
    }

    /** The keys of [board] with the borders of these aim points. */
    private class Keys(private val board: PaintedBoard, aims: List<Aim>) {
        private val letters = board.letters(aims)
        private val places = board.middles.keys.filter { board.key(it).isLetterKey }

        /** The key of a press by row and column, as `KeyboardView.findKeyAt` finds it. */
        fun at(mode: PrefsStore.TouchAdaptMode, x: Float, y: Float): Pair<Int, Int> {
            val painted = board.painted(x, y)
            return if (mode == PrefsStore.TouchAdaptMode.OFF) painted else letters.keyAt(painted, x, y)
        }

        fun middles(): Middles = Middles(
            keys = board.middles.size,
            crossed = places.indices.count { k ->
                val (x, y) = board.middles.getValue(places[k])
                places.indices.minBy { unraised(it, x, y) } != k
            },
            lifted = letters.borders.lifted,
            lost = board.middles.count { (place, middle) -> at(PrefsStore.TouchAdaptMode.VISIBLE, middle.first, middle.second) != place },
        )

        /** What [KeyBorders] compares, for a key that has no more weight than its letters. */
        private fun unraised(key: Int, x: Float, y: Float): Double {
            val across = (x - letters.borders.aimX(key)) / (KeyBorders.ACROSS * PaintedBoard.WIDTH)
            val down = (y - letters.borders.aimY(key)) / (KeyBorders.DOWN * board.unitH)
            return across * across + down * down - ln(board.key(places[key]).representedLetters().sumOf { KeyBorders.SHARES[it - 'a'] })
        }
    }

    /** How far a press was from the middle of the key it was meant for, as a share of the board's width and in letter rows. */
    private class Offset(val session: Long, val meant: Char, val across: Double, val down: Double)

    private fun offsets(presses: List<RecordedPress>, geometry: KeyGeometry): List<Offset> = presses.mapNotNull { press ->
        press.meantAt(Long.MAX_VALUE)?.let { meant ->
            Offset(
                press.session,
                meant,
                across = (press.x - geometry.keyX(meant - 'a')) / geometry.rowWidth,
                down = (press.y - geometry.keyY(meant - 'a')) / SwipeGeometry.ROW_ASPECT,
            )
        }
    }

    /** The middles of [board] in all fields together, had every key on it been pressed as far beside its middle as on the recorded layouts. */
    private fun asIfTypedOn(board: PaintedBoard, offsets: List<Offset>): Middles {
        val geometry = board.geometry
        val aims = AimLearning(geometry)
        var found = Middles(0, 0, 0, 0)
        var session: Long? = null
        for (press in offsets) {
            if (press.session != session) {
                aims.openField()
                found += Keys(board, aims.aims()).middles()
                session = press.session
            }
            aims.add(
                press.meant,
                x = geometry.keyX(press.meant - 'a') + press.across * geometry.rowWidth,
                y = geometry.keyY(press.meant - 'a') + press.down * SwipeGeometry.ROW_ASPECT,
            )
        }
        return found
    }
}
