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
import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.R

/**
 * Live, stateful keyboard-changing dock positioned directly above the active typing keys.
 *
 * Unlike full-height drawers ([McpheePanelView], [ClipboardPanelView]), this dock keeps
 * [KeyboardView] and [UnifiedToolAreaView] visible and typable underneath so Ernest can tap
 * through layouts (`R1`-`R5`, `A1`-`A3`, `Classic`), step `◀`/`▶`, A/B swap `⇄`, and toggle
 * height, number row, Voronoi adaptation, swipe, and autocorrect while seeing and testing the
 * real keyboard live in place. Stays open across switches until explicitly dismissed with `Done`.
 */
class LayoutSwitcherBarView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onSelectQwertyDesign(design: PrefsStore.QwertyDesign)
        fun onStepQwertyDesign(delta: Int)
        fun onSwapPreviousDesign()
        fun onSelectHeightPreset(preset: PrefsStore.HeightPreset)
        fun onToggleNumberRow()
        fun onToggleToolRow() {}
        fun onToggleSuggestionRow() {}
        fun onToggleAlphabeticalWithinKey() {}
        fun onToggleSpreadKeyLetters() {}
        fun onToggleVowelAccent() {}
        fun onToggleMuteRareLetters() {}
        fun onToggleAlwaysUppercaseKeys() {}
        fun onSelectTouchAdaptMode(mode: PrefsStore.TouchAdaptMode)
        fun onToggleSlideTyping()
        fun onToggleAutoCorrect()
        fun onToggleAutoCap()
        fun onToggleHaptics()
        fun onOpenSettings()
        fun onCloseLayoutChanger()
    }

    var listener: Listener? = null

    private data class StyledPill(
        val view: TextView,
        val bg: GradientDrawable,
    )

    private val density = resources.displayMetrics.density
    private val bgBar = ContextCompat.getColor(context, R.color.toolbar_background)
    private val bgDeck = ContextCompat.getColor(context, R.color.keyboard_background)
    private val cardColor = ContextCompat.getColor(context, R.color.key_background)
    private val specialColor = ContextCompat.getColor(context, R.color.key_special_background)
    private val accentColor = ContextCompat.getColor(context, R.color.key_action_background)
    private val borderColor = ContextCompat.getColor(context, R.color.key_border)
    private val textPrimary = ContextCompat.getColor(context, R.color.text_primary)
    private val textSecondary = ContextCompat.getColor(context, R.color.text_secondary)
    private val textOnAccent = ContextCompat.getColor(context, R.color.text_on_accent)

    private val strokePx = dp(1).coerceAtLeast(1)
    private val cornerPx = dp(7).toFloat()

    private val summaryText: TextView
    private val detailsText: TextView
    private val statsText: TextView
    private val swapBtn: StyledPill
    private val designScroll: HorizontalScrollView
    private val designPills = LinkedHashMap<PrefsStore.QwertyDesign, StyledPill>()
    private val heightPills = LinkedHashMap<PrefsStore.HeightPreset, StyledPill>()
    private val numRowPill: StyledPill
    private val toolRowPill: StyledPill
    private val suggestRowPill: StyledPill
    private val alphaKeysPill: StyledPill
    private val spreadPill: StyledPill
    private val vowelAccentPill: StyledPill
    private val dimRarePill: StyledPill
    private val capsKeysPill: StyledPill
    private val adaptPills = LinkedHashMap<PrefsStore.TouchAdaptMode, StyledPill>()
    private val swipePill: StyledPill
    private val autoCorrectPill: StyledPill
    private val autoCapPill: StyledPill
    private val hapticsPill: StyledPill

    private var lastSnapshot: KeyboardChangerState.Snapshot? = null
    private var lastScrolledDesign: PrefsStore.QwertyDesign? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(bgDeck)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

        // Band 1 (36dp): [◀] [▶]  Active layout summary  [⇄ Prev] [⚙] [Done]
        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bgBar)
            setPadding(dp(4), dp(3), dp(4), dp(3))
        }
        val prevBtn = makePill("\u25c0", minW = dp(32), padH = dp(6), heightPx = dp(30), textSp = 12f) {
            listener?.onStepQwertyDesign(-1)
        }.also {
            it.view.contentDescription = "Previous keyboard layout"
            applyStyle(it, bg = specialColor, fg = textPrimary, bold = true, stroke = borderColor)
        }
        val nextBtn = makePill("\u25b6", minW = dp(32), padH = dp(6), heightPx = dp(30), textSp = 12f) {
            listener?.onStepQwertyDesign(1)
        }.also {
            it.view.contentDescription = "Next keyboard layout"
            applyStyle(it, bg = specialColor, fg = textPrimary, bold = true, stroke = borderColor)
        }
        headerRow.addView(prevBtn.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(3) })
        headerRow.addView(nextBtn.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(6) })

        summaryText = TextView(context).apply {
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(textPrimary)
            typeface = Typeface.DEFAULT_BOLD
        }
        headerRow.addView(summaryText, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(4) })

        swapBtn = makePill("\u21c4", minW = dp(44), padH = dp(7), heightPx = dp(30), textSp = 12f) {
            listener?.onSwapPreviousDesign()
        }.also {
            it.view.contentDescription = "Swap to previous keyboard layout"
            it.view.visibility = View.GONE
            applyStyle(it, bg = cardColor, fg = textPrimary, bold = true, stroke = borderColor)
        }
        headerRow.addView(swapBtn.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        val settingsBtn = makePill("\u2699", minW = dp(32), padH = dp(6), heightPx = dp(30), textSp = 13.5f) {
            listener?.onOpenSettings()
        }.also {
            it.view.contentDescription = "Open full keyboard settings"
            applyStyle(it, bg = cardColor, fg = textPrimary, bold = false, stroke = borderColor)
        }
        headerRow.addView(settingsBtn.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        val doneBtn = makePill("Done", minW = dp(46), padH = dp(9), heightPx = dp(30), textSp = 12.5f) {
            listener?.onCloseLayoutChanger()
        }.also {
            it.view.contentDescription = "Close keyboard layout changer"
            applyStyle(it, bg = accentColor, fg = textOnAccent, bold = true, stroke = null)
        }
        headerRow.addView(doneBtn.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)))
        addView(headerRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(36)))

        // Band 2 (40dp): Horizontal scrollable stateful layout chips (C1..C8 Combinables | R1..R5 | A1..A3, Classic)
        val designRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(3), dp(4), dp(3))
        }
        val (combinable, experimental, standard) = KeyboardChangerState.designTiers()
        val groups = listOf(combinable, experimental, standard).filter { it.isNotEmpty() }
        groups.forEachIndexed { gIdx, group ->
            group.forEachIndexed { idx, design ->
                val pill = makePill(design.shortLabel, minW = dp(64), padH = dp(10), heightPx = dp(34), textSp = 13f) {
                    listener?.onSelectQwertyDesign(design)
                }
                designPills[design] = pill
                val isVeryLast = gIdx == groups.lastIndex && idx == group.lastIndex
                designRow.addView(
                    pill.view,
                    LayoutParams(LayoutParams.WRAP_CONTENT, dp(34)).apply {
                        marginEnd = when {
                            isVeryLast -> 0
                            idx == group.lastIndex -> dp(4)
                            else -> dp(5)
                        }
                    },
                )
            }
            if (gIdx < groups.lastIndex) {
                designRow.addView(makeVerticalDivider(dp(22)))
            }
        }
        designScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(designRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        addView(designScroll, LayoutParams(LayoutParams.MATCH_PARENT, dp(40)))

        // Band 2b: Authoritative selected-layout info, details, and real live telemetry stats card
        val infoCardBg = GradientDrawable().apply {
            setColor(cardColor)
            setStroke(strokePx, borderColor)
            cornerRadius = cornerPx
        }
        val infoCard = LinearLayout(context).apply {
            orientation = VERTICAL
            background = infoCardBg
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        detailsText = TextView(context).apply {
            textSize = 11.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(textPrimary)
        }
        statsText = TextView(context).apply {
            textSize = 10.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(textSecondary)
            typeface = Typeface.MONOSPACE
        }
        infoCard.addView(detailsText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        infoCard.addView(statsText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2)
        })
        addView(infoCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(4)
            marginEnd = dp(4)
            bottomMargin = dp(3)
        })

        // Band 3 (36dp): Live geometry & typing feel toggles (Height | Num Row | Touch Adapt | Swipe | Auto | Caps | Vib)
        val optionsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }
        PrefsStore.HeightPreset.entries.forEachIndexed { idx, preset ->
            val pill = makePill(preset.label, minW = dp(52), padH = dp(8), heightPx = dp(30), textSp = 12f) {
                listener?.onSelectHeightPreset(preset)
            }
            heightPills[preset] = pill
            optionsRow.addView(
                pill.view,
                LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply {
                    marginEnd = if (idx == PrefsStore.HeightPreset.entries.lastIndex) dp(3) else dp(4)
                },
            )
        }
        optionsRow.addView(makeVerticalDivider(dp(18)))

        numRowPill = makePill("Num Row", minW = dp(62), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleNumberRow()
        }
        optionsRow.addView(numRowPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        toolRowPill = makePill("Tools Row", minW = dp(68), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleToolRow()
        }
        optionsRow.addView(toolRowPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        suggestRowPill = makePill("Suggest Row", minW = dp(78), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleSuggestionRow()
        }
        optionsRow.addView(suggestRowPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        alphaKeysPill = makePill("A-Z Keys", minW = dp(64), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleAlphabeticalWithinKey()
        }
        optionsRow.addView(alphaKeysPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        spreadPill = makePill("Spread", minW = dp(56), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleSpreadKeyLetters()
        }
        optionsRow.addView(spreadPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        vowelAccentPill = makePill("Vowels", minW = dp(56), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleVowelAccent()
        }
        optionsRow.addView(vowelAccentPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        dimRarePill = makePill("Dim Rare", minW = dp(66), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleMuteRareLetters()
        }
        optionsRow.addView(dimRarePill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        capsKeysPill = makePill("CAPS", minW = dp(48), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleAlwaysUppercaseKeys()
        }
        optionsRow.addView(capsKeysPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(3) })
        optionsRow.addView(makeVerticalDivider(dp(18)))

        PrefsStore.TouchAdaptMode.entries.forEachIndexed { idx, mode ->
            val short = when (mode) {
                PrefsStore.TouchAdaptMode.OFF -> "Uniform"
                PrefsStore.TouchAdaptMode.INVISIBLE -> "Invis Adapt"
                PrefsStore.TouchAdaptMode.VISIBLE -> "Vis Adapt"
                PrefsStore.TouchAdaptMode.DIAGNOSTIC -> "Diag Dots"
            }
            val pill = makePill(short, minW = dp(56), padH = dp(8), heightPx = dp(30), textSp = 12f) {
                listener?.onSelectTouchAdaptMode(mode)
            }
            adaptPills[mode] = pill
            optionsRow.addView(
                pill.view,
                LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply {
                    marginEnd = if (idx == PrefsStore.TouchAdaptMode.entries.lastIndex) dp(3) else dp(4)
                },
            )
        }
        optionsRow.addView(makeVerticalDivider(dp(18)))

        swipePill = makePill("Swipe", minW = dp(52), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleSlideTyping()
        }
        optionsRow.addView(swipePill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        autoCorrectPill = makePill("AutoCorrect", minW = dp(72), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleAutoCorrect()
        }
        optionsRow.addView(autoCorrectPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        autoCapPill = makePill("AutoCap", minW = dp(58), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleAutoCap()
        }
        optionsRow.addView(autoCapPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        hapticsPill = makePill("Haptics", minW = dp(54), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleHaptics()
        }
        optionsRow.addView(hapticsPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)))

        val optionsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(optionsRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        addView(optionsScroll, LayoutParams(LayoutParams.MATCH_PARENT, dp(36)))

        val bottomDivider = View(context).apply {
            setBackgroundColor(borderColor)
        }
        addView(bottomDivider, LayoutParams(LayoutParams.MATCH_PARENT, strokePx))
    }

    fun render(snapshot: KeyboardChangerState.Snapshot) {
        if (snapshot == lastSnapshot) return
        val designChanged = lastSnapshot?.design != snapshot.design
        lastSnapshot = snapshot

        summaryText.text = KeyboardChangerState.headerSummary(snapshot.design, snapshot.slideTypingEnabled)
        detailsText.text = KeyboardChangerState.detailsLine(snapshot.design)
        statsText.text = KeyboardChangerState.statsLine(snapshot.selectedStats)

        val swapTarget = snapshot.swapTarget
        if (swapTarget != null) {
            swapBtn.view.visibility = View.VISIBLE
            swapBtn.view.text = "\u21c4 ${swapTarget.chipCode}"
            swapBtn.view.contentDescription = "Swap back to ${swapTarget.shortLabel}"
        } else {
            swapBtn.view.visibility = View.GONE
        }

        designPills.forEach { (design, pill) ->
            val selected = design == snapshot.design
            val targetLabel = if (selected) "\u2713 ${design.shortLabel}" else design.shortLabel
            if (pill.view.text?.toString() != targetLabel) {
                pill.view.text = targetLabel
            }
            applyStyle(
                pill = pill,
                bg = if (selected) accentColor else cardColor,
                fg = if (selected) textOnAccent else textPrimary,
                bold = selected,
                stroke = if (selected) null else borderColor,
            )
        }

        heightPills.forEach { (preset, pill) ->
            val selected = preset == snapshot.heightPreset
            applyStyle(
                pill = pill,
                bg = if (selected) accentColor else cardColor,
                fg = if (selected) textOnAccent else textPrimary,
                bold = selected,
                stroke = if (selected) null else borderColor,
            )
        }

        applyStyle(
            pill = numRowPill,
            bg = if (snapshot.numberRowEnabled) accentColor else cardColor,
            fg = if (snapshot.numberRowEnabled) textOnAccent else textPrimary,
            bold = snapshot.numberRowEnabled,
            stroke = if (snapshot.numberRowEnabled) null else borderColor,
        )

        applyStyle(
            pill = toolRowPill,
            bg = if (snapshot.showToolRow) accentColor else cardColor,
            fg = if (snapshot.showToolRow) textOnAccent else textPrimary,
            bold = snapshot.showToolRow,
            stroke = if (snapshot.showToolRow) null else borderColor,
        )

        applyStyle(
            pill = suggestRowPill,
            bg = if (snapshot.showSuggestionRow) accentColor else cardColor,
            fg = if (snapshot.showSuggestionRow) textOnAccent else textPrimary,
            bold = snapshot.showSuggestionRow,
            stroke = if (snapshot.showSuggestionRow) null else borderColor,
        )

        applyStyle(
            pill = alphaKeysPill,
            bg = if (snapshot.alphabeticalWithinKey) accentColor else cardColor,
            fg = if (snapshot.alphabeticalWithinKey) textOnAccent else textPrimary,
            bold = snapshot.alphabeticalWithinKey,
            stroke = if (snapshot.alphabeticalWithinKey) null else borderColor,
        )

        applyStyle(
            pill = spreadPill,
            bg = if (snapshot.spreadKeyLetters) accentColor else cardColor,
            fg = if (snapshot.spreadKeyLetters) textOnAccent else textPrimary,
            bold = snapshot.spreadKeyLetters,
            stroke = if (snapshot.spreadKeyLetters) null else borderColor,
        )

        applyStyle(
            pill = vowelAccentPill,
            bg = if (snapshot.vowelAccentEnabled) accentColor else cardColor,
            fg = if (snapshot.vowelAccentEnabled) textOnAccent else textPrimary,
            bold = snapshot.vowelAccentEnabled,
            stroke = if (snapshot.vowelAccentEnabled) null else borderColor,
        )

        applyStyle(
            pill = dimRarePill,
            bg = if (snapshot.muteRareLetters) accentColor else cardColor,
            fg = if (snapshot.muteRareLetters) textOnAccent else textPrimary,
            bold = snapshot.muteRareLetters,
            stroke = if (snapshot.muteRareLetters) null else borderColor,
        )

        applyStyle(
            pill = capsKeysPill,
            bg = if (snapshot.alwaysUppercaseKeys) accentColor else cardColor,
            fg = if (snapshot.alwaysUppercaseKeys) textOnAccent else textPrimary,
            bold = snapshot.alwaysUppercaseKeys,
            stroke = if (snapshot.alwaysUppercaseKeys) null else borderColor,
        )

        adaptPills.forEach { (mode, pill) ->
            val selected = mode == snapshot.touchAdaptMode
            applyStyle(
                pill = pill,
                bg = if (selected) accentColor else cardColor,
                fg = if (selected) textOnAccent else textPrimary,
                bold = selected,
                stroke = if (selected) null else borderColor,
            )
        }

        val swipeSupported = snapshot.design.supportsQwertySwipe
        val swipeLabel = if (swipeSupported) "Swipe" else "Swipe (QW)"
        if (swipePill.view.text?.toString() != swipeLabel) {
            swipePill.view.text = swipeLabel
        }
        swipePill.view.alpha = if (swipeSupported) 1f else 0.48f
        val swipeActive = swipeSupported && snapshot.slideTypingEnabled
        applyStyle(
            pill = swipePill,
            bg = if (swipeActive) accentColor else cardColor,
            fg = if (swipeActive) textOnAccent else if (swipeSupported) textPrimary else textSecondary,
            bold = swipeActive,
            stroke = if (swipeActive) null else borderColor,
        )

        applyStyle(
            pill = autoCorrectPill,
            bg = if (snapshot.autoCorrectEnabled) accentColor else cardColor,
            fg = if (snapshot.autoCorrectEnabled) textOnAccent else textPrimary,
            bold = snapshot.autoCorrectEnabled,
            stroke = if (snapshot.autoCorrectEnabled) null else borderColor,
        )

        applyStyle(
            pill = autoCapPill,
            bg = if (snapshot.autoCapEnabled) accentColor else cardColor,
            fg = if (snapshot.autoCapEnabled) textOnAccent else textPrimary,
            bold = snapshot.autoCapEnabled,
            stroke = if (snapshot.autoCapEnabled) null else borderColor,
        )

        applyStyle(
            pill = hapticsPill,
            bg = if (snapshot.hapticsEnabled) accentColor else cardColor,
            fg = if (snapshot.hapticsEnabled) textOnAccent else textPrimary,
            bold = snapshot.hapticsEnabled,
            stroke = if (snapshot.hapticsEnabled) null else borderColor,
        )

        if (designChanged || lastScrolledDesign != snapshot.design) {
            lastScrolledDesign = snapshot.design
            scrollDesignIntoView(snapshot.design)
        }
    }

    override fun setVisibility(visibility: Int) {
        val wasVisible = this.visibility == View.VISIBLE
        super.setVisibility(visibility)
        if (!wasVisible && visibility == View.VISIBLE) {
            lastSnapshot?.design?.let { scrollDesignIntoView(it) }
        }
    }

    private fun scrollDesignIntoView(design: PrefsStore.QwertyDesign) {
        val target = designPills[design]?.view ?: return
        designScroll.post {
            val viewW = designScroll.width
            if (viewW <= 0) return@post
            val centeredX = (target.left + target.width / 2 - viewW / 2).coerceAtLeast(0)
            designScroll.smoothScrollTo(centeredX, 0)
        }
    }

    private fun makePill(
        label: String,
        minW: Int,
        padH: Int,
        heightPx: Int,
        textSp: Float,
        onClick: () -> Unit,
    ): StyledPill {
        val bg = GradientDrawable().apply {
            cornerRadius = cornerPx
        }
        val tv = TextView(context).apply {
            text = label
            textSize = textSp
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            minWidth = minW
            minHeight = heightPx
            setPadding(padH, 0, padH, 0)
            background = bg
            setOnClickListener { onClick() }
        }
        return StyledPill(tv, bg)
    }

    private fun applyStyle(
        pill: StyledPill,
        bg: Int,
        fg: Int,
        bold: Boolean,
        stroke: Int?,
    ) {
        pill.bg.setColor(bg)
        if (stroke != null) {
            pill.bg.setStroke(strokePx, stroke)
        } else {
            pill.bg.setStroke(0, 0)
        }
        if (pill.view.currentTextColor != fg) {
            pill.view.setTextColor(fg)
        }
        val tf = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        if (pill.view.typeface != tf) {
            pill.view.typeface = tf
        }
    }

    private fun makeVerticalDivider(heightPx: Int): View = View(context).apply {
        setBackgroundColor(borderColor)
        layoutParams = LayoutParams(strokePx, heightPx).apply {
            marginStart = dp(2)
            marginEnd = dp(6)
        }
    }

    private fun dp(v: Int): Int = (v * density).toInt()
}
