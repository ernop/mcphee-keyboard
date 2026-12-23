package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.R

/**
 * Lightweight schematic preview of a [PrefsStore.QwertyDesign] rendered directly from
 * [KeyboardLayout.QWERTY] row widths without allocating a [KeyboardView] or decoder.
 */
class LayoutMiniMapView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.keyboard_background)
        style = Paint.Style.FILL
    }
    private val letterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.key_background)
        style = Paint.Style.FILL
    }
    private val mergedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE3EEF8.toInt()
        style = Paint.Style.FILL
    }
    private val specialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.key_special_background)
        style = Paint.Style.FILL
    }
    private val actionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.key_action_background)
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.key_border)
        style = Paint.Style.STROKE
        strokeWidth = (0.75f * density).coerceAtLeast(1f)
    }

    private val rect = RectF()
    private var rows: List<List<KeyDef>> = emptyList()
    private var rowScales: List<Float> = emptyList()

    var design: PrefsStore.QwertyDesign = PrefsStore.QwertyDesign.COMPACT_16_ASTRA
        set(value) {
            if (field == value && rows.isNotEmpty()) return
            field = value
            val loaded = KeyboardLayout.QWERTY.getRows(includeNumberRow = false, qwertyDesign = value)
            rows = loaded
            rowScales = loaded.mapIndexed { idx, row ->
                KeyboardLayout.rowHeightScale(value, row, isLastRow = idx == loaded.lastIndex)
            }
            invalidate()
        }

    init {
        design = PrefsStore.QwertyDesign.COMPACT_16_ASTRA
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || rows.isEmpty()) return

        val outerR = 4f * density
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, outerR, outerR, bgPaint)

        val pad = 2f * density
        val gap = 1.2f * density
        val keyR = 1.8f * density
        val availW = (w - 2f * pad).coerceAtLeast(1f)
        val availH = (h - 2f * pad).coerceAtLeast(1f)
        val totalScale = rowScales.sum().coerceAtLeast(1f)
        val totalVGap = gap * (rows.size - 1).coerceAtLeast(0)
        val usableH = (availH - totalVGap).coerceAtLeast(1f)

        var y = pad
        for ((rIdx, row) in rows.withIndex()) {
            val rowH = usableH * (rowScales[rIdx] / totalScale)
            val rowWeight = row.sumOf { it.width.toDouble() }.toFloat().coerceAtLeast(1f)
            var x = pad
            for (key in row) {
                val kw = availW * (key.width / rowWeight)
                if (!key.isSpacer) {
                    val left = x + gap * 0.5f
                    val right = (x + kw - gap * 0.5f).coerceAtLeast(left + 1f)
                    rect.set(left, y, right, y + rowH)
                    val fill = when {
                        key.code == KeyCode.ENTER -> actionPaint
                        key.isSpecial -> specialPaint
                        key.mergedChars.length >= 2 -> mergedPaint
                        else -> letterPaint
                    }
                    canvas.drawRoundRect(rect, keyR, keyR, fill)
                    canvas.drawRoundRect(rect, keyR, keyR, strokePaint)
                }
                x += kw
            }
            y += rowH + gap
        }
    }
}
