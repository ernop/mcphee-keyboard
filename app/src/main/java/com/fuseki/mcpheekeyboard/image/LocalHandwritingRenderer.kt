package com.fuseki.mcpheekeyboard.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Result of generating a handwritten or styled PNG (either local offline or via an AI image API).
 */
data class RenderedPngOutput(
    val file: File,
    val widthPx: Int,
    val heightPx: Int,
    val byteCount: Long,
    val durationMs: Long,
    val engineLabel: String,
    val styleLabel: String,
    val isAiGenerated: Boolean,
)

/**
 * 100% offline, deterministic Android Canvas handwritten PNG renderer.
 *
 * Renders exact McPhee-checked text onto procedural paper surfaces (warm cream cotton, ruled
 * notebook, index card, dot grid, literary parchment, clean white) using bundled SIL OFL 1.1
 * handwriting fonts and subtle deterministic ink/baseline micro-physics.
 */
object LocalHandwritingRenderer {

    private val typefaceCache = ConcurrentHashMap<String, Typeface>()

    private fun loadTypeface(context: Context, font: HandwritingFont): Typeface {
        return typefaceCache.getOrPut(font.assetPath) {
            Typeface.createFromAsset(context.applicationContext.assets, font.assetPath)
        }
    }

    /**
     * Renders [text] to a lossless PNG saved in app-private `handwriting_pngs/` storage.
     */
    fun renderToPng(
        context: Context,
        text: String,
        style: LocalHandwritingStyle,
        presetLabel: String? = null,
    ): RenderedPngOutput {
        val started = System.currentTimeMillis()
        val typeface = loadTypeface(context, style.font)
        val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            this.typeface = typeface
        }

        val plan = HandwritingLayoutPlanner.planLayout(
            rawText = text,
            style = style,
            measureAtSize = { s, sz ->
                measurePaint.textSize = sz
                measurePaint.measureText(s)
            },
        )

