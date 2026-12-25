package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.board.BoardGeometry
import com.fuseki.mcpheekeyboard.board.FreeBoard
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.ui.AimLearning
import kotlinx.serialization.Serializable

// The keys and presses of a recording, as scripts/replay-space.py writes them for the tests that put them to the app's code.

/** The keys of one layout as one build painted them (eval/layout-geometry.json), or the file of a board without rows and nothing else. */
@Serializable
internal class RecordedBoard(
    val file: String? = null,
    val keys: Map<String, List<Float>> = emptyMap(),
    val mergedGroups: Map<String, String> = emptyMap(),
    val spaceBelowX: Map<String, List<Float>> = emptyMap(),
    val maxLetterRowY: Float = Float.NaN,
    val rowWidth: Float = Float.NaN,
    /** The letter a tap types, for every letter from a to z. */
    val tapLetters: String = "",
) {
    init {
        val painted = keys.size == 26 && tapLetters.length == 26 && !maxLetterRowY.isNaN() && !rowWidth.isNaN()
        require(painted == (file == null)) { "RECORDED_BOARD_IS_NEITHER_PAINTED_NOR_A_FILE keys=${keys.size} file=${file != null}" }
    }

    /** The board without rows, if it is one. */
    val free: FreeBoard? by lazy { file?.let(TestBoards::read) }

    fun geometry(): KeyGeometry {
        free?.let { return BoardGeometry.of(it) }
        val letters = 'a'..'z'
        return KeyGeometry(
            keyX = letters.map { keys.getValue("$it")[0] }.toFloatArray(),
            keyY = letters.map { keys.getValue("$it")[1] }.toFloatArray(),
            mergedGroups = letters.map { mergedGroups["$it"].orEmpty() }.toTypedArray(),
            maxLetterRowY = maxLetterRowY,
            rowWidth = rowWidth,
            spaceBelowX = letters.flatMap { spaceBelowX["$it"] ?: listOf(Float.NaN, Float.NaN) }.toFloatArray(),
            tapLetters = tapLetters.toCharArray(),
        )
    }
}

/** Where a finger went down in the units of the board, and what was known then and later of the letter that it was meant for. */
@Serializable
internal class RecordedPress(val session: Long, val x: Double, val y: Double, private val meant: List<Meant>) {

    /** From [since] on, in milliseconds, the [letter] was known; an empty one from when it was unknown again. */
    @Serializable
    class Meant(val since: Long, val letter: String)

    fun meantAt(time: Long): Char? = meant.lastOrNull { it.since <= time }?.letter?.singleOrNull()
}

/** What the keyboard has learned from these presses on one board when it reads them [at] that time (TelemetryStore.computeTouchCalibration). */
internal fun List<RecordedPress>.learnedAt(at: Long, geometry: KeyGeometry): AimLearning {
    val known = mapNotNull { press -> press.meantAt(at)?.let { press to it } }
    val left = known.groupingBy { (_, meant) -> meant }.eachCount().toMutableMap()
    val aims = AimLearning(geometry)
    var session: Long? = null
    for ((press, meant) in known) {
        // Of each letter it reads only the newest presses.
        if (left.merge(meant, -1, Int::plus)!! >= AimLearning.PRESSES_THAT_COUNT) continue
        if (press.session != session) aims.openField()
        session = press.session
        aims.add(meant, press.x, press.y)
    }
    return aims
}
