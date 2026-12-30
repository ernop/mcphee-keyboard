package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.method.ScrollingMovementMethod
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import com.fuseki.mcpheekeyboard.R
import com.fuseki.mcpheekeyboard.clipboard.PhraseItem
import com.fuseki.mcpheekeyboard.knowledge.PersonalSnippet
import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeBackwardFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssueCategory
import com.fuseki.mcpheekeyboard.mcphee.McPheeRuntimeHolder
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.WordChip
import com.fuseki.mcpheekeyboard.suggest.WordRow
import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot
import com.fuseki.mcpheekeyboard.voice.VoiceSessionState
import java.util.Locale
import kotlin.math.ceil

/**
 * Pure-Kotlin priority planner for the [UnifiedToolAreaView].
 *
 * Guarantees Ernest's tool-area invariants:
 * 1. Clipboard items NEVER appear in the tool area (only the `Clip` button opens clipboard history,
 *    and `Paste` performs 1-tap paste of the active clip).
 * 2. Predicted continuations (active-word suggestions, swipe alts, next-word predictions) have top
 *    priority on Row 2 (closest to the thumbs), with rank-0 anchored at the far right beside `KB`.
 * 3. Unused room on Row 2 (between stationary `✕w` on the left and predictions on the right) fills
 *    dynamically with deduplicated global correction ideas (backward fix + McPhee full-text issues).
 */
object UnifiedToolAreaPlanner {

    data class GlobalFillPlan(
        val lowerOverflowFix: McPheeBackwardFix?,
        val lowerOverflowIssues: List<McPheeIssue>,
    )

    /**
     * Allocates remaining lower-band capacity (left of high-priority predictions) to global
     * correction ideas without duplicating backward-fix words or exceeding viewport budgets.
     */
    fun planGlobalCorrectionFill(
        predictionChipCount: Int,
        backwardFix: McPheeBackwardFix?,
        analysis: McPheeAnalysis?,
        urgentNoticeActive: Boolean,
        fieldDisabled: Boolean,
    ): GlobalFillPlan {
        if (fieldDisabled) {
            return GlobalFillPlan(null, emptyList())
        }
        val activeBackward = backwardFix?.takeIf { it.found }
        val allIssues = analysis?.issues.orEmpty()
        val prioritizedIssues = allIssues.sortedBy { issuePriority(it.category) }

        val noticePenalty = if (urgentNoticeActive) 1 else 0
        val lowerFreeSlots = (4 - predictionChipCount - noticePenalty).coerceAtLeast(0)
        if (lowerFreeSlots == 0) {
            return GlobalFillPlan(null, emptyList())
        }

        val overflowFix = activeBackward
        val remainingForIssues = (lowerFreeSlots - if (overflowFix != null) 1 else 0).coerceAtLeast(0)
        val overflowIssues = prioritizedIssues
            .filterNot { overflowFix != null && it.value.equals(overflowFix.from, ignoreCase = true) }
            .take(remainingForIssues.coerceAtMost(3))

        return GlobalFillPlan(
            lowerOverflowFix = overflowFix,
            lowerOverflowIssues = overflowIssues,
        )
    }

    /**
     * How wide a notice stands beside the chips, in pixels: on one line in up to half of the [free] room, else
     * as wide as its two lines need. The first of them ends at most one [longestWord] before the edge.
     */
    fun noticeWidth(text: Int, longestWord: Int, padding: Int, free: Int): Int {
        if (text + padding <= free / 2) return text + padding
        return ((text + longestWord + 1) / 2 + padding).coerceAtLeast(free / 2).coerceAtMost(free)
    }

    /**
     * How many of the [others], in their order, stand before a chip that is [last] pixels wide, so that it is seen as well
     * without scrolling where [free] pixels are to be seen. It never takes the place of the first one.
     */
    fun chipsBefore(last: Int, others: List<Int>, gap: Int, free: Int): Int {
        var taken = last
        val seen = others.takeWhile { width ->
            taken += gap + width
            taken <= free
        }
        return seen.size.coerceAtLeast(minOf(1, others.size))
    }

    /**
     * The space between a word and either edge of its chip: [widest] where the row then fits into [free] pixels, and else as
     * much as there is, but not less than [narrowest]. Without it the row takes [taken] pixels; [words] of its chips hold a word.
     */
    fun wordPadding(free: Int, taken: Int, words: Int, narrowest: Int, widest: Int): Int =
        ((free - taken) / (2 * words)).coerceIn(narrowest, widest)

    private fun issuePriority(category: McPheeIssueCategory): Int = when (category) {
        McPheeIssueCategory.SPELLING -> 0
        McPheeIssueCategory.GRAMMAR -> 1
        McPheeIssueCategory.STYLE -> 2
        McPheeIssueCategory.PUNCTUATION -> 2
        McPheeIssueCategory.CULTURE -> 3
        McPheeIssueCategory.DOUBLE_SPACE -> 4
        McPheeIssueCategory.CAPITALIZATION, McPheeIssueCategory.CAPS_STYLE -> 5
        McPheeIssueCategory.UNKNOWN_WORD -> 6
        McPheeIssueCategory.ECHO -> 7
        McPheeIssueCategory.OBSCURE_REPEAT -> 8
        McPheeIssueCategory.OTHER -> 9
    }
}

/** Fixed edit commands above the independently toggleable tools and suggestions. */
class UnifiedToolAreaView(context: Context) : LinearLayout(context) {

    data class RenderedFeedbackSnapshot(
        val inputGeneration: Long,
        val activeWord: String?,
        val allLowerChips: List<String>,
        val visibleLowerChips: List<String>,
        val visibleUpperChips: List<String>,
        val issueCount: Int,
        val lowerViewportPx: Int,
        val renderedMonoMs: Long,
    )

    interface Listener {
        // McPhee overall corrections & global issue actions
        fun onToggleMcpheePanel()
        fun onRetryMcpheeInit()
        fun onApplyBackwardFix()
        fun onApplyBackwardAlternative(fix: McPheeFix)
        fun onIssueChipClicked(issue: McPheeIssue)

        // Primary & secondary tool hooks
        fun onOpenFullScreenWriter()
        fun onToggleAiPanel()
        fun onToggleClipboardPanel()
        fun onToggleVoiceInput()
        fun onInsertVoiceInput() {}
        fun onToggleVoicePause() {}
        fun onUndoVoiceSegment() {}
        fun onCancelVoiceInput()
        fun onShowVoiceDeck() {}
        fun onOpenLastDictation() {}
        fun onDismissTransientNotice()
        fun onToggleLayoutChanger()
        fun onQuickSwapPreviousLayout()
        fun onToggleSpellMode(downMonoMs: Long? = null) {}

        fun onEditCommand(command: EditCommand)
        fun onToggleNavPad()
        fun onJumpWordEnd()
        fun onDeleteWholeWord()
        fun onDeleteWordBeforeCursor()
        fun onDeleteWordAfterCursor()

        // High-priority prediction & active-word actions
        fun onSwipeAlternativeClicked(word: String, generation: Long)
        fun onActiveSuggestionClicked(suggestion: TapSuggestion, generation: Long)
        fun onCapitalizeActiveWord(word: String, generation: Long)
        fun onAddActiveWordToDict(word: String, generation: Long)
        fun onNextWordClicked(word: String, generation: Long)
        fun onPhraseShortcutClicked(phrase: PhraseItem, generation: Long)
        fun onPersonalSnippetClicked(snippet: PersonalSnippet, generation: Long)
        fun onCrossSpaceMergeClicked(prevWord: String, currentWord: String, merged: String, generation: Long)
        fun onOpenSynonymsForWord(word: String) {}
        fun onApplyPendingWriterDraft() {}
        fun onOriginalWordClicked() {}
        fun onKeepRevertedWord(word: String) {}
        fun onPreferRevertedWord(preferred: String, overWord: String) {}
        fun onLongPressSuggestionWord(word: String) {}
        fun onFeedbackRendered(snapshot: RenderedFeedbackSnapshot) {}
    }

    var listener: Listener? = null

    /** A chip of the suggestion row, as it is to be drawn. */
    private class LowerChip(
        val label: String,
        val bgColor: Int,
        val fgColor: Int,
        /** The space between the label and either edge. Null for a word for what is being typed: where the row is full, it stands closer to them. */
        val padH: Int?,
        val bold: Boolean = false,
        val highlighted: Boolean = false,
        val strokeColor: Int? = null,
        /** Takes no share of the room that a few chips leave. */
        val compact: Boolean = false,
        val onLongClick: (() -> Unit)? = null,
        val onClick: (() -> Unit)?,
    )

    private class PooledSlot(
        val view: TextView,
        val bg: GradientDrawable,
        var onClick: (() -> Unit)? = null,
        var onLongClick: (() -> Unit)? = null,
        var isBold: Boolean = false,
        var lastBgColor: Int = 0,
        var lastFgColor: Int = 0,
        var lastStrokeColor: Int = 0,
        var lastStrokeWidth: Int = -1,
        var bindGen: Int = 0,
        var downGen: Int = -1,
    )

