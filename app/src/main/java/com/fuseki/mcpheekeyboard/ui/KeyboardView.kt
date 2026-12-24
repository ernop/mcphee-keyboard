package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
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
import com.fuseki.mcpheekeyboard.mcphee.ShiftMode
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
        fun onSwipeGesture(
            points: List<SwipePoint>,
            pointTimesMs: List<Long> = emptyList(),
            tapMetrics: KeyTapMetrics? = null,
        )
        fun onCursorStep(deltaChars: Int, tapMetrics: KeyTapMetrics? = null)
        fun onBackspaceSwipeDeleteWord(tapMetrics: KeyTapMetrics? = null)
        /** After its press the finger stays on Shift while others type, and when it leaves. */
        fun onShiftHeld(held: Boolean)
        fun onKeyPressCancelled(cancel: KeyPressCancel)
    }

    private var listener: KeyboardActionListener? = null

    var currentLayout: KeyboardLayout = KeyboardLayout.QWERTY
        private set
    private var qwertyDesign: PrefsStore.QwertyDesign = PrefsStore.QwertyDesign.COMPACT_16_ASTRA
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
        val row = keyDefs.getOrNull(rowIndex).orEmpty()
        val isLastRow = rowIndex == rowCount - 1
        val design = qwertyDesign.takeIf { currentLayout == KeyboardLayout.QWERTY }
        val scaled = scaledKeyH * KeyboardLayout.rowHeightScale(design, row, isLastRow)
        return if (isLastRow) scaled + bottomRowExtraPaintPx() else scaled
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
            coordMapper = null
            canonicalGeometryId = null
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
        if (adaptActive && builtVoronoi == null) {
            // Taps use the unadapted keys; telemetry records adapted_active = 0 for them.
            Log.w(TAG, "TOUCH_ADAPT_UNAVAILABLE design=${qwertyDesign.chipCode}")
        }
        voronoiLayout = builtVoronoi

        // Constrain visible border morphing (0.35x) in VISIBLE mode so keycaps stay legible without
        // diagnostic clutter; DIAGNOSTIC shows the exact 1.0x hit Voronoi polygons + thumb dots.
        val builtVisualVoronoi = when {
            builtVoronoi == null -> null
            touchAdaptMode == PrefsStore.TouchAdaptMode.VISIBLE -> TouchCalibration.buildVoronoiLayout(
                keyDefs,
                allBaseBoxes,
                touchCalibration,
                marginPx = keyMarginH,
                shiftScale = VISIBLE_BORDER_SHIFT_SCALE,
                verticalMarginPx = keyMarginV,
            )
            touchAdaptMode == PrefsStore.TouchAdaptMode.DIAGNOSTIC -> builtVoronoi
            else -> null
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

        // Always anchor canonical coordinate mapping to the unadapted keys so telemetry never drifts recursively.
        coordMapper = if (currentLayout == KeyboardLayout.QWERTY) {
            CanonicalKeyMapper.build(qwertyDesign, keyDefs, hitBoxes, totalWidth, keyMarginV)
        } else {
            null
        }
        canonicalGeometryId = if (coordMapper != null) KeyboardLayout.geometryId(qwertyDesign) else null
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
        val isShiftOneShot = !isPressed && keyDef.code == KeyCode.SHIFT && shiftMode == ShiftMode.SHIFTED
        val isAccentKey = !isPressed &&
            (keyDef.code == KeyCode.ENTER ||
                (keyDef.code == KeyCode.SHIFT && shiftMode == ShiftMode.CAPS_LOCK) ||
                (keyDef.code == KeyCode.SELECT_TOGGLE && selectMode))
        val gridKey = rowIndex to colIndex
        val showVisualVoronoi = touchAdaptMode == PrefsStore.TouchAdaptMode.VISIBLE ||
            touchAdaptMode == PrefsStore.TouchAdaptMode.DIAGNOSTIC
        val voronoiCell = if (showVisualVoronoi) {
            visualVoronoiLayout?.byGridPos?.get(gridKey)
        } else {
            null
        }
        val voronoiPath = if (voronoiCell != null) voronoiPaths[gridKey] else null

        keyPaint.color = when {
            isPressed -> keyPressedBgColor
            keyDef.code == KeyCode.ENTER -> actionBgColor
            keyDef.code == KeyCode.SHIFT && shiftMode == ShiftMode.CAPS_LOCK -> shiftActiveBgColor
            isShiftOneShot -> shiftOneShotBgColor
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
                // Show thumb landing dots only in DIAGNOSTIC mode so daily keycaps stay uncluttered.
                if (touchAdaptMode == PrefsStore.TouchAdaptMode.DIAGNOSTIC) {
                    if (TouchCalibration.pointInConvexPolygon(voronoiCell.siteX, voronoiCell.siteY, voronoiCell.polygon)) {
                        canvas.drawCircle(voronoiCell.siteX, voronoiCell.siteY, 2.3f * density, centroidDotPaint)
                    } else {
                        canvas.drawCircle(voronoiCell.centroidX, voronoiCell.centroidY, 2.3f * density, centroidDotPaint)
                    }
                }
            }
        } else {
            if (!isPressed) {
                keyShadowRect.set(rect.left, rect.top + 1.2f * density, rect.right, rect.bottom + 1.2f * density)
                canvas.drawRoundRect(keyShadowRect, radius, radius, keyShadowPaint)
            }
            canvas.drawRoundRect(rect, radius, radius, keyPaint)
            if (isShiftOneShot) {
                canvas.drawRoundRect(rect, radius, radius, adaptedBorderPaint)
            }
        }

        val fgColor = when {
            isAccentKey -> keyTextOnAccent
            isShiftOneShot -> shiftActiveBgColor
            else -> keyTextColor
        }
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
            (((touchAdaptMode == PrefsStore.TouchAdaptMode.VISIBLE || touchAdaptMode == PrefsStore.TouchAdaptMode.DIAGNOSTIC) &&
                visualVoronoiLayout != null) ||
                (touchAdaptMode == PrefsStore.TouchAdaptMode.INVISIBLE && voronoiLayout != null))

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
                if (idx < 0) return true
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
                                listener?.onBackspaceSwipeDeleteWord(metricsOf(st, x, y, event.eventTime))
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
                                listener?.onKeyPress(flickAction, "", canonicalTapOf(st), metricsOf(st, x, y, event.eventTime))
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
                                    if (r >= 0 && c >= 0) st.swipeLetterVisits.visit(keyDefs[r][c])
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
                                        distinctKeysVisited = st.swipeLetterVisits.count,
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
                    startRow = row,
                    startCol = col,
                    startKey = keyDef,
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
            adaptedActive = isVoronoiAdaptationActive(),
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
    private fun canonicalTapOf(press: Press): SwipePoint? =
        if (currentLayout == KeyboardLayout.QWERTY && !press.keyChanged) {
            coordMapper?.toCanonical(press.downX, press.downY)
        } else {
            null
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
        val st = gestureState
        if (st !is Press) {
            clearTouchState()
            return
        }
        val idx = event.findPointerIndex(activePointerId)
        val x = if (idx >= 0) event.getX(idx) else null
        val y = if (idx >= 0) event.getY(idx) else null
        val timeMs = event.eventTime
        val keyUnderFinger = if (x != null && y != null) findKeyAt(x, y) else null
        val rollover = end == PressEnd.OTHER_FINGER
        val outcome = st.outcomeAt(end, keyUnderFinger)
        val trace = if (outcome == PressOutcome.DecodeSwipe) takeSwipeTrace(st, x, y, timeMs) else null
        clearTouchState()
        when (outcome) {
            PressOutcome.None -> Unit
            PressOutcome.TypeKey -> {
                commitPressedKey(st, x, y, timeMs, rolloverRelease = rollover)
                if (rollover && keyDefs.getOrNull(st.row)?.getOrNull(st.col)?.code == KeyCode.SHIFT) holdShift(st.contact.pointerId)
            }
            is PressOutcome.TypePopupCharacter -> listener?.onKeyLongPressCommit(
                outcome.text,
                canonicalTapOf(st),
                metricsOf(st, x, y, timeMs, rolloverRelease = rollover),
            )
            PressOutcome.DecodeSwipe -> if (trace != null) {
                listener?.onSwipeGesture(trace.first, trace.second, metricsOf(st, x, y, timeMs, rolloverRelease = rollover))
            }
            is PressOutcome.Cancel -> reportPressCancel(st, outcome.reason, x, y, timeMs, keyUnderFinger)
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
                dismissKeyPreview()
                gestureState = PointerGestureState.LongPressPopupActive(kp, showLongPressPopup(keyDef, rect))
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

    private fun findKeyAt(x: Float, y: Float): Pair<Int, Int> {
        val activeVoronoi = when (touchAdaptMode) {
            PrefsStore.TouchAdaptMode.VISIBLE,
            PrefsStore.TouchAdaptMode.DIAGNOSTIC,
            -> visualVoronoiLayout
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
            // 2. Honest 1:1 Voronoi hit testing: VISIBLE/DIAGNOSTIC resolve drawn polygons first;
            // INVISIBLE resolves full-strength Power-Diagram sites directly.
            TouchCalibration.findVoronoiKey(
                layout = activeVoronoi,
                x = x,
                y = y,
                marginPx = keyMarginH,
                exactPolygonFirst = (touchAdaptMode == PrefsStore.TouchAdaptMode.VISIBLE ||
                    touchAdaptMode == PrefsStore.TouchAdaptMode.DIAGNOSTIC),
                verticalMarginPx = keyMarginV,
            )?.let { return it }
        }
        return KeyboardHitTester.findNearestKey(keyHitBoxes, x, y, height.toFloat(), keyMarginV)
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
        private const val SPACE_TRACKPAD_ACTIVATE_DP = 30f
        private const val SPACE_TRACKPAD_STEP_DP = 13f
        private const val VISIBLE_BORDER_SHIFT_SCALE = 0.35f
        private const val VISIBLE_LABEL_SHIFT_BLEND = 0.25f
        private const val MERGED_LETTER_SPACING = 0.05f
        private val OPTICALLY_CENTERED_GLYPHS = setOf(",", ".", "\u2190", "\u2192", "\u2191", "\u2193")
    }
}
