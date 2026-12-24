package com.fuseki.mcpheekeyboard.image

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.fuseki.mcpheekeyboard.R
import com.fuseki.mcpheekeyboard.SettingsActivity
import com.fuseki.mcpheekeyboard.clipboard.ClipboardRepository
import com.fuseki.mcpheekeyboard.llm.LlmConfig
import com.fuseki.mcpheekeyboard.llm.LlmConfigStore
import com.fuseki.mcpheekeyboard.storingScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Full-screen Handwritten & Styled PNG Output Studio.
 *
 * Provides two honest, first-class output modes from the same typed text:
 * 1. Local Phone PNG: 100% offline, instant deterministic Canvas handwriting renderer using bundled
 *    SIL OFL 1.1 handwriting fonts, paper fiber/ruling presets, authentic inks, and card sizes.
 * 2. AI Image Endpoint: Proper MultiImageClient-grade clients for Google Nano Banana, OpenAI GPT Image,
 *    xAI Grok API, Ideogram, Recraft, and BFL FLUX with multiple selectable & editable outer prompts
 *    (`{{input}}`), honest text progress (no fake loading placeholders), and direct PNG emission.
 */
class HandwritingOutputActivity : AppCompatActivity() {

    private enum class OutputMode { LOCAL, AI }

    private val scope = storingScope()
    private lateinit var configStore: LlmConfigStore
    private var fullConfig: LlmConfig = LlmConfig()
    private var imageConfig: ImageGenConfig = ImageGenConfig()

    private var launchCtx: HandwritingHandoff.LaunchContext? = null
    private var activeMode: OutputMode = OutputMode.LOCAL
    private var localStyle: LocalHandwritingStyle = LocalHandwritingStyle()
    private var activeLocalPresetId: String? = null
    private var selectedProvider: ImageProvider = ImageProvider.GOOGLE_GEMINI
    private var selectedPromptId: String = ImageGenConfig.DEFAULT_PROMPTS.first().id
    private var selectedAspectRatio: String = "3:4"
    private var showRenderedPromptPreview: Boolean = false
    private var previewExpanded: Boolean = false

    private var currentLocalOutput: RenderedPngOutput? = null
    private var currentAiOutput: RenderedPngOutput? = null
    private var displayedBitmap: Bitmap? = null

    private var localRenderJob: Job? = null
    private var aiGenJob: Job? = null
    private var aiTimerJob: Job? = null

    private val density by lazy { resources.displayMetrics.density }
    private val bgPage by lazy { ContextCompat.getColor(this, R.color.keyboard_background) }
    private val bgBar by lazy { ContextCompat.getColor(this, R.color.toolbar_background) }
    private val cardColor by lazy { ContextCompat.getColor(this, R.color.key_background) }
    private val specialColor by lazy { ContextCompat.getColor(this, R.color.key_special_background) }
    private val accentColor by lazy { ContextCompat.getColor(this, R.color.key_action_background) }
    private val borderColor by lazy { ContextCompat.getColor(this, R.color.key_border) }
    private val textPrimary by lazy { ContextCompat.getColor(this, R.color.text_primary) }
    private val textSecondary by lazy { ContextCompat.getColor(this, R.color.text_secondary) }
    private val textOnAccent by lazy { ContextCompat.getColor(this, R.color.text_on_accent) }
    private val errColor by lazy { ContextCompat.getColor(this, R.color.error) }
    private val errBgColor by lazy { ContextCompat.getColor(this, R.color.mcphee_misspelled_bg) }
    private val okColor by lazy { ContextCompat.getColor(this, R.color.success) }

    private lateinit var sendPngBtn: TextView
    private lateinit var metaBadge: TextView
    private lateinit var modeLocalBtn: TextView
    private lateinit var modeLocalBg: GradientDrawable
    private lateinit var modeAiBtn: TextView
    private lateinit var modeAiBg: GradientDrawable

    private lateinit var settingsNotice: TextView
    private lateinit var previewFrame: LinearLayout
    private lateinit var previewImage: ImageView
    private lateinit var statusLine: TextView
    private lateinit var errorCard: LinearLayout
    private lateinit var errorText: TextView
    private lateinit var cancelRow: LinearLayout

