package com.fuseki.mcpheekeyboard.board

import com.fuseki.mcpheekeyboard.PrefsStore.TouchAdaptMode
import com.fuseki.mcpheekeyboard.ui.Aim
import com.fuseki.mcpheekeyboard.ui.KeyCell
import com.fuseki.mcpheekeyboard.ui.KeyDef

/**
 * A board without rows as the keyboard shows it, in px: which key a press belongs to, and the shape in which each key is drawn.
 *
 * Where the user aims for the letters ([learned]) moves their points as the setting of touch adaptation says: in Standard not at
 * all, in Invisible for the presses only, in the other settings for the presses and for what is drawn.
 */
class BoardOnScreen(
    board: FreeBoard,
    /** What [com.fuseki.mcpheekeyboard.ui.KeyboardLayout.getRows] gives for the board. */
    rows: List<List<KeyDef>>,
    setting: TouchAdaptMode,
    learned: List<Aim>,
    width: Float,
    keyHeight: Float,
    gapAcross: Float,
    gapDown: Float,
) {
    /** The borders that presses follow. */
    val pressed: BoardCells

    /** Each key as drawn, by row and column. All have a shape when [com.fuseki.mcpheekeyboard.ui.KeyBorders.middlesHold]. */
    val drawn: Map<Pair<Int, Int>, KeyCell>

    init {
        fun laidOut(aims: List<Aim>) = BoardCells(board, rows, aims, width.toDouble(), keyHeight.toDouble())
        val asInTheFile = List(26) { Aim.PAINTED }
        pressed = laidOut(if (setting == TouchAdaptMode.OFF) asInTheFile else learned)
        val shown = if (setting == TouchAdaptMode.INVISIBLE) laidOut(asInTheFile) else pressed
        drawn = shown.cells(gapAcross, gapDown)
    }
}