    private val density = resources.displayMetrics.density
    private val bgStrip = ContextCompat.getColor(context, R.color.toolbar_background)
    private val textPrimary = ContextCompat.getColor(context, R.color.text_primary)
    private val textSecondary = ContextCompat.getColor(context, R.color.text_secondary)
    private val textOnAccent = ContextCompat.getColor(context, R.color.text_on_accent)
    private val btnSurface = ContextCompat.getColor(context, R.color.key_background)
    private val specialSurface = ContextCompat.getColor(context, R.color.key_special_background)
    private val accentColor = ContextCompat.getColor(context, R.color.key_action_background)
    private val swipeCandidateBg = ContextCompat.getColor(context, R.color.swipe_candidate_bg)
    private val okColor = ContextCompat.getColor(context, R.color.success)
    private val errColor = ContextCompat.getColor(context, R.color.error)
    private val keyBorderColor = ContextCompat.getColor(context, R.color.key_border)
    private val misspelledBg = ContextCompat.getColor(context, R.color.mcphee_misspelled_bg)
    private val unknownBg = ContextCompat.getColor(context, R.color.mcphee_unknown_bg)
    private val cultureBg = ContextCompat.getColor(context, R.color.mcphee_culture_bg)
    private val doubleSpaceBg = ContextCompat.getColor(context, R.color.mcphee_doublespace_bg)
    private val echoBg = ContextCompat.getColor(context, R.color.mcphee_echo_bg)
    private val obscureBg = ContextCompat.getColor(context, R.color.mcphee_obscure_bg)
    private val capsBg = ContextCompat.getColor(context, R.color.mcphee_caps_bg)

    private val cornerPx = dp(8).toFloat()
    private val strokeThinPx = dp(1).coerceAtLeast(1)
    private val strokeHighlightPx = dp(1.5f).coerceAtLeast(1)
    private val rowHeightPx = dp(64)
    private val tileHeightPx = dp(58)
    private var toolRowHeightDp: Int = com.fuseki.mcpheekeyboard.board.FreeBoard.DEFAULT_TOOL_ROW_DP
    private var toolRowHeightPx: Int = dp(64)
    private var toolTileHeightPx: Int = dp(58)
    private val gapPx = dp(4)
    private val chipGapPx = dp(5)
    private val rowPadH = dp(4)

    private val editHeightPx = dp(40)
    private val editButtons: Map<EditCommand, TextView>
    private var lastEditingState: EditingRowState? = null

    private val bodyRow: LinearLayout
    private val upperBand: LinearLayout
    private val upperToolScroll: HorizontalScrollView
    private val upperToolRow: LinearLayout
    private val spellBtn: TextView
    private val spellBg: GradientDrawable
    private var lastSpellDownMonoMs: Long? = null
    private var showSpellButtonState: Boolean = false
    private val statusBtn: TextView
    private val statusBg: GradientDrawable
    private val writerBtn: TextView
    private val writerBg: GradientDrawable
    private val aiBtn: TextView
    private val aiBg: GradientDrawable
    private val clipBtn: TextView
    private val clipBg: GradientDrawable
    private val micBtn: ImageView
    private val micBg: GradientDrawable
    private val primaryToolViews: List<View>
    private val navBtn: TextView
    private val navBg: GradientDrawable

    // Contextual mid-word controls strictly to the right of secondary tools
    private val midWordDiv: View
    private val delBeforeBtn: TextView
    private val delAfterBtn: TextView
    private val jumpEndBtn: TextView

    // Row 2: stationary far-left letter-sized ✕w + right-aligned tall predictions/global fixes
    // (or full-width bounded multi-line live voice banner while actively dictating)
    private val mainColumn: LinearLayout
    private val midDivider: View
    private val lowerBand: LinearLayout
    private val sideDivider: View
    private val delWordBtn: TextView
    private val delWordBg: GradientDrawable
    private val lowerLeftDiv: View
    private val noticeText: TextView
    private val lowerChipScroll: HorizontalScrollView
    private val lowerChipRow: LinearLayout
    private val voiceDeck: LinearLayout
    private val voiceStatusText: TextView
    private val voiceTranscriptView: TextView
    private val voiceCancelBtn: TextView
    private val voiceUndoBtn: TextView
    private var voiceBackButton = VoiceBackButton.NONE
    private val voiceUndoBg: GradientDrawable
    private val voicePauseBtn: TextView
    private val voicePauseBg: GradientDrawable
    private val voiceInsertBtn: TextView
    private val voiceInsertBg: GradientDrawable

    // Dedicated right-side Keyboard Chooser toggle rail (spans active tall rows; compacts when both rows hidden)
    private val sideChooserBtn: LinearLayout
    private val sideChooserBg: GradientDrawable
    private val sideChooserCodeText: TextView
    private val sideChooserChevronText: TextView

    private var showToolRowPref: Boolean = true
    private var showSuggestionRowPref: Boolean = true
    private var voiceBannerActiveForVisibility: Boolean = false

    private val lowerPool = ArrayList<PooledSlot>(12)
    /** What the suggestion row shows, from the left. */
    private var lowerChips: List<LowerChip> = emptyList()
    /** Stands among the last [floatsAmong] of them where it can be seen. */
    private var floatingChip: LowerChip? = null
    private var floatsAmong: Int = 0
    /** The width that the place of [floatingChip] was found for. */
    private var lowerChipsWidth: Int = 0
    private val chipPaints: Map<Boolean, TextPaint>

    private var runtimeStatus: McPheeRuntimeHolder.Status = McPheeRuntimeHolder.Status.IDLE
    private var lastScrollKey: Triple<String?, String?, String?>? = null
    private var pendingScrollToRight: Boolean = false
    private var lastRenderSignature: RenderSignature? = null
    private var pendingFeedbackReport: Boolean = false
    private var currentLowerUsed: Int = 0
    private var currentFeedbackGeneration: Long = 0L
    private var currentFeedbackActiveWord: String? = null
    private var currentFeedbackIssueCount: Int = 0
    private var currentFeedbackDisabled: Boolean = false
    private var lastReportedFeedbackKey: String? = null
    private var currentTileWidthPx: Int = dp(58)

    // Utility state tracking (fast O(1) renderUtilityControls path)
    private var lastWordStateKey: Int = -1
    private var lastNavActive: Boolean? = null
    private var lastShowNavButton: Boolean? = null

    private data class RenderSignature(
        val status: McPheeRuntimeHolder.Status,
        val analysis: McPheeAnalysis?,
        val backwardFix: McPheeBackwardFix?,
        val fieldDisabledReason: String?,
        val transientNotice: String?,
        val activeMcpheePanel: Boolean,
        val activeAiPanel: Boolean,
        val activeClipPanel: Boolean,
        val activeLayoutChanger: Boolean,
        val activeLayoutCode: String,
        val showSpellButton: Boolean,
        val spellModeActive: Boolean,
        val voiceSession: VoiceSessionSnapshot,
        val voiceMode: VoiceDeckMode,
        val hasLastDictation: Boolean,
        val swipeAlternatives: List<String>,
        val activeWord: String?,
        val wordRow: WordRow?,
        val suggestionGeneration: Long,
        val nextWordPredictions: List<String>,
        val originalWord: String?,
        val matchingPhrases: List<PhraseItem>,
        val matchingSnippets: List<PersonalSnippet>,
        val crossSpaceMerge: Triple<String, String, String>?,
        val selectedWordForSynonyms: String?,
        val pendingWriterDraftWords: Int?,
        val revertedAutoCorrect: Pair<String, String>?,
    )

    init {
        orientation = VERTICAL
        setBackgroundColor(bgStrip)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, editHeightPx + rowHeightPx * 2 + strokeThinPx * 2)