        val bitmap = Bitmap.createBitmap(plan.widthPx, plan.heightPx, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            drawPaperSurface(canvas, plan, style)
            drawHandwrittenWords(canvas, plan, style, typeface)

            val out = ByteArrayOutputStream(plan.widthPx * plan.heightPx / 4)
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            val pngBytes = out.toByteArray()
            val stem = "local_${style.font.id}_${style.paper.id}"
            val file = PngStorageHelper.savePngBytes(context, pngBytes, stem)
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            return RenderedPngOutput(
                file = file,
                widthPx = plan.widthPx,
                heightPx = plan.heightPx,
                byteCount = pngBytes.size.toLong(),
                durationMs = elapsed,
                engineLabel = "Local Phone",
                styleLabel = presetLabel ?: "${style.font.label} / ${style.paper.label}",
                isAiGenerated = false,
            )
        } finally {
            bitmap.recycle()
        }
    }

    private fun drawPaperSurface(
        canvas: Canvas,
        plan: HandwritingLayoutPlanner.LayoutPlan,
        style: LocalHandwritingStyle,
    ) {
        val w = plan.widthPx.toFloat()
        val h = plan.heightPx.toFloat()
        val paper = style.paper

        // Base paper color
        canvas.drawColor(paper.bgArgb)

        // Subtle warm paper lighting gradient (top-left softly brighter, outer edge gently shaded)
        if (paper.surfaceKind != PaperSurfaceKind.CLEAN_WHITE) {
            val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f,
                    0f,
                    w,
                    h,
                    paper.bgArgb,
                    paper.edgeShadeArgb,
                    Shader.TileMode.CLAMP,
                )
                alpha = 96
            }
            canvas.drawRect(0f, 0f, w, h, edgePaint)
        }

        // Deterministic micro-grain & cotton fibers
        if (paper.fiberStrength > 0.05f) {
            drawPaperFibers(canvas, plan, paper)
        }

        // Paper-specific rulings, dots, or archival frame
        when (paper.surfaceKind) {
            PaperSurfaceKind.RULED_NOTEBOOK -> drawRuledNotebook(canvas, plan, paper)
            PaperSurfaceKind.INDEX_CARD -> drawIndexCard(canvas, plan, paper)
            PaperSurfaceKind.DOT_GRID -> drawDotGrid(canvas, plan, paper)
            PaperSurfaceKind.LITERARY_BORDER -> drawLiteraryBorder(canvas, w, h, paper)
            PaperSurfaceKind.COTTON, PaperSurfaceKind.CLEAN_WHITE -> drawSimpleFrame(canvas, w, h, paper)
        }
    }

    private fun drawPaperFibers(
        canvas: Canvas,
        plan: HandwritingLayoutPlanner.LayoutPlan,
        paper: PaperStyle,
    ) {
        val w = plan.widthPx.toFloat()
        val h = plan.heightPx.toFloat()
        val rng = HandwritingLayoutPlanner.DeterministicRng(plan.seed xor 0x51A7F3C91024L)
        val areaScale = ((w * h) / (1200f * 900f)).coerceIn(0.6f, 2.5f)
        val speckCount = (1800 * areaScale * paper.fiberStrength).toInt().coerceAtMost(4500)
        val fiberCount = (220 * areaScale * paper.fiberStrength).toInt().coerceAtMost(600)

        val darkSpeck = Paint().apply {
            color = 0xFF7D6B52.toInt()
            style = Paint.Style.FILL
        }
        val lightSpeck = Paint().apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.FILL
        }
        for (i in 0 until speckCount) {
            val x = rng.nextUnitFloat() * w
            val y = rng.nextUnitFloat() * h
            val r = 0.7f + rng.nextUnitFloat() * 1.4f
            val p = if ((i and 1) == 0) darkSpeck else lightSpeck
            p.alpha = (8 + (rng.nextUnitFloat() * 13f * paper.fiberStrength).toInt()).coerceIn(4, 26)
            canvas.drawRect(x, y, x + r, y + r, p)
        }

        val fiberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF9C896C.toInt()
            strokeWidth = 0.85f
            style = Paint.Style.STROKE
        }
        for (i in 0 until fiberCount) {
            val x = rng.nextUnitFloat() * w
            val y = rng.nextUnitFloat() * h
            val len = 6f + rng.nextUnitFloat() * 18f
            val dy = rng.nextSignedFloat() * 2.5f
            fiberPaint.alpha = (7 + (rng.nextUnitFloat() * 10f * paper.fiberStrength).toInt()).coerceIn(4, 20)
            canvas.drawLine(x, y, x + len, y + dy, fiberPaint)
        }
    }

    private fun drawRuledNotebook(
        canvas: Canvas,
        plan: HandwritingLayoutPlanner.LayoutPlan,
        paper: PaperStyle,
    ) {
        val w = plan.widthPx.toFloat()
        val h = plan.heightPx.toFloat()
        val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.ruleArgb
            strokeWidth = max(1.5f, w / 680f)
        }
        val ruleOffset = plan.fontSizePx * 0.14f
        var y = plan.firstBaselineY + ruleOffset
        while (y < h - plan.marginBottomPx * 0.45f) {
            canvas.drawLine(w * 0.03f, y, w * 0.97f, y, rulePaint)
            y += plan.lineHeightPx
        }
        // Subtle rule above first line if headroom allows
        val topRule = plan.firstBaselineY + ruleOffset - plan.lineHeightPx
        if (topRule > h * 0.06f) {
            canvas.drawLine(w * 0.03f, topRule, w * 0.97f, topRule, rulePaint)
        }

        // Classic rose-red vertical left margin line
        val marginX = plan.marginLeftPx - max(22f, w * 0.028f)
        val marginPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.accentRuleArgb
            strokeWidth = max(2f, w / 540f)
        }
        canvas.drawLine(marginX, h * 0.02f, marginX, h * 0.98f, marginPaint)
        drawSimpleFrame(canvas, w, h, paper)
    }

    private fun drawIndexCard(
        canvas: Canvas,
        plan: HandwritingLayoutPlanner.LayoutPlan,
        paper: PaperStyle,
    ) {
        val w = plan.widthPx.toFloat()
        val h = plan.heightPx.toFloat()
        val ruleOffset = plan.fontSizePx * 0.14f

        // Coral-red header rule cleanly above the first line of writing
        val headerRuleY = max(h * 0.09f, plan.firstBaselineY + ruleOffset - plan.lineHeightPx * 0.92f)
        val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.accentRuleArgb
            strokeWidth = max(2.4f, w / 460f)
        }
        canvas.drawLine(w * 0.025f, headerRuleY, w * 0.975f, headerRuleY, redPaint)

        val bluePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.ruleArgb
            strokeWidth = max(1.5f, w / 680f)
        }
        var y = plan.firstBaselineY + ruleOffset
        while (y < h - plan.marginBottomPx * 0.42f) {
            canvas.drawLine(w * 0.025f, y, w * 0.975f, y, bluePaint)
            y += plan.lineHeightPx
        }
        drawSimpleFrame(canvas, w, h, paper)
    }

    private fun drawDotGrid(
        canvas: Canvas,
        plan: HandwritingLayoutPlanner.LayoutPlan,
        paper: PaperStyle,
    ) {
        val w = plan.widthPx.toFloat()
        val h = plan.heightPx.toFloat()
        val step = max(28f, plan.lineHeightPx * 0.5f)
        val dotRadius = max(1.4f, w / 720f)
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.ruleArgb
            style = Paint.Style.FILL
            alpha = 185
        }
        val padX = w * 0.055f
        val padY = h * 0.055f
        var y = padY
        while (y <= h - padY) {
            var x = padX
            while (x <= w - padX) {
                canvas.drawCircle(x, y, dotRadius, dotPaint)
                x += step
            }
            y += step
        }
        drawSimpleFrame(canvas, w, h, paper)
    }

    private fun drawLiteraryBorder(
        canvas: Canvas,
        w: Float,
        h: Float,
        paper: PaperStyle,
    ) {
        val outerInset = max(22f, min(w, h) * 0.032f)
        val innerInset = outerInset + max(8f, min(w, h) * 0.010f)
        val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.borderArgb
            style = Paint.Style.STROKE
            strokeWidth = max(2f, w / 520f)
        }
        val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.ruleArgb
            style = Paint.Style.STROKE
            strokeWidth = max(1f, w / 960f)
        }
        canvas.drawRect(outerInset, outerInset, w - outerInset, h - outerInset, outerPaint)
        canvas.drawRect(innerInset, innerInset, w - innerInset, h - innerInset, innerPaint)
    }

    private fun drawSimpleFrame(
        canvas: Canvas,
        w: Float,
        h: Float,
        paper: PaperStyle,
    ) {
        val stroke = max(1.5f, w / 720f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.borderArgb
            style = Paint.Style.STROKE
            strokeWidth = stroke
        }
        canvas.drawRect(stroke * 0.5f, stroke * 0.5f, w - stroke * 0.5f, h - stroke * 0.5f, paint)
    }

    private fun drawHandwrittenWords(
        canvas: Canvas,
        plan: HandwritingLayoutPlanner.LayoutPlan,
        style: LocalHandwritingStyle,
        typeface: Typeface,
    ) {
        val baseColor = style.ink.primaryArgb
        val r = Color.red(baseColor)
        val g = Color.green(baseColor)
        val b = Color.blue(baseColor)

        val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            this.typeface = typeface
            textSize = plan.fontSizePx
            isLinearText = true
        }
        val absorbPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            this.typeface = typeface
            textSize = plan.fontSizePx
            isLinearText = true
            color = Color.argb(22, r, g, b)
        }

        val absorbOffset = max(0.6f, plan.fontSizePx * 0.015f)
        for (word in plan.words) {
            val y = word.baselineY + word.dy
            canvas.save()
            canvas.translate(word.x, y)
            if (word.angleDeg != 0f) {
                canvas.rotate(word.angleDeg)
            }
            // Subtle fountain-pen ink absorption into paper fiber
            canvas.drawText(word.text, absorbOffset, absorbOffset * 0.8f, absorbPaint)
            // Crisp primary ink pass with natural ink pooling alpha
            inkPaint.color = Color.argb(word.inkAlpha, r, g, b)
            canvas.drawText(word.text, 0f, 0f, inkPaint)
            canvas.restore()
        }
    }
}
