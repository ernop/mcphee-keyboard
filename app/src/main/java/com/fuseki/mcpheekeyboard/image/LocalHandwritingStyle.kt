package com.fuseki.mcpheekeyboard.image

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Bundled open-source (SIL OFL 1.1 / Apache 2.0) realistic handwriting & calligraphic typefaces
 * for local offline PNG generation. Every font is verified for full ASCII + curly quotes +
 * en/em dash + ellipsis coverage, with strong default ink weight.
 */
@Serializable
enum class HandwritingFont(
    val id: String,
    val label: String,
    val assetPath: String,
    val sizeScale: Float,
    val lineHeightFactor: Float,
    val defaultJitter: Float,
    val variableWeight: Int? = null,
    val strokeBoost: Float = 0.014f,
) {
    NATURAL_PEN(
        id = "natural_pen",
        label = "Natural Pen",
        assetPath = "fonts/Caveat-Variable.ttf",
        sizeScale = 1.18f,
        lineHeightFactor = 1.32f,
        defaultJitter = 1.0f,
        variableWeight = 680,
        strokeBoost = 0.015f,
    ),
    FOUNTAIN_CURSIVE(
        id = "fountain_cursive",
        label = "Fountain Script",
        assetPath = "fonts/DancingScript-Bold.otf",
        sizeScale = 1.12f,
        lineHeightFactor = 1.38f,
        defaultJitter = 0.90f,
        variableWeight = null,
        strokeBoost = 0.014f,
    ),
    VINTAGE_CURSIVE(
        id = "vintage_cursive",
        label = "Vintage Cursive",
        assetPath = "fonts/Satisfy-Regular.ttf",
        sizeScale = 1.14f,
        lineHeightFactor = 1.40f,
        defaultJitter = 0.95f,
        variableWeight = null,
        strokeBoost = 0.022f,
    ),
    GEL_NOTEBOOK(
        id = "gel_notebook",
        label = "Notebook Pen",
        assetPath = "fonts/EduTASBeginner.ttf",
        sizeScale = 1.08f,
        lineHeightFactor = 1.36f,
        defaultJitter = 0.95f,
        variableWeight = 640,
        strokeBoost = 0.016f,
    ),
    BOLD_MARKER(
        id = "bold_marker",
        label = "Bold Marker",
        assetPath = "fonts/Kalam-Bold.ttf",
        sizeScale = 1.02f,
        lineHeightFactor = 1.36f,
        defaultJitter = 1.05f,
        variableWeight = null,
        strokeBoost = 0.012f,
    ),
    BRUSH_PEN(
        id = "brush_pen",
        label = "Brush Pen",
        assetPath = "fonts/KaushanScript-Regular.otf",
        sizeScale = 1.04f,
        lineHeightFactor = 1.42f,
        defaultJitter = 0.95f,
        variableWeight = null,
        strokeBoost = 0.014f,
    ),
    INDEX_PRINT(
        id = "index_print",
        label = "Hand Print",
        assetPath = "fonts/PatrickHand-Regular.ttf",
        sizeScale = 1.06f,
        lineHeightFactor = 1.36f,
        defaultJitter = 0.85f,
        variableWeight = null,
        strokeBoost = 0.022f,
    ),
    NEAT_SLANT(
        id = "neat_slant",
        label = "Neat Slant",
        assetPath = "fonts/EduTASBeginner.ttf",
        sizeScale = 1.06f,
        lineHeightFactor = 1.36f,
        defaultJitter = 0.85f,
        variableWeight = 620,
        strokeBoost = 0.016f,
    ),
    BOOK_ITALIC(
        id = "book_italic",
        label = "Book Italic",
        assetPath = "fonts/EBGaramond12-Italic.otf",
        sizeScale = 1.06f,
        lineHeightFactor = 1.38f,
        defaultJitter = 0.35f,
        variableWeight = null,
        strokeBoost = 0.018f,
    ),
    ;

    companion object {
        /** Curated picker list without duplicate legacy alias `NEAT_SLANT`. */
        val PICKER_ENTRIES: List<HandwritingFont> = listOf(
            NATURAL_PEN,
            FOUNTAIN_CURSIVE,
            VINTAGE_CURSIVE,
            GEL_NOTEBOOK,
            BOLD_MARKER,
            BRUSH_PEN,
            INDEX_PRINT,
            BOOK_ITALIC,
        )

        fun fromId(id: String?): HandwritingFont =
            entries.firstOrNull { it.id == id } ?: NATURAL_PEN
    }
}

