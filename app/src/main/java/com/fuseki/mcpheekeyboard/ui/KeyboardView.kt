package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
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
import kotlin.math.abs
import kotlin.math.hypot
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

    interface KeyboardActionListener {
        fun onKeyPress(keyCode: Int, keyLabel: String, canonicalTap: SwipePoint? = null)
        fun onKeyLongPressCommit(charText: String)
        fun onSwipeGesture(points: List<SwipePoint>)
    }

    private var listener: KeyboardActionListener? = null

    var currentLayout: KeyboardLayout = KeyboardLayout.QWERTY
        private set
    private var shiftMode: ShiftMode = ShiftMode.OFF
    private var includeNumberRow: Boolean = false
    private var heightScale: Float = 1.0f
    private var hapticsEnabled: Boolean = true
    private var slideTypingEnabled: Boolean = true
    private var enterLabel: String = "\u21b5"
    private var touchAdaptMode: PrefsStore.TouchAdaptMode = PrefsStore.TouchAdaptMode.OFF
    private var touchCalibration: TouchCalibration.Profile = TouchCalibration.EMPTY

    private var keyDefs: List<List<KeyDef>> = KeyboardLayout.QWERTY.getRows(false)
    private var baseKeyRects: MutableList<MutableList<RectF>> = mutableListOf()
    private var keyRects: MutableList<MutableList<RectF>> = mutableListOf()
    private var keyHitBoxes: List<List<KeyHitBox>> = emptyList()
    private var coordMapper: SwipeCoordMapper? = null
    private var extraBottomTouchPadPx: Int = 0

    private var pressedRow: Int = -1
    private var pressedCol: Int = -1
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var lastX: Float = 0f
    private var lastY: Float = 0f
    private var didRepeat: Boolean = false

    private var swipeEligible: Boolean = false
    private var isSwiping: Boolean = false
    private var swipeTotalDistPx: Float = 0f
    private val swipePointsX = ArrayList<Float>(128)
    private val swipePointsY = ArrayList<Float>(128)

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
    private val keyBorderColor = ContextCompat.getColor(context, R.color.key_border)
    private val popupBgColor = ContextCompat.getColor(context, R.color.key_popup_background)
    private val density = resources.displayMetrics.density
    private val keyBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = keyBorderColor
    }
    private val adaptedBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = swipeTrailColor
        alpha = 85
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
    private val keyMargin = resources.getDimension(R.dimen.key_margin)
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

    fun setNumberRowEnabled(enabled: Boolean) {
        if (includeNumberRow == enabled) return
        includeNumberRow = enabled
        refreshRows()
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
        if (!enabled && (isSwiping || swipeEligible)) {
            clearTouchState()
        }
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
        staticBitmapDirty = true
        requestLayout()
        invalidate()
    }

    fun attachPreviewOverlay(view: TextView) {
        previewOverlay = view
        view.visibility = View.INVISIBLE
    }

    fun currentKeyboardHeightPx(): Int {
        val scaledKeyH = baseKeyHeight * heightScale
        val rowCount = keyDefs.size
        return (scaledKeyH * rowCount + keyMargin * (rowCount + 1)).toInt() + extraBottomTouchPadPx
    }

    private fun refreshRows() {
        keyDefs = currentLayout.getRows(includeNumberRow)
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
            return
        }

        val hitBoxes = ArrayList<List<KeyHitBox>>(keyDefs.size)
        val scaledKeyH = baseKeyHeight * heightScale
        val adaptActive = currentLayout == KeyboardLayout.QWERTY &&
            touchCalibration.isReady &&
            touchAdaptMode != PrefsStore.TouchAdaptMode.OFF
        var y = keyMargin
        for (row in keyDefs) {
            val rowBaseRects = mutableListOf<RectF>()
            val rowBaseBoxes = ArrayList<TouchCalibration.Box>(row.size)
            val totalWeight = row.sumOf { it.width.toDouble() }.toFloat().coerceAtLeast(1f)
            val nonSpacerCount = row.count { !it.isSpacer }
            val availableWidth = (totalWidth - keyMargin * (nonSpacerCount + 1)).coerceAtLeast(1f)
            var x = keyMargin
            for (keyDef in row) {
                val keyWidth = (keyDef.width / totalWeight) * availableWidth
                val rect = RectF(x, y, x + keyWidth, y + scaledKeyH)
                rowBaseRects.add(rect)
                rowBaseBoxes.add(TouchCalibration.Box(rect.left, rect.top, rect.right, rect.bottom))
                x += if (keyDef.isSpacer) keyWidth else keyWidth + keyMargin
            }
            baseKeyRects.add(rowBaseRects)

            if (adaptActive && touchAdaptMode == PrefsStore.TouchAdaptMode.VISIBLE) {
                val adapted = TouchCalibration.adaptRowBoxes(
                    row = row,
                    baseBoxes = rowBaseBoxes,
                    profile = touchCalibration,
                    marginPx = keyMargin,
                    verticalShiftScale = 0.25f,
                    maxVerticalShiftPx = keyMargin * 0.35f,
                )
                keyRects.add(adapted.mapTo(mutableListOf()) { RectF(it.left, it.top, it.right, it.bottom) })
                hitBoxes.add(
                    adapted.mapIndexed { idx, box ->
                        KeyHitBox(box.left, box.top, box.right, box.bottom, row[idx].isSpacer)
                    },
                )
            } else if (adaptActive && touchAdaptMode == PrefsStore.TouchAdaptMode.INVISIBLE) {
                val adaptedHits = TouchCalibration.adaptRowBoxes(
                    row = row,
                    baseBoxes = rowBaseBoxes,
                    profile = touchCalibration,
                    marginPx = keyMargin,
                    verticalShiftScale = 0.75f,
                    maxVerticalShiftPx = scaledKeyH * 0.16f,
                )
                keyRects.add(rowBaseRects.mapTo(mutableListOf()) { RectF(it) })
                hitBoxes.add(
                    adaptedHits.mapIndexed { idx, box ->
                        KeyHitBox(box.left, box.top, box.right, box.bottom, row[idx].isSpacer)
                    },
                )
            } else {
                keyRects.add(rowBaseRects.mapTo(mutableListOf()) { RectF(it) })
                hitBoxes.add(
                    rowBaseBoxes.mapIndexed { idx, box ->
                        KeyHitBox(box.left, box.top, box.right, box.bottom, row[idx].isSpacer)
                    },
                )
            }
            y += scaledKeyH + keyMargin
        }
        keyHitBoxes = hitBoxes
        // Always anchor canonical coordinate mapping to uniform unadapted rects so telemetry never drifts recursively.
        coordMapper = buildCoordMapper(baseKeyRects)
        staticBitmapDirty = true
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
                val baseRow = baseKeyRects.getOrNull(rowIndex)
                for ((colIndex, keyDef) in row.withIndex()) {
                    if (keyDef.isSpacer) continue
                    val rect = rectRow.getOrNull(colIndex) ?: continue
                    drawKey(c, rect, baseRow?.getOrNull(colIndex), keyDef, isPressed = false)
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
                val baseRect = baseKeyRects.getOrNull(pressedRow)?.getOrNull(pressedCol)
                if (keyDef != null && !keyDef.isSpacer && rect != null) {
                    drawKey(canvas, rect, baseRect, keyDef, isPressed = true)
                }
            }
        } else {
            canvas.drawColor(keyboardBgColor)
            for ((rowIndex, row) in keyDefs.withIndex()) {
                val rectRow = keyRects.getOrNull(rowIndex) ?: continue
                val baseRow = baseKeyRects.getOrNull(rowIndex)
                for ((colIndex, keyDef) in row.withIndex()) {
                    if (keyDef.isSpacer) continue
                    val rect = rectRow.getOrNull(colIndex) ?: continue
                    val isPressed = rowIndex == pressedRow && colIndex == pressedCol
                    drawKey(canvas, rect, baseRow?.getOrNull(colIndex), keyDef, isPressed)
                }
            }
        }

        if (isSwiping && swipePointsX.size >= 2) {
            drawSwipeTrail(canvas)
        }
    }

    private fun drawKey(canvas: Canvas, rect: RectF, baseRect: RectF?, keyDef: KeyDef, isPressed: Boolean) {
        val isAccentKey = !isPressed &&
            (keyDef.code == KeyCode.ENTER || (keyDef.code == KeyCode.SHIFT && shiftMode != ShiftMode.OFF) || (keyDef.code == KeyCode.SELECT_TOGGLE && selectMode))
        val visibleAdaptCal = if (
            touchAdaptMode == PrefsStore.TouchAdaptMode.VISIBLE &&
            currentLayout == KeyboardLayout.QWERTY &&
            touchCalibration.isReady &&
            !keyDef.isSpecial &&
            keyDef.label.length == 1
        ) {
            touchCalibration.forChar(keyDef.label[0])
        } else {
            null
        }
        keyPaint.color = when {
            isPressed -> keyPressedBgColor
            keyDef.code == KeyCode.ENTER -> actionBgColor
            keyDef.code == KeyCode.SHIFT && shiftMode != ShiftMode.OFF -> shiftActiveBgColor
            keyDef.code == KeyCode.SELECT_TOGGLE && selectMode -> shiftActiveBgColor
            keyDef.isSpecial -> specialBgColor
            else -> keyBgColor
        }
        canvas.drawRoundRect(rect, keyCornerRadius, keyCornerRadius, keyPaint)
        if (!isAccentKey && !isPressed) {
            val noticeablyAdapted = visibleAdaptCal != null &&
                (abs(visibleAdaptCal.biasX) >= 0.06f || abs(visibleAdaptCal.widthWeight - 1f) >= 0.05f)
            canvas.drawRoundRect(
                rect,
                keyCornerRadius,
                keyCornerRadius,
                if (noticeablyAdapted) adaptedBorderPaint else keyBorderPaint,
            )
        }

        if (visibleAdaptCal != null && !isPressed && baseRect != null) {
            val mapper = coordMapper
            if (mapper != null) {
                val dotPad = 4f * density
                val rawDotX = baseRect.centerX() + visibleAdaptCal.biasX * mapper.unitW
                val rawDotY = baseRect.centerY() + visibleAdaptCal.biasY * mapper.unitH
                val dotX = rawDotX.coerceIn(rect.left + dotPad, (rect.right - dotPad).coerceAtLeast(rect.left + dotPad))
                val dotY = rawDotY.coerceIn(rect.top + dotPad, (rect.bottom - dotPad).coerceAtLeast(rect.top + dotPad))
                canvas.drawCircle(dotX, dotY, 2.4f * density, centroidDotPaint)
            }
        }

        val displayLabel = displayLabelFor(keyDef)
        textPaint.color = if (isAccentKey) keyTextOnAccent else keyTextColor
        textPaint.textSize = when {
            displayLabel.length > 2 -> keyTextSizeSmall * 0.9f
            displayLabel.length > 1 -> keyTextSizeSmall
            else -> keyTextSize
        }
        textPaint.isFakeBoldText = keyDef.code == KeyCode.ENTER || keyDef.code == KeyCode.SHIFT

        val textY = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(displayLabel, rect.centerX(), textY, textPaint)

        if (keyDef.code == KeyCode.SHIFT && shiftMode == ShiftMode.CAPS_LOCK) {
            accentPaint.color = if (isAccentKey) keyTextOnAccent else keyTextColor
            val barW = rect.width() * 0.36f
            val barY = rect.bottom - keyCornerRadius * 1.1f
            canvas.drawRoundRect(
                rect.centerX() - barW / 2f,
                barY,
                rect.centerX() + barW / 2f,
                barY + 3f * resources.displayMetrics.density,
                2f,
                2f,
                accentPaint,
            )
        }

        if (keyDef.longPressChars.isNotEmpty() && !keyDef.isSpecial) {
            val hint = keyDef.longPressChars.first().toString()
            val inset = resources.displayMetrics.density * 4f
            canvas.drawText(hint, rect.right - inset, rect.top - hintPaint.ascent() + inset * 0.4f, hintPaint)
        }
    }

    private fun displayLabelFor(keyDef: KeyDef): String = when {
        keyDef.code == KeyCode.SHIFT -> when (shiftMode) {
            ShiftMode.OFF -> "\u21e7"
            ShiftMode.SHIFTED -> "\u21e7"
            ShiftMode.CAPS_LOCK -> "\u21ea"
        }
        keyDef.code == KeyCode.ENTER -> enterLabel
        keyDef.label.length == 1 && keyDef.label[0].isLetter() -> {
            if (shiftMode != ShiftMode.OFF) keyDef.label.uppercase() else keyDef.label.lowercase()
        }
        else -> keyDef.label
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                clearTouchState()
                activePointerId = event.getPointerId(0)
                startPointerPress(event.x, event.y)
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (longPressPopup?.isShowing == true) {
                    return true
                }
                if (isSwiping) {
                    finishActivePointer(lastX, lastY)
                } else {
                    val curKey = keyDefs.getOrNull(pressedRow)?.getOrNull(pressedCol)
                    val mapper = coordMapper
                    if (
                        curKey != null &&
                        !curKey.isSpacer &&
                        (curKey.code !in KeyCode.REPEATING || !didRepeat)
                    ) {
                        val canonicalTap = if (
                            currentLayout == KeyboardLayout.QWERTY &&
                            mapper != null &&
                            isSwipeLetterKey(curKey)
                        ) {
                            mapper.toCanonical(downX, downY)
                        } else {
                            null
                        }
                        listener?.onKeyPress(curKey.code, curKey.label, canonicalTap)
                    }
                    clearTouchState()
                }
                val pIdx = event.actionIndex
                activePointerId = event.getPointerId(pIdx)
                startPointerPress(event.getX(pIdx), event.getY(pIdx))
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                lastX = x
                lastY = y

                if (longPressPopup?.isShowing == true) {
                    updateLongPressSelection(x)
                    return true
                }

                if (swipeEligible) {
                    val stepPx = TRAIL_SAMPLE_STEP_DP * resources.displayMetrics.density
                    for (h in 0 until event.historySize) {
                        recordSwipeSample(event.getHistoricalX(idx, h), event.getHistoricalY(idx, h), stepPx)
                    }
                    recordSwipeSample(x, y, stepPx)

                    if (!isSwiping) {
                        val mapper = coordMapper
                        val (row, col) = findKeyAt(x, y)
                        if (mapper != null && y >= mapper.letterBandTop && y <= mapper.letterBandBottom) {
                            val leftStartKey = row != pressedRow || col != pressedCol
                            val netDistPx = hypot(x - downX, y - downY)
                            if (KeyboardHitTester.shouldStartSwipe(leftStartKey, netDistPx, swipeTotalDistPx, mapper.unitW)) {
                                isSwiping = true
                                cancelHoldRunnables()
                                dismissKeyPreview()
                                pressedRow = -1
                                pressedCol = -1
                                invalidate()
                            }
                        }
                        return true
                    } else {
                        invalidate()
                        return true
                    }
                }

                val moveThreshold = (coordMapper?.unitW ?: (40f * resources.displayMetrics.density)) * 0.45f
                if (hypot(x - downX, y - downY) >= moveThreshold) {
                    val (row, col) = findKeyAt(x, y)
                    if (row >= 0 && col >= 0 && (row != pressedRow || col != pressedCol)) {
                        cancelHoldRunnables()
                        dismissKeyPreview()
                        setPressedKey(row, col)
                        val nextKey = keyDefs[row][col]
                        val nextRect = keyRects[row][col]
                        showKeyPreview(nextKey, nextRect)
                        scheduleHoldAction(nextKey, nextRect)
                    }
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val pIdx = event.actionIndex
                if (event.getPointerId(pIdx) != activePointerId) {
                    return true
                }
                return finishActivePointer(event.getX(pIdx), event.getY(pIdx))
            }

            MotionEvent.ACTION_UP -> {
                val idx = event.findPointerIndex(activePointerId)
                val upX = if (idx >= 0) event.getX(idx) else event.x
                val upY = if (idx >= 0) event.getY(idx) else event.y
                return finishActivePointer(upX, upY)
            }

            MotionEvent.ACTION_CANCEL -> {
                clearTouchState()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun startPointerPress(x: Float, y: Float) {
        downX = x
        downY = y
        lastX = x
        lastY = y
        didRepeat = false
        val (row, col) = findKeyAt(x, y)
        val keyDef = if (row >= 0 && col >= 0) keyDefs[row][col] else null
        swipeEligible = slideTypingEnabled &&
            currentLayout == KeyboardLayout.QWERTY &&
            coordMapper != null &&
            keyDef != null &&
            isSwipeLetterKey(keyDef)
        if (swipeEligible) {
            swipePointsX.add(x)
            swipePointsY.add(y)
        }
        if (row >= 0 && col >= 0 && keyDef != null) {
            setPressedKey(row, col)
            if (hapticsEnabled) {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
            val rect = keyRects[row][col]
            showKeyPreview(keyDef, rect)
            scheduleHoldAction(keyDef, rect)
        }
    }

    private fun finishActivePointer(upX: Float, upY: Float): Boolean {
        cancelHoldRunnables()
        dismissKeyPreview()

        if (isSwiping) {
            recordSwipeSample(upX, upY, minStepPx = 0.5f)
            val mapper = coordMapper
            val canonicalPoints = if (mapper != null && swipePointsX.size >= 2) {
                List(swipePointsX.size) { i ->
                    mapper.toCanonical(swipePointsX[i], swipePointsY[i])
                }
            } else {
                null
            }
            clearTouchState()
            if (canonicalPoints != null) {
                listener?.onSwipeGesture(canonicalPoints)
            }
            return true
        }

        if (longPressPopup?.isShowing == true) {
            val chosen = longPressChars.getOrNull(longPressSelectedIndex)
            dismissLongPressPopup()
            clearTouchState()
            if (!chosen.isNullOrEmpty()) {
                listener?.onKeyLongPressCommit(chosen)
            }
            return true
        }

        val keyDef = keyDefs.getOrNull(pressedRow)?.getOrNull(pressedCol)
        val mapper = coordMapper
        val canonicalTap = if (
            keyDef != null &&
            currentLayout == KeyboardLayout.QWERTY &&
            mapper != null &&
            isSwipeLetterKey(keyDef)
        ) {
            mapper.toCanonical(downX, downY)
        } else {
            null
        }
        val skipDueToRepeat = keyDef != null && keyDef.code in KeyCode.REPEATING && didRepeat
        clearTouchState()
        if (keyDef != null && !keyDef.isSpacer && !skipDueToRepeat) {
            listener?.onKeyPress(keyDef.code, keyDef.label, canonicalTap)
        }
        return true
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
        pressedRow = -1
        pressedCol = -1
        activePointerId = MotionEvent.INVALID_POINTER_ID
        downX = 0f
        downY = 0f
        lastX = 0f
        lastY = 0f
        didRepeat = false
        swipeEligible = false
        isSwiping = false
        swipeTotalDistPx = 0f
        swipePointsX.clear()
        swipePointsY.clear()
        invalidate()
    }

    private fun recordSwipeSample(x: Float, y: Float, minStepPx: Float) {
        if (swipePointsX.isEmpty()) {
            swipePointsX.add(x)
            swipePointsY.add(y)
            return
        }
        val lastX = swipePointsX[swipePointsX.size - 1]
        val lastY = swipePointsY[swipePointsY.size - 1]
        val step = hypot(x - lastX, y - lastY)
        if (step < minStepPx) return
        swipeTotalDistPx += step
        if (swipePointsX.size < MAX_SWIPE_SAMPLES) {
            swipePointsX.add(x)
            swipePointsY.add(y)
        }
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
        var qRect: RectF? = null
        var pRect: RectF? = null
        var zRect: RectF? = null
        for ((rowIdx, row) in keyDefs.withIndex()) {
            val rectRow = sourceRects.getOrNull(rowIdx) ?: continue
            for ((colIdx, keyDef) in row.withIndex()) {
                val rect = rectRow.getOrNull(colIdx) ?: continue
                when (keyDef.label) {
                    "q" -> qRect = rect
                    "p" -> pRect = rect
                    "z" -> zRect = rect
                }
            }
        }
        val q = qRect ?: return null
        val p = pRect ?: return null
        val z = zRect ?: return null
        val unitW = (p.centerX() - q.centerX()) / 9f
        val unitH = (z.centerY() - q.centerY()) / 2f
        if (unitW <= 1f || unitH <= 1f) return null
        return SwipeCoordMapper(
            qCenterX = q.centerX(),
            qCenterY = q.centerY(),
            unitW = unitW,
            unitH = unitH,
            letterBandTop = q.top - keyMargin,
            letterBandBottom = z.bottom + keyMargin * 2f,
        )
    }

    private fun isSwipeLetterKey(keyDef: KeyDef): Boolean =
        !keyDef.isSpecial && !keyDef.isSpacer && keyDef.label.length == 1 && keyDef.label[0] in 'a'..'z'

    private class SwipeCoordMapper(
        val qCenterX: Float,
        val qCenterY: Float,
        val unitW: Float,
        val unitH: Float,
        val letterBandTop: Float,
        val letterBandBottom: Float,
    ) {
        fun toCanonical(px: Float, py: Float): SwipePoint = SwipePoint(
            x = (px - qCenterX) / unitW + SwipeGeometry.Q_CANONICAL_X,
            y = (py - qCenterY) * SwipeGeometry.ROW_ASPECT / unitH + SwipeGeometry.Q_CANONICAL_Y,
        )
    }

    private fun setPressedKey(row: Int, col: Int) {
        pressedRow = row
        pressedCol = col
        invalidate()
    }

    private fun scheduleHoldAction(keyDef: KeyDef, rect: RectF) {
        cancelHoldRunnables()
        if (keyDef.code in KeyCode.REPEATING) {
            val repeatCode = keyDef.code
            val repeatLabel = keyDef.label
            val repeater = object : Runnable {
                override fun run() {
                    if (pressedRow >= 0 && pressedCol >= 0) {
                        didRepeat = true
                        listener?.onKeyPress(repeatCode, repeatLabel)
                        postDelayed(this, DELETE_REPEAT_MS)
                    }
                }
            }
            deleteRepeatRunnable = repeater
            postDelayed(repeater, HOLD_DELAY_MS)
        } else if (keyDef.longPressChars.isNotEmpty() && !keyDef.isSpecial) {
            val runner = Runnable {
                dismissKeyPreview()
                showLongPressPopup(keyDef, rect)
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

    private fun showLongPressPopup(keyDef: KeyDef, rect: RectF) {
        dismissLongPressPopup()
        val chars = keyDef.longPressChars.map { c ->
            val s = c.toString()
            if (shiftMode != ShiftMode.OFF && s.length == 1 && s[0].isLetter()) s.uppercase() else s
        }
        if (chars.isEmpty()) return

        val density = resources.displayMetrics.density
        val cellW = (38 * density).toInt()
        val cellH = (44 * density).toInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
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

        val totalW = chars.size * cellW + (8 * density).toInt()
        val totalH = cellH + (8 * density).toInt()
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val x = (loc[0] + rect.centerX() - totalW / 2f).toInt()
            .coerceIn((4 * density).toInt(), (width - totalW - (4 * density).toInt()).coerceAtLeast(0))
        val y = (loc[1] + rect.top - totalH - 6 * density).toInt()

        longPressChars = chars
        longPressCells = cells
        longPressPopupX = x - loc[0]
        longPressCellWidthPx = cellW.toFloat()
        selectLongPressIndex(0)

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

    private fun findKeyAt(x: Float, y: Float): Pair<Int, Int> =
        KeyboardHitTester.findNearestKey(keyHitBoxes, x, y, height.toFloat(), keyMargin)

    companion object {
        private const val HOLD_DELAY_MS = 380L
        private const val DELETE_REPEAT_MS = 55L
        private const val TRAIL_SAMPLE_STEP_DP = 3.5f
        private const val TRAIL_MAX_SEGMENTS = 26
        private const val MAX_SWIPE_SAMPLES = 512
    }
}
