package com.fuseki.mcpheekeyboard.trainer

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.R
import com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeAssetLoader
import com.fuseki.mcpheekeyboard.swipe.SwipeEngineHolder
import com.fuseki.mcpheekeyboard.telemetry.TelemetryRepository
import com.fuseki.mcpheekeyboard.telemetry.TrainingResultRecord
import com.fuseki.mcpheekeyboard.telemetry.TrainingRunRecord
import com.fuseki.mcpheekeyboard.ui.KeyboardChangerState
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.LayoutMiniMapView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * In-app keyboard self-test and layout trainer driving the real active [com.fuseki.mcpheekeyboard.KeyboardService]
 * via package-verified `privateImeOptions` (never mutating the user's saved default layout and never
 * writing drill text into `PersonalTypingModel` or `WritingArchiveStore`).
 */
class KeyboardTrainerActivity : AppCompatActivity(), TrainerLiveBridge.Listener {

    private lateinit var prefsStore: PrefsStore
    private lateinit var telemetryRepo: TelemetryRepository

    private var selectedMode: TrainerEngine.DrillMode = TrainerEngine.DrillMode.QUICK_CHECK
    private var layoutA: PrefsStore.QwertyDesign = PrefsStore.QwertyDesign.COMPACT_16_ASTRA
    private var layoutB: PrefsStore.QwertyDesign = PrefsStore.QwertyDesign.COMPACT_16_LOCAL

    private var activeRunId: String? = null
    private var activePlan: TrainerEngine.DrillPlan? = null
    private var activeItemIdx: Int = 0
    private var itemStartedMonoMs: Long = 0L
    private var runStartedEpochMs: Long = 0L
    private val outcomes = ArrayList<TrainerEngine.ItemOutcome>()
    private var lastImeWordEvent: TrainerLiveBridge.WordTelemetryEvent? = null
    private var isProgrammaticEdit: Boolean = false
    private var isImeActive: Boolean = false

    private val modeButtons = LinkedHashMap<TrainerEngine.DrillMode, TextView>()
    private lateinit var btnLayoutA: Button
    private lateinit var btnLayoutB: Button
    private lateinit var btnStart: Button
    private lateinit var textPlanNote: TextView
    private lateinit var imeGatePanel: LinearLayout
    private lateinit var textImeGateStatus: TextView

    private lateinit var drillPanel: LinearLayout
    private lateinit var progressDrill: ProgressBar
    private lateinit var textProgress: TextView
    private lateinit var textPrompt: TextView
    private lateinit var textPromptHint: TextView
    private lateinit var editDrillInput: EditText
    private lateinit var textLastFeedback: TextView

    private lateinit var scorecardPanel: LinearLayout
    private lateinit var textScorecardBody: TextView
    private lateinit var historyContainer: LinearLayout

    private val density by lazy { resources.displayMetrics.density }
    private fun dp(v: Int): Int = (v * density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }
        prefsStore = PrefsStore(this)
        telemetryRepo = TelemetryRepository.getInstance(this)
        SwipeEngineHolder.ensureStarted(this)

        layoutA = PrefsStore.QwertyDesign.findByIdOrNull(intent?.getStringExtra(EXTRA_LAYOUT_A))
            ?: prefsStore.qwertyDesign
        layoutB = PrefsStore.QwertyDesign.findByIdOrNull(intent?.getStringExtra(EXTRA_LAYOUT_B))
            ?: prefsStore.previousQwertyDesign?.takeIf { it != layoutA }
            ?: KeyboardChangerState.activeDesigns().firstOrNull { it != layoutA }
            ?: PrefsStore.QwertyDesign.entries.first { it != layoutA }
        intent?.getStringExtra(EXTRA_MODE)?.let { modeId ->
            TrainerEngine.DrillMode.entries.firstOrNull { it.id == modeId }?.let { selectedMode = it }
        }

