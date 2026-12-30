package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.R
import com.fuseki.mcpheekeyboard.board.BoardLabels
import com.fuseki.mcpheekeyboard.board.BoardOnScreen
import com.fuseki.mcpheekeyboard.mcphee.ShiftMode
import com.fuseki.mcpheekeyboard.suggest.ContinuationAdvice
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.telemetry.TelemetryIds
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Custom Canvas keyboard view with immediate touch highlight, floating key preview,
 * hold-to-pick alternate characters, hold-to-repeat backspace, and QWERTY slide typing.
 */
class KeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    data class KeyTapMetrics(
        val downTsMs: Long,
        val upTsMs: Long,
        val durationMs: Long,
        val downX: Float,
        val downY: Float,
        /** Where the press ended; null when the event that ended it did not carry this pointer. */
        val upX: Float?,
        val upY: Float?,
        val keyRow: Int? = null,
        val keyCol: Int? = null,
        val keyCenterX: Float? = null,
        val keyCenterY: Float? = null,
        val keyWidthPx: Float? = null,
        val keyHeightPx: Float? = null,
        val mergedChars: String? = null,
        val kbWidthPx: Int? = null,
        val kbHeightPx: Int? = null,
        val eventMonoMs: Long = upTsMs,
        val gestureId: String? = null,
        val pointerId: Int? = null,
        val repeatIndex: Int = 0,
        val rolloverRelease: Boolean = false,
        val touchAngleRad: Float? = null,
        val touchMajorPx: Float? = null,
        val touchMinorPx: Float? = null,
        val touchPressure: Float? = null,
        val adaptedActive: Boolean = false,
        val layerBefore: String? = null,
        /**
         * The painted letter-layout revision ([KeyboardLayout.geometryId]) this press's canonical
         * coordinates were mapped in, taken when they were; null when no letter layout was painted.
         * A key that switches layers is handled after these metrics, so the layer it opens must not
         * name this press's geometry.
         */
        val geometryId: String? = null,
        /**
         * Whether the finger went down on another key and slid onto the one recorded here, so that
         * [downX]/[downY] is not where this key was touched; null when no key is recorded.
         */
        val keyChanged: Boolean? = null,
    )

    /**
     * A key press that ended without typing anything. [metrics] runs from touch-down to the
     * cancel: its up fields are the point and time the press was cancelled (the first sample off
     * the key, the lift, the other finger's touch-down, or the system cancel).
     */
    data class KeyPressCancel(
        val reason: KeyboardHitTester.PressCancelReason,
        /** The key the press would have typed; 0 for a slide-typing trace. */
        val keyCode: Int,
        val keyLabel: String,
        /** The key under the cancel point; null when that point is over no key or unknown. */
        val targetKeyCode: Int?,
        val metrics: KeyTapMetrics,
    )

    interface KeyboardActionListener {
        fun onKeyPress(
            keyCode: Int,
            keyLabel: String,
            canonicalTap: SwipePoint? = null,
            tapMetrics: KeyTapMetrics? = null,
        )
        fun onKeyLongPressCommit(
            charText: String,
            canonicalTap: SwipePoint? = null,
            tapMetrics: KeyTapMetrics? = null,
        )
        fun onKeyFlickCommit(
            charText: String,
            slot: Int,
            canonicalTap: SwipePoint? = null,
            tapMetrics: KeyTapMetrics? = null,
        ) {}
        fun onContinuationTransfer(
            originalKeyCode: Int,
            finalKeyCode: Int,
            exactLongerCount: Int,
            modeId: String,
        ) {}
        fun onSwipeGesture(
            points: List<SwipePoint>,
            pointTimesMs: List<Long> = emptyList(),
            tapMetrics: KeyTapMetrics? = null,
        )
        fun onCursorStep(deltaChars: Int, tapMetrics: KeyTapMetrics? = null)
        /** Begins a horizontal Backspace scrub; returns the number of backward word stops available. */
        fun onBackspaceScrubStart(): Int
        /** Updates the live selection preview to [step] backward word stops (`0` restores the caret). */
        fun onBackspaceScrubStep(step: Int)
        /** Commits a Backspace scrub at [step] (`0` restores the caret without deleting anything). */
        fun onBackspaceScrubCommit(step: Int, tapMetrics: KeyTapMetrics? = null)
        /** Cancels an active Backspace scrub after system cancellation or detach without deleting text. */
        fun onBackspaceScrubCancel()
        /** After its press the finger stays on Shift while others type, and when it leaves. */
        fun onShiftHeld(held: Boolean)
        fun onKeyPressCancelled(cancel: KeyPressCancel)
    }

    private var listener: KeyboardActionListener? = null

    var currentLayout: KeyboardLayout = KeyboardLayout.QWERTY
        private set
    private var qwertyDesign: PrefsStore.QwertyDesign = PrefsStore.QwertyDesign.COMPACT_16_ASTRA
    private var shiftMode: ShiftMode = ShiftMode.OFF
    private var shiftManuallyActive: Boolean = false
    private var shiftUpLevelsArrows: Boolean = false
    private var shiftUpLevelsDelete: Boolean = false
    private var includeNumberRow: Boolean = false
    private var alphabeticalWithinKey: Boolean = false
    private var spreadKeyLetters: Boolean = false
    private var vowelAccentEnabled: Boolean = false
    private var muteRareLetters: Boolean = false
    private var alwaysUppercaseKeys: Boolean = false
    private var centerDotEnabled: Boolean = false
    private var uniformBoardLetterTextSizePx: Float = 0f
    private var heightScale: Float = 1.0f
    private var hapticsEnabled: Boolean = true
    private var slideTypingEnabled: Boolean = true
    private var cornerFlickEnabled: Boolean = true
    private var continuationCueMode: PrefsStore.ContinuationCueMode = PrefsStore.ContinuationCueMode.FADE
    private var continuationAdvice: ContinuationAdvice? = null
    private var liveContinuationSnapshot: ContinuationGeometry.Snapshot? = null
    private var frozenPressContinuation: ContinuationGeometry.Snapshot? = null
    private val touchSlopPx: Float by lazy { ViewConfiguration.get(context).scaledTouchSlop.toFloat() }
    private val continuationPaintRect = RectF()
    private val flickTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var enterLabel: String = "\u21b5"
    private var touchAdaptMode: PrefsStore.TouchAdaptMode = PrefsStore.TouchAdaptMode.OFF
    private var touchCalibration: TouchCalibration.Profile = TouchCalibration.EMPTY

    private var keyDefs: List<List<KeyDef>> = KeyboardLayout.QWERTY.getRows(false, qwertyDesign)
    private var baseKeyRects: MutableList<MutableList<RectF>> = mutableListOf()
    private var keyRects: MutableList<MutableList<RectF>> = mutableListOf()
    private var keyHitBoxes: List<List<KeyHitBox>> = emptyList()
    /** The letter keys with the borders that presses follow. Null in the Standard setting and off the letter layouts: the painted keys count. */
    private var letterBoard: LetterBoard? = null

    /** A custom board without rows, laid out across the view width; null for built-in row layouts and non-QWERTY layers. */
    private var freeBoardOnScreen: BoardOnScreen? = null

    /** Label centers and scales for every key on a free board; empty for built-in row layouts. */
    private var freeBoardLabelPlaces: Map<Pair<Int, Int>, LabelPlace> = emptyMap()

    /** The letter keys as drawn where their borders are, in the settings that show them. */
    private var drawnCells: Map<Pair<Int, Int>, KeyCell> = emptyMap()
    private var cellPaths: Map<Pair<Int, Int>, Path> = emptyMap()

    /** Where the letters stand on these keys; null if none is drawn so. */
    private var drawnLabels: KeyLabels? = null
    private var coordMapper: CanonicalKeyMapper? = null

    /**
     * The painted letter-layout revision ([KeyboardLayout.geometryId]) canonical coordinates are
     * mapped in now; null when no letter layout is painted, so presses have no canonical coordinates.
     */
    private var canonicalGeometryId: String? = null
    private var extraBottomTouchPadPx: Int = 0

    private var gestureState: PointerGestureState = PointerGestureState.Idle
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID

    /** The finger still on Shift after another one landed and so ended its press. */
    private var heldShiftPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var lastX: Float = 0f
    private var lastY: Float = 0f
    private var inActiveTapWord: Boolean = false
    private val swipePointsX = ArrayList<Float>(128)
    private val swipePointsY = ArrayList<Float>(128)
    private val swipePointTimesMs = ArrayList<Long>(128)

    private val pressedRow: Int
        get() = when (val st = gestureState) {
            is PointerGestureState.KeyPressed -> st.row
            is PointerGestureState.SpaceLocked -> st.row
            is PointerGestureState.BackspaceSwipe -> st.row
            is PointerGestureState.ArrowFlick -> st.row
            else -> -1
        }

    private val pressedCol: Int
        get() = when (val st = gestureState) {
            is PointerGestureState.KeyPressed -> st.col
            is PointerGestureState.SpaceLocked -> st.col
            is PointerGestureState.BackspaceSwipe -> st.col
            is PointerGestureState.ArrowFlick -> st.col
            else -> -1
        }

    private var longPressRunnable: Runnable? = null
    private var deleteRepeatRunnable: Runnable? = null

    private var previewOverlay: TextView? = null

    private var longPressPopup: PopupWindow? = null
    private var longPressCells: List<TextView> = emptyList()

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.DEFAULT
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val swipeTrailColor = ContextCompat.getColor(context, R.color.swipe_trail)
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = swipeTrailColor
    }

    private val keyboardBgColor = ContextCompat.getColor(context, R.color.keyboard_background)
    private val keyBgColor = ContextCompat.getColor(context, R.color.key_background)
    private val keyPressedBgColor = ContextCompat.getColor(context, R.color.key_background_pressed)
    private val specialBgColor = ContextCompat.getColor(context, R.color.key_special_background)
    private val actionBgColor = ContextCompat.getColor(context, R.color.key_action_background)
    private val shiftActiveBgColor = ContextCompat.getColor(context, R.color.key_shift_active)
    private val shiftOneShotBgColor = ContextCompat.getColor(context, R.color.clip_item_pinned)
    private val continuationLiveBgColor = ContextCompat.getColor(context, R.color.key_continuation_live_bg)
    private val continuationLiveBorderColor = ContextCompat.getColor(context, R.color.key_continuation_live_border)
    private val keyTextColor = ContextCompat.getColor(context, R.color.key_text)
    private val keyTextOnAccent = ContextCompat.getColor(context, R.color.text_on_accent)
    private val glyphBounds = Rect()
    private val keyHintColor = ContextCompat.getColor(context, R.color.key_text_secondary)
    private val keyVowelTextColor = actionBgColor
    private val keyRareTextColor = ContextCompat.getColor(context, R.color.text_hint)
    private val keyBorderColor = ContextCompat.getColor(context, R.color.key_border)
    private val keyShadowColor = ContextCompat.getColor(context, R.color.key_shadow)
    private val popupBgColor = ContextCompat.getColor(context, R.color.key_popup_background)
    private val density = resources.displayMetrics.density
    private val keyShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = keyShadowColor
    }
    private val keyShadowRect = RectF()
    private val scrubTrackRect = RectF()
    private val scrubFillRect = RectF()
    private val scrubThumbRect = RectF()
    private val scrubTrackPath = Path()
    private val scrubTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val iconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.9f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val iconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val iconPath = Path()
    private val keyBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = keyBorderColor
    }
    private val adaptedBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.15f * density
        strokeJoin = Paint.Join.ROUND
        color = swipeTrailColor
        alpha = 95
    }
    private val continuationLiveBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeJoin = Paint.Join.ROUND
        color = continuationLiveBorderColor
        alpha = 195
    }
    private val centroidDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = swipeTrailColor
        alpha = 52
    }
    private var staticKeysBitmap: Bitmap? = null
    private var staticKeysCanvas: Canvas? = null
    private var staticBitmapDirty: Boolean = true

    private val baseKeyHeight = resources.getDimension(R.dimen.key_height)
    private val keyMarginH = resources.getDimension(R.dimen.key_margin_h)
    private val bottomRowMarginH = BOTTOM_ROW_MARGIN_H_DP * density
    private val keyMarginV = resources.getDimension(R.dimen.key_margin_v)
    private val keyCornerRadius = resources.getDimension(R.dimen.key_corner_radius)
    private val keyTextSize = resources.getDimension(R.dimen.key_text_size)
    private val keyTextSizeSmall = resources.getDimension(R.dimen.key_text_size_small)
    private val keyHintSize = resources.getDimension(R.dimen.key_hint_size)

    init {
        hintPaint.textSize = keyHintSize
        hintPaint.color = keyHintColor
        isClickable = true
        isFocusable = false
    }

    fun setKeyboardActionListener(listener: KeyboardActionListener) {
        this.listener = listener
    }

    fun setLayout(layout: KeyboardLayout) {
        currentLayout = layout
        if (layout != KeyboardLayout.QWERTY) {
            continuationAdvice = null
            liveContinuationSnapshot = null
        }
        refreshRows()
    }

    fun setQwertyDesign(design: PrefsStore.QwertyDesign) {
        if (qwertyDesign == design) return
        qwertyDesign = design
        continuationAdvice = null
        liveContinuationSnapshot = null
        if (currentLayout == KeyboardLayout.QWERTY) {
            refreshRows()
        }
    }

    fun setNumberRowEnabled(enabled: Boolean) {
        if (includeNumberRow == enabled) return
        includeNumberRow = enabled
        refreshRows()
    }

    fun setAlphabeticalWithinKey(enabled: Boolean) {
        if (alphabeticalWithinKey == enabled) return
        alphabeticalWithinKey = enabled
        recomputeUniformBoardLetterSize()
        staticBitmapDirty = true
        invalidate()
    }

    fun setSpreadKeyLetters(enabled: Boolean) {
        if (spreadKeyLetters == enabled) return
        spreadKeyLetters = enabled
        recomputeUniformBoardLetterSize()
        staticBitmapDirty = true
        invalidate()
    }

    fun setVowelAccentEnabled(enabled: Boolean) {
        if (vowelAccentEnabled == enabled) return
        vowelAccentEnabled = enabled
        staticBitmapDirty = true
        invalidate()
    }

    fun setMuteRareLetters(enabled: Boolean) {
        if (muteRareLetters == enabled) return
        muteRareLetters = enabled
        staticBitmapDirty = true
        invalidate()
    }

    fun setAlwaysUppercaseKeys(enabled: Boolean) {
        if (alwaysUppercaseKeys == enabled) return
        alwaysUppercaseKeys = enabled
        staticBitmapDirty = true
        invalidate()
    }

    fun setCenterDotEnabled(enabled: Boolean) {
        if (centerDotEnabled == enabled) return
        centerDotEnabled = enabled
        staticBitmapDirty = true
        invalidate()
    }

    fun setShiftUpLeveling(arrows: Boolean, delete: Boolean) {
        if (shiftUpLevelsArrows == arrows && shiftUpLevelsDelete == delete) return
        shiftUpLevelsArrows = arrows
        shiftUpLevelsDelete = delete
        staticBitmapDirty = true
        invalidate()
    }

    fun setHeightScale(scale: Float) {
        if (heightScale == scale) return
        heightScale = scale
        staticBitmapDirty = true
        requestLayout()
        invalidate()
    }

    fun setHapticsEnabled(enabled: Boolean) {
        hapticsEnabled = enabled
    }

    fun setSlideTypingEnabled(enabled: Boolean) {
        if (slideTypingEnabled == enabled) return
        slideTypingEnabled = enabled
        val st = gestureState
        if (!enabled && (st is PointerGestureState.SwipeActive || (st is PointerGestureState.KeyPressed && st.swipeEligible))) {
            clearTouchState()
        }
    }

    fun setCornerFlickEnabled(enabled: Boolean) {
        if (cornerFlickEnabled == enabled) return
        cornerFlickEnabled = enabled
        staticBitmapDirty = true
        invalidate()
    }

    fun setContinuationCueMode(mode: PrefsStore.ContinuationCueMode) {
        if (continuationCueMode == mode) return
        continuationCueMode = mode
        rebuildContinuationSnapshot()
    }

    /** Updates live prefix-continuation advice; never mutates an in-flight pointer's frozen snapshot. */
    fun setContinuationAdvice(advice: ContinuationAdvice?) {
        if (continuationAdvice == advice) return
        continuationAdvice = advice
        rebuildContinuationSnapshot()
    }

    private fun rebuildContinuationSnapshot() {
        val adv = continuationAdvice
        val next = if (
            currentLayout == KeyboardLayout.QWERTY &&
            adv != null &&
            adv.hasCue &&
            continuationCueMode != PrefsStore.ContinuationCueMode.OFF &&
            keyHitBoxes.isNotEmpty()
        ) {
            ContinuationGeometry.build(
                keyDefs = keyDefs,
                baseBoxes = keyHitBoxes,
                geometry = KeyboardLayout.computeKeyGeometry(qwertyDesign),
                advice = adv,
                mode = continuationCueMode,
                density = density,
                gapX = keyMarginH,
                gapY = keyMarginV,
                allowExpansion = freeBoardOnScreen == null && letterBoard == null,
            )
        } else {
            null
        }
        if (next != liveContinuationSnapshot) {
            liveContinuationSnapshot = next
            staticBitmapDirty = true
            invalidate()
        }
    }

    fun setInActiveTapWord(active: Boolean) {
        inActiveTapWord = active
    }

    fun setShiftMode(mode: ShiftMode, manuallyShifted: Boolean = mode != ShiftMode.OFF) {
        if (shiftMode == mode && shiftManuallyActive == manuallyShifted) return
        shiftMode = mode
        shiftManuallyActive = manuallyShifted
        staticBitmapDirty = true
        invalidate()
    }

    private var selectMode = false

    fun setSelectMode(on: Boolean) {
        if (selectMode == on) return
        selectMode = on
        staticBitmapDirty = true
        invalidate()
    }

    fun setEnterLabel(label: String) {
        if (enterLabel == label) return
        enterLabel = label
        staticBitmapDirty = true
        invalidate()
    }

    fun setTouchAdaptation(mode: PrefsStore.TouchAdaptMode, profile: TouchCalibration.Profile) {
        if (touchAdaptMode == mode && touchCalibration == profile) return
        touchAdaptMode = mode
        touchCalibration = profile
        if (width > 0) {
            calculateKeyPositions()
        } else {
            staticBitmapDirty = true
        }
        invalidate()
    }

    fun setExtraBottomTouchPaddingPx(px: Int) {
        val coerced = px.coerceAtLeast(0)
        if (extraBottomTouchPadPx == coerced) return
        extraBottomTouchPadPx = coerced
        if (width > 0) {
            calculateKeyPositions()
        } else {
            staticBitmapDirty = true
        }
        requestLayout()
        invalidate()
    }

    fun attachPreviewOverlay(view: TextView) {
        previewOverlay = view
        view.visibility = View.INVISIBLE
    }

    fun releaseCachedBitmap() {
        staticKeysBitmap?.recycle()
        staticKeysBitmap = null
        staticKeysCanvas = null
        staticBitmapDirty = true
    }

    private fun bottomRowExtraPaintPx(): Float =
        min(BOTTOM_ROW_EXTRA_PAINT_DP * density, extraBottomTouchPadPx.toFloat()).coerceAtLeast(0f)

    private fun rowHeightPx(rowIndex: Int, rowCount: Int, scaledKeyH: Float): Float {
        val row = keyDefs.getOrNull(rowIndex).orEmpty()
        val isLastRow = rowIndex == rowCount - 1
        val design = qwertyDesign.takeIf { currentLayout == KeyboardLayout.QWERTY }
        val scaled = scaledKeyH * KeyboardLayout.rowHeightScale(design, row, isLastRow)
        return if (isLastRow) scaled + bottomRowExtraPaintPx() else scaled
    }

    fun currentKeyboardHeightPx(): Int {
        val freeBoard = qwertyDesign.board.takeIf { currentLayout == KeyboardLayout.QWERTY }
        if (freeBoard != null) {
            val pitch = baseKeyHeight * heightScale + keyMarginV
            val digits = if (includeNumberRow) 1.0 else 0.0
            return ((digits + freeBoard.height) * pitch + extraBottomTouchPadPx).roundToInt()
        }
        val scaledKeyH = baseKeyHeight * heightScale
        val rowCount = keyDefs.size
        val topPad = keyMarginV * 0.72f
        val bottomPad = keyMarginV * 0.72f
        var total = topPad + bottomPad
        for (i in 0 until rowCount) {
            total += rowHeightPx(i, rowCount, scaledKeyH)
            if (i < rowCount - 1) total += keyMarginV
        }
        val remainingBottomPad = (extraBottomTouchPadPx - bottomRowExtraPaintPx().toInt()).coerceAtLeast(0)
        return total.toInt() + remainingBottomPad
    }

    private fun refreshRows() {
        keyDefs = currentLayout.getRows(includeNumberRow, qwertyDesign)
        staticBitmapDirty = true
        clearTouchState()
        requestLayout()
        if (width > 0) {
            calculateKeyPositions()
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, currentKeyboardHeightPx())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (gestureState is PointerGestureState.BackspaceScrub) clearTouchState()
        calculateKeyPositions()
    }

    private fun calculateKeyPositions() {
        keyRects.clear()
        baseKeyRects.clear()
        val totalWidth = width.toFloat()
        if (totalWidth <= 0f) {
            keyHitBoxes = emptyList()
            coordMapper = null
            canonicalGeometryId = null
            letterBoard = null
            freeBoardOnScreen = null
            freeBoardLabelPlaces = emptyMap()
            drawnCells = emptyMap()
            cellPaths = emptyMap()
            drawnLabels = null
            return
        }

        val freeBoard = qwertyDesign.board.takeIf { currentLayout == KeyboardLayout.QWERTY }
        if (freeBoard != null) {
            val pitch = baseKeyHeight * heightScale + keyMarginV
            val onScreen = BoardOnScreen(
                board = freeBoard,
                rows = keyDefs,
                setting = touchAdaptMode,
                learned = touchCalibration.aims,
                width = totalWidth,
                keyHeight = pitch,
                gapAcross = keyMarginH,
                gapDown = keyMarginV,
            )
            if (!onScreen.pressed.borders.middlesHold) {
                Log.e(TAG, "KEY_BORDERS_CROSS_A_PAINTED_MIDDLE design=${qwertyDesign.chipCode} presses=${touchCalibration.presses}")
            } else if (onScreen.pressed.borders.lifted > 0) {
                Log.w(TAG, "KEY_BORDERS_HELD_OFF_PAINTED_MIDDLES design=${qwertyDesign.chipCode} keys=${onScreen.pressed.borders.lifted}")
            }
            freeBoardOnScreen = onScreen
            letterBoard = null
            coordMapper = CanonicalKeyMapper.of(onScreen.pressed)
            canonicalGeometryId = KeyboardLayout.geometryId(qwertyDesign)
            drawnCells = onScreen.drawn
            cellPaths = drawnCells.mapValues { (_, cell) -> cell.outline(keyCornerRadius) }
            val freeHitBoxes = keyDefs.mapIndexed { r, row ->
                val rectRow = MutableList(row.size) { RectF() }
                val baseRow = MutableList(row.size) { RectF() }
                val hitRow = row.mapIndexed { c, kd ->
                    val cell = drawnCells[r to c]
                    val left = cell?.left ?: 0f
                    val top = cell?.top ?: 0f
                    val right = cell?.right ?: 0f
                    val bottom = cell?.bottom ?: 0f
                    rectRow[c].set(left, top, right, bottom)
                    baseRow[c].set(left, top, right, bottom)
                    KeyHitBox(
                        left = left,
                        top = top,
                        right = right,
                        bottom = bottom,
                        isSpacer = kd.isSpacer,
                    )
                }
                keyRects.add(rectRow)
                baseKeyRects.add(baseRow)
                hitRow
            }
            keyHitBoxes = freeHitBoxes
            computeFreeBoardLabels()
            rebuildContinuationSnapshot()
            staticBitmapDirty = true
            return
        }

        freeBoardOnScreen = null
        freeBoardLabelPlaces = emptyMap()
        val scaledKeyH = baseKeyHeight * heightScale
        val hitBoxes = KeyboardHitTester.paintRows(
            rows = keyDefs,
            heights = keyDefs.indices.map { rowHeightPx(it, keyDefs.size, scaledKeyH) },
            width = totalWidth,
            gapX = keyMarginH,
            lastRowGapX = bottomRowMarginH,
            gapY = keyMarginV,
        )
        for (row in hitBoxes) {
            baseKeyRects.add(row.mapTo(mutableListOf()) { RectF(it.left, it.top, it.right, it.bottom) })
            keyRects.add(row.mapTo(mutableListOf()) { RectF(it.left, it.top, it.right, it.bottom) })
        }
        keyHitBoxes = hitBoxes

        // Canonical coordinates always come from the painted keys, so what is learned from presses never moves its own measure.
        val mapper = if (currentLayout == KeyboardLayout.QWERTY) {
            CanonicalKeyMapper.build(qwertyDesign, keyDefs, hitBoxes, totalWidth, keyMarginV)
        } else {
            null
        }
        coordMapper = mapper
        canonicalGeometryId = if (mapper != null) KeyboardLayout.geometryId(qwertyDesign) else null

        val board = if (mapper != null && touchAdaptMode != PrefsStore.TouchAdaptMode.OFF) {
            LetterBoard(
                rows = keyDefs,
                boxes = hitBoxes,
                geometry = KeyboardLayout.computeKeyGeometry(qwertyDesign),
                unitW = mapper.unitW,
                unitH = mapper.unitH,
                aims = touchCalibration.aims,
                width = totalWidth,
                gapX = keyMarginH,
                gapY = keyMarginV,
            )
        } else {
            null
        }
        if (board != null && !board.borders.middlesHold) {
            Log.e(TAG, "KEY_BORDERS_CROSS_A_PAINTED_MIDDLE design=${qwertyDesign.chipCode} presses=${touchCalibration.presses}")
        } else if (board != null && board.borders.lifted > 0) {
            Log.w(TAG, "KEY_BORDERS_HELD_OFF_PAINTED_MIDDLES design=${qwertyDesign.chipCode} keys=${board.borders.lifted}")
        }
        letterBoard = board

        // What is drawn is what is hit: in these settings each key has the shape that its borders give it.
        val showsBorders = touchAdaptMode == PrefsStore.TouchAdaptMode.VISIBLE || touchAdaptMode == PrefsStore.TouchAdaptMode.DIAGNOSTIC
        drawnCells = if (board != null && showsBorders) board.cells() else emptyMap()
        cellPaths = drawnCells.mapValues { (_, cell) -> outlineOf(cell) }
        for ((place, cell) in drawnCells) keyRects[place.first][place.second].set(cell.left, cell.top, cell.right, cell.bottom)
        recomputeUniformBoardLetterSize()
        rebuildContinuationSnapshot()
        staticBitmapDirty = true
    }

    /**
     * Computes ONE uniform font size shared by every letter key across the entire board so single
     * letters, 2-letter keys, 3-letter keys, and 2-line superkeys all render at identical glyph size
     * with zero horizontal clipping in either lowercase or Shift/uppercase. The painted keys give this size; [KeyLabels] then
     * finds the places on the keys drawn within their borders.
     */
    private fun recomputeUniformBoardLetterSize() {
        if (freeBoardOnScreen != null) {
            computeFreeBoardLabels()
            return
        }
        var minW = Float.POSITIVE_INFINITY
        var minH = Float.POSITIVE_INFINITY
        var hasTwoLine = false
        for (r in keyDefs.indices) {
            val row = keyDefs[r]
            val baseRow = baseKeyRects.getOrNull(r) ?: continue
            for (c in row.indices) {
                val kd = row[c]
                if (!kd.isLetterKey) continue
                val base = baseRow.getOrNull(c) ?: continue
                if (base.width() < minW) minW = base.width()
                if (base.height() < minH) minH = base.height()
                if (kd.mergedChars.length >= 4) hasTwoLine = true
            }
        }
        if (!minW.isFinite() || !minH.isFinite()) {
            uniformBoardLetterTextSizePx = keyTextSize
            drawnLabels = null
            return
        }
        var sz = KeyboardHitTester.resolveBoardLetterCeilingPx(
            minLetterWidthPx = minW,
            minLetterHeightPx = minH,
            baseTextSizePx = keyTextSize,
            hasTwoLineKeys = hasTwoLine,
        )
        textPaint.isFakeBoldText = false
        val hPad = 6f * density
        for (r in keyDefs.indices) {
            val row = keyDefs[r]
            val baseRow = baseKeyRects.getOrNull(r) ?: continue
            for (c in row.indices) {
                val kd = row[c]
                if (!kd.isLetterKey) continue
                val base = baseRow.getOrNull(c) ?: continue
                val fitW = base.width()
                val maxLabelW = (fitW - hPad).coerceAtLeast(12f * density)
                textPaint.textSize = sz
                if (kd.mergedChars.length >= 2) {
                    val (topL, botL) = KeyboardHitTester.formatMergedKeyLines(
                        kd.orderedMergedChars(alphabeticalWithinKey),
                        uppercase = true,
                    )
                    if (spreadKeyLetters) {
                        textPaint.letterSpacing = 0f
                        for (line in listOfNotNull(topL, botL)) {
                            if (line.length >= 2) {
                                val slotMaxW = ((fitW * 0.78f) / line.length.toFloat()) * 0.88f
                                var widestChar = 0f
                                for (i in line.indices) {
                                    val cw = textPaint.measureText(line, i, i + 1)
                                    if (cw > widestChar) widestChar = cw
                                }
                                if (widestChar > slotMaxW && widestChar > 0f && slotMaxW > 0f) {
                                    sz *= slotMaxW / widestChar
                                    textPaint.textSize = sz
                                }
                            }
                            val lineW = textPaint.measureText(line)
                            if (lineW > maxLabelW && lineW > 0f) {
                                sz *= maxLabelW / lineW
                                textPaint.textSize = sz
                            }
                        }
                    } else {
                        textPaint.letterSpacing = MERGED_LETTER_SPACING
                        val widest = if (botL != null) max(textPaint.measureText(topL), textPaint.measureText(botL))
                        else textPaint.measureText(topL)
                        if (widest > maxLabelW && widest > 0f) {
                            sz *= maxLabelW / widest
                        }
                    }
                } else {
                    textPaint.letterSpacing = 0f
                    val widest = textPaint.measureText(kd.label.uppercase())
                    if (widest > maxLabelW && widest > 0f) {
                        sz *= maxLabelW / widest
                    }
                }
            }
        }
        textPaint.letterSpacing = 0f
        val paintedSize = sz.coerceAtLeast(10f * density)
        textPaint.textSize = paintedSize
        val labels = if (drawnCells.isEmpty()) null else KeyLabels(
            cells = drawnCells,
            labels = drawnCells.mapValues { (place, _) ->
                val painted = baseKeyRects[place.first][place.second]
                KeyLabels.Label(KeyCell.Point(painted.centerX(), painted.centerY()), inkOf(keyDefs[place.first][place.second], painted))
            },
            paintedSize = paintedSize,
            density = density,
        )
        drawnLabels = labels
        uniformBoardLetterTextSizePx = if (labels == null) paintedSize else paintedSize * labels.scale
    }

    /**
     * How far the letters of [keyDef] reach from their middle, as [drawKey] draws them on its [painted] key at the size set in
     * [textPaint]. Small and capital letters count alike, so that Shift does not move them.
     */
    private fun inkOf(keyDef: KeyDef, painted: RectF): KeyCell.Ink {
        val letters = if (keyDef.mergedChars.isEmpty()) keyDef.label else keyDef.orderedMergedChars(alphabeticalWithinKey)
        val baseline = -(textPaint.descent() + textPaint.ascent()) / 2f
        val ink = RectF()
        val outline = Path()
        val bounds = RectF()
        fun add(text: String, x: Float, y: Float) {
            textPaint.getTextPath(text, 0, text.length, x, y, outline)
            outline.computeBounds(bounds, true)
            ink.union(bounds)
        }
        for (uppercase in listOf(false, true)) {
            val (topLine, botLine) = KeyboardHitTester.formatMergedKeyLines(letters, uppercase)
            val lineOffset = if (botLine == null) 0f else
                KeyboardHitTester.resolveTwoLineHalfOffsetPx(painted.height(), textPaint.textSize, spreadKeyLetters)
            for ((line, y) in listOf(topLine to baseline - lineOffset, botLine to baseline + lineOffset)) {
                if (line == null) continue
                if (spreadKeyLetters && line.length >= 2) {
                    textPaint.letterSpacing = 0f
                    val xs = KeyboardHitTester.resolveSpreadCharCentersX(0f, painted.width(), line.length, textPaint.textSize)
                    for (i in line.indices) add(line[i].toString(), xs[i], y)
                } else {
                    textPaint.letterSpacing = if (line.length >= 2) MERGED_LETTER_SPACING else 0f
                    add(line, 0f, y)
                }
            }
        }
        textPaint.letterSpacing = 0f
        return KeyCell.Ink(ink.left, ink.top, ink.right, ink.bottom)
    }

    /** Computes centered polygon label placements and uniform letter text scale for a free-form board. */
    private fun computeFreeBoardLabels() {
        drawnLabels = null
        val cells = drawnCells
        if (cells.isEmpty()) {
            freeBoardLabelPlaces = emptyMap()
            uniformBoardLetterTextSizePx = keyTextSize
            return
        }
        val baseSize = keyTextSize
        val air = 3.5f * density
        val smallest = (10f * density / baseSize).coerceIn(0.25f, 0.8f)
        val letterInks = LinkedHashMap<Pair<Int, Int>, List<KeyCell.Ink>>()
        val places = HashMap<Pair<Int, Int>, LabelPlace>(cells.size)

        textPaint.isFakeBoldText = false
        textPaint.letterSpacing = 0f
        textPaint.textSize = baseSize
        for ((place, cell) in cells) {
            val kd = keyDefs.getOrNull(place.first)?.getOrNull(place.second) ?: continue
            val rect = baseKeyRects.getOrNull(place.first)?.getOrNull(place.second)
                ?: RectF(cell.left, cell.top, cell.right, cell.bottom)
            if (kd.isLetterKey) {
                textPaint.textSize = baseSize
                letterInks[place] = listOf(inkOf(kd, rect))
            } else {
                val ink = nonLetterInkOf(kd, rect)
                places[place] = BoardLabels.ofOne(cell, ink, air, smallest)
            }
        }
        if (letterInks.isNotEmpty()) {
            val letterPlaces = BoardLabels.ofLetters(cells, letterInks, air, smallest)
            places.putAll(letterPlaces)
            val sharedScale = letterPlaces.values.first().scale
            uniformBoardLetterTextSizePx = (baseSize * sharedScale).coerceAtLeast(10f * density)
        } else {
            uniformBoardLetterTextSizePx = baseSize
        }
        freeBoardLabelPlaces = places
    }

    private fun nonLetterInkOf(keyDef: KeyDef, rect: RectF): KeyCell.Ink {
        if (keyDef.code == KeyCode.SHIFT || keyDef.code == KeyCode.DELETE || (keyDef.code == KeyCode.ENTER && enterLabel == "\u21b5")) {
            val halfW = 10f * density
            val halfH = 9f * density
            return KeyCell.Ink(-halfW, -halfH, halfW, halfH)
        }
        val displayLabel = displayLabelFor(keyDef)
        if (displayLabel.isEmpty()) return KeyCell.Ink(-4f * density, -4f * density, 4f * density, 4f * density)
        textPaint.letterSpacing = 0f
        textPaint.isFakeBoldText = keyDef.code == KeyCode.ENTER || keyDef.code == KeyCode.SYMBOLS || keyDef.code == KeyCode.LETTERS
        textPaint.textSize = if (!keyDef.isSpecial && displayLabel.length == 1) {
            keyTextSize
        } else {
            KeyboardHitTester.resolveSpecialKeyTextSizePx(
                keyHeightPx = rect.height().coerceAtLeast(32f * density),
                smallTextSizePx = keyTextSizeSmall,
                labelLength = displayLabel.length,
            )
        }
        val w = textPaint.measureText(displayLabel) * 0.5f
        val h = (textPaint.descent() - textPaint.ascent()) * 0.5f
        textPaint.isFakeBoldText = false
        return KeyCell.Ink(-w, -h, w, h)
    }

    private fun outlineOf(cell: KeyCell): Path = cell.outline(keyCornerRadius)

    private fun ensureStaticKeysBitmap(): Bitmap? {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return null
        var bmp = staticKeysBitmap
        if (bmp == null || bmp.isRecycled || bmp.width != w || bmp.height != h) {
            bmp?.recycle()
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            staticKeysBitmap = bmp
            staticKeysCanvas = Canvas(bmp)
            staticBitmapDirty = true
        }
        if (staticBitmapDirty) {
            val c = staticKeysCanvas ?: Canvas(bmp).also { staticKeysCanvas = it }
            c.drawColor(keyboardBgColor)
            for ((rowIndex, row) in keyDefs.withIndex()) {
                val rectRow = keyRects.getOrNull(rowIndex) ?: continue
                for ((colIndex, keyDef) in row.withIndex()) {
                    if (keyDef.isSpacer) continue
                    val rect = rectRow.getOrNull(colIndex) ?: continue
                    drawKey(c, rowIndex, colIndex, rect, keyDef, isPressed = false)
                }
            }
            staticBitmapDirty = false
        }
        return bmp
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = ensureStaticKeysBitmap()
        if (bmp != null) {
            canvas.drawBitmap(bmp, 0f, 0f, null)
            if (pressedRow >= 0 && pressedCol >= 0) {
                val keyDef = keyDefs.getOrNull(pressedRow)?.getOrNull(pressedCol)
                val rect = keyRects.getOrNull(pressedRow)?.getOrNull(pressedCol)
                if (keyDef != null && !keyDef.isSpacer && rect != null) {
                    drawKey(canvas, pressedRow, pressedCol, rect, keyDef, isPressed = true)
                }
            }
        } else {
            canvas.drawColor(keyboardBgColor)
            for ((rowIndex, row) in keyDefs.withIndex()) {
                val rectRow = keyRects.getOrNull(rowIndex) ?: continue
                for ((colIndex, keyDef) in row.withIndex()) {
                    if (keyDef.isSpacer) continue
                    val rect = rectRow.getOrNull(colIndex) ?: continue
                    val isPressed = rowIndex == pressedRow && colIndex == pressedCol
                    drawKey(canvas, rowIndex, colIndex, rect, keyDef, isPressed)
                }
            }
        }

        if (gestureState is PointerGestureState.SwipeActive && swipePointsX.size >= 2) {
            drawSwipeTrail(canvas)
        }
        val scrub = gestureState as? PointerGestureState.BackspaceScrub
        if (scrub != null) {
            drawBackspaceScrubTrack(canvas, scrub)
        }
    }

    private fun drawKey(canvas: Canvas, rowIndex: Int, colIndex: Int, rect: RectF, keyDef: KeyDef, isPressed: Boolean) {
        val isShiftOneShot = !isPressed && keyDef.code == KeyCode.SHIFT && shiftMode == ShiftMode.SHIFTED
        val isAccentKey = !isPressed &&
            (keyDef.code == KeyCode.ENTER ||
                (keyDef.code == KeyCode.SHIFT && shiftMode == ShiftMode.CAPS_LOCK) ||
                (keyDef.code == KeyCode.SELECT_TOGGLE && selectMode))
        val gridKey = rowIndex to colIndex
        val cell = drawnCells[gridKey]
        val cellPath = cellPaths[gridKey]
        val contSnap = if (isPressed) (frozenPressContinuation ?: liveContinuationSnapshot) else liveContinuationSnapshot
        val contState = contSnap?.keyStates?.get(gridKey)
        val contVisual = if (cell == null) contSnap?.visualBoxes?.get(gridKey) else null
        val isExactLive = !isPressed && contState == ContinuationGeometry.KeyVisualState.EXACT_LIVE
        val isDeadFaded = !isPressed && contState == ContinuationGeometry.KeyVisualState.DEAD_UNPROTECTED

        keyPaint.color = when {
            isPressed -> keyPressedBgColor
            keyDef.code == KeyCode.ENTER -> actionBgColor
            keyDef.code == KeyCode.SHIFT && shiftMode == ShiftMode.CAPS_LOCK -> shiftActiveBgColor
            isShiftOneShot -> shiftOneShotBgColor
            keyDef.code == KeyCode.SELECT_TOGGLE && selectMode -> shiftActiveBgColor
            keyDef.isSpecial -> specialBgColor
            isExactLive -> continuationLiveBgColor
            isDeadFaded -> blendColor(keyBgColor, keyboardBgColor, ContinuationGeometry.DEAD_FADE_BLEND)
            else -> keyBgColor
        }

        // Consistent 8dp corner radius across every row (avoids pinched circular end-pills on Row 3).
        val radius = keyCornerRadius
        val paintRect = if (contVisual != null) {
            continuationPaintRect.apply { set(contVisual.left, contVisual.top, contVisual.right, contVisual.bottom) }
        } else {
            rect
        }

        if (cell != null && cellPath != null) {
            if (!isPressed) {
                canvas.save()
                canvas.translate(0f, 1.2f * density)
                canvas.drawPath(cellPath, keyShadowPaint)
                canvas.restore()
            }
            canvas.drawPath(cellPath, keyPaint)
            val drawCellOutline = freeBoardOnScreen == null ||
                touchAdaptMode == PrefsStore.TouchAdaptMode.VISIBLE ||
                touchAdaptMode == PrefsStore.TouchAdaptMode.DIAGNOSTIC ||
                isShiftOneShot
            if (isExactLive) {
                canvas.drawPath(cellPath, continuationLiveBorderPaint)
            } else if (!isPressed && drawCellOutline) {
                canvas.drawPath(cellPath, adaptedBorderPaint)
            }
            if (!isPressed && touchAdaptMode == PrefsStore.TouchAdaptMode.DIAGNOSTIC) {
                // The dot where the user aims for the key.
                canvas.drawCircle(cell.aim.x, cell.aim.y, 2.3f * density, centroidDotPaint)
            }
        } else {
            if (!isPressed) {
                keyShadowRect.set(paintRect.left, paintRect.top + 1.2f * density, paintRect.right, paintRect.bottom + 1.2f * density)
                canvas.drawRoundRect(keyShadowRect, radius, radius, keyShadowPaint)
            }
            canvas.drawRoundRect(paintRect, radius, radius, keyPaint)
            if (isExactLive) {
                canvas.drawRoundRect(paintRect, radius, radius, continuationLiveBorderPaint)
            } else if (isShiftOneShot) {
                canvas.drawRoundRect(paintRect, radius, radius, adaptedBorderPaint)
            }
        }

        val fgColor = when {
            isAccentKey -> keyTextOnAccent
            isShiftOneShot -> shiftActiveBgColor
            else -> keyTextColor
        }
        val baseRect = baseKeyRects.getOrNull(rowIndex)?.getOrNull(colIndex) ?: rect
        val freePlace = if (freeBoardOnScreen != null) freeBoardLabelPlaces[gridKey] else null
        val labels = if (cell != null && freePlace == null) drawnLabels else null
        val (labelCenterX, labelCenterY) = freePlace?.middle
            ?: labels?.places?.getValue(gridKey)
            ?: KeyCell.Point(baseRect.centerX(), baseRect.centerY())
        val labelScale = freePlace?.scale ?: labels?.scale ?: 1f
        val flickPreviewSlot = if (isPressed) {
            (gestureState as? PointerGestureState.KeyPressed)
                ?.takeIf { it.row == rowIndex && it.col == colIndex }
                ?.flick?.previewSlot
        } else {
            null
        }

        val isDeleteUpLeveled = keyDef.code == KeyCode.DELETE && shiftManuallyActive && shiftUpLevelsDelete
        when {
            keyDef.code == KeyCode.SHIFT -> drawShiftIcon(canvas, labelCenterX, labelCenterY, fgColor, rect.width())
            keyDef.code == KeyCode.DELETE && !isDeleteUpLeveled -> drawBackspaceIcon(canvas, labelCenterX, labelCenterY, fgColor, rect.width())
            keyDef.code == KeyCode.ENTER && enterLabel == "\u21b5" -> drawEnterArrowIcon(canvas, labelCenterX, labelCenterY, fgColor)
            else -> {
                val displayLabel = displayLabelFor(keyDef)
                textPaint.color = fgColor
                val fitWidth = baseRect.width() * labelScale
                val fitHeight = baseRect.height() * labelScale
                val hPad = (if (keyDef.mergedChars.isNotEmpty() || displayLabel.length > 1) 6f else 8f) * density
                val maxLabelWidth = (fitWidth - hPad).coerceAtLeast(12f * density)
                val boardLetterSz = if (uniformBoardLetterTextSizePx > 0f) uniformBoardLetterTextSizePx else keyTextSize
                if (keyDef.isLetterKey) {
                    val renderUppercase = alwaysUppercaseKeys || shiftMode != ShiftMode.OFF
                    textPaint.isFakeBoldText = false
                    textPaint.textSize = boardLetterSz
                    val activeFreeBoard = qwertyDesign.board.takeIf { freeBoardOnScreen != null }
                    val freeFace = activeFreeBoard?.face?.takeIf { it != com.fuseki.mcpheekeyboard.board.FreeBoard.FACE_PLAIN }
                    val showCenterDot = activeFreeBoard?.centerDot ?: (centerDotEnabled || (freeFace != null && keyDef.mergedChars.length >= 2))
                    val diagAimDrawn = !isPressed && cell != null && cellPath != null && touchAdaptMode == PrefsStore.TouchAdaptMode.DIAGNOSTIC
                    if (keyDef.mergedChars.length >= 2 && freeFace != null) {
                        drawStyledFaceLetters(
                            canvas = canvas,
                            centerX = labelCenterX,
                            centerY = labelCenterY,
                            boxW = fitWidth.coerceAtLeast(24f * density),
                            boxH = fitHeight.coerceAtLeast(24f * density),
                            rawLetters = keyDef.mergedChars.lowercase(),
                            face = freeFace,
                            uppercase = renderUppercase,
                            baseSizePx = boardLetterSz,
                            defaultColor = fgColor,
                            isAccentKey = isAccentKey,
                            showCenterDot = showCenterDot && !diagAimDrawn,
                        )
                    } else if (keyDef.mergedChars.length >= 2) {
                        if (showCenterDot && !diagAimDrawn && !isPressed) {
                            canvas.drawCircle(labelCenterX, labelCenterY, 2.0f * density, centroidDotPaint)
                        }
                        val (topLine, botLine) = KeyboardHitTester.formatMergedKeyLines(
                            orderedChars = keyDef.orderedMergedChars(alphabeticalWithinKey),
                            uppercase = renderUppercase,
                        )
                        if (botLine != null) {
                            val lineOffset = KeyboardHitTester.resolveTwoLineHalfOffsetPx(
                                keyHeightPx = fitHeight,
                                textSizePx = textPaint.textSize,
                                spread = spreadKeyLetters,
                            )
                            val baseY = labelCenterY - (textPaint.descent() + textPaint.ascent()) / 2f
                            drawMergedKeyLine(canvas, topLine, labelCenterX, baseY - lineOffset, fitWidth, fgColor, isAccentKey, highlightSlot = flickPreviewSlot, slotOffset = 0)
                            drawMergedKeyLine(canvas, botLine, labelCenterX, baseY + lineOffset, fitWidth, fgColor, isAccentKey, highlightSlot = flickPreviewSlot, slotOffset = topLine.length)
                        } else {
                            if (cornerFlickEnabled && currentLayout == KeyboardLayout.QWERTY && topLine.length == 3) {
                                drawUpFlickIndicator(canvas, labelCenterX, baseRect.top + 5.5f * density, highlighted = flickPreviewSlot == 1)
                            }
                            val textY = labelCenterY - (textPaint.descent() + textPaint.ascent()) / 2f
                            drawMergedKeyLine(canvas, topLine, labelCenterX, textY, fitWidth, fgColor, isAccentKey, highlightSlot = flickPreviewSlot, slotOffset = 0)
                        }
                    } else {
                        if (showCenterDot && !diagAimDrawn && !isPressed) {
                            canvas.drawCircle(labelCenterX, labelCenterY, 2.0f * density, centroidDotPaint)
                        }
                        textPaint.letterSpacing = 0f
                        val ch = displayLabel.firstOrNull()
                        textPaint.color = if (ch != null) resolveLetterInkColor(ch, fgColor, isAccentKey) else fgColor
                        textPaint.isFakeBoldText = ch != null && vowelAccentEnabled &&
                            KeyboardHitTester.classifyLetterVisualRole(ch) == KeyboardHitTester.LetterVisualRole.VOWEL
                        val textY = labelCenterY - (textPaint.descent() + textPaint.ascent()) / 2f
                        canvas.drawText(displayLabel, labelCenterX, textY, textPaint)
                        textPaint.isFakeBoldText = false
                    }
                    textPaint.letterSpacing = 0f
                } else {
                    textPaint.letterSpacing = 0f
                    textPaint.isFakeBoldText = keyDef.code == KeyCode.ENTER || keyDef.code == KeyCode.SYMBOLS || keyDef.code == KeyCode.LETTERS
                    textPaint.textSize = if (!keyDef.isSpecial && displayLabel.length == 1) {
                        boardLetterSz
                    } else {
                        KeyboardHitTester.resolveSpecialKeyTextSizePx(
                            keyHeightPx = fitHeight,
                            smallTextSizePx = keyTextSizeSmall,
                            labelLength = displayLabel.length,
                        )
                    }
                    val measuredWidth = textPaint.measureText(displayLabel)
                    if (measuredWidth > maxLabelWidth) {
                        textPaint.textSize *= maxLabelWidth / measuredWidth
                    }
                    val textY = if (displayLabel in OPTICALLY_CENTERED_GLYPHS) {
                        textPaint.getTextBounds(displayLabel, 0, displayLabel.length, glyphBounds)
                        labelCenterY - (glyphBounds.top + glyphBounds.bottom) * 0.5f
                    } else {
                        labelCenterY - (textPaint.descent() + textPaint.ascent()) / 2f
                    }
                    canvas.drawText(displayLabel, labelCenterX, textY, textPaint)
                }
            }
        }

        val suppressSingleLetterCornerHint = keyDef.isLetterKey &&
            currentLayout == KeyboardLayout.QWERTY &&
            KeyboardLayout.computeKeyGeometry(qwertyDesign).hasMergedKeys
        if (keyDef.flickHint.isNotEmpty()) {
            val inset = density * 3.5f
            canvas.drawText(keyDef.flickHint, rect.right - inset, rect.top - hintPaint.ascent() + inset * 0.35f, hintPaint)
        } else if (keyDef.mergedChars.isEmpty() && keyDef.longPressChars.isNotEmpty() && !keyDef.isSpecial && !suppressSingleLetterCornerHint) {
            val hint = keyDef.longPressChars.first().toString()
            val inset = density * 4.5f
            if (cell != null) {
                val corner = cell.hintCorner(hintHeight = hintPaint.descent() - hintPaint.ascent(), inset = inset)
                canvas.drawText(hint, corner.x, corner.y - hintPaint.ascent(), hintPaint)
            } else {
                canvas.drawText(hint, rect.right - inset, rect.top - hintPaint.ascent() + inset * 0.4f, hintPaint)
            }
        }
    }

    private fun drawShiftIcon(canvas: Canvas, cx: Float, cy: Float, color: Int, keyWidthPx: Float) {
        val scale = (keyWidthPx / (38f * density)).coerceIn(0.76f, 1.0f)
        val h = 16.5f * density * scale
        val headW = 17f * density * scale
        val stemW = 7.5f * density * scale
        val yOffset = if (shiftMode == ShiftMode.CAPS_LOCK) -2f * density else 0f
        val top = cy - h * 0.5f + yOffset
        val mid = cy + 0.5f * density + yOffset
        val bot = cy + h * 0.5f + yOffset
        iconPath.reset()
        iconPath.moveTo(cx, top)
        iconPath.lineTo(cx + headW * 0.5f, mid)
        iconPath.lineTo(cx + stemW * 0.5f, mid)
        iconPath.lineTo(cx + stemW * 0.5f, bot)
        iconPath.lineTo(cx - stemW * 0.5f, bot)
        iconPath.lineTo(cx - stemW * 0.5f, mid)
        iconPath.lineTo(cx - headW * 0.5f, mid)
        iconPath.close()

        if (shiftMode == ShiftMode.OFF) {
            iconStrokePaint.color = color
            canvas.drawPath(iconPath, iconStrokePaint)
        } else {
            iconFillPaint.color = color
            canvas.drawPath(iconPath, iconFillPaint)
            if (shiftMode == ShiftMode.CAPS_LOCK) {
                val barW = 12f * density * scale
                val barTop = bot + 3.0f * density
                canvas.drawRoundRect(
                    cx - barW * 0.5f,
                    barTop,
                    cx + barW * 0.5f,
                    barTop + 2.4f * density,
                    1.2f * density,
                    1.2f * density,
                    iconFillPaint,
                )
            }
        }
    }

    private fun drawBackspaceIcon(canvas: Canvas, cx: Float, cy: Float, color: Int, keyWidthPx: Float) {
        val scale = (keyWidthPx / (40f * density)).coerceIn(0.76f, 1.0f)
        val w = 21f * density * scale
        val h = 15f * density * scale
        val left = cx - w * 0.5f
        val right = cx + w * 0.5f
        val top = cy - h * 0.5f
        val bot = cy + h * 0.5f
        val tip = left + 5.8f * density * scale
        iconPath.reset()
        iconPath.moveTo(left, cy)
        iconPath.lineTo(tip, top)
        iconPath.lineTo(right, top)
        iconPath.lineTo(right, bot)
        iconPath.lineTo(tip, bot)
        iconPath.close()
        iconStrokePaint.color = color
        canvas.drawPath(iconPath, iconStrokePaint)

        // Centered 'x' inside the backspace outline
        val xCx = cx + 2.2f * density * scale
        val arm = 3.2f * density * scale
        canvas.drawLine(xCx - arm, cy - arm, xCx + arm, cy + arm, iconStrokePaint)
        canvas.drawLine(xCx + arm, cy - arm, xCx - arm, cy + arm, iconStrokePaint)
    }

    private fun drawEnterArrowIcon(canvas: Canvas, cx: Float, cy: Float, color: Int) {
        val w = 18f * density
        val h = 11f * density
        val left = cx - w * 0.5f
        val right = cx + w * 0.5f
        val top = cy - h * 0.5f
        val midY = cy + h * 0.2f
        val head = 4.6f * density
        iconStrokePaint.color = color
        iconPath.reset()
        iconPath.moveTo(right, top)
        iconPath.lineTo(right, midY)
        iconPath.lineTo(left, midY)
        canvas.drawPath(iconPath, iconStrokePaint)
        iconPath.reset()
        iconPath.moveTo(left + head, midY - head)
        iconPath.lineTo(left, midY)
        iconPath.lineTo(left + head, midY + head)
        canvas.drawPath(iconPath, iconStrokePaint)
    }

    private fun resolveLetterInkColor(ch: Char, defaultColor: Int, isAccentKey: Boolean): Int {
        if (isAccentKey) return defaultColor
        return when (KeyboardHitTester.classifyLetterVisualRole(ch)) {
            KeyboardHitTester.LetterVisualRole.VOWEL -> if (vowelAccentEnabled) keyVowelTextColor else defaultColor
            KeyboardHitTester.LetterVisualRole.RARE -> if (muteRareLetters) keyRareTextColor else defaultColor
            KeyboardHitTester.LetterVisualRole.NORMAL -> defaultColor
        }
    }

    private fun blendColor(from: Int, to: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val inv = 1f - f
        val a = (Color.alpha(from) * inv + Color.alpha(to) * f).roundToInt().coerceIn(0, 255)
        val r = (Color.red(from) * inv + Color.red(to) * f).roundToInt().coerceIn(0, 255)
        val g = (Color.green(from) * inv + Color.green(to) * f).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(from) * inv + Color.blue(to) * f).roundToInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }

    /** Subtle upward chevron above the middle glyph of 3-letter merged keys indicating up-flick for center letter. */
    private fun drawUpFlickIndicator(canvas: Canvas, cx: Float, tipY: Float, highlighted: Boolean) {
        val halfW = 2.8f * density
        val h = 2.1f * density
        flickTickPaint.strokeWidth = (if (highlighted) 1.6f else 1.1f) * density
        flickTickPaint.color = if (highlighted) actionBgColor else keyHintColor
        flickTickPaint.alpha = if (highlighted) 255 else 155
        iconPath.reset()
        iconPath.moveTo(cx - halfW, tipY + h)
        iconPath.lineTo(cx, tipY)
        iconPath.lineTo(cx + halfW, tipY + h)
        canvas.drawPath(iconPath, flickTickPaint)
    }

    private fun drawMergedKeyLine(
        canvas: Canvas,
        line: String,
        centerX: Float,
        baselineY: Float,
        fitWidth: Float,
        defaultColor: Int,
        isAccentKey: Boolean,
        highlightSlot: Int? = null,
        slotOffset: Int = 0,
    ) {
        val hasHighlight = highlightSlot != null && highlightSlot in slotOffset until (slotOffset + line.length)
        if (spreadKeyLetters && line.length >= 2) {
            textPaint.letterSpacing = 0f
            val xs = KeyboardHitTester.resolveSpreadCharCentersX(centerX, fitWidth, line.length, textPaint.textSize)
            for (i in line.indices) {
                val ch = line[i]
                val hl = highlightSlot != null && slotOffset + i == highlightSlot
                textPaint.color = if (hl) actionBgColor else resolveLetterInkColor(ch, defaultColor, isAccentKey)
                textPaint.isFakeBoldText = hl || (vowelAccentEnabled &&
                    KeyboardHitTester.classifyLetterVisualRole(ch) == KeyboardHitTester.LetterVisualRole.VOWEL)
                canvas.drawText(ch.toString(), xs[i], baselineY, textPaint)
            }
            textPaint.isFakeBoldText = false
        } else if ((vowelAccentEnabled || muteRareLetters || hasHighlight) && line.length >= 2) {
            textPaint.letterSpacing = MERGED_LETTER_SPACING
            val advances = FloatArray(line.length) { i -> textPaint.measureText(line, i, i + 1) }
            var cursorX = centerX - advances.sum() * 0.5f
            for (i in line.indices) {
                val ch = line[i]
                val hl = highlightSlot != null && slotOffset + i == highlightSlot
                textPaint.color = if (hl) actionBgColor else resolveLetterInkColor(ch, defaultColor, isAccentKey)
                textPaint.isFakeBoldText = hl || (vowelAccentEnabled &&
                    KeyboardHitTester.classifyLetterVisualRole(ch) == KeyboardHitTester.LetterVisualRole.VOWEL)
                canvas.drawText(ch.toString(), cursorX + advances[i] * 0.5f, baselineY, textPaint)
                cursorX += advances[i]
            }
            textPaint.isFakeBoldText = false
        } else {
            textPaint.letterSpacing = MERGED_LETTER_SPACING
            textPaint.color = defaultColor
            textPaint.isFakeBoldText = false
            canvas.drawText(line, centerX, baselineY, textPaint)
        }
    }

    /** Draws relational multi-letter key-face layouts matching Layout Studio (`hero`, `compass`, `flow`, `spectrum`). */
    private fun drawStyledFaceLetters(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        boxW: Float,
        boxH: Float,
        rawLetters: String,
        face: String,
        uppercase: Boolean,
        baseSizePx: Float,
        defaultColor: Int,
        isAccentKey: Boolean,
        showCenterDot: Boolean = true,
    ) {
        val chars = rawLetters.toList()
        if (chars.isEmpty()) return
        val w = (boxW * 0.84f).coerceAtLeast(18f * density)
        val h = (boxH * 0.84f).coerceAtLeast(18f * density)
        val minSz = 10f * density
        val maxSz = 28f * density
        fun clampSz(s: Float) = s.coerceIn(minSz, maxSz)
        fun shareOf(ch: Char) = KeyBorders.SHARES.getOrElse(ch - 'a') { 0.01 }
        fun drawGlyph(ch: Char, x: Float, y: Float, sizePx: Float) {
            textPaint.letterSpacing = 0f
            textPaint.textSize = sizePx
            textPaint.color = resolveLetterInkColor(ch, defaultColor, isAccentKey)
            textPaint.isFakeBoldText = vowelAccentEnabled &&
                KeyboardHitTester.classifyLetterVisualRole(ch) == KeyboardHitTester.LetterVisualRole.VOWEL
            val baselineY = y - (textPaint.descent() + textPaint.ascent()) * 0.5f
            val shown = if (uppercase) ch.uppercaseChar().toString() else ch.toString()
            canvas.drawText(shown, x, baselineY, textPaint)
        }
        fun drawPip(x: Float, y: Float) {
            if (showCenterDot) canvas.drawCircle(x, y, 2.0f * density, centroidDotPaint)
        }

        when (face) {
            com.fuseki.mcpheekeyboard.board.FreeBoard.FACE_HERO -> {
                val hero = chars.first()
                val sats = chars.drop(1).sortedByDescending { shareOf(it) }
                val heroSz = clampSz(minOf(baseSizePx * 1.18f, h * 0.80f, w * 0.52f))
                val satMax = clampSz(minOf(baseSizePx * 0.74f, (h / maxOf(1, sats.size)) * 0.88f))
                drawGlyph(hero, centerX - w * 0.22f, centerY, heroSz)
                drawPip(centerX - w * 0.01f, centerY)
                val satSpan = minOf(h * 0.74f, maxOf(0, sats.size - 1) * satMax * 1.05f)
                val maxF = sats.maxOfOrNull { shareOf(it) } ?: 1e-4
                val minF = sats.minOfOrNull { shareOf(it) } ?: maxF
                sats.forEachIndexed { i, ch ->
                    val t = if (sats.size == 1) 0.5f else i.toFloat() / (sats.size - 1)
                    val rel = if (maxF > minF) {
                        ((kotlin.math.ln(shareOf(ch) + 1e-4) - kotlin.math.ln(minF + 1e-4)) /
                            (kotlin.math.ln(maxF + 1e-4) - kotlin.math.ln(minF + 1e-4))).toFloat()
                    } else {
                        1f
                    }
                    drawGlyph(ch, centerX + w * 0.25f, centerY + (t - 0.5f) * satSpan, clampSz(satMax * (0.82f + 0.18f * rel)))
                }
            }
            com.fuseki.mcpheekeyboard.board.FreeBoard.FACE_COMPASS -> {
                val vowels = chars.filter { KeyboardHitTester.classifyLetterVisualRole(it) == KeyboardHitTester.LetterVisualRole.VOWEL }.sortedByDescending { shareOf(it) }
                val normals = chars.filter { KeyboardHitTester.classifyLetterVisualRole(it) == KeyboardHitTester.LetterVisualRole.NORMAL }.sortedByDescending { shareOf(it) }
                val rares = chars.filter { KeyboardHitTester.classifyLetterVisualRole(it) == KeyboardHitTester.LetterVisualRole.RARE }.sortedByDescending { shareOf(it) }
                val ordered = vowels + normals + rares
                val slots = when (chars.size) {
                    2 -> listOf(-0.26f to -0.04f, 0.26f to 0.06f)
                    3 -> listOf(-0.28f to -0.22f, 0.28f to -0.18f, 0.02f to 0.28f)
                    4 -> listOf(-0.28f to -0.24f, -0.28f to 0.25f, 0.28f to -0.24f, 0.28f to 0.25f)
                    else -> listOf(-0.32f to -0.24f, 0f to -0.26f, 0.32f to -0.24f, -0.24f to 0.26f, 0.24f to 0.26f, 0f to 0.28f)
                }
                val szMain = clampSz(minOf(baseSizePx * if (chars.size <= 2) 1.05f else 0.90f, h * 0.48f, w * 0.40f))
                drawPip(centerX, centerY)
                ordered.forEachIndexed { i, ch ->
                    val (fx, fy) = slots[i % slots.size]
                    val role = KeyboardHitTester.classifyLetterVisualRole(ch)
                    val sz = clampSz(when (role) {
                        KeyboardHitTester.LetterVisualRole.RARE -> szMain * 0.82f
                        KeyboardHitTester.LetterVisualRole.VOWEL -> szMain * 1.06f
                        KeyboardHitTester.LetterVisualRole.NORMAL -> szMain
                    })
                    drawGlyph(ch, centerX + fx * w, centerY + fy * h, sz)
                }
            }
            com.fuseki.mcpheekeyboard.board.FreeBoard.FACE_FLOW -> {
                data class QPt(val ch: Char, val qx: Float, val qy: Float, val f: Double, val role: KeyboardHitTester.LetterVisualRole)
                val pts = chars.map { ch ->
                    val (qx, qy) = QWERTY_HOME[ch] ?: (0.5f to 0.5f)
                    QPt(ch, qx, qy, shareOf(ch), KeyboardHitTester.classifyLetterVisualRole(ch))
                }
                val meanQx = pts.map { it.qx }.average().toFloat()
                val meanQy = pts.map { it.qy }.average().toFloat()
                val spanQx = maxOf(0.18f, pts.maxOf { kotlin.math.abs(it.qx - meanQx) } * 2f)
                val spanQy = maxOf(0.24f, pts.maxOf { kotlin.math.abs(it.qy - meanQy) } * 2f)
                val twoRails = chars.size >= 3 && (pts.maxOf { it.qy } - pts.minOf { it.qy } > 0.15f || chars.size >= 4)
                val sortedY = pts.sortedWith(compareBy({ it.qy }, { it.qx }))
                val rails = if (twoRails) {
                    val cut = (chars.size + 1) / 2
                    listOf(sortedY.take(cut), sortedY.drop(cut))
                } else {
                    listOf(sortedY)
                }
                val maxF = pts.maxOf { it.f }.coerceAtLeast(1e-4)
                val baseSz = clampSz(minOf(baseSizePx * if (twoRails) 0.88f else 0.98f, h / if (twoRails) 2.15f else 1.25f))
                drawPip(centerX, centerY)
                rails.forEachIndexed { rIdx, rawRail ->
                    val rail = rawRail.sortedWith(compareBy({ it.qx }, { it.qy }))
                    val ry = if (rails.size == 1) centerY else centerY + (if (rIdx == 0) -0.25f else 0.26f) * h
                    val targetX = FloatArray(rail.size) { i -> centerX + ((rail[i].qx - meanQx) / spanQx) * w * 0.64f }
                    val sizes = FloatArray(rail.size) { i -> clampSz(baseSz * (0.76f + 0.30f * (rail[i].f / maxF).pow(0.35).toFloat())) }
                    val seps = FloatArray(maxOf(0, rail.size - 1)) { i ->
                        0.55f * (sizes[i] + sizes[i + 1]) * if (rail[i].role != rail[i + 1].role) 1.22f else 1.0f
                    }
                    val padX = maxOf(6f * density, sizes.maxOrNull()!! * 0.42f)
                    val xs = projectPav1D(targetX, seps, centerX - w * 0.5f + padX, centerX + w * 0.5f - padX)
                    rail.forEachIndexed { i, p ->
                        val dy = if (rails.size == 1) ((p.qy - meanQy) / spanQy) * h * 0.22f else 0f
                        drawGlyph(p.ch, xs[i], ry + dy, sizes[i])
                    }
                }
            }
            else -> {
                // FACE_SPECTRUM: frequency-ranked diagonal arc with log-frequency weighted Gestalt spacing
                drawPip(centerX, centerY)
                val ranked = chars.sortedByDescending { shareOf(it) }
                val maxF = ranked.maxOf { shareOf(it) }.coerceAtLeast(1e-4)
                val minF = ranked.minOf { shareOf(it) }.coerceAtMost(maxF)
                val szMax = clampSz(minOf(baseSizePx * 1.12f, h * 0.72f))
                val sizes = FloatArray(ranked.size) { i ->
                    val rel = if (maxF > minF) {
                        ((kotlin.math.ln(shareOf(ranked[i]) + 1e-4) - kotlin.math.ln(minF + 1e-4)) /
                            (kotlin.math.ln(maxF + 1e-4) - kotlin.math.ln(minF + 1e-4))).toFloat()
                    } else {
                        1f
                    }
                    clampSz(szMax * (0.60f + 0.40f * rel))
                }
                val gaps = FloatArray(maxOf(0, ranked.size - 1)) { i ->
                    val drop = maxOf(0.0, kotlin.math.ln((shareOf(ranked[i]) + 1e-4) / (shareOf(ranked[i + 1]) + 1e-4)))
                    0.52f * (sizes[i] + sizes[i + 1]) * (1f + minOf(0.65f, drop.toFloat() * 0.22f))
                }
                val totalSpan = gaps.sum()
                val padX = maxOf(6f * density, szMax * 0.44f)
                val availW = maxOf(10f * density, w - 2f * padX)
                val scaleX = if (totalSpan > availW && totalSpan > 0f) availW / totalSpan else 1f
                var curX = centerX - totalSpan * scaleX * 0.5f
                ranked.forEachIndexed { i, ch ->
                    if (i > 0) curX += gaps[i - 1] * scaleX
                    val t = if (ranked.size == 1) 0f else i.toFloat() / (ranked.size - 1)
                    val arcY = centerY + (t - 0.42f) * minOf(h * 0.46f, szMax * 0.75f)
                    drawGlyph(ch, curX, arcY, sizes[i])
                }
            }
        }
        textPaint.isFakeBoldText = false
        textPaint.textSize = baseSizePx
    }

    private fun projectPav1D(values: FloatArray, seps: FloatArray, lo: Float, hi: Float): FloatArray {
        val k = values.size
        if (k <= 1) return FloatArray(k) { values[it].coerceIn(lo, hi) }
        val total = seps.sum()
        val s = if (total > (hi - lo) && total > 0f) (hi - lo) / total else 1f
        val off = FloatArray(k)
        for (i in 1 until k) off[i] = off[i - 1] + seps[i - 1] * s
        val sum = FloatArray(k)
        val cnt = IntArray(k)
        var bLen = 0
        for (i in 0 until k) {
            sum[bLen] = values[i] - off[i]
            cnt[bLen] = 1
            bLen++
            while (bLen >= 2 && sum[bLen - 2] * cnt[bLen - 1] > sum[bLen - 1] * cnt[bLen - 2]) {
                sum[bLen - 2] += sum[bLen - 1]
                cnt[bLen - 2] += cnt[bLen - 1]
                bLen--
            }
        }
        val hiMean = hi - off[k - 1]
        val out = FloatArray(k)
        var idx = 0
        for (b in 0 until bLen) {
            val mean = (sum[b] / cnt[b]).coerceIn(lo, hiMean)
            repeat(cnt[b]) {
                out[idx] = mean + off[idx]
                idx++
            }
        }
        return out
    }

    private fun displayLabelFor(keyDef: KeyDef): String = when {
        keyDef.code == KeyCode.SHIFT -> when (shiftMode) {
            ShiftMode.OFF -> "\u21e7"
            ShiftMode.SHIFTED -> "\u21e7"
            ShiftMode.CAPS_LOCK -> "\u21ea"
        }
        keyDef.code == KeyCode.LEFT && shiftManuallyActive && shiftUpLevelsArrows -> "\u25c0W"
        keyDef.code == KeyCode.RIGHT && shiftManuallyActive && shiftUpLevelsArrows -> "W\u25b6"
        keyDef.code == KeyCode.UP && shiftManuallyActive && shiftUpLevelsArrows -> "\u21e4"
        keyDef.code == KeyCode.DOWN && shiftManuallyActive && shiftUpLevelsArrows -> "\u21e5"
        keyDef.code == KeyCode.DELETE && shiftManuallyActive && shiftUpLevelsDelete -> "\u2190\u2715"
        keyDef.code == KeyCode.FORWARD_DELETE && shiftManuallyActive && shiftUpLevelsDelete -> "\u2715\u2192"
        keyDef.code == KeyCode.ENTER -> enterLabel
        keyDef.mergedChars.isNotEmpty() -> {
            val ordered = keyDef.orderedMergedChars(alphabeticalWithinKey)
            if (alwaysUppercaseKeys || shiftMode != ShiftMode.OFF) ordered.uppercase() else ordered
        }
        keyDef.label.length == 1 && keyDef.label[0].isLetter() -> {
            if (alwaysUppercaseKeys || shiftMode != ShiftMode.OFF) keyDef.label.uppercase() else keyDef.label.lowercase()
        }
        else -> keyDef.label
    }

    private fun captureContact(event: MotionEvent, pIdx: Int): TouchContactInfo = TouchContactInfo(
        gestureId = TelemetryIds.newOperationId("g"),
        pointerId = event.getPointerId(pIdx),
        orientationRad = event.getOrientation(pIdx),
        touchMajorPx = event.getTouchMajor(pIdx),
        touchMinorPx = event.getTouchMinor(pIdx),
        pressure = event.getPressure(pIdx),
        layerBefore = currentLayout.name,
    )

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                releaseHeldShift()
                clearTouchState()
                activePointerId = event.getPointerId(0)
                startPointerPress(event.x, event.y, event.eventTime, captureContact(event, 0))
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                endPress(PressEnd.OTHER_FINGER, event)
                val pIdx = event.actionIndex
                activePointerId = event.getPointerId(pIdx)
                startPointerPress(event.getX(pIdx), event.getY(pIdx), event.eventTime, captureContact(event, pIdx))
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) {
                    if (gestureState is PointerGestureState.BackspaceScrub) clearTouchState()
                    return true
                }
                val x = event.getX(idx)
                val y = event.getY(idx)
                lastX = x
                lastY = y

                when (val st = gestureState) {
                    PointerGestureState.Idle -> return true

                    is PointerGestureState.LongPressPopupActive -> {
                        if (st.selection.moveTo(x)) paintLongPressCells(st.selection.index)
                        return true
                    }

                    is PointerGestureState.SwipeActive -> {
                        val stepPx = TRAIL_SAMPLE_STEP_DP * density
                        for (h in 0 until event.historySize) {
                            recordSwipeSample(
                                event.getHistoricalX(idx, h),
                                event.getHistoricalY(idx, h),
                                stepPx,
                                (event.getHistoricalEventTime(h) - st.downTimeMs).coerceAtLeast(0L),
                            )
                        }
                        recordSwipeSample(x, y, stepPx, (event.eventTime - st.downTimeMs).coerceAtLeast(0L))
                        invalidate()
                        return true
                    }

                    is PointerGestureState.SpaceLocked -> {
                        val dxFromDown = x - st.downX
                        val dyFromDown = y - st.downY
                        val trackpadActivatePx = SPACE_TRACKPAD_ACTIVATE_DP * density
                        if (abs(dxFromDown) >= trackpadActivatePx && abs(dxFromDown) > abs(dyFromDown) * 1.5f) {
                            gestureState = PointerGestureState.SpaceTrackpad(
                                row = st.row,
                                col = st.col,
                                downX = st.downX,
                                downY = st.downY,
                                downTimeMs = st.downTimeMs,
                                contact = st.contact,
                                lastX = x,
                                accumX = 0f,
                            )
                            cancelHoldRunnables()
                            dismissKeyPreview()
                            if (hapticsEnabled) {
                                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            invalidate()
                        }
                        return true
                    }

                    is PointerGestureState.SpaceTrackpad -> {
                        st.accumX += x - st.lastX
                        st.lastX = x
                        val stepPx = SPACE_TRACKPAD_STEP_DP * density
                        var steps = 0
                        while (st.accumX >= stepPx) {
                            st.accumX -= stepPx
                            steps++
                        }
                        while (st.accumX <= -stepPx) {
                            st.accumX += stepPx
                            steps--
                        }
                        if (steps != 0) {
                            st.stepCount++
                            if (hapticsEnabled) {
                                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            listener?.onCursorStep(steps, metricsOf(st, x, y, event.eventTime, repeatIndex = st.stepCount))
                        }
                        return true
                    }

                    is PointerGestureState.BackspaceSwipe -> {
                        if (!st.didRepeat) {
                            val swipeLeftPx = st.downX - x
                            val dy = abs(y - st.downY)
                            val unitH = coordMapper?.unitH ?: (baseKeyHeight * heightScale)
                            val activatePx = BACKSPACE_SCRUB_ACTIVATE_DP * density
                            if (swipeLeftPx >= activatePx && dy <= unitH * 0.9f && swipeLeftPx > dy * 1.15f) {
                                cancelHoldRunnables()
                                dismissKeyPreview()
                                val maxSteps = listener?.onBackspaceScrubStart() ?: 0
                                val bsRect = keyRects.getOrNull(st.row)?.getOrNull(st.col)
                                    ?: RectF(0f, 0f, width.toFloat(), unitH)
                                val trackLeft = keyMarginH
                                val trackRight = (width.toFloat() - keyMarginH).coerceAtLeast(trackLeft + 1f)
                                val thumbW = bsRect.width()
                                    .coerceIn(BACKSPACE_SCRUB_MIN_THUMB_DP * density, BACKSPACE_SCRUB_MAX_THUMB_DP * density)
                                    .coerceAtMost(trackRight - trackLeft)
                                val track = BackspaceScrubTrack(
                                    maxSteps = maxSteps,
                                    trackLeft = trackLeft,
                                    trackRight = trackRight,
                                    thumbWidth = thumbW,
                                    activatePx = activatePx,
                                    stepPx = BACKSPACE_SCRUB_STEP_DP * density,
                                    hysteresisPx = BACKSPACE_SCRUB_HYSTERESIS_DP * density,
                                    initialTravelPx = swipeLeftPx,
                                )
                                gestureState = PointerGestureState.BackspaceScrub(
                                    row = st.row,
                                    col = st.col,
                                    downX = st.downX,
                                    downY = st.downY,
                                    downTimeMs = st.downTimeMs,
                                    contact = st.contact,
                                    lastX = x,
                                    track = track,
                                )
                                if (track.currentStep > 0) {
                                    if (hapticsEnabled) {
                                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                    listener?.onBackspaceScrubStep(track.currentStep)
                                }
                                invalidate()
                            }
                        }
                        return true
                    }

                    is PointerGestureState.BackspaceScrub -> {
                        val dx = x - st.lastX
                        st.lastX = x
                        if (st.track.moveBy(dx)) {
                            if (hapticsEnabled) {
                                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            listener?.onBackspaceScrubStep(st.track.currentStep)
                        }
                        invalidate()
                        return true
                    }

                    is PointerGestureState.ArrowFlick -> {
                        if (!st.didRepeat && !st.didFlick) {
                            val dx = x - st.downX
                            val dy = y - st.downY
                            val flickPx = ARROW_FLICK_DP * density
                            val flickTriggered = when (st.arrowCode) {
                                KeyCode.LEFT -> dx <= -flickPx && abs(dx) > abs(dy) * 1.2f
                                KeyCode.RIGHT -> dx >= flickPx && abs(dx) > abs(dy) * 1.2f
                                KeyCode.UP -> dy <= -flickPx && abs(dy) > abs(dx) * 1.2f
                                KeyCode.DOWN -> dy >= flickPx && abs(dy) > abs(dx) * 1.2f
                                else -> false
                            }
                            val flickAction = if (flickTriggered) st.flickActionCode else 0
                            if (flickAction != 0) {
                                st.didFlick = true
                                cancelHoldRunnables()
                                dismissKeyPreview()
                                if (hapticsEnabled) {
                                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                listener?.onKeyPress(flickAction, "", canonicalTapOf(st), metricsOf(st, x, y, event.eventTime))
                            }
                        }
                        return true
                    }

                    is PointerGestureState.KeyPressed -> {
                        if (st.swipeEligible) {
                            val stepPx = TRAIL_SAMPLE_STEP_DP * density
                            val mapper = coordMapper
                            val flick = st.flick
                            var flickPreviewChanged = false
                            fun recordVisitedKey(px: Float, py: Float): Pair<Int, Int> {
                                val basePos = findBaseKeyAt(px, py)
                                if (flick != null) {
                                    if (flick.onSample(px, py, basePos.first == st.startRow && basePos.second == st.startCol)) {
                                        flickPreviewChanged = true
                                    }
                                }
                                if (mapper != null && py >= mapper.letterBandTop && py <= mapper.letterBandBottom) {
                                    val (r, c) = basePos
                                    if (r >= 0 && c >= 0) st.swipeLetterVisits.visit(keyDefs[r][c])
                                }
                                return basePos
                            }
                            for (h in 0 until event.historySize) {
                                val hx = event.getHistoricalX(idx, h)
                                val hy = event.getHistoricalY(idx, h)
                                val hDt = (event.getHistoricalEventTime(h) - st.downTimeMs).coerceAtLeast(0L)
                                st.swipeTotalGridDist += recordSwipeSample(hx, hy, stepPx, hDt)
                                recordVisitedKey(hx, hy)
                            }
                            st.swipeTotalGridDist += recordSwipeSample(x, y, stepPx, (event.eventTime - st.downTimeMs).coerceAtLeast(0L))
                            val (row, col) = recordVisitedKey(x, y)
                            if (mapper != null && y >= mapper.letterBandTop && y <= mapper.letterBandBottom) {
                                val leftStartKey = row != st.row || col != st.col
                                val netGridDist = hypot((x - st.downX) / mapper.unitW, (y - st.downY) / mapper.unitH)
                                val durationMs = (event.eventTime - st.downTimeMs).coerceAtLeast(0L)
                                if (
                                    KeyboardHitTester.shouldStartSwipe(
                                        leftStartKey = leftStartKey,
                                        netGridDist = netGridDist,
                                        totalGridDist = st.swipeTotalGridDist,
                                        inActiveTapWord = inActiveTapWord,
                                        distinctKeysVisited = st.swipeLetterVisits.count,
                                        durationMs = durationMs,
                                    )
                                ) {
                                    flick?.disqualify()
                                    gestureState = PointerGestureState.SwipeActive(st.downX, st.downY, st.downTimeMs, st.contact)
                                    cancelHoldRunnables()
                                    dismissKeyPreview()
                                    invalidate()
                                    return true
                                }
                            }
                            if (flickPreviewChanged) {
                                updateFlickPreviewOverlay(st)
                                invalidate()
                            }
                            return true
                        }

                        val flick = st.flick
                        if (flick != null && st.row >= 0 && !st.keyChanged) {
                            var flickPreviewChanged = false
                            for (h in 0 until event.historySize) {
                                val hx = event.getHistoricalX(idx, h)
                                val hy = event.getHistoricalY(idx, h)
                                val hPos = findBaseKeyAt(hx, hy)
                                if (flick.onSample(hx, hy, hPos.first == st.startRow && hPos.second == st.startCol)) {
                                    flickPreviewChanged = true
                                }
                            }
                            val curBase = findBaseKeyAt(x, y)
                            if (flick.onSample(x, y, curBase.first == st.startRow && curBase.second == st.startCol)) {
                                flickPreviewChanged = true
                            }
                            if (flickPreviewChanged) {
                                updateFlickPreviewOverlay(st)
                                invalidate()
                            }
                        }

                        if (st.row >= 0 && KeyboardHitTester.holdsOnlyOnItsKey(st.startKeyCode)) {
                            // Every batched sample counts, oldest first, then the current one; the
                            // first sample off the key is where the press was cancelled.
                            val history = event.historySize
                            fun sampleX(i: Int) = if (i < history) event.getHistoricalX(idx, i) else x
                            fun sampleY(i: Int) = if (i < history) event.getHistoricalY(idx, i) else y
                            val off = KeyboardHitTester.firstSampleOffKey(st.startKeyCode, st.row, st.col, history + 1) { i ->
                                findKeyAt(sampleX(i), sampleY(i))
                            }
                            if (off >= 0) {
                                val offX = sampleX(off)
                                val offY = sampleY(off)
                                val offTimeMs = if (off < history) event.getHistoricalEventTime(off) else event.eventTime
                                cancelKeyPress(st, KeyboardHitTester.PressCancelReason.LEFT_KEY, offX, offY, offTimeMs, findKeyAt(offX, offY))
                            }
                            return true
                        }
                        val moveThreshold = (coordMapper?.unitW ?: (40f * density)) * 0.45f
                        if (st.followsFingerTo(x, y, moveThreshold)) {
                            val (row, col) = findKeyAt(x, y)
                            if (row >= 0 && col >= 0 && (row != st.row || col != st.col)) {
                                val currentKeyCode = keyDefs.getOrNull(st.row)?.getOrNull(st.col)?.code ?: 0
                                val nextKey = keyDefs[row][col]
                                when (KeyboardHitTester.resolveMoveRetarget(st.startKeyCode, currentKeyCode, nextKey.code)) {
                                    KeyboardHitTester.MoveRetargetAction.KEEP_CURRENT -> Unit
                                    // A press already cancelled (row -1) keeps resolving here; it
                                    // was reported when it was cancelled.
                                    KeyboardHitTester.MoveRetargetAction.CANCEL_PRESS -> if (st.row >= 0) {
                                        cancelKeyPress(
                                            st, KeyboardHitTester.PressCancelReason.RETARGET_CANCEL,
                                            x, y, event.eventTime, row to col,
                                        )
                                    }
                                    KeyboardHitTester.MoveRetargetAction.SWITCH_TO_TARGET -> {
                                        cancelHoldRunnables()
                                        dismissKeyPreview()
                                        st.slideTo(row, col, nextKey)
                                        val nextRect = keyRects[row][col]
                                        showKeyPreview(nextKey, nextRect)
                                        scheduleHoldAction(nextKey, nextRect)
                                        invalidate()
                                    }
                                }
                            }
                        }
                        return true
                    }
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val lifted = event.getPointerId(event.actionIndex)
                if (lifted == activePointerId) endPress(PressEnd.LIFT, event)
                if (lifted == heldShiftPointerId) releaseHeldShift()
                return true
            }

            MotionEvent.ACTION_UP -> {
                endPress(PressEnd.LIFT, event)
                releaseHeldShift()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                endPress(PressEnd.SYSTEM_CANCEL, event)
                releaseHeldShift()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun startPointerPress(x: Float, y: Float, eventTimeMs: Long, contact: TouchContactInfo) {
        lastX = x
        lastY = y
        // Freeze continuation geometry for the lifetime of this pointer so late advice never shifts ownership under a finger.
        val frozenCont = liveContinuationSnapshot
        frozenPressContinuation = frozenCont
        val basePos = findBaseKeyAt(x, y)
        val hit = frozenCont?.resolveHit(x, y, basePos)
            ?: ContinuationGeometry.HitResolution(basePos, transferred = false, originalOwner = basePos)
        val (row, col) = hit.owner
        val keyDef = if (row >= 0 && col >= 0) keyDefs[row][col] else null
        if (keyDef == null || keyDef.isSpacer) {
            gestureState = PointerGestureState.Idle
            return
        }
        gestureState = when {
            keyDef.code == KeyCode.SPACE -> PointerGestureState.SpaceLocked(
                row = row,
                col = col,
                downX = x,
                downY = y,
                downTimeMs = eventTimeMs,
                contact = contact,
            )
            keyDef.code == KeyCode.DELETE -> PointerGestureState.BackspaceSwipe(
                row = row,
                col = col,
                downX = x,
                downY = y,
                downTimeMs = eventTimeMs,
                contact = contact,
            )
            keyDef.code in KeyCode.ARROWS && keyDef.flickActionCode != 0 -> PointerGestureState.ArrowFlick(
                row = row,
                col = col,
                arrowCode = keyDef.code,
                flickActionCode = keyDef.flickActionCode,
                downX = x,
                downY = y,
                downTimeMs = eventTimeMs,
                contact = contact,
            )
            else -> {
                val swipeOk = slideTypingEnabled &&
                    qwertyDesign.supportsQwertySwipe &&
                    currentLayout == KeyboardLayout.QWERTY &&
                    coordMapper != null &&
                    isSwipeLetterKey(keyDef)
                if (swipeOk) {
                    swipePointsX.add(x)
                    swipePointsY.add(y)
                    swipePointTimesMs.add(0L)
                }
                val paintedBox = baseKeyRects.getOrNull(row)?.getOrNull(col)
                val activeFreeFace = qwertyDesign.board?.face?.takeIf {
                    freeBoardOnScreen != null && it != com.fuseki.mcpheekeyboard.board.FreeBoard.FACE_PLAIN
                }
                val flickTracker = if (
                    cornerFlickEnabled &&
                    !hit.transferred &&
                    currentLayout == KeyboardLayout.QWERTY &&
                    keyDef.isLetterKey &&
                    activeFreeFace == null &&
                    MergedFlickTracker.supportsSlotCount(keyDef.mergedChars.length) &&
                    paintedBox != null &&
                    x >= paintedBox.left && x <= paintedBox.right &&
                    y >= paintedBox.top && y <= paintedBox.bottom
                ) {
                    MergedFlickTracker(
                        slots = keyDef.orderedMergedChars(alphabeticalWithinKey).toList(),
                        uppercase = shiftMode != ShiftMode.OFF,
                        downX = x,
                        downY = y,
                        downTimeMs = eventTimeMs,
                        boxLeft = paintedBox.left,
                        boxTop = paintedBox.top,
                        boxRight = paintedBox.right,
                        boxBottom = paintedBox.bottom,
                        touchSlopPx = touchSlopPx,
                    )
                } else {
                    null
                }
                PointerGestureState.KeyPressed(
                    startRow = row,
                    startCol = col,
                    startKey = keyDef,
                    downX = x,
                    downY = y,
                    downTimeMs = eventTimeMs,
                    contact = contact,
                    swipeEligible = swipeOk,
                    flick = flickTracker,
                    transferredHit = hit.transferred,
                    originalOwner = hit.originalOwner.takeIf { hit.transferred },
                )
            }
        }
        if (hapticsEnabled) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        val rect = keyRects[row][col]
        showKeyPreview(keyDef, rect)
        scheduleHoldAction(keyDef, rect)
        invalidate()
    }

    /** [press] as it was recorded from its touch-down to ([upX], [upY]) at [upTimeMs]. */
    private fun metricsOf(
        press: Press,
        upX: Float?,
        upY: Float?,
        upTimeMs: Long,
        repeatIndex: Int = 0,
        rolloverRelease: Boolean = false,
    ): KeyTapMetrics {
        val keyDef = keyDefs.getOrNull(press.row)?.getOrNull(press.col)
        val rect = keyRects.getOrNull(press.row)?.getOrNull(press.col)
        return KeyTapMetrics(
            downTsMs = press.downTimeMs,
            upTsMs = upTimeMs,
            durationMs = (upTimeMs - press.downTimeMs).coerceAtLeast(0L),
            downX = press.downX,
            downY = press.downY,
            upX = upX,
            upY = upY,
            keyRow = press.row.takeIf { keyDef != null },
            keyCol = press.col.takeIf { keyDef != null },
            keyCenterX = rect?.centerX(),
            keyCenterY = rect?.centerY(),
            keyWidthPx = rect?.width(),
            keyHeightPx = rect?.height(),
            mergedChars = keyDef?.mergedChars?.ifEmpty { null },
            kbWidthPx = width.takeIf { it > 0 },
            kbHeightPx = height.takeIf { it > 0 },
            eventMonoMs = upTimeMs,
            gestureId = press.contact.gestureId,
            pointerId = press.contact.pointerId,
            repeatIndex = repeatIndex,
            rolloverRelease = rolloverRelease,
            touchAngleRad = press.contact.orientationRad,
            touchMajorPx = press.contact.touchMajorPx,
            touchMinorPx = press.contact.touchMinorPx,
            touchPressure = press.contact.pressure,
            adaptedActive = letterBoard != null,
            layerBefore = press.contact.layerBefore,
            geometryId = canonicalGeometryId,
            keyChanged = if (keyDef != null) press.keyChanged else null,
        )
    }

    /**
     * Where on its key [press] went down, in canonical coordinates; null off the letter layout, and for
     * a press that went down on another key: that point would tell the decoder and touch calibration
     * that this key is pressed where its neighbour is.
     */
    private fun canonicalTapOf(press: Press): SwipePoint? {
        if (press is PointerGestureState.KeyPressed && press.transferredHit) return null
        return if (currentLayout == KeyboardLayout.QWERTY && !press.keyChanged) {
            coordMapper?.toCanonical(press.downX, press.downY)
        } else {
            null
        }
    }

    private fun commitPressedKey(press: Press, upX: Float?, upY: Float?, upTimeMs: Long, rolloverRelease: Boolean) {
        val keyDef = keyDefs.getOrNull(press.row)?.getOrNull(press.col) ?: return
        if (keyDef.isSpacer) return
        listener?.onKeyPress(
            keyDef.code,
            emitLabelOf(keyDef),
            canonicalTapOf(press),
            metricsOf(press, upX, upY, upTimeMs, rolloverRelease = rolloverRelease),
        )
    }

    private fun emitLabelOf(keyDef: KeyDef): String = if (keyDef.mergedChars.isNotEmpty()) {
        keyDef.primaryLetter?.toString() ?: keyDef.label
    } else {
        keyDef.label
    }

    /** Ends a live [PointerGestureState.KeyPressed] mid-gesture: reports it, then drops its key. */
    private fun cancelKeyPress(
        st: PointerGestureState.KeyPressed,
        reason: KeyboardHitTester.PressCancelReason,
        cancelX: Float,
        cancelY: Float,
        cancelTimeMs: Long,
        target: Pair<Int, Int>,
    ) {
        reportPressCancel(st, reason, cancelX, cancelY, cancelTimeMs, target)
        cancelHoldRunnables()
        dismissKeyPreview()
        st.cancel()
        invalidate()
    }

    /**
     * Reports a press that ends without typing. [target] is the key under the cancel point (null
     * when unknown).
     */
    private fun reportPressCancel(
        press: Press,
        reason: KeyboardHitTester.PressCancelReason,
        cancelX: Float?,
        cancelY: Float?,
        cancelTimeMs: Long,
        target: Pair<Int, Int>?,
    ) {
        val keyDef = keyDefs.getOrNull(press.row)?.getOrNull(press.col)
        val targetDef = target?.let { (r, c) -> keyDefs.getOrNull(r)?.getOrNull(c) }?.takeUnless { it.isSpacer }
        listener?.onKeyPressCancelled(
            KeyPressCancel(
                reason = reason,
                keyCode = keyDef?.code ?: 0,
                keyLabel = keyDef?.let { emitLabelOf(it) } ?: "",
                targetKeyCode = targetDef?.code,
                metrics = metricsOf(press, cancelX, cancelY, cancelTimeMs),
            ),
        )
    }

    /** Ends the followed press where its finger is in [event]; see [outcomeAt] for what it then does. */
    private fun endPress(end: PressEnd, event: MotionEvent) {
        val initial = gestureState
        if (initial !is Press) {
            clearTouchState()
            return
        }
        val idx = event.findPointerIndex(activePointerId)
        val x = if (idx >= 0) event.getX(idx) else null
        val y = if (idx >= 0) event.getY(idx) else null
        val timeMs = event.eventTime
        val keyUnderFinger = if (x != null && y != null) findKeyAt(x, y) else null
        val rollover = end == PressEnd.OTHER_FINGER
        val frozenCont = frozenPressContinuation
        if (initial is PointerGestureState.BackspaceScrub && end == PressEnd.LIFT && x != null) {
            initial.track.moveBy(x - initial.lastX)
        }
        var activeState: PointerGestureState = initial
        var activePress: Press = initial
        // Process final historical samples and endpoint before outcome resolution (handles quick DOWN-UP and last-sample swipes).
        if (initial is PointerGestureState.KeyPressed && end == PressEnd.LIFT && idx >= 0 && x != null && y != null && initial.row >= 0 && !initial.didRepeat) {
            val stepPx = TRAIL_SAMPLE_STEP_DP * density
            val mapper = coordMapper
            val flick = initial.flick
            var escalatedToSwipe = false
            if (initial.swipeEligible) {
                for (h in 0 until event.historySize) {
                    val hx = event.getHistoricalX(idx, h)
                    val hy = event.getHistoricalY(idx, h)
                    val hDt = (event.getHistoricalEventTime(h) - initial.downTimeMs).coerceAtLeast(0L)
                    initial.swipeTotalGridDist += recordSwipeSample(hx, hy, stepPx, hDt)
                    val hPos = findBaseKeyAt(hx, hy)
                    if (flick != null) flick.onSample(hx, hy, hPos.first == initial.startRow && hPos.second == initial.startCol)
                    if (mapper != null && hy >= mapper.letterBandTop && hy <= mapper.letterBandBottom && hPos.first >= 0 && hPos.second >= 0) {
                        initial.swipeLetterVisits.visit(keyDefs[hPos.first][hPos.second])
                    }
                }
                initial.swipeTotalGridDist += recordSwipeSample(x, y, stepPx, (timeMs - initial.downTimeMs).coerceAtLeast(0L))
                val endBase = findBaseKeyAt(x, y)
                if (mapper != null && y >= mapper.letterBandTop && y <= mapper.letterBandBottom) {
                    if (endBase.first >= 0 && endBase.second >= 0) initial.swipeLetterVisits.visit(keyDefs[endBase.first][endBase.second])
                    val leftStartKey = endBase.first != initial.row || endBase.second != initial.col
                    val netGridDist = hypot((x - initial.downX) / mapper.unitW, (y - initial.downY) / mapper.unitH)
                    val durationMs = (timeMs - initial.downTimeMs).coerceAtLeast(0L)
                    if (
                        KeyboardHitTester.shouldStartSwipe(
                            leftStartKey = leftStartKey,
                            netGridDist = netGridDist,
                            totalGridDist = initial.swipeTotalGridDist,
                            inActiveTapWord = inActiveTapWord,
                            distinctKeysVisited = initial.swipeLetterVisits.count,
                            durationMs = durationMs,
                        )
                    ) {
                        flick?.disqualify()
                        val sw = PointerGestureState.SwipeActive(initial.downX, initial.downY, initial.downTimeMs, initial.contact)
                        activeState = sw
                        activePress = sw
                        gestureState = sw
                        escalatedToSwipe = true
                    }
                }
                if (!escalatedToSwipe && flick != null && !initial.keyChanged) {
                    initial.resolvedFlick = flick.classifyLift(x, y, timeMs, endBase.first == initial.startRow && endBase.second == initial.startCol)
                }
            } else if (flick != null && !initial.keyChanged) {
                for (h in 0 until event.historySize) {
                    val hx = event.getHistoricalX(idx, h)
                    val hy = event.getHistoricalY(idx, h)
                    val hPos = findBaseKeyAt(hx, hy)
                    flick.onSample(hx, hy, hPos.first == initial.startRow && hPos.second == initial.startCol)
                }
                val endBase = findBaseKeyAt(x, y)
                initial.resolvedFlick = flick.classifyLift(x, y, timeMs, endBase.first == initial.startRow && endBase.second == initial.startCol)
            }
        }
        val outcome = activeState.outcomeAt(end, keyUnderFinger)
        val trace = if (outcome == PressOutcome.DecodeSwipe) takeSwipeTrace(activePress, x, y, timeMs) else null
        clearTouchState(cancelActiveScrub = false)
        when (outcome) {
            PressOutcome.None -> Unit
            PressOutcome.TypeKey -> {
                if (activePress is PointerGestureState.KeyPressed && activePress.transferredHit && frozenCont != null) {
                    val orig = activePress.originalOwner
                    val origCode = orig?.let { keyDefs.getOrNull(it.first)?.getOrNull(it.second)?.code } ?: 0
                    val finalCode = keyDefs.getOrNull(activePress.row)?.getOrNull(activePress.col)?.code ?: 0
                    listener?.onContinuationTransfer(
                        originalKeyCode = origCode,
                        finalKeyCode = finalCode,
                        exactLongerCount = frozenCont.advice.exactLongerCount,
                        modeId = frozenCont.mode.id,
                    )
                }
                commitPressedKey(activePress, x, y, timeMs, rolloverRelease = rollover)
                if (rollover && keyDefs.getOrNull(activePress.row)?.getOrNull(activePress.col)?.code == KeyCode.SHIFT) holdShift(activePress.contact.pointerId)
            }
            is PressOutcome.TypeFlickCharacter -> listener?.onKeyFlickCommit(
                charText = outcome.text,
                slot = outcome.slot,
                canonicalTap = canonicalTapOf(activePress),
                tapMetrics = metricsOf(activePress, x, y, timeMs, rolloverRelease = false),
            )
            is PressOutcome.TypePopupCharacter -> listener?.onKeyLongPressCommit(
                outcome.text,
                canonicalTapOf(activePress),
                metricsOf(activePress, x, y, timeMs, rolloverRelease = rollover),
            )
            PressOutcome.DecodeSwipe -> if (trace != null) {
                listener?.onSwipeGesture(trace.first, trace.second, metricsOf(activePress, x, y, timeMs, rolloverRelease = rollover))
            }
            is PressOutcome.CommitBackspaceScrub -> listener?.onBackspaceScrubCommit(
                outcome.step,
                metricsOf(activePress, x, y, timeMs, rolloverRelease = rollover),
            )
            PressOutcome.CancelBackspaceScrub -> listener?.onBackspaceScrubCancel()
            is PressOutcome.Cancel -> reportPressCancel(activePress, outcome.reason, x, y, timeMs, keyUnderFinger)
        }
    }

    /**
     * The canonical points and times of the slide-typing trace [press], ended at ([x], [y]); null when
     * it has fewer than two points or no letters are painted.
     */
    private fun takeSwipeTrace(press: Press, x: Float?, y: Float?, timeMs: Long): Pair<List<SwipePoint>, List<Long>>? {
        if (x != null && y != null) {
            recordSwipeSample(x, y, minStepPx = 0.5f, dtMs = (timeMs - press.downTimeMs).coerceAtLeast(0L))
        }
        val mapper = coordMapper ?: return null
        if (swipePointsX.size < 2) return null
        val points = List(swipePointsX.size) { i -> mapper.toCanonical(swipePointsX[i], swipePointsY[i]) }
        return points to ArrayList(swipePointTimesMs)
    }

    override fun onDetachedFromWindow() {
        releaseHeldShift()
        clearTouchState()
        staticKeysBitmap?.recycle()
        staticKeysBitmap = null
        staticKeysCanvas = null
        staticBitmapDirty = true
        super.onDetachedFromWindow()
    }

    fun dismissPopups() {
        releaseHeldShift()
        clearTouchState()
    }

    private fun holdShift(pointerId: Int) {
        heldShiftPointerId = pointerId
        listener?.onShiftHeld(true)
    }

    private fun releaseHeldShift() {
        if (heldShiftPointerId == MotionEvent.INVALID_POINTER_ID) return
        heldShiftPointerId = MotionEvent.INVALID_POINTER_ID
        listener?.onShiftHeld(false)
    }

    private fun clearTouchState(cancelActiveScrub: Boolean = true) {
        val hadScrub = cancelActiveScrub && gestureState is PointerGestureState.BackspaceScrub
        cancelHoldRunnables()
        dismissKeyPreview()
        dismissLongPressPopup()
        gestureState = PointerGestureState.Idle
        frozenPressContinuation = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        lastX = 0f
        lastY = 0f
        swipePointsX.clear()
        swipePointsY.clear()
        swipePointTimesMs.clear()
        invalidate()
        if (hadScrub) {
            listener?.onBackspaceScrubCancel()
        }
    }

    private fun recordSwipeSample(x: Float, y: Float, minStepPx: Float, dtMs: Long): Float {
        if (swipePointsX.isEmpty()) {
            swipePointsX.add(x)
            swipePointsY.add(y)
            swipePointTimesMs.add(dtMs)
            return 0f
        }
        val prevX = swipePointsX[swipePointsX.size - 1]
        val prevY = swipePointsY[swipePointsY.size - 1]
        val step = hypot(x - prevX, y - prevY)
        if (step < minStepPx) return 0f
        val mapper = coordMapper
        val gridDelta = if (mapper != null) {
            hypot((x - prevX) / mapper.unitW, (y - prevY) / mapper.unitH)
        } else {
            val fallback = 40f * density
            step / fallback
        }
        if (swipePointsX.size < MAX_SWIPE_SAMPLES) {
            swipePointsX.add(x)
            swipePointsY.add(y)
            swipePointTimesMs.add(dtMs)
        }
        return gridDelta
    }

    private fun drawSwipeTrail(canvas: Canvas) {
        val n = swipePointsX.size
        val startSeg = (n - 1 - TRAIL_MAX_SEGMENTS).coerceAtLeast(0)
        val totalSegs = (n - 1 - startSeg).coerceAtLeast(1)
        val density = resources.displayMetrics.density
        val minWidthPx = 2.0f * density
        val maxWidthPx = 7.5f * density

        for (i in startSeg until n - 1) {
            val progress = (i - startSeg + 1).toFloat() / totalSegs.toFloat()
            trailPaint.strokeWidth = minWidthPx + (maxWidthPx - minWidthPx) * progress
            trailPaint.alpha = (45f + (235f - 45f) * progress).roundToInt()
            canvas.drawLine(
                swipePointsX[i],
                swipePointsY[i],
                swipePointsX[i + 1],
                swipePointsY[i + 1],
                trailPaint,
            )
        }
    }

    private fun drawBackspaceScrubTrack(canvas: Canvas, st: PointerGestureState.BackspaceScrub) {
        val bsRect = keyRects.getOrNull(st.row)?.getOrNull(st.col) ?: return
        val track = st.track

        // Cover Backspace's row cleanly so the keys morph into the full-width ruler track.
        if (freeBoardOnScreen == null) {
            val rowRects = keyRects.getOrNull(st.row)
            val rowTop = rowRects?.minOfOrNull { it.top } ?: bsRect.top
            val rowBottom = rowRects?.maxOfOrNull { it.bottom } ?: bsRect.bottom
            keyPaint.color = keyboardBgColor
            canvas.drawRect(
                0f,
                (rowTop - keyMarginV * 0.5f).coerceAtLeast(0f),
                width.toFloat(),
                (rowBottom + keyMarginV * 0.5f + 1.5f * density).coerceAtMost(height.toFloat()),
                keyPaint,
            )
        }

        scrubTrackRect.set(track.trackLeft, bsRect.top, track.trackRight, bsRect.bottom)
        keyShadowRect.set(
            scrubTrackRect.left,
            scrubTrackRect.top + 1.2f * density,
            scrubTrackRect.right,
            scrubTrackRect.bottom + 1.2f * density,
        )
        canvas.drawRoundRect(keyShadowRect, keyCornerRadius, keyCornerRadius, keyShadowPaint)

        keyPaint.color = keyBgColor
        canvas.drawRoundRect(scrubTrackRect, keyCornerRadius, keyCornerRadius, keyPaint)

        val thumbCenterX = track.thumbCenterX
        val isActive = track.currentStep > 0

        scrubTrackPath.reset()
        scrubTrackPath.addRoundRect(scrubTrackRect, keyCornerRadius, keyCornerRadius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(scrubTrackPath)

        if (isActive) {
            scrubFillRect.set(thumbCenterX, scrubTrackRect.top, scrubTrackRect.right, scrubTrackRect.bottom)
            keyPaint.color = shiftOneShotBgColor
            canvas.drawRect(scrubFillRect, keyPaint)
        }

        val halfStep = track.stepPx * 0.5f
        if (halfStep >= 2f * density) {
            val tickInset = 8f * density
            val minX = scrubTrackRect.left + tickInset
            val maxX = scrubTrackRect.right - tickInset
            val anchorTickX = track.restCenterX - track.activatePx
            val kMin = kotlin.math.ceil((anchorTickX - maxX) / halfStep).toInt()
            val kMax = kotlin.math.floor((anchorTickX - minX) / halfStep).toInt()
            val cy = scrubTrackRect.centerY()
            val majorHalfH = scrubTrackRect.height() * 0.21f
            val minorHalfH = scrubTrackRect.height() * 0.11f
            for (k in kMin..kMax) {
                val tickX = anchorTickX - k * halfStep
                if (tickX < minX || tickX > maxX) continue
                val isMajor = k % 2 == 0
                val stepIndex = if (k < 0) 0 else 1 + (k + 1) / 2
                when {
                    isActive && tickX > thumbCenterX -> {
                        scrubTickPaint.color = actionBgColor
                        scrubTickPaint.alpha = if (isMajor) 105 else 68
                    }
                    stepIndex <= track.reachableSteps -> {
                        scrubTickPaint.color = keyHintColor
                        scrubTickPaint.alpha = if (isMajor) 115 else 72
                    }
                    else -> {
                        scrubTickPaint.color = keyRareTextColor
                        scrubTickPaint.alpha = if (isMajor) 52 else 34
                    }
                }
                scrubTickPaint.strokeWidth = (if (isMajor) 1.5f else 1.1f) * density
                val halfH = if (isMajor) majorHalfH else minorHalfH
                canvas.drawLine(tickX, cy - halfH, tickX, cy + halfH, scrubTickPaint)
            }
        }
        canvas.restore()

        canvas.drawRoundRect(scrubTrackRect, keyCornerRadius, keyCornerRadius, keyBorderPaint)

        val halfThumb = track.thumbWidth * 0.5f
        scrubThumbRect.set(thumbCenterX - halfThumb, bsRect.top, thumbCenterX + halfThumb, bsRect.bottom)
        keyShadowRect.set(
            scrubThumbRect.left,
            scrubThumbRect.top + 1.2f * density,
            scrubThumbRect.right,
            scrubThumbRect.bottom + 1.2f * density,
        )
        canvas.drawRoundRect(keyShadowRect, keyCornerRadius, keyCornerRadius, keyShadowPaint)

        keyPaint.color = if (isActive) actionBgColor else specialBgColor
        canvas.drawRoundRect(scrubThumbRect, keyCornerRadius, keyCornerRadius, keyPaint)
        if (!isActive) {
            canvas.drawRoundRect(scrubThumbRect, keyCornerRadius, keyCornerRadius, keyBorderPaint)
        }
        val iconColor = if (isActive) keyTextOnAccent else keyTextColor
        drawBackspaceIcon(canvas, thumbCenterX, scrubThumbRect.centerY(), iconColor, track.thumbWidth)
    }

    private fun isSwipeLetterKey(keyDef: KeyDef): Boolean = keyDef.isLetterKey

    private fun scheduleHoldAction(keyDef: KeyDef, rect: RectF) {
        cancelHoldRunnables()
        if (keyDef.code in KeyCode.REPEATING) {
            val repeatCode = keyDef.code
            val repeatLabel = keyDef.label
            val repeater = object : Runnable {
                override fun run() {
                    val press = gestureState as? Press ?: return
                    val repeatIndex = when (press) {
                        is PointerGestureState.KeyPressed -> {
                            press.didRepeat = true
                            ++press.repeatCount
                        }
                        is PointerGestureState.BackspaceSwipe -> {
                            press.didRepeat = true
                            ++press.repeatCount
                        }
                        is PointerGestureState.ArrowFlick -> {
                            press.didRepeat = true
                            ++press.repeatCount
                        }
                        else -> return
                    }
                    val metrics = metricsOf(press, lastX, lastY, android.os.SystemClock.uptimeMillis(), repeatIndex = repeatIndex)
                    listener?.onKeyPress(repeatCode, repeatLabel, canonicalTapOf(press), metrics)
                    postDelayed(this, DELETE_REPEAT_MS)
                }
            }
            deleteRepeatRunnable = repeater
            postDelayed(repeater, HOLD_DELAY_MS)
        } else if (keyDef.effectiveLongPressChars(alphabeticalWithinKey).isNotEmpty() && !keyDef.isSpecial) {
            val runner = Runnable {
                val kp = gestureState as? PointerGestureState.KeyPressed ?: return@Runnable
                kp.flick?.disqualify()
                dismissKeyPreview()
                gestureState = PointerGestureState.LongPressPopupActive(kp, showLongPressPopup(keyDef, rect))
                invalidate()
            }
            longPressRunnable = runner
            postDelayed(runner, HOLD_DELAY_MS)
        }
    }

    private fun cancelHoldRunnables() {
        longPressRunnable?.let { removeCallbacks(it) }
        longPressRunnable = null
        deleteRepeatRunnable?.let { removeCallbacks(it) }
        deleteRepeatRunnable = null
    }

    private fun showKeyPreview(keyDef: KeyDef, rect: RectF) {
        val overlay = previewOverlay ?: return
        if (keyDef.isSpecial || keyDef.isSpacer || keyDef.code == KeyCode.SPACE) {
            dismissKeyPreview()
            return
        }
        val density = resources.displayMetrics.density
        val w = if (overlay.width > 0) overlay.width.toFloat() else 46f * density
        val h = if (overlay.height > 0) overlay.height.toFloat() else 52f * density
        val parentW = ((overlay.parent as? View)?.width ?: width).toFloat()
        val maxX = (parentW - w).coerceAtLeast(0f)
        val x = (left + rect.centerX() - w / 2f).coerceIn(0f, maxX)
        val y = (top + rect.top - h - 6f * density).coerceAtLeast(0f)
        val label = displayLabelFor(keyDef)
        if (overlay.text?.toString() != label) {
            overlay.text = label
        }
        overlay.translationX = x
        overlay.translationY = y
        if (overlay.visibility != View.VISIBLE) {
            overlay.visibility = View.VISIBLE
        }
    }

    private fun updateFlickPreviewOverlay(st: PointerGestureState.KeyPressed) {
        val overlay = previewOverlay ?: return
        val flick = st.flick ?: return
        val slot = flick.previewSlot
        val label = if (slot != null && slot in flick.slots.indices) {
            val ch = flick.slots[slot]
            if (alwaysUppercaseKeys || shiftMode != ShiftMode.OFF) ch.uppercaseChar().toString() else ch.lowercaseChar().toString()
        } else {
            displayLabelFor(st.key)
        }
        if (overlay.text?.toString() != label) {
            overlay.text = label
        }
    }

    private fun dismissKeyPreview() {
        previewOverlay?.let { overlay ->
            if (overlay.visibility != View.INVISIBLE) {
                overlay.visibility = View.INVISIBLE
            }
        }
    }

    private fun showLongPressPopup(keyDef: KeyDef, rect: RectF): LongPressSelection {
        dismissLongPressPopup()
        val chars = keyDef.effectiveLongPressChars(alphabeticalWithinKey).map { c ->
            val s = c.toString()
            if (shiftMode != ShiftMode.OFF && s.length == 1 && s[0].isLetter()) s.uppercase() else s
        }

        val density = resources.displayMetrics.density
        val padH = (4 * density).toInt()
        val edgeMargin = (4 * density).toInt()
        val defaultIndex = keyDef.defaultLongPressIndex(alphabeticalWithinKey)
        val popupLayout = KeyboardHitTester.layoutPopupHorizontal(
            viewWidthPx = width,
            anchorCenterXInView = lastX.coerceIn(rect.left, rect.right),
            itemCount = chars.size,
            preferredCellWidthPx = (38 * density).toInt(),
            horizontalPaddingPx = padH * 2,
            edgeMarginPx = edgeMargin,
            defaultIndex = defaultIndex,
        )
        val cellW = popupLayout.cellWidthPx
        val cellH = (44 * density).toInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(padH, padH, padH, padH)
            background = GradientDrawable().apply {
                setColor(popupBgColor)
                cornerRadius = 8f * density
                setStroke((1 * density).toInt(), keyBorderColor)
            }
        }
        val cells = chars.map { ch ->
            TextView(context).apply {
                text = ch
                gravity = Gravity.CENTER
                setTextColor(keyTextColor)
                textSize = 19f
                layoutParams = LinearLayout.LayoutParams(cellW, cellH)
            }.also { container.addView(it) }
        }

        val totalH = cellH + padH * 2
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val x = loc[0] + popupLayout.xInViewPx
        val y = (loc[1] + rect.top - totalH - 6 * density).toInt()

        longPressCells = cells
        paintLongPressCells(defaultIndex)

        longPressPopup = PopupWindow(
            container,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false,
        ).apply {
            isTouchable = false
            isClippingEnabled = false
            showAtLocation(this@KeyboardView, Gravity.NO_GRAVITY, x, y)
        }
        return LongPressSelection(
            characters = chars,
            firstCellLeft = (popupLayout.xInViewPx + padH).toFloat(),
            cellWidth = cellW.toFloat(),
            defaultIndex = defaultIndex,
            openedAt = lastX,
            slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        )
    }

    private fun paintLongPressCells(index: Int) {
        val density = resources.displayMetrics.density
        longPressCells.forEachIndexed { i, tv ->
            if (i == index) {
                tv.setTextColor(keyTextOnAccent)
                tv.background = GradientDrawable().apply {
                    setColor(actionBgColor)
                    cornerRadius = 6f * density
                }
            } else {
                tv.setTextColor(keyTextColor)
                tv.background = null
            }
        }
    }

    private fun dismissLongPressPopup() {
        longPressPopup?.takeIf { it.isShowing }?.dismiss()
        longPressPopup = null
        longPressCells = emptyList()
    }

    private fun findBaseKeyAt(x: Float, y: Float): Pair<Int, Int> {
        freeBoardOnScreen?.let { return it.pressed.keyAt(x.toDouble(), y.toDouble()) }
        val painted = KeyboardHitTester.findNearestKey(keyHitBoxes, x, y, height.toFloat(), keyMarginV)
        return letterBoard?.keyAt(painted, x, y) ?: painted
    }

    private fun findKeyAt(x: Float, y: Float): Pair<Int, Int> {
        val base = findBaseKeyAt(x, y)
        val snap = frozenPressContinuation ?: liveContinuationSnapshot
        return snap?.resolveHit(x, y, base)?.owner ?: base
    }

    companion object {
        private const val TAG = "KeyboardView"
        private const val HOLD_DELAY_MS = 380L
        private const val DELETE_REPEAT_MS = 55L
        private const val TRAIL_SAMPLE_STEP_DP = 3.5f
        private const val TRAIL_MAX_SEGMENTS = 26
        private const val MAX_SWIPE_SAMPLES = 512
        private const val BOTTOM_ROW_EXTRA_PAINT_DP = 8f
        private const val BOTTOM_ROW_MARGIN_H_DP = 3f
        private const val ARROW_FLICK_DP = 20f
        private const val BACKSPACE_SCRUB_ACTIVATE_DP = 22f
        private const val BACKSPACE_SCRUB_STEP_DP = 26f
        private const val BACKSPACE_SCRUB_HYSTERESIS_DP = 6f
        private const val BACKSPACE_SCRUB_MIN_THUMB_DP = 48f
        private const val BACKSPACE_SCRUB_MAX_THUMB_DP = 68f
        private const val SPACE_TRACKPAD_ACTIVATE_DP = 30f
        private const val SPACE_TRACKPAD_STEP_DP = 13f
        private const val MERGED_LETTER_SPACING = 0.05f
        private val OPTICALLY_CENTERED_GLYPHS = setOf(",", ".", "\u2190", "\u2192", "\u2191", "\u2193")
        private val QWERTY_HOME: Map<Char, Pair<Float, Float>> = mapOf(
            'q' to (0.05f to 0.16f), 'w' to (0.15f to 0.16f), 'e' to (0.25f to 0.16f), 'r' to (0.35f to 0.16f), 't' to (0.45f to 0.16f),
            'y' to (0.55f to 0.16f), 'u' to (0.65f to 0.16f), 'i' to (0.75f to 0.16f), 'o' to (0.85f to 0.16f), 'p' to (0.95f to 0.16f),
            'a' to (0.09f to 0.50f), 's' to (0.19f to 0.50f), 'd' to (0.29f to 0.50f), 'f' to (0.39f to 0.50f), 'g' to (0.49f to 0.50f),
            'h' to (0.59f to 0.50f), 'j' to (0.69f to 0.50f), 'k' to (0.79f to 0.50f), 'l' to (0.89f to 0.50f),
            'z' to (0.16f to 0.84f), 'x' to (0.26f to 0.84f), 'c' to (0.36f to 0.84f), 'v' to (0.46f to 0.84f),
            'b' to (0.56f to 0.84f), 'n' to (0.66f to 0.84f), 'm' to (0.76f to 0.84f),
        )
    }
}
