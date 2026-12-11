package com.fuseki.mcpheekeyboard

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.view.textservice.TextServicesManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.fuseki.mcpheekeyboard.clipboard.ClipboardHistoryActivity
import com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeLogger
import com.fuseki.mcpheekeyboard.mcphee.McPheeRuntimeHolder
import com.fuseki.mcpheekeyboard.swipe.SwipeEngineHolder
import com.fuseki.mcpheekeyboard.telemetry.TelemetryRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Companion launcher & settings UI with IME activation helpers, McPhee runtime diagnostics,
 * dictionary manager, keyboard preferences, clipboard history launcher, and an interactive McPhee playground.
 */
class SettingsActivity : AppCompatActivity() {

    private val logger = AndroidMcPheeLogger()
    private lateinit var prefsStore: PrefsStore

    private lateinit var textBuildInfo: TextView
    private lateinit var textKeyboardStatus: TextView
    private lateinit var textSpellCheckerStatus: TextView
    private lateinit var textMcpheeStatus: TextView
    private lateinit var textTelemetryStatus: TextView
    private lateinit var buttonRetryMcphee: Button
    private lateinit var editPlayground: EditText
    private lateinit var textPlaygroundSummary: TextView

    private var playgroundAnalyzeJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        prefsStore = PrefsStore(this)
        McPheeRuntimeHolder.ensureStarted(this, prefsStore.defaultProfile)
        SwipeEngineHolder.ensureStarted(this)

        textBuildInfo = findViewById(R.id.textBuildInfo)
        textBuildInfo.setOnClickListener { updateBuildInfo() }
        textKeyboardStatus = findViewById(R.id.textKeyboardStatus)
        textSpellCheckerStatus = findViewById(R.id.textSpellCheckerStatus)
        textMcpheeStatus = findViewById(R.id.textMcpheeStatus)
        textTelemetryStatus = findViewById(R.id.textTelemetryStatus)
        buttonRetryMcphee = findViewById(R.id.buttonRetryMcphee)
        editPlayground = findViewById(R.id.editPlayground)
        textPlaygroundSummary = findViewById(R.id.textPlaygroundSummary)

        updateBuildInfo()
        setupEnableButtons()
        setupMcpheeSection()
        setupPreferencesSection()
        setupPlaygroundSection()
        setupClipboardSection()
        updateTelemetryStatus()