enum class PaperSurfaceKind {
    COTTON,
    RULED_NOTEBOOK,
    INDEX_CARD,
    DOT_GRID,
    LITERARY_BORDER,
    CLEAN_WHITE,
}

@Serializable
enum class PaperStyle(
    val id: String,
    val label: String,
    val surfaceKind: PaperSurfaceKind,
    val bgArgb: Int,
    val edgeShadeArgb: Int,
    val deskArgb: Int,
    val ruleArgb: Int,
    val accentRuleArgb: Int,
    val borderArgb: Int,
    val fiberStrength: Float,
    val showDeskFrame: Boolean,
) {
    CREAM_COTTON(
        id = "cream_cotton",
        label = "Sunlit Cotton",
        surfaceKind = PaperSurfaceKind.COTTON,
        bgArgb = 0xFFFAF3E4.toInt(),
        edgeShadeArgb = 0xFFEADDC4.toInt(),
        deskArgb = 0xFFD8CCBA.toInt(),
        ruleArgb = 0x00000000,
        accentRuleArgb = 0x00000000,
        borderArgb = 0xFFD0C1A7.toInt(),
        fiberStrength = 1.15f,
        showDeskFrame = true,
    ),
    RULED_NOTEBOOK(
        id = "ruled_notebook",
        label = "Ruled Notebook",
        surfaceKind = PaperSurfaceKind.RULED_NOTEBOOK,
        bgArgb = 0xFFFCF9F1.toInt(),
        edgeShadeArgb = 0xFFEEE6D5.toInt(),
        deskArgb = 0xFFD9D0C3.toInt(),
        ruleArgb = 0xFFC5D8EC.toInt(),
        accentRuleArgb = 0xFFE0A8AD.toInt(),
        borderArgb = 0xFFD2CBBF.toInt(),
        fiberStrength = 0.70f,
        showDeskFrame = true,
    ),
    INDEX_CARD(
        id = "index_card",
        label = "Index Card",
        surfaceKind = PaperSurfaceKind.INDEX_CARD,
        bgArgb = 0xFFFFFCF3.toInt(),
        edgeShadeArgb = 0xFFF0E6D3.toInt(),
        deskArgb = 0xFFD3C9BC.toInt(),
        ruleArgb = 0xFFC8DBEC.toInt(),
        accentRuleArgb = 0xFFDF9292.toInt(),
        borderArgb = 0xFFD1C8B6.toInt(),
        fiberStrength = 0.85f,
        showDeskFrame = true,
    ),
    DOT_GRID(
        id = "dot_grid",
        label = "Dot Grid",
        surfaceKind = PaperSurfaceKind.DOT_GRID,
        bgArgb = 0xFFF9F5EA.toInt(),
        edgeShadeArgb = 0xFFEAE1CE.toInt(),
        deskArgb = 0xFFD7CFC2.toInt(),
        ruleArgb = 0xFFB8B0A0.toInt(),
        accentRuleArgb = 0x00000000,
        borderArgb = 0xFFD0C8B8.toInt(),
        fiberStrength = 0.85f,
        showDeskFrame = true,
    ),
    LITERARY_CREAM(
        id = "literary_cream",
        label = "Warm Parchment",
        surfaceKind = PaperSurfaceKind.LITERARY_BORDER,
        bgArgb = 0xFFF4EBD7.toInt(),
        edgeShadeArgb = 0xFFE1D2B4.toInt(),
        deskArgb = 0xFF3A2F26.toInt(),
        ruleArgb = 0xFFBFA985.toInt(),
        accentRuleArgb = 0xFFD3C1A0.toInt(),
        borderArgb = 0xFFBBA582.toInt(),
        fiberStrength = 1.30f,
        showDeskFrame = true,
    ),
    CLEAN_WHITE(
        id = "clean_white",
        label = "Clean White",
        surfaceKind = PaperSurfaceKind.CLEAN_WHITE,
        bgArgb = 0xFFFFFFFF.toInt(),
        edgeShadeArgb = 0xFFF8F8F6.toInt(),
        deskArgb = 0xFFFFFFFF.toInt(),
        ruleArgb = 0x00000000,
        accentRuleArgb = 0x00000000,
        borderArgb = 0xFFE4E4E0.toInt(),
        fiberStrength = 0.15f,
        showDeskFrame = false,
    ),
    ;

    companion object {
        fun fromId(id: String?): PaperStyle =
            entries.firstOrNull { it.id == id } ?: CREAM_COTTON
    }
}

