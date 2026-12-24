package com.fuseki.mcpheekeyboard.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.R
import com.fuseki.mcpheekeyboard.image.CardSizePreset
import com.fuseki.mcpheekeyboard.image.ImageGenConfig
import com.fuseki.mcpheekeyboard.image.ImagePromptPreset
import com.fuseki.mcpheekeyboard.image.LocalHandwritingPreset
import com.fuseki.mcpheekeyboard.image.LocalHandwritingPresets
import com.fuseki.mcpheekeyboard.llm.LlmAction
import com.fuseki.mcpheekeyboard.llm.LlmConfig
import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeDictSummary
import com.fuseki.mcpheekeyboard.mcphee.McPheeFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssueCategory
import com.fuseki.mcpheekeyboard.mcphee.McPheeOriginReport
import com.fuseki.mcpheekeyboard.mcphee.McPheeSynonymGroup
import com.fuseki.mcpheekeyboard.mcphee.McPheeSynonymLookup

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
        /** True when [word] in the text is only the letters of the keys pressed, which is nothing to save. */
        fun isUndecidedWord(word: String): Boolean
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
        fun onRequestWordChooser() {}
        fun onRequestContextualSynonyms() {}
        fun onCancelContextualSynonyms() {}
        fun onApplySynonymChoice(
            word: String,
            start: Int,
            end: Int,
            replacement: String,
            stratum: String,
            fromAi: Boolean,
        ) {}
        fun onAiSelectScope(scope: AiScope)
        fun onAiRunAction(action: LlmAction)
        fun onAiCancel()
        fun onAiApplyReplace()
        fun onAiApplyInsertBelow()
        fun onAiCopyResult()
        fun onAiRetry()
        fun onAiDiscardResult()
        fun onAiOpenSettings()
        fun onPngSelectMode(mode: PngMode) {}
        fun onPngSelectScope(scope: AiScope) {}
        fun onPngSelectCardSize(cardSize: CardSizePreset) {}
        fun onPngCycleProvider() {}
        fun onPngRunLocalPreset(preset: LocalHandwritingPreset) {}
        fun onPngRunAiPrompt(preset: ImagePromptPreset) {}
        fun onPngCancel() {}
        fun onPngInsertResult() {}
        fun onPngCopyResult() {}
        fun onPngShareResult() {}
        fun onPngSaveResult() {}
        fun onPngRetry() {}
        fun onPngDiscardResult() {}
        fun onPngOpenStudio() {}
        fun onPngOpenSettings() {}
        fun onOpenSettings() {}
        fun onTabChanged(tab: Tab) {}
    }

    enum class Tab { ISSUES, AI, PNG, CAPS, ORIGINS, DICT }

    enum class AiScope { SELECTION, FULL_FIELD }

    enum class PngMode { LOCAL, AI }

    data class PngUiState(
        val mode: PngMode = PngMode.LOCAL,
        val config: ImageGenConfig = ImageGenConfig(),
        val scope: AiScope = AiScope.FULL_FIELD,
        val hasSelection: Boolean = false,
        val selectionWords: Int = 0,
        val fieldWords: Int = 0,
        /** Completes "... are disabled": where the field's text may not be used; null when it may. */
        val disabledWhere: String? = null,
        val runningLabel: String? = null,
        val previewFilePath: String? = null,
        val previewWidthPx: Int = 0,
        val previewHeightPx: Int = 0,
        val previewEngineLabel: String? = null,
        val previewStyleLabel: String? = null,
        val previewLatencyMs: Long = 0L,
        val errorCode: String? = null,
        val errorMessage: String? = null,
        val errorRetryable: Boolean = false,
    )

    data class AiUiState(
        val config: LlmConfig = LlmConfig(),
        val scope: AiScope = AiScope.FULL_FIELD,
        val hasSelection: Boolean = false,
        val selectionWords: Int = 0,
        val fieldWords: Int = 0,
        /** Completes "... are disabled": where the field's text may not be used; null when it may. */
        val disabledWhere: String? = null,
        val runningActionLabel: String? = null,
        val resultActionLabel: String? = null,
        val resultText: String? = null,
        val resultModel: String? = null,
        val resultLatencyMs: Long = 0L,
        val resultPreferInsert: Boolean = false,
        val errorCode: String? = null,
        val errorMessage: String? = null,
        val errorRetryable: Boolean = false,
    )

    data class WordChooserState(
        val word: String? = null,
        val start: Int = 0,
        val end: Int = 0,
        val loading: Boolean = false,
        val lookup: McPheeSynonymLookup? = null,
        val errorMessage: String? = null,
        val aiRunning: Boolean = false,
        val aiModel: String? = null,
        val aiGroups: List<McPheeSynonymGroup> = emptyList(),
        val aiError: String? = null,
        val canUseAi: Boolean = false,
        val aiDisabledReason: String? = null,
    )

    var listener: Listener? = null

    private val density = resources.displayMetrics.density
    private val bgColor = ContextCompat.getColor(context, R.color.keyboard_background)
    private val cardColor = ContextCompat.getColor(context, R.color.key_background)
    private val specialColor = ContextCompat.getColor(context, R.color.key_special_background)
    private val accentColor = ContextCompat.getColor(context, R.color.key_action_background)
    private val errColor = ContextCompat.getColor(context, R.color.error)
    private val errBgColor = ContextCompat.getColor(context, R.color.mcphee_misspelled_bg)
    private val previewBgColor = ContextCompat.getColor(context, R.color.swipe_candidate_bg)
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
    private var currentAiState: AiUiState = AiUiState()
    private var currentPngState: PngUiState = PngUiState()
    private var currentWordChooser: WordChooserState = WordChooserState()
    private var cachedPngPreviewPath: String? = null
    private var cachedPngPreviewBitmap: Bitmap? = null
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
        topRow.addView(fixAllBtn, pillParams(marginEnd = dp(4)))

        val settingsBtn = makePill("\u2699", cardColor) { listener?.onOpenSettings() }.apply {
            contentDescription = "Keyboard settings"
        }
        topRow.addView(settingsBtn, pillParams(marginEnd = 0))
        addView(topRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(36)))

        // Sub-tabs & full-text quick actions row: Issues | AI | Caps | Origins | Dict | Spaces | ◀ | ▶
        val tabRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        listOf(
            Tab.ISSUES to "Issues",
            Tab.AI to "AI",
            Tab.PNG to "PNG",
            Tab.CAPS to "Caps",
            Tab.ORIGINS to "Origins",
            Tab.DICT to "Dict",
        ).forEach { (tab, label) ->
            val btn = makePill(label, cardColor) {
                activeTab = tab
                listener?.onTabChanged(tab)
                if (tab == Tab.ORIGINS) {
                    if (currentOriginReport == null) listener?.onRequestOrigins()
                    listener?.onRequestWordChooser()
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

    fun isShowingAiTab(): Boolean = activeTab == Tab.AI

    fun openTab(tab: Tab) {
        if (activeTab == tab && !dirty) return
        activeTab = tab
        dirty = true
        if (visibility == View.VISIBLE) {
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
        aiState: AiUiState = currentAiState,
        wordChooser: WordChooserState = currentWordChooser,
        pngState: PngUiState = currentPngState,
    ) {
        if (
            profile == currentProfile &&
            analysis == currentAnalysis &&
            originReport == currentOriginReport &&
            dictSummary == currentDictSummary &&
            aiState == currentAiState &&
            wordChooser == currentWordChooser &&
            pngState == currentPngState
        ) {
            return
        }
        currentProfile = profile
        currentAnalysis = analysis
        currentOriginReport = originReport
        currentDictSummary = dictSummary
        currentAiState = aiState
        currentWordChooser = wordChooser
        currentPngState = pngState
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
        val autoCount = currentAnalysis?.issues?.count { it.bestFix?.automatic == true } ?: 0
        fixAllBtn.visibility = if (autoCount > 0) View.VISIBLE else View.GONE

        contentContainer.removeAllViews()
        when (activeTab) {
            Tab.ISSUES -> renderIssuesTab()
            Tab.AI -> renderAiTab()
            Tab.PNG -> renderPngTab()
            Tab.CAPS -> renderCapsTab()
            Tab.ORIGINS -> renderOriginsTab()
            Tab.DICT -> renderDictTab()
        }
    }

    private fun renderAiTab() {
        val ai = currentAiState
        if (ai.disabledWhere != null) {
            contentContainer.addView(makeEmptyNote("AI writing tools are disabled ${ai.disabledWhere}."))
            return
        }
        if (!ai.config.isConfigured) {
            val card = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = GradientDrawable().apply {
                    setColor(cardColor)
                    cornerRadius = dp(6).toFloat()
                }
            }
            card.addView(TextView(context).apply {
                text = if (ai.config.unreadable != null) "AI Settings Not Readable" else "AI Writing & Agent Backend Not Configured"
                setTextColor(textPrimary)
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
            })
            card.addView(TextView(context).apply {
                text = ai.config.unreadable
                    ?: "Set a local Ollama/llamafile LAN URL or an HTTPS OpenAI-compatible API endpoint (Gemini, OpenAI, custom agent) in AI Settings, or push settings.json via scripts/push-llm-settings.sh."
                setTextColor(textSecondary)
                textSize = 12f
                setPadding(0, dp(4), 0, dp(8))
            })
            card.addView(
                makeMiniBtn("Configure AI Settings", accentColor, textOnAccent) { listener?.onAiOpenSettings() },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
            contentContainer.addView(card)
            return
        }

        // Scope selector + model summary row
        val scopeRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(6))
        }
        val selLabel = if (ai.hasSelection) "Selection (${ai.selectionWords}w)" else "Selection"
        val fullLabel = "Full block (${ai.fieldWords}w)"
        val selActive = ai.scope == AiScope.SELECTION && ai.hasSelection
        val selBtn = makeMiniBtn(
            selLabel,
            if (selActive) accentColor else cardColor,
            if (selActive) textOnAccent else textPrimary,
        ) {
            if (ai.hasSelection) listener?.onAiSelectScope(AiScope.SELECTION)
        }.apply {
            alpha = if (ai.hasSelection) 1f else 0.42f
            isEnabled = ai.hasSelection
        }
        val fullBtn = makeMiniBtn(
            fullLabel,
            if (!selActive) accentColor else cardColor,
            if (!selActive) textOnAccent else textPrimary,
        ) {
            listener?.onAiSelectScope(AiScope.FULL_FIELD)
        }
        scopeRow.addView(selBtn, pillParams(marginEnd = dp(5)))
        scopeRow.addView(fullBtn, pillParams(marginEnd = dp(6)))
        scopeRow.addView(
            TextView(context).apply {
                text = ai.config.model.take(22)
                setTextColor(textSecondary)
                textSize = 11.5f
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                maxLines = 1
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        scopeRow.addView(
            makeMiniBtn("\u2699", specialColor) { listener?.onAiOpenSettings() },
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(30)).apply { marginStart = dp(4) },
        )
        contentContainer.addView(scopeRow)

        // Running state
        if (ai.runningActionLabel != null) {
            val runCard = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(previewBgColor)
                    cornerRadius = dp(6).toFloat()
                }
            }
            runCard.addView(
                TextView(context).apply {
                    text = "Running ${ai.runningActionLabel} (${ai.config.model})\u2026"
                    setTextColor(textPrimary)
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            runCard.addView(
                makeMiniBtn("Cancel", errColor, textOnAccent) { listener?.onAiCancel() },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
            contentContainer.addView(
                runCard,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) },
            )
        }

        // Error card with explicit code + recovery buttons
        if (ai.errorMessage != null) {
            val errCard = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(errBgColor)
                    cornerRadius = dp(6).toFloat()
                }
            }
            errCard.addView(TextView(context).apply {
                text = "${ai.errorCode ?: "LLM_ERROR"}: ${ai.errorMessage}"
                setTextColor(textPrimary)
                textSize = 12.5f
            })
            val errBtns = LinearLayout(context).apply {
                orientation = HORIZONTAL
                setPadding(0, dp(6), 0, 0)
            }
            if (ai.errorRetryable) {
                errBtns.addView(
                    makeMiniBtn("Retry", accentColor, textOnAccent) { listener?.onAiRetry() },
                    pillParams(marginEnd = dp(5)),
                )
            }
            errBtns.addView(
                makeMiniBtn("AI Settings", cardColor) { listener?.onAiOpenSettings() },
                pillParams(marginEnd = dp(5)),
            )
            errBtns.addView(
                makeMiniBtn("Dismiss", specialColor) { listener?.onAiDiscardResult() },
                pillParams(marginEnd = 0),
            )
            errCard.addView(errBtns)
            contentContainer.addView(
                errCard,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) },
            )
        }

        // Result preview card with Replace / Insert below / Copy / Retry / Discard
        if (ai.resultText != null) {
            val prevCard = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(previewBgColor)
                    cornerRadius = dp(6).toFloat()
                }
            }
            val secStr = "%.1fs".format(ai.resultLatencyMs / 1000.0)
            prevCard.addView(TextView(context).apply {
                text = "${ai.resultActionLabel ?: "AI"} \u00b7 $secStr \u00b7 ${ai.resultModel ?: ai.config.model}"
                setTextColor(textSecondary)
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
            })
            prevCard.addView(TextView(context).apply {
                text = ai.resultText
                setTextColor(textPrimary)
                textSize = 13.5f
                setPadding(0, dp(4), 0, dp(8))
            })
            val actScroll = android.widget.HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
            }
            val actRow = LinearLayout(context).apply { orientation = HORIZONTAL }
            if (ai.resultPreferInsert) {
                actRow.addView(
                    makeMiniBtn("Insert below", accentColor, textOnAccent) { listener?.onAiApplyInsertBelow() },
                    pillParams(marginEnd = dp(5)),
                )
                actRow.addView(
                    makeMiniBtn("Replace", cardColor) { listener?.onAiApplyReplace() },
                    pillParams(marginEnd = dp(5)),
                )
            } else {
                actRow.addView(
                    makeMiniBtn("Apply", accentColor, textOnAccent) { listener?.onAiApplyReplace() },
                    pillParams(marginEnd = dp(5)),
                )
                actRow.addView(
                    makeMiniBtn("Insert below", cardColor) { listener?.onAiApplyInsertBelow() },
                    pillParams(marginEnd = dp(5)),
                )
            }
            actRow.addView(
                makeMiniBtn("Copy", cardColor) { listener?.onAiCopyResult() },
                pillParams(marginEnd = dp(5)),
            )
            actRow.addView(
                makeMiniBtn("Retry", cardColor) { listener?.onAiRetry() },
                pillParams(marginEnd = dp(5)),
            )
            actRow.addView(
                makeMiniBtn("Discard", specialColor) { listener?.onAiDiscardResult() },
                pillParams(marginEnd = 0),
            )
            actScroll.addView(actRow)
            prevCard.addView(actScroll)
            contentContainer.addView(
                prevCard,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) },
            )
        }

        // Configurable outer-prompt action buttons laid out in tidy 3-per-row rows (1-tap direct)
        val actions = ai.config.effectiveActions()
        val perRow = 3
        var idx = 0
        while (idx < actions.size) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for (c in 0 until perRow) {
                val action = actions.getOrNull(idx + c)
                if (action != null) {
                    val btn = makeMiniBtn(action.label, cardColor) {
                        listener?.onAiRunAction(action)
                    }.apply {
                        typeface = Typeface.DEFAULT_BOLD
                        maxLines = 1
                        isEnabled = ai.runningActionLabel == null
                        alpha = if (ai.runningActionLabel == null) 1f else 0.5f
                    }
                    row.addView(
                        btn,
                        LayoutParams(0, dp(38), 1f).apply {
                            if (c < perRow - 1) marginEnd = dp(5)
                        },
                    )
                } else {
                    row.addView(View(context), LayoutParams(0, dp(38), 1f))
                }
            }
            contentContainer.addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(5) },
            )
            idx += perRow
        }
    }

    private fun renderPngTab() {
        val png = currentPngState
        if (png.disabledWhere != null) {
            contentContainer.addView(makeEmptyNote("Handwritten PNG output is disabled ${png.disabledWhere}."))
            return
        }

        // Top mode + scope + Studio row
        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(6))
        }
        val localActive = png.mode == PngMode.LOCAL
        headerRow.addView(
            makeMiniBtn(
                "Local",
                if (localActive) accentColor else cardColor,
                if (localActive) textOnAccent else textPrimary,
            ) { listener?.onPngSelectMode(PngMode.LOCAL) },
            pillParams(marginEnd = dp(4)),
        )
        headerRow.addView(
            makeMiniBtn(
                "AI Image",
                if (!localActive) accentColor else cardColor,
                if (!localActive) textOnAccent else textPrimary,
            ) { listener?.onPngSelectMode(PngMode.AI) },
            pillParams(marginEnd = dp(6)),
        )

        val selActive = png.scope == AiScope.SELECTION && png.hasSelection
        val scopeLabel = if (selActive) "Sel (${png.selectionWords}w)" else "Full (${png.fieldWords}w)"
        headerRow.addView(
            makeMiniBtn(scopeLabel, specialColor) {
                if (png.hasSelection) {
                    val next = if (selActive) AiScope.FULL_FIELD else AiScope.SELECTION
                    listener?.onPngSelectScope(next)
                }
            }.apply {
                alpha = if (png.hasSelection) 1f else 0.72f
            },
            pillParams(marginEnd = dp(4)),
        )

        headerRow.addView(View(context), LayoutParams(0, 1, 1f))

        headerRow.addView(
            makeMiniBtn("Studio \u2922", specialColor) { listener?.onPngOpenStudio() },
            pillParams(marginEnd = dp(4)),
        )
        headerRow.addView(
            makeMiniBtn("\u2699", cardColor) { listener?.onPngOpenSettings() },
            LayoutParams(LayoutParams.WRAP_CONTENT, dp(32)),
        )
        contentContainer.addView(headerRow)

        currentAiState.config.unreadable?.let {
            contentContainer.addView(makeInfoCard("$it Choices made here are not saved.").apply { setTextColor(errColor) })
        }

        // Default Card Size row (applies to both Local card dimensions & AI aspect ratio, saved as default)
        val sizeRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(5))
        }
        val activeCardSize = png.config.localStyle.cardSize
        for ((idx, sz) in CardSizePreset.entries.withIndex()) {
            val selected = sz == activeCardSize
            sizeRow.addView(
                makeMiniBtn(
                    sz.shortLabel,
                    if (selected) accentColor else cardColor,
                    if (selected) textOnAccent else textPrimary,
                ) { listener?.onPngSelectCardSize(sz) }.apply {
                    textSize = 11.5f
                    if (selected) typeface = Typeface.DEFAULT_BOLD
                },
                LayoutParams(0, dp(28), 1f).apply {
                    if (idx < CardSizePreset.entries.lastIndex) marginEnd = dp(4)
                },
            )
        }
        contentContainer.addView(sizeRow)

        // Running state (honest text + Cancel, zero fake placeholders)
        if (png.runningLabel != null) {
            val runCard = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(previewBgColor)
                    cornerRadius = dp(6).toFloat()
                }
            }
            runCard.addView(
                TextView(context).apply {
                    text = "Rendering ${png.runningLabel}\u2026"
                    setTextColor(textPrimary)
                    textSize = 12.5f
                    typeface = Typeface.DEFAULT_BOLD
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            runCard.addView(
                makeMiniBtn("Cancel", errColor, textOnAccent) { listener?.onPngCancel() },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
            contentContainer.addView(
                runCard,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) },
            )
        }

        // Error banner with Retry + API Settings
        if (png.errorMessage != null) {
            val errCard = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(errBgColor)
                    cornerRadius = dp(6).toFloat()
                }
            }
            errCard.addView(TextView(context).apply {
                text = "${png.errorCode ?: "PNG_ERROR"}: ${png.errorMessage}"
                setTextColor(textPrimary)
                textSize = 12f
            })
            val errBtns = LinearLayout(context).apply {
                orientation = HORIZONTAL
                setPadding(0, dp(6), 0, 0)
            }
            if (png.errorRetryable) {
                errBtns.addView(
                    makeMiniBtn("Retry", accentColor, textOnAccent) { listener?.onPngRetry() },
                    pillParams(marginEnd = dp(5)),
                )
            }
            errBtns.addView(
                makeMiniBtn("API Setup", cardColor) { listener?.onPngOpenSettings() },
                pillParams(marginEnd = dp(5)),
            )
            errBtns.addView(
                makeMiniBtn("Dismiss", specialColor) { listener?.onPngDiscardResult() },
                pillParams(marginEnd = 0),
            )
            errCard.addView(errBtns)
            contentContainer.addView(
                errCard,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) },
            )
        }

        // Generated PNG preview card with 1-tap Insert PNG / Copy / Share / Save / Studio / Discard
        if (png.previewFilePath != null) {
            val prevCard = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply {
                    setColor(previewBgColor)
                    cornerRadius = dp(6).toFloat()
                }
            }
            val durStr = if (png.previewLatencyMs >= 1000L) {
                "%.1fs".format(png.previewLatencyMs / 1000.0)
            } else {
                "${png.previewLatencyMs}ms"
            }
            prevCard.addView(TextView(context).apply {
                text = "${png.previewStyleLabel ?: "PNG"} \u00b7 ${png.previewEngineLabel ?: ""} \u00b7 ${png.previewWidthPx}\u00d7${png.previewHeightPx} \u00b7 $durStr"
                setTextColor(textSecondary)
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
            })

            val bmp = loadCachedPngPreview(png.previewFilePath)
            if (bmp != null) {
                val imgView = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    adjustViewBounds = true
                    setImageBitmap(bmp)
                    setOnClickListener { listener?.onPngOpenStudio() }
                }
                prevCard.addView(
                    imgView,
                    LayoutParams(LayoutParams.MATCH_PARENT, dp(126)).apply {
                        topMargin = dp(5)
                        bottomMargin = dp(6)
                    },
                )
            }

            val actScroll = android.widget.HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
            }
            val actRow = LinearLayout(context).apply { orientation = HORIZONTAL }
            actRow.addView(
                makeMiniBtn("Insert PNG", accentColor, textOnAccent) { listener?.onPngInsertResult() },
                pillParams(marginEnd = dp(5)),
            )
            actRow.addView(
                makeMiniBtn("Copy", cardColor) { listener?.onPngCopyResult() },
                pillParams(marginEnd = dp(5)),
            )
            actRow.addView(
                makeMiniBtn("Share", cardColor) { listener?.onPngShareResult() },
                pillParams(marginEnd = dp(5)),
            )
            actRow.addView(
                makeMiniBtn("Save", cardColor) { listener?.onPngSaveResult() },
                pillParams(marginEnd = dp(5)),
            )
            actRow.addView(
                makeMiniBtn("Retry", cardColor) { listener?.onPngRetry() },
                pillParams(marginEnd = dp(5)),
            )
            actRow.addView(
                makeMiniBtn("Discard", specialColor) { listener?.onPngDiscardResult() },
                pillParams(marginEnd = 0),
            )
            actScroll.addView(actRow)
            prevCard.addView(actScroll)
            contentContainer.addView(
                prevCard,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) },
            )
        }

        if (localActive) {
            val presets = LocalHandwritingPresets.ALL
            renderThreeColumnButtons(
                items = presets,
                enabled = png.runningLabel == null,
                labelOf = { it.label },
                onClick = { listener?.onPngRunLocalPreset(it) },
            )
        } else {
            val prov = png.config.activeProvider
            val model = png.config.effectiveModel(prov)
            val configured = png.config.isProviderConfigured(prov)
            val provBar = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(5))
            }
            provBar.addView(
                makeMiniBtn("${prov.shortLabel} \u21c4", cardColor) { listener?.onPngCycleProvider() },
                pillParams(marginEnd = dp(6)),
            )
            provBar.addView(
                TextView(context).apply {
                    text = if (configured) {
                        "$model \u00b7 ${png.config.aspectRatio}"
                    } else {
                        "$model (set ${prov.authHeaderHint} key)"
                    }
                    setTextColor(if (configured) textSecondary else errColor)
                    textSize = 11.5f
                    maxLines = 1
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            if (!configured) {
                provBar.addView(
                    makeMiniBtn("Setup", accentColor, textOnAccent) { listener?.onPngOpenSettings() },
                    LayoutParams(LayoutParams.WRAP_CONTENT, dp(28)),
                )
            }
            contentContainer.addView(provBar)

            val prompts = png.config.effectivePrompts()
            renderThreeColumnButtons(
                items = prompts,
                enabled = png.runningLabel == null,
                labelOf = { it.label },
                onClick = { listener?.onPngRunAiPrompt(it) },
            )
        }
    }

    private fun <T> renderThreeColumnButtons(
        items: List<T>,
        enabled: Boolean,
        labelOf: (T) -> String,
        onClick: (T) -> Unit,
    ) {
        val perRow = 3
        var idx = 0
        while (idx < items.size) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for (c in 0 until perRow) {
                val item = items.getOrNull(idx + c)
                if (item != null) {
                    val btn = makeMiniBtn(labelOf(item), cardColor) { onClick(item) }.apply {
                        typeface = Typeface.DEFAULT_BOLD
                        maxLines = 1
                        isEnabled = enabled
                        alpha = if (enabled) 1f else 0.5f
                    }
                    row.addView(
                        btn,
                        LayoutParams(0, dp(38), 1f).apply {
                            if (c < perRow - 1) marginEnd = dp(5)
                        },
                    )
                } else {
                    row.addView(View(context), LayoutParams(0, dp(38), 1f))
                }
            }
            contentContainer.addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(5) },
            )
            idx += perRow
        }
    }

    private fun loadCachedPngPreview(path: String): Bitmap? {
        if (path == cachedPngPreviewPath) {
            val existing = cachedPngPreviewBitmap
            if (existing != null && !existing.isRecycled) return existing
        }
        val file = java.io.File(path)
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxSide / sample > 900) sample *= 2
        val bmp = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        if (bmp != null) {
            cachedPngPreviewBitmap?.let { old -> if (old !== bmp && !old.isRecycled) old.recycle() }
            cachedPngPreviewBitmap = bmp
            cachedPngPreviewPath = path
        }
        return bmp
    }

    private fun renderIssuesTab() {
        val issues = currentAnalysis?.issues.orEmpty()
        val grammarNote = currentAnalysis?.grammarFailureNote
        if (grammarNote != null) contentContainer.addView(makeInfoCard(grammarNote))
        if (issues.isEmpty()) {
            val found = if (grammarNote == null) "No McPhee issues" else "No other McPhee issues"
            contentContainer.addView(makeEmptyNote("$found in the current text."))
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
            val titleText = when (issue.category) {
                McPheeIssueCategory.ECHO -> {
                    val dist = issue.distance?.let { "gap $it words" } ?: ""
                    "${issue.value} (\u00d7${issue.count} $dist)".trim()
                }
                McPheeIssueCategory.OBSCURE_REPEAT -> "${issue.value} (rare \u00d7${issue.count})"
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

            if (!issue.message.isNullOrBlank()) {
                card.addView(TextView(context).apply {
                    text = issue.message
                    setTextColor(textSecondary)
                    textSize = 11.5f
                    setPadding(0, dp(2), 0, 0)
                })
            }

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

            // Fix suggestions (NEVER for author-advisory repetitions)
            if (!issue.category.isAuthorAdvisory) {
                for (fix in issue.suggestions) {
                    val chipLabel = if (fix.to.isEmpty()) "Remove" else fix.to
                    actionsRow.addView(makeMiniBtn(chipLabel, specialColor) {
                        listener?.onApplyFix(issue, fix)
                    }, pillParams(marginEnd = dp(5)))
                }
            }

            when (issue.category) {
                McPheeIssueCategory.SPELLING,
                McPheeIssueCategory.UNKNOWN_WORD,
                McPheeIssueCategory.CULTURE,
                -> {
                    addDictButton(actionsRow, issue.value)
                    actionsRow.addView(makeMiniBtn("Ignore", bgColor) {
                        listener?.onIgnoreWord(issue.value)
                    }, pillParams(marginEnd = dp(5)))
                }
                McPheeIssueCategory.GRAMMAR,
                McPheeIssueCategory.STYLE,
                -> {
                    if (issue.value.isNotBlank() && issue.value.none { it.isWhitespace() }) {
                        actionsRow.addView(makeMiniBtn("Ignore", bgColor) {
                            listener?.onIgnoreWord(issue.value)
                        }, pillParams(marginEnd = dp(5)))
                    }
                }
                McPheeIssueCategory.ECHO -> {
                    val key = issue.norm ?: issue.value
                    actionsRow.addView(makeMiniBtn("Dismiss repeat", bgColor) {
                        listener?.onIgnoreRepeat(key)
                    }, pillParams(marginEnd = dp(5)))
                    if (issue.phraseWords == null) addDictButton(actionsRow, issue.value)
                }
                McPheeIssueCategory.OBSCURE_REPEAT -> {
                    val key = issue.norm ?: issue.value
                    actionsRow.addView(makeMiniBtn("Not rare", bgColor) {
                        listener?.onMarkNotRare(issue.value)
                    }, pillParams(marginEnd = dp(5)))
                    actionsRow.addView(makeMiniBtn("Dismiss repeat", bgColor) {
                        listener?.onIgnoreRepeat(key)
                    }, pillParams(marginEnd = dp(5)))
                }
                McPheeIssueCategory.CAPITALIZATION,
                McPheeIssueCategory.PUNCTUATION,
                McPheeIssueCategory.CAPS_STYLE,
                McPheeIssueCategory.DOUBLE_SPACE,
                McPheeIssueCategory.OTHER,
                -> Unit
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
        renderWordChooserSection()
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

    private fun stratumChipBg(stratumId: String): Int = when (stratumId) {
        "germanic" -> 0xFFFEF3C7.toInt()
        "romance" -> 0xFFDBEAFE.toInt()
        "greek" -> 0xFFD1FAE5.toInt()
        else -> 0xFFF3E8FF.toInt()
    }

    private fun renderWordChooserSection() {
        val st = currentWordChooser
        val targetWord = st.word
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(8), dp(7), dp(8), dp(7))
            background = GradientDrawable().apply {
                setColor(cardColor)
                cornerRadius = dp(6).toFloat()
            }
        }

        val headRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply { orientation = VERTICAL }
        titleCol.addView(TextView(context).apply {
            text = if (!targetWord.isNullOrBlank()) "Word chooser: $targetWord" else "Word chooser"
            setTextColor(textPrimary)
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
        })
        val subtitleText = when {
            targetWord.isNullOrBlank() -> "Place caret inside a word or select a word to browse origin-grouped synonyms."
            st.loading -> "Loading offline thesaurus\u2026"
            !st.errorMessage.isNullOrBlank() -> st.errorMessage
            st.lookup != null -> {
                val parts = ArrayList<String>(3)
                val orig = st.lookup.origin
                if (orig != null) {
                    if (orig.ancestry.isNotBlank()) parts.add("${orig.label} (${orig.ancestry})")
                    else parts.add(orig.label)
                }
                if (st.lookup.slotLabel.isNotBlank()) parts.add(st.lookup.slotLabel)
                parts.joinToString(" \u00b7 ").ifBlank { "Origin unknown" }
            }
            else -> "No entry found."
        }
        titleCol.addView(TextView(context).apply {
            text = subtitleText
            setTextColor(if (!st.errorMessage.isNullOrBlank()) errColor else textSecondary)
            textSize = 11.5f
        })
        headRow.addView(titleCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        if (!targetWord.isNullOrBlank()) {
            val aiBtn = if (st.aiRunning) {
                makeMiniBtn("Cancel", errColor, textOnAccent) { listener?.onCancelContextualSynonyms() }
            } else {
                makeMiniBtn(
                    label = "Context (AI)",
                    bg = if (st.canUseAi) accentColor else specialColor,
                    fg = if (st.canUseAi) textOnAccent else textSecondary,
                ) {
                    listener?.onRequestContextualSynonyms()
                }.apply { isEnabled = st.canUseAi }
            }
            headRow.addView(aiBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            })
        }
        card.addView(headRow)

        if (st.aiRunning) {
            card.addView(TextView(context).apply {
                text = "Asking ${currentAiState.config.model}\u2026"
                setTextColor(textSecondary)
                textSize = 11.5f
                setPadding(0, dp(3), 0, 0)
            })
        }

        if (!st.aiDisabledReason.isNullOrBlank() && !targetWord.isNullOrBlank() && !st.canUseAi) {
            card.addView(TextView(context).apply {
                text = st.aiDisabledReason
                setTextColor(textSecondary)
                textSize = 11f
                setPadding(0, dp(3), 0, 0)
            })
        }

        if (!st.aiError.isNullOrBlank()) {
            card.addView(TextView(context).apply {
                text = st.aiError
                setTextColor(errColor)
                textSize = 11.5f
                setPadding(0, dp(4), 0, 0)
            })
        }

        if (st.aiGroups.isNotEmpty() && !targetWord.isNullOrBlank()) {
            val aiHdr = if (!st.aiModel.isNullOrBlank()) "In context (${st.aiModel})" else "In context (AI)"
            card.addView(makeSectionHeader(aiHdr))
            renderSynonymGroups(card, targetWord, st.start, st.end, st.aiGroups, fromAi = true)
        }

        val lookup = st.lookup
        if (lookup != null && !targetWord.isNullOrBlank()) {
            if (lookup.senses.isEmpty()) {
                card.addView(TextView(context).apply {
                    text = "No offline synonym clusters for \"$targetWord\"."
                    setTextColor(textSecondary)
                    textSize = 12f
                    setPadding(0, dp(6), 0, 0)
                })
            } else {
                for (sense in lookup.senses.take(6)) {
                    val glossHead = if (sense.gloss.isNotBlank()) "${sense.posLabel} \u00b7 ${sense.gloss}" else sense.posLabel
                    card.addView(makeSectionHeader(glossHead))
                    renderSynonymGroups(card, targetWord, st.start, st.end, sense.groups, fromAi = false)
                }
            }
        }

        contentContainer.addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        })
    }

    private fun renderSynonymGroups(
        parent: LinearLayout,
        targetWord: String,
        start: Int,
        end: Int,
        groups: List<McPheeSynonymGroup>,
        fromAi: Boolean,
    ) {
        for (grp in groups) {
            val rowWrap = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), 0, dp(3))
            }
            val badge = TextView(context).apply {
                text = grp.label
                setTextColor(textPrimary)
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(6), dp(3), dp(6), dp(3))
                background = GradientDrawable().apply {
                    setColor(stratumChipBg(grp.id))
                    cornerRadius = dp(4).toFloat()
                }
            }
            rowWrap.addView(badge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            })

            val scroll = android.widget.HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
            }
            val chipRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val chipBg = stratumChipBg(grp.id)
            for (item in grp.items.take(10)) {
                chipRow.addView(
                    makeMiniBtn(item.text, chipBg, textPrimary) {
                        listener?.onApplySynonymChoice(targetWord, start, end, item.text, grp.id, fromAi)
                    },
                    pillParams(marginEnd = dp(4)),
                )
            }
            scroll.addView(chipRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            rowWrap.addView(scroll, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            parent.addView(rowWrap, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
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

    private fun addDictButton(row: LinearLayout, word: String) {
        if (listener?.isUndecidedWord(word) == true) return
        row.addView(makeMiniBtn("+Dict", bgColor) { listener?.onAddCustomWord(word) }, pillParams(marginEnd = dp(5)))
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