        lifecycleScope.launch {
            combine(
                McPheeRuntimeHolder.state,
                SwipeEngineHolder.state,
            ) { mcpheeState, swipeState -> mcpheeState to swipeState }
                .collectLatest { (mcpheeState, swipeState) ->
                    renderRuntimeStates(mcpheeState, swipeState)
                    if (mcpheeState.status == McPheeRuntimeHolder.Status.READY) {
                        schedulePlaygroundSummary(0L)
                    }
                }
        }
    }

    override fun onResume() {
        super.onResume()
        updateBuildInfo()
        updateKeyboardStatus()
        updateSpellCheckerStatus()
        updateTelemetryStatus()
        renderRuntimeStates(McPheeRuntimeHolder.state.value, SwipeEngineHolder.state.value)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            updateBuildInfo()
            updateKeyboardStatus()
            updateSpellCheckerStatus()
        }
    }

    private fun updateBuildInfo() {
        val installTimeMs = runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0)
            }
            info.lastUpdateTime
        }.onFailure { err ->
            logger.error("BUILD_INFO_PACKAGE_LOOKUP_FAILED err=${err.javaClass.simpleName}", err)
        }.getOrNull()

        textBuildInfo.text = BuildInfoFormatter.formatBanner(
            versionName = BuildConfig.VERSION_NAME,
            buildNumber = BuildConfig.VERSION_CODE,
            gitRef = BuildConfig.GIT_REF,
            buildTimeEpochMs = BuildConfig.BUILD_TIME_EPOCH_MS,
            installTimeEpochMs = installTimeMs,
            nowEpochMs = System.currentTimeMillis(),
        )
    }

    private fun setupEnableButtons() {
        findViewById<Button>(R.id.buttonEnableKeyboard).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        findViewById<Button>(R.id.buttonSelectKeyboard).setOnClickListener {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
        findViewById<Button>(R.id.buttonSpellCheckerSettings).setOnClickListener {
            openSpellCheckerSettings()
        }
        updateKeyboardStatus()
        updateSpellCheckerStatus()
    }

    private fun openSpellCheckerSettings() {
        val intent = Intent().setComponent(
            ComponentName(
                "com.android.settings",
                "com.android.settings.Settings\$SpellCheckersSettingsActivity",
            ),
        )
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            logger.error("SPELL_CHECKER_SETTINGS_ACTIVITY_MISSING", e)
            runCatching {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }.onFailure { fallbackErr ->
                logger.error("INPUT_METHOD_SETTINGS_ACTIVITY_MISSING", fallbackErr)
            }
            Toast.makeText(
                this,
                "Open System -> Keyboard -> Spell checker and choose McPhee Keyboard.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun updateSpellCheckerStatus() {
        val (statusText, colorRes) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val tsm = getSystemService(TextServicesManager::class.java)
            if (tsm == null) {
                "Android Spell Checker service is unavailable on this device." to R.color.error
            } else if (!tsm.isSpellCheckerEnabled) {
                "System Spell Checker is OFF. Tap 'Spell Checker Settings' to turn it on and pick McPhee Keyboard." to R.color.error
            } else {
                val current = tsm.currentSpellCheckerInfo
                val label = current?.loadLabel(packageManager)?.toString()?.takeIf { it.isNotBlank() }
                    ?: current?.packageName
                if (current?.packageName == packageName) {
                    "System Spell Checker is active (McPhee Keyboard — inline underlines in native fields)." to R.color.success
                } else {
                    "System Spell Checker is set to ${label ?: "another service"}. Tap 'Spell Checker Settings' to select McPhee Keyboard." to R.color.error
                }
            }
        } else {
            val enabled = Settings.Secure.getInt(contentResolver, "spell_checker_enabled", 1) != 0
            val selected = Settings.Secure.getString(contentResolver, "selected_spell_checker")
            val selectedPkg = selected?.let(ComponentName::unflattenFromString)?.packageName
            when {
                !enabled ->
                    "System Spell Checker is OFF. Tap 'Spell Checker Settings' to turn it on and pick McPhee Keyboard." to R.color.error
                selectedPkg == packageName ->
                    "System Spell Checker is active (McPhee Keyboard — inline underlines in native fields)." to R.color.success
                else ->
                    "System Spell Checker is set to ${selectedPkg ?: "another service"}. Tap 'Spell Checker Settings' to select McPhee Keyboard." to R.color.error
            }
        }
        textSpellCheckerStatus.text = statusText
        textSpellCheckerStatus.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    private fun updateKeyboardStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val enabledList = imm.enabledInputMethodList
        val isEnabled = enabledList.any { it.packageName == packageName }
        val otherEnabledCount = enabledList.count { it.packageName != packageName }

        val isActive: Boolean
        val currentLabel: String?
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val currentInfo = imm.currentInputMethodInfo
            isActive = currentInfo?.packageName == packageName
            currentLabel = currentInfo?.loadLabel(packageManager)?.toString()?.takeIf { it.isNotBlank() }
                ?: currentInfo?.packageName
        } else {
            val defaultIme = Settings.Secure.getString(
                contentResolver,
                Settings.Secure.DEFAULT_INPUT_METHOD,
            )
            val defaultComponent = defaultIme?.let(ComponentName::unflattenFromString)
            isActive = defaultComponent?.packageName == packageName
            currentLabel = enabledList
                .firstOrNull { it.packageName == defaultComponent?.packageName }
                ?.loadLabel(packageManager)
                ?.toString()
                ?.takeIf { it.isNotBlank() }
                ?: defaultComponent?.packageName
        }

        val (statusText, colorRes) = when {
            !isEnabled ->
                "McPhee Keyboard is NOT enabled. Tap 'Enable Keyboard', toggle it on, then tap 'Select Keyboard'." to R.color.error
            !isActive ->
                "McPhee Keyboard is enabled, NOT active (current: ${currentLabel ?: "another keyboard"}). Tap 'Select Keyboard' to switch to it." to R.color.error
            otherEnabledCount == 0 ->
                "McPhee Keyboard is active (only enabled keyboard — system switcher hidden)." to R.color.success
            else ->
                "McPhee Keyboard is active ($otherEnabledCount other keyboard(s) enabled — Android shows the bottom-right switcher button)." to R.color.success
        }
        textKeyboardStatus.text = statusText
        textKeyboardStatus.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    private fun setupMcpheeSection() {
        buttonRetryMcphee.setOnClickListener {
            if (McPheeRuntimeHolder.state.value.status == McPheeRuntimeHolder.Status.ERROR) {
                McPheeRuntimeHolder.retry(this, prefsStore.defaultProfile)
            }
            if (SwipeEngineHolder.state.value.status == SwipeEngineHolder.Status.ERROR) {
                SwipeEngineHolder.retry(this)
            }
        }
        findViewById<Button>(R.id.buttonManageDict).setOnClickListener {
            showDictionaryManagerDialog()
        }

        val profileGroup = findViewById<RadioGroup>(R.id.radioGroupDefaultProfile)
        val initialRadioId = when (prefsStore.defaultProfile) {
            PrefsStore.PROFILE_CASUAL -> R.id.radioProfileCasual
            PrefsStore.PROFILE_STRICT -> R.id.radioProfileStrict
            else -> R.id.radioProfileStandard
        }
        profileGroup.check(initialRadioId)
        profileGroup.setOnCheckedChangeListener { _, checkedId ->
            val next = when (checkedId) {
                R.id.radioProfileCasual -> PrefsStore.PROFILE_CASUAL
                R.id.radioProfileStrict -> PrefsStore.PROFILE_STRICT
                else -> PrefsStore.PROFILE_STANDARD
            }
            prefsStore.defaultProfile = next
            schedulePlaygroundSummary(0L)
        }
    }

    private fun setupPreferencesSection() {
        val checkHaptics = findViewById<CheckBox>(R.id.checkHaptics)
        val checkNumberRow = findViewById<CheckBox>(R.id.checkNumberRow)
        val checkAutoCap = findViewById<CheckBox>(R.id.checkAutoCap)
        val checkAutoCorrect = findViewById<CheckBox>(R.id.checkAutoCorrect)
        val checkSlideTyping = findViewById<CheckBox>(R.id.checkSlideTyping)
        val checkTelemetry = findViewById<CheckBox>(R.id.checkTelemetry)
        val heightGroup = findViewById<RadioGroup>(R.id.radioGroupHeight)

        checkHaptics.isChecked = prefsStore.hapticsEnabled
        checkNumberRow.isChecked = prefsStore.numberRowEnabled
        checkAutoCap.isChecked = prefsStore.autoCapEnabled
        checkAutoCorrect.isChecked = prefsStore.autoCorrectEnabled
        checkSlideTyping.isChecked = prefsStore.slideTypingEnabled
        checkTelemetry.isChecked = prefsStore.telemetryEnabled

        checkHaptics.setOnCheckedChangeListener { _, isChecked ->
            prefsStore.hapticsEnabled = isChecked
        }
        checkNumberRow.setOnCheckedChangeListener { _, isChecked ->
            prefsStore.numberRowEnabled = isChecked
        }
        checkAutoCap.setOnCheckedChangeListener { _, isChecked ->
            prefsStore.autoCapEnabled = isChecked
        }
        checkAutoCorrect.setOnCheckedChangeListener { _, isChecked ->
            prefsStore.autoCorrectEnabled = isChecked
        }
        checkSlideTyping.setOnCheckedChangeListener { _, isChecked ->
            prefsStore.slideTypingEnabled = isChecked
        }
        checkTelemetry.setOnCheckedChangeListener { _, isChecked ->
            prefsStore.telemetryEnabled = isChecked
            updateTelemetryStatus()
        }

        val heightId = when (prefsStore.heightPreset) {
            PrefsStore.HeightPreset.COMPACT -> R.id.radioHeightCompact
            PrefsStore.HeightPreset.TALL -> R.id.radioHeightTall
            PrefsStore.HeightPreset.NORMAL -> R.id.radioHeightNormal
        }
        heightGroup.check(heightId)
        heightGroup.setOnCheckedChangeListener { _, checkedId ->
            prefsStore.heightPreset = when (checkedId) {
                R.id.radioHeightCompact -> PrefsStore.HeightPreset.COMPACT
                R.id.radioHeightTall -> PrefsStore.HeightPreset.TALL
                else -> PrefsStore.HeightPreset.NORMAL
            }
        }
    }

    private fun setupPlaygroundSection() {
        findViewById<Button>(R.id.buttonLoadSample).setOnClickListener {
            editPlayground.setText(SAMPLE_TEXT)
            editPlayground.setSelection(SAMPLE_TEXT.length)
            editPlayground.requestFocus()
        }

        editPlayground.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                schedulePlaygroundSummary(220L)
            }
        })
    }

    private fun setupClipboardSection() {
        findViewById<Button>(R.id.buttonViewHistory).setOnClickListener {
            startActivity(Intent(this, ClipboardHistoryActivity::class.java))
        }
    }

    private fun updateTelemetryStatus() {
        if (!prefsStore.telemetryEnabled) {
            textTelemetryStatus.text = "Telemetry: paused"
            return
        }
        lifecycleScope.launch {
            val stats = TelemetryRepository.getInstance(this@SettingsActivity).getStats()
            textTelemetryStatus.text =
                "Telemetry: ${stats.sessionCount} sessions \u00b7 ${stats.keyEventCount} key events \u00b7 ${stats.correctionCount} corrections"
        }
    }

    private fun renderRuntimeStates(
        state: McPheeRuntimeHolder.RuntimeState,
        swipeState: SwipeEngineHolder.RuntimeState,
    ) {
        val swipeLine = formatSwipeStatusLine(swipeState)
        val hasError = state.status == McPheeRuntimeHolder.Status.ERROR ||
            swipeState.status == SwipeEngineHolder.Status.ERROR
        buttonRetryMcphee.visibility = if (hasError) View.VISIBLE else View.GONE

        when (state.status) {
            McPheeRuntimeHolder.Status.IDLE,
            McPheeRuntimeHolder.Status.LOADING -> {
                textMcpheeStatus.text = "Loading canonical McPhee JS engine and Hunspell dictionaries\u2026\n$swipeLine"
            }
            McPheeRuntimeHolder.Status.ERROR -> {
                textMcpheeStatus.text = "McPhee init error [${state.errorCode}]: ${state.errorMessage}\n$swipeLine"
            }
            McPheeRuntimeHolder.Status.READY -> {
                val engine = McPheeRuntimeHolder.engineOrNull()
                lifecycleScope.launch {
                    val summary = runCatching { engine?.dictSummary() }.getOrNull()
                    if (summary != null) {
                        SwipeEngineHolder.updateCustomWords(summary.customWords)
                    }
                    val info = state.info
                    val metrics = engine?.metrics()
                    textMcpheeStatus.text = buildString {
                        append("McPhee ${info?.version ?: "?"} ready (init ${state.initDurationMs} ms")
                        if (metrics != null && metrics.lastAnalyzeDurationMs > 0) {
                            append(", last analyze ${metrics.lastAnalyzeDurationMs} ms")
                        }
                        append(")")
                        if (summary != null) {
                            append("\nCustom dict: ${summary.customWords.size} · Ignored: ${summary.ignoredWords.size} · Not rare: ${summary.notRareWords.size}")
                        }
                        append("\n").append(formatSwipeStatusLine(SwipeEngineHolder.state.value))
                    }
                }
            }
        }
    }

    private fun formatSwipeStatusLine(swipeState: SwipeEngineHolder.RuntimeState): String = when (swipeState.status) {
        SwipeEngineHolder.Status.IDLE,
        SwipeEngineHolder.Status.LOADING -> "Slide lexicon: loading\u2026"
        SwipeEngineHolder.Status.ERROR -> "Slide lexicon error [${swipeState.errorCode}]: ${swipeState.errorMessage}"
        SwipeEngineHolder.Status.READY ->
            "Slide lexicon: %,d words ready (%d ms)".format(swipeState.wordCount, swipeState.initDurationMs)
    }

    private fun schedulePlaygroundSummary(delayMs: Long) {
        playgroundAnalyzeJob?.cancel()
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        playgroundAnalyzeJob = lifecycleScope.launch {
            if (delayMs > 0) delay(delayMs)
            val text = editPlayground.text?.toString().orEmpty()
            if (text.isBlank()) {
                textPlaygroundSummary.text = "Tap 'Load McPhee Sample' or type above with McPhee Keyboard."
                return@launch
            }
            runCatching {
                engine.analyze(text, prefsStore.defaultProfile, caret = null, includeFixes = true)
            }.onSuccess { analysis ->
                val summary = if (analysis.issues.isEmpty()) {
                    "Clean (${engine.lastAnalyzeDurationMs} ms)"
                } else {
                    val items = analysis.issues.joinToString(" · ") { issue ->
                        when {
                            issue.bestFix != null -> "${issue.value}->${issue.bestFix.to}"
                            issue.kind == "echo" || issue.kind == "obscure" -> "${issue.kind}:${issue.value} x${issue.count}"
                            else -> "${issue.classification}:${issue.value}"
                        }
                    }
                    "${analysis.counts.total} issues (${engine.lastAnalyzeDurationMs} ms): $items"
                }
                textPlaygroundSummary.text = summary
            }.onFailure {
                textPlaygroundSummary.text = "Analyze error: ${it.javaClass.simpleName}"
            }
        }
    }

    private fun showDictionaryManagerDialog() {
        val engine = McPheeRuntimeHolder.engineOrNull()
        if (engine == null) {
            Toast.makeText(this, "McPhee is still loading", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val summary = engine.dictSummary()
            val message = buildString {
                append("Personal dictionary (${summary.customWords.size}):\n")
                append(if (summary.customWords.isEmpty()) "(none)" else summary.customWords.joinToString(", "))
                append("\n\nIgnored words (${summary.ignoredWords.size}):\n")
                append(if (summary.ignoredWords.isEmpty()) "(none)" else summary.ignoredWords.joinToString(", "))
                append("\n\nMarked not rare (${summary.notRareWords.size}):\n")
                append(if (summary.notRareWords.isEmpty()) "(none)" else summary.notRareWords.joinToString(", "))
            }
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("McPhee Dictionaries")
                .setMessage(message)
                .setPositiveButton("Close", null)
                .apply {
                    if (summary.ignoredWords.isNotEmpty()) {
                        setNeutralButton("Unignore All") { _, _ ->
                            lifecycleScope.launch {
                                engine.unignoreAll()
                                renderRuntimeStates(McPheeRuntimeHolder.state.value, SwipeEngineHolder.state.value)
                            }
                        }
                    }
                }
                .show()
        }
    }

    companion object {
        private const val SAMPLE_TEXT =
            "teh obstreperous cat went to thequick store in japanese and was obstreperous  today to commence."
    }
}
