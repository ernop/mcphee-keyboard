package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.R
import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeDictSummary
import com.fuseki.mcpheekeyboard.mcphee.McPheeFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeOriginReport

/**
 * Expandable McPhee panel inside the IME window (replaces key area when open).
 * Supports Issues (fixes, +Dict, Ignore, Not rare, Dismiss repeat, Jump), Caps, Origins, and Dict.
 */
class McpheePanelView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onClosePanel()
        fun onSelectProfile(profile: String)
        fun onRecheck()
        fun onFixAll()
        fun onFixSpaces()
        fun onJumpPrevIssue()
        fun onJumpNextIssue()
        fun onApplyFix(issue: McPheeIssue, fix: McPheeFix)
        fun onJumpOccurrence(issue: McPheeIssue)
        fun onAddCustomWord(word: String)
        fun onRemoveCustomWord(word: String)
        fun onIgnoreWord(word: String)
        fun onUnignoreWord(word: String)
        fun onUnignoreAll()
        fun onIgnoreRepeat(norm: String)
        fun onMarkNotRare(word: String)
        fun onUnmarkNotRare(word: String)
        fun onConvertCaps(styleId: String)
        fun onRequestOrigins()
        fun onReplaceOriginWord(wordKey: String, replacement: String)
        fun onIgnoreOriginWord(word: String)
    }

    enum class Tab { ISSUES, CAPS, ORIGINS, DICT }

    var listener: Listener? = null

    private val density = resources.displayMetrics.density
    private val bgColor = ContextCompat.getColor(context, R.color.keyboard_background)
    private val cardColor = ContextCompat.getColor(context, R.color.key_background)
    private val specialColor = ContextCompat.getColor(context, R.color.key_special_background)
    private val accentColor = ContextCompat.getColor(context, R.color.key_action_background)
    private val textPrimary = ContextCompat.getColor(context, R.color.text_primary)
    private val textSecondary = ContextCompat.getColor(context, R.color.text_secondary)
    private val textOnAccent = ContextCompat.getColor(context, R.color.text_on_accent)

    private val profileButtons = linkedMapOf<String, TextView>()
    private val tabButtons = linkedMapOf<Tab, TextView>()
    private val fixAllBtn: TextView
    private val contentContainer: LinearLayout
    private val scrollView: ScrollView

    private var activeTab: Tab = Tab.ISSUES
    private var currentProfile: String = PrefsStore.PROFILE_STANDARD
    private var currentAnalysis: McPheeAnalysis? = null
    private var currentOriginReport: McPheeOriginReport? = null
    private var currentDictSummary: McPheeDictSummary = McPheeDictSummary()
    private var focusedIssueId: String? = null
    private var targetHeightPx: Int = dp(220)
    private var dirty: Boolean = true

    init {
        orientation = VERTICAL
        setBackgroundColor(bgColor)
        setPadding(dp(6), dp(4), dp(6), dp(6))

        // Top controls row: [<- Keys] [casual|normal|formal] [Recheck] [Fix all]
        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val backBtn = makePill("Keys", specialColor) { listener?.onClosePanel() }
        topRow.addView(backBtn, pillParams(marginEnd = dp(6)))

        listOf(
            PrefsStore.PROFILE_CASUAL to "casual",
            PrefsStore.PROFILE_STANDARD to "normal",
            PrefsStore.PROFILE_STRICT to "formal",
        ).forEach { (profileId, label) ->
            val btn = makePill(label, cardColor) { listener?.onSelectProfile(profileId) }
            profileButtons[profileId] = btn
            topRow.addView(btn, pillParams(marginEnd = dp(4)))
        }

        topRow.addView(View(context), LayoutParams(0, 1, 1f))

        val recheckBtn = makePill("\u21bb", cardColor) { listener?.onRecheck() }
        topRow.addView(recheckBtn, pillParams(marginEnd = dp(4)))

        fixAllBtn = makePill("Fix all", accentColor, textOnAccent) { listener?.onFixAll() }
        topRow.addView(fixAllBtn, pillParams(marginEnd = 0))
        addView(topRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(36)))

        // Sub-tabs & full-text quick actions row: Issues | Caps | Origins | Dict | Spaces | ◀ | ▶
        val tabRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        listOf(
            Tab.ISSUES to "Issues",
            Tab.CAPS to "Caps",
            Tab.ORIGINS to "Origins",
            Tab.DICT to "Dict",
        ).forEach { (tab, label) ->
            val btn = makePill(label, cardColor) {
                activeTab = tab
                if (tab == Tab.ORIGINS && currentOriginReport == null) {
                    listener?.onRequestOrigins()
                }
                renderBody()
            }
            tabButtons[tab] = btn
            tabRow.addView(btn, pillParams(marginEnd = dp(4)))
        }
        tabRow.addView(makePill("Spaces", cardColor) { listener?.onFixSpaces() }, pillParams(marginEnd = dp(4)))
        tabRow.addView(makePill("\u25c0", specialColor) { listener?.onJumpPrevIssue() }, pillParams(marginEnd = dp(4)))
        tabRow.addView(makePill("\u25b6", specialColor) { listener?.onJumpNextIssue() }, pillParams(marginEnd = 0))
        val tabScroll = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(tabRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        addView(tabScroll, LayoutParams(LayoutParams.MATCH_PARENT, dp(38)))

        contentContainer = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        scrollView = ScrollView(context).apply {
            addView(contentContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(scrollView, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun setPanelHeightPx(heightPx: Int) {
        if (heightPx > 0 && heightPx != targetHeightPx) {
            targetHeightPx = heightPx
            requestLayout()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val exactHeightSpec = MeasureSpec.makeMeasureSpec(targetHeightPx, MeasureSpec.EXACTLY)
        super.onMeasure(widthMeasureSpec, exactHeightSpec)
    }

    override fun setVisibility(visibility: Int) {
        val wasVisible = this.visibility == View.VISIBLE
        super.setVisibility(visibility)
        if (!wasVisible && visibility == View.VISIBLE && dirty) {
            renderBody()
        }
    }

    fun focusIssue(issueId: String) {
        activeTab = Tab.ISSUES
        focusedIssueId = issueId
        dirty = true
        if (visibility == View.VISIBLE) {
            renderBody()
        }
    }

    fun updateState(
        profile: String,
        analysis: McPheeAnalysis?,
        originReport: McPheeOriginReport?,
        dictSummary: McPheeDictSummary,
    ) {
        if (
            profile == currentProfile &&
            analysis == currentAnalysis &&
            originReport == currentOriginReport &&
            dictSummary == currentDictSummary
        ) {
            return
        }
        currentProfile = profile
        currentAnalysis = analysis
        currentOriginReport = originReport
        currentDictSummary = dictSummary
        dirty = true
        if (visibility == View.VISIBLE) {
            renderBody()
        }
    }

    private fun renderBody() {
        dirty = false
        profileButtons.forEach { (id, btn) ->
            val selected = id == currentProfile
            stylePill(
                btn,
                bg = if (selected) accentColor else cardColor,
                bold = true,
                fg = if (selected) textOnAccent else textPrimary,
            )
        }
        val issueCount = currentAnalysis?.counts?.total ?: 0
        tabButtons[Tab.ISSUES]?.text = if (issueCount > 0) "Issues ($issueCount)" else "Issues"
        tabButtons.forEach { (tab, btn) ->
            stylePill(btn, if (tab == activeTab) specialColor else cardColor, tab == activeTab)
        }
        val autoCount = currentAnalysis?.issues?.count { it.bestFix != null } ?: 0
        fixAllBtn.visibility = if (autoCount > 0) View.VISIBLE else View.GONE

        contentContainer.removeAllViews()
        when (activeTab) {
            Tab.ISSUES -> renderIssuesTab()
            Tab.CAPS -> renderCapsTab()
            Tab.ORIGINS -> renderOriginsTab()
            Tab.DICT -> renderDictTab()
        }
    }

    private fun renderIssuesTab() {
        val issues = currentAnalysis?.issues.orEmpty()
        if (issues.isEmpty()) {
            contentContainer.addView(makeEmptyNote("No McPhee issues in the current text."))
            return
        }

        val ordered = if (focusedIssueId != null) {
            val focused = issues.filter { it.id == focusedIssueId }
            val rest = issues.filter { it.id != focusedIssueId }
            focused + rest
        } else {
            issues
        }

        for (issue in ordered) {
            val card = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = GradientDrawable().apply {
                    setColor(cardColor)
                    cornerRadius = dp(6).toFloat()
                    if (issue.id == focusedIssueId) {
                        setStroke(dp(1.5f), accentColor)
                    }
                }
            }

            // Header row: word/phrase + type tag + tap-to-jump (works on unfixable issues too)
            val header = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { listener?.onJumpOccurrence(issue) }
            }
            val titleText = when {
                issue.kind == "echo" -> {
                    val dist = issue.distance?.let { "gap $it words" } ?: ""
                    "${issue.value} (\u00d7${issue.count} $dist)".trim()
                }
                issue.kind == "obscure" -> "${issue.value} (rare \u00d7${issue.count})"
                else -> "${issue.value}  [${issue.classification}]"
            }
            val title = TextView(context).apply {
                text = titleText
                setTextColor(textPrimary)
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
            }
            header.addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

            if (issue.occurrences.isNotEmpty() || issue.end > issue.start) {
                val jumpLabel = if (issue.occurrences.size > 1) "Jump \u21bb" else "Jump"
                header.addView(makeMiniBtn(jumpLabel, specialColor) {
                    listener?.onJumpOccurrence(issue)
                })
            }
            card.addView(header)

            // Action chips row
            val actionsRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), 0, 0)
            }
            val scrollActions = android.widget.HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(actionsRow)
            }

            // Fix suggestions (NEVER for echo/obscure)
            if (issue.kind != "echo" && issue.kind != "obscure") {
                for (fix in issue.suggestions) {
                    actionsRow.addView(makeMiniBtn(fix.to, specialColor) {
                        listener?.onApplyFix(issue, fix)
                    }, pillParams(marginEnd = dp(5)))
                }
            }

            when (issue.kind) {
                "word", "culture" -> {
                    actionsRow.addView(makeMiniBtn("+Dict", bgColor) {
                        listener?.onAddCustomWord(issue.value)
                    }, pillParams(marginEnd = dp(5)))
                    actionsRow.addView(makeMiniBtn("Ignore", bgColor) {
                        listener?.onIgnoreWord(issue.value)
                    }, pillParams(marginEnd = dp(5)))
                }
                "echo" -> {
                    val key = issue.norm ?: issue.value
                    actionsRow.addView(makeMiniBtn("Dismiss repeat", bgColor) {
                        listener?.onIgnoreRepeat(key)
                    }, pillParams(marginEnd = dp(5)))
                    if (issue.phraseWords == null) {
                        actionsRow.addView(makeMiniBtn("+Dict", bgColor) {
                            listener?.onAddCustomWord(issue.value)
                        }, pillParams(marginEnd = dp(5)))
                    }
                }
                "obscure" -> {
                    val key = issue.norm ?: issue.value
                    actionsRow.addView(makeMiniBtn("Not rare", bgColor) {
                        listener?.onMarkNotRare(issue.value)
                    }, pillParams(marginEnd = dp(5)))
                    actionsRow.addView(makeMiniBtn("Dismiss repeat", bgColor) {
                        listener?.onIgnoreRepeat(key)
                    }, pillParams(marginEnd = dp(5)))
                }
            }

            if (actionsRow.childCount > 0) {
                card.addView(scrollActions)
            }

            contentContainer.addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            })
        }
    }

    private fun renderCapsTab() {
        val caps = currentAnalysis?.caps
        if (caps == null) {
            contentContainer.addView(makeEmptyNote("Type sentences to inspect capitalization and gap consistency."))
            return
        }
        val summary = buildString {
            append("Starts: ${caps.starts.upper} upper / ${caps.starts.lower} lower / ${caps.starts.neutral} neutral")
            append("\nSentence gaps: ${caps.gaps.one} single / ${caps.gaps.two} double")
            append(if (caps.consistent) "\nConsistent." else "\nMixed style detected.")
        }
        contentContainer.addView(makeInfoCard(summary))

        for (style in caps.styles) {
            val card = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = GradientDrawable().apply {
                    setColor(cardColor)
                    cornerRadius = dp(6).toFloat()
                }
            }
            val pct = style.matchPercent?.let { "$it%" } ?: "\u2014"
            val info = TextView(context).apply {
                text = "${style.label}  ($pct, ${style.changes} changes)"
                setTextColor(textPrimary)
                textSize = 13f
            }
            card.addView(info, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (style.changes > 0) {
                card.addView(makeMiniBtn("Convert", specialColor) {
                    listener?.onConvertCaps(style.id)
                })
            }
            contentContainer.addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(5)
            })
        }
    }

    private fun renderOriginsTab() {
        val report = currentOriginReport
        if (report == null) {
            contentContainer.addView(makeEmptyNote("Loading word-origin analysis\u2026"))
            listener?.onRequestOrigins()
            return
        }
        val pct = report.germanicPercent?.let { "$it% Germanic" } ?: "No known words"
        contentContainer.addView(
            makeInfoCard("$pct (${report.germanicCount}/${report.knownWords} words; ${report.totalWords} total)"),
        )
        if (report.suggestions.isEmpty()) {
            contentContainer.addView(makeEmptyNote("No Anglo-Saxon swap suggestions."))
            return
        }
        for (item in report.suggestions) {
            val card = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = GradientDrawable().apply {
                    setColor(cardColor)
                    cornerRadius = dp(6).toFloat()
                }
            }
            val header = TextView(context).apply {
                text = "${item.word} [${item.origin.label}] \u00d7${item.count}"
                setTextColor(textPrimary)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
            }
            card.addView(header)

            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                setPadding(0, dp(4), 0, 0)
            }
            for (alt in item.alternatives.take(4)) {
                row.addView(makeMiniBtn(alt, specialColor) {
                    listener?.onReplaceOriginWord(item.key, alt)
                }, pillParams(marginEnd = dp(5)))
            }
            row.addView(makeMiniBtn("Ignore", bgColor) {
                listener?.onIgnoreOriginWord(item.key)
            }, pillParams(marginEnd = 0))
            card.addView(row)

            contentContainer.addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(5)
            })
        }
    }

    private fun renderDictTab() {
        contentContainer.addView(
            makeInfoCard(
                "Personal dictionary (${currentDictSummary.customWords.size}), " +
                    "Ignored (${currentDictSummary.ignoredWords.size}), " +
                    "Not rare (${currentDictSummary.notRareWords.size})",
            ),
        )

        if (currentDictSummary.ignoredWords.isNotEmpty()) {
            val hdr = makeSectionHeader("Ignored words (tap to unignore)")
            hdr.addView(makeMiniBtn("Unignore all", accentColor, textOnAccent) { listener?.onUnignoreAll() })
            contentContainer.addView(hdr)
            renderWordButtons(currentDictSummary.ignoredWords) { listener?.onUnignoreWord(it) }
        }

        if (currentDictSummary.customWords.isNotEmpty()) {
            contentContainer.addView(makeSectionHeader("Personal dictionary (tap to remove)"))
            renderWordButtons(currentDictSummary.customWords) { listener?.onRemoveCustomWord(it) }
        }

        if (currentDictSummary.notRareWords.isNotEmpty()) {
            contentContainer.addView(makeSectionHeader("Marked not-rare (tap to remove)"))
            renderWordButtons(currentDictSummary.notRareWords) { listener?.onUnmarkNotRare(it) }
        }
    }

    private fun renderWordButtons(words: List<String>, onTap: (String) -> Unit) {
        val scroll = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(0, dp(2), 0, dp(6))
        }
        for (w in words) {
            row.addView(makeMiniBtn("$w \u00d7", cardColor) { onTap(w) }, pillParams(marginEnd = dp(5)))
        }
        scroll.addView(row)
        contentContainer.addView(scroll)
    }

    private fun makeSectionHeader(label: String): LinearLayout {
        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(2))
            addView(
                TextView(context).apply {
                    text = label
                    setTextColor(textSecondary)
                    textSize = 12f
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
        }
    }

    private fun makeInfoCard(msg: String): TextView {
        return TextView(context).apply {
            text = msg
            setTextColor(textPrimary)
            textSize = 12.5f
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                setColor(cardColor)
                cornerRadius = dp(6).toFloat()
            }
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            }
        }
    }

    private fun makeEmptyNote(msg: String): TextView {
        return TextView(context).apply {
            text = msg
            setTextColor(textSecondary)
            textSize = 13f
            setPadding(dp(8), dp(16), dp(8), dp(16))
        }
    }

    private fun makePill(label: String, bg: Int, fg: Int = textPrimary, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(9), 0, dp(9), 0)
            stylePill(this, bg, false, fg)
            setOnClickListener { onClick() }
        }
    }

    private fun makeMiniBtn(label: String, bg: Int, fg: Int = textPrimary, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(fg)
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = GradientDrawable().apply {
                setColor(bg)
                cornerRadius = dp(5).toFloat()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun stylePill(tv: TextView, bg: Int, bold: Boolean, fg: Int = textPrimary) {
        tv.setTextColor(fg)
        tv.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        tv.background = GradientDrawable().apply {
            setColor(bg)
            cornerRadius = dp(6).toFloat()
        }
    }

    private fun pillParams(marginEnd: Int): LayoutParams =
        LayoutParams(LayoutParams.WRAP_CONTENT, dp(32)).apply {
            this.marginEnd = marginEnd
        }

    private fun dp(v: Int): Int = (v * density).toInt()
    private fun dp(v: Float): Int = (v * density).toInt()
}