    private lateinit var sourceEdit: EditText
    private lateinit var localControlsContainer: LinearLayout
    private lateinit var aiControlsContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }
        configStore = LlmConfigStore(this)
        reloadConfig()

        val restored = savedInstanceState != null
        if (restored) {
            if (savedInstanceState.getBoolean(STATE_HAS_HOST, false)) {
                val initMode = runCatching {
                    HandwritingHandoff.InitialMode.valueOf(savedInstanceState.getString(STATE_HOST_INIT_MODE).orEmpty())
                }.getOrDefault(HandwritingHandoff.InitialMode.LOCAL)
                launchCtx = HandwritingHandoff.LaunchContext(
                    hostPackage = savedInstanceState.getString(STATE_HOST_PACKAGE),
                    hostFieldId = savedInstanceState.getInt(STATE_HOST_FIELD_ID, 0),
                    text = savedInstanceState.getString(STATE_SOURCE_TEXT).orEmpty(),
                    initialMode = initMode,
                )
            }
            activeMode = runCatching {
                OutputMode.valueOf(savedInstanceState.getString(STATE_ACTIVE_MODE).orEmpty())
            }.getOrDefault(OutputMode.LOCAL)
            localStyle = imageConfig.localStyle
            selectedProvider = runCatching {
                ImageProvider.valueOf(savedInstanceState.getString(STATE_PROVIDER).orEmpty())
            }.getOrDefault(imageConfig.activeProvider)
            selectedAspectRatio = savedInstanceState.getString(STATE_ASPECT_RATIO) ?: imageConfig.aspectRatio
            val savedPromptId = savedInstanceState.getString(STATE_PROMPT_ID)
            selectedPromptId = if (savedPromptId != null && imageConfig.effectivePrompts().any { it.id == savedPromptId }) {
                savedPromptId
            } else {
                imageConfig.effectivePrompts().first().id
            }
        } else {
            launchCtx = HandwritingHandoff.consumeLaunchContext()
            activeMode = when (launchCtx?.initialMode) {
                HandwritingHandoff.InitialMode.AI -> OutputMode.AI
                else -> OutputMode.LOCAL
            }
            localStyle = imageConfig.localStyle
            selectedProvider = imageConfig.activeProvider
            selectedAspectRatio = imageConfig.aspectRatio
            selectedPromptId = imageConfig.effectivePrompts().first().id
        }

        setContentView(buildUi())

        val initialText = if (restored) {
            savedInstanceState.getString(STATE_SOURCE_TEXT).orEmpty()
        } else {
            launchCtx?.text
                ?: intent.getStringExtra(EXTRA_INITIAL_TEXT)
                ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                ?: DEFAULT_SAMPLE_TEXT
        }
        sourceEdit.setText(initialText)

        syncModeUi()
        rebuildLocalControls()
        rebuildAiControls()
        if (activeMode == OutputMode.LOCAL) {
            scheduleLocalRender(delayMs = 0L)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SOURCE_TEXT, sourceEdit.text?.toString().orEmpty())
        outState.putString(STATE_ACTIVE_MODE, activeMode.name)
        outState.putString(STATE_PROVIDER, selectedProvider.name)
        outState.putString(STATE_ASPECT_RATIO, selectedAspectRatio)
        outState.putString(STATE_PROMPT_ID, selectedPromptId)
        val ctx = launchCtx
        outState.putBoolean(STATE_HAS_HOST, ctx != null)
        if (ctx != null) {
            outState.putString(STATE_HOST_PACKAGE, ctx.hostPackage)
            outState.putInt(STATE_HOST_FIELD_ID, ctx.hostFieldId)
            outState.putString(STATE_HOST_INIT_MODE, ctx.initialMode.name)
        }
    }

    override fun onResume() {
        super.onResume()
        reloadConfig()
        renderSettingsNotice()
        rebuildAiControls()
    }

    override fun onDestroy() {
        localRenderJob?.cancel()
        aiGenJob?.cancel()
        aiTimerJob?.cancel()
        previewImage.setImageDrawable(null)
        displayedBitmap?.recycle()
        displayedBitmap = null
        super.onDestroy()
    }

    private fun reloadConfig() {
        fullConfig = configStore.load()
        imageConfig = fullConfig.effectiveImageGen()
        val prompts = imageConfig.effectivePrompts()
        if (prompts.none { it.id == selectedPromptId }) {
            selectedPromptId = prompts.first().id
        }
    }

    private fun saveImageConfig(updated: ImageGenConfig) {
        scope.launch {
            val next = fullConfig.copy(imageGen = updated)
            if (configStore.save(next)) {
                imageConfig = updated
                fullConfig = next
            } else {
                reloadConfig()
            }
            renderSettingsNotice()
        }
    }

    private fun renderSettingsNotice() {
        val unreadable = fullConfig.unreadable
        settingsNotice.text = unreadable?.let { "$it Choices made here are not saved." }
        settingsNotice.visibility = if (unreadable != null) View.VISIBLE else View.GONE
    }

    private fun activeOutput(): RenderedPngOutput? = when (activeMode) {
        OutputMode.LOCAL -> currentLocalOutput
        OutputMode.AI -> currentAiOutput
    }

    private fun activePromptPreset(): ImagePromptPreset {
        val list = imageConfig.effectivePrompts()
        return list.firstOrNull { it.id == selectedPromptId } ?: list.first()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgPage)
            fitsSystemWindows = true
        }

        // --- Top Output Action Bar ---
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bgBar)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }

        val hasHost = launchCtx != null
        val (primaryBtn, _) = makePill(
            label = if (hasHost) "Send PNG" else "Close",
            bgColor = if (hasHost) accentColor else specialColor,
            fgColor = if (hasHost) textOnAccent else textPrimary,
            bold = true,
            stroke = if (hasHost) null else borderColor,
        ) {
            if (hasHost) sendPngBackToHost() else finish()
        }
        sendPngBtn = primaryBtn
        topBar.addView(sendPngBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)).apply {
            marginEnd = dp(6)
        })

        metaBadge = TextView(this).apply {
            textSize = 11.5f
            setTextColor(textSecondary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        topBar.addView(metaBadge, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(4)
        })

        val (copyBtn, _) = makePill("Copy", cardColor, textPrimary, bold = false, stroke = borderColor) {
            copyActivePng()
        }
        topBar.addView(copyBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply {
            marginEnd = dp(4)
        })

        val (saveBtn, _) = makePill("Save", cardColor, textPrimary, bold = false, stroke = borderColor) {
            saveActivePngToGallery()
        }
        topBar.addView(saveBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply {
            marginEnd = dp(4)
        })

        val (shareBtn, _) = makePill("Share", accentColor, textOnAccent, bold = true, stroke = null) {
            shareActivePng()
        }
        topBar.addView(shareBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)))
        root.addView(topBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // --- Mode Switcher Bar ---
        val modeBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bgBar)
            setPadding(dp(6), 0, dp(6), dp(6))
        }
        val (localBtn, localBg) = makePill("Local Phone PNG", accentColor, textOnAccent, bold = true, stroke = borderColor) {
            activeMode = OutputMode.LOCAL
            syncModeUi()
            if (currentLocalOutput == null) scheduleLocalRender(0L) else showOutputPreview(currentLocalOutput)
        }
        modeLocalBtn = localBtn
        modeLocalBg = localBg
        modeBar.addView(modeLocalBtn, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(5) })

        val (aiBtn, aiBg) = makePill("AI Image Endpoint", cardColor, textPrimary, bold = true, stroke = borderColor) {
            activeMode = OutputMode.AI
            syncModeUi()
            showOutputPreview(currentAiOutput)
        }
        modeAiBtn = aiBtn
        modeAiBg = aiBg
        modeBar.addView(modeAiBtn, LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(5) })

        val (cfgBtn, _) = makePill("API Setup", specialColor, textPrimary, bold = false, stroke = borderColor) {
            openImageApiSettings()
        }
        modeBar.addView(cfgBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)))
        root.addView(modeBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        settingsNotice = TextView(this).apply {
            textSize = 12f
            setTextColor(errColor)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            visibility = View.GONE
        }
        root.addView(settingsNotice, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // --- Preview Stage (real bitmap or honest text status, never fake loading placeholders) ---
        previewFrame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(6))
            setBackgroundColor(bgPage)
        }

        previewImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            background = GradientDrawable().apply {
                setColor(cardColor)
                setStroke(dp(1), borderColor)
                cornerRadius = dp(6).toFloat()
            }
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setOnClickListener {
                previewExpanded = !previewExpanded
                updatePreviewHeight()
            }
        }
        previewFrame.addView(previewImage, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(230)))

        statusLine = TextView(this).apply {
            textSize = 12f
            setTextColor(textSecondary)
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), 0)
        }
        previewFrame.addView(statusLine, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        cancelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(4), 0, 0)
        }
        val (cancelBtn, _) = makePill("Cancel Generation", errColor, textOnAccent, bold = true, stroke = null) {
            cancelAiGeneration()
        }
        cancelRow.addView(cancelBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)))
        previewFrame.addView(cancelRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        errorCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(errBgColor)
                cornerRadius = dp(6).toFloat()
            }
        }
        errorText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(textPrimary)
        }
        errorCard.addView(errorText)
        val errActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        val (retryBtn, _) = makePill("Retry", accentColor, textOnAccent, bold = true, stroke = null) {
            if (activeMode == OutputMode.AI) triggerAiGeneration() else scheduleLocalRender(0L)
        }
        val (openCfgBtn, _) = makePill("API Settings", cardColor, textPrimary, bold = false, stroke = borderColor) {
            openImageApiSettings()
        }
        errActions.addView(retryBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(6) })
        errActions.addView(openCfgBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)))
        errorCard.addView(errActions)
        previewFrame.addView(errorCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        root.addView(previewFrame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // --- Scrollable Controls Body ---
        val controlsScroll = ScrollView(this).apply {
            isFillViewport = true
        }
        val controlsBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(16))
        }

        // Source text editor
        controlsBody.addView(sectionLabel("Text to render"))
        sourceEdit = EditText(this).apply {
            textSize = 14f
            setTextColor(textPrimary)
            hint = "Write or paste the exact text to render..."
            inputType = inputType or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setHintTextColor(textSecondary)
            minLines = 2
            maxLines = 5
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(cardColor)
                setStroke(dp(1), borderColor)
                cornerRadius = dp(6).toFloat()
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (activeMode == OutputMode.LOCAL) {
                        scheduleLocalRender(delayMs = 220L)
                    } else if (showRenderedPromptPreview) {
                        rebuildAiControls()
                    }
                }
            })
        }
        controlsBody.addView(sourceEdit, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })

        localControlsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        controlsBody.addView(localControlsContainer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        aiControlsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        controlsBody.addView(aiControlsContainer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        controlsScroll.addView(controlsBody)
        root.addView(controlsScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun updatePreviewHeight() {
        val lp = previewImage.layoutParams
        lp.height = if (previewExpanded) dp(420) else dp(230)
        previewImage.layoutParams = lp
    }

    private fun syncModeUi() {
        val isLocal = activeMode == OutputMode.LOCAL
        modeLocalBg.setColor(if (isLocal) accentColor else cardColor)
        modeLocalBtn.setTextColor(if (isLocal) textOnAccent else textPrimary)
        modeAiBg.setColor(if (!isLocal) accentColor else cardColor)
        modeAiBtn.setTextColor(if (!isLocal) textOnAccent else textPrimary)

        localControlsContainer.visibility = if (isLocal) View.VISIBLE else View.GONE
        aiControlsContainer.visibility = if (isLocal) View.GONE else View.VISIBLE
        if (isLocal) {
            errorCard.visibility = View.GONE
            cancelRow.visibility = View.GONE
        }
    }

    private fun rebuildLocalControls() {
        localControlsContainer.removeAllViews()

        localControlsContainer.addView(sectionLabel("Card Size (saved as default · fills whole card)"))
        localControlsContainer.addView(
            chipRow(
                CardSizePreset.entries.map { sz ->
                    ChipSpec(label = sz.label, selected = localStyle.cardSize == sz) {
                        localStyle = localStyle.copy(cardSize = sz)
                        selectedAspectRatio = sz.aiAspectRatio
                        saveImageConfig(
                            imageConfig.copy(
                                localStyle = localStyle,
                                aspectRatio = sz.aiAspectRatio,
                            ),
                        )
                        rebuildLocalControls()
                        rebuildAiControls()
                        scheduleLocalRender(0L)
                    }
                },
            ),
        )

        localControlsContainer.addView(sectionLabel("Realistic Handwriting Presets"))
        localControlsContainer.addView(
            chipRow(
                LocalHandwritingPresets.ALL.map { preset ->
                    ChipSpec(
                        label = preset.label,
                        selected = activeLocalPresetId == preset.id || preset.matchesLook(localStyle),
                    ) {
                        activeLocalPresetId = preset.id
                        localStyle = preset.applyTo(localStyle.cardSize)
                        saveImageConfig(imageConfig.copy(localStyle = localStyle))
                        rebuildLocalControls()
                        scheduleLocalRender(0L)
                    }
                },
            ),
        )

        localControlsContainer.addView(sectionLabel("Handwriting Style"))
        localControlsContainer.addView(
            chipRow(
                HandwritingFont.PICKER_ENTRIES.map { font ->
                    ChipSpec(label = font.label, selected = localStyle.font == font) {
                        activeLocalPresetId = null
                        localStyle = localStyle.copy(font = font)
                        saveImageConfig(imageConfig.copy(localStyle = localStyle))
                        rebuildLocalControls()
                        scheduleLocalRender(0L)
                    }
                },
            ),
        )

        localControlsContainer.addView(sectionLabel("Paper Surface"))
        localControlsContainer.addView(
            chipRow(
                PaperStyle.entries.map { paper ->
                    ChipSpec(label = paper.label, selected = localStyle.paper == paper) {
                        activeLocalPresetId = null
                        localStyle = localStyle.copy(paper = paper)
                        saveImageConfig(imageConfig.copy(localStyle = localStyle))
                        rebuildLocalControls()
                        scheduleLocalRender(0L)
                    }
                },
            ),
        )

        localControlsContainer.addView(sectionLabel("Ink Color"))
        localControlsContainer.addView(
            chipRow(
                InkColor.entries.map { ink ->
                    ChipSpec(label = ink.label, selected = localStyle.ink == ink) {
                        activeLocalPresetId = null
                        localStyle = localStyle.copy(ink = ink)
                        saveImageConfig(imageConfig.copy(localStyle = localStyle))
                        rebuildLocalControls()
                        scheduleLocalRender(0L)
                    }
                },
            ),
        )
    }

    private fun rebuildAiControls() {
        aiControlsContainer.removeAllViews()
        val running = aiGenJob?.isActive == true

        // Provider row
        aiControlsContainer.addView(sectionLabel("AI Image Provider (MultiImageClient contracts)"))
        aiControlsContainer.addView(
            chipRow(
                ImageProvider.entries.map { prov ->
                    val ready = imageConfig.isProviderConfigured(prov)
                    val label = if (ready) "${prov.shortLabel} \u2713" else prov.shortLabel
                    ChipSpec(label = label, selected = selectedProvider == prov) {
                        selectedProvider = prov
                        saveImageConfig(imageConfig.copy(activeProvider = prov))
                        rebuildAiControls()
                    }
                },
            ),
        )

        // Active provider model + configuration line
        val activeModel = imageConfig.effectiveModel(selectedProvider)
        val hasKey = imageConfig.isProviderConfigured(selectedProvider)
        val modelBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(6))
        }
        modelBar.addView(
            TextView(this).apply {
                text = "${selectedProvider.displayName} \u00b7 $activeModel" +
                    if (hasKey) " (ready)" else " (needs ${selectedProvider.authHeaderHint} key)"
                textSize = 12f
                setTextColor(if (hasKey) okColor else errColor)
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val (pickModelBtn, _) = makePill("Model", cardColor, textPrimary, bold = false, stroke = borderColor) {
            showModelPickerForProvider(selectedProvider)
        }
        modelBar.addView(pickModelBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)).apply {
            marginStart = dp(6)
        })
        aiControlsContainer.addView(modelBar)

        // Outer prompt style chips + Edit / + New / Manage All buttons
        val promptHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(4))
        }
        promptHeader.addView(
            sectionLabel("Outer Prompt Styles ({{input}})"),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val (editActiveBtn, _) = makePill("Edit", cardColor, textPrimary, bold = false, stroke = borderColor) {
            val prompts = imageConfig.effectivePrompts()
            val idx = prompts.indexOfFirst { it.id == selectedPromptId }.coerceAtLeast(0)
            ImagePromptDialogs.showEditSinglePromptDialog(
                context = this,
                currentConfig = imageConfig,
                existing = prompts[idx],
                index = idx,
            ) { updated ->
                saveImageConfig(updated)
                rebuildAiControls()
            }
        }
        val (addPromptBtn, _) = makePill("+ New", cardColor, textPrimary, bold = false, stroke = borderColor) {
            ImagePromptDialogs.showEditSinglePromptDialog(
                context = this,
                currentConfig = imageConfig,
                existing = null,
                index = -1,
            ) { updated ->
                saveImageConfig(updated)
                updated.effectivePrompts().lastOrNull()?.let { selectedPromptId = it.id }
                rebuildAiControls()
            }
        }
        val (manageBtn, _) = makePill("All", specialColor, textPrimary, bold = false, stroke = borderColor) {
            ImagePromptDialogs.showManagePromptsDialog(this, imageConfig) { updated ->
                saveImageConfig(updated)
                if (updated.effectivePrompts().none { it.id == selectedPromptId }) {
                    selectedPromptId = updated.effectivePrompts().first().id
                }
                rebuildAiControls()
            }
        }
        promptHeader.addView(editActiveBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)).apply { marginEnd = dp(4) })
        promptHeader.addView(addPromptBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)).apply { marginEnd = dp(4) })
        promptHeader.addView(manageBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)))
        aiControlsContainer.addView(promptHeader)

        val prompts = imageConfig.effectivePrompts()
        aiControlsContainer.addView(
            chipRow(
                prompts.map { preset ->
                    ChipSpec(label = preset.label, selected = preset.id == selectedPromptId) {
                        selectedPromptId = preset.id
                        selectedAspectRatio = preset.aspectRatio
                        if (preset.preferredProvider != null) {
                            selectedProvider = preset.preferredProvider
                        }
                        rebuildAiControls()
                    }
                },
            ),
        )

        // Aspect Ratio row
        aiControlsContainer.addView(sectionLabel("Aspect Ratio"))
        aiControlsContainer.addView(
            chipRow(
                ImageGenConfig.SUPPORTED_ASPECT_RATIOS.map { ar ->
                    ChipSpec(label = ar, selected = selectedAspectRatio == ar) {
                        selectedAspectRatio = ar
                        saveImageConfig(imageConfig.copy(aspectRatio = ar))
                        rebuildAiControls()
                    }
                },
            ),
        )

        // Provider-specific quality / size row
        if (selectedProvider == ImageProvider.GOOGLE_GEMINI) {
            aiControlsContainer.addView(sectionLabel("Google Image Size & Thinking Level"))
            val isNb3 = activeModel.equals("gemini-nano-banana-3", ignoreCase = true)
            val isPro = activeModel.equals("gemini-3-pro-image", ignoreCase = true)
            val sizeChoices = if (isNb3) ImageGenConfig.SUPPORTED_GOOGLE_SIZES else listOf("1K", "2K", "4K")
            aiControlsContainer.addView(
                chipRow(
                    sizeChoices.map { sz ->
                        ChipSpec(label = sz, selected = imageConfig.googleImageSize.equals(sz, ignoreCase = true)) {
                            saveImageConfig(imageConfig.copy(googleImageSize = sz))
                            rebuildAiControls()
                        }
                    },
                ),
            )
            if (!isPro) {
                aiControlsContainer.addView(
                    chipRow(
                        ImageGenConfig.SUPPORTED_GOOGLE_THINKING.map { lvl ->
                            val lbl = if (lvl.isEmpty()) "Think: Default" else "Think: $lvl"
                            ChipSpec(label = lbl, selected = imageConfig.googleThinkingLevel.equals(lvl, ignoreCase = true)) {
                                saveImageConfig(imageConfig.copy(googleThinkingLevel = lvl))
                                rebuildAiControls()
                            }
                        },
                    ),
                )
            }
        } else if (selectedProvider != ImageProvider.RECRAFT) {
            aiControlsContainer.addView(sectionLabel("Quality"))
            val qualityChoices = when (selectedProvider) {
                ImageProvider.OPENAI_GPT_IMAGE ->
                    if (activeModel.startsWith("gpt-image-2.5") || activeModel.startsWith("gpt-image-2.6")) {
                        ImageGenConfig.SUPPORTED_QUALITIES
                    } else {
                        listOf("low", "medium", "high")
                    }
                ImageProvider.XAI_GROK -> listOf("low", "medium", "auto")
                else -> listOf("low", "medium", "high")
            }
            aiControlsContainer.addView(
                chipRow(
                    qualityChoices.map { q ->
                        ChipSpec(label = q, selected = imageConfig.quality.equals(q, ignoreCase = true)) {
                            saveImageConfig(imageConfig.copy(quality = q))
                            rebuildAiControls()
                        }
                    },
                ),
            )
        }

        // Primary Generate button + Inspect exact rendered prompt toggle
        val genRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(4))
        }
        val activePreset = activePromptPreset()
        val (genBtn, _) = makePill(
            label = if (running) "Generating\u2026" else "Generate PNG (${activePreset.label})",
            bgColor = accentColor,
            fgColor = textOnAccent,
            bold = true,
            stroke = null,
        ) {
            if (!running) triggerAiGeneration()
        }.also { (v, _) ->
            v.isEnabled = !running
            v.alpha = if (running) 0.55f else 1f
        }
        genRow.addView(genBtn, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) })

        val (inspectBtn, _) = makePill(
            label = if (showRenderedPromptPreview) "Hide Prompt" else "View Prompt",
            bgColor = cardColor,
            fgColor = textPrimary,
            bold = false,
            stroke = borderColor,
        ) {
            showRenderedPromptPreview = !showRenderedPromptPreview
            rebuildAiControls()
        }
        genRow.addView(inspectBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42)))
        aiControlsContainer.addView(genRow)

        if (showRenderedPromptPreview) {
            val rendered = ImageGenConfig.renderOuterPrompt(
                activePreset.promptTemplate,
                sourceEdit.text?.toString().orEmpty(),
            )
            val charCount = ImageProviderClient.countPromptCodePoints(rendered)
            val promptBox = TextView(this).apply {
                text = "Exact prompt ($charCount chars):\n\n$rendered"
                textSize = 11.5f
                setTextColor(textSecondary)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply {
                    setColor(cardColor)
                    setStroke(dp(1), borderColor)
                    cornerRadius = dp(6).toFloat()
                }
            }
            aiControlsContainer.addView(promptBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            })
        }
    }

    private fun showModelPickerForProvider(provider: ImageProvider) {
        val models = provider.knownModels.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("${provider.displayName} Models")
            .setItems(models) { _, which ->
                val chosen = models[which]
                val updated = imageConfig.withProviderSettings(
                    provider = provider,
                    model = chosen,
                    endpointUrl = imageConfig.effectiveEndpoint(provider),
                    apiKey = imageConfig.effectiveApiKey(provider),
                )
                saveImageConfig(updated)
                rebuildAiControls()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun scheduleLocalRender(delayMs: Long) {
        localRenderJob?.cancel()
        val text = sourceEdit.text?.toString().orEmpty()
        if (text.isBlank()) {
            statusLine.text = "Type text below to preview a handwritten PNG."
            metaBadge.text = "Empty"
            return
        }
        val styleSnapshot = localStyle
        val presetLabel = LocalHandwritingPresets.ALL.firstOrNull { it.matchesLook(styleSnapshot) }?.label
        localRenderJob = scope.launch {
            if (delayMs > 0L) delay(delayMs)
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    LocalHandwritingRenderer.render(
                        context = this@HandwritingOutputActivity,
                        text = text,
                        style = styleSnapshot,
                        presetLabel = presetLabel,
                    )
                }
            }
            result.onSuccess { rendered ->
                currentLocalOutput = rendered
                if (activeMode == OutputMode.LOCAL) {
                    errorCard.visibility = View.GONE
                    showOutputPreview(rendered)
                }
            }.onFailure { err ->
                Log.e(TAG, "LOCAL_PNG_RENDER_FAILED err=${err.javaClass.simpleName}")
                if (activeMode == OutputMode.LOCAL) {
                    errorText.text = "Local PNG render error: ${err.message ?: err.javaClass.simpleName}"
                    errorCard.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun triggerAiGeneration() {
        val rawText = sourceEdit.text?.toString().orEmpty().trim()
        if (rawText.isEmpty()) {
            Toast.makeText(this, "Enter text before generating", Toast.LENGTH_SHORT).show()
            return
        }
        reloadConfig()
        val provider = selectedProvider
        val model = imageConfig.effectiveModel(provider)
        val preset = activePromptPreset()
        val renderedPrompt = ImageGenConfig.renderOuterPrompt(preset.promptTemplate, rawText)
        val cfgSnapshot = imageConfig.copy(activeProvider = provider, aspectRatio = selectedAspectRatio)

        aiGenJob?.cancel()
        aiTimerJob?.cancel()
        errorCard.visibility = View.GONE
        cancelRow.visibility = View.VISIBLE
        val startedAt = System.currentTimeMillis()
        statusLine.text = "Generating via ${provider.displayName} ($model) — 0.0s…"
        metaBadge.text = "Running…"

        aiTimerJob = scope.launch {
            while (isActive) {
                delay(250L)
                val sec = (System.currentTimeMillis() - startedAt) / 1000.0
                statusLine.text = "Generating via ${provider.displayName} ($model) — %.1fs…".format(sec)
            }
        }

        aiGenJob = scope.launch {
            try {
                val res = ImageProviderClient.generateImage(
                    config = cfgSnapshot,
                    renderedPrompt = renderedPrompt,
                    aspectRatioOverride = selectedAspectRatio,
                    providerOverride = provider,
                )
                aiTimerJob?.cancel()
                cancelRow.visibility = View.GONE
                when (res) {
                    is ImageGenResult.Success -> {
                        val rendered = RenderedPngOutput(
                            pngBytes = res.pngBytes,
                            widthPx = res.widthPx,
                            heightPx = res.heightPx,
                            durationMs = res.latencyMs,
                            engineLabel = "${res.provider.shortLabel} · ${res.model}",
                            styleLabel = preset.label,
                            isAiGenerated = true,
                            store = {
                                PngStorageHelper.savePngBytes(
                                    context = this@HandwritingOutputActivity,
                                    pngBytes = it,
                                    stem = "ai_${res.provider.id}_${preset.id}",
                                )
                            },
                        )
                        // An AI picture was paid for, so it is stored whether it is used or not.
                        storedFile(rendered)
                        currentAiOutput = rendered
                        errorCard.visibility = View.GONE
                        if (activeMode == OutputMode.AI) {
                            showOutputPreview(rendered)
                        }
                    }
                    is ImageGenResult.Error -> {
                        Log.w(TAG, "AI_PNG_FAILED code=${res.code} status=${res.httpStatus ?: 0} provider=${provider.id}")
                        statusLine.text = "Generation failed"
                        metaBadge.text = res.code
                        errorText.text = "${res.code}: ${res.userMessage}"
                        errorCard.visibility = View.VISIBLE
                    }
                }
            } catch (ce: CancellationException) {
                aiTimerJob?.cancel()
                cancelRow.visibility = View.GONE
                statusLine.text = "Canceled."
                throw ce
            } finally {
                rebuildAiControls()
            }
        }
        rebuildAiControls()
    }

    private fun cancelAiGeneration() {
        aiGenJob?.cancel()
        aiGenJob = null
        aiTimerJob?.cancel()
        aiTimerJob = null
        cancelRow.visibility = View.GONE
        statusLine.text = "Generation canceled."
        rebuildAiControls()
    }

    private fun showOutputPreview(output: RenderedPngOutput?) {
        if (output == null) {
            previewImage.setImageDrawable(null)
            displayedBitmap?.recycle()
            displayedBitmap = null
            if (activeMode == OutputMode.AI) {
                val preset = activePromptPreset()
                statusLine.text = "Choose an outer prompt and tap Generate PNG (${preset.label})."
                metaBadge.text = "${selectedProvider.shortLabel} · ${imageConfig.effectiveModel(selectedProvider)}"
            } else {
                statusLine.text = "Type text below to preview."
                metaBadge.text = "Local PNG"
            }
            return
        }
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                decodePreviewBitmap(output.pngBytes)
            }
            if (bmp != null) {
                previewImage.setImageBitmap(bmp)
                displayedBitmap?.let { old -> if (old !== bmp && !old.isRecycled) old.recycle() }
                displayedBitmap = bmp
            }
            val kb = (output.pngBytes.size + 512) / 1024
            val dur = if (output.durationMs >= 1000L) {
                "%.1fs".format(output.durationMs / 1000.0)
            } else {
                "${output.durationMs}ms"
            }
            metaBadge.text = "${output.widthPx}\u00d7${output.heightPx} \u00b7 ${kb}KB"
            statusLine.text = "${output.engineLabel} \u00b7 ${output.styleLabel} \u00b7 $dur (tap image to zoom)"
        }
    }

    private fun decodePreviewBitmap(png: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxSide / sample > 1800) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(png, 0, png.size, opts)
    }

    /** Gives [use] the picture on screen as a stored file, or says why there is none. */
    private fun useActivePng(noneText: String, use: suspend (RenderedPngOutput, File) -> Unit) {
        val out = activeOutput()
        if (out == null) {
            Toast.makeText(this, noneText, Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch { storedFile(out)?.let { use(out, it) } }
    }

    /** The file of [out], or null after reporting that it could not be written. */
    private suspend fun storedFile(out: RenderedPngOutput): File? {
        val stored = withContext(Dispatchers.IO) { runCatching { out.file } }
        stored.onFailure { err ->
            Log.e(TAG, "PNG_STORE_FAILED err=${err.javaClass.simpleName}")
            Toast.makeText(
                this,
                "PNG could not be stored (${err.javaClass.simpleName}). It is only on this screen.",
                Toast.LENGTH_LONG,
            ).show()
        }
        return stored.getOrNull()
    }

    private fun sendPngBackToHost() {
        val ctx = launchCtx ?: run {
            finish()
            return
        }
        useActivePng("No PNG ready to send yet") { out, file ->
            HandwritingHandoff.setPendingPngReturn(
                HandwritingHandoff.PendingPngReturn(
                    hostPackage = ctx.hostPackage,
                    hostFieldId = ctx.hostFieldId,
                    pngFilePath = file.absolutePath,
                    label = "${out.engineLabel} (${out.styleLabel})",
                ),
            )
            finish()
        }
    }

    private fun copyActivePng() = useActivePng("No PNG ready to copy yet") { _, file ->
        val ok = PngStorageHelper.copyPngToClipboard(
            context = this,
            pngFile = file,
            clipboardRepository = ClipboardRepository.getInstance(this),
        )
        Toast.makeText(
            this,
            if (ok) "Copied PNG to clipboard & Paste History" else "Failed to copy PNG",
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun saveActivePngToGallery() = useActivePng("No PNG ready to save yet") { _, file ->
        val saved = withContext(Dispatchers.IO) {
            PngStorageHelper.saveToPicturesGallery(this@HandwritingOutputActivity, file)
        }
        Toast.makeText(
            this,
            if (saved != null) "Saved PNG to Pictures/McPheeNotes" else "Failed to save PNG to Pictures",
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun shareActivePng() = useActivePng("No PNG ready to share yet") { _, file ->
        val chooser = PngStorageHelper.buildShareIntent(this, file)
        if (chooser == null) {
            Toast.makeText(this, "Could not prepare PNG share URI", Toast.LENGTH_SHORT).show()
        } else {
            startActivity(chooser)
        }
    }

    private fun openImageApiSettings() {
        val intent = Intent(this, SettingsActivity::class.java).apply {
            putExtra(SettingsActivity.EXTRA_FOCUS_IMAGE_GEN, true)
        }
        startActivity(intent)
    }

    private data class ChipSpec(
        val label: String,
        val selected: Boolean,
        val onClick: () -> Unit,
    )

    private fun chipRow(items: List<ChipSpec>): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(6))
        }
        for ((idx, item) in items.withIndex()) {
            val (btn, _) = makePill(
                label = item.label,
                bgColor = if (item.selected) accentColor else cardColor,
                fgColor = if (item.selected) textOnAccent else textPrimary,
                bold = item.selected,
                stroke = if (item.selected) null else borderColor,
                onClick = item.onClick,
            )
            row.addView(btn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)).apply {
                if (idx < items.lastIndex) marginEnd = dp(5)
            })
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(row)
        }
    }

    private fun sectionLabel(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(textSecondary)
        setPadding(0, dp(2), 0, dp(2))
    }

    private fun makePill(
        label: String,
        bgColor: Int,
        fgColor: Int,
        bold: Boolean,
        stroke: Int?,
        onClick: () -> Unit,
    ): Pair<TextView, GradientDrawable> {
        val gd = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(6).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }
        val tv = TextView(this).apply {
            text = label
            textSize = 12.5f
            setTextColor(fgColor)
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = gd
            setOnClickListener { onClick() }
        }
        return tv to gd
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    companion object {
        private const val TAG = "HandwritingOutput"
        const val EXTRA_INITIAL_TEXT = "initial_text"
        private const val STATE_SOURCE_TEXT = "png_source_text"
        private const val STATE_ACTIVE_MODE = "png_active_mode"
        private const val STATE_PROVIDER = "png_provider"
        private const val STATE_ASPECT_RATIO = "png_aspect_ratio"
        private const val STATE_PROMPT_ID = "png_prompt_id"
        private const val STATE_HAS_HOST = "png_has_host"
        private const val STATE_HOST_PACKAGE = "png_host_pkg"
        private const val STATE_HOST_FIELD_ID = "png_host_field_id"
        private const val STATE_HOST_INIT_MODE = "png_host_init_mode"
        private const val DEFAULT_SAMPLE_TEXT =
            "Thank you for the afternoon walk along the ridge. Let's meet again next Saturday at 4:30."
    }
}
