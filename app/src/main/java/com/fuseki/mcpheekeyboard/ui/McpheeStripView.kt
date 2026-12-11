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
import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeBackwardFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeRuntimeHolder
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import java.util.Locale

/**
 * 44dp top strip above the keys showing McPhee status, backward-fix button,
 * live active-word suggestions, prior-typo alternative fixes, scrollable McPhee issue chips
 * (or recent clips when clean), Undo, Clipboard toggle, and Settings.
 */
class McpheeStripView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onToggleMcpheePanel()
        fun onRetryMcpheeInit()
        fun onApplyBackwardFix()
        fun onApplyBackwardAlternative(fix: McPheeFix)
        fun onUndoLastMcpheeEdit()
        fun onSwipeAlternativeClicked(word: String)
        fun onActiveSuggestionClicked(suggestion: TapSuggestion)
        fun onIssueChipClicked(issue: McPheeIssue)
        fun onClipChipClicked(clip: ClipItem)
        fun onToggleClipboardPanel()
        fun onOpenSettings()
    }

    var listener: Listener? = null

    private val statusBtn: TextView
    private val backwardFixBtn: TextView
    private val chipScroll: HorizontalScrollView
    private val chipRow: LinearLayout
    private val clipboardBtn: TextView
    private val settingsBtn: TextView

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
    private val specialBg = ContextCompat.getColor(context, R.color.key_special_background)
    private val misspelledBg = ContextCompat.getColor(context, R.color.mcphee_misspelled_bg)

    private var runtimeStatus: McPheeRuntimeHolder.Status = McPheeRuntimeHolder.Status.IDLE
    private var analysis: McPheeAnalysis? = null
    private var backwardFix: McPheeBackwardFix? = null
    private var recentClips: List<ClipItem> = emptyList()
    private var swipeAlternatives: List<String> = emptyList()
    private var activeSuggestions: List<TapSuggestion> = emptyList()
    private var activeWord: String? = null
    private var hasUndo: Boolean = false
    private var undoLabel: String? = null
    private var fieldDisabledReason: String? = null
    private var activeMcpheePanel: Boolean = false
    private var activeClipPanel: Boolean = false

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(bgStrip)
        val padH = dp(4)
        setPadding(padH, dp(3), padH, dp(3))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(44))

        statusBtn = makeActionChip("\u2026") {
            if (runtimeStatus == McPheeRuntimeHolder.Status.ERROR) {
                listener?.onRetryMcpheeInit()
            } else {
                listener?.onToggleMcpheePanel()
            }
        }
        addView(statusBtn, LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)).apply {
            marginEnd = dp(4)
        })

        backwardFixBtn = makeActionChip("Fix") {
            listener?.onApplyBackwardFix()
        }.apply {
            visibility = View.GONE
        }
        addView(backwardFixBtn, LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)).apply {
            marginEnd = dp(4)
        })

        chipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(chipRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        addView(chipScroll, LayoutParams(0, dp(36), 1f))

        clipboardBtn = makeActionChip("Clip") {
            listener?.onToggleClipboardPanel()
        }
        addView(clipboardBtn, LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)).apply {
            marginStart = dp(4)
        })

        settingsBtn = makeActionChip("\u2699") {
            listener?.onOpenSettings()
        }
        addView(settingsBtn, LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)).apply {
            marginStart = dp(4)
        })
    }

    fun render(
        runtimeState: McPheeRuntimeHolder.RuntimeState,
        analysis: McPheeAnalysis?,
        backwardFix: McPheeBackwardFix?,
        recentClips: List<ClipItem>,
        hasUndo: Boolean,
        fieldDisabledReason: String?,
        activeMcpheePanel: Boolean,
        activeClipPanel: Boolean,
        swipeAlternatives: List<String> = emptyList(),
        activeSuggestions: List<TapSuggestion> = emptyList(),
        activeWord: String? = null,
        undoLabel: String? = null,
    ) {
        this.runtimeStatus = runtimeState.status
        this.analysis = analysis
        this.backwardFix = backwardFix
        this.recentClips = recentClips
        this.hasUndo = hasUndo
        this.undoLabel = undoLabel
        this.fieldDisabledReason = fieldDisabledReason
        this.activeMcpheePanel = activeMcpheePanel
        this.activeClipPanel = activeClipPanel
        this.swipeAlternatives = swipeAlternatives
        this.activeSuggestions = activeSuggestions
        this.activeWord = activeWord

        renderStatusButton(runtimeState)
        renderBackwardFixButton()
        renderPanelToggles()
        renderChips()
    }

    private fun renderStatusButton(runtimeState: McPheeRuntimeHolder.RuntimeState) {
        when (runtimeState.status) {
            McPheeRuntimeHolder.Status.IDLE,
            McPheeRuntimeHolder.Status.LOADING -> {
                statusBtn.text = "\u2026"
                styleChip(statusBtn, btnSurface, textSecondary, activeMcpheePanel)
            }
            McPheeRuntimeHolder.Status.ERROR -> {
                statusBtn.text = "! Retry"
                styleChip(statusBtn, errColor, textOnAccent, false)
            }
            McPheeRuntimeHolder.Status.READY -> {
                val count = analysis?.counts?.total ?: 0
                if (fieldDisabledReason != null) {
                    statusBtn.text = "\u2014"
                    styleChip(statusBtn, btnSurface, textSecondary, activeMcpheePanel)
                } else if (count == 0) {
                    statusBtn.text = "\u2713"
                    styleChip(statusBtn, btnSurface, okColor, activeMcpheePanel)
                } else {
                    statusBtn.text = "\u2713 $count"
                    val badgeColor = when {
                        (analysis?.counts?.misspelled ?: 0) > 0 -> ContextCompat.getColor(context, R.color.mcphee_misspelled_bg)
                        (analysis?.counts?.echo ?: 0) + (analysis?.counts?.obscure ?: 0) > 0 ->
                            ContextCompat.getColor(context, R.color.mcphee_echo_bg)
                        else -> ContextCompat.getColor(context, R.color.mcphee_unknown_bg)
                    }
                    styleChip(statusBtn, badgeColor, textPrimary, activeMcpheePanel)
                }
            }
        }
    }

    private fun renderBackwardFixButton() {
        val bf = backwardFix
        if (fieldDisabledReason == null && bf != null && bf.found && bf.to.isNotEmpty()) {
            backwardFixBtn.visibility = View.VISIBLE
            backwardFixBtn.maxWidth = dp(136)
            backwardFixBtn.maxLines = 1
            backwardFixBtn.ellipsize = TextUtils.TruncateAt.END
            backwardFixBtn.text = "Fix\u2192${bf.to}"
            val bg = if (bf.automatic) specialBg else misspelledBg
            styleChip(backwardFixBtn, bg, textPrimary, !bf.automatic)
        } else {
            backwardFixBtn.visibility = View.GONE
        }
    }

    private fun renderPanelToggles() {
        styleChip(clipboardBtn, btnSurface, textPrimary, activeClipPanel)
        styleChip(settingsBtn, btnSurface, textPrimary, false)
    }

    private fun renderChips() {
        chipRow.removeAllViews()

        if (hasUndo) {
            val undoChip = makeStripChip(undoLabel ?: "Undo", specialBg, textPrimary, bold = true) {
                listener?.onUndoLastMcpheeEdit()
            }
            chipRow.addView(undoChip, chipParams())
        }

        var showedPrimaryContent = false

        if (swipeAlternatives.isNotEmpty()) {
            showedPrimaryContent = true
            for (word in swipeAlternatives) {
                val altChip = makeStripChip(word, swipeCandidateBg, textPrimary, bold = false) {
                    listener?.onSwipeAlternativeClicked(word)
                }
                chipRow.addView(altChip, chipParams())
            }
        } else if (fieldDisabledReason == null && activeSuggestions.isNotEmpty()) {
            showedPrimaryContent = true
            activeSuggestions.forEachIndexed { idx, sug ->
                val isAutoTop = idx == 0 && sug.autoCommit
                val bg = if (isAutoTop) swipeCandidateBg else btnSurface
                val chip = makeStripChip(
                    label = sug.word,
                    bgColor = bg,
                    fgColor = textPrimary,
                    bold = (idx == 0),
                    highlighted = isAutoTop,
                ) {
                    listener?.onActiveSuggestionClicked(sug)
                }
                chipRow.addView(chip, chipParams())
            }
        }

        if (runtimeStatus == McPheeRuntimeHolder.Status.ERROR) {
            val errChip = makeStripChip("McPhee load error (tap Retry)", errColor, textOnAccent, bold = false) {
                listener?.onRetryMcpheeInit()
            }
            chipRow.addView(errChip, chipParams())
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
                    val tagView = TextView(context).apply {
                        text = "${bf.from}:"
                        setTextColor(textSecondary)
                        textSize = 11.5f
                        maxLines = 1
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(4), 0, dp(4), 0)
                    }
                    chipRow.addView(tagView, LayoutParams(LayoutParams.WRAP_CONTENT, dp(34)))
                }
                showedPrimaryContent = true
                for (alt in priorAlts) {
                    val altChip = makeStripChip(alt.to, misspelledBg, textPrimary, bold = false) {
                        listener?.onApplyBackwardAlternative(alt)
                    }
                    chipRow.addView(altChip, chipParams())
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
                val chip = makeStripChip(text, bg, textPrimary, bold = issue.bestFix != null) {
                    listener?.onIssueChipClicked(issue)
                }
                chipRow.addView(chip, chipParams())
            }
        }

        if (showedPrimaryContent) {
            return
        }

        if (recentClips.isNotEmpty()) {
            for (clip in recentClips.take(3)) {
                val label = (if (clip.isPinned) "\u2605 " else "") + clip.preview(24)
                val chip = makeStripChip(label, btnSurface, textSecondary, bold = false) {
                    listener?.onClipChipClicked(clip)
                }
                chipRow.addView(chip, chipParams())
            }
            return
        }

        val hint = if (fieldDisabledReason != null) {
            fieldDisabledReason!!
        } else if (runtimeStatus == McPheeRuntimeHolder.Status.READY) {
            "McPhee ready"
        } else {
            "Loading McPhee\u2026"
        }
        val labelView = TextView(context).apply {
            text = hint
            setTextColor(textSecondary)
            textSize = 12f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(6), 0)
        }
        chipRow.addView(labelView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    private fun colorsAndLabelForIssue(issue: McPheeIssue): Pair<Int, String> {
        val bgRes = when (issue.classification) {
            "misspelled" -> R.color.mcphee_misspelled_bg
            "unknown" -> R.color.mcphee_unknown_bg
            "culture" -> R.color.mcphee_culture_bg
            "doublespace" -> R.color.mcphee_doublespace_bg
            "echo" -> R.color.mcphee_echo_bg
            "obscure" -> R.color.mcphee_obscure_bg
            "caps", "capitalization", "punctuation" -> R.color.mcphee_caps_bg
            else -> R.color.key_background
        }
        val bg = ContextCompat.getColor(context, bgRes)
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

    private fun makeActionChip(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(textPrimary)
            setPadding(dp(10), 0, dp(10), 0)
            minWidth = dp(36)
            setOnClickListener { onClick() }
        }
    }

    private fun makeStripChip(
        label: String,
        bgColor: Int,
        fgColor: Int,
        bold: Boolean,
        highlighted: Boolean = false,
        onClick: () -> Unit,
    ): TextView {
        return TextView(context).apply {
            text = label
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
            styleChip(this, bgColor, fgColor, highlighted)
            setOnClickListener { onClick() }
        }
    }

    private fun styleChip(view: TextView, bgColor: Int, fgColor: Int, highlighted: Boolean) {
        view.setTextColor(fgColor)
        view.background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(6).toFloat()
            if (highlighted) {
                setStroke(dp(1.5f), accentColor)
            }
        }
    }

    private fun chipParams(): LayoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(34)).apply {
        marginEnd = dp(5)
    }

    private fun dp(v: Int): Int = (v * density).toInt()
    private fun dp(v: Float): Int = (v * density).toInt()
}
