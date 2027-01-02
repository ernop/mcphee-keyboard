package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester.PressCancelReason
import com.fuseki.mcpheekeyboard.ui.KeyboardHitTester.PressRelease
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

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
        val flick: MergedFlickTracker? = null,
        /** True when touch ownership came from a continuation edge transfer (excludes aim training & flick). */
        val transferredHit: Boolean = false,
        /** Original pre-transfer owner when [transferredHit] is true. */
        val originalOwner: Pair<Int, Int>? = null,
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
        var resolvedFlick: MergedFlickTracker.FlickResult? = null

        val startKeyCode: Int get() = startKey.code

        override val keyChanged: Boolean get() = row != startRow || col != startCol

        /** Whether the key under the finger at ([x], [y]) counts: it is [farPx] from where it landed, or was on another key already. */
        fun followsFingerTo(x: Float, y: Float, farPx: Float): Boolean = keyChanged || hypot(x - downX, y - downY) >= farPx

        fun slideTo(row: Int, col: Int, key: KeyDef) {
            this.row = row
            this.col = col
            this.key = key
            flick?.disqualify()
        }

        fun cancel() {
            row = -1
            col = -1
            flick?.disqualify()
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
    ) : PointerGestureState(), Press

    /** Dragging horizontally from Backspace scrubs backward/forward across word stops before committing on release. */
    data class BackspaceScrub(
        override val row: Int,
        override val col: Int,
        override val downX: Float,
        override val downY: Float,
        override val downTimeMs: Long,
        override val contact: TouchContactInfo,
        var lastX: Float,
        val track: BackspaceScrubTrack,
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
 * Ordered horizontal long-press popup selection (`subkey_1 .. subkey_n`) anchored relative to where
 * the finger held the key ([openedAt]).
 *
 * - Starts on [defaultIndex] (`(n - 1) / 2`) with a centered `(0.5 + hysteresisFraction) * step`
 *   deadzone so slight thumb tremor never misfires.
 * - Sliding left monotonically steps toward index `0` and sliding right monotonically steps toward
 *   `lastIndex` — strictly clamped (never loops/wraps) and never teleports backward when the popup
 *   is shifted inward near a screen edge.
 * - Uses [stepWidth] normally, compressing smoothly toward whichever bezel is closer than
 *   `slots * stepWidth` so every edge option remains reachable step-by-step without skipping slots
 *   or hitting the glass edge.
 * - Applies boundary hysteresis ([hysteresisFraction] of a slot) so hovering near a border never
 *   flickers between adjacent characters.
 */
internal class LongPressSelection(
    val characters: List<String>,
    val defaultIndex: Int,
    private val openedAt: Float,
    private val stepWidth: Float,
    private val viewWidth: Float = 0f,
    private val hysteresisFraction: Float = 0.15f,
) {
    var index: Int = defaultIndex.coerceIn(0, (characters.lastIndex).coerceAtLeast(0))
        private set

    private val baseStep: Float = stepWidth.coerceAtLeast(1f)
    private val leftSlots: Int = index
    private val rightSlots: Int = (characters.lastIndex - index).coerceAtLeast(0)
    private val roomLeft: Float = if (viewWidth > 0f) openedAt.coerceAtLeast(1f) else Float.POSITIVE_INFINITY
    private val roomRight: Float = if (viewWidth > 0f) (viewWidth - openedAt).coerceAtLeast(1f) else Float.POSITIVE_INFINITY
    internal val leftStep: Float = if (leftSlots <= 0) baseStep else min(baseStep, roomLeft / leftSlots)
    internal val rightStep: Float = if (rightSlots <= 0) baseStep else min(baseStep, roomRight / rightSlots)

    val selected: String get() = characters[index]

    /** Updates selection monotonically from horizontal finger position [x]. True when the selection changed. */
    fun moveTo(x: Float): Boolean {
        if (characters.size <= 1) return false
        val dx = x - openedAt
        val u = if (dx < 0f) dx / leftStep else dx / rightStep
        val hyst = hysteresisFraction.coerceIn(0f, 0.45f)
        val prev = index
        var rel = index - defaultIndex
        while (rel < rightSlots && u >= rel + 0.5f + hyst) {
            rel++
        }
        while (rel > -leftSlots && u <= rel - 0.5f - hyst) {
            rel--
        }
        index = (defaultIndex + rel).coerceIn(0, characters.lastIndex)
        return index != prev
    }
}

/**
 * Bidirectional horizontal scrubber mapped across Backspace's row.
 *
 * Tracks clamped leftward travel from the right rest edge so dragging past either end leaves
 * zero dead travel when reversing direction, with small hysteresis at each word boundary so
 * thumb jitter does not oscillate between steps.
 */
internal class BackspaceScrubTrack(
    val maxSteps: Int,
    val trackLeft: Float,
    val trackRight: Float,
    val thumbWidth: Float,
    val activatePx: Float,
    val stepPx: Float,
    val hysteresisPx: Float,
    initialTravelPx: Float,
) {
    val restCenterX: Float = trackRight - thumbWidth * 0.5f
    val minCenterX: Float = (trackLeft + thumbWidth * 0.5f).coerceAtMost(restCenterX)
    val trackTravelPx: Float = (restCenterX - minCenterX).coerceAtLeast(0f)

    /** Maximum word steps reachable within the physical track width. */
    val reachableSteps: Int = if (maxSteps <= 0 || stepPx <= 0f || trackTravelPx < activatePx) {
        0
    } else {
        minOf(maxSteps, 1 + ((trackTravelPx - activatePx) / stepPx).toInt())
    }

    /** Left travel clamp: either the physical left edge or slightly past the last available word stop. */
    val maxTravelPx: Float = if (reachableSteps <= 0) {
        0f
    } else {
        minOf(trackTravelPx, enterLeftPx(reachableSteps) + stepPx * 0.45f)
    }

    var travelPx: Float = initialTravelPx.coerceIn(0f, maxTravelPx)
        private set

    var currentStep: Int = 0
        private set

    val thumbCenterX: Float get() = (restCenterX - travelPx).coerceIn(minCenterX, restCenterX)

    init {
        updateStepForTravel()
    }

    /** Leftward travel threshold at which [step] (`>= 1`) activates. */
    fun enterLeftPx(step: Int): Float = activatePx + (step - 1) * stepPx

    /** Advances by horizontal pointer delta [dx] (negative = left, positive = right). True when [currentStep] changed. */
    fun moveBy(dx: Float): Boolean {
        travelPx = (travelPx - dx).coerceIn(0f, maxTravelPx)
        val prev = currentStep
        updateStepForTravel()
        return currentStep != prev
    }

    private fun updateStepForTravel() {
        while (currentStep < reachableSteps && travelPx >= enterLeftPx(currentStep + 1)) {
            currentStep++
        }
        while (currentStep > 0 && travelPx <= enterLeftPx(currentStep) - hysteresisPx) {
            currentStep--
        }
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

    /** Types the character selected by a directional corner/quadrant flick on a merged key. */
    data class TypeFlickCharacter(val slot: Int, val text: String) : PressOutcome()

    /** Hands its slide-typing trace to the decoder. */
    object DecodeSwipe : PressOutcome()

    /** Finishes a Backspace scrub by deleting [step] marked word stops (0 restores the caret with nothing deleted). */
    data class CommitBackspaceScrub(val step: Int) : PressOutcome()

    /** System cancelled a Backspace scrub; restores the caret without deleting anything. */
    object CancelBackspaceScrub : PressOutcome()

    /** Types nothing and is reported as a cancelled press. */
    data class Cancel(val reason: PressCancelReason) : PressOutcome()
}

/**
 * What the followed press does when [end] happens with its finger over [keyUnderFinger] (`-1 to -1` when over
 * no key, null when the event did not carry the finger's position).
 *
 * Rollover preserves typing order but cancels a destructive scrub. System cancellation never types.
 */
internal fun PointerGestureState.outcomeAt(end: PressEnd, keyUnderFinger: Pair<Int, Int>?): PressOutcome {
    val released = when (this) {
        PointerGestureState.Idle, is PointerGestureState.SpaceTrackpad -> PressOutcome.None
        is PointerGestureState.KeyPressed -> when {
            end == PressEnd.LIFT && resolvedFlick != null && row >= 0 && !didRepeat -> {
                val r = resolvedFlick!!
                PressOutcome.TypeFlickCharacter(r.slot, r.character)
            }
            else -> when (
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
        }
        is PointerGestureState.SpaceLocked -> PressOutcome.TypeKey
        is PointerGestureState.BackspaceSwipe -> if (didRepeat) PressOutcome.None else PressOutcome.TypeKey
        is PointerGestureState.BackspaceScrub ->
            if (end == PressEnd.LIFT && keyUnderFinger != null) PressOutcome.CommitBackspaceScrub(track.currentStep)
            else PressOutcome.CancelBackspaceScrub
        is PointerGestureState.ArrowFlick -> if (didFlick || didRepeat) PressOutcome.None else PressOutcome.TypeKey
        is PointerGestureState.LongPressPopupActive -> PressOutcome.TypePopupCharacter(selection.selected)
        is PointerGestureState.SwipeActive -> PressOutcome.DecodeSwipe
    }
    if (end != PressEnd.SYSTEM_CANCEL) return released
    return when (released) {
        PressOutcome.None -> PressOutcome.None
        PressOutcome.TypeKey, is PressOutcome.TypeFlickCharacter, is PressOutcome.Cancel ->
            PressOutcome.Cancel(PressCancelReason.SYSTEM_CANCEL)
        is PressOutcome.TypePopupCharacter -> PressOutcome.Cancel(PressCancelReason.SYSTEM_CANCEL_LONG_PRESS)
        PressOutcome.DecodeSwipe -> PressOutcome.Cancel(PressCancelReason.SYSTEM_CANCEL_SWIPE)
        is PressOutcome.CommitBackspaceScrub, PressOutcome.CancelBackspaceScrub -> PressOutcome.CancelBackspaceScrub
    }
}

/**
 * Pure-Kotlin 2D directional flick classifier for 2-, 3-, and 4-letter merged keys.
 *
 * Maps displayed character slots (in [KeyDef.orderedMergedChars] order) to cardinal/quadrant cones
 * while staying strictly inside the original painted keycap so slide-typing, rollover, and the
 * 260 ms long-press popup remain intact:
 * - 2-letter key (`ml`): Left (180°), Right (0°).
 * - 3-letter key (`yuh`, `okp`, `dfb`): Left (180°), Up (270°), Right (0°); Down unassigned.
 * - 4-letter 2x2 key (`qw/er`, `ac/zx`, `ij/gv`): NW (225°), NE (315°), SW (135°), SE (45°).
 */
internal class MergedFlickTracker(
    val slots: List<Char>,
    val uppercase: Boolean,
    val downX: Float,
    val downY: Float,
    val downTimeMs: Long,
    val boxLeft: Float,
    val boxTop: Float,
    val boxRight: Float,
    val boxBottom: Float,
    val touchSlopPx: Float,
) {
    data class FlickResult(
        val slot: Int,
        val character: String,
        val normalizedR: Float,
        val pathLen: Float,
        val peakR: Float,
        val durationMs: Long,
    )

    private val keyW: Float = (boxRight - boxLeft).coerceAtLeast(1f)
    private val keyH: Float = (boxBottom - boxTop).coerceAtLeast(1f)
    private val targetsDeg: FloatArray = slotDirectionsDeg(slots.size)

    private var prevX: Float = downX
    private var prevY: Float = downY

    var pathLen: Float = 0f
        private set

    var peakR: Float = 0f
        private set

    var disqualified: Boolean = targetsDeg.isEmpty() || !inPaintedBox(downX, downY)
        private set

    var previewSlot: Int? = null
        private set

    fun disqualify() {
        disqualified = true
        previewSlot = null
    }

    /**
     * Records one pointer sample (historical or current) in chronological order.
     * Returns true when [previewSlot] changed so the caller can invalidate.
     */
    fun onSample(x: Float, y: Float, ownedByStartKey: Boolean): Boolean {
        val prevPreview = previewSlot
        val stepR = hypot((x - prevX) / keyW, (y - prevY) / keyH)
        pathLen += stepR
        prevX = x
        prevY = y

        val nx = (x - downX) / keyW
        val ny = (y - downY) / keyH
        val r = hypot(nx, ny)
        peakR = max(peakR, r)

        if (!ownedByStartKey || !inPaintedBox(x, y)) {
            disqualified = true
            previewSlot = null
            return prevPreview != null
        }
        if (disqualified) {
            previewSlot = null
            return prevPreview != null
        }

        val pixelDist = hypot(x - downX, y - downY)
        previewSlot = if (
            r >= MIN_NORMALIZED_R &&
            pixelDist >= touchSlopPx &&
            pathLen > 0f &&
            (r / pathLen) >= MIN_STRAIGHTNESS
        ) {
            matchCone(nx, ny)
        } else {
            null
        }
        return previewSlot != prevPreview
    }

    /**
     * Classifies a genuine `PressEnd.LIFT` at ([upX], [upY]) and [upTimeMs].
     * Feeds the final endpoint sample first so quick DOWN-UP gestures with zero MOVE events still work.
     */
    fun classifyLift(
        upX: Float,
        upY: Float,
        upTimeMs: Long,
        ownedByStartKey: Boolean,
    ): FlickResult? {
        onSample(upX, upY, ownedByStartKey)
        if (disqualified) return null
        val dtMs = upTimeMs - downTimeMs
        if (dtMs <= 0L || dtMs > MAX_DURATION_MS) return null
        val nx = (upX - downX) / keyW
        val ny = (upY - downY) / keyH
        val r = hypot(nx, ny)
        if (r < MIN_NORMALIZED_R) return null
        val pixelDist = hypot(upX - downX, upY - downY)
        if (pixelDist < touchSlopPx) return null
        val tSec = dtMs / 1000f
        if (r / tSec < MIN_VELOCITY_NORM_PER_SEC) return null
        if (pathLen <= 0f || (r / pathLen) < MIN_STRAIGHTNESS) return null
        val slot = matchCone(nx, ny) ?: return null
        val ch = slots[slot]
        val text = if (uppercase) ch.uppercaseChar().toString() else ch.lowercaseChar().toString()
        return FlickResult(
            slot = slot,
            character = text,
            normalizedR = r,
            pathLen = pathLen,
            peakR = peakR,
            durationMs = dtMs,
        )
    }

    private fun inPaintedBox(x: Float, y: Float): Boolean =
        x >= boxLeft && x <= boxRight && y >= boxTop && y <= boxBottom

    private fun matchCone(nx: Float, ny: Float): Int? {
        if (nx == 0f && ny == 0f) return null
        var deg = (atan2(ny.toDouble(), nx.toDouble()) * 180.0 / PI).toFloat()
        if (deg < 0f) deg += 360f
        for (i in targetsDeg.indices) {
            val diff = abs(deg - targetsDeg[i])
            val wrapped = min(diff, 360f - diff)
            if (wrapped <= CONE_HALF_DEG) return i
        }
        return null
    }

    companion object {
        const val MAX_DURATION_MS: Long = 220L
        const val MIN_NORMALIZED_R: Float = 0.28f
        const val MIN_VELOCITY_NORM_PER_SEC: Float = 1.5f
        const val MIN_STRAIGHTNESS: Float = 0.82f
        const val CONE_HALF_DEG: Float = 25f

        fun supportsSlotCount(count: Int): Boolean = count in 2..4

        fun slotDirectionsDeg(count: Int): FloatArray = when (count) {
            2 -> floatArrayOf(180f, 0f)
            3 -> floatArrayOf(180f, 270f, 0f)
            4 -> floatArrayOf(225f, 315f, 135f, 45f)
            else -> FloatArray(0)
        }
    }
}
