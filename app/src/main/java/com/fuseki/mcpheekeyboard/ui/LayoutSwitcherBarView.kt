package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.R

/**
 * Live 2-layer keyboard-changing dock positioned directly above the active typing keys:
 * - Everyday compact dock: `[◀][▶]`, active layout summary, `[⇄ B]` A/B swap, `[Train]`, `[⚙]`,
 *   `[Done]`, pinned favorites strip, and `[Catalog ▾]` toggle.
 * - Collapsible Family & Lab Catalog: filterable by Active / family / All (19), each layout shown
 *   with a lightweight [LayoutMiniMapView], live telemetry stats, `[Pin]`, and `[Train]`.
 */
class LayoutSwitcherBarView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onSelectQwertyDesign(design: PrefsStore.QwertyDesign)
        fun onStepQwertyDesign(delta: Int)
        fun onSwapPreviousDesign()
        fun onTogglePinDesign(design: PrefsStore.QwertyDesign) {}
        fun onTrainDesign(design: PrefsStore.QwertyDesign) {}
        fun onSelectHeightPreset(preset: PrefsStore.HeightPreset)
        fun onToggleNumberRow()
        fun onToggleToolRow() {}
        fun onToggleSuggestionRow() {}
        fun onToggleAlphabeticalWithinKey() {}
        fun onToggleSpreadKeyLetters() {}
        fun onToggleVowelAccent() {}
        fun onToggleMuteRareLetters() {}
        fun onToggleAlwaysUppercaseKeys() {}
        fun onToggleCenterDot() {}
        fun onAdjustToolRowHeight(deltaDp: Int) {}
        fun onToggleShiftUpLevelsArrows() {}
        fun onToggleShiftUpLevelsDelete() {}
        fun onSelectTouchAdaptMode(mode: PrefsStore.TouchAdaptMode)
        fun onToggleLettersFollow()
        fun onToggleSlideTyping()
        fun onToggleAutoCorrect()
        fun onToggleAutoCap()
        fun onToggleHaptics()
        fun onOpenSettings()
        fun onCloseLayoutChanger()
    }

    private enum class CatalogFilter(val label: String) {
        ACTIVE("Active"),
        COMPACT("Compact"),
        QWERTY("QWERTY"),
        MERGED("Merged"),
        ULTRA("Ultra"),
        SPLIT("Split"),
        ALL("All"),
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
    private val trainBtn: StyledPill
    private val catalogToggleBtn: StyledPill
    private val designRow: LinearLayout
    private val designScroll: HorizontalScrollView
    private val designPills = LinkedHashMap<PrefsStore.QwertyDesign, StyledPill>()
    private var lastDockDesigns: List<PrefsStore.QwertyDesign> = emptyList()

    private val catalogContainer: LinearLayout
    private val catalogFilterPills = LinkedHashMap<CatalogFilter, StyledPill>()
    private val catalogListContainer: LinearLayout
    private var catalogExpanded: Boolean = false
    private var selectedFilter: CatalogFilter = CatalogFilter.ACTIVE

    private val heightPills = LinkedHashMap<PrefsStore.HeightPreset, StyledPill>()
    private val numRowPill: StyledPill
    private val toolRowPill: StyledPill
    private val toolRowShorterPill: StyledPill
    private val toolRowTallerPill: StyledPill
    private val suggestRowPill: StyledPill
    private val alphaKeysPill: StyledPill
    private val spreadPill: StyledPill
    private val vowelAccentPill: StyledPill
    private val dimRarePill: StyledPill
    private val capsKeysPill: StyledPill
    private val centerDotPill: StyledPill
    private val shiftArrowsPill: StyledPill
    private val shiftDeletePill: StyledPill
    private val adaptPills = LinkedHashMap<PrefsStore.TouchAdaptMode, StyledPill>()
    private val lettersFollowPill: StyledPill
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

        // Band 1 (36dp): [◀] [▶]  Active layout summary  [⇄ Prev] [Train] [⚙] [Done]
        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bgBar)
            setPadding(dp(4), dp(3), dp(4), dp(3))
        }
        val prevBtn = makePill("\u25c0", minW = dp(30), padH = dp(6), heightPx = dp(30), textSp = 12f) {
            listener?.onStepQwertyDesign(-1)
        }.also {
            it.view.contentDescription = "Previous keyboard layout"
            applyStyle(it, bg = specialColor, fg = textPrimary, bold = true, stroke = borderColor)
        }
        val nextBtn = makePill("\u25b6", minW = dp(30), padH = dp(6), heightPx = dp(30), textSp = 12f) {
            listener?.onStepQwertyDesign(1)
        }.also {
            it.view.contentDescription = "Next keyboard layout"
            applyStyle(it, bg = specialColor, fg = textPrimary, bold = true, stroke = borderColor)
        }
        headerRow.addView(prevBtn.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(3) })
        headerRow.addView(nextBtn.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(6) })

        summaryText = TextView(context).apply {
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(textPrimary)
            typeface = Typeface.DEFAULT_BOLD
        }
        headerRow.addView(summaryText, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(4) })

        swapBtn = makePill("\u21c4", minW = dp(42), padH = dp(6), heightPx = dp(30), textSp = 11.5f) {
            listener?.onSwapPreviousDesign()
        }.also {
            it.view.contentDescription = "Swap to previous keyboard layout"
            it.view.visibility = View.GONE
            applyStyle(it, bg = cardColor, fg = textPrimary, bold = true, stroke = borderColor)
        }
        headerRow.addView(swapBtn.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(3) })

        trainBtn = makePill("Train", minW = dp(42), padH = dp(7), heightPx = dp(30), textSp = 11.5f) {
            val active = lastSnapshot?.design ?: PrefsStore.QwertyDesign.COMPACT_16_ASTRA
            listener?.onTrainDesign(active)
        }.also {
            it.view.contentDescription = "Train on current keyboard layout"
            applyStyle(it, bg = cardColor, fg = accentColor, bold = true, stroke = borderColor)
        }
        headerRow.addView(trainBtn.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(3) })

        val settingsBtn = makePill("\u2699", minW = dp(30), padH = dp(6), heightPx = dp(30), textSp = 13f) {
            listener?.onOpenSettings()
        }.also {
            it.view.contentDescription = "Open full keyboard settings"
            applyStyle(it, bg = cardColor, fg = textPrimary, bold = false, stroke = borderColor)
        }
        headerRow.addView(settingsBtn.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(3) })

        val doneBtn = makePill("Done", minW = dp(44), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onCloseLayoutChanger()
        }.also {
            it.view.contentDescription = "Close keyboard layout changer"
            applyStyle(it, bg = accentColor, fg = textOnAccent, bold = true, stroke = null)
        }
        headerRow.addView(doneBtn.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)))
        addView(headerRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(36)))

        // Band 2 (40dp): Everyday Pinned Favorites strip + [Catalog ▾] button
        val dockRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(3), dp(4), dp(3))
        }
        designRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        designScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(designRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        dockRow.addView(designScroll, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(4) })

        catalogToggleBtn = makePill("Catalog \u25be", minW = dp(76), padH = dp(8), heightPx = dp(34), textSp = 12f) {
            setCatalogExpanded(!catalogExpanded)
        }.also {
            it.view.contentDescription = "Toggle full layout family and lab catalog"
            applyStyle(it, bg = specialColor, fg = textPrimary, bold = true, stroke = borderColor)
        }
        dockRow.addView(catalogToggleBtn.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(34)))
        addView(dockRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(40)))

        // Band 2-catalog (collapsible): Family / Lab catalog with mini-maps
        catalogContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }
        val filterRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(4))
        }
        CatalogFilter.entries.forEachIndexed { idx, filter ->
            val pill = makePill(filter.label, minW = dp(52), padH = dp(8), heightPx = dp(28), textSp = 11.5f) {
                if (selectedFilter != filter) {
                    selectedFilter = filter
                    renderCatalog()
                }
            }
            catalogFilterPills[filter] = pill
            filterRow.addView(
                pill.view,
                LayoutParams(LayoutParams.WRAP_CONTENT, dp(28)).apply {
                    if (idx < CatalogFilter.entries.lastIndex) marginEnd = dp(4)
                },
            )
        }
        val filterScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(filterRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        catalogContainer.addView(filterScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        catalogListContainer = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        val catalogScroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxH = MeasureSpec.makeMeasureSpec(dp(184), MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, maxH)
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(catalogListContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        catalogContainer.addView(catalogScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(catalogContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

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

        // Band 3 (36dp): Live geometry & typing feel toggles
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

        toolRowShorterPill = makePill("Tools \u2212", minW = dp(52), padH = dp(7), heightPx = dp(30), textSp = 12f) {
            listener?.onAdjustToolRowHeight(-6)
        }.also { it.view.contentDescription = "Make Tools Row shorter" }
        optionsRow.addView(toolRowShorterPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(3) })

        toolRowTallerPill = makePill("Tools +", minW = dp(52), padH = dp(7), heightPx = dp(30), textSp = 12f) {
            listener?.onAdjustToolRowHeight(+6)
        }.also { it.view.contentDescription = "Make Tools Row taller" }
        optionsRow.addView(toolRowTallerPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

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
        optionsRow.addView(capsKeysPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        centerDotPill = makePill("Center Dot", minW = dp(72), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleCenterDot()
        }.also { it.view.contentDescription = "Show subtle center dot in middle of each letter key" }
        optionsRow.addView(centerDotPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        shiftArrowsPill = makePill("Shift\u2192Word", minW = dp(78), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleShiftUpLevelsArrows()
        }.also { it.view.contentDescription = "Shift plus arrows move by whole word or line" }
        optionsRow.addView(shiftArrowsPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

        shiftDeletePill = makePill("Shift\u2192DelW", minW = dp(78), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleShiftUpLevelsDelete()
        }.also { it.view.contentDescription = "Shift plus Backspace or Del deletes a whole word" }
        optionsRow.addView(shiftDeletePill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(3) })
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

        lettersFollowPill = makePill("Follow the word", minW = dp(92), padH = dp(8), heightPx = dp(30), textSp = 12f) {
            listener?.onToggleLettersFollow()
        }.also { it.view.contentDescription = "Letters while typing follow the word, on boards of this kind" }
        optionsRow.addView(lettersFollowPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(4) })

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

    fun setCatalogExpanded(expanded: Boolean) {
        if (catalogExpanded == expanded) return
        catalogExpanded = expanded
        catalogContainer.visibility = if (expanded) View.VISIBLE else View.GONE
        catalogToggleBtn.view.text = if (expanded) "Catalog \u25b4" else "Catalog \u25be"
        applyStyle(
            pill = catalogToggleBtn,
            bg = if (expanded) accentColor else specialColor,
            fg = if (expanded) textOnAccent else textPrimary,
            bold = true,
            stroke = if (expanded) null else borderColor,
        )
        if (expanded) {
            renderCatalog()
        }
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

        val dockList = snapshot.dockDesigns
        if (dockList != lastDockDesigns) {
            rebuildDockPills(dockList)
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

        if (catalogExpanded) {
            renderCatalog()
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

        applyToggleStyle(numRowPill, snapshot.numberRowEnabled)
        applyToggleStyle(toolRowPill, snapshot.showToolRow)
        toolRowPill.view.text = if (snapshot.showToolRow) "Tools ${snapshot.toolRowHeightDp}dp" else "Tools Row"
        applyStyle(toolRowShorterPill, bg = cardColor, fg = textPrimary, bold = false, stroke = borderColor)
        applyStyle(toolRowTallerPill, bg = cardColor, fg = textPrimary, bold = false, stroke = borderColor)
        toolRowShorterPill.view.alpha = if (snapshot.showToolRow && snapshot.toolRowHeightDp > com.fuseki.mcpheekeyboard.board.FreeBoard.MIN_TOOL_ROW_DP) 1f else 0.45f
        toolRowTallerPill.view.alpha = if (snapshot.showToolRow && snapshot.toolRowHeightDp < com.fuseki.mcpheekeyboard.board.FreeBoard.MAX_TOOL_ROW_DP) 1f else 0.45f
        applyToggleStyle(suggestRowPill, snapshot.showSuggestionRow)
        applyToggleStyle(alphaKeysPill, snapshot.alphabeticalWithinKey)
        applyToggleStyle(spreadPill, snapshot.spreadKeyLetters)
        applyToggleStyle(vowelAccentPill, snapshot.vowelAccentEnabled)
        applyToggleStyle(dimRarePill, snapshot.muteRareLetters)
        applyToggleStyle(capsKeysPill, snapshot.alwaysUppercaseKeys)
        applyToggleStyle(centerDotPill, snapshot.centerDotEnabled)
        applyToggleStyle(shiftArrowsPill, snapshot.shiftUpLevelsArrows)
        applyToggleStyle(shiftDeletePill, snapshot.shiftUpLevelsDelete)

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

        // Letters are read only where Space may change words.
        lettersFollowPill.view.alpha = if (snapshot.autoCorrectEnabled) 1f else 0.48f
        applyToggleStyle(lettersFollowPill, snapshot.lettersFollow)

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

        applyToggleStyle(autoCorrectPill, snapshot.autoCorrectEnabled)
        applyToggleStyle(autoCapPill, snapshot.autoCapEnabled)
        applyToggleStyle(hapticsPill, snapshot.hapticsEnabled)

        if (designChanged || lastScrolledDesign != snapshot.design) {
            lastScrolledDesign = snapshot.design
            scrollDesignIntoView(snapshot.design)
        }
    }

    private fun rebuildDockPills(designs: List<PrefsStore.QwertyDesign>) {
        lastDockDesigns = designs
        designRow.removeAllViews()
        designPills.clear()
        designs.forEachIndexed { idx, design ->
            val pill = makePill(design.shortLabel, minW = dp(60), padH = dp(9), heightPx = dp(34), textSp = 12.5f) {
                listener?.onSelectQwertyDesign(design)
            }
            designPills[design] = pill
            designRow.addView(
                pill.view,
                LayoutParams(LayoutParams.WRAP_CONTENT, dp(34)).apply {
                    if (idx < designs.lastIndex) marginEnd = dp(5)
                },
            )
        }
    }

    private fun renderCatalog() {
        val snap = lastSnapshot ?: return
        catalogFilterPills.forEach { (filter, pill) ->
            val selected = filter == selectedFilter
            applyStyle(
                pill = pill,
                bg = if (selected) accentColor else cardColor,
                fg = if (selected) textOnAccent else textPrimary,
                bold = selected,
                stroke = if (selected) null else borderColor,
            )
        }

        val designs = when (selectedFilter) {
            CatalogFilter.ACTIVE -> KeyboardChangerState.activeDesigns()
            CatalogFilter.COMPACT -> KeyboardChangerState.designsByFamily(PrefsStore.LayoutFamily.COMPACT)
            CatalogFilter.QWERTY -> KeyboardChangerState.designsByFamily(PrefsStore.LayoutFamily.QWERTY)
            CatalogFilter.MERGED -> KeyboardChangerState.designsByFamily(PrefsStore.LayoutFamily.MERGED)
            CatalogFilter.ULTRA -> KeyboardChangerState.designsByFamily(PrefsStore.LayoutFamily.ULTRA)
            CatalogFilter.SPLIT -> KeyboardChangerState.designsByFamily(PrefsStore.LayoutFamily.SPLIT)
            CatalogFilter.ALL -> KeyboardChangerState.orderedDesigns()
        }

        val pinnedSet = snap.pinnedDesigns.toSet()
        catalogListContainer.removeAllViews()
        for (design in designs) {
            val isSelected = design == snap.design
            val isPinned = design in pinnedSet
            val cardBg = GradientDrawable().apply {
                setColor(if (isSelected) 0xFFEAF3FD.toInt() else cardColor)
                setStroke(if (isSelected) dp(2).coerceAtLeast(2) else strokePx, if (isSelected) accentColor else borderColor)
                cornerRadius = cornerPx
            }
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = cardBg
                setPadding(dp(6), dp(5), dp(6), dp(5))
                setOnClickListener { listener?.onSelectQwertyDesign(design) }
            }

            val miniMap = LayoutMiniMapView(context).apply {
                this.design = design
            }
            row.addView(miniMap, LayoutParams(dp(54), dp(30)).apply { marginEnd = dp(8) })

            val textCol = LinearLayout(context).apply {
                orientation = VERTICAL
            }
            val tierBadge = if (design.tier == PrefsStore.LayoutTier.LAB) " \u00b7 Lab" else ""
            val title = TextView(context).apply {
                text = "${design.shortLabel} (${design.letterKeyCount} keys$tierBadge)"
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(textPrimary)
                typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            val stats = snap.layoutStats[design.id]
            val subText = if (stats != null && stats.taps > 0) {
                "${design.summary} \u00b7 ${stats.taps} taps"
            } else {
                design.summary
            }
            val sub = TextView(context).apply {
                text = subText
                textSize = 10.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(textSecondary)
            }
            textCol.addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            textCol.addView(sub, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            row.addView(textCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })

            val pinPill = makePill(
                label = if (isPinned) "\u2605" else "\u2606",
                minW = dp(30),
                padH = dp(6),
                heightPx = dp(28),
                textSp = 13f,
            ) {
                listener?.onTogglePinDesign(design)
            }.also {
                it.view.contentDescription = if (isPinned) "Unpin ${design.shortLabel}" else "Pin ${design.shortLabel}"
                applyStyle(
                    pill = it,
                    bg = if (isPinned) specialColor else cardColor,
                    fg = if (isPinned) accentColor else textSecondary,
                    bold = isPinned,
                    stroke = borderColor,
                )
            }
            row.addView(pinPill.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(28)).apply { marginEnd = dp(4) })

            val rowTrain = makePill("Train", minW = dp(40), padH = dp(6), heightPx = dp(28), textSp = 11f) {
                listener?.onTrainDesign(design)
            }.also {
                it.view.contentDescription = "Train on ${design.shortLabel}"
                applyStyle(it, bg = cardColor, fg = accentColor, bold = true, stroke = borderColor)
            }
            row.addView(rowTrain.view, LayoutParams(LayoutParams.WRAP_CONTENT, dp(28)))

            catalogListContainer.addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(4)
                },
            )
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

    private fun applyToggleStyle(pill: StyledPill, active: Boolean) {
        applyStyle(
            pill = pill,
            bg = if (active) accentColor else cardColor,
            fg = if (active) textOnAccent else textPrimary,
            bold = active,
            stroke = if (active) null else borderColor,
        )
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
