package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeBackwardFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssueCategory
import com.fuseki.mcpheekeyboard.mcphee.McPheeRuntimeHolder

/**
 * Row 2 (38dp): dedicated strictly to start-to-end full-message McPhee review fixes,
 * McPhee Mode toggle badge, Clipboard drawer toggle, and compact Settings gear.
 *
 * Active-word typing suggestions live separately in Row 3 ([ActiveWordStripView]) so
 * whole-message issues and active-word completions never contend for the same row.
 */
class McpheeStripView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onToggleMcpheePanel()
        fun onRetryMcpheeInit()
        fun onApplyBackwardFix()
        fun onApplyBackwardAlternative(fix: McPheeFix)
        fun onIssueChipClicked(issue: McPheeIssue)
        fun onToggleAiPanel()
        fun onToggleClipboardPanel()
        fun onToggleLayoutChanger() {}
        fun onQuickSwapPreviousLayout() {}
        fun onOpenSettings()
        fun onToggleVoiceInput() {}
        fun onCancelVoiceInput() {}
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
    private val layoutBtn: TextView
    private val layoutBg: GradientDrawable
    private val aiBtn: TextView
    private val aiBg: GradientDrawable
    private val clipboardBtn: TextView
    private val clipboardBg: GradientDrawable
    private val micBtn: ImageView
    private val micBg: GradientDrawable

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
    private val chipPadH = dp(11)
    private val labelPadH = dp(6)
    private val chipHeightPx = dp(37)
    private val chipMarginEndPx = dp(5)

    private var runtimeStatus: McPheeRuntimeHolder.Status = McPheeRuntimeHolder.Status.IDLE
    private var analysis: McPheeAnalysis? = null
    private var backwardFix: McPheeBackwardFix? = null
    private var activeWordIsUnknown: Boolean = false
    private var fieldDisabledReason: String? = null
    private var transientNotice: String? = null
    private var activeMcpheePanel: Boolean = false
    private var activeAiPanel: Boolean = false
    private var activeClipPanel: Boolean = false
    private var activeLayoutChanger: Boolean = false
    private var activeLayoutCode: String = "A1"
    private var voiceListening: Boolean = false
    private var voicePartialText: String? = null

    private data class RenderSignature(
        val status: McPheeRuntimeHolder.Status,
        val analysis: McPheeAnalysis?,
        val backwardFix: McPheeBackwardFix?,
        val activeWordIsUnknown: Boolean,
        val fieldDisabledReason: String?,
        val transientNotice: String?,
        val activeMcpheePanel: Boolean,
        val activeAiPanel: Boolean,
        val activeClipPanel: Boolean,
        val activeLayoutChanger: Boolean,
        val activeLayoutCode: String,
        val voiceListening: Boolean,
        val voicePartialText: String?,
    )

    private var lastScrollKey: Pair<String, String>? = null
    private var lastRenderSignature: RenderSignature? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(bgStrip)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(44))

        val barRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(3), dp(4), dp(3))
        }
        addView(barRow, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        statusBg = makeDrawable()
        statusBtn = makeActionChip("\u2026", statusBg, padH = dp(9), minW = dp(40)) {
            if (runtimeStatus == McPheeRuntimeHolder.Status.ERROR) {
                listener?.onRetryMcpheeInit()
            } else {
                listener?.onToggleMcpheePanel()
            }
        }
        barRow.addView(statusBtn, LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
            marginEnd = dp(4)
        })

        backwardFixBg = makeDrawable()
        backwardFixBtn = makeActionChip("Fix", backwardFixBg, padH = dp(10), minW = dp(44)) {
            listener?.onApplyBackwardFix()
        }.apply {
            maxWidth = dp(184)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        barRow.addView(backwardFixBtn, LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
            marginEnd = dp(4)
        })

        chipRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(1), 0, dp(1), 0)
        }
        chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(chipRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        barRow.addView(chipScroll, LayoutParams(0, chipHeightPx, 1f))

        layoutBg = makeDrawable()
        layoutBtn = makeActionChip("A1", layoutBg, padH = dp(8), minW = dp(38)) {
            listener?.onToggleLayoutChanger()
        }.apply {
            contentDescription = "Keyboard layout changer"
            setOnLongClickListener {
                listener?.onQuickSwapPreviousLayout()
                true
            }
        }
        barRow.addView(layoutBtn, LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
            marginStart = dp(4)
        })

        aiBg = makeDrawable()
        aiBtn = makeActionChip("AI", aiBg, padH = dp(9), minW = dp(38)) {
            listener?.onToggleAiPanel()
        }
        barRow.addView(aiBtn, LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
            marginStart = dp(4)
        })

        clipboardBg = makeDrawable()
        clipboardBtn = makeActionChip("Clip", clipboardBg, padH = dp(9), minW = dp(44)) {
            listener?.onToggleClipboardPanel()
        }
        barRow.addView(clipboardBtn, LayoutParams(LayoutParams.WRAP_CONTENT, chipHeightPx).apply {
            marginStart = dp(4)
        })

        micBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = (chipHeightPx / 2f)
        }
        micBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_mic)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Voice typing"
            background = micBg
            setOnClickListener { listener?.onToggleVoiceInput() }
        }
        barRow.addView(micBtn, LayoutParams(dp(38), chipHeightPx).apply {
            marginStart = dp(4)
        })

        val divider = View(context).apply {
            setBackgroundColor(keyBorderColor)
        }
        addView(divider, LayoutParams(LayoutParams.MATCH_PARENT, strokeThinPx))

        repeat(INITIAL_POOL_SIZE) { createPooledSlot() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val totalW = MeasureSpec.getSize(widthMeasureSpec)
            val urgentRecovery = voiceListening ||
                runtimeStatus == McPheeRuntimeHolder.Status.ERROR ||
                !transientNotice.isNullOrBlank()
            val collapseSecondary = urgentRecovery && totalW < dp(280)
            val secondaryVis = if (collapseSecondary) View.GONE else View.VISIBLE
            if (layoutBtn.visibility != secondaryVis) layoutBtn.visibility = secondaryVis
            if (aiBtn.visibility != secondaryVis) aiBtn.visibility = secondaryVis
            if (clipboardBtn.visibility != secondaryVis) clipboardBtn.visibility = secondaryVis
            // Keep room for status/Layout/AI/Clip/Mic controls and a visible center recovery strip.
            val reservedControlsW = if (collapseSecondary) {
                dp(40 + 38 + 16)
            } else {
                dp(40 + 38 + 38 + 44 + 38 + 32)
            }
            val minCenterStripW = dp(76)
            val allowedFixW = (totalW - reservedControlsW - minCenterStripW).coerceIn(dp(44), dp(184))
            if (backwardFixBtn.maxWidth != allowedFixW) {
                backwardFixBtn.maxWidth = allowedFixW
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun render(
        runtimeState: McPheeRuntimeHolder.RuntimeState,
        analysis: McPheeAnalysis?,
        backwardFix: McPheeBackwardFix?,
        activeWordIsUnknown: Boolean,
        fieldDisabledReason: String?,
        activeMcpheePanel: Boolean,
        activeAiPanel: Boolean,
        activeClipPanel: Boolean,
        transientNotice: String? = null,
        voiceListening: Boolean = false,
        voicePartialText: String? = null,
        activeLayoutChanger: Boolean = false,
        activeLayoutCode: String = "A1",
    ) {
        val signature = RenderSignature(
            status = runtimeState.status,
            analysis = analysis,
            backwardFix = backwardFix,
            activeWordIsUnknown = activeWordIsUnknown,
            fieldDisabledReason = fieldDisabledReason,
            transientNotice = transientNotice,
            activeMcpheePanel = activeMcpheePanel,
            activeAiPanel = activeAiPanel,
            activeClipPanel = activeClipPanel,
            activeLayoutChanger = activeLayoutChanger,
            activeLayoutCode = activeLayoutCode,
            voiceListening = voiceListening,
            voicePartialText = voicePartialText,
        )
        if (signature == lastRenderSignature) return
        lastRenderSignature = signature

        this.runtimeStatus = runtimeState.status
        this.analysis = analysis
        this.backwardFix = backwardFix
        this.activeWordIsUnknown = activeWordIsUnknown
        this.fieldDisabledReason = fieldDisabledReason
        this.transientNotice = transientNotice
        this.activeMcpheePanel = activeMcpheePanel
        this.activeAiPanel = activeAiPanel
        this.activeClipPanel = activeClipPanel
        this.activeLayoutChanger = activeLayoutChanger
        this.activeLayoutCode = activeLayoutCode
        this.voiceListening = voiceListening
        this.voicePartialText = voicePartialText

        val bfPair = backwardFix?.takeIf { it.found }?.let { it.from to it.to }
        val shouldResetScroll = bfPair != lastScrollKey
        lastScrollKey = bfPair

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
                        (curAnalysis?.counts?.grammar ?: 0) > 0 -> cultureBg
                        (curAnalysis?.counts?.echo ?: 0) + (curAnalysis?.counts?.obscure ?: 0) > 0 -> echoBg
                        else -> unknownBg
                    }
                    styleReusableChip(statusBtn, statusBg, badgeColor, textPrimary, activeMcpheePanel)
                } else if (activeWordIsUnknown) {
                    setTextIfChanged(statusBtn, "?")
                    styleReusableChip(statusBtn, statusBg, unknownBg, textPrimary, activeMcpheePanel)
                } else if (curAnalysis == null || analyzedWords == 0) {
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
        val priorityRecoveryVisible = voiceListening ||
            runtimeStatus == McPheeRuntimeHolder.Status.ERROR ||
            !transientNotice.isNullOrEmpty()
        if (!priorityRecoveryVisible && fieldDisabledReason == null && bf != null && bf.found && bf.to.isNotEmpty()) {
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
        setTextIfChanged(layoutBtn, activeLayoutCode)
        layoutBtn.contentDescription = if (activeLayoutChanger) {
            "Close keyboard layout changer ($activeLayoutCode)"
        } else {
            "Open keyboard layout changer ($activeLayoutCode)"
        }
        if (activeLayoutChanger) {
            styleReusableChip(layoutBtn, layoutBg, accentColor, textOnAccent, highlighted = true)
        } else {
            styleReusableChip(layoutBtn, layoutBg, btnSurface, textPrimary, highlighted = false)
        }
        styleReusableChip(aiBtn, aiBg, btnSurface, textPrimary, activeAiPanel)
        styleReusableChip(clipboardBtn, clipboardBg, btnSurface, textPrimary, activeClipPanel)
        if (voiceListening) {
            micBg.setColor(errColor)
            micBg.setStroke(0, 0)
            ImageViewCompat.setImageTintList(micBtn, ColorStateList.valueOf(textOnAccent))
            micBtn.contentDescription = "Stop voice typing"
        } else {
            micBg.setColor(btnSurface)
            micBg.setStroke(strokeThinPx, keyBorderColor)
            ImageViewCompat.setImageTintList(micBtn, ColorStateList.valueOf(textPrimary))
            micBtn.contentDescription = "Voice typing"
        }
    }

    private fun renderChips() {
        var used = 0
        var showedContent = false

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
                tv.textSize = 14f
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
            val stretchCenter = used in 1..3 && (0 until used).none { chipPool[it].isPlainLabel }
            for (i in 0 until used) {
                val tv = chipPool[i].view
                val lp = tv.layoutParams as LayoutParams
                val targetWeight = if (stretchCenter) 1f else 0f
                val targetMarginEnd = if (i == used - 1) 0 else chipMarginEndPx
                if (lp.weight != targetWeight || lp.marginEnd != targetMarginEnd) {
                    lp.width = LayoutParams.WRAP_CONTENT
                    lp.height = chipHeightPx
                    lp.weight = targetWeight
                    lp.marginEnd = targetMarginEnd
                    tv.layoutParams = lp
                }
            }
            for (i in used until chipPool.size) {
                val slot = chipPool[i]
                slot.onClick = null
                if (slot.view.visibility != View.GONE) {
                    slot.view.visibility = View.GONE
                }
            }
        }

        if (voiceListening) {
            val preview = voicePartialText?.takeIf { it.isNotBlank() }
            val label = if (preview != null) "\u25cf $preview" else "\u25cf Listening\u2026"
            bindChip(label, accentColor, textOnAccent, bold = true) {
                listener?.onToggleVoiceInput()
            }
            bindChip("\u2715", btnSurface, errColor, bold = true, strokeColor = keyBorderColor) {
                listener?.onCancelVoiceInput()
            }
            finishSlots()
            return
        }

        val notice = transientNotice
        if (!notice.isNullOrEmpty()) {
            showedContent = true
            bindChip("! $notice", errColor, textOnAccent, bold = false) {
                listener?.onDismissTransientNotice()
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
            val priorAlts = bf.alternatives.filterNot { it.to.equals(bf.to, ignoreCase = true) }.take(3)
            if (priorAlts.isNotEmpty()) {
                showedContent = true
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
            val targetId = bf.issueId
            if (!targetId.isNullOrEmpty()) {
                currentIssues.filterNot { it.id == targetId }
            } else {
                currentIssues.filterNot { it.start == bf.start && it.end == bf.end }
            }
        } else {
            currentIssues
        }
        if (remainingIssues.isNotEmpty()) {
            showedContent = true
            for (issue in remainingIssues) {
                val (bg, text) = colorsAndLabelForIssue(issue)
                bindChip(text, bg, textPrimary, bold = issue.bestFix != null) {
                    listener?.onIssueChipClicked(issue)
                }
            }
        }

        if (!showedContent) {
            val hint = when {
                fieldDisabledReason != null -> fieldDisabledReason!!
                runtimeStatus != McPheeRuntimeHolder.Status.READY -> "Loading McPhee\u2026"
                else -> ""
            }
            if (hint.isNotEmpty()) {
                bindLabel(hint, 11.5f)
            }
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
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT
            gravity = Gravity.CENTER
            setPadding(chipPadH, 0, chipPadH, 0)
            minWidth = dp(52)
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
        val bg = when (issue.category) {
            McPheeIssueCategory.SPELLING -> misspelledBg
            McPheeIssueCategory.GRAMMAR -> cultureBg
            McPheeIssueCategory.UNKNOWN_WORD -> unknownBg
            McPheeIssueCategory.CULTURE -> cultureBg
            McPheeIssueCategory.DOUBLE_SPACE -> doubleSpaceBg
            McPheeIssueCategory.ECHO -> echoBg
            McPheeIssueCategory.OBSCURE_REPEAT -> obscureBg
            McPheeIssueCategory.CAPS_STYLE,
            McPheeIssueCategory.CAPITALIZATION,
            McPheeIssueCategory.PUNCTUATION,
            -> capsBg
            McPheeIssueCategory.OTHER -> btnSurface
        }
        val label = when (issue.category) {
            McPheeIssueCategory.ECHO -> "\u21bb ${issue.value} (\u00d7${issue.count})"
            McPheeIssueCategory.OBSCURE_REPEAT -> "\u25c6 ${issue.value} (\u00d7${issue.count})"
            McPheeIssueCategory.DOUBLE_SPACE -> {
                val targetLen = issue.bestFix?.to?.length ?: 1
                "${issue.value.length}sp\u2192${targetLen}sp"
            }
            McPheeIssueCategory.GRAMMAR -> if (issue.bestFix != null) {
                val shownFrom = if (issue.value.isBlank()) "space" else issue.value
                val shownTo = if (issue.bestFix.to.isEmpty()) "\u2205" else issue.bestFix.to
                "$shownFrom\u2192$shownTo"
            } else {
                issue.value
            }
            McPheeIssueCategory.SPELLING,
            McPheeIssueCategory.UNKNOWN_WORD,
            McPheeIssueCategory.CULTURE,
            McPheeIssueCategory.CAPITALIZATION,
            McPheeIssueCategory.PUNCTUATION,
            McPheeIssueCategory.CAPS_STYLE,
            McPheeIssueCategory.OTHER,
            -> when {
                issue.bestFix != null -> "${issue.value}\u2192${issue.bestFix.to}"
                issue.suggestions.isNotEmpty() -> "${issue.value} (${issue.suggestions.first().to}?)"
                else -> issue.value
            }
        }
        return bg to label
    }

    private fun makeDrawable(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = cornerPx
    }

    private fun makeActionChip(
        label: String,
        bg: GradientDrawable,
        padH: Int,
        minW: Int,
        onClick: () -> Unit,
    ): TextView {
        return TextView(context).apply {
            text = label
            textSize = 13.5f
            typeface = Typeface.DEFAULT
            gravity = Gravity.CENTER
            setTextColor(textPrimary)
            setPadding(padH, 0, padH, 0)
            minWidth = minW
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
        val targetTypeface = if (highlighted) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        if (view.typeface != targetTypeface) {
            view.typeface = targetTypeface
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
