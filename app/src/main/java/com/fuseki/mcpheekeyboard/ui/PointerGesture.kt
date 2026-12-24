package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester.PressCancelReason
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester.PressRelease
import kotlin.math.abs
import kotlin.math.hypot

/** The contact a press began with. */
internal data class TouchContactInfo(
    val gestureId: String,
    val pointerId: Int,
    val orientationRad: Float,
    val touchMajorPx: Float,
    val touchMinorPx: Float,
    val pressure: Float,
    val layerBefore: String,
)

/** A finger on the keyboard, from its touch-down until its press ends. */
internal sealed interface Press {
    /** The key this press acts on; `-1` for none (a slide-typing trace, or a press already cancelled). */
    val row: Int
    val col: Int
    val downX: Float
    val downY: Float
    val downTimeMs: Long
    val contact: TouchContactInfo

    /** True when the finger went down on another key and slid onto this one: ([downX], [downY]) is then no touch of this key. */
    val keyChanged: Boolean get() = false
}

/** What the followed finger is doing. */
internal sealed class PointerGestureState {
    object Idle : PointerGestureState()

    /** A key that types when the finger lifts, and follows it onto another key where that is allowed. */
    class KeyPressed(
        val startRow: Int,
        val startCol: Int,
        val startKey: KeyDef,
        override val downX: Float,
        override val downY: Float,
        override val downTimeMs: Long,
        override val contact: TouchContactInfo,
        val swipeEligible: Boolean = false,
    ) : PointerGestureState(), Press {
        override var row: Int = startRow
            private set
        override var col: Int = startCol
            private set
        var key: KeyDef = startKey
            private set
        var didRepeat: Boolean = false
        var repeatCount: Int = 0
        var swipeTotalGridDist: Float = 0f
        val swipeLetterVisits = KeyboardHitTester.LetterKeyVisits(startKey)

        val startKeyCode: Int get() = startKey.code

        override val keyChanged: Boolean get() = row != startRow || col != startCol

        /** Whether the key under the finger at ([x], [y]) counts: it is [farPx] from where it landed, or was on another key already. */
        fun followsFingerTo(x: Float, y: Float, farPx: Float): Boolean = keyChanged || hypot(x - downX, y - downY) >= farPx

        fun slideTo(row: Int, col: Int, key: KeyDef) {
            this.row = row
            this.col = col
            this.key = key
        }

        fun cancel() {
            row = -1
            col = -1
        }
    }

    data class SpaceLocked(
        override val row: Int,
        override val col: Int,
        override val downX: Float,
        override val downY: Float,
        override val downTimeMs: Long,
        override val contact: TouchContactInfo,
    ) : PointerGestureState(), Press

    data class SpaceTrackpad(
        override val row: Int,
        override val col: Int,
        override val downX: Float,
        override val downY: Float,
        override val downTimeMs: Long,
        override val contact: TouchContactInfo,
        var lastX: Float,
        var accumX: Float = 0f,
        var stepCount: Int = 0,
    ) : PointerGestureState(), Press

    data class BackspaceSwipe(
        override val row: Int,
        override val col: Int,
        override val downX: Float,
        override val downY: Float,
        override val downTimeMs: Long,
        override val contact: TouchContactInfo,
        var didRepeat: Boolean = false,
        var repeatCount: Int = 0,
        var didWordDelete: Boolean = false,
    ) : PointerGestureState(), Press

    data class ArrowFlick(
        override val row: Int,
        override val col: Int,
        val arrowCode: Int,
        val flickActionCode: Int,
        override val downX: Float,
        override val downY: Float,
        override val downTimeMs: Long,
        override val contact: TouchContactInfo,
        var didRepeat: Boolean = false,
        var repeatCount: Int = 0,
        var didFlick: Boolean = false,
    ) : PointerGestureState(), Press

    /** [press] was held until its key's long-press popup opened. */
    class LongPressPopupActive(
        press: KeyPressed,
        val selection: LongPressSelection,
    ) : PointerGestureState(), Press by press

    data class SwipeActive(
        override val downX: Float,
        override val downY: Float,
        override val downTimeMs: Long,
        override val contact: TouchContactInfo,
    ) : PointerGestureState(), Press {
        override val row: Int get() = -1
        override val col: Int get() = -1
    }
}