@Serializable
enum class InkColor(
    val id: String,
    val label: String,
    val primaryArgb: Int,
    val highlightArgb: Int,
    val poolArgb: Int,
) {
    IRON_GALL(
        id = "iron_gall",
        label = "Iron-Gall",
        primaryArgb = 0xFF14213B.toInt(),
        highlightArgb = 0xFF233B66.toInt(),
        poolArgb = 0xFF0A1224.toInt(),
    ),
    CHARCOAL_SUMI(
        id = "charcoal_sumi",
        label = "Sumi Black",
        primaryArgb = 0xFF1A1817.toInt(),
        highlightArgb = 0xFF332F2D.toInt(),
        poolArgb = 0xFF0C0B0A.toInt(),
    ),
    OXFORD_BLUE(
        id = "oxford_blue",
        label = "Oxford Blue",
        primaryArgb = 0xFF143875.toInt(),
        highlightArgb = 0xFF2355A8.toInt(),
        poolArgb = 0xFF0B2148.toInt(),
    ),
    SEPIA_WALNUT(
        id = "sepia_walnut",
        label = "Walnut Sepia",
        primaryArgb = 0xFF3B2314.toInt(),
        highlightArgb = 0xFF5C3A23.toInt(),
        poolArgb = 0xFF231309.toInt(),
    ),
    FOREST_PINE(
        id = "forest_pine",
        label = "Forest Ink",
        primaryArgb = 0xFF153826.toInt(),
        highlightArgb = 0xFF25593E.toInt(),
        poolArgb = 0xFF0B2015.toInt(),
    ),
    ;

    companion object {
        fun fromId(id: String?): InkColor =
            entries.firstOrNull { it.id == id } ?: IRON_GALL
    }
}