        val edits = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutDirection = LAYOUT_DIRECTION_LTR
            isBaselineAligned = false
            setPadding(rowPadH, dp(2), rowPadH, dp(2))
        }
        editButtons = EditCommand.entries.associateWith { command ->
            val bg = makeDrawable()
            val fg = if (command == EditCommand.CLEAR || command == EditCommand.CUT) errColor else textPrimary
            val button = makeTileBtn(command.label, bg, fg, textSp = 14f, bold = true) {
                listener?.onEditCommand(command)
            }.apply {
                contentDescription = when (command) {
                    EditCommand.CLEAR -> "Clear field without changing clipboard"
                    EditCommand.ALL -> "Select all"
                    else -> command.label
                }
                isEnabled = false
                alpha = 0.36f
                setPadding(dp(1), 0, dp(1), 0)
                setAutoSizeTextTypeUniformWithConfiguration(9, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }
            styleChip(button, bg, btnSurface, fg, bold = true, stroke = keyBorderColor)
            val weight = if (command == EditCommand.COPY_ALL) 1.4f else 1f
            edits.addView(button, LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply {
                if (command != EditCommand.CLEAR) marginEnd = dp(3)
            })
            button
        }
        addView(edits, LayoutParams(LayoutParams.MATCH_PARENT, editHeightPx))

        bodyRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addView(bodyRow, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // Left/Main shared workspace (2 tall letter-sized rows, each independently toggleable)
        mainColumn = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        bodyRow.addView(mainColumn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        // --- Row 1 (64dp): scrollable primary tools + pinned Spell cell beside KB rail ---
        upperBand = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        upperToolRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(rowPadH, dp(3), rowPadH, dp(3))
        }
        upperToolScroll = object : HorizontalScrollView(context) {
            // Before the tiles are measured: changed later, their widths would count from the next pass on only.
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                applyLetterSizedTileWidths(MeasureSpec.getSize(widthMeasureSpec))
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(upperToolRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        upperBand.addView(upperToolScroll, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        spellBg = makeDrawable()
        spellBtn = makeTileBtn("Spell", spellBg, textPrimary, textSp = 13.5f, bold = true) {
            val down = lastSpellDownMonoMs
            lastSpellDownMonoMs = null
            listener?.onToggleSpellMode(down)
        }.apply {
            contentDescription = "Literal word"
            visibility = View.GONE
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> lastSpellDownMonoMs = event.eventTime
                    MotionEvent.ACTION_CANCEL -> lastSpellDownMonoMs = null
                }
                false
            }
        }
        styleChip(spellBtn, spellBg, specialSurface, textPrimary, bold = true, stroke = keyBorderColor)
        upperBand.addView(
            spellBtn,
            LayoutParams(dp(52), toolTileHeightPx).apply {
                marginStart = dp(2)
                marginEnd = rowPadH
            },
        )
        mainColumn.addView(upperBand, LayoutParams(LayoutParams.MATCH_PARENT, toolRowHeightPx))

        statusBg = makeDrawable()
        statusBtn = makeTileBtn("McP", statusBg, textPrimary, textSp = 15f, bold = true) {
            if (runtimeStatus == McPheeRuntimeHolder.Status.ERROR) {
                listener?.onRetryMcpheeInit()
            } else {
                listener?.onToggleMcpheePanel()
            }
        }.apply {
            contentDescription = "McPhee overall corrections"
        }

        writerBg = makeDrawable()
        writerBtn = makeTileBtn("\u2922", writerBg, textPrimary, textSp = 21f, bold = true) {
            listener?.onOpenFullScreenWriter()
        }.apply {
            contentDescription = "Open full-screen writing and review mode"
        }

        aiBg = makeDrawable()
        aiBtn = makeTileBtn("AI", aiBg, textPrimary, textSp = 16f, bold = true) {
            listener?.onToggleAiPanel()
        }.apply {
            contentDescription = "AI writing tools"
        }

        clipBg = makeDrawable()
        clipBtn = makeTileBtn("Clip", clipBg, textPrimary, textSp = 15f, bold = true) {
            listener?.onToggleClipboardPanel()
        }.apply {
            contentDescription = "Open clipboard history"
        }

        micBg = makeDrawable()
        micBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_mic)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Voice dictation"
            val p = dp(15)
            setPadding(p, p, p, p)
            background = micBg
            setOnClickListener { listener?.onToggleVoiceInput() }
        }

        navBg = makeDrawable()
        navBtn = makeTileBtn("Nav", navBg, textPrimary, textSp = 14.5f, bold = true) {
            listener?.onToggleNavPad()
        }.apply {
            contentDescription = "Toggle navigation pad"
        }
        primaryToolViews = UtilityTool.entries.map {
            when (it) {
                UtilityTool.MCP -> statusBtn
                UtilityTool.WRITER -> writerBtn
                UtilityTool.AI -> aiBtn
                UtilityTool.CLIP -> clipBtn
                UtilityTool.MIC -> micBtn
                UtilityTool.NAV -> navBtn
            }
        }
        primaryToolViews.forEach { view ->
            upperToolRow.addView(view, LayoutParams(currentTileWidthPx, toolTileHeightPx))
        }

        // Contextual mid-word actions strictly to the right (zero shift of stationary controls)
        midWordDiv = makeVerticalDivider(dp(36)).apply { visibility = View.GONE }
        upperToolRow.addView(midWordDiv)

        val delBeforeBg = makeDrawable().apply {
            setColor(btnSurface)
            setStroke(strokeThinPx, keyBorderColor)
        }
        delBeforeBtn = makeTileBtn("\u2190\u2715", delBeforeBg, errColor, textSp = 16f, bold = true) {
            listener?.onDeleteWordBeforeCursor()
        }.apply {
            contentDescription = "Delete before cursor in word"
            visibility = View.GONE
        }
        upperToolRow.addView(
            delBeforeBtn,
            LayoutParams(currentTileWidthPx, toolTileHeightPx).apply { marginEnd = gapPx },
        )

        val delAfterBg = makeDrawable().apply {
            setColor(btnSurface)
            setStroke(strokeThinPx, keyBorderColor)
        }
        delAfterBtn = makeTileBtn("\u2715\u2192", delAfterBg, errColor, textSp = 16f, bold = true) {
            listener?.onDeleteWordAfterCursor()
        }.apply {
            contentDescription = "Delete after cursor in word"
            visibility = View.GONE
        }
        upperToolRow.addView(
            delAfterBtn,
            LayoutParams(currentTileWidthPx, toolTileHeightPx).apply { marginEnd = gapPx },
        )

        val jumpEndBg = makeDrawable().apply {
            setColor(btnSurface)
            setStroke(strokeThinPx, keyBorderColor)
        }
        jumpEndBtn = makeTileBtn("\u2192|", jumpEndBg, textPrimary, textSp = 16f, bold = true) {
            listener?.onJumpWordEnd()
        }.apply {
            contentDescription = "Move cursor to end of word"
            visibility = View.GONE
        }
        upperToolRow.addView(
            jumpEndBtn,
            LayoutParams(currentTileWidthPx, toolTileHeightPx),
        )

        // Subtle separator between Row 1 tools and Row 2 suggestions
        midDivider = View(context).apply {
            setBackgroundColor(keyBorderColor)
            alpha = 0.45f
        }
        mainColumn.addView(midDivider, LayoutParams(LayoutParams.MATCH_PARENT, strokeThinPx))

        // --- Row 2 (64dp): Stationary letter-sized ✕w (left) + High-Priority Predictions & Global Fill (right) ---
        lowerBand = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(rowPadH, dp(3), 0, dp(3))
        }
        mainColumn.addView(lowerBand, LayoutParams(LayoutParams.MATCH_PARENT, rowHeightPx))

        delWordBg = makeDrawable().apply {
            setColor(btnSurface)
            setStroke(strokeThinPx, keyBorderColor)
        }
        delWordBtn = makeTileBtn("\u2715w", delWordBg, errColor, textSp = 18f, bold = true) {
            listener?.onDeleteWholeWord()
        }.apply {
            contentDescription = "Delete whole word"
        }
        lowerBand.addView(
            delWordBtn,
            LayoutParams(currentTileWidthPx, tileHeightPx).apply {
                marginEnd = gapPx
            },
        )

        lowerLeftDiv = View(context).apply {
            setBackgroundColor(keyBorderColor)
            alpha = 0.55f
        }
        lowerBand.addView(
            lowerLeftDiv,
            LayoutParams(strokeThinPx, dp(38)),
        )

        // Beside the chips and not among them, where a full row would hide it.
        noticeText = object : TextView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                fun widthOf(part: String) = ceil(paint.measureText(part)).toInt()
                val label = text.toString()
                val width = UnifiedToolAreaPlanner.noticeWidth(
                    text = widthOf(label),
                    longestWord = label.split(' ').maxOf(::widthOf),
                    padding = compoundPaddingLeft + compoundPaddingRight,
                    free = MeasureSpec.getSize(widthMeasureSpec),
                )
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(errColor)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8), 0, dp(8), 0)
            background = makeDrawable().apply {
                setColor(misspelledBg)
                setStroke(strokeThinPx, errColor)
            }
            visibility = View.GONE
            setOnClickListener { listener?.onDismissTransientNotice() }
        }
        lowerBand.addView(noticeText, LayoutParams(LayoutParams.WRAP_CONTENT, tileHeightPx).apply { marginStart = gapPx })

        lowerChipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(dp(4), 0, dp(4), 0)
        }
        lowerChipScroll = object : HorizontalScrollView(context) {
            // Before the chips are measured: a notice beside them, or another screen, leaves them more or less room.
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = MeasureSpec.getSize(widthMeasureSpec)
                if (width != lowerChipsWidth) placeLowerChips(width)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }

            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                if (pendingScrollToRight) {
                    pendingScrollToRight = false
                    val targetX = (lowerChipRow.width - width).coerceAtLeast(0)
                    scrollTo(targetX, 0)
                }
                if (pendingFeedbackReport) {
                    emitRenderedFeedbackIfChanged()
                }
            }
        }.apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(lowerChipRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        lowerBand.addView(lowerChipScroll, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        // Full-height persistent manual-stop voice deck (replaces Row 1 + Row 2 cleanly while active, zero height jump)
        voiceStatusText = TextView(context).apply {
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(errColor)
            minHeight = dp(20)
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(6), dp(2), dp(6), 0)
            setOnClickListener { listener?.onDismissTransientNotice() }
        }
        val voiceTranscriptBg = makeDrawable().apply {
            setColor(swipeCandidateBg)
            setStroke(strokeHighlightPx, accentColor)
        }
        voiceTranscriptView = object : TextView(context) {
            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                super.onLayout(changed, left, top, right, bottom)
                val l = layout ?: return
                val visibleH = (height - paddingTop - paddingBottom).coerceAtLeast(1)
                val overflow = (l.height - visibleH).coerceAtLeast(0)
                scrollTo(0, overflow)
            }
        }.apply {
            textSize = 13.5f
            setTextColor(textPrimary)
            gravity = Gravity.TOP or Gravity.START
            maxLines = Int.MAX_VALUE
            ellipsize = null
            isVerticalScrollBarEnabled = true
            movementMethod = ScrollingMovementMethod()
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = voiceTranscriptBg
            contentDescription = "Live voice dictation transcript"
        }
        val voiceCancelBg = makeDrawable().apply {
            setColor(misspelledBg)
            setStroke(strokeThinPx, errColor)
        }
        voiceCancelBtn = makeTileBtn("Cancel", voiceCancelBg, errColor, textSp = 13f, bold = true) {
            listener?.onCancelVoiceInput()
        }.apply {
            contentDescription = "Close dictation without inserting, kept as last dictation"
            setPadding(dp(8), 0, dp(8), 0)
        }
        voiceUndoBg = makeDrawable().apply {
            setColor(btnSurface)
            setStroke(strokeThinPx, keyBorderColor)
        }
        voiceUndoBtn = makeTileBtn(voiceBackButton.label, voiceUndoBg, textPrimary, textSp = 13f, bold = true) {
            if (voiceBackButton == VoiceBackButton.LAST) listener?.onOpenLastDictation() else listener?.onUndoVoiceSegment()
        }.apply {
            setPadding(dp(8), 0, dp(8), 0)
        }
        voicePauseBg = makeDrawable().apply {
            setColor(btnSurface)
            setStroke(strokeThinPx, keyBorderColor)
        }
        voicePauseBtn = makeTileBtn("Pause", voicePauseBg, textPrimary, textSp = 13f, bold = true) {
            listener?.onToggleVoicePause()
        }.apply {
            contentDescription = "Pause or resume microphone capture"
            setPadding(dp(8), 0, dp(8), 0)
        }
        voiceInsertBg = makeDrawable().apply {
            setColor(accentColor)
        }
        voiceInsertBtn = makeTileBtn("\u2713 Insert", voiceInsertBg, textOnAccent, textSp = 13.5f, bold = true) {
            listener?.onInsertVoiceInput()
        }.apply {
            contentDescription = "Finish dictation and insert buffered text"
            setPadding(dp(10), 0, dp(10), 0)
        }
        val voiceActionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(3))
            addView(voiceCancelBtn, LayoutParams(0, dp(36), 0.9f).apply { marginEnd = dp(4) })
            addView(voiceUndoBtn, LayoutParams(0, dp(36), 0.85f).apply { marginEnd = dp(4) })
            addView(voicePauseBtn, LayoutParams(0, dp(36), 0.95f).apply { marginEnd = dp(4) })
            addView(voiceInsertBtn, LayoutParams(0, dp(36), 1.3f))
        }
        voiceDeck = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
            addView(voiceStatusText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(
                voiceTranscriptView,
                LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                    topMargin = dp(2)
                    bottomMargin = dp(2)
                },
            )
            addView(voiceActionRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(42)))
        }
        mainColumn.addView(voiceDeck, LayoutParams(LayoutParams.MATCH_PARENT, rowHeightPx * 2 + strokeThinPx))

        // Vertical rail divider
        sideDivider = View(context).apply {
            setBackgroundColor(keyBorderColor)
        }
        bodyRow.addView(sideDivider, LayoutParams(strokeThinPx, LayoutParams.MATCH_PARENT))

        // --- Dedicated Right-Side Keyboard Chooser Toggle Rail (56dp × full 2-row height) ---
        sideChooserBg = GradientDrawable().apply {
            cornerRadius = cornerPx
        }
        sideChooserCodeText = TextView(context).apply {
            text = "A2"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
        }
        sideChooserChevronText = TextView(context).apply {
            text = "KB \u25be"
            textSize = 11f
            gravity = Gravity.CENTER
            maxLines = 1
        }
        sideChooserBtn = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            background = sideChooserBg
            setPadding(dp(2), dp(6), dp(2), dp(6))
            contentDescription = "Toggle keyboard chooser (long-press to swap previous layout)"
            addView(sideChooserCodeText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(sideChooserChevronText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3)
            })
            setOnClickListener { listener?.onToggleLayoutChanger() }
            setOnLongClickListener {
                listener?.onQuickSwapPreviousLayout()
                true
            }
        }
        bodyRow.addView(
            sideChooserBtn,
            LayoutParams(dp(56), LayoutParams.MATCH_PARENT).apply {
                setMargins(dp(3), dp(3), dp(4), dp(3))
            },
        )

        val bottomDivider = View(context).apply {
            setBackgroundColor(keyBorderColor)
        }
        addView(bottomDivider, LayoutParams(LayoutParams.MATCH_PARENT, strokeThinPx))

        // Initialize base borders for static utility tiles
        styleChip(navBtn, navBg, btnSurface, textPrimary, bold = true, stroke = keyBorderColor)
        delWordBtn.alpha = 0.36f
        delWordBtn.isEnabled = false

        repeat(8) { createLowerSlot() }
        chipPaints = listOf(false, true).associateWith { bold ->
            TextPaint(lowerPool[0].view.paint).apply { typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT }
        }
    }

    /**
     * Resizes the upper Tool Row vertically (clamped to `32..96 dp`, default `64 dp`) while keeping
     * the suggestion row and voice deck proportions stable.
     */
    fun setToolRowHeightDp(heightDp: Int) {
        val clamped = heightDp.coerceIn(
            com.fuseki.mcpheekeyboard.board.FreeBoard.MIN_TOOL_ROW_DP,
            com.fuseki.mcpheekeyboard.board.FreeBoard.MAX_TOOL_ROW_DP,
        )
        if (toolRowHeightDp == clamped) return
        toolRowHeightDp = clamped
        toolRowHeightPx = dp(clamped)
        toolTileHeightPx = (toolRowHeightPx - dp(6)).coerceAtLeast(dp(26))

        (upperBand.layoutParams as? LayoutParams)?.let { lp ->
            lp.height = toolRowHeightPx
            upperBand.layoutParams = lp
        }
        val tileViews = primaryToolViews + listOf(delBeforeBtn, delAfterBtn, jumpEndBtn)
        for (v in tileViews) {
            val lp = v.layoutParams ?: continue
            lp.height = toolTileHeightPx
            v.layoutParams = lp
        }
        if (spellBtn.parent === upperBand) {
            (spellBtn.layoutParams as? LayoutParams)?.let { lp ->
                lp.height = toolTileHeightPx
                spellBtn.layoutParams = lp
            }
        }
        (midWordDiv.layoutParams as? LayoutParams)?.let { lp ->
            lp.height = (toolTileHeightPx * 0.62f).toInt().coerceAtLeast(dp(16))
            midWordDiv.layoutParams = lp
        }
        applyRowVisibilityLayout()
        requestLayout()
    }

    /**
     * The editing row stays visible. When both optional rows are hidden, only the 28dp
     * keyboard chooser strip remains below it.
     */
    fun setRowVisibility(showToolRow: Boolean, showSuggestionRow: Boolean) {
        if (showToolRowPref == showToolRow && showSuggestionRowPref == showSuggestionRow) return
        showToolRowPref = showToolRow
        showSuggestionRowPref = showSuggestionRow
        applyRowVisibilityLayout()
    }

    private fun applyRowVisibilityLayout() {
        val voiceActive = voiceBannerActiveForVisibility
        val showUpper = !voiceActive && showToolRowPref
        val showLower = !voiceActive && showSuggestionRowPref
        setVis(voiceDeck, if (voiceActive) View.VISIBLE else View.GONE)
        setVis(upperBand, if (showUpper) View.VISIBLE else View.GONE)
        setVis(lowerBand, if (showLower) View.VISIBLE else View.GONE)
        setVis(midDivider, if (showUpper && showLower) View.VISIBLE else View.GONE)
        val bothHidden = !voiceActive && !showUpper && !showLower
        setVis(sideDivider, if (bothHidden) View.GONE else View.VISIBLE)
        placeSpellButton(voiceActive = voiceActive, showUpper = showUpper, showLower = showLower)

        val targetHeight = editHeightPx + when {
            voiceActive -> rowHeightPx * 2 + strokeThinPx * 2
            showUpper && showLower -> toolRowHeightPx + rowHeightPx + strokeThinPx * 2
            showUpper -> toolRowHeightPx + strokeThinPx
            showLower -> rowHeightPx + strokeThinPx
            else -> dp(28) + strokeThinPx
        }
        val lp = layoutParams
        if (lp != null && lp.height != targetHeight) {
            lp.height = targetHeight
            layoutParams = lp
        }

        val targetOrientation = if (bothHidden) HORIZONTAL else VERTICAL
        if (sideChooserBtn.orientation != targetOrientation) {
            sideChooserBtn.orientation = targetOrientation
            val chooserLp = sideChooserBtn.layoutParams as LayoutParams
            val codeLp = sideChooserCodeText.layoutParams as LayoutParams
            val chevLp = sideChooserChevronText.layoutParams as LayoutParams
            if (bothHidden) {
                chooserLp.width = LayoutParams.WRAP_CONTENT
                chooserLp.setMargins(dp(4), dp(2), dp(6), dp(2))
                sideChooserBtn.setPadding(dp(10), dp(1), dp(10), dp(1))
                sideChooserCodeText.textSize = 12f
                sideChooserChevronText.textSize = 11f
                codeLp.width = LayoutParams.WRAP_CONTENT
                chevLp.width = LayoutParams.WRAP_CONTENT
                chevLp.topMargin = 0
                chevLp.marginStart = dp(6)
            } else {
                chooserLp.width = dp(56)
                chooserLp.setMargins(dp(3), dp(3), dp(4), dp(3))
                sideChooserBtn.setPadding(dp(2), dp(6), dp(2), dp(6))
                sideChooserCodeText.textSize = 15.5f
                sideChooserChevronText.textSize = 11f
                codeLp.width = LayoutParams.MATCH_PARENT
                chevLp.width = LayoutParams.MATCH_PARENT
                chevLp.topMargin = dp(3)
                chevLp.marginStart = 0
            }
            sideChooserBtn.layoutParams = chooserLp
            sideChooserCodeText.layoutParams = codeLp
            sideChooserChevronText.layoutParams = chevLp
        }
        requestLayout()
    }

    /** Keeps the pinned Spell cell immediately left of the KB chooser rail across all row visibility modes. */
    private fun placeSpellButton(voiceActive: Boolean, showUpper: Boolean, showLower: Boolean) {
        val visible = !voiceActive && showSpellButtonState
        setVis(spellBtn, if (visible) View.VISIBLE else View.GONE)
        val targetParent: LinearLayout
        val targetIndex: Int
        val targetLp: LayoutParams
        when {
            showUpper -> {
                targetParent = upperBand
                targetIndex = -1
                targetLp = LayoutParams(dp(52), toolTileHeightPx).apply {
                    marginStart = dp(2)
                    marginEnd = rowPadH
                }
                spellBtn.textSize = 13.5f
                spellBtn.setPadding(dp(3), 0, dp(3), 0)
            }
            showLower -> {
                targetParent = lowerBand
                targetIndex = -1
                targetLp = LayoutParams(dp(52), tileHeightPx).apply {
                    marginStart = dp(2)
                    marginEnd = rowPadH
                }
                spellBtn.textSize = 13.5f
                spellBtn.setPadding(dp(3), 0, dp(3), 0)
            }
            else -> {
                targetParent = bodyRow
                targetIndex = bodyRow.indexOfChild(sideChooserBtn).coerceAtLeast(0)
                targetLp = LayoutParams(LayoutParams.WRAP_CONTENT, dp(24)).apply {
                    marginStart = dp(4)
                    marginEnd = dp(2)
                }
                spellBtn.textSize = 12f
                spellBtn.setPadding(dp(8), 0, dp(8), 0)
            }
        }
        val currentParent = spellBtn.parent as? LinearLayout
        if (currentParent !== targetParent) {
            currentParent?.removeView(spellBtn)
            if (targetIndex in 0..targetParent.childCount) {
                targetParent.addView(spellBtn, targetIndex, targetLp)
            } else {
                targetParent.addView(spellBtn, targetLp)
            }
        } else {
            val lp = spellBtn.layoutParams as? LayoutParams
            if (lp == null || lp.width != targetLp.width || lp.height != targetLp.height ||
                lp.marginStart != targetLp.marginStart || lp.marginEnd != targetLp.marginEnd
            ) {
                spellBtn.layoutParams = targetLp
            }
        }
    }

    private fun applyLetterSizedTileWidths(viewportW: Int) {
        if (viewportW <= 0) return
        val visible = primaryToolViews.filter { it.visibility == VISIBLE }
        val count = visible.size
        val avail = (viewportW - rowPadH * 2 - gapPx * (count - 1)).coerceAtLeast(dp(240))
        val baseW = (avail / count).coerceAtLeast(dp(44))
        val rem = avail - baseW * count
        currentTileWidthPx = baseW

        visible.forEachIndexed { idx, v ->
            val targetW = baseW + if (idx < rem) 1 else 0
            val lp = v.layoutParams as LayoutParams
            val gap = if (idx == visible.lastIndex) 0 else gapPx
            if (lp.width != targetW || lp.marginEnd != gap) {
                lp.marginEnd = gap
                lp.width = targetW
                v.layoutParams = lp
            }
        }

        // Match Row 2 far-left ✕w width to Row 1's McP tile directly above it.
        val delLp = delWordBtn.layoutParams as LayoutParams
        val firstTileW = baseW + if (rem > 0) 1 else 0
        if (delLp.width != firstTileW) {
            delLp.width = firstTileW
            delWordBtn.layoutParams = delLp
        }

        for (btn in listOf(delBeforeBtn, delAfterBtn, jumpEndBtn)) {
            val lp = btn.layoutParams as LayoutParams
            if (lp.width != baseW) {
                lp.width = baseW
                btn.layoutParams = lp
            }
        }
    }

    fun renderUtilityControls(
        cursorWord: TextEditPlanner.CursorWordContext?,
        editing: EditingRowState,
        navActive: Boolean = false,
        showNavButton: Boolean = true,
    ) {
        val wordStateKey = when {
            cursorWord == null -> WORD_NONE
            cursorWord.isInsideWord -> WORD_INSIDE
            cursorWord.isAtWordStart -> WORD_START
            else -> WORD_END
        }
        if (editing != lastEditingState) {
            lastEditingState = editing
            editButtons.forEach { (command, button) ->
                button.isEnabled = editing.enabled(command)
                button.alpha = if (button.isEnabled) 1f else 0.36f
            }
            delWordBtn.isEnabled = editing.canDeleteWord
            delWordBtn.alpha = if (delWordBtn.isEnabled) 1f else 0.36f
        }
        val wordChanged = wordStateKey != lastWordStateKey
        val navChanged = navActive != lastNavActive
        lastWordStateKey = wordStateKey
        lastNavActive = navActive
        if (showNavButton != lastShowNavButton) {
            lastShowNavButton = showNavButton
            setVis(navBtn, if (showNavButton) VISIBLE else GONE)
        }

        if (navChanged) {
            styleChip(
                navBtn,
                navBg,
                if (navActive) accentColor else btnSurface,
                if (navActive) textOnAccent else textPrimary,
                bold = true,
                stroke = if (navActive) null else keyBorderColor,
            )
        }

        if (wordChanged) {
            val showMid = wordStateKey == WORD_INSIDE || wordStateKey == WORD_START
            setVis(midWordDiv, if (showMid) View.VISIBLE else View.GONE)
            setVis(delBeforeBtn, if (wordStateKey == WORD_INSIDE) View.VISIBLE else View.GONE)
            setVis(delAfterBtn, if (wordStateKey == WORD_INSIDE) View.VISIBLE else View.GONE)
            setVis(jumpEndBtn, if (showMid) View.VISIBLE else View.GONE)
        }
    }

    fun render(
        runtimeState: McPheeRuntimeHolder.RuntimeState,
        analysis: McPheeAnalysis?,
        backwardFix: McPheeBackwardFix?,
        fieldDisabledReason: String?,
        activeMcpheePanel: Boolean,
        activeAiPanel: Boolean,
        activeClipPanel: Boolean,
        activeLayoutChanger: Boolean,
        activeLayoutCode: String,
        showSpellButton: Boolean = false,
        spellModeActive: Boolean = false,
        transientNotice: String? = null,
        voiceSession: VoiceSessionSnapshot = VoiceSessionSnapshot(),
        hasLastDictation: Boolean = false,
        swipeAlternatives: List<String> = emptyList(),
        activeWord: String? = null,
        /** What is offered for [activeWord]. */
        wordRow: WordRow? = null,
        suggestionGeneration: Long = 0L,
        nextWordPredictions: List<String> = emptyList(),
        /** What was typed where Space or a mark has just written another word. */
        originalWord: String? = null,
        matchingPhrases: List<PhraseItem> = emptyList(),
        matchingSnippets: List<PersonalSnippet> = emptyList(),
        crossSpaceMerge: Triple<String, String, String>? = null,
        selectedWordForSynonyms: String? = null,
        /** Words in the Writer draft waiting for Apply Writer, or null when none waits (an empty draft is 0). */
        pendingWriterDraftWords: Int? = null,
        /** Original word -> rejected correction right after an autocorrect revert, for Keep / Prefer chips. */
        revertedAutoCorrect: Pair<String, String>? = null,
    ) {
        val voiceMode = VoiceDeckPlanner.mode(voiceSession, showSuggestionRowPref)
        val signature = RenderSignature(
            status = runtimeState.status,
            analysis = analysis,
            backwardFix = backwardFix,
            fieldDisabledReason = fieldDisabledReason,
            transientNotice = transientNotice,
            activeMcpheePanel = activeMcpheePanel,
            activeAiPanel = activeAiPanel,
            activeClipPanel = activeClipPanel,
            activeLayoutChanger = activeLayoutChanger,
            activeLayoutCode = activeLayoutCode,
            showSpellButton = showSpellButton,
            spellModeActive = spellModeActive,
            voiceSession = voiceSession,
            voiceMode = voiceMode,
            hasLastDictation = hasLastDictation,
            swipeAlternatives = swipeAlternatives,
            activeWord = activeWord,
            wordRow = wordRow,
            suggestionGeneration = suggestionGeneration,
            nextWordPredictions = nextWordPredictions,
            originalWord = originalWord,
            matchingPhrases = matchingPhrases,
            matchingSnippets = matchingSnippets,
            crossSpaceMerge = crossSpaceMerge,
            selectedWordForSynonyms = selectedWordForSynonyms,
            pendingWriterDraftWords = pendingWriterDraftWords,
            revertedAutoCorrect = revertedAutoCorrect,
        )
        if (signature == lastRenderSignature) return
        lastRenderSignature = signature
        runtimeStatus = runtimeState.status

        // 1. Style fixed primary Row 1 buttons + Right KB chooser rail + pinned Spell toggle
        if (showSpellButtonState != showSpellButton) {
            showSpellButtonState = showSpellButton
            applyRowVisibilityLayout()
        }
        renderFixedButtons(
            runtimeStatus = runtimeState.status,
            analysis = analysis,
            fieldDisabledReason = fieldDisabledReason,
            activeMcpheePanel = activeMcpheePanel,
            activeAiPanel = activeAiPanel,
            activeClipPanel = activeClipPanel,
            activeLayoutChanger = activeLayoutChanger,
            activeLayoutCode = activeLayoutCode,
            spellModeActive = spellModeActive,
            voiceListening = voiceSession.isCapturing,
        )

        val curActive = activeWord?.takeIf { it.isNotEmpty() }
        val wordChips = wordRow?.chips.orEmpty()

        // 2. Compute high-priority prediction count so unused Row 2 room fills cleanly with global fixes
        val predictionCount = when {
            fieldDisabledReason != null -> 0
            swipeAlternatives.isNotEmpty() -> swipeAlternatives.size.coerceAtMost(4)
            curActive != null -> {
                var c = wordChips.count { it !is WordChip.Capital } + if (wordRow?.touched != null) 1 else 0
                if (crossSpaceMerge != null) c++
                c += matchingSnippets.size.coerceAtMost(2)
                c += matchingPhrases.size.coerceAtMost(2)
                c
            }
            !selectedWordForSynonyms.isNullOrBlank() -> 1
            else -> (nextWordPredictions.size + if (originalWord != null) 1 else 0).coerceAtMost(3)
        }

        val urgentNoticeActive = transientNotice != null || runtimeState.status == McPheeRuntimeHolder.Status.ERROR

        val waitingChips = listOf(voiceMode == VoiceDeckMode.CHIP, pendingWriterDraftWords != null).count { it }
        val globalPlan = UnifiedToolAreaPlanner.planGlobalCorrectionFill(
            predictionChipCount = predictionCount + waitingChips,
            backwardFix = backwardFix,
            analysis = analysis,
            urgentNoticeActive = urgentNoticeActive,
            fieldDisabled = fieldDisabledReason != null,
        )

        // 3. Populate Row 2 (overflow global corrections on LEFT, best predictions on FAR RIGHT)
        val scrollKey = Triple(curActive, swipeAlternatives.firstOrNull(), transientNotice)
        val shouldResetScroll = scrollKey != lastScrollKey
        lastScrollKey = scrollKey

        val chips = ArrayList<LowerChip>()
        var floating: LowerChip? = null

        fun bindLower(
            label: String,
            bgColor: Int,
            fgColor: Int,
            bold: Boolean = false,
            highlighted: Boolean = false,
            strokeColor: Int? = null,
            padH: Int = dp(12),
            compact: Boolean = false,
            onClick: (() -> Unit)? = null,
        ) {
            chips += LowerChip(label, bgColor, fgColor, padH, bold, highlighted, strokeColor, compact, onClick = onClick)
        }

        fun bindDictationChip() {
            if (voiceMode != VoiceDeckMode.CHIP) return
            bindLower(
                label = VoiceDeckPlanner.chipLabel(voiceSession),
                bgColor = swipeCandidateBg,
                fgColor = accentColor,
                bold = true,
                highlighted = true,
            ) {
                listener?.onShowVoiceDeck()
            }
        }

        /** Nothing else leads back to a draft that waits, so it stays beside whatever the word at the caret brings. */
        fun bindWriterDraftChip() {
            if (pendingWriterDraftWords == null) return
            bindLower(
                label = "Apply Writer (${pendingWriterDraftWords}w)",
                bgColor = swipeCandidateBg,
                fgColor = accentColor,
                bold = true,
                highlighted = true,
            ) {
                listener?.onApplyPendingWriterDraft()
            }
        }

        val showVoiceBanner = voiceMode == VoiceDeckMode.DECK
        if (voiceBannerActiveForVisibility != showVoiceBanner) {
            voiceBannerActiveForVisibility = showVoiceBanner
            applyRowVisibilityLayout()
        }
        setVis(delWordBtn, if (showVoiceBanner) View.GONE else View.VISIBLE)
        setVis(lowerLeftDiv, if (showVoiceBanner) View.GONE else View.VISIBLE)
        setVis(lowerChipScroll, if (showVoiceBanner) View.GONE else View.VISIBLE)
        if (transientNotice != null) noticeText.text = transientNotice
        setVis(noticeText, if (showVoiceBanner || transientNotice == null) View.GONE else View.VISIBLE)

        if (showVoiceBanner) {
            renderVoiceDeck(voiceSession, hasLastDictation, transientNotice)
        } else if (fieldDisabledReason != null) {
            bindDictationChip()
            bindWriterDraftChip()
            bindLower(fieldDisabledReason, btnSurface, textSecondary, bold = false, strokeColor = null)
        } else {
            bindDictationChip()
            if (transientNotice == null && runtimeState.status == McPheeRuntimeHolder.Status.ERROR) {
                bindLower(
                    label = runtimeState.errorMessage?.take(34) ?: "McPhee init error (tap Retry)",
                    bgColor = misspelledBg,
                    fgColor = errColor,
                    bold = false,
                    strokeColor = errColor,
                ) {
                    listener?.onRetryMcpheeInit()
                }
            }

            // Post-revert quick style actions: protect exact form or prefer over the rejected correction.
            if (revertedAutoCorrect != null && transientNotice == null) {
                val (origWord, rejectedWord) = revertedAutoCorrect
                bindLower(
                    label = "Keep \"$origWord\"",
                    bgColor = unknownBg,
                    fgColor = textPrimary,
                    bold = true,
                    strokeColor = accentColor,
                ) {
                    listener?.onKeepRevertedWord(origWord)
                }
                if (!origWord.equals(rejectedWord, ignoreCase = true) && rejectedWord.isNotBlank()) {
                    bindLower(
                        label = "Prefer \"$origWord\" over \"$rejectedWord\"",
                        bgColor = cultureBg,
                        fgColor = textPrimary,
                        bold = false,
                        strokeColor = keyBorderColor,
                    ) {
                        listener?.onPreferRevertedWord(origWord, rejectedWord)
                    }
                }
            }

            // Priority 2 (LEFT side): global corrections fill unused room first so they sit to the
            // left while Priority 1 predictions stay anchored on the far right under right thumb.
            globalPlan.lowerOverflowFix?.let { bf ->
                bindLower(
                    label = "${bf.from.take(10)}\u2192${bf.to.take(12)}",
                    bgColor = swipeCandidateBg,
                    fgColor = textPrimary,
                    bold = true,
                    highlighted = true,
                ) {
                    listener?.onApplyBackwardFix()
                }
            }
            for (iss in globalPlan.lowerOverflowIssues) {
                bindLower(
                    label = compactIssueLabel(iss),
                    bgColor = issueBgColor(iss.category),
                    fgColor = textPrimary,
                    bold = iss.category == McPheeIssueCategory.SPELLING,
                    strokeColor = keyBorderColor,
                ) {
                    listener?.onIssueChipClicked(iss)
                }
            }

            bindWriterDraftChip()

            // Priority 1 (FAR RIGHT under right thumb): predicted continuations & active-word chips.
            val boundGen = suggestionGeneration
            if (swipeAlternatives.isNotEmpty()) {
                val alts = swipeAlternatives.take(4)
                for (i in alts.indices.reversed()) {
                    val alt = alts[i]
                    bindLower(
                        label = alt,
                        bgColor = swipeCandidateBg,
                        fgColor = textPrimary,
                        bold = (i == 0),
                        highlighted = (i == 0),
                        strokeColor = if (i != 0) keyBorderColor else null,
                    ) {
                        listener?.onSwipeAlternativeClicked(alt, boundGen)
                    }
                }
            } else if (curActive != null) {
                for (snippet in matchingSnippets.take(2)) {
                    val icon = if (snippet.isPrivate) "\uD83D\uDD12 " else "\u21b3 "
                    bindLower(
                        label = icon + snippet.chipDisplayLabel(),
                        bgColor = swipeCandidateBg,
                        fgColor = textPrimary,
                        bold = snippet.pinned,
                        strokeColor = accentColor,
                    ) {
                        listener?.onPersonalSnippetClicked(snippet, boundGen)
                    }
                }
                for (phrase in matchingPhrases.take(2)) {
                    bindLower(
                        label = "\u21b3 ${phrase.preview(20)}",
                        bgColor = swipeCandidateBg,
                        fgColor = textPrimary,
                        strokeColor = accentColor,
                    ) {
                        listener?.onPhraseShortcutClicked(phrase, boundGen)
                    }
                }
                if (crossSpaceMerge != null) {
                    val (prevWord, currentWord, merged) = crossSpaceMerge
                    bindLower(
                        label = "\u2192 $merged",
                        bgColor = swipeCandidateBg,
                        fgColor = textPrimary,
                        bold = true,
                        highlighted = true,
                    ) {
                        listener?.onCrossSpaceMergeClicked(prevWord, currentWord, merged, boundGen)
                    }
                }
                fun chipOf(sug: TapSuggestion): LowerChip {
                    // The word that Space writes is filled, as the Enter key and an open tool are: what is in effect.
                    // Where Space leaves the letters, no word is told from the others.
                    val isWritten = sug.autoCommit
                    return LowerChip(
                        label = sug.label,
                        bgColor = if (isWritten) accentColor else btnSurface,
                        fgColor = if (isWritten) textOnAccent else textPrimary,
                        bold = isWritten,
                        strokeColor = if (isWritten) null else keyBorderColor,
                        padH = null,
                        onLongClick = { listener?.onLongPressSuggestionWord(sug.word) },
                        onClick = { listener?.onActiveSuggestionClicked(sug, boundGen) },
                    )
                }
                floating = wordRow?.touched?.let(::chipOf)
                for (chip in wordChips.asReversed()) {
                    when (chip) {
                        is WordChip.Word -> chips += chipOf(chip.suggestion)
                        is WordChip.Save -> bindLower(
                            label = "+ ${chip.letters}",
                            bgColor = unknownBg,
                            fgColor = textPrimary,
                            strokeColor = keyBorderColor,
                        ) {
                            listener?.onAddActiveWordToDict(chip.letters, boundGen)
                        }
                        is WordChip.Capital -> bindLower(
                            label = chip.label,
                            bgColor = capsBg,
                            fgColor = textPrimary,
                            bold = true,
                            strokeColor = keyBorderColor,
                            padH = dp(10),
                            compact = true,
                        ) {
                            listener?.onCapitalizeActiveWord(chip.letters, boundGen)
                        }
                    }
                }
            } else if (!selectedWordForSynonyms.isNullOrBlank()) {
                bindLower(
                    label = "Synonyms: $selectedWordForSynonyms",
                    bgColor = swipeCandidateBg,
                    fgColor = textPrimary,
                    bold = true,
                    highlighted = true,
                ) {
                    listener?.onOpenSynonymsForWord(selectedWordForSynonyms)
                }
            } else {
                if (originalWord != null) {
                    bindLower(
                        label = "\u21b6 $originalWord",
                        bgColor = btnSurface,
                        fgColor = textPrimary,
                        strokeColor = keyBorderColor,
                        compact = true,
                    ) {
                        listener?.onOriginalWordClicked()
                    }
                }
                val preds = nextWordPredictions.take(if (originalWord == null) 3 else 2)
                for (i in preds.indices.reversed()) {
                    val nextWord = preds[i]
                    bindLower(
                        label = nextWord,
                        bgColor = btnSurface,
                        fgColor = textPrimary,
                        bold = (i == 0),
                        strokeColor = keyBorderColor,
                    ) {
                        listener?.onNextWordClicked(nextWord, boundGen)
                    }
                }
            }
        }

        lowerChips = chips
        floatingChip = floating
        floatsAmong = wordChips.size
        placeLowerChips(lowerChipScroll.width)
        currentFeedbackGeneration = suggestionGeneration
        currentFeedbackActiveWord = curActive
        currentFeedbackIssueCount = analysis?.issues?.size ?: 0
        currentFeedbackDisabled = fieldDisabledReason != null
        pendingFeedbackReport = true
        if (shouldResetScroll) {
            pendingScrollToRight = true
            lowerChipScroll.requestLayout()
            lowerChipScroll.post {
                if (pendingScrollToRight) {
                    pendingScrollToRight = false
                    val targetX = (lowerChipRow.width - lowerChipScroll.width).coerceAtLeast(0)
                    lowerChipScroll.scrollTo(targetX, 0)
                }
                if (pendingFeedbackReport) {
                    emitRenderedFeedbackIfChanged()
                }
            }
        } else {
            lowerChipScroll.post {
                if (pendingFeedbackReport) {
                    emitRenderedFeedbackIfChanged()
                }
            }
        }
    }

    private fun emitRenderedFeedbackIfChanged() {
        pendingFeedbackReport = false
        if (currentFeedbackDisabled) return
        val lowerViewport = lowerChipScroll.width
        val lowerScrollX = lowerChipScroll.scrollX
        val minVisPx = dp(4)

        val allLower = ArrayList<String>(currentLowerUsed)
        val visibleLower = ArrayList<String>(currentLowerUsed)
        for (i in 0 until currentLowerUsed) {
            val v = lowerPool[i].view
            val label = v.text?.toString()?.takeIf { it.isNotEmpty() } ?: continue
            allLower.add(label)
            if (lowerViewport <= 0 || (v.right > lowerScrollX + minVisPx && v.left < lowerScrollX + lowerViewport - minVisPx)) {
                visibleLower.add(label)
            }
        }

        if (allLower.isEmpty() && currentFeedbackIssueCount == 0) return

        val key = "$currentFeedbackGeneration|${currentFeedbackActiveWord.orEmpty()}|$currentFeedbackIssueCount|${visibleLower.joinToString(",")}"
        if (key == lastReportedFeedbackKey) return
        lastReportedFeedbackKey = key

        listener?.onFeedbackRendered(
            RenderedFeedbackSnapshot(
                inputGeneration = currentFeedbackGeneration,
                activeWord = currentFeedbackActiveWord,
                allLowerChips = allLower,
                visibleLowerChips = visibleLower,
                visibleUpperChips = emptyList(),
                issueCount = currentFeedbackIssueCount,
                lowerViewportPx = lowerViewport,
                renderedMonoMs = SystemClock.uptimeMillis(),
            ),
        )
    }

    private fun renderFixedButtons(
        runtimeStatus: McPheeRuntimeHolder.Status,
        analysis: McPheeAnalysis?,
        fieldDisabledReason: String?,
        activeMcpheePanel: Boolean,
        activeAiPanel: Boolean,
        activeClipPanel: Boolean,
        activeLayoutChanger: Boolean,
        activeLayoutCode: String,
        spellModeActive: Boolean,
        voiceListening: Boolean,
    ) {
        val issueCount = analysis?.issues?.size ?: 0
        when {
            runtimeStatus == McPheeRuntimeHolder.Status.ERROR -> {
                statusBtn.text = "Retry"
                styleChip(statusBtn, statusBg, misspelledBg, errColor, bold = true, stroke = errColor)
            }
            fieldDisabledReason != null -> {
                statusBtn.text = "McP"
                styleChip(statusBtn, statusBg, btnSurface, textSecondary, bold = false, stroke = keyBorderColor)
            }
            activeMcpheePanel -> {
                statusBtn.text = if (issueCount > 0) "McP $issueCount" else "McP"
                styleChip(statusBtn, statusBg, accentColor, textOnAccent, bold = true, stroke = null)
            }
            issueCount > 0 -> {
                statusBtn.text = "! $issueCount"
                val hasSpelling = analysis?.issues?.any {
                    it.category == McPheeIssueCategory.SPELLING || it.category == McPheeIssueCategory.GRAMMAR
                } == true
                styleChip(
                    statusBtn,
                    statusBg,
                    if (hasSpelling) misspelledBg else cultureBg,
                    if (hasSpelling) errColor else textPrimary,
                    bold = true,
                    stroke = if (hasSpelling) errColor else keyBorderColor,
                )
            }
            // Green says that every check passed.
            runtimeStatus == McPheeRuntimeHolder.Status.READY && analysis?.grammarFailure == null -> {
                statusBtn.text = "McP"
                styleChip(statusBtn, statusBg, btnSurface, okColor, bold = true, stroke = keyBorderColor)
            }
            else -> {
                statusBtn.text = "McP"
                styleChip(statusBtn, statusBg, btnSurface, textSecondary, bold = false, stroke = keyBorderColor)
            }
        }

        styleChip(writerBtn, writerBg, btnSurface, textPrimary, bold = true, stroke = keyBorderColor)
        styleChip(
            aiBtn,
            aiBg,
            if (activeAiPanel) accentColor else btnSurface,
            if (activeAiPanel) textOnAccent else textPrimary,
            bold = true,
            stroke = if (activeAiPanel) null else keyBorderColor,
        )
        styleChip(
            clipBtn,
            clipBg,
            if (activeClipPanel) accentColor else btnSurface,
            if (activeClipPanel) textOnAccent else textPrimary,
            bold = true,
            stroke = if (activeClipPanel) null else keyBorderColor,
        )

        micBg.setColor(if (voiceListening) errColor else btnSurface)
        micBg.setStroke(if (voiceListening) 0 else strokeThinPx, if (voiceListening) 0 else keyBorderColor)
        ImageViewCompat.setImageTintList(
            micBtn,
            ColorStateList.valueOf(if (voiceListening) textOnAccent else textPrimary),
        )

        spellBtn.isSelected = spellModeActive
        spellBtn.contentDescription = if (spellModeActive) "Literal word active" else "Literal word"
        styleChip(
            spellBtn,
            spellBg,
            if (spellModeActive) accentColor else specialSurface,
            if (spellModeActive) textOnAccent else textPrimary,
            bold = true,
            stroke = if (spellModeActive) null else keyBorderColor,
        )

        sideChooserCodeText.text = activeLayoutCode
        sideChooserChevronText.text = if (activeLayoutChanger) "KB \u25b4" else "KB \u25be"
        if (activeLayoutChanger) {
            sideChooserBg.setColor(accentColor)
            sideChooserBg.setStroke(0, 0)
            sideChooserCodeText.setTextColor(textOnAccent)
            sideChooserChevronText.setTextColor(textOnAccent)
        } else {
            sideChooserBg.setColor(specialSurface)
            sideChooserBg.setStroke(strokeThinPx, keyBorderColor)
            sideChooserCodeText.setTextColor(textPrimary)
            sideChooserChevronText.setTextColor(textSecondary)
        }
    }

    private fun compactIssueLabel(iss: McPheeIssue): String {
        val fix = iss.bestFix?.to ?: iss.suggestions.firstOrNull()?.to
        val orig = iss.shownAs.take(12)
        return when {
            !fix.isNullOrBlank() && fix != orig -> "$orig\u2192${fix.take(12)}"
            iss.category == McPheeIssueCategory.ECHO -> "repeat: $orig"
            else -> orig.ifEmpty { iss.category.name.lowercase(Locale.US) }
        }
    }

    private fun issueBgColor(category: McPheeIssueCategory): Int = when (category) {
        McPheeIssueCategory.SPELLING -> misspelledBg
        McPheeIssueCategory.UNKNOWN_WORD -> unknownBg
        McPheeIssueCategory.GRAMMAR, McPheeIssueCategory.STYLE, McPheeIssueCategory.CULTURE, McPheeIssueCategory.PUNCTUATION -> cultureBg
        McPheeIssueCategory.DOUBLE_SPACE -> doubleSpaceBg
        McPheeIssueCategory.ECHO -> echoBg
        McPheeIssueCategory.OBSCURE_REPEAT -> obscureBg
        McPheeIssueCategory.CAPITALIZATION, McPheeIssueCategory.CAPS_STYLE -> capsBg
        McPheeIssueCategory.OTHER -> btnSurface
    }

    private fun createLowerSlot() {
        val bg = makeDrawable()
        val tv = TextView(context).apply {
            textSize = 15.5f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = bg
            visibility = View.GONE
        }
        val slot = PooledSlot(tv, bg)
        tv.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> slot.downGen = slot.bindGen
                MotionEvent.ACTION_CANCEL -> slot.downGen = -2
            }
            false
        }
        tv.setOnClickListener {
            val down = slot.downGen
            slot.downGen = -1
            if (down == -1 || down == slot.bindGen) slot.onClick?.invoke()
        }
        tv.setOnLongClickListener {
            val down = slot.downGen
            if (down != -1 && down != slot.bindGen) return@setOnLongClickListener false
            val cb = slot.onLongClick ?: return@setOnLongClickListener false
            slot.downGen = -2
            cb()
            true
        }
        lowerPool.add(slot)
        lowerChipRow.addView(tv, LayoutParams(LayoutParams.WRAP_CONTENT, tileHeightPx))
    }

    /** Draws the [lowerChips], of which [width] pixels are to be seen, with the [floatingChip] among them. */
    private fun placeLowerChips(width: Int) {
        lowerChipsWidth = width
        val free = width - lowerChipRow.paddingLeft - lowerChipRow.paddingRight
        val floating = floatingChip
        val all = lowerChips + listOfNotNull(floating)
        val labels = all.associateWith { ceil(Layout.getDesiredWidth(it.label, chipPaints.getValue(it.bold))).toInt() }
        val words = all.count { it.padH == null }
        val wordPad = if (words == 0) 0 else UnifiedToolAreaPlanner.wordPadding(
            free, taken = all.sumOf { labels.getValue(it) + 2 * (it.padH ?: 0) } + (all.size - 1) * chipGapPx, words,
            narrowest = dp(8), widest = dp(12),
        )
        fun padOf(chip: LowerChip) = chip.padH ?: wordPad
        fun widthOf(chip: LowerChip) = labels.getValue(chip) + 2 * padOf(chip)
        val shown = if (floating == null) {
            lowerChips
        } else {
            val behind = lowerChips.takeLast(floatsAmong).asReversed().map(::widthOf)
            val at = lowerChips.size - UnifiedToolAreaPlanner.chipsBefore(widthOf(floating), behind, chipGapPx, free)
            lowerChips.take(at) + floating + lowerChips.drop(at)
        }
        currentLowerUsed = shown.size
        while (lowerPool.size < shown.size) createLowerSlot()
        // A few chips share the room that they leave; more of them stand at the right end. None is cut: the row can be scrolled.
        val sharesRoom = shown.size <= 3
        shown.forEachIndexed { i, chip ->
            val slot = lowerPool[i]
            drawChip(slot, chip, padOf(chip))
            val lp = slot.view.layoutParams as LayoutParams
            val weight = if (sharesRoom && !chip.compact) 1f else 0f
            val gap = if (i == shown.lastIndex) 0 else chipGapPx
            if (lp.weight != weight || lp.marginEnd != gap) {
                lp.weight = weight
                lp.marginEnd = gap
                slot.view.layoutParams = lp
            }
        }
        for (slot in lowerPool.drop(shown.size)) {
            slot.bindGen++
            slot.downGen = -2
            slot.onClick = null
            slot.onLongClick = null
            slot.view.cancelLongPress()
            slot.view.isPressed = false
            setVis(slot.view, View.GONE)
        }
    }

    private fun drawChip(slot: PooledSlot, chip: LowerChip, padH: Int) {
        val tv = slot.view
        val changedChip = tv.text?.toString() != chip.label || slot.onClick !== chip.onClick || slot.onLongClick !== chip.onLongClick
        if (changedChip) {
            slot.bindGen++
            if (tv.isPressed || slot.downGen >= 0) {
                slot.downGen = -2
                tv.cancelLongPress()
                tv.isPressed = false
            }
        }
        tv.setPadding(padH, 0, padH, 0)
        if (tv.text?.toString() != chip.label) tv.text = chip.label
        if (slot.isBold != chip.bold) {
            slot.isBold = chip.bold
            tv.typeface = if (chip.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        if (slot.lastFgColor != chip.fgColor) {
            slot.lastFgColor = chip.fgColor
            tv.setTextColor(chip.fgColor)
        }
        val targetStrokeW = when {
            chip.highlighted -> strokeHighlightPx
            chip.strokeColor != null -> strokeThinPx
            else -> 0
        }
        val targetStrokeC = if (chip.highlighted) accentColor else chip.strokeColor ?: 0
        if (slot.lastBgColor != chip.bgColor) {
            slot.lastBgColor = chip.bgColor
            slot.bg.setColor(chip.bgColor)
        }
        if (slot.lastStrokeWidth != targetStrokeW || slot.lastStrokeColor != targetStrokeC) {
            slot.lastStrokeWidth = targetStrokeW
            slot.lastStrokeColor = targetStrokeC
            slot.bg.setStroke(targetStrokeW, targetStrokeC)
        }
        slot.onClick = chip.onClick
        slot.onLongClick = chip.onLongClick
        tv.isClickable = chip.onClick != null
        tv.isLongClickable = chip.onLongClick != null
        setVis(tv, View.VISIBLE)
    }

    private fun makeTileBtn(
        label: String,
        bg: GradientDrawable,
        fgColor: Int,
        textSp: Float,
        bold: Boolean,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = label
        textSize = textSp
        setTextColor(fgColor)
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(3), 0, dp(3), 0)
        background = bg
        setOnClickListener { onClick() }
    }

    /** The status line gives way to a notice, which has no other place while the deck covers the rows. */
    private fun renderVoiceDeck(session: VoiceSessionSnapshot, hasLastDictation: Boolean, notice: String?) {
        val showNotice = notice != null
        voiceStatusText.text = notice ?: VoiceDeckPlanner.statusLine(session, System.currentTimeMillis())
        voiceStatusText.maxLines = if (showNotice) 2 else 1
        voiceStatusText.setBackgroundColor(if (showNotice) misspelledBg else bgStrip)
        val stateColor = when (session.state) {
            VoiceSessionState.LISTENING, VoiceSessionState.INTERRUPTED -> errColor
            VoiceSessionState.STARTING, VoiceSessionState.REARMING, VoiceSessionState.FINISHING -> accentColor
            VoiceSessionState.PAUSED, VoiceSessionState.IDLE -> textSecondary
        }
        voiceStatusText.setTextColor(if (showNotice) errColor else stateColor)

        if (!session.hasAnyText) {
            voiceTranscriptView.text = if (session.isCapturing) "Listening stays on until Insert, Pause or Cancel" else ""
            voiceTranscriptView.setTextColor(textSecondary)
        } else {
            val transcript = VoiceDeckPlanner.transcript(session)
            val shown = SpannableString(transcript.text)
            for (range in transcript.unconfirmed) {
                for (mark in listOf(UnderlineSpan(), ForegroundColorSpan(textSecondary))) {
                    shown.setSpan(mark, range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            voiceTranscriptView.setTextColor(textPrimary)
            voiceTranscriptView.text = shown
        }
        voiceTranscriptView.requestLayout()
        voiceTranscriptView.post {
            val l = voiceTranscriptView.layout ?: return@post
            val visibleH = (voiceTranscriptView.height - voiceTranscriptView.paddingTop - voiceTranscriptView.paddingBottom).coerceAtLeast(1)
            val overflow = (l.height - visibleH).coerceAtLeast(0)
            voiceTranscriptView.scrollTo(0, overflow)
        }

        voiceBackButton = VoiceDeckPlanner.backButton(session, hasLastDictation)
        val canGoBack = voiceBackButton != VoiceBackButton.NONE
        voiceUndoBtn.text = voiceBackButton.label
        voiceUndoBtn.contentDescription = voiceBackButton.description
        voiceUndoBtn.isEnabled = canGoBack
        voiceUndoBtn.alpha = if (canGoBack) 1f else 0.36f

        val isPausedOrErr = session.state == VoiceSessionState.PAUSED || session.state == VoiceSessionState.INTERRUPTED
        voicePauseBtn.text = if (isPausedOrErr) "Resume" else "Pause"
        styleChip(
            voicePauseBtn,
            voicePauseBg,
            if (isPausedOrErr) swipeCandidateBg else btnSurface,
            if (isPausedOrErr) accentColor else textPrimary,
            bold = true,
            stroke = if (isPausedOrErr) accentColor else keyBorderColor,
        )

        val canInsert = session.hasAnyText || session.isCapturing
        voiceInsertBtn.text = if (session.targetChanged) "Insert here" else "\u2713 Insert"
        voiceInsertBtn.isEnabled = canInsert
        voiceInsertBtn.alpha = if (canInsert) 1f else 0.42f
        styleChip(
            voiceInsertBtn,
            voiceInsertBg,
            if (canInsert) accentColor else specialSurface,
            if (canInsert) textOnAccent else textSecondary,
            bold = true,
            stroke = null,
        )
    }

    private fun makeVerticalDivider(heightPx: Int): View = View(context).apply {
        setBackgroundColor(keyBorderColor)
        alpha = 0.55f
        layoutParams = LayoutParams(strokeThinPx, heightPx).apply {
            marginStart = dp(6)
            marginEnd = dp(6)
        }
    }

    private fun setVis(v: View, target: Int) {
        if (v.visibility != target) v.visibility = target
    }

    private fun styleChip(
        tv: TextView,
        bg: GradientDrawable,
        fillColor: Int,
        fgColor: Int,
        bold: Boolean,
        stroke: Int?,
    ) {
        bg.setColor(fillColor)
        if (stroke != null) bg.setStroke(strokeThinPx, stroke) else bg.setStroke(0, 0)
        if (tv.currentTextColor != fgColor) tv.setTextColor(fgColor)
        val tf = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        if (tv.typeface != tf) tv.typeface = tf
    }

    private fun makeDrawable(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = cornerPx
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    private fun dp(v: Float): Int = (v * density).toInt()

    companion object {
        private const val WORD_NONE = 0
        private const val WORD_START = 1
        private const val WORD_INSIDE = 2
        private const val WORD_END = 3
    }
}
