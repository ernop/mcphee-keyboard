package com.fuseki.mcpheekeyboard.image

import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Bundled SIL OFL 1.1 handwriting & calligraphic typefaces for local offline PNG generation.
 * All five fonts verified for full ASCII + curly quotes + en/em dash + ellipsis coverage.
 */
@Serializable
enum class HandwritingFont(
    val id: String,
    val label: String,
    val assetPath: String,
    val sizeScale: Float,
    val lineHeightFactor: Float,
    val defaultJitter: Float,
) {
    FOUNTAIN_CURSIVE(
        id = "fountain_cursive",
        label = "Fountain Cursive",
        assetPath = "fonts/DancingScript-Regular.otf",
        sizeScale = 1.16f,
        lineHeightFactor = 1.44f,
        defaultJitter = 1.0f,
    ),
    NEAT_SLANT(
        id = "neat_slant",
        label = "Neat Slant",
        assetPath = "fonts/ComicNeue-Italic.otf",
        sizeScale = 1.0f,
        lineHeightFactor = 1.46f,
        defaultJitter = 0.85f,
    ),
    INDEX_PRINT(
        id = "index_print",
        label = "Index Print",
        assetPath = "fonts/ComicNeue-Regular.otf",
        sizeScale = 0.98f,
        lineHeightFactor = 1.46f,
        defaultJitter = 0.70f,
    ),
    BRUSH_PEN(
        id = "brush_pen",
        label = "Brush Pen",
        assetPath = "fonts/KaushanScript-Regular.otf",
        sizeScale = 1.04f,
        lineHeightFactor = 1.50f,
        defaultJitter = 0.95f,
    ),
    BOOK_ITALIC(
        id = "book_italic",
        label = "Book Italic",
        assetPath = "fonts/EBGaramond12-Italic.otf",
        sizeScale = 1.06f,
        lineHeightFactor = 1.44f,
        defaultJitter = 0.35f,
    ),
    ;

    companion object {
        fun fromId(id: String?): HandwritingFont =
            entries.firstOrNull { it.id == id } ?: FOUNTAIN_CURSIVE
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
    val ruleArgb: Int,
    val accentRuleArgb: Int,
    val borderArgb: Int,
    val fiberStrength: Float,
) {
    CREAM_COTTON(
        id = "cream_cotton",
        label = "Cream Cotton",
        surfaceKind = PaperSurfaceKind.COTTON,
        bgArgb = 0xFFFAF5EB.toInt(),
        edgeShadeArgb = 0xFFEFE6D5.toInt(),
        ruleArgb = 0x00000000,
        accentRuleArgb = 0x00000000,
        borderArgb = 0xFFDDD2BE.toInt(),
        fiberStrength = 1.0f,
    ),
    RULED_NOTEBOOK(
        id = "ruled_notebook",
        label = "Ruled Notebook",
        surfaceKind = PaperSurfaceKind.RULED_NOTEBOOK,
        bgArgb = 0xFFFCFBF7.toInt(),
        edgeShadeArgb = 0xFFF3F0E6.toInt(),
        ruleArgb = 0xFFD2E1EF.toInt(),
        accentRuleArgb = 0xFFE5B8BC.toInt(),
        borderArgb = 0xFFD9D5C9.toInt(),
        fiberStrength = 0.55f,
    ),
    INDEX_CARD(
        id = "index_card",
        label = "Index Card",
        surfaceKind = PaperSurfaceKind.INDEX_CARD,
        bgArgb = 0xFFFFFDF7.toInt(),
        edgeShadeArgb = 0xFFF5EFE2.toInt(),
        ruleArgb = 0xFFD4E3F0.toInt(),
        accentRuleArgb = 0xFFE39E9E.toInt(),
        borderArgb = 0xFFD8D1C2.toInt(),
        fiberStrength = 0.70f,
    ),
    DOT_GRID(
        id = "dot_grid",
        label = "Dot Grid",
        surfaceKind = PaperSurfaceKind.DOT_GRID,
        bgArgb = 0xFFF9F7F1.toInt(),
        edgeShadeArgb = 0xFFEEE9DC.toInt(),
        ruleArgb = 0xFFC5BFB3.toInt(),
        accentRuleArgb = 0x00000000,
        borderArgb = 0xFFD8D2C5.toInt(),
        fiberStrength = 0.65f,
    ),
    LITERARY_CREAM(
        id = "literary_cream",
        label = "Literary Cream",
        surfaceKind = PaperSurfaceKind.LITERARY_BORDER,
        bgArgb = 0xFFF6EFE1.toInt(),
        edgeShadeArgb = 0xFFE8DEC9.toInt(),
        ruleArgb = 0xFFC8BA9E.toInt(),
        accentRuleArgb = 0xFFD9CEB8.toInt(),
        borderArgb = 0xFFC7B99D.toInt(),
        fiberStrength = 1.15f,
    ),
    CLEAN_WHITE(
        id = "clean_white",
        label = "Clean White",
        surfaceKind = PaperSurfaceKind.CLEAN_WHITE,
        bgArgb = 0xFFFFFFFF.toInt(),
        edgeShadeArgb = 0xFFF7F7F5.toInt(),
        ruleArgb = 0x00000000,
        accentRuleArgb = 0x00000000,
        borderArgb = 0xFFE2E2DE.toInt(),
        fiberStrength = 0.15f,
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
) {
    IRON_GALL("iron_gall", "Iron-Gall", 0xFF1A2438.toInt()),
    CHARCOAL_SUMI("charcoal_sumi", "Charcoal", 0xFF201E1D.toInt()),
    OXFORD_BLUE("oxford_blue", "Oxford Blue", 0xFF183C74.toInt()),
    SEPIA_WALNUT("sepia_walnut", "Sepia", 0xFF3E2719.toInt()),
    FOREST_PINE("forest_pine", "Forest Ink", 0xFF193C2B.toInt()),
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
    val fixedWidthPx: Int?,
    val fixedHeightPx: Int?,
) {
    AUTO("auto", "Auto Fit", null, null),
    SQUARE_1080("square", "Square 1:1", 1080, 1080),
    PORTRAIT_3_4("portrait", "Card 3:4", 1080, 1440),
    POSTCARD_4X6("postcard", "4x6 Print", 1800, 1200),
    LANDSCAPE_4_3("landscape", "Note 4:3", 1440, 1080),
    ;

    companion object {
        fun fromId(id: String?): CardSizePreset =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

@Serializable
data class LocalHandwritingStyle(
    val font: HandwritingFont = HandwritingFont.FOUNTAIN_CURSIVE,
    val paper: PaperStyle = PaperStyle.CREAM_COTTON,
    val ink: InkColor = InkColor.IRON_GALL,
    val cardSize: CardSizePreset = CardSizePreset.AUTO,
)

data class LocalHandwritingPreset(
    val id: String,
    val label: String,
    val style: LocalHandwritingStyle,
)

object LocalHandwritingPresets {
    val ALL: List<LocalHandwritingPreset> = listOf(
        LocalHandwritingPreset(
            id = "fountain_letter",
            label = "Fountain Letter",
            style = LocalHandwritingStyle(
                font = HandwritingFont.FOUNTAIN_CURSIVE,
                paper = PaperStyle.CREAM_COTTON,
                ink = InkColor.IRON_GALL,
                cardSize = CardSizePreset.AUTO,
            ),
        ),
        LocalHandwritingPreset(
            id = "notebook_pen",
            label = "Notebook Pen",
            style = LocalHandwritingStyle(
                font = HandwritingFont.NEAT_SLANT,
                paper = PaperStyle.RULED_NOTEBOOK,
                ink = InkColor.OXFORD_BLUE,
                cardSize = CardSizePreset.AUTO,
            ),
        ),
        LocalHandwritingPreset(
            id = "index_card",
            label = "Index Card",
            style = LocalHandwritingStyle(
                font = HandwritingFont.INDEX_PRINT,
                paper = PaperStyle.INDEX_CARD,
                ink = InkColor.CHARCOAL_SUMI,
                cardSize = CardSizePreset.AUTO,
            ),
        ),
        LocalHandwritingPreset(
            id = "brush_note",
            label = "Brush Note",
            style = LocalHandwritingStyle(
                font = HandwritingFont.BRUSH_PEN,
                paper = PaperStyle.DOT_GRID,
                ink = InkColor.CHARCOAL_SUMI,
                cardSize = CardSizePreset.AUTO,
            ),
        ),
        LocalHandwritingPreset(
            id = "literary_cream",
            label = "Literary Cream",
            style = LocalHandwritingStyle(
                font = HandwritingFont.BOOK_ITALIC,
                paper = PaperStyle.LITERARY_CREAM,
                ink = InkColor.SEPIA_WALNUT,
                cardSize = CardSizePreset.AUTO,
            ),
        ),
        LocalHandwritingPreset(
            id = "clean_print",
            label = "Clean 4x6",
            style = LocalHandwritingStyle(
                font = HandwritingFont.NEAT_SLANT,
                paper = PaperStyle.CLEAN_WHITE,
                ink = InkColor.CHARCOAL_SUMI,
                cardSize = CardSizePreset.POSTCARD_4X6,
            ),
        ),
    )

    fun byId(id: String?): LocalHandwritingPreset =
        ALL.firstOrNull { it.id == id } ?: ALL.first()
}

/**
 * Pure-Kotlin word-wrapping, canvas sizing, and deterministic handwriting micro-physics planner.
 * Never drops or alters characters from the input text.
 */
object HandwritingLayoutPlanner {

    data class PositionedWord(
        val text: String,
        val x: Float,
        val baselineY: Float,
        val dy: Float,
        val angleDeg: Float,
        val inkAlpha: Int,
    )

    data class LayoutPlan(
        val widthPx: Int,
        val heightPx: Int,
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

    /**
     * Normalizes line endings (`\r\n`/`\r` -> `\n`) and expands tabs to 4 spaces while preserving
     * every visible word, character, and intentional blank line verbatim.
     */
    fun normalizePreservingText(raw: String): String =
        raw.replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace("\t", "    ")
            .trimEnd('\n')

    /**
     * Computes deterministic 64-bit FNV-1a seed from text + style so previews never flicker.
     */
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

    /**
     * Deterministic SplitMix64 generator producing reproducible floats in `[-1, 1]`.
     */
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
     * Long unbroken tokens (such as URLs) split cleanly by character rather than overflowing.
     */
    fun wrapText(
        normalizedText: String,
        maxWidthPx: Float,
        measureText: (String) -> Float,
    ): List<String> {
        if (normalizedText.isEmpty()) return emptyList()
        val safeMax = max(maxWidthPx, 40f)
        val result = ArrayList<String>()
        val paragraphs = normalizedText.split('\n')

        for (para in paragraphs) {
            if (para.isEmpty()) {
                result.add("")
                continue
            }
            if (para.isBlank()) {
                result.add("")
                continue
            }
            // Tokenize preserving explicit leading spaces and single spaces between words.
            val tokens = tokenizePreservingWords(para)
            var current = StringBuilder()
            for (token in tokens) {
                if (current.isEmpty()) {
                    val trimmedLead = if (token.isBlank()) "" else token
                    if (trimmedLead.isEmpty()) continue
                    if (measureText(trimmedLead) <= safeMax) {
                        current.append(trimmedLead)
                    } else {
                        appendSplitLongToken(trimmedLead, safeMax, measureText, result, current)
                    }
                } else {
                    val candidate = current.toString() + token
                    if (measureText(candidate) <= safeMax || token.isBlank()) {
                        if (!token.isBlank() || measureText(candidate) <= safeMax) {
                            current.append(token)
                        } else {
                            result.add(current.toString().trimEnd())
                            current = StringBuilder()
                        }
                    } else {
                        result.add(current.toString().trimEnd())
                        current = StringBuilder()
                        val fresh = token.trimStart()
                        if (fresh.isNotEmpty()) {
                            if (measureText(fresh) <= safeMax) {
                                current.append(fresh)
                            } else {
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
        return result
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
     * Plans canvas dimensions, readable font size, wrapped lines, and deterministic word positions.
     * [measureAtSize] returns the horizontal advance of a string at a given pixel font size.
     */
    fun planLayout(
        rawText: String,
        style: LocalHandwritingStyle,
        measureAtSize: (text: String, fontSizePx: Float) -> Float,
    ): LayoutPlan {
        val normalized = normalizePreservingText(rawText)
        val charCount = normalized.length
        val isAuto = style.cardSize == CardSizePreset.AUTO

        val widthPx = style.cardSize.fixedWidthPx ?: when {
            charCount <= 70 -> 1080
            charCount <= 260 -> 1200
            else -> 1320
        }

        val leftExtra = if (style.paper.surfaceKind == PaperSurfaceKind.RULED_NOTEBOOK) {
            widthPx * 0.045f
        } else {
            0f
        }
        val marginLeft = widthPx * 0.095f + leftExtra
        val marginRight = widthPx * 0.095f
        val contentWidth = max(widthPx - marginLeft - marginRight, 200f)

        val baseFontPx = when {
            charCount <= 45 -> 72f
            charCount <= 120 -> 60f
            charCount <= 300 -> 50f
            charCount <= 700 -> 43f
            else -> 38f
        } * style.font.sizeScale * (widthPx / 1200f)

        val topHeaderFactor = when (style.paper.surfaceKind) {
            PaperSurfaceKind.INDEX_CARD -> 0.145f
            PaperSurfaceKind.LITERARY_BORDER -> 0.125f
            else -> 0.105f
        }

        var fontSizePx = baseFontPx
        var lineHeightPx = fontSizePx * style.font.lineHeightFactor
        var wrapped = wrapText(normalized, contentWidth) { s -> measureAtSize(s, fontSizePx) }
            .ifEmpty { listOf("") }

        val targetFixedH = style.cardSize.fixedHeightPx
        val heightPx: Int
        val marginTop: Float
        val marginBottom: Float

        if (isAuto || targetFixedH == null) {
            marginTop = max(widthPx * topHeaderFactor, lineHeightPx * 1.35f)
            marginBottom = max(widthPx * 0.105f, lineHeightPx * 1.25f)
            val textBlockH = wrapped.size * lineHeightPx
            val minCardH = when (style.paper.surfaceKind) {
                PaperSurfaceKind.INDEX_CARD -> (widthPx * 0.62f).roundToInt()
                else -> (widthPx * 0.68f).roundToInt()
            }
            val naturalH = ceil(marginTop + textBlockH + marginBottom).toInt()
            // Cap height strictly by Android's safe texture/memory envelope (16 MP max = 4096 px side).
            heightPx = max(minCardH, min(naturalH, 4096))
        } else {
            // Fixed card size (Square / Portrait / 4x6 Postcard / 4:3): fit cleanly by stepping
            // font size down until all wrapped lines sit comfortably inside margins.
            val minReadablePx = 22f * style.font.sizeScale
            var trialFont = max(baseFontPx, 28f * style.font.sizeScale)
            while (trialFont > minReadablePx) {
                val trialLh = trialFont * style.font.lineHeightFactor
                val trialMarginTop = max(targetFixedH * topHeaderFactor, trialLh * 1.2f)
                val trialMarginBottom = max(targetFixedH * 0.095f, trialLh * 1.0f)
                val trialLines = wrapText(normalized, contentWidth) { s -> measureAtSize(s, trialFont) }
                    .ifEmpty { listOf("") }
                if (trialMarginTop + trialLines.size * trialLh + trialMarginBottom <= targetFixedH) {
                    fontSizePx = trialFont
                    lineHeightPx = trialLh
                    wrapped = trialLines
                    break
                }
                trialFont *= 0.92f
            }
            // If even at minReadablePx the text is huge, grow height rather than silently truncating text.
            lineHeightPx = fontSizePx * style.font.lineHeightFactor
            wrapped = wrapText(normalized, contentWidth) { s -> measureAtSize(s, fontSizePx) }
                .ifEmpty { listOf("") }
            val requiredTop = max(targetFixedH * topHeaderFactor, lineHeightPx * 1.2f)
            val requiredBottom = max(targetFixedH * 0.095f, lineHeightPx * 1.0f)
            val neededH = ceil(requiredTop + wrapped.size * lineHeightPx + requiredBottom).toInt()
            heightPx = min(max(targetFixedH, neededH), 4096)
            marginTop = if (neededH <= targetFixedH && style.paper.surfaceKind != PaperSurfaceKind.INDEX_CARD && style.paper.surfaceKind != PaperSurfaceKind.RULED_NOTEBOOK) {
                // Vertically balance short cards on unruled stationery.
                max(requiredTop, (heightPx - wrapped.size * lineHeightPx) * 0.44f)
            } else {
                requiredTop
            }
            marginBottom = requiredBottom
        }

        val firstBaselineY = marginTop + fontSizePx * 0.86f
        val seed = stableSeed(normalized, style)
        val rng = DeterministicRng(seed)
        val jitter = style.font.defaultJitter
        val maxDy = max(0.55f, fontSizePx * 0.022f) * jitter
        val maxAngle = 0.48f * jitter

        // Center short 1-3 line notes on unruled Cotton / Literary / Clean White cards only when
        // there are no explicit multi-paragraph indentations.
        val isShortCenteredCard = wrapped.size <= 3 &&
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
            var cursorX = if (isShortCenteredCard && lineWidth < contentWidth * 0.86f) {
                marginLeft + (contentWidth - lineWidth) * 0.5f
            } else {
                marginLeft
            }

            // Slight natural left-edge breathing (±1.6px) on non-centered prose.
            if (!isShortCenteredCard) {
                cursorX += rng.nextSignedFloat() * (fontSizePx * 0.028f) * jitter
            }

            val lineTokens = tokenizePreservingWords(line)
            for (tok in lineTokens) {
                if (tok.isBlank()) {
                    cursorX += spaceAdvance * tok.length
                    continue
                }
                val w = measureAtSize(tok, fontSizePx)
                val dy = rng.nextSignedFloat() * maxDy
                val angle = rng.nextSignedFloat() * maxAngle
                val inkAlpha = (234 + floor(rng.nextUnitFloat() * 21f).toInt()).coerceIn(228, 255)
                words.add(
                    PositionedWord(
                        text = tok,
                        x = cursorX,
                        baselineY = baselineY,
                        dy = dy,
                        angleDeg = angle,
                        inkAlpha = inkAlpha,
                    ),
                )
                cursorX += w
            }
        }

        return LayoutPlan(
            widthPx = widthPx,
            heightPx = heightPx,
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
