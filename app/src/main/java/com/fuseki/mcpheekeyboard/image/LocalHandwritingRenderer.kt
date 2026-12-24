package com.fuseki.mcpheekeyboard.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Result of generating a handwritten or styled PNG (either local offline or via an AI image API).
 *
 * Reading [file] for the first time stores the picture. A local preview is replaced with every change of
 * its text or style, so one that is only looked at never becomes a file.
 */
class RenderedPngOutput(
    val pngBytes: ByteArray,
    val widthPx: Int,
    val heightPx: Int,
    val durationMs: Long,
    val engineLabel: String,
    val styleLabel: String,
    val isAiGenerated: Boolean,
    store: (ByteArray) -> File,
) {
    val file: File by lazy { store(pngBytes) }
}

/**
 * 100% offline, deterministic photorealistic Android Canvas handwritten PNG renderer.
 *
 * Crafts tactile, frame-filling handwritten stationery cards:
 * - Strong bundled open-source handwriting fonts (with OpenType variable `wght` pressure buckets
 *   on variable fonts like Caveat and Edu TAS Beginner, plus calibrated nib stroke fullness).
 * - Multi-octave procedural cotton-rag paper texture, warm natural window-light wash, subtle
 *   studio desk backdrop with directional contact + ambient shadow, and authentic rulings.
 * - Multi-pass fountain-pen ink shading (vertical ink-pooling gradient, paper-fiber micro-bleed,
 *   and subtle organic baseline flow).
 */
object LocalHandwritingRenderer {

    private val typefaceCache = ConcurrentHashMap<String, Typeface>()

    private fun loadTypeface(context: Context, font: HandwritingFont, weightOffset: Int = 0): Typeface {
        val targetWeight = font.variableWeight?.let { (it + weightOffset).coerceIn(400, 750) }
        val cacheKey = "${font.assetPath}|${targetWeight ?: "static"}"
        return typefaceCache.getOrPut(cacheKey) {
            if (targetWeight != null) {
                Typeface.Builder(context.applicationContext.assets, font.assetPath)
                    .setFontVariationSettings("'wght' $targetWeight")
                    .build()
            } else {
                Typeface.createFromAsset(context.applicationContext.assets, font.assetPath)
            }
        }
    }

    /** Renders [text] to a lossless PNG and stores it in app-private `handwriting_pngs/` at once. */
    fun renderToPng(
        context: Context,
        text: String,
        style: LocalHandwritingStyle,
        presetLabel: String? = null,
    ): RenderedPngOutput = render(context, text, style, presetLabel).also { it.file }

    /** Renders [text] to a lossless PNG that is stored on its first use. */
    fun render(
        context: Context,
        text: String,
        style: LocalHandwritingStyle,
        presetLabel: String? = null,
    ): RenderedPngOutput {
        val started = System.currentTimeMillis()
        val mainTypeface = loadTypeface(context, style.font, weightOffset = 0)
        val lightTypeface = loadTypeface(context, style.font, weightOffset = -35)
        val heavyTypeface = loadTypeface(context, style.font, weightOffset = 35)

        val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = mainTypeface
            this.style = Paint.Style.FILL_AND_STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        val plan = HandwritingLayoutPlanner.planLayout(
            rawText = text,
            style = style,
            measureAtSize = { s, sz ->
                measurePaint.textSize = sz
                measurePaint.strokeWidth = sz * style.font.strokeBoost
                measurePaint.measureText(s)
            },
        )

        val bitmap = Bitmap.createBitmap(plan.widthPx, plan.heightPx, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            drawPhotographicPaperCard(canvas, plan, style)
            drawRealisticInkWords(canvas, plan, style, lightTypeface, mainTypeface, heavyTypeface)

            val out = ByteArrayOutputStream(plan.widthPx * plan.heightPx / 3)
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            val pngBytes = out.toByteArray()
            val stem = "local_${style.font.id}_${style.paper.id}_${style.cardSize.id}"
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            return RenderedPngOutput(
                pngBytes = pngBytes,
                widthPx = plan.widthPx,
                heightPx = plan.heightPx,
                durationMs = elapsed,
                engineLabel = "Local Phone",
                styleLabel = presetLabel ?: "${style.font.label} / ${style.paper.label}",
                isAiGenerated = false,
                store = { PngStorageHelper.savePngBytes(context, it, stem) },
            )
        } finally {
            bitmap.recycle()
        }
    }