        setContentView(buildContentView())
        updateModeAndLayoutControls()
        refreshImeGate()
        loadRecentHistory()
    }

    override fun onStart() {
        super.onStart()
        TrainerLiveBridge.register(this)
    }

    override fun onStop() {
        TrainerLiveBridge.unregister(this)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshImeGate()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            refreshImeGate()
        }
    }

    override fun onTrainerWordCommitted(event: TrainerLiveBridge.WordTelemetryEvent) {
        if (event.runId != activeRunId) return
        lastImeWordEvent = event
    }

    private fun buildContentView(): View {
        val bgPrimary = ContextCompat.getColor(this, R.color.primary)
        val bgCard = ContextCompat.getColor(this, R.color.key_background)
        val bgSpecial = ContextCompat.getColor(this, R.color.key_special_background)
        val accent = ContextCompat.getColor(this, R.color.secondary)
        val border = ContextCompat.getColor(this, R.color.key_border)
        val textPrimary = ContextCompat.getColor(this, R.color.text_primary)
        val textSecondary = ContextCompat.getColor(this, R.color.text_secondary)
        val textOnAccent = ContextCompat.getColor(this, R.color.text_on_accent)
        val errorColor = ContextCompat.getColor(this, R.color.error)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bgPrimary)
            fitsSystemWindows = true
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(18))
        }
        scroll.addView(root, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Header row
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "Keyboard Trainer"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        header.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val closeBtn = Button(this).apply {
            text = "Close"
            setTextColor(textPrimary)
            backgroundTintList = ContextCompat.getColorStateList(this@KeyboardTrainerActivity, R.color.key_special_background)
            setOnClickListener { finish() }
        }
        header.addView(closeBtn)
        root.addView(header)

        // Mode picker strip
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(4))
        }
        for (mode in TrainerEngine.DrillMode.entries) {
            val pill = TextView(this).apply {
                text = mode.label
                textSize = 12.5f
                gravity = Gravity.CENTER
                minHeight = dp(32)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setOnClickListener {
                    if (selectedMode != mode) {
                        selectedMode = mode
                        updateModeAndLayoutControls()
                    }
                }
            }
            modeButtons[mode] = pill
            modeRow.addView(
                pill,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)).apply {
                    marginEnd = dp(6)
                },
            )
        }
        val modeScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(modeRow)
        }
        root.addView(modeScroll)

        // Layout A / Layout B / Start row
        val pickerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        btnLayoutA = Button(this).apply {
            textSize = 12f
            isAllCaps = false
            setTextColor(textPrimary)
            backgroundTintList = ContextCompat.getColorStateList(this@KeyboardTrainerActivity, R.color.key_special_background)
            setOnClickListener { showLayoutPickerDialog(isLayoutB = false) }
        }
        btnLayoutB = Button(this).apply {
            textSize = 12f
            isAllCaps = false
            setTextColor(textPrimary)
            backgroundTintList = ContextCompat.getColorStateList(this@KeyboardTrainerActivity, R.color.key_special_background)
            setOnClickListener { showLayoutPickerDialog(isLayoutB = true) }
        }
        btnStart = Button(this).apply {
            text = "Start"
            textSize = 13f
            isAllCaps = false
            setTextColor(textOnAccent)
            backgroundTintList = ContextCompat.getColorStateList(this@KeyboardTrainerActivity, R.color.secondary)
            setOnClickListener { startNewRun() }
        }
        pickerRow.addView(btnLayoutA, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        pickerRow.addView(btnLayoutB, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
        pickerRow.addView(btnStart, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(pickerRow)

        textPlanNote = TextView(this).apply {
            textSize = 12f
            setTextColor(textSecondary)
            setPadding(0, dp(2), 0, dp(6))
        }
        root.addView(textPlanNote)

        // IME activation gate (hidden once McPhee Keyboard is active)
        imeGatePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xFFFFF4F4.toInt())
                setStroke(dp(1).coerceAtLeast(1), errorColor)
                cornerRadius = dp(8).toFloat()
            }
            setPadding(dp(10), dp(10), dp(10), dp(10))
            visibility = View.GONE
        }
        textImeGateStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(errorColor)
        }
        imeGatePanel.addView(textImeGateStatus)
        val imeButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        val enableBtn = Button(this).apply {
            text = "Enable Keyboard"
            isAllCaps = false
            setTextColor(textOnAccent)
            backgroundTintList = ContextCompat.getColorStateList(this@KeyboardTrainerActivity, R.color.secondary)
            setOnClickListener { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        }
        val selectBtn = Button(this).apply {
            text = "Select Keyboard"
            isAllCaps = false
            setTextColor(textOnAccent)
            backgroundTintList = ContextCompat.getColorStateList(this@KeyboardTrainerActivity, R.color.secondary)
            setOnClickListener {
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
            }
        }
        imeButtons.addView(enableBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        imeButtons.addView(selectBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        imeGatePanel.addView(imeButtons)
        root.addView(imeGatePanel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })

        // Active Drill Panel
        drillPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(bgCard)
                setStroke(dp(1).coerceAtLeast(1), border)
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(12), dp(10), dp(12), dp(12))
            visibility = View.GONE
        }
        textProgress = TextView(this).apply {
            textSize = 12f
            setTextColor(textSecondary)
            typeface = Typeface.MONOSPACE
        }
        progressDrill = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
        }
        textPrompt = TextView(this).apply {
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(10), dp(4), dp(2))
        }
        textPromptHint = TextView(this).apply {
            textSize = 12.5f
            setTextColor(textSecondary)
            gravity = Gravity.CENTER
            setPadding(dp(4), 0, dp(4), dp(8))
        }
        editDrillInput = EditText(this).apply {
            hint = "Type prompt here using McPhee Keyboard"
            textSize = 18f
            setTextColor(textPrimary)
            setHintTextColor(ContextCompat.getColor(this@KeyboardTrainerActivity, R.color.text_hint))
            background = GradientDrawable().apply {
                setColor(bgSpecial)
                setStroke(dp(1).coerceAtLeast(1), accent)
                cornerRadius = dp(8).toFloat()
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT
            setOnEditorActionListener { _, actionId, event ->
                val isEnter = actionId == EditorInfo.IME_ACTION_NEXT ||
                    actionId == EditorInfo.IME_ACTION_DONE ||
                    (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                if (isEnter) {
                    submitCurrentItem(editDrillInput.text?.toString().orEmpty())
                    true
                } else {
                    false
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (isProgrammaticEdit) return
                    val plan = activePlan ?: return
                    val item = plan.items.getOrNull(activeItemIdx) ?: return
                    val raw = s?.toString().orEmpty()
                    if (item.submitOnSpace && raw.endsWith(" ") && raw.trim().isNotEmpty()) {
                        submitCurrentItem(raw)
                    } else if (raw.endsWith("\n") && raw.trim().isNotEmpty()) {
                        submitCurrentItem(raw)
                    }
                }
            })
        }

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        textLastFeedback = TextView(this).apply {
            textSize = 12f
            setTextColor(textSecondary)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val skipBtn = Button(this).apply {
            text = "Skip"
            textSize = 12f
            isAllCaps = false
            setTextColor(textPrimary)
            backgroundTintList = ContextCompat.getColorStateList(this@KeyboardTrainerActivity, R.color.key_special_background)
            setOnClickListener { submitCurrentItem(editDrillInput.text?.toString().orEmpty(), forcedSkip = true) }
        }
        actionRow.addView(textLastFeedback, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        actionRow.addView(skipBtn)

        drillPanel.addView(textProgress)
        drillPanel.addView(progressDrill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(4) })
        drillPanel.addView(textPrompt)
        drillPanel.addView(textPromptHint)
        drillPanel.addView(editDrillInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        drillPanel.addView(actionRow)
        root.addView(drillPanel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })

        // Scorecard Panel
        scorecardPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(bgCard)
                setStroke(dp(1).coerceAtLeast(1), border)
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(12), dp(10), dp(12), dp(12))
            visibility = View.GONE
        }
        val scoreTitle = TextView(this).apply {
            text = "Run Scorecard"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
        }
        textScorecardBody = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(textPrimary)
            setPadding(0, dp(6), 0, 0)
        }
        scorecardPanel.addView(scoreTitle)
        scorecardPanel.addView(textScorecardBody)
        root.addView(scorecardPanel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })

        // History Section
        val histHeader = TextView(this).apply {
            text = "Recent Runs on This Geometry"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textSecondary)
            setPadding(0, dp(4), 0, dp(4))
        }
        historyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(histHeader)
        root.addView(historyContainer)

        return scroll
    }

    private fun updateModeAndLayoutControls() {
        val accent = ContextCompat.getColor(this, R.color.secondary)
        val cardBg = ContextCompat.getColor(this, R.color.key_background)
        val border = ContextCompat.getColor(this, R.color.key_border)
        val textPrimary = ContextCompat.getColor(this, R.color.text_primary)
        val textOnAccent = ContextCompat.getColor(this, R.color.text_on_accent)

        modeButtons.forEach { (mode, tv) ->
            val selected = mode == selectedMode
            tv.background = GradientDrawable().apply {
                setColor(if (selected) accent else cardBg)
                if (!selected) setStroke(dp(1).coerceAtLeast(1), border)
                cornerRadius = dp(7).toFloat()
            }
            tv.setTextColor(if (selected) textOnAccent else textPrimary)
            tv.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }

        val isAb = selectedMode == TrainerEngine.DrillMode.AB_TRIAL
        btnLayoutA.text = if (isAb) "A: ${layoutA.shortLabel} \u25be" else "Layout: ${layoutA.shortLabel} \u25be"
        btnLayoutB.visibility = if (isAb) View.VISIBLE else View.GONE
        btnLayoutB.text = "B: ${layoutB.shortLabel} \u25be"
        textPlanNote.text = selectedMode.description
        loadRecentHistory()
    }

    private fun showLayoutPickerDialog(isLayoutB: Boolean) {
        val designs = KeyboardChangerState.orderedDesigns()
        val labels = designs.map { d ->
            val tier = if (d.tier == PrefsStore.LayoutTier.LAB) " [Lab]" else ""
            "${d.shortLabel}$tier — ${d.letterKeyCount} keys"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(if (isLayoutB) "Pick Layout B" else "Pick Layout A")
            .setItems(labels) { _, idx ->
                val picked = designs[idx]
                if (isLayoutB) {
                    layoutB = picked
                    if (layoutB == layoutA) {
                        layoutA = designs.first { it != layoutB }
                    }
                } else {
                    layoutA = picked
                    if (layoutB == layoutA) {
                        layoutB = designs.first { it != layoutA }
                    }
                }
                updateModeAndLayoutControls()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refreshImeGate() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val enabledList = imm.enabledInputMethodList
        val isEnabled = enabledList.any { it.packageName == packageName }
        val activeNow = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            imm.currentInputMethodInfo?.packageName == packageName
        } else {
            val def = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            def?.let(ComponentName::unflattenFromString)?.packageName == packageName
        }
        isImeActive = isEnabled && activeNow
        if (isImeActive) {
            imeGatePanel.visibility = View.GONE
            btnStart.isEnabled = true
            btnStart.alpha = 1f
        } else {
            imeGatePanel.visibility = View.VISIBLE
            textImeGateStatus.text = if (!isEnabled) {
                "McPhee Keyboard is not enabled. Enable and select it before starting a drill."
            } else {
                "McPhee Keyboard is enabled but not active. Select it as the active keyboard to start."
            }
            btnStart.isEnabled = false
            btnStart.alpha = 0.45f
        }
    }

    private fun startNewRun() {
        if (!isImeActive) {
            refreshImeGate()
            return
        }
        btnStart.isEnabled = false
        val mode = selectedMode
        val a = layoutA
        val b = if (mode == TrainerEngine.DrillMode.AB_TRIAL) layoutB else null
        val seed = System.currentTimeMillis()
        lifecycleScope.launch {
            val plan = withContext(Dispatchers.IO) {
                val lexLines = if (mode == TrainerEngine.DrillMode.COLLISION_LAB) {
                    AndroidMcPheeAssetLoader(this@KeyboardTrainerActivity).readText("vendor/wordfreq/en-30k.txt").lineSequence()
                } else {
                    emptySequence()
                }
                TrainerEngine.buildDrillPlan(
                    mode = mode,
                    layoutA = a,
                    layoutB = b,
                    seed = seed,
                    lexiconLines = lexLines,
                )
            }
            beginPreparedPlan(plan)
            btnStart.isEnabled = isImeActive
        }
    }

    private fun beginPreparedPlan(plan: TrainerEngine.DrillPlan) {
        val runId = "tr_" + UUID.randomUUID().toString().replace("-", "").take(12)
        activeRunId = runId
        activePlan = plan
        activeItemIdx = 0
        outcomes.clear()
        lastImeWordEvent = null
        runStartedEpochMs = System.currentTimeMillis()

        telemetryRepo.recordTrainingRun(
            TrainingRunRecord(
                runId = runId,
                startedAtMs = runStartedEpochMs,
                mode = plan.mode.id,
                layoutA = plan.layoutA.id,
                geometryA = KeyboardLayout.geometryId(plan.layoutA),
                layoutB = plan.layoutB?.id,
                geometryB = plan.layoutB?.let { KeyboardLayout.geometryId(it) },
                seed = plan.seed,
                itemCount = plan.items.size,
            ),
        )

        if (plan.note.isNotBlank()) {
            textPlanNote.text = plan.note
        }
        scorecardPanel.visibility = View.GONE
        drillPanel.visibility = View.VISIBLE
        btnStart.text = "Restart"
        textLastFeedback.text = "Ready — type the target above"
        textLastFeedback.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        showCurrentItem(forceRestartIme = true)
    }

    private fun showCurrentItem(forceRestartIme: Boolean) {
        val plan = activePlan ?: return
        val runId = activeRunId ?: return
        val item = plan.items.getOrNull(activeItemIdx) ?: return
        val prevDesign = plan.items.getOrNull(activeItemIdx - 1)?.design

        textProgress.text = "Item ${activeItemIdx + 1}/${plan.items.size} \u00b7 ${item.blockLabel}"
        progressDrill.progress = (((activeItemIdx) * 100) / plan.items.size.coerceAtLeast(1))
        textPrompt.text = item.target
        textPrompt.textSize = if (item.submitOnSpace) 26f else 18f
        textPromptHint.text = item.hint

        isProgrammaticEdit = true
        editDrillInput.setText("")
        editDrillInput.inputType = if (item.submitOnSpace) {
            InputType.TYPE_CLASS_TEXT
        } else {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        isProgrammaticEdit = false

        val newOpts = TrainerEngine.formatPrivateImeOptions(
            runId = runId,
            design = item.design,
            freezeCalibration = plan.freezeCalibration,
        )
        val layoutChanged = forceRestartIme || prevDesign != item.design || editDrillInput.privateImeOptions != newOpts
        if (layoutChanged) {
            editDrillInput.privateImeOptions = newOpts
        }
        editDrillInput.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        if (layoutChanged) {
            imm.restartInput(editDrillInput)
        }
        imm.showSoftInput(editDrillInput, InputMethodManager.SHOW_IMPLICIT)

        lastImeWordEvent = null
        itemStartedMonoMs = SystemClock.uptimeMillis()
    }

    private fun submitCurrentItem(rawFieldText: String, forcedSkip: Boolean = false) {
        val plan = activePlan ?: return
        val runId = activeRunId ?: return
        val item = plan.items.getOrNull(activeItemIdx) ?: return
        val typed = if (forcedSkip) "" else rawFieldText.trim()
        val durationMs = (SystemClock.uptimeMillis() - itemStartedMonoMs).coerceAtLeast(80L)
        val imeEv = lastImeWordEvent?.takeIf { it.runId == runId && it.layoutId == item.design.id }
        lastImeWordEvent = null

        val suggester = SwipeEngineHolder.suggesterOrNull()
        val isVerified: (String) -> Boolean = { w -> suggester?.isVerifiedWord(w) ?: true }

        val rawTyped = imeEv?.rawTyped ?: typed
        val top1 = imeEv?.top1Candidate ?: typed
        val offered = imeEv?.offeredCandidates.orEmpty()
        val cause = TrainerEngine.classifyOutcome(
            design = item.design,
            target = item.target,
            typedText = typed,
            rawTyped = rawTyped,
            top1Candidate = top1,
            offeredCandidates = offered,
            isVerifiedWord = isVerified,
        )
        val matchedExact = cause == TrainerEngine.MissCause.EXACT
        val top1Matched = if (item.submitOnSpace) {
            top1.equals(item.target, ignoreCase = false) || (matchedExact && imeEv?.chipRescued != true)
        } else {
            matchedExact
        }
        val chipRescued = matchedExact && (imeEv?.chipRescued == true)
        val rawTaps = imeEv?.rawTaps?.takeIf { it > 0 } ?: typed.length.coerceAtLeast(1)
        val bkspTaps = imeEv?.backspaceTaps ?: 0
        val bkspRepeats = imeEv?.backspaceRepeats ?: 0

        val outcome = TrainerEngine.ItemOutcome(
            item = item,
            typedText = typed,
            rawTyped = rawTyped,
            top1Candidate = top1,
            offeredCandidates = offered,
            matchedExact = matchedExact,
            top1Matched = top1Matched,
            chipRescued = chipRescued,
            cause = cause,
            rawTaps = rawTaps,
            expectedTaps = item.target.length,
            backspaceTaps = bkspTaps,
            backspaceRepeats = bkspRepeats,
            durationMs = durationMs,
            touchedKeyLabels = imeEv?.touchedKeyLabels.orEmpty(),
        )
        outcomes.add(outcome)

        val offeredJson = if (offered.isEmpty()) null else buildJsonArray {
            for (c in offered) add(JsonPrimitive(c))
        }.toString()

        telemetryRepo.recordTrainingResult(
            TrainingResultRecord(
                runId = runId,
                blockIndex = item.blockIndex,
                itemIndex = item.itemIndex,
                layoutId = item.design.id,
                geometryId = KeyboardLayout.geometryId(item.design),
                targetText = item.target,
                typedText = typed,
                top1Candidate = top1,
                offeredJson = offeredJson,
                matchedExact = matchedExact,
                top1Matched = top1Matched,
                chipRescued = chipRescued,
                causeCode = cause.code,
                rawTaps = rawTaps,
                backspaceTaps = bkspTaps,
                backspaceRepeats = bkspRepeats,
                durationMs = durationMs,
                tsMs = System.currentTimeMillis(),
            ),
        )

        if (matchedExact) {
            val tag = if (chipRescued) "Chip rescue" else "Exact"
            textLastFeedback.text = "\u2713 ${item.target} ($tag)"
            textLastFeedback.setTextColor(ContextCompat.getColor(this, R.color.success))
        } else {
            val got = typed.ifEmpty { "(skipped)" }
            textLastFeedback.text = "\u2717 $got \u2260 ${item.target} \u00b7 ${cause.label}"
            textLastFeedback.setTextColor(ContextCompat.getColor(this, R.color.error))
        }

        activeItemIdx++
        if (activeItemIdx < plan.items.size) {
            showCurrentItem(forceRestartIme = false)
        } else {
            finishRun(runId, plan)
        }
    }

    private fun finishRun(runId: String, plan: TrainerEngine.DrillPlan) {
        val endedAtMs = System.currentTimeMillis()
        val scorecard = TrainerEngine.computeScorecard(runId, plan, outcomes)

        // Clear privateImeOptions so KeyboardService drops session override immediately.
        editDrillInput.privateImeOptions = null
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(editDrillInput.windowToken, 0)

        telemetryRepo.recordTrainingRun(
            TrainingRunRecord(
                runId = runId,
                startedAtMs = runStartedEpochMs,
                endedAtMs = endedAtMs,
                mode = plan.mode.id,
                layoutA = plan.layoutA.id,
                geometryA = KeyboardLayout.geometryId(plan.layoutA),
                layoutB = plan.layoutB?.id,
                geometryB = plan.layoutB?.let { KeyboardLayout.geometryId(it) },
                seed = plan.seed,
                itemCount = plan.items.size,
                completedCount = outcomes.size,
                netWpm = scorecard.overall.netWpm,
                rawKeyAccPct = scorecard.overall.rawKeyAccPct,
                decoderTop1Pct = scorecard.overall.decoderTop1Pct,
                finalWordAccPct = scorecard.overall.finalWordAccPct,
                chipRescuePct = scorecard.overall.chipRescuePct,
                backspaceTaps = scorecard.overall.backspaceTaps,
                backspaceRepeats = scorecard.overall.backspaceRepeats,
            ),
        )
        if (scorecard.keyStats.isNotEmpty()) {
            telemetryRepo.recordTrainingKeyStats(runId, scorecard.keyStats)
        }

        activeRunId = null
        activePlan = null
        drillPanel.visibility = View.GONE
        scorecardPanel.visibility = View.VISIBLE
        textScorecardBody.text = formatScorecardText(plan, scorecard)
        loadRecentHistory()
    }

    private fun formatScorecardText(
        plan: TrainerEngine.DrillPlan,
        sc: TrainerEngine.RunScorecard,
    ): String {
        val sb = StringBuilder()
        val bScore = sc.layoutBScore
        if (bScore != null) {
            val a = sc.layoutAScore
            sb.appendLine(String.format(Locale.US, "%-16s %10s %10s", "Metric", a.design.chipCode, bScore.design.chipCode))
            sb.appendLine("--------------------------------------")
            sb.appendLine(String.format(Locale.US, "%-16s %9.1f %10.1f", "Net WPM", a.netWpm, bScore.netWpm))
            sb.appendLine(String.format(Locale.US, "%-16s %8.1f%% %9.1f%%", "Raw Key Acc", a.rawKeyAccPct, bScore.rawKeyAccPct))
            sb.appendLine(String.format(Locale.US, "%-16s %8.1f%% %9.1f%%", "Decoder Top-1", a.decoderTop1Pct, bScore.decoderTop1Pct))
            sb.appendLine(String.format(Locale.US, "%-16s %8.1f%% %9.1f%%", "Final Word Acc", a.finalWordAccPct, bScore.finalWordAccPct))
            sb.appendLine(String.format(Locale.US, "%-16s %8.1f%% %9.1f%%", "Chip Rescue", a.chipRescuePct, bScore.chipRescuePct))
            sb.appendLine(String.format(Locale.US, "%-16s %6d/%-3d %6d/%-3d", "Bksp tap/hold", a.backspaceTaps, a.backspaceRepeats, bScore.backspaceTaps, bScore.backspaceRepeats))
        } else {
            val o = sc.overall
            sb.appendLine("${plan.mode.label} \u00b7 ${o.design.shortLabel} (${o.exactCount}/${o.itemCount} exact)")
            sb.appendLine(String.format(Locale.US, "Net WPM:        %.1f", o.netWpm))
            sb.appendLine(String.format(Locale.US, "Raw Key Acc:    %.1f%%", o.rawKeyAccPct))
            sb.appendLine(String.format(Locale.US, "Decoder Top-1:  %.1f%%", o.decoderTop1Pct))
            sb.appendLine(String.format(Locale.US, "Final Word Acc: %.1f%%", o.finalWordAccPct))
            sb.appendLine(String.format(Locale.US, "Chip Rescue:    %.1f%%", o.chipRescuePct))
            sb.appendLine("Backspace:      ${o.backspaceTaps} taps, ${o.backspaceRepeats} hold repeats")
        }

        val misses = outcomes.filterNot { it.matchedExact }
        if (misses.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("Misses (${misses.size}):")
            for (m in misses.take(12)) {
                val got = m.typedText.ifEmpty { "(skip)" }
                sb.appendLine("  ${m.item.target} <- $got [${m.cause.label}]")
            }
        }

        val friction = sc.keyStats.filter { it.misses > 0 || it.backspaces > 0 }.take(6)
        if (friction.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("Highest-friction keys:")
            for (k in friction) {
                sb.appendLine("  ${k.keyLabel}: ${k.misses} miss, ${k.backspaces} bksp (${k.taps} taps)")
            }
        }
        return sb.toString().trimEnd()
    }

    private fun loadRecentHistory() {
        val geomId = KeyboardLayout.geometryId(layoutA)
        lifecycleScope.launch {
            val runs = runCatching { telemetryRepo.loadRecentTrainingRuns(geometryId = geomId, limit = 10) }
                .getOrDefault(emptyList())
            renderHistory(runs)
        }
    }

    private fun renderHistory(runs: List<TrainingRunRecord>) {
        historyContainer.removeAllViews()
        val textSecondary = ContextCompat.getColor(this, R.color.text_secondary)
        val textPrimary = ContextCompat.getColor(this, R.color.text_primary)
        val cardBg = ContextCompat.getColor(this, R.color.key_background)
        val border = ContextCompat.getColor(this, R.color.key_border)

        if (runs.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No completed training runs recorded on ${layoutA.shortLabel} yet."
                textSize = 12.5f
                setTextColor(textSecondary)
            }
            historyContainer.addView(empty)
            return
        }
        val fmt = SimpleDateFormat("MMM d HH:mm", Locale.US)
        for (r in runs) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(cardBg)
                    setStroke(dp(1).coerceAtLeast(1), border)
                    cornerRadius = dp(7).toFloat()
                }
                setPadding(dp(8), dp(6), dp(8), dp(6))
            }
            val miniDesign = PrefsStore.QwertyDesign.findByIdOrNull(r.layoutA) ?: layoutA
            val mini = LayoutMiniMapView(this).apply { design = miniDesign }
            card.addView(mini, LinearLayout.LayoutParams(dp(46), dp(26)).apply { marginEnd = dp(8) })

            val label = buildString {
                append(fmt.format(Date(r.startedAtMs)))
                append(" \u00b7 ")
                append(r.mode)
                if (r.layoutB != null) {
                    val bChip = PrefsStore.QwertyDesign.findByIdOrNull(r.layoutB)?.chipCode ?: r.layoutB
                    append(" (${miniDesign.chipCode} vs $bChip)")
                } else {
                    append(" (${miniDesign.chipCode})")
                }
                if (r.netWpm != null && r.finalWordAccPct != null) {
                    append(String.format(Locale.US, " \u00b7 %.1f WPM \u00b7 %.0f%% acc", r.netWpm, r.finalWordAccPct))
                } else {
                    append(" \u00b7 ${r.completedCount}/${r.itemCount}")
                }
            }
            val tv = TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(textPrimary)
            }
            card.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            historyContainer.addView(
                card,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(5)
                },
            )
        }
    }

    companion object {
        const val EXTRA_LAYOUT_A = "extra_layout_a"
        const val EXTRA_LAYOUT_B = "extra_layout_b"
        const val EXTRA_MODE = "extra_mode"
    }
}