/**
 * The [characters] of an open long-press popup, in cells [cellWidth] wide from [firstCellLeft], and the selected
 * one: that at [defaultIndex], which the key stands for, until the finger leaves the place [openedAt] where it held
 * the key by more than it wanders at rest ([slop]). Near the edge of the screen another cell may stand above it.
 */
internal class LongPressSelection(
    val characters: List<String>,
    private val firstCellLeft: Float,
    private val cellWidth: Float,
    defaultIndex: Int,
    private val openedAt: Float,
    private val slop: Float,
) {
    var index: Int = defaultIndex
        private set
    private var following = false

    val selected: String get() = characters[index]

    /** Selects the cell at [x], the nearest one past either end, once the finger slides. True when the selection changed. */
    fun moveTo(x: Float): Boolean {
        if (!following && abs(x - openedAt) <= slop) return false
        following = true
        val next = ((x - firstCellLeft) / cellWidth).toInt().coerceIn(0, characters.lastIndex)
        if (next == index) return false
        index = next
        return true
    }
}

/** What ended a press. */
internal enum class PressEnd {
    /** Its finger lifted. */
    LIFT,

    /** Another finger landed. */
    OTHER_FINGER,

    /** The system took the touch (`ACTION_CANCEL`). */
    SYSTEM_CANCEL,
}

/** What a press does when it ends. */
internal sealed class PressOutcome {
    /** Nothing: it already acted, or was cancelled and reported earlier. */
    object None : PressOutcome()

    /** Types its key. */
    object TypeKey : PressOutcome()

    /** Types the character selected in its long-press popup. */
    data class TypePopupCharacter(val text: String) : PressOutcome()

    /** Hands its slide-typing trace to the decoder. */
    object DecodeSwipe : PressOutcome()

    /** Types nothing and is reported as a cancelled press. */
    data class Cancel(val reason: PressCancelReason) : PressOutcome()
}

/**
 * What the followed press does when [end] happens with its finger over [keyUnderFinger] (`-1 to -1` when over
 * no key, null when the event did not carry the finger's position).
 *
 * Another finger landing ends every press as a lift would, so with two thumbs each key types in the order it
 * was touched. A press the system takes types nothing; it is reported when a lift would have typed.
 */
internal fun PointerGestureState.outcomeAt(end: PressEnd, keyUnderFinger: Pair<Int, Int>?): PressOutcome {
    val released = when (this) {
        PointerGestureState.Idle, is PointerGestureState.SpaceTrackpad -> PressOutcome.None
        is PointerGestureState.KeyPressed -> when (
            KeyboardHitTester.resolvePressRelease(
                startKeyCode, row, col, keyUnderFinger, repeated = didRepeat && key.code in KeyCode.REPEATING,
            )
        ) {
            PressRelease.COMMIT -> PressOutcome.TypeKey
            PressRelease.CANCEL -> PressOutcome.Cancel(
                when {
                    end == PressEnd.LIFT -> PressCancelReason.RELEASED_OFF_KEY
                    keyUnderFinger != null -> PressCancelReason.ROLLOVER_OFF_KEY
                    else -> PressCancelReason.ROLLOVER_POINTER_MISSING
                },
            )
            PressRelease.NONE -> PressOutcome.None
        }
        is PointerGestureState.SpaceLocked -> PressOutcome.TypeKey
        is PointerGestureState.BackspaceSwipe -> if (didWordDelete || didRepeat) PressOutcome.None else PressOutcome.TypeKey
        is PointerGestureState.ArrowFlick -> if (didFlick || didRepeat) PressOutcome.None else PressOutcome.TypeKey
        is PointerGestureState.LongPressPopupActive -> PressOutcome.TypePopupCharacter(selection.selected)
        is PointerGestureState.SwipeActive -> PressOutcome.DecodeSwipe
    }
    if (end != PressEnd.SYSTEM_CANCEL) return released
    return when (released) {
        PressOutcome.None -> PressOutcome.None
        PressOutcome.TypeKey, is PressOutcome.Cancel -> PressOutcome.Cancel(PressCancelReason.SYSTEM_CANCEL)
        is PressOutcome.TypePopupCharacter -> PressOutcome.Cancel(PressCancelReason.SYSTEM_CANCEL_LONG_PRESS)
        PressOutcome.DecodeSwipe -> PressOutcome.Cancel(PressCancelReason.SYSTEM_CANCEL_SWIPE)
    }
}