    private fun drawPhotographicPaperCard(
        canvas: Canvas,
        plan: HandwritingLayoutPlanner.LayoutPlan,
        style: LocalHandwritingStyle,
    ) {
        val w = plan.widthPx
        val h = plan.heightPx
        val paper = style.paper
        val inset = plan.cardInsetPx
        val cardRect = RectF(inset, inset, w - inset, h - inset)

        if (paper.showDeskFrame && inset > 0f) {
            drawStudioBackdropAndShadow(canvas, w, h, cardRect, paper, plan.seed)
        } else {
            canvas.drawColor(paper.bgArgb)
        }

        // Clip inside the physical paper card for genuine cotton texture, lighting & rulings
        canvas.save()
        canvas.clipRect(cardRect)

        // Procedural tactile cotton-rag paper bitmap (multi-octave grain + natural sunlight gradient)
        drawTexturedPaperPixels(canvas, cardRect, paper, plan.seed)

        // Subtle warm directional window-light highlight from upper-left
        if (paper.surfaceKind != PaperSurfaceKind.CLEAN_WHITE) {
            val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    cardRect.left + cardRect.width() * 0.16f,
                    cardRect.top + cardRect.height() * 0.12f,
                    max(cardRect.width(), cardRect.height()) * 0.92f,
                    intArrayOf(
                        Color.argb(46, 255, 252, 244),
                        Color.argb(10, 255, 248, 234),
                        Color.argb(30, 146, 122, 92),
                    ),
                    floatArrayOf(0f, 0.58f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(cardRect, sunPaint)
        }

        // Paper-specific rulings, dots, or archival double frame
        when (paper.surfaceKind) {
            PaperSurfaceKind.RULED_NOTEBOOK -> drawRuledNotebook(canvas, cardRect, plan, paper)
            PaperSurfaceKind.INDEX_CARD -> drawIndexCard(canvas, cardRect, plan, paper)
            PaperSurfaceKind.DOT_GRID -> drawDotGrid(canvas, cardRect, plan, paper)
            PaperSurfaceKind.LITERARY_BORDER -> drawLiteraryBorder(canvas, cardRect, paper)
            PaperSurfaceKind.COTTON, PaperSurfaceKind.CLEAN_WHITE -> Unit
        }

        // Tactile cut-paper bevel edges (bright highlight along top-left, subtle shadow bottom-right)
        drawCardCutEdges(canvas, cardRect, paper)
        canvas.restore()
    }

    private fun drawStudioBackdropAndShadow(
        canvas: Canvas,
        w: Int,
        h: Int,
        cardRect: RectF,
        paper: PaperStyle,
        seed: Long,
    ) {
        val base = paper.deskArgb
        val r = Color.red(base)
        val g = Color.green(base)
        val b = Color.blue(base)
        val lightDesk = Color.rgb((r + 16).coerceAtMost(255), (g + 14).coerceAtMost(255), (b + 10).coerceAtMost(255))
        val darkDesk = Color.rgb((r - 22).coerceAtLeast(0), (g - 20).coerceAtLeast(0), (b - 18).coerceAtLeast(0))

        val deskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), lightDesk, darkDesk, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), deskPaint)

        // Subtle organic wood/linen horizontal grain lines on the outer backdrop
        val rng = HandwritingLayoutPlanner.DeterministicRng(seed xor 0x33F1A09BL)
        val grainPaint = Paint().apply {
            color = darkDesk
            strokeWidth = 1.4f
        }
        var y = 0f
        while (y < h) {
            grainPaint.alpha = 14 + (rng.nextUnitFloat() * 18f).toInt()
            canvas.drawLine(0f, y, w.toFloat(), y + rng.nextSignedFloat() * 2f, grainPaint)
            y += 4f + rng.nextUnitFloat() * 5f
        }

        // Optical soft ambient shadow + crisp directional contact shadow (software ARGB_8888 BlurMaskFilter)
        val ambientRadius = max(14f, w * 0.016f)
        val ambientPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(68, 24, 17, 10)
            maskFilter = BlurMaskFilter(ambientRadius, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawRect(
            cardRect.left + ambientRadius * 0.25f,
            cardRect.top + ambientRadius * 0.35f,
            cardRect.right + ambientRadius * 0.45f,
            cardRect.bottom + ambientRadius * 0.55f,
            ambientPaint,
        )

        val contactRadius = max(4f, w * 0.0045f)
        val contactPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(85, 18, 12, 7)
            maskFilter = BlurMaskFilter(contactRadius, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawRect(
            cardRect.left + contactRadius * 0.4f,
            cardRect.top + contactRadius * 0.6f,
            cardRect.right + contactRadius * 0.8f,
            cardRect.bottom + contactRadius * 0.9f,
            contactPaint,
        )
    }

    /**
     * Generates a genuine tactile cotton-rag paper bitmap directly in pixel memory (fast 1/2-res
     * texture scaled smoothly across the card) plus crisp fine cotton fibers.
     */
    private fun drawTexturedPaperPixels(
        canvas: Canvas,
        cardRect: RectF,
        paper: PaperStyle,
        seed: Long,
    ) {
        val tw = (cardRect.width() / 2f).roundToInt().coerceIn(240, 1024)
        val th = (cardRect.height() / 2f).roundToInt().coerceIn(240, 2048)
        val pixels = IntArray(tw * th)

        val r0 = Color.red(paper.bgArgb)
        val g0 = Color.green(paper.bgArgb)
        val b0 = Color.blue(paper.bgArgb)
        val r1 = Color.red(paper.edgeShadeArgb)
        val g1 = Color.green(paper.edgeShadeArgb)
        val b1 = Color.blue(paper.edgeShadeArgb)
        val grainAmp = (7.5f * paper.fiberStrength).coerceAtMost(12f)
        val laidAmp = (2.2f * paper.fiberStrength).coerceAtMost(4f)
        var hashState = seed xor 0x6A09E667F3BCC909L

        for (y in 0 until th) {
            val ny = y.toFloat() / th
            // Subtle laid-paper horizontal rib cadence
            val laid = sin(y * 0.52f) * laidAmp
            val rowOff = y * tw
            for (x in 0 until tw) {
                val nx = x.toFloat() / tw
                // Smooth warm daylight gradient from top-left toward bottom-right
                val t = ((nx * 0.52f + ny * 0.62f) * 0.85f).coerceIn(0f, 1f)
                // Fast deterministic integer hash for fine paper tooth
                hashState = hashState * 6364136223846793005L + 1442695040888963407L
                val tooth = (((hashState ushr 33).toInt() and 0xFF) / 127.5f - 1.0f) * grainAmp
                // Gentle low-frequency cotton clouding
                val cloud = (sin(nx * 13.7f + ny * 9.3f) * sin(nx * 7.1f - ny * 11.4f)) * (3.2f * paper.fiberStrength)
                val delta = tooth + laid + cloud

                val cr = (r0 + (r1 - r0) * t + delta).roundToInt().coerceIn(0, 255)
                val cg = (g0 + (g1 - g0) * t + delta * 0.96f).roundToInt().coerceIn(0, 255)
                val cb = (b0 + (b1 - b0) * t + delta * 0.88f).roundToInt().coerceIn(0, 255)
                pixels[rowOff + x] = (0xFF shl 24) or (cr shl 16) or (cg shl 8) or cb
            }
        }

        val tex = Bitmap.createBitmap(pixels, tw, th, Bitmap.Config.ARGB_8888)
        try {
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(tex, null, cardRect, paint)
        } finally {
            tex.recycle()
        }

        // Delicate organic cotton fibers embedded across the sheet
        if (paper.fiberStrength > 0.25f) {
            val rng = HandwritingLayoutPlanner.DeterministicRng(seed xor 0x51A7F3C91024L)
            val fiberCount = (260 * paper.fiberStrength).toInt().coerceAtMost(480)
            val fiberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                strokeWidth = 0.9f
                style = Paint.Style.STROKE
            }
            for (i in 0 until fiberCount) {
                val fx = cardRect.left + rng.nextUnitFloat() * cardRect.width()
                val fy = cardRect.top + rng.nextUnitFloat() * cardRect.height()
                val len = 6f + rng.nextUnitFloat() * 19f
                val dy = rng.nextSignedFloat() * 4.5f
                fiberPaint.color = if ((i and 3) == 0) 0xFFFFFFFF.toInt() else 0xFF8C7658.toInt()
                fiberPaint.alpha = (8 + (rng.nextUnitFloat() * 14f * paper.fiberStrength).toInt()).coerceIn(5, 26)
                canvas.drawLine(fx, fy, fx + len, fy + dy, fiberPaint)
            }
        }
    }

    private fun drawCardCutEdges(canvas: Canvas, cardRect: RectF, paper: PaperStyle) {
        val stroke = max(1.6f, cardRect.width() / 680f)
        if (paper.showDeskFrame) {
            val hiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(145, 255, 253, 248)
                strokeWidth = stroke * 1.4f
            }
            canvas.drawLine(cardRect.left, cardRect.top + stroke * 0.7f, cardRect.right, cardRect.top + stroke * 0.7f, hiPaint)
            canvas.drawLine(cardRect.left + stroke * 0.7f, cardRect.top, cardRect.left + stroke * 0.7f, cardRect.bottom, hiPaint)

            val loPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(120, 128, 112, 92)
                strokeWidth = stroke * 1.2f
            }
            canvas.drawLine(cardRect.left, cardRect.bottom - stroke * 0.6f, cardRect.right, cardRect.bottom - stroke * 0.6f, loPaint)
            canvas.drawLine(cardRect.right - stroke * 0.6f, cardRect.top, cardRect.right - stroke * 0.6f, cardRect.bottom, loPaint)
        } else {
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = paper.borderArgb
                style = Paint.Style.STROKE
                strokeWidth = stroke
            }
            canvas.drawRect(
                cardRect.left + stroke * 0.5f,
                cardRect.top + stroke * 0.5f,
                cardRect.right - stroke * 0.5f,
                cardRect.bottom - stroke * 0.5f,
                borderPaint,
            )
        }
    }

    private fun drawRuledNotebook(
        canvas: Canvas,
        cardRect: RectF,
        plan: HandwritingLayoutPlanner.LayoutPlan,
        paper: PaperStyle,
    ) {
        val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.ruleArgb
            strokeWidth = max(1.6f, cardRect.width() / 640f)
            alpha = 215
        }
        val ruleOffset = plan.fontSizePx * 0.13f
        // Draw lines cleanly aligned to baselines, extending softly top and bottom across the sheet
        var y = plan.firstBaselineY + ruleOffset
        while (y < cardRect.bottom - cardRect.height() * 0.03f) {
            canvas.drawLine(cardRect.left + cardRect.width() * 0.015f, y, cardRect.right - cardRect.width() * 0.015f, y, rulePaint)
            y += plan.lineHeightPx
        }
        var yUp = plan.firstBaselineY + ruleOffset - plan.lineHeightPx
        while (yUp > cardRect.top + cardRect.height() * 0.045f) {
            canvas.drawLine(cardRect.left + cardRect.width() * 0.015f, yUp, cardRect.right - cardRect.width() * 0.015f, yUp, rulePaint)
            yUp -= plan.lineHeightPx
        }

        // Rose-red vertical margin line
        val marginX = plan.marginLeftPx - max(22f, cardRect.width() * 0.026f)
        val marginPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.accentRuleArgb
            strokeWidth = max(2.1f, cardRect.width() / 520f)
            alpha = 205
        }
        canvas.drawLine(marginX, cardRect.top, marginX, cardRect.bottom, marginPaint)
    }

    private fun drawIndexCard(
        canvas: Canvas,
        cardRect: RectF,
        plan: HandwritingLayoutPlanner.LayoutPlan,
        paper: PaperStyle,
    ) {
        val ruleOffset = plan.fontSizePx * 0.13f
        val headerRuleY = max(cardRect.top + cardRect.height() * 0.075f, plan.firstBaselineY + ruleOffset - plan.lineHeightPx * 0.92f)
        val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.accentRuleArgb
            strokeWidth = max(2.6f, cardRect.width() / 440f)
            alpha = 225
        }
        canvas.drawLine(cardRect.left, headerRuleY, cardRect.right, headerRuleY, redPaint)

        val bluePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.ruleArgb
            strokeWidth = max(1.6f, cardRect.width() / 640f)
            alpha = 215
        }
        var y = plan.firstBaselineY + ruleOffset
        while (y < cardRect.bottom - cardRect.height() * 0.03f) {
            canvas.drawLine(cardRect.left, y, cardRect.right, y, bluePaint)
            y += plan.lineHeightPx
        }
    }

    private fun drawDotGrid(
        canvas: Canvas,
        cardRect: RectF,
        plan: HandwritingLayoutPlanner.LayoutPlan,
        paper: PaperStyle,
    ) {
        val step = max(32f, min(58f, plan.lineHeightPx * 0.5f))
        val dotRadius = max(1.5f, cardRect.width() / 680f)
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.ruleArgb
            style = Paint.Style.FILL
            alpha = 185
        }
        val padX = cardRect.width() * 0.045f
        val padY = cardRect.height() * 0.045f
        var y = cardRect.top + padY
        while (y <= cardRect.bottom - padY) {
            var x = cardRect.left + padX
            while (x <= cardRect.right - padX) {
                canvas.drawCircle(x, y, dotRadius, dotPaint)
                x += step
            }
            y += step
        }
    }

    private fun drawLiteraryBorder(
        canvas: Canvas,
        cardRect: RectF,
        paper: PaperStyle,
    ) {
        val outerInset = max(22f, min(cardRect.width(), cardRect.height()) * 0.030f)
        val innerInset = outerInset + max(7f, min(cardRect.width(), cardRect.height()) * 0.009f)
        val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.borderArgb
            style = Paint.Style.STROKE
            strokeWidth = max(2.2f, cardRect.width() / 480f)
            alpha = 210
        }
        val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paper.ruleArgb
            style = Paint.Style.STROKE
            strokeWidth = max(1.1f, cardRect.width() / 900f)
            alpha = 185
        }
        canvas.drawRect(
            cardRect.left + outerInset,
            cardRect.top + outerInset,
            cardRect.right - outerInset,
            cardRect.bottom - outerInset,
            outerPaint,
        )
        canvas.drawRect(
            cardRect.left + innerInset,
            cardRect.top + innerInset,
            cardRect.right - innerInset,
            cardRect.bottom - innerInset,
            innerPaint,
        )
    }

    private fun drawRealisticInkWords(
        canvas: Canvas,
        plan: HandwritingLayoutPlanner.LayoutPlan,
        style: LocalHandwritingStyle,
        lightTypeface: Typeface,
        mainTypeface: Typeface,
        heavyTypeface: Typeface,
    ) {
        val ink = style.ink
        val r = Color.red(ink.primaryArgb)
        val g = Color.green(ink.primaryArgb)
        val b = Color.blue(ink.primaryArgb)

        val baseStrokeWidth = max(0.8f, plan.fontSizePx * style.font.strokeBoost)

        // Vertical fountain-pen ink shading shader (lighter translucent dye at top -> deep pooled ink at base)
        val inkShader = LinearGradient(
            0f,
            -plan.fontSizePx * 0.85f,
            0f,
            plan.fontSizePx * 0.25f,
            intArrayOf(ink.highlightArgb, ink.primaryArgb, ink.poolArgb),
            floatArrayOf(0f, 0.56f, 1f),
            Shader.TileMode.CLAMP,
        )

        val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = plan.fontSizePx
            isLinearText = true
            this.style = Paint.Style.FILL_AND_STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            shader = inkShader
        }

        // Paper-fiber ink-absorption micro-halo underneath strokes
        val absorbPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = plan.fontSizePx
            isLinearText = true
            this.style = Paint.Style.FILL_AND_STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.argb(26, r, g, b)
        }

        val absorbOffset = max(0.75f, plan.fontSizePx * 0.016f)
        for (word in plan.words) {
            val tf = when (word.weightBucket) {
                -1 -> lightTypeface
                1 -> heavyTypeface
                else -> mainTypeface
            }
            val pressureBoost = when (word.weightBucket) {
                -1 -> 0.88f
                1 -> 1.15f
                else -> 1.0f
            }
            val sz = plan.fontSizePx * word.scaleJitter
            val sw = baseStrokeWidth * pressureBoost

            absorbPaint.typeface = tf
            absorbPaint.textSize = sz
            absorbPaint.strokeWidth = sw * 1.65f

            inkPaint.typeface = tf
            inkPaint.textSize = sz
            inkPaint.strokeWidth = sw
            inkPaint.alpha = word.inkAlpha

            val y = word.baselineY + word.dy
            canvas.save()
            canvas.translate(word.x, y)
            if (word.angleDeg != 0f) {
                canvas.rotate(word.angleDeg)
            }
            canvas.drawText(word.text, absorbOffset * 0.6f, absorbOffset, absorbPaint)
            canvas.drawText(word.text, 0f, 0f, inkPaint)
            canvas.restore()
        }
    }
}
