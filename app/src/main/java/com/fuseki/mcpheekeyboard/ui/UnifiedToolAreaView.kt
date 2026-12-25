package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.method.ScrollingMovementMethod
import android.text.style.ForegroundColorSpan
import android.view.Gravity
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
import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot
import com.fuseki.mcpheekeyboard.voice.VoiceSessionState
import java.util.Locale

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
     * Suppresses raw `+ <gibberish>` and `↑X` capitalize chips when typing on a merged-key layout
     * that already has exact merged-key dictionary readings (e.g. `oehdoae` -> `keyboard`).
     * On unmerged layouts (`isMergedExact` always false) or genuinely OOV words with no exact
     * merged-key match, raw unknown chips remain visible.
     */
    fun shouldShowRawUnknownChips(
        activeWordIsUnknown: Boolean,
        activeSuggestions: List<TapSuggestion>,
    ): Boolean = activeWordIsUnknown && activeSuggestions.none { it.isMergedExact }

    /**
     * Chooses tighter horizontal chip padding when 4 long suggestions would otherwise clip off
     * the lower-band viewport.
     */
    fun suggestionChipPadHDp(activeSuggestions: List<TapSuggestion>): Int {
        val totalChars = activeSuggestions.sumOf { it.word.length }
        return when {
            activeSuggestions.size >= 4 && totalChars >= 26 -> 8
            activeSuggestions.size >= 3 && totalChars >= 24 -> 9
            else -> 12
        }
    }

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
        fun onDismissTransientNotice()
        fun onToggleLayoutChanger()
        fun onQuickSwapPreviousLayout()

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
        fun onKeepRevertedWord(word: String) {}
        fun onPreferRevertedWord(preferred: String, overWord: String) {}
        fun onLongPressSuggestionWord(word: String) {}
        fun onFeedbackRendered(snapshot: RenderedFeedbackSnapshot) {}
    }

    var listener: Listener? = null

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
    private val gapPx = dp(4)
    private val rowPadH = dp(4)

    private val editHeightPx = dp(40)
    private val editButtons: Map<EditCommand, TextView>
    private var lastEditingState: EditingRowState? = null

    private val upperToolScroll: HorizontalScrollView
    private val upperToolRow: LinearLayout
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
    private val lowerChipScroll: HorizontalScrollView
    private val lowerChipRow: LinearLayout
    private val voiceDeck: LinearLayout
    private val voiceStatusText: TextView
    private val voiceTranscriptView: TextView
    private val voiceCancelBtn: TextView
    private val voiceUndoBtn: TextView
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

    private var runtimeStatus: McPheeRuntimeHolder.Status = McPheeRuntimeHolder.Status.IDLE
    private var lastScrollKey: Pair<String?, String?>? = null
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
    private var hasActiveWordForDelete: Boolean = false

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
        val voiceSession: VoiceSessionSnapshot,
        val swipeAlternatives: List<String>,
        val activeSuggestions: List<TapSuggestion>,
        val activeWord: String?,
        val activeWordIsUnknown: Boolean,
        val suggestionGeneration: Long,
        val nextWordPredictions: List<String>,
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

        val bodyRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addView(bodyRow, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // Left/Main shared workspace (2 tall letter-sized rows, each independently toggleable)
        mainColumn = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        bodyRow.addView(mainColumn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        // --- Row 1 (64dp): primary tools + scrollable cursor controls ---
        upperToolRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(rowPadH, dp(3), rowPadH, dp(3))
        }
        upperToolScroll = object : HorizontalScrollView(context) {
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                if (w > 0 && w != oldw) {
                    applyLetterSizedTileWidths(w)
                }
            }
        }.apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(upperToolRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        mainColumn.addView(upperToolScroll, LayoutParams(LayoutParams.MATCH_PARENT, rowHeightPx))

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
            upperToolRow.addView(view, LayoutParams(currentTileWidthPx, tileHeightPx))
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
            LayoutParams(currentTileWidthPx, tileHeightPx).apply { marginEnd = gapPx },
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
            LayoutParams(currentTileWidthPx, tileHeightPx).apply { marginEnd = gapPx },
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
            LayoutParams(currentTileWidthPx, tileHeightPx),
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

        lowerChipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(dp(4), 0, dp(4), 0)
        }
        lowerChipScroll = object : HorizontalScrollView(context) {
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
            text = "\u25cf Listening"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(errColor)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(6), dp(2), dp(6), 0)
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
            text = "Listening\u2026"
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
            contentDescription = "Discard voice dictation without inserting"
            setPadding(dp(8), 0, dp(8), 0)
        }
        voiceUndoBg = makeDrawable().apply {
            setColor(btnSurface)
            setStroke(strokeThinPx, keyBorderColor)
        }
        voiceUndoBtn = makeTileBtn("Undo", voiceUndoBg, textPrimary, textSp = 13f, bold = true) {
            listener?.onUndoVoiceSegment()
        }.apply {
            contentDescription = "Remove last dictated segment"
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
            addView(voiceStatusText, LayoutParams(LayoutParams.MATCH_PARENT, dp(20)))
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

        repeat(8) { createPooledSlot(lowerPool, lowerChipRow, tileHeightPx, 15.5f) }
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
        setVis(upperToolScroll, if (showUpper) View.VISIBLE else View.GONE)
        setVis(lowerBand, if (showLower) View.VISIBLE else View.GONE)
        setVis(midDivider, if (showUpper && showLower) View.VISIBLE else View.GONE)
        val bothHidden = !voiceActive && !showUpper && !showLower
        setVis(sideDivider, if (bothHidden) View.GONE else View.VISIBLE)

        val targetHeight = editHeightPx + when {
            voiceActive -> rowHeightPx * 2 + strokeThinPx * 2
            showUpper && showLower -> rowHeightPx * 2 + strokeThinPx * 2
            showUpper || showLower -> rowHeightPx + strokeThinPx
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
        }
        val wordChanged = wordStateKey != lastWordStateKey
        val navChanged = navActive != lastNavActive
        lastWordStateKey = wordStateKey
        lastNavActive = navActive
        if (showNavButton != lastShowNavButton) {
            lastShowNavButton = showNavButton
            setVis(navBtn, if (showNavButton) VISIBLE else GONE)
            applyLetterSizedTileWidths(upperToolScroll.width)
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
            updateDelWordEnabledState()
            val showMid = wordStateKey == WORD_INSIDE || wordStateKey == WORD_START
            setVis(midWordDiv, if (showMid) View.VISIBLE else View.GONE)
            setVis(delBeforeBtn, if (wordStateKey == WORD_INSIDE) View.VISIBLE else View.GONE)
            setVis(delAfterBtn, if (wordStateKey == WORD_INSIDE) View.VISIBLE else View.GONE)
            setVis(jumpEndBtn, if (showMid) View.VISIBLE else View.GONE)
        }
    }

    private fun updateDelWordEnabledState() {
        val enabled = lastWordStateKey != WORD_NONE || hasActiveWordForDelete
        delWordBtn.alpha = if (enabled) 1f else 0.36f
        delWordBtn.isEnabled = enabled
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
        transientNotice: String? = null,
        voiceSession: VoiceSessionSnapshot = VoiceSessionSnapshot(),
        swipeAlternatives: List<String> = emptyList(),
        activeSuggestions: List<TapSuggestion> = emptyList(),
        activeWord: String? = null,
        activeWordIsUnknown: Boolean = false,
        suggestionGeneration: Long = 0L,
        nextWordPredictions: List<String> = emptyList(),
        matchingPhrases: List<PhraseItem> = emptyList(),
        matchingSnippets: List<PersonalSnippet> = emptyList(),
        crossSpaceMerge: Triple<String, String, String>? = null,
        selectedWordForSynonyms: String? = null,
        /** Words in the Writer draft waiting for Apply Writer, or null when none waits (an empty draft is 0). */
        pendingWriterDraftWords: Int? = null,
        /** Original word -> rejected correction right after an autocorrect revert, for Keep / Prefer chips. */
        revertedAutoCorrect: Pair<String, String>? = null,
    ) {
        val voiceActive = voiceSession.isActive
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
            voiceSession = voiceSession,
            swipeAlternatives = swipeAlternatives,
            activeSuggestions = activeSuggestions,
            activeWord = activeWord,
            activeWordIsUnknown = activeWordIsUnknown,
            suggestionGeneration = suggestionGeneration,
            nextWordPredictions = nextWordPredictions,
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

        // 1. Style fixed primary Row 1 buttons + Right KB chooser rail
        renderFixedButtons(
            runtimeStatus = runtimeState.status,
            analysis = analysis,
            fieldDisabledReason = fieldDisabledReason,
            activeMcpheePanel = activeMcpheePanel,
            activeAiPanel = activeAiPanel,
            activeClipPanel = activeClipPanel,
            activeLayoutChanger = activeLayoutChanger,
            activeLayoutCode = activeLayoutCode,
            voiceListening = voiceSession.isCapturing,
        )

        val curActive = activeWord?.takeIf { it.isNotEmpty() }
        hasActiveWordForDelete = curActive != null
        updateDelWordEnabledState()

        // 2. Compute high-priority prediction count so unused Row 2 room fills cleanly with global fixes
        val showRawUnknown = UnifiedToolAreaPlanner.shouldShowRawUnknownChips(activeWordIsUnknown, activeSuggestions)
        val predictionCount = when {
            fieldDisabledReason != null -> 0
            voiceActive -> 4
            swipeAlternatives.isNotEmpty() -> swipeAlternatives.size.coerceAtMost(4)
            curActive != null -> {
                var c = activeSuggestions.size.coerceAtMost(4)
                if (showRawUnknown) c++
                if (crossSpaceMerge != null) c++
                c += matchingSnippets.size.coerceAtMost(2)
                c += matchingPhrases.size.coerceAtMost(2)
                c
            }
            !selectedWordForSynonyms.isNullOrBlank() -> 1
            pendingWriterDraftWords != null -> 1
            nextWordPredictions.isNotEmpty() -> nextWordPredictions.size.coerceAtMost(3)
            else -> 0
        }

        val urgentNoticeActive = voiceActive ||
            !transientNotice.isNullOrBlank() ||
            runtimeState.status == McPheeRuntimeHolder.Status.ERROR

        val globalPlan = UnifiedToolAreaPlanner.planGlobalCorrectionFill(
            predictionChipCount = predictionCount,
            backwardFix = backwardFix,
            analysis = analysis,
            urgentNoticeActive = urgentNoticeActive,
            fieldDisabled = fieldDisabledReason != null,
        )

        // 3. Populate Row 2 (overflow global corrections / notices on LEFT, best predictions on FAR RIGHT)
        val scrollKey = curActive to swipeAlternatives.firstOrNull()
        val shouldResetScroll = scrollKey != lastScrollKey
        lastScrollKey = scrollKey

        var lowerUsed = 0
        val compactFlags = BooleanArray(MAX_LOWER_CHIPS)

        fun bindLower(
            label: String,
            bgColor: Int,
            fgColor: Int,
            bold: Boolean = false,
            highlighted: Boolean = false,
            strokeColor: Int? = null,
            padH: Int = dp(12),
            compact: Boolean = false,
            onLongClick: (() -> Unit)? = null,
            onClick: (() -> Unit)? = null,
        ) {
            if (lowerUsed >= MAX_LOWER_CHIPS) return
            compactFlags[lowerUsed] = compact
            bindPooledChip(
                pool = lowerPool,
                container = lowerChipRow,
                index = lowerUsed++,
                heightPx = tileHeightPx,
                textSp = 15.5f,
                label = label,
                bgColor = bgColor,
                fgColor = fgColor,
                bold = bold,
                highlighted = highlighted,
                strokeColor = strokeColor,
                padH = padH,
                onClick = onClick,
                onLongClick = onLongClick,
            )
        }

        val showVoiceBanner = fieldDisabledReason == null && voiceActive
        if (voiceBannerActiveForVisibility != showVoiceBanner) {
            voiceBannerActiveForVisibility = showVoiceBanner
            applyRowVisibilityLayout()
        }
        setVis(delWordBtn, if (showVoiceBanner) View.GONE else View.VISIBLE)
        setVis(lowerLeftDiv, if (showVoiceBanner) View.GONE else View.VISIBLE)
        setVis(lowerChipScroll, if (showVoiceBanner) View.GONE else View.VISIBLE)

        if (fieldDisabledReason != null) {
            if (pendingWriterDraftWords != null) {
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
            bindLower(fieldDisabledReason, btnSurface, textSecondary, bold = false, strokeColor = null)
        } else if (voiceActive) {
            renderVoiceDeck(voiceSession)
        } else {
            // Urgent transient notice or engine error notice on left of Row 2
            if (!transientNotice.isNullOrBlank()) {
                bindLower(
                    label = transientNotice,
                    bgColor = misspelledBg,
                    fgColor = errColor,
                    bold = true,
                    strokeColor = errColor,
                ) {
                    listener?.onDismissTransientNotice()
                }
            } else if (runtimeState.status == McPheeRuntimeHolder.Status.ERROR) {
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
            if (revertedAutoCorrect != null && transientNotice.isNullOrBlank()) {
                val (origWord, rejectedWord) = revertedAutoCorrect
                bindLower(
                    label = "Keep \"${origWord.take(12)}\"",
                    bgColor = unknownBg,
                    fgColor = textPrimary,
                    bold = true,
                    strokeColor = accentColor,
                ) {
                    listener?.onKeepRevertedWord(origWord)
                }
                if (!origWord.equals(rejectedWord, ignoreCase = true) && rejectedWord.isNotBlank()) {
                    bindLower(
                        label = "Prefer > ${rejectedWord.take(10)}",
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

            if (pendingWriterDraftWords != null && curActive == null && swipeAlternatives.isEmpty()) {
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
                if (showRawUnknown) {
                    val alreadyQuoted = activeSuggestions.any { it.word == "\"$curActive\"" }
                    if (!alreadyQuoted) {
                        bindLower(
                            label = "+ $curActive",
                            bgColor = unknownBg,
                            fgColor = textPrimary,
                            bold = false,
                            strokeColor = keyBorderColor,
                        ) {
                            listener?.onAddActiveWordToDict(curActive, boundGen)
                        }
                    }
                }

                val capLabel = if (showRawUnknown) TextEditPlanner.capitalizeChipLabel(curActive) else null
                val titledWord = if (capLabel != null) curActive.replaceFirstChar { it.titlecase(Locale.US) } else null
                val showCapChip = capLabel != null && activeSuggestions.take(2).none { it.word == titledWord }
                val sugPadH = dp(UnifiedToolAreaPlanner.suggestionChipPadHDp(activeSuggestions))

                val revIndices = activeSuggestions.indices.reversed().toList()
                var capEmitted = false
                for (idx in revIndices) {
                    if (showCapChip && !capEmitted && idx <= 1) {
                        capEmitted = true
                        bindLower(
                            label = capLabel,
                            bgColor = capsBg,
                            fgColor = textPrimary,
                            bold = true,
                            strokeColor = keyBorderColor,
                            padH = dp(10),
                            compact = true,
                        ) {
                            listener?.onCapitalizeActiveWord(curActive, boundGen)
                        }
                    }
                    val sug = activeSuggestions[idx]
                    val isAutoTop = idx == 0 && sug.autoCommit
                    bindLower(
                        label = sug.word,
                        bgColor = if (isAutoTop) swipeCandidateBg else btnSurface,
                        fgColor = textPrimary,
                        bold = (idx == 0),
                        highlighted = isAutoTop,
                        strokeColor = if (!isAutoTop) keyBorderColor else null,
                        padH = sugPadH,
                        onLongClick = { listener?.onLongPressSuggestionWord(sug.word) },
                    ) {
                        listener?.onActiveSuggestionClicked(sug, boundGen)
                    }
                }
                if (showCapChip && !capEmitted) {
                    bindLower(
                        label = capLabel,
                        bgColor = capsBg,
                        fgColor = textPrimary,
                        bold = true,
                        strokeColor = keyBorderColor,
                        padH = dp(10),
                        compact = true,
                    ) {
                        listener?.onCapitalizeActiveWord(curActive, boundGen)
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
            } else if (nextWordPredictions.isNotEmpty()) {
                val preds = nextWordPredictions.take(3)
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

        finishLowerSlots(lowerUsed, compactFlags)
        currentLowerUsed = lowerUsed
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
            runtimeStatus == McPheeRuntimeHolder.Status.READY -> {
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
        val orig = iss.value.trim().take(12)
        return when {
            !fix.isNullOrBlank() && fix != orig -> "$orig\u2192${fix.take(12)}"
            iss.category == McPheeIssueCategory.DOUBLE_SPACE -> "2 spaces"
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

    private fun createPooledSlot(
        pool: ArrayList<PooledSlot>,
        container: LinearLayout,
        heightPx: Int,
        textSp: Float,
    ): PooledSlot {
        val bg = makeDrawable()
        val tv = TextView(context).apply {
            textSize = textSp
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = bg
            visibility = View.GONE
        }
        val slot = PooledSlot(tv, bg)
        tv.setOnClickListener { slot.onClick?.invoke() }
        tv.setOnLongClickListener {
            val cb = slot.onLongClick ?: return@setOnLongClickListener false
            cb()
            true
        }
        pool.add(slot)
        container.addView(
            tv,
            LayoutParams(LayoutParams.WRAP_CONTENT, heightPx).apply {
                marginEnd = dp(4)
            },
        )
        return slot
    }

    private fun bindPooledChip(
        pool: ArrayList<PooledSlot>,
        container: LinearLayout,
        index: Int,
        heightPx: Int,
        textSp: Float,
        label: String,
        bgColor: Int,
        fgColor: Int,
        bold: Boolean,
        highlighted: Boolean,
        strokeColor: Int?,
        padH: Int,
        onClick: (() -> Unit)?,
        onLongClick: (() -> Unit)? = null,
    ) {
        while (pool.size <= index) {
            createPooledSlot(pool, container, heightPx, textSp)
        }
        val slot = pool[index]
        val tv = slot.view
        tv.setPadding(padH, 0, padH, 0)
        if (tv.text?.toString() != label) tv.text = label
        if (slot.isBold != bold) {
            slot.isBold = bold
            tv.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        if (slot.lastFgColor != fgColor) {
            slot.lastFgColor = fgColor
            tv.setTextColor(fgColor)
        }
        val targetStrokeW = when {
            highlighted -> strokeHighlightPx
            strokeColor != null -> strokeThinPx
            else -> 0
        }
        val targetStrokeC = when {
            highlighted -> accentColor
            strokeColor != null -> strokeColor
            else -> 0
        }
        if (slot.lastBgColor != bgColor) {
            slot.lastBgColor = bgColor
            slot.bg.setColor(bgColor)
        }
        if (slot.lastStrokeWidth != targetStrokeW || slot.lastStrokeColor != targetStrokeC) {
            slot.lastStrokeWidth = targetStrokeW
            slot.lastStrokeColor = targetStrokeC
            slot.bg.setStroke(targetStrokeW, targetStrokeC)
        }
        slot.onClick = onClick
        slot.onLongClick = onLongClick
        tv.isClickable = onClick != null
        tv.isLongClickable = onLongClick != null
        if (tv.visibility != View.VISIBLE) tv.visibility = View.VISIBLE
    }

    private fun finishLowerSlots(used: Int, compactFlags: BooleanArray) {
        val stretchToFill = used in 1..3
        for (i in 0 until used) {
            val tv = lowerPool[i].view
            val lp = tv.layoutParams as LayoutParams
            val compact = compactFlags[i]
            val targetW = if (stretchToFill && !compact) 0 else LayoutParams.WRAP_CONTENT
            val targetWeight = if (stretchToFill && !compact) 1f else 0f
            val targetMarginEnd = if (i == used - 1) 0 else dp(5)
            if (lp.width != targetW || lp.weight != targetWeight || lp.marginEnd != targetMarginEnd) {
                lp.width = targetW
                lp.weight = targetWeight
                lp.marginEnd = targetMarginEnd
                tv.layoutParams = lp
            }
        }
        for (i in used until lowerPool.size) {
            val slot = lowerPool[i]
            slot.onClick = null
            if (slot.view.visibility != View.GONE) {
                slot.view.visibility = View.GONE
            }
        }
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

    private fun renderVoiceDeck(session: VoiceSessionSnapshot) {
        val segCount = session.finalizedSegments.size
        val segLabel = if (segCount == 1) "1 seg" else "$segCount segs"
        val elapsedSec = if (session.startedAtMs > 0L) {
            ((System.currentTimeMillis() - session.startedAtMs) / 1000L).coerceAtLeast(0L)
        } else {
            0L
        }
        val elapsedFmt = String.format(Locale.US, "%d:%02d", elapsedSec / 60L, elapsedSec % 60L)
        val (statusPrefix, statusColor) = when (session.state) {
            VoiceSessionState.STARTING -> "\u25cf Starting\u2026" to errColor
            VoiceSessionState.LISTENING -> "\u25cf Listening" to errColor
            VoiceSessionState.REARMING -> "\u25cf Listening\u2026" to accentColor
            VoiceSessionState.PAUSED -> "\u23f8 Paused" to textSecondary
            VoiceSessionState.FINISHING -> "\u25cf Finalizing\u2026" to accentColor
            VoiceSessionState.INTERRUPTED -> "\u26a0 ${session.errorMessage ?: "Interrupted"}" to errColor
            VoiceSessionState.IDLE -> "" to textSecondary
        }
        val statusLine = buildString {
            append(statusPrefix)
            if (session.state != VoiceSessionState.INTERRUPTED) {
                append("  \u00b7  ").append(elapsedFmt)
            }
            if (segCount > 0) {
                append("  \u00b7  ").append(segLabel)
            }
            if (session.recoveredDraft) {
                append("  \u00b7  recovered draft")
            } else if (session.targetChanged) {
                append("  \u00b7  field changed")
            }
            if (session.insertUnconfirmed) {
                append("  \u00b7  insert unconfirmed")
            }
            if (session.wordsLost) {
                append("  \u00b7  words lost")
            }
        }
        voiceStatusText.text = statusLine
        voiceStatusText.setTextColor(statusColor)

        val finalized = session.finalizedText
        val partial = session.currentPartial.trim()
        val hasSpeech = finalized.isNotEmpty() || partial.isNotEmpty()
        if (!hasSpeech) {
            voiceTranscriptView.text = when (session.state) {
                VoiceSessionState.PAUSED -> "Paused. Tap Resume to keep dictating."
                VoiceSessionState.INTERRUPTED -> session.errorMessage ?: "Voice interrupted. Tap Resume."
                else -> "Speak freely \u2014 stays listening until you tap Insert"
            }
            voiceTranscriptView.setTextColor(textSecondary)
        } else {
            val ssb = SpannableStringBuilder()
            if (finalized.isNotEmpty()) {
                ssb.append(finalized)
            }
            if (partial.isNotEmpty()) {
                if (ssb.isNotEmpty()) ssb.append(' ')
                val pStart = ssb.length
                ssb.append(partial)
                ssb.setSpan(
                    ForegroundColorSpan(textSecondary),
                    pStart,
                    ssb.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
            voiceTranscriptView.setTextColor(textPrimary)
            voiceTranscriptView.text = ssb
        }
        voiceTranscriptView.requestLayout()
        voiceTranscriptView.post {
            val l = voiceTranscriptView.layout ?: return@post
            val visibleH = (voiceTranscriptView.height - voiceTranscriptView.paddingTop - voiceTranscriptView.paddingBottom).coerceAtLeast(1)
            val overflow = (l.height - visibleH).coerceAtLeast(0)
            voiceTranscriptView.scrollTo(0, overflow)
        }

        val canUndo = session.finalizedSegments.isNotEmpty()
        voiceUndoBtn.isEnabled = canUndo
        voiceUndoBtn.alpha = if (canUndo) 1f else 0.36f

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
        private const val MAX_LOWER_CHIPS = 12
        private const val WORD_NONE = 0
        private const val WORD_START = 1
        private const val WORD_INSIDE = 2
        private const val WORD_END = 3
    }
}
