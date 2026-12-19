package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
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
import java.util.Locale

/**
 * Pure-Kotlin priority planner for [UnifiedToolAreaView].
 *
 * Guarantees Ernest's tool-area invariants:
 * 1. Clipboard items NEVER appear in the tool area (only the single `Clip` button hooks into it).
 * 2. Predicted continuations (active-word suggestions, swipe alts, next-word predictions) have top
 *    priority on the lower band closest to the thumbs, with rank-0 anchored at the far right.
 * 3. Unused room in BOTH the upper action bar and the lower prediction band fills dynamically with
 *    global correction ideas (backward fixes + McPhee full-text issues) without duplicating chips.
 */
object UnifiedToolAreaPlanner {

    data class GlobalFillPlan(
        val upperGlobalFix: McPheeBackwardFix?,
        val upperGlobalIssues: List<McPheeIssue>,
        val lowerOverflowIssues: List<McPheeIssue>,
        val lowerOverflowFix: McPheeBackwardFix?,
    )

    /**
     * Distributes global correction ideas across unused space in the upper action band and lower
     * prediction band based on how many high-priority prediction chips are currently occupying the
     * lower band (`predictionChipCount`).
     */
    fun planGlobalCorrectionFill(
        predictionChipCount: Int,
        backwardFix: McPheeBackwardFix?,
        analysis: McPheeAnalysis?,
        urgentNoticeActive: Boolean,
        fieldDisabled: Boolean,
    ): GlobalFillPlan {
        if (fieldDisabled) {
            return GlobalFillPlan(null, emptyList(), emptyList(), null)
        }
        val activeBackward = backwardFix?.takeIf { it.found }
        val allIssues = analysis?.issues.orEmpty()
        // Prioritize actionable issues (typos/grammar/spaces) ahead of informational echoes.
        val prioritizedIssues = allIssues.sortedBy { issuePriority(it.category) }

        if (urgentNoticeActive) {
            // Upper center shows urgent voice/error notice; any free space in the lower band still
            // carries global correction ideas when predictions leave room.
            val lowerSlots = (4 - predictionChipCount).coerceAtLeast(0)
            if (lowerSlots == 0) {
                return GlobalFillPlan(null, emptyList(), emptyList(), null)
            }
            val overflowFix = activeBackward
            val remainingForIssues = (lowerSlots - if (overflowFix != null) 1 else 0).coerceAtLeast(0)
            val overflowIssues = prioritizedIssues
                .filterNot { overflowFix != null && it.value.equals(overflowFix.from, ignoreCase = true) }
                .take(remainingForIssues)
            return GlobalFillPlan(
                upperGlobalFix = null,
                upperGlobalIssues = emptyList(),
                lowerOverflowIssues = overflowIssues,
                lowerOverflowFix = overflowFix,
            )
        }

        // Upper center always has room for 1 backward fix + up to 2 global issues when not urgent.
        val upperIssues = prioritizedIssues
            .filterNot { activeBackward != null && it.value.equals(activeBackward.from, ignoreCase = true) }
            .take(if (activeBackward != null) 1 else 2)
        val upperUsedIds = HashSet<String>(4).apply {
            for (iss in upperIssues) add(iss.id)
        }

        // Lower band holds predicted continuations first; only unused slots (up to 4 total chips
        // when predictions are sparse or empty) fill with remaining global correction ideas.
        val lowerFreeSlots = (4 - predictionChipCount).coerceAtLeast(0)
        val lowerIssues = if (lowerFreeSlots > 0) {
            prioritizedIssues
                .filterNot { it.id in upperUsedIds }
                .filterNot { activeBackward != null && it.value.equals(activeBackward.from, ignoreCase = true) }
                .take(lowerFreeSlots.coerceAtMost(3))
        } else {
            emptyList()
        }

        return GlobalFillPlan(
            upperGlobalFix = activeBackward,
            upperGlobalIssues = upperIssues,
            lowerOverflowIssues = lowerIssues,
            lowerOverflowFix = null,
        )
    }

