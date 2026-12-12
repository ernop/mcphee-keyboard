package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.R
import com.fuseki.mcpheekeyboard.clipboard.ClipItem
import com.fuseki.mcpheekeyboard.clipboard.PhraseItem
import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeBackwardFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeRuntimeHolder
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import java.util.Locale

/**
 * 46dp strip above the keys showing McPhee status, prominent backward-fix chip (`walke→walked`),
 * live active-word suggestions, secondary prior-typo alternatives, scrollable McPhee issue chips
 * (or recent clips when clean), Clipboard drawer toggle, and Settings.
 *
 * Uses pooled chip views and reusable [GradientDrawable] instances so per-keystroke suggestion
 * updates mutate views in place without `removeAllViews()` or repeated View/Drawable allocations.
 */
class McpheeStripView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onToggleMcpheePanel()
        fun onRetryMcpheeInit()
        fun onApplyBackwardFix()
        fun onApplyBackwardAlternative(fix: McPheeFix)
        fun onSwipeAlternativeClicked(word: String)
        fun onActiveSuggestionClicked(suggestion: TapSuggestion)
        fun onAddActiveWordToDict(word: String)
        fun onNextWordClicked(word: String)
        fun onPhraseShortcutClicked(phrase: PhraseItem)
        fun onCrossSpaceMergeClicked(prevWord: String, currentWord: String, merged: String)
        fun onIssueChipClicked(issue: McPheeIssue)
        fun onClipChipClicked(clip: ClipItem)
        fun onToggleClipboardPanel()
        fun onOpenSettings()
        fun onDismissTransientNotice() {}
    }

    var listener: Listener? = null

    private class PooledSlot(
        val view: TextView,
        val bg: GradientDrawable,
        var onClick: (() -> Unit)? = null,
        var isPlainLabel: Boolean = false,
        var isBold: Boolean = false,
        var lastBgColor: Int = 0,
        var lastFgColor: Int = 0,
        var lastStrokeColor: Int = 0,
        var lastStrokeWidth: Int = -1,
    )

    private val statusBtn: TextView
    private val statusBg: GradientDrawable
    private val backwardFixBtn: TextView
    private val backwardFixBg: GradientDrawable
    private val chipScroll: HorizontalScrollView
    private val chipRow: LinearLayout
    private val clipboardBtn: TextView
    private val clipboardBg: GradientDrawable
    private val settingsBtn: TextView
    private val settingsBg: GradientDrawable

    private val chipPool = ArrayList<PooledSlot>(12)

    private val density = resources.displayMetrics.density
    private val bgStrip = ContextCompat.getColor(context, R.color.toolbar_background)
    private val textPrimary = ContextCompat.getColor(context, R.color.text_primary)
    private val textSecondary = ContextCompat.getColor(context, R.color.text_secondary)
    private val textOnAccent = ContextCompat.getColor(context, R.color.text_on_accent)
    private val btnSurface = ContextCompat.getColor(context, R.color.key_background)
    private val accentColor = ContextCompat.getColor(context, R.color.key_action_background)
    private val okColor = ContextCompat.getColor(context, R.color.success)
    private val errColor = ContextCompat.getColor(context, R.color.error)
    private val swipeCandidateBg = ContextCompat.getColor(context, R.color.swipe_candidate_bg)
    private val keyBorderColor = ContextCompat.getColor(context, R.color.key_border)
    private val misspelledBg = ContextCompat.getColor(context, R.color.mcphee_misspelled_bg)
    private val unknownBg = ContextCompat.getColor(context, R.color.mcphee_unknown_bg)
    private val cultureBg = ContextCompat.getColor(context, R.color.mcphee_culture_bg)
    private val doubleSpaceBg = ContextCompat.getColor(context, R.color.mcphee_doublespace_bg)
    private val echoBg = ContextCompat.getColor(context, R.color.mcphee_echo_bg)
    private val obscureBg = ContextCompat.getColor(context, R.color.mcphee_obscure_bg)
    private val capsBg = ContextCompat.getColor(context, R.color.mcphee_caps_bg)

    private val cornerPx = dp(6).toFloat()
    private val strokeThinPx = dp(1).coerceAtLeast(1)
    private val strokeHighlightPx = dp(1.5f).coerceAtLeast(1)
    private val chipPadH = dp(11)
    private val labelPadH = dp(5)
    private val chipHeightPx = dp(38)
    private val chipMarginEndPx = dp(5)

    private var runtimeStatus: McPheeRuntimeHolder.Status = McPheeRuntimeHolder.Status.IDLE
    private var analysis: McPheeAnalysis? = null
    private var backwardFix: McPheeBackwardFix? = null
    private var recentClips: List<ClipItem> = emptyList()
    private var swipeAlternatives: List<String> = emptyList()
    private var activeSuggestions: List<TapSuggestion> = emptyList()
    private var activeWord: String? = null
    private var activeWordIsUnknown: Boolean = false
    private var nextWordPredictions: List<String> = emptyList()
    private var matchingPhrases: List<PhraseItem> = emptyList()
    private var crossSpaceMerge: Triple<String, String, String>? = null
    private var allowClipStripChips: Boolean = false
    private var fieldDisabledReason: String? = null
    private var transientNotice: String? = null
    private var activeMcpheePanel: Boolean = false
    private var activeClipPanel: Boolean = false

    private data class RenderSignature(
        val status: McPheeRuntimeHolder.Status,
        val analysis: McPheeAnalysis?,
        val backwardFix: McPheeBackwardFix?,
        val recentClips: List<ClipItem>,
        val fieldDisabledReason: String?,
        val transientNotice: String?,
        val activeMcpheePanel: Boolean,
        val activeClipPanel: Boolean,
        val swipeAlternatives: List<String>,
        val activeSuggestions: List<TapSuggestion>,
        val activeWord: String?,
        val activeWordIsUnknown: Boolean,
        val nextWordPredictions: List<String>,
        val matchingPhrases: List<PhraseItem>,
        val crossSpaceMerge: Triple<String, String, String>?,
        val allowClipStripChips: Boolean,
    )

    private var lastScrollKey: Triple<String?, Pair<String, String>?, String?>? = null
    private var lastRenderSignature: RenderSignature? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(bgStrip)
        val padH = dp(4)
        setPadding(padH, dp(4), padH, dp(4))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(46))

        statusBg = makeDrawable()
        statusBtn = makeActionChip("\u2026", statusBg) {
            if (runtimeStatus == McPheeRuntimeHolder.Status.ERROR) {
                listener?.onRetryMcpheeInit()
            } else {
                listener?.onToggleMcpheePanel()
            }
        }
        addView(statusBtn, LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
            marginEnd = dp(4)
        })

        backwardFixBg = makeDrawable()
        backwardFixBtn = makeActionChip("Fix", backwardFixBg) {
            listener?.onApplyBackwardFix()
        }.apply {
            maxWidth = dp(164)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        addView(backwardFixBtn, LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
            marginEnd = dp(4)
        })

        chipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), 0)
        }
        chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(chipRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        addView(chipScroll, LayoutParams(0, chipHeightPx, 1f))

        clipboardBg = makeDrawable()
        clipboardBtn = makeActionChip("Clip", clipboardBg) {
            listener?.onToggleClipboardPanel()
        }
        addView(clipboardBtn, LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
            marginStart = dp(4)
        })

        settingsBg = makeDrawable()
        settingsBtn = makeActionChip("\u2699", settingsBg) {
            listener?.onOpenSettings()
        }
        addView(settingsBtn, LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
            marginStart = dp(4)
        })

        // Pre-warm initial chip slots to avoid allocations on first keystrokes.
        repeat(INITIAL_POOL_SIZE) { createPooledSlot() }
    }

    fun render(
        runtimeState: McPheeRuntimeHolder.RuntimeState,
        analysis: McPheeAnalysis?,
        backwardFix: McPheeBackwardFix?,
        recentClips: List<ClipItem>,
        fieldDisabledReason: String?,
        activeMcpheePanel: Boolean,
        activeClipPanel: Boolean,
        swipeAlternatives: List<String> = emptyList(),
        activeSuggestions: List<TapSuggestion> = emptyList(),
        activeWord: String? = null,
        activeWordIsUnknown: Boolean = false,
        nextWordPredictions: List<String> = emptyList(),
        matchingPhrases: List<PhraseItem> = emptyList(),
        crossSpaceMerge: Triple<String, String, String>? = null,
        allowClipStripChips: Boolean = false,
        transientNotice: String? = null,
    ) {
        val signature = RenderSignature(
            status = runtimeState.status,
            analysis = analysis,
            backwardFix = backwardFix,
            recentClips = recentClips,
            fieldDisabledReason = fieldDisabledReason,
            transientNotice = transientNotice,
            activeMcpheePanel = activeMcpheePanel,
            activeClipPanel = activeClipPanel,
            swipeAlternatives = swipeAlternatives,
            activeSuggestions = activeSuggestions,
            activeWord = activeWord,
            activeWordIsUnknown = activeWordIsUnknown,
            nextWordPredictions = nextWordPredictions,
            matchingPhrases = matchingPhrases,
            crossSpaceMerge = crossSpaceMerge,
            allowClipStripChips = allowClipStripChips,
        )
        if (signature == lastRenderSignature) return
        lastRenderSignature = signature

        this.runtimeStatus = runtimeState.status
        this.analysis = analysis
        this.backwardFix = backwardFix
        this.recentClips = recentClips
        this.fieldDisabledReason = fieldDisabledReason
        this.transientNotice = transientNotice
        this.activeMcpheePanel = activeMcpheePanel
        this.activeClipPanel = activeClipPanel
        this.swipeAlternatives = swipeAlternatives
        this.activeSuggestions = activeSuggestions
        this.activeWord = activeWord
        this.activeWordIsUnknown = activeWordIsUnknown
        this.nextWordPredictions = nextWordPredictions
        this.matchingPhrases = matchingPhrases
        this.crossSpaceMerge = crossSpaceMerge
        this.allowClipStripChips = allowClipStripChips

        val bfPair = backwardFix?.takeIf { it.found }?.let { it.from to it.to }
        val scrollKey = Triple(activeWord, bfPair, swipeAlternatives.firstOrNull())
        val shouldResetScroll = scrollKey != lastScrollKey
        lastScrollKey = scrollKey

        renderStatusButton(runtimeState)
        renderBackwardFixButton()
        renderPanelToggles()
        renderChips()

        if (shouldResetScroll && chipScroll.scrollX != 0) {
            chipScroll.scrollTo(0, 0)
        }
    }

    private fun renderStatusButton(runtimeState: McPheeRuntimeHolder.RuntimeState) {
        when (runtimeState.status) {
            McPheeRuntimeHolder.Status.IDLE,
            McPheeRuntimeHolder.Status.LOADING -> {
                setTextIfChanged(statusBtn, "\u2026")
                styleReusableChip(statusBtn, statusBg, btnSurface, textSecondary, activeMcpheePanel)
            }
            McPheeRuntimeHolder.Status.ERROR -> {
                setTextIfChanged(statusBtn, "! Retry")
                styleReusableChip(statusBtn, statusBg, errColor, textOnAccent, highlighted = false)
            }
            McPheeRuntimeHolder.Status.READY -> {
                val curAnalysis = analysis
                val count = curAnalysis?.counts?.total ?: 0
                val analyzedWords = curAnalysis?.wordCount ?: 0
                if (fieldDisabledReason != null) {
                    setTextIfChanged(statusBtn, "\u2014")
                    styleReusableChip(statusBtn, statusBg, btnSurface, textSecondary, activeMcpheePanel)
                } else if (count > 0) {
                    setTextIfChanged(statusBtn, "! $count")
                    val badgeColor = when {
                        (curAnalysis?.counts?.misspelled ?: 0) > 0 -> misspelledBg
                        (curAnalysis?.counts?.echo ?: 0) + (curAnalysis?.counts?.obscure ?: 0) > 0 -> echoBg
                        else -> unknownBg
                    }
                    styleReusableChip(statusBtn, statusBg, badgeColor, textPrimary, activeMcpheePanel)
                } else if (activeWordIsUnknown) {
                    // Never display a false green checkmark while an unrecognized word sits under the cursor (Issue 05).
                    setTextIfChanged(statusBtn, "?")
                    styleReusableChip(statusBtn, statusBg, unknownBg, textPrimary, activeMcpheePanel)
                } else if (curAnalysis == null || analyzedWords == 0) {
                    // Empty or unreadable field (e.g. Search box): neutral badge instead of fake green check (Issues 08/11).
                    setTextIfChanged(statusBtn, "McP")
                    styleReusableChip(statusBtn, statusBg, btnSurface, textSecondary, activeMcpheePanel)
                } else {
                    setTextIfChanged(statusBtn, "\u2713")
                    styleReusableChip(statusBtn, statusBg, btnSurface, okColor, activeMcpheePanel)
                }
            }
        }
    }

    private fun renderBackwardFixButton() {
        val bf = backwardFix
        if (fieldDisabledReason == null && bf != null && bf.found && bf.to.isNotEmpty()) {
            if (backwardFixBtn.visibility != View.VISIBLE) {
                backwardFixBtn.visibility = View.VISIBLE
            }
            val label = if (bf.from.isNotEmpty()) {
                "${bf.from}\u2192${bf.to}"
            } else {
                "Fix\u2192${bf.to}"
            }
            setTextIfChanged(backwardFixBtn, label)
            if (bf.automatic) {
                styleReusableChip(backwardFixBtn, backwardFixBg, accentColor, textOnAccent, highlighted = false)
            } else {
                styleReusableChip(backwardFixBtn, backwardFixBg, misspelledBg, textPrimary, highlighted = true)
            }
        } else if (backwardFixBtn.visibility != View.GONE) {
            backwardFixBtn.visibility = View.GONE
        }
    }

    private fun renderPanelToggles() {
        styleReusableChip(clipboardBtn, clipboardBg, btnSurface, textPrimary, activeClipPanel)
        styleReusableChip(settingsBtn, settingsBg, btnSurface, textPrimary, highlighted = false)
    }

    private fun renderChips() {
        var used = 0
        var showedPrimaryContent = false

        fun bindChip(
            label: String,
            bgColor: Int,
            fgColor: Int,
            bold: Boolean,
            highlighted: Boolean = false,
            strokeColor: Int? = null,
            onClick: () -> Unit,
        ) {
            if (used >= MAX_STRIP_CHIPS) return
            val slot = acquireSlot(used++)
            val tv = slot.view
            if (slot.isPlainLabel) {
                slot.isPlainLabel = false
                tv.textSize = 13.5f
                tv.setPadding(chipPadH, 0, chipPadH, 0)
                tv.background = slot.bg
                tv.isClickable = true
            }
            setTextIfChanged(tv, label)
            if (slot.isBold != bold) {
                slot.isBold = bold
                tv.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            if (slot.lastFgColor != fgColor) {
                slot.lastFgColor = fgColor
                tv.setTextColor(fgColor)
            }
            val targetStrokeWidth = when {
                highlighted -> strokeHighlightPx
                strokeColor != null -> strokeThinPx
                else -> 0
            }
            val targetStrokeColor = when {
                highlighted -> accentColor
                strokeColor != null -> strokeColor
                else -> 0
            }
            if (slot.lastBgColor != bgColor) {
                slot.lastBgColor = bgColor
                slot.bg.setColor(bgColor)
            }
            if (slot.lastStrokeWidth != targetStrokeWidth || slot.lastStrokeColor != targetStrokeColor) {
                slot.lastStrokeWidth = targetStrokeWidth
                slot.lastStrokeColor = targetStrokeColor
                slot.bg.setStroke(targetStrokeWidth, targetStrokeColor)
            }
            slot.onClick = onClick
            if (tv.visibility != View.VISIBLE) {
                tv.visibility = View.VISIBLE
            }
        }

        fun bindLabel(label: String, textSizeSp: Float) {
            if (used >= MAX_STRIP_CHIPS) return
            val slot = acquireSlot(used++)
            val tv = slot.view
            if (!slot.isPlainLabel) {
                slot.isPlainLabel = true
                tv.background = null
                tv.setPadding(labelPadH, 0, labelPadH, 0)
                tv.isClickable = false
                slot.lastBgColor = 0
                slot.lastStrokeWidth = -1
            }
            if (slot.isBold) {
                slot.isBold = false
                tv.typeface = Typeface.DEFAULT
            }
            if (tv.textSize != textSizeSp * resources.displayMetrics.scaledDensity) {
                tv.textSize = textSizeSp
            }
            if (slot.lastFgColor != textSecondary) {
                slot.lastFgColor = textSecondary
                tv.setTextColor(textSecondary)
            }
            setTextIfChanged(tv, label)
            slot.onClick = null
            if (tv.visibility != View.VISIBLE) {
                tv.visibility = View.VISIBLE
            }
        }

        fun finishSlots() {
            for (i in used until chipPool.size) {
                val slot = chipPool[i]
                slot.onClick = null
                if (slot.view.visibility != View.GONE) {
                    slot.view.visibility = View.GONE
                }
            }
        }

        val notice = transientNotice
        if (!notice.isNullOrEmpty()) {
            showedPrimaryContent = true
            bindChip("! $notice", errColor, textOnAccent, bold = false) {
                listener?.onDismissTransientNotice()
            }
        }

        if (swipeAlternatives.isNotEmpty()) {
            showedPrimaryContent = true
            for (word in swipeAlternatives) {
                bindChip(word, swipeCandidateBg, textPrimary, bold = false) {
                    listener?.onSwipeAlternativeClicked(word)
                }
            }
        } else if (fieldDisabledReason == null && activeSuggestions.isNotEmpty()) {
            showedPrimaryContent = true
            activeSuggestions.forEachIndexed { idx, sug ->
                val isAutoTop = idx == 0 && sug.autoCommit
                val bg = if (isAutoTop) swipeCandidateBg else btnSurface
                val border = if (!isAutoTop) keyBorderColor else null
                bindChip(
                    label = sug.word,
                    bgColor = bg,
                    fgColor = textPrimary,
                    bold = (idx == 0),
                    highlighted = isAutoTop,
                    strokeColor = border,
                ) {
                    listener?.onActiveSuggestionClicked(sug)
                }
            }
        }

        // Live cross-space split merge chip ("beauti ful" -> "beautiful") when accidental Space split a word.
        val merge = crossSpaceMerge
        if (fieldDisabledReason == null && swipeAlternatives.isEmpty() && merge != null) {
            showedPrimaryContent = true
            bindChip(
                label = "${merge.first} ${merge.second}\u2192${merge.third}",
                bgColor = swipeCandidateBg,
                fgColor = textPrimary,
                bold = true,
                highlighted = true,
            ) {
                listener?.onCrossSpaceMergeClicked(merge.first, merge.second, merge.third)
            }
        }

        // Explicit 1-tap personal phrase shortcut chips (never silent auto-expansion).
        if (fieldDisabledReason == null && swipeAlternatives.isEmpty() && matchingPhrases.isNotEmpty()) {
            showedPrimaryContent = true
            for (phrase in matchingPhrases.take(2)) {
                bindChip(
                    label = "\u21b3 ${phrase.preview(22)}",
                    bgColor = swipeCandidateBg,
                    fgColor = textPrimary,
                    bold = false,
                    strokeColor = accentColor,
                ) {
                    listener?.onPhraseShortcutClicked(phrase)
                }
            }
        }

        // Inline 1-tap personal dictionary chip for unrecognized active words (Issues 05 & 12)
        val curActive = activeWord
        if (
            fieldDisabledReason == null &&
            swipeAlternatives.isEmpty() &&
            curActive != null &&
            activeWordIsUnknown &&
            curActive.length >= 3 &&
            curActive.all { it.isLetter() || it == '\'' || it == '\u2019' }
        ) {
            showedPrimaryContent = true
            bindChip(
                label = "+ $curActive",
                bgColor = unknownBg,
                fgColor = textPrimary,
                bold = false,
                strokeColor = keyBorderColor,
            ) {
                listener?.onAddActiveWordToDict(curActive)
            }
        }

        if (runtimeStatus == McPheeRuntimeHolder.Status.ERROR) {
            bindChip("McPhee load error (tap Retry)", errColor, textOnAccent, bold = false) {
                listener?.onRetryMcpheeInit()
            }
            finishSlots()
            return
        }

        val bf = backwardFix
        if (fieldDisabledReason == null && bf != null && bf.found && bf.alternatives.isNotEmpty()) {
            val activeSameWord = swipeAlternatives.isEmpty() &&
                activeSuggestions.isNotEmpty() &&
                activeWord != null &&
                bf.from.equals(activeWord, ignoreCase = true)
            val activeNorms = if (activeSameWord) {
                activeSuggestions.mapTo(HashSet()) { it.word.lowercase(Locale.US) }
            } else {
                emptySet()
            }
            val priorAlts = bf.alternatives.filter { alt ->
                !activeSameWord || (alt.to.lowercase(Locale.US) !in activeNorms && !alt.to.equals(bf.to, ignoreCase = true))
            }.take(3)
            if (priorAlts.isNotEmpty()) {
                if (showedPrimaryContent && !activeSameWord && bf.from.isNotEmpty()) {
                    bindLabel("${bf.from}:", 11.5f)
                }
                showedPrimaryContent = true
                for (alt in priorAlts) {
                    bindChip(
                        label = alt.to,
                        bgColor = btnSurface,
                        fgColor = textPrimary,
                        bold = false,
                        strokeColor = keyBorderColor,
                    ) {
                        listener?.onApplyBackwardAlternative(alt)
                    }
                }
            }
        }

        val currentIssues = if (fieldDisabledReason == null) analysis?.issues.orEmpty() else emptyList()
        val remainingIssues = if (bf != null && bf.found) {
            currentIssues.filterNot { it.start == bf.start && it.end == bf.end }
        } else {
            currentIssues
        }
        if (remainingIssues.isNotEmpty()) {
            showedPrimaryContent = true
            for (issue in remainingIssues) {
                val (bg, text) = colorsAndLabelForIssue(issue)
                bindChip(text, bg, textPrimary, bold = issue.bestFix != null) {
                    listener?.onIssueChipClicked(issue)
                }
            }
        }

        if (showedPrimaryContent) {
            finishSlots()
            return
        }

        // Between words: show O(1) bigram next-word predictions instead of dead "McPhee ready" (Issue 08).
        if (fieldDisabledReason == null && activeWord == null && nextWordPredictions.isNotEmpty()) {
            for (nextWord in nextWordPredictions.take(3)) {
                bindChip(
                    label = nextWord,
                    bgColor = btnSurface,
                    fgColor = textPrimary,
                    bold = false,
                    strokeColor = keyBorderColor,
                ) {
                    listener?.onNextWordClicked(nextWord)
                }
            }
            finishSlots()
            return
        }

        // Deterministic clip surfacing (Issue 05): NEVER hijack the strip mid-word or on active typos.
        if (allowClipStripChips && activeWord == null && recentClips.isNotEmpty()) {
            for (clip in recentClips.take(3)) {
                val label = (if (clip.isPinned) "\u2605 " else "") + clip.preview(26)
                bindChip(label, btnSurface, textSecondary, bold = false) {
                    listener?.onClipChipClicked(clip)
                }
            }
            finishSlots()
            return
        }

        val hint = if (fieldDisabledReason != null) {
            fieldDisabledReason!!
        } else if (runtimeStatus == McPheeRuntimeHolder.Status.READY) {
            ""
        } else {
            "Loading McPhee\u2026"
        }
        if (hint.isNotEmpty()) {
            bindLabel(hint, 12f)
        }
        finishSlots()
    }

    private fun acquireSlot(index: Int): PooledSlot {
        while (chipPool.size <= index) {
            createPooledSlot()
        }
        return chipPool[index]
    }

    private fun createPooledSlot(): PooledSlot {
        val bg = makeDrawable()
        lateinit var slot: PooledSlot
        val tv = TextView(context).apply {
            textSize = 13.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT
            gravity = Gravity.CENTER_VERTICAL
            setPadding(chipPadH, 0, chipPadH, 0)
            background = bg
            visibility = View.GONE
            setOnClickListener { slot.onClick?.invoke() }
        }
        slot = PooledSlot(view = tv, bg = bg)
        chipPool.add(slot)
        chipRow.addView(
            tv,
            LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
                marginEnd = chipMarginEndPx
            },
        )
        return slot
    }

    private fun colorsAndLabelForIssue(issue: McPheeIssue): Pair<Int, String> {
        val bg = when (issue.classification) {
            "misspelled" -> misspelledBg
            "unknown" -> unknownBg
            "culture" -> cultureBg
            "doublespace" -> doubleSpaceBg
            "echo" -> echoBg
            "obscure" -> obscureBg
            "caps", "capitalization", "punctuation" -> capsBg
            else -> btnSurface
        }
        val label = when {
            issue.kind == "echo" -> "\u21bb ${issue.value} (\u00d7${issue.count})"
            issue.kind == "obscure" -> "\u25c6 ${issue.value} (\u00d7${issue.count})"
            issue.kind == "doublespace" -> {
                val targetLen = issue.bestFix?.to?.length ?: 1
                "${issue.value.length}sp\u2192${targetLen}sp"
            }
            issue.bestFix != null -> "${issue.value}\u2192${issue.bestFix.to}"
            issue.suggestions.isNotEmpty() -> "${issue.value} (${issue.suggestions.first().to}?)"
            else -> issue.value
        }
        return bg to label
    }

    private fun makeDrawable(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = cornerPx
    }

    private fun makeActionChip(label: String, bg: GradientDrawable, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(textPrimary)
            setPadding(chipPadH, 0, chipPadH, 0)
            minWidth = dp(40)
            background = bg
            setOnClickListener { onClick() }
        }
    }

    private fun styleReusableChip(
        view: TextView,
        bg: GradientDrawable,
        bgColor: Int,
        fgColor: Int,
        highlighted: Boolean,
        strokeColor: Int? = null,
    ) {
        if (view.currentTextColor != fgColor) {
            view.setTextColor(fgColor)
        }
        bg.setColor(bgColor)
        if (highlighted) {
            bg.setStroke(strokeHighlightPx, accentColor)
        } else if (strokeColor != null) {
            bg.setStroke(strokeThinPx, strokeColor)
        } else {
            bg.setStroke(0, 0)
        }
    }

    private fun setTextIfChanged(view: TextView, text: String) {
        if (view.text?.toString() != text) {
            view.text = text
        }
    }

    private fun dp(v: Int): Int = (v * density).toInt()
    private fun dp(v: Float): Int = (v * density).toInt()

    companion object {
        private const val INITIAL_POOL_SIZE = 8
        private const val MAX_STRIP_CHIPS = 16
    }
}
