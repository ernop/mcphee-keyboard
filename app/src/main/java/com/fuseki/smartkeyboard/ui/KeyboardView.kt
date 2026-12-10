package com.fuseki.smartkeyboard.ui

import android.content.Context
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
import com.fuseki.smartkeyboard.R
import com.fuseki.smartkeyboard.mcphee.ShiftMode

/**
 * Custom Canvas keyboard view with immediate touch highlight, floating key preview,
 * hold-to-pick alternate characters, and hold-to-repeat backspace.
 */
class KeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    interface KeyboardActionListener {
        fun onKeyPress(keyCode: Int, keyLabel: String)
        fun onKeyLongPressCommit(charText: String)
    }

    private var listener: KeyboardActionListener? = null

    var currentLayout: KeyboardLayout = KeyboardLayout.QWERTY
        private set
    private var shiftMode: ShiftMode = ShiftMode.OFF
    private var includeNumberRow: Boolean = false
    private var heightScale: Float = 1.0f
    private var hapticsEnabled: Boolean = true
    private var enterLabel: String = "\u21b5"

    private var keyDefs: List<List<KeyDef>> = KeyboardLayout.QWERTY.getRows(false)
    private var keyRects: MutableList<MutableList<RectF>> = mutableListOf()

    private var pressedRow: Int = -1
    private var pressedCol: Int = -1
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID

    private var longPressRunnable: Runnable? = null
    private var deleteRepeatRunnable: Runnable? = null

    private var previewPopup: PopupWindow? = null
    private var previewText: TextView? = null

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

    private val keyboardBgColor = ContextCompat.getColor(context, R.color.keyboard_background)
    private val keyBgColor = ContextCompat.getColor(context, R.color.key_background)
    private val keyPressedBgColor = ContextCompat.getColor(context, R.color.key_background_pressed)
    private val specialBgColor = ContextCompat.getColor(context, R.color.key_special_background)
    private val actionBgColor = ContextCompat.getColor(context, R.color.key_action_background)
    private val shiftActiveBgColor = ContextCompat.getColor(context, R.color.key_shift_active)
    private val keyTextColor = ContextCompat.getColor(context, R.color.key_text)
    private val keyHintColor = ContextCompat.getColor(context, R.color.key_text_secondary)
    private val popupBgColor = ContextCompat.getColor(context, R.color.key_popup_background)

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
        requestLayout()
        invalidate()
    }

    fun setHapticsEnabled(enabled: Boolean) {
        hapticsEnabled = enabled
    }

    fun setShiftMode(mode: ShiftMode) {
        if (shiftMode == mode) return
        shiftMode = mode
        invalidate()
    }

    fun setEnterLabel(label: String) {
        if (enterLabel == label) return
        enterLabel = label
        invalidate()
    }

    fun currentKeyboardHeightPx(): Int {
        val scaledKeyH = baseKeyHeight * heightScale
        val rowCount = keyDefs.size
        return (scaledKeyH * rowCount + keyMargin * (rowCount + 1)).toInt()
    }

    private fun refreshRows() {
        keyDefs = currentLayout.getRows(includeNumberRow)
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
        val totalWidth = width.toFloat()
        if (totalWidth <= 0f) return

        val scaledKeyH = baseKeyHeight * heightScale
        var y = keyMargin
        for (row in keyDefs) {
            val rowRects = mutableListOf<RectF>()
            val totalWeight = row.sumOf { it.width.toDouble() }.toFloat().coerceAtLeast(1f)
            val nonSpacerCount = row.count { !it.isSpacer }
            val availableWidth = (totalWidth - keyMargin * (nonSpacerCount + 1)).coerceAtLeast(1f)
            var x = keyMargin
            for (keyDef in row) {
                val keyWidth = (keyDef.width / totalWeight) * availableWidth
                if (keyDef.isSpacer) {
                    rowRects.add(RectF(x, y, x + keyWidth, y + scaledKeyH))
                    x += keyWidth
                } else {
                    rowRects.add(RectF(x, y, x + keyWidth, y + scaledKeyH))
                    x += keyWidth + keyMargin
                }
            }
            keyRects.add(rowRects)
            y += scaledKeyH + keyMargin
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(keyboardBgColor)

        for ((rowIndex, row) in keyDefs.withIndex()) {
            val rectRow = keyRects.getOrNull(rowIndex) ?: continue
            for ((colIndex, keyDef) in row.withIndex()) {
                if (keyDef.isSpacer) continue
                val rect = rectRow.getOrNull(colIndex) ?: continue
                val isPressed = rowIndex == pressedRow && colIndex == pressedCol
                drawKey(canvas, rect, keyDef, isPressed)
            }
        }
    }

    private fun drawKey(canvas: Canvas, rect: RectF, keyDef: KeyDef, isPressed: Boolean) {
        keyPaint.color = when {
            isPressed -> keyPressedBgColor
            keyDef.code == KeyCode.ENTER -> actionBgColor
            keyDef.code == KeyCode.SHIFT && shiftMode != ShiftMode.OFF -> shiftActiveBgColor
            keyDef.isSpecial -> specialBgColor
            else -> keyBgColor
        }
        canvas.drawRoundRect(rect, keyCornerRadius, keyCornerRadius, keyPaint)

        val displayLabel = displayLabelFor(keyDef)
        textPaint.color = keyTextColor
        textPaint.textSize = when {
            displayLabel.length > 2 -> keyTextSizeSmall * 0.9f
            displayLabel.length > 1 -> keyTextSizeSmall
            else -> keyTextSize
        }
        textPaint.isFakeBoldText = keyDef.code == KeyCode.ENTER || keyDef.code == KeyCode.SHIFT

        val textY = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(displayLabel, rect.centerX(), textY, textPaint)

        if (keyDef.code == KeyCode.SHIFT && shiftMode == ShiftMode.CAPS_LOCK) {
            accentPaint.color = keyTextColor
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
                activePointerId = event.getPointerId(0)

                val (row, col) = findKeyAt(event.x, event.y)
                if (row >= 0 && col >= 0) {
                    setPressedKey(row, col)
                    if (hapticsEnabled) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    val keyDef = keyDefs[row][col]
                    val rect = keyRects[row][col]
                    showKeyPreview(keyDef, rect)
                    scheduleHoldAction(keyDef, rect)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId).takeIf { it >= 0 } ?: 0
                val x = event.getX(idx)
                val y = event.getY(idx)

                if (longPressPopup?.isShowing == true) {
                    updateLongPressSelection(x)
                    return true
                }

                val (row, col) = findKeyAt(x, y)
                if (row != pressedRow || col != pressedCol) {
                    cancelHoldRunnables()
                    dismissKeyPreview()
                    setPressedKey(row, col)
                    if (row >= 0 && col >= 0) {
                        val nextKey = keyDefs[row][col]
                        val nextRect = keyRects[row][col]
                        showKeyPreview(nextKey, nextRect)
                        scheduleHoldAction(nextKey, nextRect)
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                cancelHoldRunnables()
                dismissKeyPreview()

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
                clearTouchState()
                if (keyDef != null && !keyDef.isSpacer) {
                    listener?.onKeyPress(keyDef.code, keyDef.label)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                clearTouchState()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        clearTouchState()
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
        invalidate()
    }

    private fun setPressedKey(row: Int, col: Int) {
        pressedRow = row
        pressedCol = col
        invalidate()
    }

    private fun scheduleHoldAction(keyDef: KeyDef, rect: RectF) {
        cancelHoldRunnables()
        if (keyDef.code == KeyCode.DELETE) {
            val repeater = object : Runnable {
                override fun run() {
                    if (pressedRow >= 0 && pressedCol >= 0) {
                        listener?.onKeyPress(KeyCode.DELETE, keyDef.label)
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
        if (keyDef.isSpecial || keyDef.isSpacer || keyDef.code == KeyCode.SPACE) {
            dismissKeyPreview()
            return
        }
        val label = displayLabelFor(keyDef)
        val density = resources.displayMetrics.density
        val w = (rect.width() * 1.15f).toInt().coerceAtLeast((38 * density).toInt())
        val h = (rect.height() * 1.1f).toInt().coerceAtLeast((44 * density).toInt())

        val tv = previewText ?: TextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(keyTextColor)
            textSize = 24f
            background = GradientDrawable().apply {
                setColor(popupBgColor)
                cornerRadius = 8f * density
                setStroke((1 * density).toInt(), shiftActiveBgColor)
            }
        }.also { previewText = it }

        tv.text = label
        val popup = previewPopup ?: PopupWindow(tv, w, h, false).apply {
            isTouchable = false
            isClippingEnabled = false
        }.also { previewPopup = it }

        popup.width = w
        popup.height = h
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val popupX = (loc[0] + rect.centerX() - w / 2f).toInt().coerceIn(0, (width - w).coerceAtLeast(0))
        val popupY = (loc[1] + rect.top - h - 6 * density).toInt()
        if (popup.isShowing) {
            popup.update(popupX, popupY, w, h)
        } else {
            popup.showAtLocation(this, Gravity.NO_GRAVITY, popupX, popupY)
        }
    }

    private fun dismissKeyPreview() {
        previewPopup?.takeIf { it.isShowing }?.dismiss()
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
                setStroke((1 * density).toInt(), shiftActiveBgColor)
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
                tv.background = GradientDrawable().apply {
                    setColor(actionBgColor)
                    cornerRadius = 6f * density
                }
            } else {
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
        for ((rowIndex, rowRects) in keyRects.withIndex()) {
            for ((colIndex, rect) in rowRects.withIndex()) {
                val def = keyDefs.getOrNull(rowIndex)?.getOrNull(colIndex) ?: continue
                if (def.isSpacer) continue
                if (rect.contains(x, y)) {
                    return rowIndex to colIndex
                }
            }
        }
        return -1 to -1
    }

    companion object {
        private const val HOLD_DELAY_MS = 380L
        private const val DELETE_REPEAT_MS = 55L
    }
}