    private fun issuePriority(category: McPheeIssueCategory): Int = when (category) {
        McPheeIssueCategory.SPELLING -> 0
        McPheeIssueCategory.GRAMMAR -> 1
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

/**
 * Large combined & shared tool area above the keyboard (replaces separate McPhee and Active-Word bars).
 *
 * Layout (`88dp` total height):
 * - Left/Main shared workspace (`weight = 1f`):
 *   - Top row (`38dp`): `[McP]` overall-corrections hook + dynamic global correction center fill +
 *     `[⤢]` Full-Screen Writer, `[AI]`, `[Clip]` (sole clipboard hook; items never appear here), `[🎤]`.
 *   - Bottom row (`48dp`, right-aligned): high-priority predicted continuations (rank-0 at far right
 *     under right thumb), with any unused left room dynamically filled by remaining global corrections.
 * - Right side rail (`48dp` × full height): dedicated toggle button opening/closing the live
 *   Keyboard Chooser (`LayoutSwitcherBarView`) with layout info, details, and real telemetry stats.
 */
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

        // Tool hooks
        fun onOpenFullScreenWriter()
        fun onToggleAiPanel()
        fun onToggleClipboardPanel()
        fun onToggleVoiceInput()
        fun onCancelVoiceInput()
        fun onDismissTransientNotice()
        fun onToggleLayoutChanger()
        fun onQuickSwapPreviousLayout()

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
        fun onFeedbackRendered(snapshot: RenderedFeedbackSnapshot) {}
    }

    var listener: Listener? = null

    private class PooledSlot(
        val view: TextView,
        val bg: GradientDrawable,
        var onClick: (() -> Unit)? = null,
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

    private val cornerPx = dp(7).toFloat()
    private val strokeThinPx = dp(1).coerceAtLeast(1)
    private val strokeHighlightPx = dp(1.5f).coerceAtLeast(1)
    private val upperChipHeightPx = dp(32)
    private val lowerChipHeightPx = dp(40)

    // Upper band controls
    private val statusBtn: TextView
    private val statusBg: GradientDrawable
    private val upperChipScroll: HorizontalScrollView
    private val upperChipRow: LinearLayout
    private val writerBtn: TextView
    private val writerBg: GradientDrawable
    private val aiBtn: TextView
    private val aiBg: GradientDrawable
    private val clipBtn: TextView
    private val clipBg: GradientDrawable
    private val micBtn: ImageView
    private val micBg: GradientDrawable

    // Lower high-priority prediction + global-fill band
    private val lowerChipScroll: HorizontalScrollView
    private val lowerChipRow: LinearLayout

    // Dedicated right-side Keyboard Chooser toggle rail
    private val sideChooserBtn: LinearLayout
    private val sideChooserBg: GradientDrawable
    private val sideChooserCodeText: TextView
    private val sideChooserChevronText: TextView

    private val upperPool = ArrayList<PooledSlot>(6)
    private val lowerPool = ArrayList<PooledSlot>(12)

    private var runtimeStatus: McPheeRuntimeHolder.Status = McPheeRuntimeHolder.Status.IDLE
    private var lastScrollKey: Pair<String?, String?>? = null
    private var pendingScrollToRight: Boolean = false
    private var lastRenderSignature: RenderSignature? = null
    private var pendingFeedbackReport: Boolean = false
    private var currentUpperUsed: Int = 0
    private var currentLowerUsed: Int = 0
    private var currentFeedbackGeneration: Long = 0L
    private var currentFeedbackActiveWord: String? = null
    private var currentFeedbackIssueCount: Int = 0
    private var currentFeedbackDisabled: Boolean = false
    private var lastReportedFeedbackKey: String? = null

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
        val voiceListening: Boolean,
        val voicePartialText: String?,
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
        val pendingWriterDraftWords: Int,
    )

    init {
        orientation = VERTICAL
        setBackgroundColor(bgStrip)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(88))

