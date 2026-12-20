package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.R
import com.fuseki.mcpheekeyboard.mcphee.ShiftMode
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.telemetry.TelemetryIds
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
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
        fun onSwipeGesture(
            points: List<SwipePoint>,
            pointTimesMs: List<Long> = emptyList(),
            tapMetrics: KeyTapMetrics? = null,
        )
        fun onCursorStep(deltaChars: Int, tapMetrics: KeyTapMetrics? = null)
        fun onBackspaceSwipeDeleteWord(tapMetrics: KeyTapMetrics? = null)
        fun onKeyPressCancelled(cancel: KeyPressCancel)
    }

    private data class TouchContactInfo(
        val gestureId: String,
        val pointerId: Int,
        val orientationRad: Float,
        val touchMajorPx: Float,
        val touchMinorPx: Float,
        val pressure: Float,
        val layerBefore: String,
    )

    private sealed class PointerGestureState {
        object Idle : PointerGestureState()

        data class KeyPressed(
            var row: Int,
            var col: Int,
            val startKeyCode: Int,
            val downX: Float,
            val downY: Float,
            val downTimeMs: Long,
            val contact: TouchContactInfo,
            var didRepeat: Boolean = false,
            var repeatCount: Int = 0,
            val swipeEligible: Boolean = false,
            var swipeTotalGridDist: Float = 0f,
            var swipeLastVisitedKeyCode: Int = startKeyCode,
            var swipeDistinctKeysVisited: Int = if (startKeyCode != 0) 1 else 0,
        ) : PointerGestureState()

        data class SpaceLocked(
            val row: Int,
            val col: Int,
            val downX: Float,
            val downY: Float,
            val downTimeMs: Long,
            val contact: TouchContactInfo,
        ) : PointerGestureState()

        data class SpaceTrackpad(
            val row: Int,
            val col: Int,
            val downX: Float,
            val downY: Float,
            val downTimeMs: Long,
            val contact: TouchContactInfo,
            var lastX: Float,
            var accumX: Float = 0f,
            var stepCount: Int = 0,
        ) : PointerGestureState()

        data class BackspaceSwipe(
            val row: Int,
            val col: Int,
            val downX: Float,
            val downY: Float,
            val downTimeMs: Long,
            val contact: TouchContactInfo,
            var didRepeat: Boolean = false,
            var repeatCount: Int = 0,
            var didWordDelete: Boolean = false,
        ) : PointerGestureState()

        data class ArrowFlick(
            val row: Int,
            val col: Int,
            val arrowCode: Int,
            val flickActionCode: Int,
            val downX: Float,
            val downY: Float,
            val downTimeMs: Long,
            val contact: TouchContactInfo,
            var didRepeat: Boolean = false,
            var repeatCount: Int = 0,
            var didFlick: Boolean = false,
        ) : PointerGestureState()

        data class LongPressPopupActive(
            val row: Int,
            val col: Int,
            val downX: Float,
            val downY: Float,
            val downTimeMs: Long,
            val rect: RectF,
            val mergedChars: String?,
            val contact: TouchContactInfo,
        ) : PointerGestureState()

        data class SwipeActive(
            val downX: Float,
            val downY: Float,
            val downTimeMs: Long,
            val contact: TouchContactInfo,
        ) : PointerGestureState()
    }

    private var listener: KeyboardActionListener? = null

    var currentLayout: KeyboardLayout = KeyboardLayout.QWERTY
        private set
    private var qwertyDesign: PrefsStore.QwertyDesign = PrefsStore.QwertyDesign.A1_INVERTED_T
    private var shiftMode: ShiftMode = ShiftMode.OFF
    private var includeNumberRow: Boolean = false
    private var alphabeticalWithinKey: Boolean = false
    private var spreadKeyLetters: Boolean = false
    private var vowelAccentEnabled: Boolean = false
    private var muteRareLetters: Boolean = false
    private var alwaysUppercaseKeys: Boolean = false
    private var uniformBoardLetterTextSizePx: Float = 0f
    private var heightScale: Float = 1.0f
    private var hapticsEnabled: Boolean = true
    private var slideTypingEnabled: Boolean = true
    private var enterLabel: String = "\u21b5"
    private var touchAdaptMode: PrefsStore.TouchAdaptMode = PrefsStore.TouchAdaptMode.OFF
    private var touchCalibration: TouchCalibration.Profile = TouchCalibration.EMPTY

    private var keyDefs: List<List<KeyDef>> = KeyboardLayout.QWERTY.getRows(false, qwertyDesign)
    private var baseKeyRects: MutableList<MutableList<RectF>> = mutableListOf()
    private var keyRects: MutableList<MutableList<RectF>> = mutableListOf()
    private var keyHitBoxes: List<List<KeyHitBox>> = emptyList()
    private var voronoiLayout: TouchCalibration.VoronoiLayout? = null
    private var visualVoronoiLayout: TouchCalibration.VoronoiLayout? = null
    private var voronoiPaths: Map<Pair<Int, Int>, Path> = emptyMap()
    private var coordMapper: SwipeCoordMapper? = null
    private var extraBottomTouchPadPx: Int = 0

    private var gestureState: PointerGestureState = PointerGestureState.Idle
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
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
    private var longPressChars: List<String> = emptyList()
    private var longPressCells: List<TextView> = emptyList()
    private var longPressSelectedIndex: Int = -1
    private var longPressPopupX: Int = 0
    private var longPressCellWidthPx: Float = 0f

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
    private val keyTextColor = ContextCompat.getColor(context, R.color.key_text)
    private val keyTextOnAccent = ContextCompat.getColor(context, R.color.text_on_accent)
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
        refreshRows()
    }

    fun setQwertyDesign(design: PrefsStore.QwertyDesign) {
        if (qwertyDesign == design) return
        qwertyDesign = design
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

    fun setInActiveTapWord(active: Boolean) {
        inActiveTapWord = active
    }

    fun setShiftMode(mode: ShiftMode) {
        if (shiftMode == mode) return
        shiftMode = mode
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
        val row = keyDefs.getOrNull(rowIndex)
        if (row != null && row.isNotEmpty() && row.all { it.code in KeyCode.NAV_STRIP_CODES }) {
            return scaledKeyH * NAV_STRIP_HEIGHT_MULT
        }
        val fiveRowScale = if (
            currentLayout == KeyboardLayout.QWERTY &&
            (qwertyDesign == PrefsStore.QwertyDesign.R1_BIG8_QUASI ||
                qwertyDesign == PrefsStore.QwertyDesign.R4_KALQ ||
                qwertyDesign == PrefsStore.QwertyDesign.R5_ERNEST_SPLIT)
        ) {
            0.90f
        } else {
            1.0f
        }
        val baseH = scaledKeyH * fiveRowScale
        return if (rowIndex == rowCount - 1) {
            baseH * BOTTOM_ROW_HEIGHT_MULT + bottomRowExtraPaintPx()
        } else {
            baseH
        }
    }

    fun currentKeyboardHeightPx(): Int {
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
        calculateKeyPositions()
    }

    private fun calculateKeyPositions() {
        keyRects.clear()
        baseKeyRects.clear()
        val totalWidth = width.toFloat()
        if (totalWidth <= 0f) {
            keyHitBoxes = emptyList()
            voronoiLayout = null
            visualVoronoiLayout = null
            voronoiPaths = emptyMap()
            return
        }

        val hitBoxes = ArrayList<List<KeyHitBox>>(keyDefs.size)
        val allBaseBoxes = ArrayList<List<TouchCalibration.Box>>(keyDefs.size)
        val scaledKeyH = baseKeyHeight * heightScale
        val rowCount = keyDefs.size
        var y = keyMarginV * 0.72f
        for ((rowIdx, row) in keyDefs.withIndex()) {
            val rowH = rowHeightPx(rowIdx, rowCount, scaledKeyH)
            val rowGapH = if (rowIdx == rowCount - 1) bottomRowMarginH else keyMarginH
            val rowWidths = FloatArray(row.size) { row[it].width }
            val rowSpacers = BooleanArray(row.size) { row[it].isSpacer }
            val rowHitBoxes = KeyboardHitTester.computeRowKeyRects(
                widths = rowWidths,
                isSpacers = rowSpacers,
                totalWidth = totalWidth,
                rowTop = y,
                rowHeight = rowH,
                gapPx = rowGapH,
            )
            val rowBaseRects = ArrayList<RectF>(rowHitBoxes.size)
            val rowBaseBoxes = ArrayList<TouchCalibration.Box>(rowHitBoxes.size)
            for (box in rowHitBoxes) {
                rowBaseRects.add(RectF(box.left, box.top, box.right, box.bottom))
                rowBaseBoxes.add(TouchCalibration.Box(box.left, box.top, box.right, box.bottom))
            }
            baseKeyRects.add(rowBaseRects)
            keyRects.add(rowBaseRects.mapTo(mutableListOf()) { RectF(it) })
            allBaseBoxes.add(rowBaseBoxes)
            hitBoxes.add(rowHitBoxes)
            y += rowH + keyMarginV
        }
        keyHitBoxes = hitBoxes

        val adaptActive = currentLayout == KeyboardLayout.QWERTY &&
            touchCalibration.isReady &&
            touchAdaptMode != PrefsStore.TouchAdaptMode.OFF
        val builtVoronoi = if (adaptActive) {
            TouchCalibration.buildVoronoiLayout(
                keyDefs,
                allBaseBoxes,
                touchCalibration,
                marginPx = keyMarginH,
                shiftScale = 1.0f,
                verticalMarginPx = keyMarginV,
            )
        } else {
            null
        }
        voronoiLayout = builtVoronoi

        // Damp visible border morphing (0.45x) while keeping full-strength 1.0x invisible hitboxes so
        // eyes don't chase shifted visual keycaps further left over time.
        val builtVisualVoronoi = if (builtVoronoi != null && touchAdaptMode == PrefsStore.TouchAdaptMode.VISIBLE) {
            TouchCalibration.buildVoronoiLayout(
                keyDefs,
                allBaseBoxes,
                touchCalibration,
                marginPx = keyMarginH,
                shiftScale = VISIBLE_BORDER_SHIFT_SCALE,
                verticalMarginPx = keyMarginV,
            )
        } else {
            null
        }
        visualVoronoiLayout = builtVisualVoronoi

        if (builtVisualVoronoi != null) {
            val paths = HashMap<Pair<Int, Int>, Path>(builtVisualVoronoi.cells.size * 2)
            for (cell in builtVisualVoronoi.cells) {
                paths[cell.rowIndex to cell.colIndex] = buildRoundedPolygonPath(cell.polygon, keyCornerRadius)
                keyRects.getOrNull(cell.rowIndex)?.getOrNull(cell.colIndex)?.set(
                    cell.bounds.left,
                    cell.bounds.top,
                    cell.bounds.right,
                    cell.bounds.bottom,
                )
            }
            voronoiPaths = paths
        } else {
            voronoiPaths = emptyMap()
        }

        // Always anchor canonical coordinate mapping to uniform unadapted rects so telemetry never drifts recursively.
        coordMapper = buildCoordMapper(baseKeyRects)
        recomputeUniformBoardLetterSize()
        staticBitmapDirty = true
    }

    /**
     * Computes ONE uniform font size shared by every letter key across the entire board so single
     * letters, 2-letter keys, 3-letter keys, and 2-line superkeys all render at identical glyph size
     * with zero horizontal clipping in either lowercase or Shift/uppercase.
     */
    private fun recomputeUniformBoardLetterSize() {
        var minW = Float.POSITIVE_INFINITY
        var minH = Float.POSITIVE_INFINITY
        var hasTwoLine = false
        for (r in keyDefs.indices) {
            val row = keyDefs[r]
            val rectRow = keyRects.getOrNull(r) ?: continue
            val baseRow = baseKeyRects.getOrNull(r) ?: continue
            for (c in row.indices) {
                val kd = row[c]
                if (!kd.isLetterKey) continue
                val rect = rectRow.getOrNull(c) ?: continue
                val base = baseRow.getOrNull(c) ?: continue
                val fitW = min(rect.width(), base.width())
                val fitH = min(rect.height(), base.height())
                if (fitW < minW) minW = fitW
                if (fitH < minH) minH = fitH
                if (kd.mergedChars.length >= 4) hasTwoLine = true
            }
        }
        if (!minW.isFinite() || !minH.isFinite()) {
            uniformBoardLetterTextSizePx = keyTextSize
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
            val rectRow = keyRects.getOrNull(r) ?: continue
            val baseRow = baseKeyRects.getOrNull(r) ?: continue
            for (c in row.indices) {
                val kd = row[c]
                if (!kd.isLetterKey) continue
                val rect = rectRow.getOrNull(c) ?: continue
                val base = baseRow.getOrNull(c) ?: continue
                val fitW = min(rect.width(), base.width())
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
        uniformBoardLetterTextSizePx = sz.coerceAtLeast(10f * density)
    }

    private fun buildRoundedPolygonPath(poly: List<TouchCalibration.Point2D>, cornerRadius: Float): Path {
        val path = Path()
        val n = poly.size
        if (n < 3) return path
        for (i in 0 until n) {
            val prev = poly[(i - 1 + n) % n]
            val cur = poly[i]
            val next = poly[(i + 1) % n]
            val v1x = prev.x - cur.x
            val v1y = prev.y - cur.y
            val v2x = next.x - cur.x
            val v2y = next.y - cur.y
            val l1 = hypot(v1x, v1y)
            val l2 = hypot(v2x, v2y)
            val r = min(cornerRadius, min(l1, l2) * 0.38f)
            val startX = if (l1 > 1e-3f) cur.x + (v1x / l1) * r else cur.x
            val startY = if (l1 > 1e-3f) cur.y + (v1y / l1) * r else cur.y
            val endX = if (l2 > 1e-3f) cur.x + (v2x / l2) * r else cur.x
            val endY = if (l2 > 1e-3f) cur.y + (v2y / l2) * r else cur.y
            if (i == 0) {
                path.moveTo(startX, startY)
            } else {
                path.lineTo(startX, startY)
            }
            path.quadTo(cur.x, cur.y, endX, endY)
        }
        path.close()
        return path
    }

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
    }

    private fun drawKey(canvas: Canvas, rowIndex: Int, colIndex: Int, rect: RectF, keyDef: KeyDef, isPressed: Boolean) {
        val isAccentKey = !isPressed &&
            (keyDef.code == KeyCode.ENTER || (keyDef.code == KeyCode.SHIFT && shiftMode != ShiftMode.OFF) || (keyDef.code == KeyCode.SELECT_TOGGLE && selectMode))
        val gridKey = rowIndex to colIndex
        val voronoiCell = if (touchAdaptMode == PrefsStore.TouchAdaptMode.VISIBLE) {
            visualVoronoiLayout?.byGridPos?.get(gridKey)
        } else {
            null
        }
        val voronoiPath = if (voronoiCell != null) voronoiPaths[gridKey] else null

        keyPaint.color = when {
            isPressed -> keyPressedBgColor
            keyDef.code == KeyCode.ENTER -> actionBgColor
            keyDef.code == KeyCode.SHIFT && shiftMode != ShiftMode.OFF -> shiftActiveBgColor
            keyDef.code == KeyCode.SELECT_TOGGLE && selectMode -> shiftActiveBgColor
            keyDef.isSpecial -> specialBgColor
            else -> keyBgColor
        }

        // Consistent 8dp corner radius across every row (avoids pinched circular end-pills on Row 3).
        val radius = keyCornerRadius

        if (voronoiCell != null && voronoiPath != null) {
            if (!isPressed) {
                canvas.save()
                canvas.translate(0f, 1.2f * density)
                canvas.drawPath(voronoiPath, keyShadowPaint)
                canvas.restore()
            }
            canvas.drawPath(voronoiPath, keyPaint)
            if (!isPressed) {
                canvas.drawPath(voronoiPath, adaptedBorderPaint)
                // Draw subtle thumb landing centroid inside the morphed keycap (no numeric badges).
                if (TouchCalibration.pointInConvexPolygon(voronoiCell.siteX, voronoiCell.siteY, voronoiCell.polygon)) {
                    canvas.drawCircle(voronoiCell.siteX, voronoiCell.siteY, 2.3f * density, centroidDotPaint)
                } else {
                    canvas.drawCircle(voronoiCell.centroidX, voronoiCell.centroidY, 2.3f * density, centroidDotPaint)
                }
            }
        } else {
            if (!isPressed) {
                keyShadowRect.set(rect.left, rect.top + 1.2f * density, rect.right, rect.bottom + 1.2f * density)
                canvas.drawRoundRect(keyShadowRect, radius, radius, keyShadowPaint)
            }
            canvas.drawRoundRect(rect, radius, radius, keyPaint)
        }

        val fgColor = if (isAccentKey) keyTextOnAccent else keyTextColor
        val baseRect = baseKeyRects.getOrNull(rowIndex)?.getOrNull(colIndex) ?: rect
        val (labelCenterX, labelCenterY) = if (voronoiCell != null) {
            // Keep keycap glyph anchored near canonical center to prevent eye-chase leftward drift.
            val blendX = baseRect.centerX() * (1f - VISIBLE_LABEL_SHIFT_BLEND) + voronoiCell.centroidX * VISIBLE_LABEL_SHIFT_BLEND
            val blendY = baseRect.centerY() * (1f - VISIBLE_LABEL_SHIFT_BLEND) + voronoiCell.centroidY * VISIBLE_LABEL_SHIFT_BLEND
            if (TouchCalibration.pointInConvexPolygon(blendX, blendY, voronoiCell.polygon)) {
                blendX to blendY
            } else {
                voronoiCell.centroidX to voronoiCell.centroidY
            }
        } else {
            rect.centerX() to rect.centerY()
        }

        when {
            keyDef.code == KeyCode.SHIFT -> drawShiftIcon(canvas, labelCenterX, labelCenterY, fgColor, rect.width())
            keyDef.code == KeyCode.DELETE -> drawBackspaceIcon(canvas, labelCenterX, labelCenterY, fgColor, rect.width())
            keyDef.code == KeyCode.ENTER && enterLabel == "\u21b5" -> drawEnterArrowIcon(canvas, labelCenterX, labelCenterY, fgColor)
            else -> {
                val displayLabel = displayLabelFor(keyDef)
                textPaint.color = fgColor
                val fitWidth = if (voronoiCell != null) min(rect.width(), baseRect.width()) else rect.width()
                val fitHeight = if (voronoiCell != null) min(rect.height(), baseRect.height()) else rect.height()
                val hPad = (if (keyDef.mergedChars.isNotEmpty() || displayLabel.length > 1) 6f else 8f) * density
                val maxLabelWidth = (fitWidth - hPad).coerceAtLeast(12f * density)
                val boardLetterSz = if (uniformBoardLetterTextSizePx > 0f) uniformBoardLetterTextSizePx else keyTextSize
                if (keyDef.isLetterKey) {
                    val renderUppercase = alwaysUppercaseKeys || shiftMode != ShiftMode.OFF
                    textPaint.isFakeBoldText = false
                    textPaint.textSize = boardLetterSz
                    if (keyDef.mergedChars.length >= 2) {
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
                            drawMergedKeyLine(canvas, topLine, labelCenterX, baseY - lineOffset, fitWidth, fgColor, isAccentKey)
                            drawMergedKeyLine(canvas, botLine, labelCenterX, baseY + lineOffset, fitWidth, fgColor, isAccentKey)
                        } else {
                            val textY = labelCenterY - (textPaint.descent() + textPaint.ascent()) / 2f
                            drawMergedKeyLine(canvas, topLine, labelCenterX, textY, fitWidth, fgColor, isAccentKey)
                        }
                    } else {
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
                    val textY = labelCenterY - (textPaint.descent() + textPaint.ascent()) / 2f
                    canvas.drawText(displayLabel, labelCenterX, textY, textPaint)
                }
            }
        }

        if (keyDef.flickHint.isNotEmpty()) {
            val inset = density * 3.5f
            canvas.drawText(keyDef.flickHint, rect.right - inset, rect.top - hintPaint.ascent() + inset * 0.35f, hintPaint)
        } else if (keyDef.mergedChars.isEmpty() && keyDef.longPressChars.isNotEmpty() && !keyDef.isSpecial) {
            val hint = keyDef.longPressChars.first().toString()
            val inset = density * 4.5f
            if (voronoiCell != null) {
                val hintH = hintPaint.descent() - hintPaint.ascent()
                val (anchorX, topY) = TouchCalibration.hintAnchorForPolygon(
                    polygon = voronoiCell.polygon,
                    bounds = voronoiCell.bounds,
                    centroidX = voronoiCell.centroidX,
                    hintHeightPx = hintH,
                    insetPx = inset,
                )
                canvas.drawText(hint, anchorX, topY - hintPaint.ascent(), hintPaint)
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

    private fun drawMergedKeyLine(
        canvas: Canvas,
        line: String,
        centerX: Float,
        baselineY: Float,
        fitWidth: Float,
        defaultColor: Int,
        isAccentKey: Boolean,
    ) {
        if (spreadKeyLetters && line.length >= 2) {
            textPaint.letterSpacing = 0f
            val xs = KeyboardHitTester.resolveSpreadCharCentersX(centerX, fitWidth, line.length, textPaint.textSize)
            for (i in line.indices) {
                val ch = line[i]
                textPaint.color = resolveLetterInkColor(ch, defaultColor, isAccentKey)
                textPaint.isFakeBoldText = vowelAccentEnabled &&
                    KeyboardHitTester.classifyLetterVisualRole(ch) == KeyboardHitTester.LetterVisualRole.VOWEL
                canvas.drawText(ch.toString(), xs[i], baselineY, textPaint)
            }
            textPaint.isFakeBoldText = false
        } else if ((vowelAccentEnabled || muteRareLetters) && line.length >= 2) {
            textPaint.letterSpacing = MERGED_LETTER_SPACING
            val advances = FloatArray(line.length) { i -> textPaint.measureText(line, i, i + 1) }
            var cursorX = centerX - advances.sum() * 0.5f
            for (i in line.indices) {
                val ch = line[i]
                textPaint.color = resolveLetterInkColor(ch, defaultColor, isAccentKey)
                textPaint.isFakeBoldText = vowelAccentEnabled &&
                    KeyboardHitTester.classifyLetterVisualRole(ch) == KeyboardHitTester.LetterVisualRole.VOWEL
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

    private fun displayLabelFor(keyDef: KeyDef): String = when {
        keyDef.code == KeyCode.SHIFT -> when (shiftMode) {
            ShiftMode.OFF -> "\u21e7"
            ShiftMode.SHIFTED -> "\u21e7"
            ShiftMode.CAPS_LOCK -> "\u21ea"
        }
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

    private fun isVoronoiAdaptationActive(): Boolean =
        currentLayout == KeyboardLayout.QWERTY &&
            touchAdaptMode != PrefsStore.TouchAdaptMode.OFF &&
            ((touchAdaptMode == PrefsStore.TouchAdaptMode.VISIBLE && visualVoronoiLayout != null) ||
                (touchAdaptMode == PrefsStore.TouchAdaptMode.INVISIBLE && voronoiLayout != null))

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                clearTouchState()
                activePointerId = event.getPointerId(0)
                startPointerPress(event.x, event.y, event.eventTime, captureContact(event, 0))
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                when (gestureState) {
                    is PointerGestureState.LongPressPopupActive -> return true
                    is PointerGestureState.SpaceTrackpad -> clearTouchState()
                    is PointerGestureState.BackspaceSwipe -> {
                        val st = gestureState as PointerGestureState.BackspaceSwipe
                        if (!st.didWordDelete && !st.didRepeat) {
                            commitPressedKey(
                                st.row, st.col, st.downX, st.downY, lastX, lastY, st.downTimeMs, event.eventTime,
                                contact = st.contact, rolloverRelease = true,
                            )
                        }
                        clearTouchState()
                    }
                    is PointerGestureState.SwipeActive -> finishActivePointer(lastX, lastY, event.eventTime)
                    is PointerGestureState.ArrowFlick -> {
                        val st = gestureState as PointerGestureState.ArrowFlick
                        if (!st.didFlick && !st.didRepeat) {
                            commitPressedKey(
                                st.row, st.col, st.downX, st.downY, lastX, lastY, st.downTimeMs, event.eventTime,
                                contact = st.contact, rolloverRelease = true,
                            )
                        }
                        clearTouchState()
                    }
                    is PointerGestureState.SpaceLocked -> {
                        val st = gestureState as PointerGestureState.SpaceLocked
                        commitPressedKey(
                            st.row, st.col, st.downX, st.downY, lastX, lastY, st.downTimeMs, event.eventTime,
                            contact = st.contact, rolloverRelease = true,
                        )
                        clearTouchState()
                    }
                    is PointerGestureState.KeyPressed -> {
                        val st = gestureState as PointerGestureState.KeyPressed
                        // Judge the held finger by its position in this event, not the last cached
                        // move. A press that must stay on its key is not committed when that
                        // position is missing.
                        val heldIdx = event.findPointerIndex(activePointerId)
                        val heldX = if (heldIdx >= 0) event.getX(heldIdx) else null
                        val heldY = if (heldIdx >= 0) event.getY(heldIdx) else null
                        val heldKey = if (heldX != null && heldY != null) findKeyAt(heldX, heldY) else null
                        when (
                            KeyboardHitTester.resolvePressRelease(st.startKeyCode, st.row, st.col, heldKey, st.didRepeat)
                        ) {
                            KeyboardHitTester.PressRelease.COMMIT -> commitPressedKey(
                                st.row, st.col, st.downX, st.downY, heldX, heldY, st.downTimeMs, event.eventTime,
                                contact = st.contact, rolloverRelease = true,
                            )
                            KeyboardHitTester.PressRelease.CANCEL -> reportPressCancel(
                                reason = if (heldKey != null) {
                                    KeyboardHitTester.PressCancelReason.ROLLOVER_OFF_KEY
                                } else {
                                    KeyboardHitTester.PressCancelReason.ROLLOVER_POINTER_MISSING
                                },
                                row = st.row, col = st.col,
                                downX = st.downX, downY = st.downY, downTimeMs = st.downTimeMs, contact = st.contact,
                                cancelX = heldX, cancelY = heldY, cancelTimeMs = event.eventTime,
                                target = heldKey,
                            )
                            KeyboardHitTester.PressRelease.NONE -> Unit
                        }
                        clearTouchState()
                    }
                    PointerGestureState.Idle -> clearTouchState()
                }
                val pIdx = event.actionIndex
                activePointerId = event.getPointerId(pIdx)
                startPointerPress(event.getX(pIdx), event.getY(pIdx), event.eventTime, captureContact(event, pIdx))
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                lastX = x
                lastY = y

                when (val st = gestureState) {
                    PointerGestureState.Idle -> return true

                    is PointerGestureState.LongPressPopupActive -> {
                        updateLongPressSelection(x)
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
                            val rect = keyRects.getOrNull(st.row)?.getOrNull(st.col)
                            val metrics = buildGestureMetrics(
                                row = st.row,
                                col = st.col,
                                downX = st.downX,
                                downY = st.downY,
                                upX = x,
                                upY = y,
                                downTimeMs = st.downTimeMs,
                                upTimeMs = event.eventTime,
                                rect = rect,
                                mergedChars = null,
                                contact = st.contact,
                                repeatIndex = st.stepCount,
                                rolloverRelease = false,
                            )
                            listener?.onCursorStep(steps, metrics)
                        }
                        return true
                    }

                    is PointerGestureState.BackspaceSwipe -> {
                        if (!st.didRepeat && !st.didWordDelete) {
                            val swipeLeftPx = st.downX - x
                            val unitW = coordMapper?.unitW ?: (40f * density)
                            val unitH = coordMapper?.unitH ?: (baseKeyHeight * heightScale)
                            val minSwipePx = KeyboardHitTester.resolveBackspaceWordDeleteThresholdPx(unitW, density)
                            if (swipeLeftPx >= minSwipePx && abs(y - st.downY) <= unitH * 0.9f) {
                                st.didWordDelete = true
                                cancelHoldRunnables()
                                dismissKeyPreview()
                                if (hapticsEnabled) {
                                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                }
                                val rect = keyRects.getOrNull(st.row)?.getOrNull(st.col)
                                val metrics = buildGestureMetrics(
                                    row = st.row,
                                    col = st.col,
                                    downX = st.downX,
                                    downY = st.downY,
                                    upX = x,
                                    upY = y,
                                    downTimeMs = st.downTimeMs,
                                    upTimeMs = event.eventTime,
                                    rect = rect,
                                    mergedChars = null,
                                    contact = st.contact,
                                    repeatIndex = 0,
                                    rolloverRelease = false,
                                )
                                listener?.onBackspaceSwipeDeleteWord(metrics)
                            }
                        }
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
                                val rect = keyRects.getOrNull(st.row)?.getOrNull(st.col)
                                val mapper = coordMapper
                                val canonicalTap = if (currentLayout == KeyboardLayout.QWERTY && mapper != null) {
                                    mapper.toCanonical(st.downX, st.downY)
                                } else {
                                    null
                                }
                                val metrics = buildGestureMetrics(
                                    row = st.row,
                                    col = st.col,
                                    downX = st.downX,
                                    downY = st.downY,
                                    upX = x,
                                    upY = y,
                                    downTimeMs = st.downTimeMs,
                                    upTimeMs = event.eventTime,
                                    rect = rect,
                                    mergedChars = null,
                                    contact = st.contact,
                                    repeatIndex = 0,
                                    rolloverRelease = false,
                                )
                                listener?.onKeyPress(flickAction, "", canonicalTap, metrics)
                            }
                        }
                        return true
                    }

                    is PointerGestureState.KeyPressed -> {
                        if (st.swipeEligible) {
                            val stepPx = TRAIL_SAMPLE_STEP_DP * density
                            val mapper = coordMapper
                            fun recordVisitedKey(px: Float, py: Float): Pair<Int, Int> {
                                val pos = findKeyAt(px, py)
                                if (mapper != null && py >= mapper.letterBandTop && py <= mapper.letterBandBottom) {
                                    val (r, c) = pos
                                    if (r >= 0 && c >= 0) {
                                        val visitedCode = keyDefs[r][c].code
                                        if (visitedCode != 0 && visitedCode != st.swipeLastVisitedKeyCode) {
                                            st.swipeLastVisitedKeyCode = visitedCode
                                            st.swipeDistinctKeysVisited++
                                        }
                                    }
                                }
                                return pos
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
                                        distinctKeysVisited = st.swipeDistinctKeysVisited,
                                        durationMs = durationMs,
                                    )
                                ) {
                                    gestureState = PointerGestureState.SwipeActive(st.downX, st.downY, st.downTimeMs, st.contact)
                                    cancelHoldRunnables()
                                    dismissKeyPreview()
                                    invalidate()
                                }
                            }
                            return true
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
                        if (hypot(x - st.downX, y - st.downY) >= moveThreshold) {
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
                                        st.row = row
                                        st.col = col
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
                val pIdx = event.actionIndex
                if (event.getPointerId(pIdx) != activePointerId) {
                    return true
                }
                return finishActivePointer(event.getX(pIdx), event.getY(pIdx), event.eventTime)
            }

            MotionEvent.ACTION_UP -> {
                val idx = event.findPointerIndex(activePointerId)
                val upX = if (idx >= 0) event.getX(idx) else event.x
                val upY = if (idx >= 0) event.getY(idx) else event.y
                return finishActivePointer(upX, upY, event.eventTime)
            }

            MotionEvent.ACTION_CANCEL -> {
                reportPressLostToSystemCancel(event)
                clearTouchState()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun startPointerPress(x: Float, y: Float, eventTimeMs: Long, contact: TouchContactInfo) {
        lastX = x
        lastY = y
        val (row, col) = findKeyAt(x, y)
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
                PointerGestureState.KeyPressed(
                    row = row,
                    col = col,
                    startKeyCode = keyDef.code,
                    downX = x,
                    downY = y,
                    downTimeMs = eventTimeMs,
                    contact = contact,
                    swipeEligible = swipeOk,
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

    private fun buildGestureMetrics(
        row: Int?,
        col: Int?,
        downX: Float,
        downY: Float,
        upX: Float?,
        upY: Float?,
        downTimeMs: Long,
        upTimeMs: Long,
        rect: RectF?,
        mergedChars: String?,
        contact: TouchContactInfo?,
        repeatIndex: Int,
        rolloverRelease: Boolean,
    ): KeyTapMetrics = KeyTapMetrics(
        downTsMs = downTimeMs,
        upTsMs = upTimeMs,
        durationMs = (upTimeMs - downTimeMs).coerceAtLeast(0L),
        downX = downX,
        downY = downY,
        upX = upX,
        upY = upY,
        keyRow = row,
        keyCol = col,
        keyCenterX = rect?.centerX(),
        keyCenterY = rect?.centerY(),
        keyWidthPx = rect?.width(),
        keyHeightPx = rect?.height(),
        mergedChars = mergedChars,
        kbWidthPx = width.takeIf { it > 0 },
        kbHeightPx = height.takeIf { it > 0 },
        eventMonoMs = upTimeMs,
        gestureId = contact?.gestureId,
        pointerId = contact?.pointerId,
        repeatIndex = repeatIndex,
        rolloverRelease = rolloverRelease,
        touchAngleRad = contact?.orientationRad,
        touchMajorPx = contact?.touchMajorPx,
        touchMinorPx = contact?.touchMinorPx,
        touchPressure = contact?.pressure,
        adaptedActive = isVoronoiAdaptationActive(),
        layerBefore = contact?.layerBefore ?: currentLayout.name,
    )

    private fun commitPressedKey(
        row: Int,
        col: Int,
        downX: Float,
        downY: Float,
        upX: Float?,
        upY: Float?,
        downTimeMs: Long,
        upTimeMs: Long,
        contact: TouchContactInfo?,
        rolloverRelease: Boolean = false,
    ) {
        val keyDef = keyDefs.getOrNull(row)?.getOrNull(col) ?: return
        if (keyDef.isSpacer) return
        val rect = keyRects.getOrNull(row)?.getOrNull(col)
        val mapper = coordMapper
        val canonicalTap = if (
            currentLayout == KeyboardLayout.QWERTY &&
            mapper != null
        ) {
            mapper.toCanonical(downX, downY)
        } else {
            null
        }
        val metrics = buildGestureMetrics(
            row = row,
            col = col,
            downX = downX,
            downY = downY,
            upX = upX,
            upY = upY,
            downTimeMs = downTimeMs,
            upTimeMs = upTimeMs,
            rect = rect,
            mergedChars = keyDef.mergedChars.ifEmpty { null },
            contact = contact,
            repeatIndex = 0,
            rolloverRelease = rolloverRelease,
        )
        listener?.onKeyPress(keyDef.code, emitLabelOf(keyDef), canonicalTap, metrics)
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
        reportPressCancel(
            reason = reason,
            row = st.row, col = st.col,
            downX = st.downX, downY = st.downY, downTimeMs = st.downTimeMs, contact = st.contact,
            cancelX = cancelX, cancelY = cancelY, cancelTimeMs = cancelTimeMs,
            target = target,
        )
        cancelHoldRunnables()
        dismissKeyPreview()
        st.row = -1
        st.col = -1
        invalidate()
    }

    /**
     * Reports a press that ends without typing. [row]/[col] is the key it would have typed (null
     * for a slide-typing trace); [target] is the key under the cancel point (null when unknown).
     */
    private fun reportPressCancel(
        reason: KeyboardHitTester.PressCancelReason,
        row: Int?,
        col: Int?,
        downX: Float,
        downY: Float,
        downTimeMs: Long,
        contact: TouchContactInfo,
        cancelX: Float?,
        cancelY: Float?,
        cancelTimeMs: Long,
        target: Pair<Int, Int>?,
    ) {
        val keyDef = if (row != null && col != null) keyDefs.getOrNull(row)?.getOrNull(col) else null
        val rect = if (row != null && col != null) keyRects.getOrNull(row)?.getOrNull(col) else null
        val targetDef = target?.let { (r, c) -> keyDefs.getOrNull(r)?.getOrNull(c) }?.takeUnless { it.isSpacer }
        val metrics = buildGestureMetrics(
            row = row,
            col = col,
            downX = downX,
            downY = downY,
            upX = cancelX,
            upY = cancelY,
            downTimeMs = downTimeMs,
            upTimeMs = cancelTimeMs,
            rect = rect,
            mergedChars = keyDef?.mergedChars?.ifEmpty { null },
            contact = contact,
            repeatIndex = 0,
            rolloverRelease = false,
        )
        listener?.onKeyPressCancelled(
            KeyPressCancel(
                reason = reason,
                keyCode = keyDef?.code ?: 0,
                keyLabel = keyDef?.let { emitLabelOf(it) } ?: "",
                targetKeyCode = targetDef?.code,
                metrics = metrics,
            ),
        )
    }

    /**
     * ACTION_CANCEL ends the touch with no release. Reports the press it drops when that press
     * would still have typed on release: not one that already flicked, repeated, deleted a word,
     * moved the cursor, or was cancelled earlier.
     */
    private fun reportPressLostToSystemCancel(event: MotionEvent) {
        val idx = event.findPointerIndex(activePointerId)
        val cancelX = if (idx >= 0) event.getX(idx) else null
        val cancelY = if (idx >= 0) event.getY(idx) else null
        val target = if (cancelX != null && cancelY != null) findKeyAt(cancelX, cancelY) else null
        val t = event.eventTime
        val reason = KeyboardHitTester.PressCancelReason.SYSTEM_CANCEL
        when (val st = gestureState) {
            PointerGestureState.Idle, is PointerGestureState.SpaceTrackpad -> Unit
            is PointerGestureState.KeyPressed -> if (st.row >= 0 && !st.didRepeat) {
                reportPressCancel(reason, st.row, st.col, st.downX, st.downY, st.downTimeMs, st.contact, cancelX, cancelY, t, target)
            }
            is PointerGestureState.SpaceLocked ->
                reportPressCancel(reason, st.row, st.col, st.downX, st.downY, st.downTimeMs, st.contact, cancelX, cancelY, t, target)
            is PointerGestureState.BackspaceSwipe -> if (!st.didRepeat && !st.didWordDelete) {
                reportPressCancel(reason, st.row, st.col, st.downX, st.downY, st.downTimeMs, st.contact, cancelX, cancelY, t, target)
            }
            is PointerGestureState.ArrowFlick -> if (!st.didFlick && !st.didRepeat) {
                reportPressCancel(reason, st.row, st.col, st.downX, st.downY, st.downTimeMs, st.contact, cancelX, cancelY, t, target)
            }
            is PointerGestureState.LongPressPopupActive -> if (!longPressChars.getOrNull(longPressSelectedIndex).isNullOrEmpty()) {
                reportPressCancel(
                    KeyboardHitTester.PressCancelReason.SYSTEM_CANCEL_LONG_PRESS,
                    st.row, st.col, st.downX, st.downY, st.downTimeMs, st.contact, cancelX, cancelY, t, target,
                )
            }
            is PointerGestureState.SwipeActive -> reportPressCancel(
                KeyboardHitTester.PressCancelReason.SYSTEM_CANCEL_SWIPE,
                null, null, st.downX, st.downY, st.downTimeMs, st.contact, cancelX, cancelY, t, target,
            )
        }
    }

    private fun finishActivePointer(upX: Float, upY: Float, upTimeMs: Long): Boolean {
        cancelHoldRunnables()
        dismissKeyPreview()

        when (val st = gestureState) {
            PointerGestureState.Idle -> {
                clearTouchState()
                return true
            }

            is PointerGestureState.SwipeActive -> {
                recordSwipeSample(upX, upY, minStepPx = 0.5f, dtMs = (upTimeMs - st.downTimeMs).coerceAtLeast(0L))
                val mapper = coordMapper
                val canonicalPoints = if (mapper != null && swipePointsX.size >= 2) {
                    List(swipePointsX.size) { i ->
                        mapper.toCanonical(swipePointsX[i], swipePointsY[i])
                    }
                } else {
                    null
                }
                val timesSnapshot = if (canonicalPoints != null && swipePointTimesMs.size == canonicalPoints.size) {
                    ArrayList(swipePointTimesMs)
                } else {
                    emptyList()
                }
                val swipeMetrics = buildGestureMetrics(
                    row = null,
                    col = null,
                    downX = st.downX,
                    downY = st.downY,
                    upX = upX,
                    upY = upY,
                    downTimeMs = st.downTimeMs,
                    upTimeMs = upTimeMs,
                    rect = null,
                    mergedChars = null,
                    contact = st.contact,
                    repeatIndex = 0,
                    rolloverRelease = false,
                )
                clearTouchState()
                if (canonicalPoints != null) {
                    listener?.onSwipeGesture(canonicalPoints, timesSnapshot, swipeMetrics)
                }
                return true
            }

            is PointerGestureState.SpaceTrackpad -> {
                clearTouchState()
                return true
            }

            is PointerGestureState.SpaceLocked -> {
                clearTouchState()
                commitPressedKey(st.row, st.col, st.downX, st.downY, upX, upY, st.downTimeMs, upTimeMs, st.contact)
                return true
            }

            is PointerGestureState.BackspaceSwipe -> {
                val shouldCommit = !st.didWordDelete && !st.didRepeat
                clearTouchState()
                if (shouldCommit) {
                    commitPressedKey(st.row, st.col, st.downX, st.downY, upX, upY, st.downTimeMs, upTimeMs, st.contact)
                }
                return true
            }

            is PointerGestureState.ArrowFlick -> {
                val shouldCommit = !st.didFlick && !st.didRepeat
                clearTouchState()
                if (shouldCommit) {
                    commitPressedKey(st.row, st.col, st.downX, st.downY, upX, upY, st.downTimeMs, upTimeMs, st.contact)
                }
                return true
            }

            is PointerGestureState.LongPressPopupActive -> {
                val chosen = longPressChars.getOrNull(longPressSelectedIndex)
                val mapper = coordMapper
                val canonicalTap = if (currentLayout == KeyboardLayout.QWERTY && mapper != null) {
                    mapper.toCanonical(st.downX, st.downY)
                } else {
                    null
                }
                val metrics = buildGestureMetrics(
                    row = st.row,
                    col = st.col,
                    downX = st.downX,
                    downY = st.downY,
                    upX = upX,
                    upY = upY,
                    downTimeMs = st.downTimeMs,
                    upTimeMs = upTimeMs,
                    rect = st.rect,
                    mergedChars = st.mergedChars,
                    contact = st.contact,
                    repeatIndex = 0,
                    rolloverRelease = false,
                )
                dismissLongPressPopup()
                clearTouchState()
                if (!chosen.isNullOrEmpty()) {
                    listener?.onKeyLongPressCommit(chosen, canonicalTap, metrics)
                }
                return true
            }

            is PointerGestureState.KeyPressed -> {
                val keyDef = keyDefs.getOrNull(st.row)?.getOrNull(st.col)
                val skipDueToRepeat = keyDef != null && keyDef.code in KeyCode.REPEATING && st.didRepeat
                val row = st.row
                val col = st.col
                val downX = st.downX
                val downY = st.downY
                val downTimeMs = st.downTimeMs
                val contact = st.contact
                val upKey = findKeyAt(upX, upY)
                val release = KeyboardHitTester.resolvePressRelease(st.startKeyCode, row, col, upKey, skipDueToRepeat)
                clearTouchState()
                when (release) {
                    KeyboardHitTester.PressRelease.COMMIT ->
                        commitPressedKey(row, col, downX, downY, upX, upY, downTimeMs, upTimeMs, contact)
                    KeyboardHitTester.PressRelease.CANCEL -> reportPressCancel(
                        reason = KeyboardHitTester.PressCancelReason.RELEASED_OFF_KEY,
                        row = row, col = col,
                        downX = downX, downY = downY, downTimeMs = downTimeMs, contact = contact,
                        cancelX = upX, cancelY = upY, cancelTimeMs = upTimeMs,
                        target = upKey,
                    )
                    KeyboardHitTester.PressRelease.NONE -> Unit
                }
                return true
            }
        }
    }

    override fun onDetachedFromWindow() {
        clearTouchState()
        staticKeysBitmap?.recycle()
        staticKeysBitmap = null
        staticKeysCanvas = null
        staticBitmapDirty = true
        super.onDetachedFromWindow()
    }

    fun dismissPopups() {
        clearTouchState()
    }

    private fun clearTouchState() {
        cancelHoldRunnables()
        dismissKeyPreview()
        dismissLongPressPopup()
        gestureState = PointerGestureState.Idle
        activePointerId = MotionEvent.INVALID_POINTER_ID
        lastX = 0f
        lastY = 0f
        swipePointsX.clear()
        swipePointsY.clear()
        swipePointTimesMs.clear()
        invalidate()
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

    private fun buildCoordMapper(sourceRects: List<List<RectF>>): SwipeCoordMapper? {
        if (currentLayout != KeyboardLayout.QWERTY) return null
        val isLegacyQwerty = qwertyDesign == PrefsStore.QwertyDesign.CLASSIC ||
            qwertyDesign == PrefsStore.QwertyDesign.A1_INVERTED_T ||
            qwertyDesign == PrefsStore.QwertyDesign.A2_NAV_STRIP ||
            qwertyDesign == PrefsStore.QwertyDesign.A3_ONE_HANDED
        if (isLegacyQwerty) {
            var qRect: RectF? = null
            var pRect: RectF? = null
            var aRect: RectF? = null
            var zRect: RectF? = null
            for ((rowIdx, row) in keyDefs.withIndex()) {
                val rectRow = sourceRects.getOrNull(rowIdx) ?: continue
                for ((colIdx, keyDef) in row.withIndex()) {
                    val rect = rectRow.getOrNull(colIdx) ?: continue
                    when (keyDef.label) {
                        "q" -> qRect = rect
                        "p" -> pRect = rect
                        "a" -> aRect = rect
                        "z" -> zRect = rect
                    }
                }
            }
            val q = qRect ?: return null
            val p = pRect ?: return null
            val a = aRect ?: return null
            val z = zRect ?: return null
            val unitW = (p.centerX() - q.centerX()) / 9f
            val unitH = (z.centerY() - q.centerY()) / 2f
            if (unitW <= 1f || unitH <= 1f) return null
            // Compensate per-row horizontal offsets (A1/A3 shift Row 1/2 left by 0.5u) so all 26 letters
            // still project onto canonical SwipeGeometry coordinates cleanly.
            val row1DeltaX = (q.centerX() + 0.5f * unitW) - a.centerX()
            val row2DeltaX = (q.centerX() + 1.5f * unitW) - z.centerX()
            return SwipeCoordMapper(
                originX = q.centerX(),
                canonicalOffsetX = SwipeGeometry.Q_CANONICAL_X,
                originY = q.centerY(),
                unitW = unitW,
                unitH = unitH,
                row1DeltaX = row1DeltaX,
                row2DeltaX = row2DeltaX,
                letterBandTop = q.top - keyMarginV,
                letterBandBottom = z.bottom + keyMarginV * 1.2f,
            )
        }

        // General layout-agnostic mapper matching KeyboardLayout.computeKeyGeometry(qwertyDesign).
        val letterRowIndices = keyDefs.indices.filter { r -> keyDefs[r].any { it.isLetterKey } }
        if (letterRowIndices.size < 2 || width <= 0) return null
        val firstRowRects = sourceRects.getOrNull(letterRowIndices.first()) ?: return null
        val lastRowRects = sourceRects.getOrNull(letterRowIndices.last()) ?: return null
        val firstKey = firstRowRects.firstOrNull() ?: return null
        val lastKey = lastRowRects.firstOrNull() ?: return null
        val refFrac = KeyboardLayout.medianLetterWidthFraction(
            KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = qwertyDesign),
        )
        val unitW = width.toFloat() * refFrac
        val unitH = (lastKey.centerY() - firstKey.centerY()) / (letterRowIndices.size - 1).toFloat()
        if (unitW <= 1f || unitH <= 1f) return null
        return SwipeCoordMapper(
            originX = 0f,
            canonicalOffsetX = 0f,
            originY = firstKey.centerY(),
            unitW = unitW,
            unitH = unitH,
            row1DeltaX = 0f,
            row2DeltaX = 0f,
            letterBandTop = firstKey.top - keyMarginV,
            letterBandBottom = lastKey.bottom + keyMarginV * 1.2f,
        )
    }

    private fun isSwipeLetterKey(keyDef: KeyDef): Boolean = keyDef.isLetterKey

    private class SwipeCoordMapper(
        val originX: Float,
        val canonicalOffsetX: Float,
        val originY: Float,
        val unitW: Float,
        val unitH: Float,
        val row1DeltaX: Float,
        val row2DeltaX: Float,
        val letterBandTop: Float,
        val letterBandBottom: Float,
    ) {
        fun toCanonical(px: Float, py: Float): SwipePoint {
            val rowF = (py - originY) / unitH
            val deltaX = when {
                row1DeltaX == 0f && row2DeltaX == 0f -> 0f
                rowF <= 0f -> 0f
                rowF < 1f -> row1DeltaX * rowF
                rowF < 2f -> row1DeltaX + (row2DeltaX - row1DeltaX) * (rowF - 1f)
                else -> row2DeltaX
            }
            return SwipePoint(
                x = (px + deltaX - originX) / unitW + canonicalOffsetX,
                y = rowF * SwipeGeometry.ROW_ASPECT + SwipeGeometry.Q_CANONICAL_Y,
            )
        }
    }

    private fun scheduleHoldAction(keyDef: KeyDef, rect: RectF) {
        cancelHoldRunnables()
        if (keyDef.code in KeyCode.REPEATING) {
            val repeatCode = keyDef.code
            val repeatLabel = keyDef.label
            val repeater = object : Runnable {
                override fun run() {
                    val repeatMetrics = when (val st = gestureState) {
                        is PointerGestureState.KeyPressed -> {
                            st.didRepeat = true
                            st.repeatCount++
                            if (st.row >= 0 && st.col >= 0) {
                                buildRepeatTapMetrics(st.row, st.col, st.downX, st.downY, st.downTimeMs, st.contact, st.repeatCount)
                            } else {
                                null
                            }
                        }
                        is PointerGestureState.BackspaceSwipe -> {
                            st.didRepeat = true
                            st.repeatCount++
                            if (!st.didWordDelete) {
                                buildRepeatTapMetrics(st.row, st.col, st.downX, st.downY, st.downTimeMs, st.contact, st.repeatCount)
                            } else {
                                null
                            }
                        }
                        is PointerGestureState.ArrowFlick -> {
                            st.didRepeat = true
                            st.repeatCount++
                            if (!st.didFlick) {
                                buildRepeatTapMetrics(st.row, st.col, st.downX, st.downY, st.downTimeMs, st.contact, st.repeatCount)
                            } else {
                                null
                            }
                        }
                        else -> null
                    }
                    if (repeatMetrics != null) {
                        val mapper = coordMapper
                        val canonicalTap = if (currentLayout == KeyboardLayout.QWERTY && mapper != null) {
                            mapper.toCanonical(repeatMetrics.downX, repeatMetrics.downY)
                        } else {
                            null
                        }
                        listener?.onKeyPress(repeatCode, repeatLabel, canonicalTap, repeatMetrics)
                        postDelayed(this, DELETE_REPEAT_MS)
                    }
                }
            }
            deleteRepeatRunnable = repeater
            postDelayed(repeater, HOLD_DELAY_MS)
        } else if (keyDef.effectiveLongPressChars(alphabeticalWithinKey).isNotEmpty() && !keyDef.isSpecial) {
            val runner = Runnable {
                val kp = gestureState as? PointerGestureState.KeyPressed ?: return@Runnable
                dismissKeyPreview()
                gestureState = PointerGestureState.LongPressPopupActive(
                    row = kp.row,
                    col = kp.col,
                    downX = kp.downX,
                    downY = kp.downY,
                    downTimeMs = kp.downTimeMs,
                    rect = RectF(rect),
                    mergedChars = keyDef.mergedChars.ifEmpty { null },
                    contact = kp.contact,
                )
                showLongPressPopup(keyDef, rect)
            }
            longPressRunnable = runner
            postDelayed(runner, HOLD_DELAY_MS)
        }
    }

    private fun buildRepeatTapMetrics(
        row: Int,
        col: Int,
        downX: Float,
        downY: Float,
        downTimeMs: Long,
        contact: TouchContactInfo,
        repeatIndex: Int,
    ): KeyTapMetrics {
        val rect = keyRects.getOrNull(row)?.getOrNull(col)
        val nowMs = android.os.SystemClock.uptimeMillis()
        return buildGestureMetrics(
            row = row,
            col = col,
            downX = downX,
            downY = downY,
            upX = lastX,
            upY = lastY,
            downTimeMs = downTimeMs,
            upTimeMs = nowMs,
            rect = rect,
            mergedChars = null,
            contact = contact,
            repeatIndex = repeatIndex,
            rolloverRelease = false,
        )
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

    private fun dismissKeyPreview() {
        previewOverlay?.let { overlay ->
            if (overlay.visibility != View.INVISIBLE) {
                overlay.visibility = View.INVISIBLE
            }
        }
    }

    private fun showLongPressPopup(keyDef: KeyDef, rect: RectF) {
        dismissLongPressPopup()
        val chars = keyDef.effectiveLongPressChars(alphabeticalWithinKey).map { c ->
            val s = c.toString()
            if (shiftMode != ShiftMode.OFF && s.length == 1 && s[0].isLetter()) s.uppercase() else s
        }
        if (chars.isEmpty()) return

        val density = resources.displayMetrics.density
        val padH = (4 * density).toInt()
        val edgeMargin = (4 * density).toInt()
        val anchorX = lastX.coerceIn(rect.left, rect.right)
        val popupLayout = KeyboardHitTester.layoutPopupHorizontal(
            viewWidthPx = width,
            anchorCenterXInView = anchorX,
            itemCount = chars.size,
            preferredCellWidthPx = (38 * density).toInt(),
            horizontalPaddingPx = padH * 2,
            edgeMarginPx = edgeMargin,
            preferredDefaultIndex = keyDef.defaultLongPressIndex(alphabeticalWithinKey),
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

        longPressChars = chars
        longPressCells = cells
        longPressPopupX = popupLayout.xInViewPx + padH
        longPressCellWidthPx = cellW.toFloat()
        selectLongPressIndex(popupLayout.initialSelectedIndex)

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
    }

    private fun updateLongPressSelection(touchXInView: Float) {
        if (longPressChars.isEmpty() || longPressCellWidthPx <= 0f) return
        val idx = ((touchXInView - longPressPopupX) / longPressCellWidthPx).toInt()
            .coerceIn(0, longPressChars.lastIndex)
        if (idx != longPressSelectedIndex) {
            selectLongPressIndex(idx)
        }
    }

    private fun selectLongPressIndex(index: Int) {
        longPressSelectedIndex = index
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
        longPressChars = emptyList()
        longPressCells = emptyList()
        longPressSelectedIndex = -1
    }

    private fun findKeyAt(x: Float, y: Float): Pair<Int, Int> {
        val activeVoronoi = when (touchAdaptMode) {
            PrefsStore.TouchAdaptMode.VISIBLE -> visualVoronoiLayout
            PrefsStore.TouchAdaptMode.INVISIBLE -> voronoiLayout
            PrefsStore.TouchAdaptMode.OFF -> null
        }
        if (activeVoronoi != null && currentLayout == KeyboardLayout.QWERTY) {
            // 1. Direct tap inside any non-letter anchor key (Shift, Backspace, bottom row, optional number row).
            for (r in keyDefs.indices) {
                val row = keyDefs[r]
                val boxes = keyHitBoxes.getOrNull(r) ?: continue
                for (c in row.indices) {
                    val def = row[c]
                    if (def.isSpacer || activeVoronoi.byGridPos.containsKey(r to c)) continue
                    val box = boxes.getOrNull(c) ?: continue
                    if (x >= box.left && x <= box.right && y >= box.top && y <= box.bottom) {
                        return r to c
                    }
                }
            }
            // 2. Honest 1:1 Voronoi hit testing: VISIBLE mode resolves drawn polygons first;
            // INVISIBLE mode resolves full-strength Power-Diagram sites directly.
            TouchCalibration.findVoronoiKey(
                layout = activeVoronoi,
                x = x,
                y = y,
                marginPx = keyMarginH,
                exactPolygonFirst = (touchAdaptMode == PrefsStore.TouchAdaptMode.VISIBLE),
                verticalMarginPx = keyMarginV,
            )?.let { return it }
        }
        return KeyboardHitTester.findNearestKey(keyHitBoxes, x, y, height.toFloat(), keyMarginV)
    }

    companion object {
        private const val HOLD_DELAY_MS = 380L
        private const val DELETE_REPEAT_MS = 55L
        private const val TRAIL_SAMPLE_STEP_DP = 3.5f
        private const val TRAIL_MAX_SEGMENTS = 26
        private const val MAX_SWIPE_SAMPLES = 512
        private const val BOTTOM_ROW_HEIGHT_MULT = 1.08f
        private const val BOTTOM_ROW_EXTRA_PAINT_DP = 8f
        private const val BOTTOM_ROW_MARGIN_H_DP = 3f
        private const val NAV_STRIP_HEIGHT_MULT = 0.76f
        private const val ARROW_FLICK_DP = 20f
        private const val SPACE_TRACKPAD_ACTIVATE_DP = 30f
        private const val SPACE_TRACKPAD_STEP_DP = 13f
        private const val VISIBLE_BORDER_SHIFT_SCALE = 0.45f
        private const val VISIBLE_LABEL_SHIFT_BLEND = 0.35f
        private const val MERGED_LETTER_SPACING = 0.05f
    }
}