@Serializable
enum class CardSizePreset(
    val id: String,
    val label: String,
    val shortLabel: String,
    val fixedWidthPx: Int?,
    val fixedHeightPx: Int?,
    val aiAspectRatio: String,
) {
    LANDSCAPE_4_3("landscape", "Note 4:3", "4:3", 1440, 1080, "4:3"),
    SQUARE_1080("square", "Square 1:1", "1:1", 1080, 1080, "1:1"),
    PORTRAIT_3_4("portrait", "Card 3:4", "3:4", 1080, 1440, "3:4"),
    POSTCARD_4X6("postcard", "4x6 Print", "4x6", 1800, 1200, "3:2"),
    TALL_9_16("tall", "Tall 9:16", "9:16", 1080, 1920, "9:16"),
    AUTO("auto", "Auto Fit", "Auto", null, null, "auto"),
    ;

    companion object {
        val DEFAULT: CardSizePreset = LANDSCAPE_4_3

        fun fromId(id: String?): CardSizePreset =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

@Serializable
data class LocalHandwritingStyle(
    val font: HandwritingFont = HandwritingFont.NATURAL_PEN,
    val paper: PaperStyle = PaperStyle.CREAM_COTTON,
    val ink: InkColor = InkColor.IRON_GALL,
    val cardSize: CardSizePreset = CardSizePreset.DEFAULT,
)

data class LocalHandwritingPreset(
    val id: String,
    val label: String,
    val font: HandwritingFont,
    val paper: PaperStyle,
    val ink: InkColor,
) {
    /** Applies this preset's pen/paper/ink while preserving the user's chosen default card size. */
    fun applyTo(currentCardSize: CardSizePreset): LocalHandwritingStyle =
        LocalHandwritingStyle(
            font = font,
            paper = paper,
            ink = ink,
            cardSize = currentCardSize,
        )

    fun matchesLook(style: LocalHandwritingStyle): Boolean =
        style.font == font && style.paper == paper && style.ink == ink
}

object LocalHandwritingPresets {
    val ALL: List<LocalHandwritingPreset> = listOf(
        LocalHandwritingPreset(
            id = "fountain_letter",
            label = "Fountain Letter",
            font = HandwritingFont.NATURAL_PEN,
            paper = PaperStyle.CREAM_COTTON,
            ink = InkColor.IRON_GALL,
        ),
        LocalHandwritingPreset(
            id = "vintage_cursive",
            label = "Vintage Cursive",
            font = HandwritingFont.VINTAGE_CURSIVE,
            paper = PaperStyle.LITERARY_CREAM,
            ink = InkColor.SEPIA_WALNUT,
        ),
        LocalHandwritingPreset(
            id = "notebook_pen",
            label = "Notebook Pen",
            font = HandwritingFont.GEL_NOTEBOOK,
            paper = PaperStyle.RULED_NOTEBOOK,
            ink = InkColor.OXFORD_BLUE,
        ),
        LocalHandwritingPreset(
            id = "bold_script",
            label = "Bold Script",
            font = HandwritingFont.FOUNTAIN_CURSIVE,
            paper = PaperStyle.CREAM_COTTON,
            ink = InkColor.FOREST_PINE,
        ),
        LocalHandwritingPreset(
            id = "marker_card",
            label = "Marker Card",
            font = HandwritingFont.BOLD_MARKER,
            paper = PaperStyle.INDEX_CARD,
            ink = InkColor.CHARCOAL_SUMI,
        ),
        LocalHandwritingPreset(
            id = "brush_washi",
            label = "Brush Washi",
            font = HandwritingFont.BRUSH_PEN,
            paper = PaperStyle.DOT_GRID,
            ink = InkColor.CHARCOAL_SUMI,
        ),
    )

    fun byId(id: String?): LocalHandwritingPreset =
        ALL.firstOrNull { it.id == id } ?: ALL.first()
}

/**
 * Pure-Kotlin fill-the-card layout engine and deterministic handwriting micro-physics planner.
 *
 * Uses exact binary search over the real font measurer so short, medium, and long notes all
 * scale up cleanly to fill the chosen output card without dropping or splitting normal words.
 */
object HandwritingLayoutPlanner {

    data class PositionedWord(
        val text: String,
        val x: Float,
        val baselineY: Float,
        val dy: Float,
        val angleDeg: Float,
        val scaleJitter: Float,
        val inkAlpha: Int,
        val weightBucket: Int, // -1 lighter pressure, 0 normal strong, +1 heavy nib pressure
    )

    data class LayoutPlan(
        val widthPx: Int,
        val heightPx: Int,
        val cardInsetPx: Float,
        val fontSizePx: Float,
        val lineHeightPx: Float,
        val marginLeftPx: Float,
        val marginRightPx: Float,
        val marginTopPx: Float,
        val marginBottomPx: Float,
        val firstBaselineY: Float,
        val lines: List<String>,
        val words: List<PositionedWord>,
        val seed: Long,
    )

    private data class WrapOutcome(
        val lines: List<String>,
        val hadForcedWordSplit: Boolean,
    )

    /**
     * Normalizes line endings (`\r\n`/`\r` -> `\n`) and expands tabs to 4 spaces while preserving
     * every visible word, character, and intentional blank line verbatim.
     */
    fun normalizePreservingText(raw: String): String =
        raw.replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace("\t", "    ")
            .trimEnd('\n')

    /** Computes deterministic 64-bit FNV-1a seed from text + style so previews never flicker. */
    fun stableSeed(text: String, style: LocalHandwritingStyle): Long {
        var h = -3750763034362895579L
        fun mix(s: String) {
            for (ch in s) {
                h = h xor ch.code.toLong()
                h *= 1099511628211L
            }
            h = h xor 0xFFL
            h *= 1099511628211L
        }
        mix(text)
        mix(style.font.id)
        mix(style.paper.id)
        mix(style.ink.id)
        mix(style.cardSize.id)
        return h
    }

    /** Deterministic SplitMix64 generator producing reproducible floats. */
    class DeterministicRng(private var state: Long) {
        fun nextLong(): Long {
            state += -7046029254386353131L
            var z = state
            z = (z xor (z ushr 30)) * -4658895280553007687L
            z = (z xor (z ushr 27)) * -7723592293110705685L
            return z xor (z ushr 31)
        }

        fun nextUnitFloat(): Float {
            val bits = (nextLong() ushr 40).toInt()
            return bits / 16777216.0f
        }

        fun nextSignedFloat(): Float = nextUnitFloat() * 2.0f - 1.0f
    }

    /**
     * Wraps [normalizedText] into visual lines that never exceed [maxWidthPx] according to [measureText].
     */
    fun wrapText(
        normalizedText: String,
        maxWidthPx: Float,
        measureText: (String) -> Float,
    ): List<String> = wrapTextDetailed(normalizedText, maxWidthPx, measureText).lines

    private fun wrapTextDetailed(
        normalizedText: String,
        maxWidthPx: Float,
        measureText: (String) -> Float,
    ): WrapOutcome {
        if (normalizedText.isEmpty()) return WrapOutcome(emptyList(), false)
        val safeMax = max(maxWidthPx, 40f)
        val result = ArrayList<String>()
        var forcedSplit = false
        val paragraphs = normalizedText.split('\n')

        for (para in paragraphs) {
            if (para.isEmpty() || para.isBlank()) {
                result.add("")
                continue
            }
            val tokens = tokenizePreservingWords(para)
            var current = StringBuilder()
            for (token in tokens) {
                if (current.isEmpty()) {
                    val trimmedLead = if (token.isBlank()) "" else token
                    if (trimmedLead.isEmpty()) continue
                    if (measureText(trimmedLead) <= safeMax) {
                        current.append(trimmedLead)
                    } else {
                        forcedSplit = true
                        appendSplitLongToken(trimmedLead, safeMax, measureText, result, current)
                    }
                } else {
                    val candidate = current.toString() + token
                    if (measureText(candidate) <= safeMax) {
                        current.append(token)
                    } else if (token.isBlank()) {
                        result.add(current.toString().trimEnd())
                        current = StringBuilder()
                    } else {
                        result.add(current.toString().trimEnd())
                        current = StringBuilder()
                        val fresh = token.trimStart()
                        if (fresh.isNotEmpty()) {
                            if (measureText(fresh) <= safeMax) {
                                current.append(fresh)
                            } else {
                                forcedSplit = true
                                appendSplitLongToken(fresh, safeMax, measureText, result, current)
                            }
                        }
                    }
                }
            }
            if (current.isNotEmpty()) {
                result.add(current.toString().trimEnd())
            }
        }
        return WrapOutcome(result, forcedSplit)
    }

    private fun tokenizePreservingWords(line: String): List<String> {
        val tokens = ArrayList<String>()
        var i = 0
        while (i < line.length) {
            val start = i
            val isSpace = line[i] == ' '
            while (i < line.length && (line[i] == ' ') == isSpace) {
                i++
            }
            tokens.add(line.substring(start, i))
        }
        return tokens
    }

    private fun appendSplitLongToken(
        token: String,
        maxWidthPx: Float,
        measureText: (String) -> Float,
        outLines: MutableList<String>,
        current: StringBuilder,
    ) {
        var piece = StringBuilder()
        var i = 0
        while (i < token.length) {
            val cp = token.codePointAt(i)
            val charStr = String(Character.toChars(cp))
            val next = piece.toString() + charStr
            if (piece.isNotEmpty() && measureText(next) > maxWidthPx) {
                outLines.add(piece.toString())
                piece = StringBuilder(charStr)
            } else {
                piece.append(charStr)
            }
            i += Character.charCount(cp)
        }
        current.append(piece)
    }

    /**
     * Plans canvas dimensions, card-filling strong font size, wrapped lines, and organic word physics.
     */
    fun planLayout(
        rawText: String,
        style: LocalHandwritingStyle,
        measureAtSize: (text: String, fontSizePx: Float) -> Float,
    ): LayoutPlan {
        val normalized = normalizePreservingText(rawText)
        val charCount = normalized.length
        val isAuto = style.cardSize == CardSizePreset.AUTO

        val widthPx = style.cardSize.fixedWidthPx ?: 1320
        val cardInsetPx = if (style.paper.showDeskFrame) {
            max(20f, widthPx * 0.026f)
        } else {
            0f
        }

        val leftExtra = if (style.paper.surfaceKind == PaperSurfaceKind.RULED_NOTEBOOK) {
            widthPx * 0.045f
        } else {
            0f
        }
        val sidePad = if (style.paper.surfaceKind == PaperSurfaceKind.LITERARY_BORDER) {
            widthPx * 0.088f
        } else {
            widthPx * 0.068f
        }
        val marginLeft = cardInsetPx + sidePad + leftExtra
        val marginRight = cardInsetPx + sidePad
        val contentWidth = max(widthPx - marginLeft - marginRight, 240f)

        val topPadFactor = when (style.paper.surfaceKind) {
            PaperSurfaceKind.INDEX_CARD -> 0.115f
            PaperSurfaceKind.LITERARY_BORDER -> 0.095f
            else -> 0.072f
        }
        val bottomPadFactor = if (style.paper.surfaceKind == PaperSurfaceKind.LITERARY_BORDER) {
            0.095f
        } else {
            0.072f
        }

        val targetFixedH = style.cardSize.fixedHeightPx
        val fontSizePx: Float
        val lineHeightPx: Float
        val wrapped: List<String>
        val heightPx: Int
        val marginTop: Float
        val marginBottom: Float

        if (isAuto || targetFixedH == null) {
            // Auto Fit: strong, confident lettering wrapped snugly to content height (zero wasted tail).
            val targetFont = when {
                charCount <= 35 -> 112f
                charCount <= 90 -> 92f
                charCount <= 220 -> 74f
                charCount <= 500 -> 60f
                else -> 50f
            } * style.font.sizeScale
            // Shrink only if a normal word would otherwise force-break on the chosen width.
            var trial = targetFont
            val minAuto = 34f * style.font.sizeScale
            var outcome = wrapTextDetailed(normalized, contentWidth) { s -> measureAtSize(s, trial) }
            while (outcome.hadForcedWordSplit && trial > minAuto) {
                trial *= 0.90f
                outcome = wrapTextDetailed(normalized, contentWidth) { s -> measureAtSize(s, trial) }
            }
            fontSizePx = trial
            lineHeightPx = fontSizePx * style.font.lineHeightFactor
            wrapped = outcome.lines.ifEmpty { listOf("") }
            marginTop = cardInsetPx + max(widthPx * topPadFactor, fontSizePx * 0.72f)
            marginBottom = cardInsetPx + max(widthPx * bottomPadFactor, fontSizePx * 0.68f)
            val textBlockH = wrapped.size * lineHeightPx
            val naturalH = ceil(marginTop + textBlockH + marginBottom).toInt()
            val minSnugH = (widthPx * 0.38f).roundToInt()
            heightPx = max(minSnugH, min(naturalH, 4096))
        } else {
            // Fixed card size: binary-search the LARGEST clean font size that fills the entire card
            // comfortably without clipping or mid-word breaking!
            val innerMarginTop = cardInsetPx + targetFixedH * topPadFactor
            val innerMarginBottom = cardInsetPx + targetFixedH * bottomPadFactor
            val availH = max(targetFixedH - innerMarginTop - innerMarginBottom, 160f)

            // Check whether text contains an intrinsically giant token (like a 50-char URL) so we
            // don't collapse the whole card down to 22px just for one URL.
            val minFloorPx = 22f * style.font.sizeScale
            val hasUnbreakableAtFloor = wrapTextDetailed(normalized, contentWidth) { s ->
                measureAtSize(s, minFloorPx)
            }.hadForcedWordSplit

            val maxCeilPx = min(contentWidth * 0.42f, availH * 0.56f) * style.font.sizeScale
            var lo = minFloorPx
            var hi = max(maxCeilPx, lo + 8f)
            var bestSize = lo
            var bestLines = wrapTextDetailed(normalized, contentWidth) { s -> measureAtSize(s, lo) }.lines

            repeat(18) {
                val mid = (lo + hi) * 0.5f
                val lh = mid * style.font.lineHeightFactor
                val out = wrapTextDetailed(normalized, contentWidth) { s -> measureAtSize(s, mid) }
                val lines = out.lines.ifEmpty { listOf("") }
                val blockH = lines.size * lh
                val splitOk = !out.hadForcedWordSplit || hasUnbreakableAtFloor
                val fitsHeight = blockH <= availH * 0.96f
                // Also verify no line slightly overshoots contentWidth due to rounding
                val fitsWidth = lines.all { it.isEmpty() || measureAtSize(it, mid) <= contentWidth + 1f }
                if (splitOk && fitsHeight && fitsWidth) {
                    bestSize = mid
                    bestLines = lines
                    lo = mid
                } else {
                    hi = mid
                }
            }

            fontSizePx = bestSize
            lineHeightPx = fontSizePx * style.font.lineHeightFactor
            wrapped = bestLines.ifEmpty { listOf("") }
            val textBlockH = wrapped.size * lineHeightPx
            val neededH = ceil(innerMarginTop + textBlockH + innerMarginBottom).toInt()
            heightPx = min(max(targetFixedH, neededH), 4096)

            // Vertically center the filled text block cleanly inside the card's writing box
            val extraVertical = (heightPx - innerMarginTop - innerMarginBottom - textBlockH).coerceAtLeast(0f)
            marginTop = if (style.paper.surfaceKind == PaperSurfaceKind.INDEX_CARD ||
                style.paper.surfaceKind == PaperSurfaceKind.RULED_NOTEBOOK
            ) {
                innerMarginTop + extraVertical * 0.28f
            } else {
                innerMarginTop + extraVertical * 0.46f
            }
            marginBottom = innerMarginBottom
        }

        val firstBaselineY = marginTop + fontSizePx * 0.84f
        val seed = stableSeed(normalized, style)
        val rng = DeterministicRng(seed)
        val jitter = style.font.defaultJitter
        val maxDy = max(0.8f, fontSizePx * 0.026f) * jitter
        val maxAngle = 0.68f * jitter

        // Center short 1-4 line cards on unruled stationery so they fill the visual frame symmetrically.
        val isShortCenteredCard = wrapped.size <= 4 &&
            style.paper.surfaceKind in setOf(
                PaperSurfaceKind.COTTON,
                PaperSurfaceKind.LITERARY_BORDER,
                PaperSurfaceKind.CLEAN_WHITE,
            ) &&
            !normalized.contains("\n\n") &&
            wrapped.all { it.isNotEmpty() && !it.startsWith(" ") }

        val words = ArrayList<PositionedWord>()
        val spaceAdvance = measureAtSize(" ", fontSizePx)

        for ((lineIdx, line) in wrapped.withIndex()) {
            if (line.isEmpty()) continue
            val baselineY = firstBaselineY + lineIdx * lineHeightPx
            val lineWidth = measureAtSize(line, fontSizePx)
            val startX = if (isShortCenteredCard && lineWidth < contentWidth * 0.92f) {
                marginLeft + (contentWidth - lineWidth) * 0.5f
            } else {
                marginLeft + rng.nextSignedFloat() * (fontSizePx * 0.025f) * jitter
            }
            var cursorX = startX

            // Gentle organic hand wave along each line (subtle natural drift like real writing)
            val linePhase = rng.nextUnitFloat() * (2.0 * PI).toFloat()
            val lineWaveAmp = fontSizePx * 0.018f * jitter

            val lineTokens = tokenizePreservingWords(line)
            for (tok in lineTokens) {
                if (tok.isBlank()) {
                    cursorX += spaceAdvance * tok.length
                    continue
                }
                val w = measureAtSize(tok, fontSizePx)
                val progress = ((cursorX - marginLeft) / contentWidth).coerceIn(0f, 1f)
                val waveDy = sin(progress * PI.toFloat() * 1.4f + linePhase) * lineWaveAmp
                val dy = waveDy + rng.nextSignedFloat() * maxDy
                val angle = rng.nextSignedFloat() * maxAngle
                val scaleJitter = 1.0f + rng.nextSignedFloat() * 0.014f * jitter
                val inkAlpha = (234 + floor(rng.nextUnitFloat() * 22f).toInt()).coerceIn(228, 255)
                val weightRoll = rng.nextUnitFloat()
                val weightBucket = when {
                    weightRoll < 0.22f -> -1
                    weightRoll > 0.78f -> 1
                    else -> 0
                }
                words.add(
                    PositionedWord(
                        text = tok,
                        x = cursorX,
                        baselineY = baselineY,
                        dy = dy,
                        angleDeg = angle,
                        scaleJitter = scaleJitter,
                        inkAlpha = inkAlpha,
                        weightBucket = weightBucket,
                    ),
                )
                cursorX += w
            }
        }

        return LayoutPlan(
            widthPx = widthPx,
            heightPx = heightPx,
            cardInsetPx = cardInsetPx,
            fontSizePx = fontSizePx,
            lineHeightPx = lineHeightPx,
            marginLeftPx = marginLeft,
            marginRightPx = marginRight,
            marginTopPx = marginTop,
            marginBottomPx = marginBottom,
            firstBaselineY = firstBaselineY,
            lines = wrapped,
            words = words,
            seed = seed,
        )
    }
}
