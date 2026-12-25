package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.ui.AimLearning
import kotlinx.serialization.Serializable

// The keys and presses of a recording, as scripts/replay-space.py writes them for the tests that put them to the app's code.

/** The keys of one layout as one build painted them (eval/layout-geometry.json). */
@Serializable
internal class RecordedBoard(
    val keys: Map<String, List<Float>>,
    val mergedGroups: Map<String, String>,
    val spaceBelowX: Map<String, List<Float>>,
    val maxLetterRowY: Float,
    val rowWidth: Float,
    /** The letter a tap types, for every letter from a to z. */
    val tapLetters: String,
) {
    fun geometry(): KeyGeometry {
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
