package com.fuseki.mcpheekeyboard.board

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.KeyCell
import com.fuseki.mcpheekeyboard.ui.KeyCell.Point
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.math.ceil

/**
 * The letters of a [FreeBoard] for the engine: [WIDTH] units wide and one row ([SwipeGeometry.ROW_ASPECT]) for each key height,
 * counted down from the upper edge of the board. What layouts with rows tell by their rows comes from the borders of the keys
 * here ([BoardCells]), as they are before the keyboard has learned where the user aims.
 */
class BoardGeometry private constructor(
    private val board: FreeBoard,
    /** The key of each letter `a`..`z`, and every Space. */
    private val ofLetters: List<KeyCell>,
    ofSpaces: List<KeyCell>,
    keyWidth: Float,
) : KeyGeometry(
    keyX = FloatArray(26) { (keyOf(board, it).x * WIDTH).toFloat() },
    keyY = FloatArray(26) { (keyOf(board, it).y * SwipeGeometry.ROW_ASPECT).toFloat() },
    mergedGroups = Array(26) { i -> keyOf(board, i).letters.takeIf { it.length > 1 }.orEmpty() },
    maxLetterRowY = (board.keys.filter { it.letters.isNotEmpty() }.maxOf { it.y } * SwipeGeometry.ROW_ASPECT).toFloat(),
    rowWidth = WIDTH.toFloat(),
    // There is no Space below a row of letters: `spaces` says where it is.
    spaceBelowX = FloatArray(52) { Float.NaN },
    tapLetters = CharArray(26) { keyOf(board, it).letters.first() },
    keyWidth = keyWidth,
) {
    /** The Space keys with places counted in spreads of a press, so that a distance says how likely a press for Space lands there. */
    private val spaces: List<KeyCell> = ofSpaces.map { inSpreads(it) }

    override val lettersArea: Float = ofLetters.distinct().map { KeyCell.areaOf(it.shape) }.sum()

    override fun roomOf(index: Int): KeyRoom {
        val key = ofLetters[index]
        val count = ceil((key.bottom - key.top) / STRIP).toInt()
        val height = (key.bottom - key.top) / count
        val strips = List(count) { i ->
            val top = key.top + i * height
            val (left, right) = key.spanAt(top + height / 2)
            KeyRoom.Strip(left, top, right, top + height)
        }
        return KeyRoom(strips, strips.map { (it.right - it.left) * (it.bottom - it.top) }.sum())
    }

    /** The letters whose keys come as near to a Space as a press can have been meant for it. */
    override val spaceNeighbors: String = ('a'..'z').filter { letter ->
        val key = inSpreads(ofLetters[letter - 'a'])
        spaces.any { space -> minOf(key.shape.minOf(space::distanceTo), space.shape.minOf(key::distanceTo)) <= SPACE_REACH }
    }.joinToString("")

    override fun mayMeanSpace(letter: Char, press: SwipePoint?): Boolean =
        if (press == null) letter in spaceNeighbors else spreadsFromSpace(press) <= SPACE_REACH

    override fun facesSpace(letter: Char, press: SwipePoint): Boolean = spreadsFromSpace(press) <= FACING_SPACE

    /** From the border of the nearest Space. Without its place the press can have been as near to that as the key is. */
    override fun spreadsFromSpace(letter: Char, press: SwipePoint?, aimX: Float, reach: TouchCalibration.SpaceReach): Float =
        if (press == null) 0f else spreadsFromSpace(press)

    private fun spreadsFromSpace(press: SwipePoint): Float = inSpreads(Point(press.x, press.y)).let { at -> spaces.minOf { it.distanceTo(at) } }

    override fun equals(other: Any?): Boolean = this === other || (other is BoardGeometry && board.geometryId == other.board.geometryId)

    override fun hashCode(): Int = board.geometryId.hashCode()

    override fun buildGeometrySpecJson(): JsonObject {
        val base = super.buildGeometrySpecJson()
        return buildJsonObject {
            for ((k, v) in base) put(k, v)
            put("spaceNeighbors", JsonPrimitive(spaceNeighbors))
            put("lettersArea", JsonPrimitive(lettersArea))
            put(
                "rooms",
                JsonArray(
                    (0 until 26).map { i ->
                        val room = roomOf(i)
                        buildJsonObject {
                            put(
                                "strips",
                                JsonArray(
                                    room.strips.map { s ->
                                        buildJsonObject {
                                            put("left", JsonPrimitive(s.left))
                                            put("top", JsonPrimitive(s.top))
                                            put("right", JsonPrimitive(s.right))
                                            put("bottom", JsonPrimitive(s.bottom))
                                        }
                                    },
                                ),
                            )
                            put("area", JsonPrimitive(room.area))
                        }
                    },
                ),
            )
            put(
                "spacePolygonsInSpreads",
                JsonArray(
                    spaces.map { cell ->
                        JsonArray(
                            cell.shape.map { p ->
                                buildJsonObject {
                                    put("x", JsonPrimitive(p.x))
                                    put("y", JsonPrimitive(p.y))
                                }
                            },
                        )
                    },
                ),
            )
            put("geometryId", JsonPrimitive(board.geometryId))
        }
    }

    companion object {
        /** So wide is every free board, whatever is on it, so that a recorded press can be read with the file alone. */
        const val WIDTH = 10.0

        /**
         * From the border of Space on, a press that far away may still have been meant for Space, counted in spreads of a press
         * ([Aim]): 6 mm on a phone 70.8 mm wide. Space is aimed at within its borders, and fewer than 1 in 1000 presses land
         * farther than that to one side of where they were aimed.
         */
        const val SPACE_REACH = 3.2f

        /** So near to Space a press lands on the part of its key that faces Space: as on rows, where that is the lower 0.3 of a row. */
        private const val FACING_SPACE = (0.3 / Aim.SPREAD_Y).toFloat()

        /** The height of the strips that a key is measured in, in units: a quarter of the spread of a press down. */
        private const val STRIP = (Aim.SPREAD_Y * SwipeGeometry.ROW_ASPECT / 4).toFloat()

        fun of(board: FreeBoard): BoardGeometry {
            val cells = BoardCells(
                board = board,
                rows = listOf(board.row),
                aims = List(26) { Aim.PAINTED },
                width = WIDTH,
                keyHeight = SwipeGeometry.ROW_ASPECT.toDouble(),
            ).cells(0f, 0f)
            fun keys(which: (FreeBoard.Key) -> Boolean): List<KeyCell> =
                board.keys.indices.filter { which(board.keys[it]) }.map { cells.getValue(0 to it) }
            val widths = keys { it.letters.isNotEmpty() }.map { KeyCell.areaOf(it.shape) / SwipeGeometry.ROW_ASPECT }.sorted()
            return BoardGeometry(
                board = board,
                ofLetters = List(26) { letter -> keys { ('a' + letter) in it.letters }.single() },
                ofSpaces = keys { it.does == "space" },
                // As wide as a key of its size is in a row.
                keyWidth = widths[widths.size / 2],
            )
        }

        private fun keyOf(board: FreeBoard, letter: Int): FreeBoard.Key = board.keys.single { ('a' + letter) in it.letters }

        private fun inSpreads(at: Point) = Point((at.x / (Aim.SPREAD_X * WIDTH)).toFloat(), (at.y / (Aim.SPREAD_Y * SwipeGeometry.ROW_ASPECT)).toFloat())

        private fun inSpreads(key: KeyCell): KeyCell = KeyCell(key.shape.map { inSpreads(it) }, inSpreads(key.aim))
    }
}