        val bodyRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addView(bodyRow, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // Left/Main shared workspace (upper action+global band + lower high-priority predictions band)
        val mainColumn = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        bodyRow.addView(mainColumn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        // --- Upper Band (38dp): [McP] [dynamic global fixes / voice] [⤢] [AI] [Clip] [🎤] ---
        val upperRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(3), dp(4), dp(2))
        }
        mainColumn.addView(upperRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(38)))

        statusBg = makeDrawable()
        statusBtn = makeActionBtn("McP", statusBg, padH = dp(8), minW = dp(40)) {
            if (runtimeStatus == McPheeRuntimeHolder.Status.ERROR) {
                listener?.onRetryMcpheeInit()
            } else {
                listener?.onToggleMcpheePanel()
            }
        }
        upperRow.addView(statusBtn, LayoutParams(LayoutParams.WRAP_CONTENT, upperChipHeightPx).apply {
            marginEnd = dp(4)
        })

        upperChipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        upperChipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(upperChipRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        upperRow.addView(upperChipScroll, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
            marginEnd = dp(4)
        })

        writerBg = makeDrawable()
        writerBtn = makeActionBtn("\u2922", writerBg, padH = dp(7), minW = dp(32), textSp = 14f) {
            listener?.onOpenFullScreenWriter()
        }.apply {
            contentDescription = "Open full-screen writing and review mode"
        }
        upperRow.addView(writerBtn, LayoutParams(LayoutParams.WRAP_CONTENT, upperChipHeightPx).apply {
            marginEnd = dp(3)
        })

        aiBg = makeDrawable()
        aiBtn = makeActionBtn("AI", aiBg, padH = dp(7), minW = dp(32)) {
            listener?.onToggleAiPanel()
        }.apply {
            contentDescription = "AI writing tools"
        }
        upperRow.addView(aiBtn, LayoutParams(LayoutParams.WRAP_CONTENT, upperChipHeightPx).apply {
            marginEnd = dp(3)
        })

        clipBg = makeDrawable()
        clipBtn = makeActionBtn("Clip", clipBg, padH = dp(8), minW = dp(38)) {
            listener?.onToggleClipboardPanel()
        }.apply {
            contentDescription = "Open clipboard history"
        }
        upperRow.addView(clipBtn, LayoutParams(LayoutParams.WRAP_CONTENT, upperChipHeightPx).apply {
            marginEnd = dp(3)
        })

        micBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = (upperChipHeightPx / 2f)
        }
        micBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_mic)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Voice dictation"
            val p = dp(6)
            setPadding(p, p, p, p)
            background = micBg
            setOnClickListener { listener?.onToggleVoiceInput() }
        }
        upperRow.addView(micBtn, LayoutParams(dp(34), upperChipHeightPx))

        // Subtle separator between upper tools and lower prediction priority band
        val midDivider = View(context).apply {
            setBackgroundColor(keyBorderColor)
            alpha = 0.45f
        }
        mainColumn.addView(midDivider, LayoutParams(LayoutParams.MATCH_PARENT, strokeThinPx))

        // --- Lower Band (48dp): High-Priority Predictions (right-aligned) + Global Fill (left) ---
        lowerChipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(dp(4), dp(3), dp(4), dp(3))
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
        mainColumn.addView(lowerChipScroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // Vertical rail divider
        val sideDivider = View(context).apply {
            setBackgroundColor(keyBorderColor)
        }
        bodyRow.addView(sideDivider, LayoutParams(strokeThinPx, LayoutParams.MATCH_PARENT))

        // --- Dedicated Right-Side Keyboard Chooser Toggle Rail (48dp × full height) ---
        sideChooserBg = GradientDrawable().apply {
            cornerRadius = cornerPx
        }
        sideChooserCodeText = TextView(context).apply {
            text = "A2"
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
        }
        sideChooserChevronText = TextView(context).apply {
            text = "KB \u25be"
            textSize = 10f
            gravity = Gravity.CENTER
            maxLines = 1
        }
        sideChooserBtn = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            background = sideChooserBg
            setPadding(dp(2), dp(4), dp(2), dp(4))
            contentDescription = "Toggle keyboard chooser (long-press to swap previous layout)"
            addView(sideChooserCodeText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(sideChooserChevronText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            })
            setOnClickListener { listener?.onToggleLayoutChanger() }
            setOnLongClickListener {
                listener?.onQuickSwapPreviousLayout()
                true
            }
        }
        bodyRow.addView(
            sideChooserBtn,
            LayoutParams(dp(48), LayoutParams.MATCH_PARENT).apply {
                setMargins(dp(3), dp(4), dp(4), dp(4))
            },
        )

        val bottomDivider = View(context).apply {
            setBackgroundColor(keyBorderColor)
        }
        addView(bottomDivider, LayoutParams(LayoutParams.MATCH_PARENT, strokeThinPx))

        repeat(4) { createPooledSlot(upperPool, upperChipRow, upperChipHeightPx, 12.5f) }
        repeat(8) { createPooledSlot(lowerPool, lowerChipRow, lowerChipHeightPx, 14f) }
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
        voiceListening: Boolean = false,
        voicePartialText: String? = null,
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
        pendingWriterDraftWords: Int = 0,
    ) {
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
            voiceListening = voiceListening,
            voicePartialText = voicePartialText,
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
        )
        if (signature == lastRenderSignature) return
        lastRenderSignature = signature
        runtimeStatus = runtimeState.status

        // 1. Style fixed buttons (McP, ⤢, AI, Clip, Mic, Side Chooser toggle)
        renderFixedButtons(
            runtimeStatus = runtimeState.status,
            analysis = analysis,
            fieldDisabledReason = fieldDisabledReason,
            activeMcpheePanel = activeMcpheePanel,
            activeAiPanel = activeAiPanel,
            activeClipPanel = activeClipPanel,
            activeLayoutChanger = activeLayoutChanger,
            activeLayoutCode = activeLayoutCode,
            voiceListening = voiceListening,
        )

        // 2. Compute high-priority prediction count so unused space fills cleanly with global fixes
        val curActive = activeWord?.takeIf { it.isNotEmpty() }
        val predictionCount = when {
            fieldDisabledReason != null -> 0
            swipeAlternatives.isNotEmpty() -> swipeAlternatives.size.coerceAtMost(4)
            curActive != null -> {
                var c = activeSuggestions.size.coerceAtMost(4)
                if (activeWordIsUnknown) c++
                if (crossSpaceMerge != null) c++
                c += matchingSnippets.size.coerceAtMost(2)
                c += matchingPhrases.size.coerceAtMost(2)
                c
            }
            !selectedWordForSynonyms.isNullOrBlank() -> 1
            pendingWriterDraftWords > 0 -> 1
            nextWordPredictions.isNotEmpty() -> nextWordPredictions.size.coerceAtMost(3)
            else -> 0
        }

        val urgentNoticeActive = voiceListening ||
            !transientNotice.isNullOrBlank() ||
            runtimeState.status == McPheeRuntimeHolder.Status.ERROR

        val globalPlan = UnifiedToolAreaPlanner.planGlobalCorrectionFill(
            predictionChipCount = predictionCount,
            backwardFix = backwardFix,
            analysis = analysis,
            urgentNoticeActive = urgentNoticeActive,
            fieldDisabled = fieldDisabledReason != null,
        )

        // 3. Populate Upper Band center (urgent voice/error OR global correction ideas)
        var upperUsed = 0
        fun bindUpper(
            label: String,
            bgColor: Int,
            fgColor: Int,
            bold: Boolean = false,
            highlighted: Boolean = false,
            strokeColor: Int? = null,
            onClick: (() -> Unit)? = null,
        ) {
            if (upperUsed >= MAX_UPPER_CHIPS) return
            bindPooledChip(
                pool = upperPool,
                container = upperChipRow,
                index = upperUsed++,
                heightPx = upperChipHeightPx,
                textSp = 12f,
                label = label,
                bgColor = bgColor,
                fgColor = fgColor,
                bold = bold,
                highlighted = highlighted,
                strokeColor = strokeColor,
                padH = dp(8),
                onClick = onClick,
            )
        }

        when {
            voiceListening -> {
                val preview = voicePartialText?.trim().orEmpty()
                val text = if (preview.isEmpty()) "Listening\u2026" else "\u201c${preview.takeLast(28)}\u201d"
                bindUpper(text, swipeCandidateBg, textPrimary, bold = true, highlighted = true) {
                    listener?.onToggleVoiceInput()
                }
                bindUpper("\u2715", specialSurface, errColor, bold = true, strokeColor = keyBorderColor) {
                    listener?.onCancelVoiceInput()
                }
            }
            !transientNotice.isNullOrBlank() -> {
                bindUpper(transientNotice, capsBg, textPrimary, bold = false, strokeColor = keyBorderColor) {
                    listener?.onDismissTransientNotice()
                }
            }
            runtimeState.status == McPheeRuntimeHolder.Status.ERROR -> {
                bindUpper("Engine error \u00b7 Retry", misspelledBg, errColor, bold = true, strokeColor = errColor) {
                    listener?.onRetryMcpheeInit()
                }
            }
            fieldDisabledReason != null -> {
                bindUpper(fieldDisabledReason, specialSurface, textSecondary, bold = false, strokeColor = null)
            }
            else -> {
                globalPlan.upperGlobalFix?.let { bf ->
                    val label = "${bf.from.take(10)}\u2192${bf.to.take(12)}"
                    bindUpper(label, swipeCandidateBg, textPrimary, bold = true, highlighted = true) {
                        listener?.onApplyBackwardFix()
                    }
                }
                for (iss in globalPlan.upperGlobalIssues) {
                    bindUpper(
                        label = compactIssueLabel(iss),
                        bgColor = issueBgColor(iss.category),
                        fgColor = textPrimary,
                        bold = iss.category == McPheeIssueCategory.SPELLING,
                        strokeColor = keyBorderColor,
                    ) {
                        listener?.onIssueChipClicked(iss)
                    }
                }
            }
        }
        hideUnused(upperPool, upperUsed)

        // 4. Populate Lower High-Priority Prediction Band (overflow global fixes on LEFT, best predictions on FAR RIGHT)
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
            padH: Int = dp(10),
            compact: Boolean = false,
            onClick: (() -> Unit)? = null,
        ) {
            if (lowerUsed >= MAX_LOWER_CHIPS) return
            compactFlags[lowerUsed] = compact
            bindPooledChip(
                pool = lowerPool,
                container = lowerChipRow,
                index = lowerUsed++,
                heightPx = lowerChipHeightPx,
                textSp = 14f,
                label = label,
                bgColor = bgColor,
                fgColor = fgColor,
                bold = bold,
                highlighted = highlighted,
                strokeColor = strokeColor,
                padH = padH,
                onClick = onClick,
            )
        }

        if (fieldDisabledReason != null) {
            bindLower(fieldDisabledReason, btnSurface, textSecondary, bold = false, strokeColor = null)
        } else {
            // Priority 2 (LEFT side): overflow global corrections fill unused room first so they sit
            // to the left while Priority 1 predictions stay anchored on the far right under right thumb.
            globalPlan.lowerOverflowFix?.let { bf ->
                bindLower(
                    label = "${bf.from.take(10)}\u2192${bf.to.take(12)}",
                    bgColor = swipeCandidateBg,
                    fgColor = textPrimary,
                    bold = true,
                    strokeColor = accentColor,
                ) {
                    listener?.onApplyBackwardFix()
                }
            }
            for (iss in globalPlan.lowerOverflowIssues) {
                bindLower(
                    label = compactIssueLabel(iss),
                    bgColor = issueBgColor(iss.category),
                    fgColor = textPrimary,
                    bold = false,
                    strokeColor = keyBorderColor,
                ) {
                    listener?.onIssueChipClicked(iss)
                }
            }

            // Pending Writer draft recovery chip if returning from Writer to a changed host box
            if (pendingWriterDraftWords > 0 && curActive == null && swipeAlternatives.isEmpty()) {
                bindLower(
                    label = "\u2922 Insert Writer draft (${pendingWriterDraftWords}w)",
                    bgColor = swipeCandidateBg,
                    fgColor = textPrimary,
                    bold = true,
                    highlighted = true,
                ) {
                    listener?.onApplyPendingWriterDraft()
                }
            }

            // Priority 1 (RIGHT-ALIGNED — best prediction on far right under right thumb):
            val boundGen = suggestionGeneration
            if (swipeAlternatives.isNotEmpty()) {
                val alts = swipeAlternatives.take(4)
                for (i in alts.indices.reversed()) {
                    val alt = alts[i]
                    bindLower(
                        label = alt,
                        bgColor = if (i == 0) swipeCandidateBg else btnSurface,
                        fgColor = textPrimary,
                        bold = (i == 0),
                        highlighted = (i == 0),
                        strokeColor = if (i == 0) null else keyBorderColor,
                    ) {
                        listener?.onSwipeAlternativeClicked(alt, boundGen)
                    }
                }
            } else if (curActive != null) {
                if (activeWordIsUnknown && curActive.length >= 2) {
                    bindLower(
                        label = "+ ${curActive.take(14)}",
                        bgColor = unknownBg,
                        fgColor = textPrimary,
                        bold = false,
                        strokeColor = keyBorderColor,
                        compact = true,
                    ) {
                        listener?.onAddActiveWordToDict(curActive, boundGen)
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
                    bindLower(
                        label = "${crossSpaceMerge.first} ${crossSpaceMerge.second}\u2192${crossSpaceMerge.third}",
                        bgColor = swipeCandidateBg,
                        fgColor = textPrimary,
                        bold = true,
                        highlighted = true,
                    ) {
                        listener?.onCrossSpaceMergeClicked(
                            crossSpaceMerge.first,
                            crossSpaceMerge.second,
                            crossSpaceMerge.third,
                            boundGen,
                        )
                    }
                }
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

                val capLabel = if (activeWordIsUnknown) TextEditPlanner.capitalizeChipLabel(curActive) else null
                val titledWord = if (capLabel != null) curActive.replaceFirstChar { it.titlecase(Locale.US) } else null
                val showCapChip = capLabel != null && activeSuggestions.take(2).none { it.word == titledWord }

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
                            padH = dp(9),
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
                        padH = dp(9),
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
        currentUpperUsed = upperUsed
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
        val upperViewport = upperChipScroll.width
        val lowerScrollX = lowerChipScroll.scrollX
        val upperScrollX = upperChipScroll.scrollX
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

        val visibleUpper = ArrayList<String>(currentUpperUsed)
        for (i in 0 until currentUpperUsed) {
            val v = upperPool[i].view
            val label = v.text?.toString()?.takeIf { it.isNotEmpty() } ?: continue
            if (upperViewport <= 0 || (v.right > upperScrollX + minVisPx && v.left < upperScrollX + upperViewport - minVisPx)) {
                visibleUpper.add(label)
            }
        }

        if (allLower.isEmpty() && visibleUpper.isEmpty() && currentFeedbackIssueCount == 0) return

        val key = "$currentFeedbackGeneration|${currentFeedbackActiveWord.orEmpty()}|$currentFeedbackIssueCount|${visibleLower.joinToString(",")}|${visibleUpper.joinToString(",")}"
        if (key == lastReportedFeedbackKey) return
        lastReportedFeedbackKey = key

        listener?.onFeedbackRendered(
            RenderedFeedbackSnapshot(
                inputGeneration = currentFeedbackGeneration,
                activeWord = currentFeedbackActiveWord,
                allLowerChips = allLower,
                visibleLowerChips = visibleLower,
                visibleUpperChips = visibleUpper,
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
            bold = activeAiPanel,
            stroke = if (activeAiPanel) null else keyBorderColor,
        )
        styleChip(
            clipBtn,
            clipBg,
            if (activeClipPanel) accentColor else btnSurface,
            if (activeClipPanel) textOnAccent else textPrimary,
            bold = activeClipPanel,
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
        McPheeIssueCategory.GRAMMAR, McPheeIssueCategory.CULTURE, McPheeIssueCategory.PUNCTUATION -> cultureBg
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
        tv.isClickable = onClick != null
        if (tv.visibility != View.VISIBLE) tv.visibility = View.VISIBLE
    }

    private fun hideUnused(pool: ArrayList<PooledSlot>, used: Int) {
        for (i in 0 until pool.size) {
            val slot = pool[i]
            if (i < used) {
                val lp = slot.view.layoutParams as LayoutParams
                val endM = if (i == used - 1) 0 else dp(4)
                if (lp.marginEnd != endM) {
                    lp.marginEnd = endM
                    slot.view.layoutParams = lp
                }
            } else if (slot.view.visibility != View.GONE) {
                slot.onClick = null
                slot.view.visibility = View.GONE
            }
        }
    }

    private fun finishLowerSlots(used: Int, compactFlags: BooleanArray) {
        val stretchToFill = used in 1..4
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

    private fun makeActionBtn(
        label: String,
        bg: GradientDrawable,
        padH: Int,
        minW: Int,
        textSp: Float = 12.5f,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = label
        textSize = textSp
        gravity = Gravity.CENTER
        maxLines = 1
        minWidth = minW
        setPadding(padH, 0, padH, 0)
        background = bg
        setOnClickListener { onClick() }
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
        private const val MAX_UPPER_CHIPS = 6
        private const val MAX_LOWER_CHIPS = 12
    }
}
