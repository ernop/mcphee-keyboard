package com.fuseki.mcpheekeyboard

import android.Manifest
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.view.textservice.TextServicesManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.fuseki.mcpheekeyboard.clipboard.ClipboardHistoryActivity
import com.fuseki.mcpheekeyboard.clipboard.ClipboardStore
import com.fuseki.mcpheekeyboard.image.CardSizePreset
import com.fuseki.mcpheekeyboard.image.HandwritingOutputActivity
import com.fuseki.mcpheekeyboard.image.ImageGenConfig
import com.fuseki.mcpheekeyboard.image.ImagePromptDialogs
import com.fuseki.mcpheekeyboard.image.ImageProvider
import com.fuseki.mcpheekeyboard.image.ImageProviderClient
import com.fuseki.mcpheekeyboard.knowledge.ContactsNameImporter
import com.fuseki.mcpheekeyboard.knowledge.ConsistencyRule
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeStore
import com.fuseki.mcpheekeyboard.knowledge.PersonalShorthandRule
import com.fuseki.mcpheekeyboard.knowledge.PreferredFormRule
import com.fuseki.mcpheekeyboard.llm.LlmAction
import com.fuseki.mcpheekeyboard.llm.LlmClient
import com.fuseki.mcpheekeyboard.llm.LlmConfig
import com.fuseki.mcpheekeyboard.llm.LlmConfigStore
import com.fuseki.mcpheekeyboard.llm.LlmResult
import com.fuseki.mcpheekeyboard.llm.VoiceApiKeySource
import com.fuseki.mcpheekeyboard.llm.VoiceTranscribeConfig
import com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeLogger
import com.fuseki.mcpheekeyboard.mcphee.McPheeRuntimeHolder
import com.fuseki.mcpheekeyboard.swipe.SwipeEngineHolder
import com.fuseki.mcpheekeyboard.telemetry.DamagedDatabaseKeeper
import com.fuseki.mcpheekeyboard.telemetry.LayoutTelemetryStats
import com.fuseki.mcpheekeyboard.telemetry.TelemetryRepository
import com.fuseki.mcpheekeyboard.telemetry.telemetryStatusText
import com.fuseki.mcpheekeyboard.trainer.KeyboardTrainerActivity
import com.fuseki.mcpheekeyboard.ui.KeyboardChangerState
import com.fuseki.mcpheekeyboard.ui.LayoutMiniMapView
import com.fuseki.mcpheekeyboard.voice.GeminiTranscribeEngineFactory
import com.fuseki.mcpheekeyboard.voice.VoiceTestResult
import com.fuseki.mcpheekeyboard.writing.WritingArchiveHelper
import com.fuseki.mcpheekeyboard.writing.WritingArchiveStore
import com.fuseki.mcpheekeyboard.writing.WritingComposerActivity
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import com.fuseki.mcpheekeyboard.ui.framed
import java.text.DateFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Companion launcher & settings UI with IME activation helpers, McPhee runtime diagnostics,
 * dictionary manager, keyboard preferences, clipboard history launcher, and an interactive McPhee playground.
 */
class SettingsActivity : AppCompatActivity() {

    private val logger = AndroidMcPheeLogger()
    private val scope = storingScope()
    private lateinit var prefsStore: PrefsStore
    private lateinit var llmConfigStore: LlmConfigStore
    private var currentLlmConfig: LlmConfig = LlmConfig()
    private var apiKeyBoundOrigin: String? = null
    private var isUpdatingAiFields: Boolean = false
    private var isSyncingPrefViews: Boolean = false

    private lateinit var checkHaptics: CheckBox
    private lateinit var checkNumberRow: CheckBox
    private lateinit var checkShowToolRow: CheckBox
    private lateinit var checkShowSuggestionRow: CheckBox
    private lateinit var checkAlphabeticalWithinKey: CheckBox
    private lateinit var checkSpreadKeyLetters: CheckBox
    private lateinit var checkVowelAccent: CheckBox
    private lateinit var checkMuteRareLetters: CheckBox
    private lateinit var checkAlwaysUppercaseKeys: CheckBox
    private lateinit var checkCenterDot: CheckBox
    private lateinit var checkShiftUpLevelsArrows: CheckBox
    private lateinit var checkShiftUpLevelsDelete: CheckBox
    private lateinit var checkAutoCap: CheckBox
    private lateinit var checkAutoCorrect: CheckBox
    private lateinit var lettersMergedKeysGroup: RadioGroup
    private lateinit var lettersSingleKeysGroup: RadioGroup
    private lateinit var checkHonorAppNoSuggestions: CheckBox
    private lateinit var checkSlideTyping: CheckBox
    private lateinit var checkTelemetry: CheckBox
    private lateinit var checkWritingArchive: CheckBox
    private lateinit var textWritingArchiveStatus: TextView
    private lateinit var layoutCatalogContainer: LinearLayout
    private lateinit var heightGroup: RadioGroup
    private lateinit var touchAdaptGroup: RadioGroup
    private var labCatalogExpanded: Boolean = false
    private var cachedLayoutStats: Map<String, LayoutTelemetryStats> = emptyMap()

    private lateinit var scrollSettings: ScrollView
    private lateinit var textBuildInfo: TextView
    private lateinit var textKeyboardStatus: TextView
    private lateinit var textSpellCheckerStatus: TextView
    private lateinit var textMcpheeStatus: TextView
    private lateinit var textTelemetryStatus: TextView
    private lateinit var textTouchAdaptStatus: TextView
    private lateinit var textVoiceStatus: TextView
    private lateinit var editVoiceModel: EditText
    private lateinit var editVoiceApiKey: EditText
    private lateinit var buttonTestVoice: Button
    private var voiceTestJob: Job? = null
    private lateinit var textAiStatus: TextView
    private lateinit var editAiEndpoint: EditText
    private lateinit var editAiModel: EditText
    private lateinit var editAiApiKey: EditText
    private lateinit var buttonTestAi: Button
    private var aiTestJob: Job? = null
    private lateinit var textImageGenStatus: TextView
    private lateinit var editImgModel: EditText
    private lateinit var editImgEndpoint: EditText
    private lateinit var editImgApiKey: EditText
    private lateinit var buttonDefaultCardSize: Button
    private var selectedImgProvider: ImageProvider = ImageProvider.GOOGLE_GEMINI
    private val imgProviderButtons = LinkedHashMap<ImageProvider, Button>()
    private var unsavedImg = UnsavedProviderEntries()

    /** What this screen itself last put into the text AI fields. Anything else in them was typed. */
    private var filledAi = ProviderEntries()

    /** What this screen itself last put into the voice dictation fields. Anything else in them was typed. */
    private var filledVoice = ProviderEntries()

    private var keyboardShown = false

    /** Takes Back only while typed provider entries would be lost, and after Back has closed the keyboard. */
    private val unsavedGuard = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = askAboutUnsaved(unsavedEntries().joinToString("\n"), "Discard") { finish() }
    }

    private lateinit var buttonRetryMcphee: Button
    private lateinit var editPlayground: EditText
    private lateinit var textPlaygroundSummary: TextView

    private var playgroundAnalyzeJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }
        val page = framed(layoutInflater.inflate(R.layout.activity_settings, null) as ScrollView)
        ViewCompat.setOnApplyWindowInsetsListener(page) { v, insets ->
            keyboardShown = insets.isVisible(WindowInsetsCompat.Type.ime())
            updateUnsavedGuard()
            ViewCompat.onApplyWindowInsets(v, insets)
        }
        setContentView(page)
        prefsStore = PrefsStore(this)
        llmConfigStore = LlmConfigStore(this)
        McPheeRuntimeHolder.ensureStarted(this, prefsStore.defaultProfile)
        SwipeEngineHolder.ensureStarted(this)

        scrollSettings = findViewById(R.id.scrollSettings)
        textBuildInfo = findViewById(R.id.textBuildInfo)
        textBuildInfo.setOnClickListener { updateBuildInfo() }
        textKeyboardStatus = findViewById(R.id.textKeyboardStatus)
        textSpellCheckerStatus = findViewById(R.id.textSpellCheckerStatus)
        textMcpheeStatus = findViewById(R.id.textMcpheeStatus)
        textTelemetryStatus = findViewById(R.id.textTelemetryStatus)
        textTouchAdaptStatus = findViewById(R.id.textTouchAdaptStatus)
        textVoiceStatus = findViewById(R.id.textVoiceStatus)
        editVoiceModel = findViewById(R.id.editVoiceModel)
        editVoiceApiKey = findViewById(R.id.editVoiceApiKey)
        buttonTestVoice = findViewById(R.id.buttonTestVoice)
        textAiStatus = findViewById(R.id.textAiStatus)
        editAiEndpoint = findViewById(R.id.editAiEndpoint)
        editAiModel = findViewById(R.id.editAiModel)
        editAiApiKey = findViewById(R.id.editAiApiKey)
        buttonTestAi = findViewById(R.id.buttonTestAi)
        textImageGenStatus = findViewById(R.id.textImageGenStatus)
        editImgModel = findViewById(R.id.editImgModel)
        editImgEndpoint = findViewById(R.id.editImgEndpoint)
        editImgApiKey = findViewById(R.id.editImgApiKey)
        buttonDefaultCardSize = findViewById(R.id.buttonDefaultCardSize)
        buttonRetryMcphee = findViewById(R.id.buttonRetryMcphee)
        editPlayground = findViewById(R.id.editPlayground)
        textPlaygroundSummary = findViewById(R.id.textPlaygroundSummary)

        updateBuildInfo()
        setupEnableButtons()
        setupWriterArchiveSection()
        setupMcpheeSection()
        setupPreferencesSection()
        setupAiSection()
        setupVoiceSection()
        setupImageGenSection()
        onBackPressedDispatcher.addCallback(this, unsavedGuard)
        setupPlaygroundSection()
        setupClipboardSection()
        updateTelemetryStatus()
        updateWritingArchiveStatus()

        showRequestedSection()
        maybeRequestMicPermissionFromIntent(intent)

        scope.launch {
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

    override fun onStop() {
        if (voiceTestJob?.isActive == true) renderVoiceStatus(currentLlmConfig)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        val before = currentLlmConfig
        currentLlmConfig = llmConfigStore.load()
        if (currentLlmConfig.copy(imageGen = null, voiceTranscribe = null) != before.copy(imageGen = null, voiceTranscribe = null)) {
            // Repaired or pushed from the computer meanwhile: saving the old fields would undo that.
            if (aiFieldEntries() == filledAi) populateAiFields(currentLlmConfig) else renderAiStatus(currentLlmConfig)
        }
        if (currentLlmConfig.voiceTranscribe != before.voiceTranscribe ||
            currentLlmConfig.effectiveVoiceApiKeyWithSource() != before.effectiveVoiceApiKeyWithSource() ||
            currentLlmConfig.unreadable != before.unreadable
        ) {
            if (voiceFieldEntries() == filledVoice) populateVoiceFields(currentLlmConfig) else renderVoiceStatus(currentLlmConfig)
        }
        populateImageGenFields(currentLlmConfig.effectiveImageGen(), selectedImgProvider)
        updateBuildInfo()
        updateKeyboardStatus()
        updateSpellCheckerStatus()
        com.fuseki.mcpheekeyboard.board.BoardFiles.reload()
        syncPreferencesFromStore()
        updateTelemetryStatus()
        updateWritingArchiveStatus()
        renderRuntimeStates(McPheeRuntimeHolder.state.value, SwipeEngineHolder.state.value)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SELECTED_IMG_PROVIDER, selectedImgProvider.name)
        outState.putString(STATE_UNSAVED_IMG, Json.encodeToString(unsavedImg))
        outState.putString(STATE_FILLED_AI, Json.encodeToString(filledAi))
        outState.putString(STATE_FILLED_VOICE, Json.encodeToString(filledVoice))
        outState.putString(STATE_AI_KEY_ORIGIN, apiKeyBoundOrigin)
    }

    override fun onRestoreInstanceState(state: Bundle) {
        state.getString(STATE_SELECTED_IMG_PROVIDER)?.let { selectedImgProvider = ImageProvider.valueOf(it) }
        state.getString(STATE_UNSAVED_IMG)?.let { unsavedImg = Json.decodeFromString(it) }
        state.getString(STATE_FILLED_AI)?.let { filledAi = Json.decodeFromString(it) }
        state.getString(STATE_FILLED_VOICE)?.let { filledVoice = Json.decodeFromString(it) }
        // The fields get their texts back here. Taken for typing, that would bind an old key to a new server.
        isUpdatingAiFields = true
        super.onRestoreInstanceState(state)
        isUpdatingAiFields = false
        if (state.containsKey(STATE_AI_KEY_ORIGIN)) apiKeyBoundOrigin = state.getString(STATE_AI_KEY_ORIGIN)
        updateUnsavedGuard()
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
        findViewById<Button>(R.id.buttonOpenTrainer).setOnClickListener {
            openTrainerFor(prefsStore.qwertyDesign)
        }
        updateKeyboardStatus()
        updateSpellCheckerStatus()
    }

    private fun openTrainerFor(design: PrefsStore.QwertyDesign) {
        val intent = Intent(this, KeyboardTrainerActivity::class.java).apply {
            putExtra(KeyboardTrainerActivity.EXTRA_LAYOUT_A, design.id)
        }
        startActivity(intent)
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
                "Open System -> Keyboard -> Spell checker and turn it OFF to stop Android dictionary popups.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun updateSpellCheckerStatus() {
        val (statusText, colorRes) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val tsm = getSystemService(TextServicesManager::class.java)
            if (tsm == null) {
                "Android Spell Checker service is unavailable on this device." to R.color.text_secondary
            } else if (!tsm.isSpellCheckerEnabled) {
                "System Spell Checker is OFF (recommended — stops Android 'Add to dictionary' popups and Gboard interference)." to R.color.success
            } else {
                val current = tsm.currentSpellCheckerInfo
                val label = current?.loadLabel(packageManager)?.toString()?.takeIf { it.isNotBlank() }
                    ?: current?.packageName
                if (current?.packageName == packageName) {
                    "System Spell Checker is ON (McPhee). Android still shows system 'Add to dictionary' popups on underlined words — tap 'Spell Checker Settings' to turn it OFF." to R.color.text_secondary
                } else {
                    "System Spell Checker is ON (${label ?: "another service"}) — interfering with McPhee! Tap 'Spell Checker Settings' to turn it OFF." to R.color.error
                }
            }
        } else {
            val enabled = Settings.Secure.getInt(contentResolver, "spell_checker_enabled", 1) != 0
            val selected = Settings.Secure.getString(contentResolver, "selected_spell_checker")
            val selectedPkg = selected?.let(ComponentName::unflattenFromString)?.packageName
            when {
                !enabled ->
                    "System Spell Checker is OFF (recommended — stops Android 'Add to dictionary' popups and Gboard interference)." to R.color.success
                selectedPkg == packageName ->
                    "System Spell Checker is ON (McPhee). Android still shows system 'Add to dictionary' popups on underlined words — tap 'Spell Checker Settings' to turn it OFF." to R.color.text_secondary
                else ->
                    "System Spell Checker is ON (${selectedPkg ?: "another service"}) — interfering with McPhee! Tap 'Spell Checker Settings' to turn it OFF." to R.color.error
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

    private fun setupWriterArchiveSection() {
        textWritingArchiveStatus = findViewById(R.id.textWritingArchiveStatus)
        checkWritingArchive = findViewById(R.id.checkWritingArchive)
        checkWritingArchive.isChecked = prefsStore.writingArchiveEnabled
        checkWritingArchive.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.writingArchiveEnabled = isChecked
            updateWritingArchiveStatus()
        }
        findViewById<Button>(R.id.buttonOpenWriter).setOnClickListener {
            startActivity(Intent(this, WritingComposerActivity::class.java))
        }
    }

    private fun updateWritingArchiveStatus() {
        if (!::textWritingArchiveStatus.isInitialized) return
        val enabled = prefsStore.writingArchiveEnabled
        scope.launch {
            val entries = withContext(Dispatchers.IO) {
                runCatching { WritingArchiveStore.getInstance(this@SettingsActivity).countEntries() }.getOrNull()
            }
            val lines = listOf(WritingArchiveHelper.statusText(enabled, entries)) +
                damagedFileLines(WritingArchiveStore.DB_NAME, "archive")
            textWritingArchiveStatus.text = lines.joinToString("\n")
        }
    }

    private fun damagedFileLines(databaseName: String, what: String): List<String> =
        DamagedDatabaseKeeper.lines(DamagedDatabaseKeeper.kept(getDatabasePath(databaseName)), what)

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
        findViewById<Button>(R.id.buttonPersonalStyleGuide).setOnClickListener {
            showPersonalStyleGuideDialog()
        }
        findViewById<Button>(R.id.buttonSyncContacts).setOnClickListener {
            syncContactsNamesWithPermission()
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
        checkHaptics = findViewById(R.id.checkHaptics)
        checkNumberRow = findViewById(R.id.checkNumberRow)
        checkShowToolRow = findViewById(R.id.checkShowToolRow)
        checkShowSuggestionRow = findViewById(R.id.checkShowSuggestionRow)
        checkAlphabeticalWithinKey = findViewById(R.id.checkAlphabeticalWithinKey)
        checkSpreadKeyLetters = findViewById(R.id.checkSpreadKeyLetters)
        checkVowelAccent = findViewById(R.id.checkVowelAccent)
        checkMuteRareLetters = findViewById(R.id.checkMuteRareLetters)
        checkAlwaysUppercaseKeys = findViewById(R.id.checkAlwaysUppercaseKeys)
        checkCenterDot = findViewById(R.id.checkCenterDot)
        checkShiftUpLevelsArrows = findViewById(R.id.checkShiftUpLevelsArrows)
        checkShiftUpLevelsDelete = findViewById(R.id.checkShiftUpLevelsDelete)
        checkAutoCap = findViewById(R.id.checkAutoCap)
        checkAutoCorrect = findViewById(R.id.checkAutoCorrect)
        lettersMergedKeysGroup = findViewById(R.id.radioGroupLettersMergedKeys)
        lettersSingleKeysGroup = findViewById(R.id.radioGroupLettersSingleKeys)
        checkHonorAppNoSuggestions = findViewById(R.id.checkHonorAppNoSuggestions)
        checkSlideTyping = findViewById(R.id.checkSlideTyping)
        checkTelemetry = findViewById(R.id.checkTelemetry)
        layoutCatalogContainer = findViewById(R.id.layoutCatalogContainer)
        heightGroup = findViewById(R.id.radioGroupHeight)
        touchAdaptGroup = findViewById(R.id.radioGroupTouchAdapt)
        labCatalogExpanded = prefsStore.qwertyDesign.tier == PrefsStore.LayoutTier.LAB

        syncPreferencesFromStore()
        renderLayoutCatalog()
        scope.launch {
            runCatching { TelemetryRepository.getInstance(this@SettingsActivity).loadLayoutTelemetryStats() }
                .onSuccess { stats ->
                    cachedLayoutStats = stats
                    renderLayoutCatalog()
                }
        }

        checkHaptics.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.hapticsEnabled = isChecked
        }
        checkNumberRow.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.numberRowEnabled = isChecked
        }
        checkShowToolRow.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.showToolRow = isChecked
        }
        checkShowSuggestionRow.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.showSuggestionRow = isChecked
        }
        checkAlphabeticalWithinKey.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.alphabeticalWithinKey = isChecked
        }
        checkSpreadKeyLetters.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.spreadKeyLetters = isChecked
        }
        checkVowelAccent.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.vowelAccentEnabled = isChecked
        }
        checkMuteRareLetters.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.muteRareLetters = isChecked
        }
        checkAlwaysUppercaseKeys.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.alwaysUppercaseKeys = isChecked
        }
        checkCenterDot.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.centerDotEnabled = isChecked
        }
        checkShiftUpLevelsArrows.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.shiftUpLevelsArrows = isChecked
        }
        checkShiftUpLevelsDelete.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.shiftUpLevelsDelete = isChecked
        }
        checkAutoCap.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.autoCapEnabled = isChecked
        }
        checkAutoCorrect.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.autoCorrectEnabled = isChecked
        }
        lettersMergedKeysGroup.setOnCheckedChangeListener { _, checkedId ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.setLettersFollow(withMergedKeys = true, follow = checkedId == R.id.radioLettersMergedKeysFollow)
        }
        lettersSingleKeysGroup.setOnCheckedChangeListener { _, checkedId ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.setLettersFollow(withMergedKeys = false, follow = checkedId == R.id.radioLettersSingleKeysFollow)
        }
        checkHonorAppNoSuggestions.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.honorAppNoSuggestions = isChecked
        }
        checkSlideTyping.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.slideTypingEnabled = isChecked
        }
        checkTelemetry.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.telemetryEnabled = isChecked
            updateTelemetryStatus()
        }

        heightGroup.setOnCheckedChangeListener { _, checkedId ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.heightPreset = when (checkedId) {
                R.id.radioHeightCompact -> PrefsStore.HeightPreset.COMPACT
                R.id.radioHeightTall -> PrefsStore.HeightPreset.TALL
                else -> PrefsStore.HeightPreset.NORMAL
            }
        }

        touchAdaptGroup.setOnCheckedChangeListener { _, checkedId ->
            if (isSyncingPrefViews) return@setOnCheckedChangeListener
            prefsStore.touchAdaptMode = when (checkedId) {
                R.id.radioTouchAdaptInvisible -> PrefsStore.TouchAdaptMode.INVISIBLE
                R.id.radioTouchAdaptVisible -> PrefsStore.TouchAdaptMode.VISIBLE
                R.id.radioTouchAdaptDiagnostic -> PrefsStore.TouchAdaptMode.DIAGNOSTIC
                else -> PrefsStore.TouchAdaptMode.OFF
            }
            updateTelemetryStatus()
        }
    }

    private fun renderLayoutCatalog() {
        if (!::layoutCatalogContainer.isInitialized) return
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        val selectedDesign = prefsStore.qwertyDesign
        val pinnedSet = prefsStore.pinnedLayoutIds.toSet()
        val accent = ContextCompat.getColor(this, R.color.secondary)
        val border = ContextCompat.getColor(this, R.color.key_border)
        val cardBgColor = ContextCompat.getColor(this, R.color.key_background)
        val specialBg = ContextCompat.getColor(this, R.color.key_special_background)
        val primaryText = ContextCompat.getColor(this, R.color.text_primary)
        val secondaryText = ContextCompat.getColor(this, R.color.text_secondary)

        layoutCatalogContainer.removeAllViews()

        fun addSectionHeader(title: String) {
            val tv = TextView(this).apply {
                text = title
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(secondaryText)
                setPadding(0, dp(6), 0, dp(4))
            }
            layoutCatalogContainer.addView(tv)
        }

        fun addLayoutCard(design: PrefsStore.QwertyDesign) {
            val isSelected = design == selectedDesign
            val isPinned = design.id in pinnedSet
            val bg = GradientDrawable().apply {
                setColor(if (isSelected) 0xFFEAF3FD.toInt() else cardBgColor)
                setStroke(if (isSelected) dp(2).coerceAtLeast(2) else dp(1).coerceAtLeast(1), if (isSelected) accent else border)
                cornerRadius = dp(8).toFloat()
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = bg
                setPadding(dp(8), dp(7), dp(8), dp(7))
                setOnClickListener {
                    prefsStore.qwertyDesign = design
                    renderLayoutCatalog()
                    updateTelemetryStatus()
                }
            }

            val mini = LayoutMiniMapView(this).apply {
                this.design = design
            }
            row.addView(mini, LinearLayout.LayoutParams(dp(64), dp(36)).apply { marginEnd = dp(10) })

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            val title = TextView(this).apply {
                text = if (isSelected) "\u2713 ${design.label}" else design.label
                textSize = 13f
                setTextColor(primaryText)
                setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            val stats = cachedLayoutStats[design.id]
            val statsLine = if (stats != null && stats.taps > 0) {
                KeyboardChangerState.statsLine(stats)
            } else {
                design.summary
            }
            val sub = TextView(this).apply {
                text = statsLine
                textSize = 11.5f
                setTextColor(secondaryText)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            textCol.addView(title)
            textCol.addView(sub)
            row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })

            val pinBg = GradientDrawable().apply {
                setColor(if (isPinned) specialBg else cardBgColor)
                setStroke(dp(1).coerceAtLeast(1), border)
                cornerRadius = dp(6).toFloat()
            }
            val pinBtn = TextView(this).apply {
                text = if (isPinned) "\u2605" else "\u2606"
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(if (isPinned) accent else secondaryText)
                background = pinBg
                minWidth = dp(34)
                minHeight = dp(32)
                contentDescription = if (isPinned) "Unpin ${design.shortLabel}" else "Pin ${design.shortLabel}"
                setOnClickListener {
                    prefsStore.togglePinned(design)
                    renderLayoutCatalog()
                }
            }
            row.addView(pinBtn, LinearLayout.LayoutParams(dp(34), dp(32)).apply { marginEnd = dp(4) })

            val trainBg = GradientDrawable().apply {
                setColor(cardBgColor)
                setStroke(dp(1).coerceAtLeast(1), border)
                cornerRadius = dp(6).toFloat()
            }
            val trainBtn = TextView(this).apply {
                text = "Train"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(accent)
                background = trainBg
                setPadding(dp(8), 0, dp(8), 0)
                minHeight = dp(32)
                contentDescription = "Train on ${design.shortLabel}"
                setOnClickListener { openTrainerFor(design) }
            }
            row.addView(trainBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)))

            layoutCatalogContainer.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6)
                },
            )
        }

        val customDesigns = KeyboardChangerState.customDesigns()
        if (customDesigns.isNotEmpty()) {
            addSectionHeader("Custom Boards (${customDesigns.size})")
            for (design in customDesigns) {
                addLayoutCard(design)
            }
        }

        val activeDesigns = KeyboardChangerState.activeDesigns()
        addSectionHeader("Active Layouts (${activeDesigns.size})")
        for (design in activeDesigns) {
            addLayoutCard(design)
        }

        val labSections = KeyboardChangerState.labSectionsByFamily().filterNot { it.first == PrefsStore.LayoutFamily.FREE }
        val labCount = labSections.sumOf { it.second.size }
        val labToggle = Button(this).apply {
            text = if (labCatalogExpanded) "Hide Lab Layouts ($labCount) \u25b4" else "Show Lab Layouts ($labCount) \u25be"
            setTextColor(primaryText)
            backgroundTintList = ContextCompat.getColorStateList(this@SettingsActivity, R.color.key_special_background)
            setOnClickListener {
                labCatalogExpanded = !labCatalogExpanded
                renderLayoutCatalog()
            }
        }
        layoutCatalogContainer.addView(
            labToggle,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            },
        )

        if (labCatalogExpanded) {
            for ((family, items) in labSections) {
                addSectionHeader("Lab \u00b7 ${family.label} (${items.size})")
                for (design in items) {
                    addLayoutCard(design)
                }
            }
        }
    }

    private fun syncPreferencesFromStore() {
        if (!::layoutCatalogContainer.isInitialized) return
        isSyncingPrefViews = true
        try {
            checkHaptics.isChecked = prefsStore.hapticsEnabled
            checkNumberRow.isChecked = prefsStore.numberRowEnabled
            checkShowToolRow.isChecked = prefsStore.showToolRow
            checkShowSuggestionRow.isChecked = prefsStore.showSuggestionRow
            checkAlphabeticalWithinKey.isChecked = prefsStore.alphabeticalWithinKey
            checkSpreadKeyLetters.isChecked = prefsStore.spreadKeyLetters
            checkVowelAccent.isChecked = prefsStore.vowelAccentEnabled
            checkMuteRareLetters.isChecked = prefsStore.muteRareLetters
            checkAlwaysUppercaseKeys.isChecked = prefsStore.alwaysUppercaseKeys
            checkCenterDot.isChecked = prefsStore.centerDotEnabled
            checkShiftUpLevelsArrows.isChecked = prefsStore.shiftUpLevelsArrows
            checkShiftUpLevelsDelete.isChecked = prefsStore.shiftUpLevelsDelete
            checkAutoCap.isChecked = prefsStore.autoCapEnabled
            checkAutoCorrect.isChecked = prefsStore.autoCorrectEnabled
            lettersMergedKeysGroup.check(
                if (prefsStore.lettersFollow(withMergedKeys = true)) R.id.radioLettersMergedKeysFollow else R.id.radioLettersMergedKeysTouched,
            )
            lettersSingleKeysGroup.check(
                if (prefsStore.lettersFollow(withMergedKeys = false)) R.id.radioLettersSingleKeysFollow else R.id.radioLettersSingleKeysTouched,
            )
            checkHonorAppNoSuggestions.isChecked = prefsStore.honorAppNoSuggestions
            checkSlideTyping.isChecked = prefsStore.slideTypingEnabled
            checkTelemetry.isChecked = prefsStore.telemetryEnabled
            if (::checkWritingArchive.isInitialized) {
                checkWritingArchive.isChecked = prefsStore.writingArchiveEnabled
            }
            renderLayoutCatalog()

            val heightId = when (prefsStore.heightPreset) {
                PrefsStore.HeightPreset.COMPACT -> R.id.radioHeightCompact
                PrefsStore.HeightPreset.TALL -> R.id.radioHeightTall
                PrefsStore.HeightPreset.NORMAL -> R.id.radioHeightNormal
            }
            if (heightGroup.checkedRadioButtonId != heightId) {
                heightGroup.check(heightId)
            }

            val adaptId = when (prefsStore.touchAdaptMode) {
                PrefsStore.TouchAdaptMode.OFF -> R.id.radioTouchAdaptOff
                PrefsStore.TouchAdaptMode.INVISIBLE -> R.id.radioTouchAdaptInvisible
                PrefsStore.TouchAdaptMode.VISIBLE -> R.id.radioTouchAdaptVisible
                PrefsStore.TouchAdaptMode.DIAGNOSTIC -> R.id.radioTouchAdaptDiagnostic
            }
            if (touchAdaptGroup.checkedRadioButtonId != adaptId) {
                touchAdaptGroup.check(adaptId)
            }
        } finally {
            isSyncingPrefViews = false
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
        val damaged = damagedFileLines(ClipboardStore.DB_NAME, "clip database")
        findViewById<TextView>(R.id.textClipStatus).run {
            text = damaged.joinToString("\n")
            visibility = if (damaged.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun setupAiSection() {
        currentLlmConfig = llmConfigStore.load()
        populateAiFields(currentLlmConfig)

        editAiApiKey.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingAiFields) return
                val key = s?.toString()?.trim().orEmpty()
                apiKeyBoundOrigin = if (key.isEmpty()) {
                    null
                } else {
                    LlmConfig.originOf(editAiEndpoint.text?.toString().orEmpty())
                }
            }
        })

        for (field in listOf(editAiEndpoint, editAiModel, editAiApiKey)) {
            field.doAfterTextChanged { if (!isUpdatingAiFields) updateUnsavedGuard() }
        }

        findViewById<Button>(R.id.buttonPresetOllama).setOnClickListener {
            applyAiPreset("Ollama LAN", LlmConfig.PRESET_OLLAMA_URL, LlmConfig.PRESET_OLLAMA_MODEL)
        }
        findViewById<Button>(R.id.buttonPresetGemini).setOnClickListener {
            applyAiPreset("Gemini", LlmConfig.PRESET_GEMINI_URL, LlmConfig.PRESET_GEMINI_MODEL)
        }
        findViewById<Button>(R.id.buttonPresetOpenAi).setOnClickListener {
            applyAiPreset("OpenAI", LlmConfig.PRESET_OPENAI_URL, LlmConfig.PRESET_OPENAI_MODEL)
        }

        findViewById<Button>(R.id.buttonSaveAi).setOnClickListener {
            val rawUrl = editAiEndpoint.text?.toString()?.trim().orEmpty()
            val err = if (rawUrl.isNotEmpty()) LlmClient.validateEndpointUrl(rawUrl) else null
            if (err != null) {
                textAiStatus.text = "${err.code}: ${err.userMessage}"
                textAiStatus.setTextColor(ContextCompat.getColor(this, R.color.error))
                return@setOnClickListener
            }
            if (clearMismatchedApiKeyIfNeeded(rawUrl, "Save AI")) {
                return@setOnClickListener
            }
            storeLlmConfig({ stored -> buildConfigFromUi(stored) }) {
                apiKeyBoundOrigin = currentLlmConfig.effectiveApiKeyOrigin()
                filledAi = aiFieldEntries()
                updateUnsavedGuard()
                renderAiStatus(currentLlmConfig)
                renderVoiceStatus(currentLlmConfig)
                Toast.makeText(this, "Saved AI settings", Toast.LENGTH_SHORT).show()
            }
        }

        buttonTestAi.setOnClickListener {
            if (aiTestJob?.isActive == true) {
                aiTestJob?.cancel()
                buttonTestAi.text = "Test"
                textAiStatus.text = "Connection test cancelled."
                textAiStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                return@setOnClickListener
            }
            val rawUrl = editAiEndpoint.text?.toString()?.trim().orEmpty()
            val err = LlmClient.validateEndpointUrl(rawUrl)
            if (err != null) {
                textAiStatus.text = "${err.code}: ${err.userMessage}"
                textAiStatus.setTextColor(ContextCompat.getColor(this, R.color.error))
                return@setOnClickListener
            }
            if (clearMismatchedApiKeyIfNeeded(rawUrl, "Test")) {
                return@setOnClickListener
            }
            val candidate = buildConfigFromUi(currentLlmConfig)
            textAiStatus.text = "Testing connection to ${candidate.model.ifBlank { "(no model)" }}\u2026"
            textAiStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            buttonTestAi.text = "Cancel"
            aiTestJob = scope.launch {
                val res = LlmClient.testConnection(candidate)
                buttonTestAi.text = "Test"
                when (res) {
                    is LlmResult.Success -> {
                        textAiStatus.text = "Connected (${res.latencyMs} ms · ${res.model}): ${res.outputText.take(40)}"
                        textAiStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.success))
                    }
                    is LlmResult.Error -> {
                        textAiStatus.text = "${res.code}: ${res.userMessage}"
                        textAiStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.error))
                    }
                }
            }
        }

        findViewById<Button>(R.id.buttonEditAiActions).setOnClickListener {
            showAiActionsDialog()
        }
    }

    private fun setupVoiceSection() {
        populateVoiceFields(currentLlmConfig)

        for (field in listOf(editVoiceModel, editVoiceApiKey)) {
            field.doAfterTextChanged {
                if (!isUpdatingAiFields) {
                    renderVoiceStatus(currentLlmConfig)
                    updateUnsavedGuard()
                }
            }
        }

        findViewById<Button>(R.id.buttonSaveVoice).setOnClickListener {
            storeLlmConfig(::voiceCandidate) {
                populateVoiceFields(currentLlmConfig)
                updateUnsavedGuard()
                Toast.makeText(this, "Saved voice settings", Toast.LENGTH_SHORT).show()
            }
        }

        buttonTestVoice.setOnClickListener {
            if (voiceTestJob?.isActive == true) {
                voiceTestJob?.cancel()
                buttonTestVoice.text = "Test"
                textVoiceStatus.text = "Voice connection test cancelled."
                textVoiceStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                return@setOnClickListener
            }
            val candidateConfig = voiceCandidate(currentLlmConfig)
            val model = candidateConfig.effectiveVoiceTranscribe().effectiveModel()
            val effectiveKey = candidateConfig.effectiveVoiceApiKey()
            if (effectiveKey.isEmpty()) {
                textVoiceStatus.text = "VOICE_API_KEY_MISSING: Gemini API key needed for voice dictation"
                textVoiceStatus.setTextColor(ContextCompat.getColor(this, R.color.error))
                return@setOnClickListener
            }
            textVoiceStatus.text = "Testing live WebSocket handshake to $model\u2026"
            textVoiceStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            buttonTestVoice.text = "Cancel"
            voiceTestJob = scope.launch {
                val res = GeminiTranscribeEngineFactory.testConnection(
                    effectiveKey, model, candidateConfig.effectiveVoiceTranscribe().effectiveLanguageCodes(),
                )
                buttonTestVoice.text = "Test"
                when (res) {
                    is VoiceTestResult.Success -> {
                        textVoiceStatus.text = "Connected (${res.latencyMs} ms · ${res.model})"
                        textVoiceStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.success))
                    }
                    is VoiceTestResult.Error -> {
                        textVoiceStatus.text = "${res.code}: ${res.userMessage}"
                        textVoiceStatus.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.error))
                    }
                }
            }
        }
    }

    private fun voiceCandidate(cfg: LlmConfig): LlmConfig = cfg.copy(
        voiceTranscribe = cfg.effectiveVoiceTranscribe().copy(
            apiKey = editVoiceApiKey.text.toString().trim(),
            model = editVoiceModel.text.toString().trim().ifEmpty { VoiceTranscribeConfig.DEFAULT_MODEL },
        ),
    )

    private fun populateVoiceFields(cfg: LlmConfig) {
        val voice = cfg.effectiveVoiceTranscribe()
        isUpdatingAiFields = true
        try {
            editVoiceModel.setText(voice.effectiveModel())
            editVoiceApiKey.setText(voice.apiKey)
        } finally {
            isUpdatingAiFields = false
        }
        filledVoice = voiceFieldEntries()
        renderVoiceStatus(cfg)
    }

    private fun renderVoiceStatus(cfg: LlmConfig) {
        voiceTestJob?.cancel()
        voiceTestJob = null
        buttonTestVoice.text = "Test"
        val unsaved = voiceFieldEntries().changedFrom(filledVoice)
        val notSaved = if (unsaved.isEmpty()) "" else "\nNot saved: ${unsaved.joinToString()}"
        cfg.unreadable?.let {
            textVoiceStatus.text = it + notSaved
            textVoiceStatus.setTextColor(ContextCompat.getColor(this, R.color.error))
            return
        }
        val candidate = voiceCandidate(cfg)
        val model = candidate.effectiveVoiceTranscribe().effectiveModel()
        val (_, source) = candidate.effectiveVoiceApiKeyWithSource()
        when (source) {
            VoiceApiKeySource.VOICE -> {
                textVoiceStatus.text = "Configured \u00b7 $model (dedicated Gemini key set \u00b7 personal dictionary & field context active, contacts excluded).$notSaved"
                textVoiceStatus.setTextColor(ContextCompat.getColor(this, R.color.success))
            }
            VoiceApiKeySource.AI_GEMINI -> {
                textVoiceStatus.text = "Configured \u00b7 $model (using Gemini AI API key \u00b7 personal dictionary & field context active, contacts excluded).$notSaved"
                textVoiceStatus.setTextColor(ContextCompat.getColor(this, R.color.success))
            }
            VoiceApiKeySource.IMAGE_GEMINI -> {
                textVoiceStatus.text = "Configured \u00b7 $model (using Gemini Image API key \u00b7 personal dictionary & field context active, contacts excluded).$notSaved"
                textVoiceStatus.setTextColor(ContextCompat.getColor(this, R.color.success))
            }
            VoiceApiKeySource.NONE -> {
                textVoiceStatus.text = "Not configured. Voice dictation requires a Gemini API key (dedicated here or saved for Gemini AI / Image Output).$notSaved"
                textVoiceStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }
        }
    }

    private fun voiceFieldEntries() =
        ProviderEntries(model = editVoiceModel.text.toString(), apiKey = editVoiceApiKey.text.toString())

    private fun setupImageGenSection() {
        imgProviderButtons.clear()
        imgProviderButtons[ImageProvider.GOOGLE_GEMINI] = findViewById(R.id.buttonImgProvGoogle)
        imgProviderButtons[ImageProvider.OPENAI_GPT_IMAGE] = findViewById(R.id.buttonImgProvOpenAi)
        imgProviderButtons[ImageProvider.XAI_GROK] = findViewById(R.id.buttonImgProvXai)
        imgProviderButtons[ImageProvider.IDEOGRAM] = findViewById(R.id.buttonImgProvIdeogram)
        imgProviderButtons[ImageProvider.RECRAFT] = findViewById(R.id.buttonImgProvRecraft)
        imgProviderButtons[ImageProvider.BFL_FLUX] = findViewById(R.id.buttonImgProvBfl)

        val imgCfg = currentLlmConfig.effectiveImageGen()
        selectedImgProvider = imgCfg.activeProvider
        populateImageGenFields(imgCfg, selectedImgProvider)
        for (field in listOf(editImgModel, editImgEndpoint, editImgApiKey)) {
            field.doAfterTextChanged { if (!isUpdatingAiFields) noteTypedImgEntries() }
        }

        imgProviderButtons.forEach { (provider, btn) ->
            btn.setOnClickListener {
                selectedImgProvider = provider
                val latestImg = currentLlmConfig.effectiveImageGen()
                populateImageGenFields(latestImg, provider)
            }
        }

        findViewById<Button>(R.id.buttonPickImgModel).setOnClickListener {
            val models = selectedImgProvider.knownModels.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("${selectedImgProvider.displayName} Models")
                .setItems(models) { _, which ->
                    editImgModel.setText(models[which])
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        findViewById<Button>(R.id.buttonSaveImageGen).setOnClickListener {
            val url = editImgEndpoint.text?.toString()?.trim().orEmpty()
                .ifEmpty { selectedImgProvider.defaultEndpointUrl }
            val urlErr = ImageProviderClient.validateEndpointUrl(url)
            if (urlErr != null) {
                textImageGenStatus.text = "${urlErr.code}: ${urlErr.userMessage}"
                textImageGenStatus.setTextColor(ContextCompat.getColor(this, R.color.error))
                return@setOnClickListener
            }
            val model = editImgModel.text?.toString()?.trim().orEmpty()
                .ifEmpty { selectedImgProvider.defaultModel }
            val key = editImgApiKey.text?.toString()?.trim().orEmpty()
            val prevHadKey = currentLlmConfig.effectiveImageGen().effectiveApiKey(selectedImgProvider).isNotEmpty()
            storeLlmConfig({ stored ->
                stored.copy(
                    imageGen = stored.effectiveImageGen().withProviderSettings(
                        provider = selectedImgProvider,
                        model = model,
                        endpointUrl = url,
                        apiKey = key,
                    ),
                )
            }) {
                val updatedImg = currentLlmConfig.effectiveImageGen()
                unsavedImg = unsavedImg.without(selectedImgProvider)
                populateImageGenFields(updatedImg, selectedImgProvider)
                renderVoiceStatus(currentLlmConfig)
                val clearedForOrigin = prevHadKey && key.isNotEmpty() && updatedImg.effectiveApiKey(selectedImgProvider).isEmpty()
                val notice = if (clearedForOrigin) {
                    "Saved ${selectedImgProvider.displayName} (previous API key cleared on endpoint change)"
                } else {
                    "Saved ${selectedImgProvider.displayName} image settings"
                }
                Toast.makeText(this, notice, Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.buttonEditImagePrompts).setOnClickListener {
            val imgNow = currentLlmConfig.effectiveImageGen()
            ImagePromptDialogs.showManagePromptsDialog(this, imgNow) { updatedImg ->
                storeLlmConfig({ stored -> stored.copy(imageGen = updatedImg) }) {
                    renderImageGenStatus(updatedImg, selectedImgProvider)
                }
            }
        }

        findViewById<Button>(R.id.buttonOpenPngStudio).setOnClickListener {
            val sample = editPlayground.text?.toString()?.trim().orEmpty()
            val intent = Intent(this, HandwritingOutputActivity::class.java).apply {
                if (sample.isNotEmpty()) putExtra(HandwritingOutputActivity.EXTRA_INITIAL_TEXT, sample)
            }
            startActivity(intent)
        }

        buttonDefaultCardSize.setOnClickListener {
            val choices = CardSizePreset.entries
            val labels = choices.map { sz ->
                if (sz.fixedWidthPx != null && sz.fixedHeightPx != null) {
                    "${sz.label} (${sz.fixedWidthPx}\u00d7${sz.fixedHeightPx})"
                } else {
                    "${sz.label} (snug fit)"
                }
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Default PNG Card Size")
                .setItems(labels) { _, which ->
                    val chosen = choices[which]
                    storeLlmConfig({ stored ->
                        val imgNow = stored.effectiveImageGen()
                        stored.copy(
                            imageGen = imgNow.copy(
                                localStyle = imgNow.localStyle.copy(cardSize = chosen),
                                aspectRatio = chosen.aiAspectRatio,
                            ),
                        )
                    }) {
                        populateImageGenFields(currentLlmConfig.effectiveImageGen(), selectedImgProvider)
                        Toast.makeText(this, "Default card size: ${chosen.label}", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    /**
     * The one way this screen stores AI settings: [change] is applied to what is stored now, then
     * [onStored] runs. A stored file that cannot be read is replaced only after a yes.
     */
    private fun storeLlmConfig(change: (LlmConfig) -> LlmConfig, onStored: () -> Unit) {
        scope.launch {
            val stored = llmConfigStore.load()
            if (llmConfigStore.save(change(stored))) {
                currentLlmConfig = llmConfigStore.load()
                onStored()
            } else {
                askToReplaceSettings(stored, change, onStored)
            }
        }
    }

    private fun askToReplaceSettings(stored: LlmConfig, change: (LlmConfig) -> LlmConfig, onStored: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Stored AI settings cannot be read")
            .setMessage(
                "${stored.unreadable.orEmpty()}\n\nReplacing stores only what is entered now. " +
                    "The old file stays on the phone under another name.",
            )
            .setPositiveButton("Replace") { _, _ ->
                scope.launch {
                    val kept = llmConfigStore.replaceUnreadable(change(stored))
                    currentLlmConfig = llmConfigStore.load()
                    renderAiStatus(currentLlmConfig)
                    renderVoiceStatus(currentLlmConfig)
                    renderImageGenStatus(currentLlmConfig.effectiveImageGen(), selectedImgProvider)
                    onStored()
                    Toast.makeText(this@SettingsActivity, "Old file kept as ${kept.name}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun populateImageGenFields(imgCfg: ImageGenConfig, provider: ImageProvider) {
        val sz = imgCfg.localStyle.cardSize
        buttonDefaultCardSize.text = if (sz.fixedWidthPx != null && sz.fixedHeightPx != null) {
            "Default Card Size: ${sz.label} (${sz.fixedWidthPx}\u00d7${sz.fixedHeightPx})"
        } else {
            "Default Card Size: ${sz.label}"
        }
        val shown = unsavedImg.shown(provider, imgCfg)
        if (imgFieldEntries() != shown) {
            isUpdatingAiFields = true
            try {
                editImgModel.setText(shown.model)
                editImgEndpoint.setText(shown.endpointUrl)
                editImgApiKey.setText(shown.apiKey)
            } finally {
                isUpdatingAiFields = false
            }
        }
        editImgApiKey.hint = "${provider.displayName} API Key (${provider.authHeaderHint}; stored per provider)"
        imgProviderButtons.forEach { (p, btn) ->
            val selected = p == provider
            val hasKey = imgCfg.effectiveApiKey(p).isNotEmpty()
            btn.text = if (hasKey) "${p.shortLabel} \u2713" else p.shortLabel
            btn.backgroundTintList = ContextCompat.getColorStateList(
                this,
                if (selected) R.color.secondary else R.color.key_special_background,
            )
            btn.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (selected) R.color.text_on_accent else R.color.text_primary,
                ),
            )
        }
        renderImageGenStatus(imgCfg, provider)
        updateUnsavedGuard()
    }

    private fun renderImageGenStatus(imgCfg: ImageGenConfig, provider: ImageProvider) {
        val unsaved = unsavedImg.byProvider.keys.joinToString { it.displayName }
        val notSaved = if (unsaved.isEmpty()) "" else "\nNot saved: $unsaved"
        currentLlmConfig.unreadable?.let {
            textImageGenStatus.text = it + notSaved
            textImageGenStatus.setTextColor(ContextCompat.getColor(this, R.color.error))
            return
        }
        val model = imgCfg.effectiveModel(provider)
        val configured = imgCfg.isProviderConfigured(provider)
        val configuredCount = ImageProvider.entries.count { imgCfg.isProviderConfigured(it) }
        val promptCount = imgCfg.effectivePrompts().size
        if (configured) {
            textImageGenStatus.text = "Ready: ${provider.displayName} ($model) · $configuredCount/6 providers keyed · $promptCount outer prompts · Local offline PNG always ready.$notSaved"
            textImageGenStatus.setTextColor(ContextCompat.getColor(this, R.color.success))
        } else {
            textImageGenStatus.text = "Local offline PNG ready. Enter ${provider.displayName} ${provider.authHeaderHint} key (or push settings.json) for AI image output · $promptCount outer prompts.$notSaved"
            textImageGenStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }
    }

    private fun clearMismatchedApiKeyIfNeeded(targetUrl: String, actionLabel: String): Boolean {
        val enteredKey = editAiApiKey.text?.toString()?.trim().orEmpty()
        if (!LlmConfig.hasCredentialOriginMismatch(targetUrl, enteredKey, apiKeyBoundOrigin)) {
            return false
        }
        isUpdatingAiFields = true
        try {
            editAiApiKey.setText("")
        } finally {
            isUpdatingAiFields = false
        }
        apiKeyBoundOrigin = null
        textAiStatus.text = "Endpoint changed \u2014 cleared previous API key for safety. Enter a key if needed, then tap $actionLabel again."
        textAiStatus.setTextColor(ContextCompat.getColor(this, R.color.error))
        return true
    }

    private fun applyAiPreset(name: String, url: String, model: String) {
        val typed = aiFieldEntries().changedFrom(filledAi)
        if (typed.isEmpty()) {
            fillAiPreset(name, url, model)
        } else {
            askAboutUnsaved("The $name preset replaces what was typed: ${typed.joinToString()}.", "Replace") {
                fillAiPreset(name, url, model)
            }
        }
    }

    private fun fillAiPreset(name: String, url: String, model: String) {
        val nextOrigin = LlmConfig.originOf(url)
        val savedKeyForNextOrigin = if (nextOrigin != null && !nextOrigin.startsWith("http://")) {
            currentLlmConfig.apiKeysByOrigin[nextOrigin].orEmpty()
        } else {
            ""
        }
        isUpdatingAiFields = true
        try {
            editAiApiKey.setText(savedKeyForNextOrigin)
            apiKeyBoundOrigin = if (savedKeyForNextOrigin.isNotEmpty()) nextOrigin else null
            editAiEndpoint.setText(url)
            editAiModel.setText(model)
        } finally {
            isUpdatingAiFields = false
        }
        filledAi = aiFieldEntries()
        updateUnsavedGuard()
        val keyNote = if (savedKeyForNextOrigin.isNotEmpty()) "with the stored API key" else "without an API key"
        textAiStatus.text = "$name preset loaded $keyNote, not saved."
        textAiStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
    }

    private fun populateAiFields(cfg: LlmConfig) {
        isUpdatingAiFields = true
        try {
            editAiEndpoint.setText(cfg.endpointUrl)
            editAiModel.setText(cfg.model)
            val effectiveKey = cfg.effectiveApiKeyForCurrentOrigin()
            editAiApiKey.setText(effectiveKey)
            apiKeyBoundOrigin = if (effectiveKey.isNotEmpty()) LlmConfig.originOf(cfg.endpointUrl) else null
        } finally {
            isUpdatingAiFields = false
        }
        filledAi = aiFieldEntries()
        renderAiStatus(cfg)
    }

    private fun aiFieldEntries() =
        ProviderEntries(editAiEndpoint.text.toString(), editAiModel.text.toString(), editAiApiKey.text.toString())

    private fun imgFieldEntries() =
        ProviderEntries(editImgEndpoint.text.toString(), editImgModel.text.toString(), editImgApiKey.text.toString())

    /** One line per section with typed entries that are not saved. */
    private fun unsavedEntries(): List<String> = listOfNotNull(
        voiceFieldEntries().changedFrom(filledVoice).takeIf { it.isNotEmpty() }?.joinToString(prefix = "Voice dictation: "),
        aiFieldEntries().changedFrom(filledAi).takeIf { it.isNotEmpty() }?.joinToString(prefix = "AI writing: "),
        unsavedImg.byProvider.keys.takeIf { it.isNotEmpty() }?.joinToString(prefix = "AI images: ") { it.displayName },
    )

    private fun updateUnsavedGuard() {
        unsavedGuard.isEnabled = !keyboardShown && unsavedEntries().isNotEmpty()
    }

    private fun noteTypedImgEntries() {
        val stored = currentLlmConfig.effectiveImageGen()
        unsavedImg = unsavedImg.typed(selectedImgProvider, imgFieldEntries(), stored)
        renderImageGenStatus(stored, selectedImgProvider)
        updateUnsavedGuard()
    }

    private fun askAboutUnsaved(message: String, action: String, onYes: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Entries not saved")
            .setMessage(message)
            .setPositiveButton(action) { _, _ -> onYes() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun buildConfigFromUi(stored: LlmConfig): LlmConfig {
        val url = editAiEndpoint.text?.toString()?.trim().orEmpty()
        val model = editAiModel.text?.toString()?.trim().orEmpty()
        val rawKey = editAiApiKey.text?.toString()?.trim().orEmpty()
        val mismatch = LlmConfig.hasCredentialOriginMismatch(url, rawKey, apiKeyBoundOrigin)
        val safeKey = if (mismatch) "" else rawKey
        return stored.copy(
            endpointUrl = url,
            model = model,
        ).withApiKeyForCurrentOrigin(safeKey)
    }

    private fun renderAiStatus(cfg: LlmConfig) {
        if (cfg.unreadable != null) {
            textAiStatus.text = cfg.unreadable
            textAiStatus.setTextColor(ContextCompat.getColor(this, R.color.error))
        } else if (cfg.isConfigured) {
            val keyFlag = if (cfg.effectiveApiKeyForCurrentOrigin().isNotBlank()) "key set" else "no key"
            textAiStatus.text = "Ready: ${cfg.model} ($keyFlag · ${cfg.effectiveActions().size} prompt buttons)"
            textAiStatus.setTextColor(ContextCompat.getColor(this, R.color.success))
        } else {
            textAiStatus.text = "Not configured. Pick a preset, enter URL & model, or run scripts/push-llm-settings.sh from PC."
            textAiStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }
    }

    private fun showAiActionsDialog() {
        val actions = currentLlmConfig.effectiveActions()
        val labels = actions.map { "${it.label} (${it.defaultMode})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("AI Prompt Actions (${actions.size})")
            .setItems(labels) { _, which ->
                showEditSingleAiActionDialog(actions[which], which)
            }
            .setPositiveButton("Add Action") { _, _ ->
                showEditSingleAiActionDialog(null, -1)
            }
            .setNeutralButton("Reset Defaults") { _, _ ->
                storeLlmConfig({ stored -> stored.copy(actions = LlmConfig.DEFAULT_ACTIONS) }) {
                    renderAiStatus(currentLlmConfig)
                    Toast.makeText(this, "Reset default AI prompts", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showEditSingleAiActionDialog(existing: LlmAction?, index: Int) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val labelEdit = EditText(this).apply {
            hint = "Button label (e.g. Reply politely)"
            setText(existing?.label.orEmpty())
            isSingleLine = true
        }
        val promptEdit = EditText(this).apply {
            hint = "Outer prompt using {{input}}"
            setText(existing?.promptTemplate ?: "Rewrite clearly:\n\n{{input}}")
            minLines = 3
        }
        val insertCheck = CheckBox(this).apply {
            text = "Prefer 'Insert below' (for drafting/agent fill)"
            isChecked = existing?.isInsertDefault == true
        }
        container.addView(labelEdit)
        container.addView(promptEdit)
        container.addView(insertCheck)

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add AI Prompt Action" else "Edit '${existing.label}'")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val label = labelEdit.text?.toString()?.trim().orEmpty()
                val prompt = promptEdit.text?.toString()?.trim().orEmpty()
                if (label.isEmpty() || prompt.isEmpty()) {
                    Toast.makeText(this, "Label and prompt are required", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val nextAction = LlmAction(
                    id = existing?.id ?: ("custom_" + System.currentTimeMillis()),
                    label = label,
                    promptTemplate = prompt,
                    defaultMode = if (insertCheck.isChecked) LlmAction.MODE_INSERT else LlmAction.MODE_REPLACE,
                )
                val nextList = currentLlmConfig.effectiveActions().toMutableList()
                if (index in nextList.indices) nextList[index] = nextAction else nextList.add(nextAction)
                storeLlmConfig({ stored -> stored.copy(actions = nextList) }) {
                    renderAiStatus(currentLlmConfig)
                }
            }
            .apply {
                if (existing != null && index >= 0) {
                    setNeutralButton("Delete") { _, _ ->
                        val nextList = currentLlmConfig.effectiveActions().toMutableList()
                        if (index in nextList.indices) nextList.removeAt(index)
                        storeLlmConfig({ stored -> stored.copy(actions = nextList.ifEmpty { LlmConfig.DEFAULT_ACTIONS }) }) {
                            renderAiStatus(currentLlmConfig)
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateTelemetryStatus() {
        scope.launch {
            val repo = TelemetryRepository.getInstance(this@SettingsActivity)
            val stats = try {
                repo.getStats()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                logger.error("TELEMETRY_STATS_LOAD_FAILED", err)
                null
            }
            textTelemetryStatus.text = telemetryStatusText(
                enabled = prefsStore.telemetryEnabled,
                stats = stats,
                problem = repo.problem.value,
                damagedDatabases = repo.damagedDatabases(),
                formatTime = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)::format,
            )

            val profile = try {
                val activeDesign = prefsStore.qwertyDesign
                repo.loadTouchCalibration(
                    qwertyDesign = activeDesign,
                    heightPreset = prefsStore.heightPreset.id,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                logger.error("TOUCH_CALIBRATION_STATUS_FAILED", err)
                null
            }
            textTouchAdaptStatus.text = formatCalibrationStatus(
                design = prefsStore.qwertyDesign,
                adaptMode = prefsStore.touchAdaptMode,
                profile = profile,
            )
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
                textMcpheeStatus.text = "Loading native Kotlin McPhee engine and Hunspell dictionaries\u2026\n$swipeLine"
            }
            McPheeRuntimeHolder.Status.ERROR -> {
                textMcpheeStatus.text = "McPhee init error [${state.errorCode}]: ${state.errorMessage}\n$swipeLine"
            }
            McPheeRuntimeHolder.Status.READY -> {
                val engine = McPheeRuntimeHolder.engineOrNull()
                scope.launch {
                    val summary = runCatching { engine?.dictSummary() }.getOrNull()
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
                        for (line in PersonalKnowledgeStore.getInstance(this@SettingsActivity).unreadableLines()) {
                            append("\n").append(line)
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
        playgroundAnalyzeJob = scope.launch {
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
                    val found = if (analysis.grammarFailure == null) "Clean" else "No other issues"
                    "$found (${engine.lastAnalyzeDurationMs} ms)"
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
                textPlaygroundSummary.text = listOfNotNull(analysis.grammarFailureNote, summary).joinToString("\n")
            }.onFailure {
                textPlaygroundSummary.text = "Analyze error: ${it.javaClass.simpleName}"
            }
        }
    }

    private fun syncContactsNamesWithPermission() {
        if (!ContactsNameImporter.hasContactsPermission(this)) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.READ_CONTACTS), REQ_READ_CONTACTS)
            return
        }
        runContactsSyncAsync()
    }

    private fun runContactsSyncAsync() {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                ContactsNameImporter.syncFromDeviceContacts(this@SettingsActivity, excludedLower = emptySet())
            }
            val message = when (result.status) {
                ContactsNameImporter.SyncStatus.SYNCED ->
                    "Contacts synced: ${result.importedCount} names read (${result.totalContactNames} stored)"
                ContactsNameImporter.SyncStatus.READ_CONTACTS_DENIED -> "Contacts permission not granted"
                ContactsNameImporter.SyncStatus.CONTACTS_QUERY_FAILED ->
                    "Contacts could not be read (${result.totalContactNames} names stored)"
            }
            Toast.makeText(this@SettingsActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun showDictionaryManagerDialog() {
        val engine = McPheeRuntimeHolder.engineOrNull()
        if (engine == null) {
            Toast.makeText(this, "McPhee is still loading", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            val summary = engine.dictSummary()
            val pkSnap = withContext(Dispatchers.IO) {
                PersonalKnowledgeStore.getInstance(this@SettingsActivity).snapshot()
            }
            val customDisplays = pkSnap.customWords.values.sortedWith(String.CASE_INSENSITIVE_ORDER)
            val contactDisplays = pkSnap.contactNames.values.sortedWith(String.CASE_INSENSITIVE_ORDER)
            val message = buildString {
                append("Personal dictionary (${customDisplays.size}):\n")
                append(
                    if (customDisplays.isEmpty()) "(none)"
                    else customDisplays.take(60).joinToString(", ") +
                        if (customDisplays.size > 60) " (+${customDisplays.size - 60} more)" else "",
                )
                append("\n\nContact names (${contactDisplays.size}):\n")
                append(
                    if (contactDisplays.isEmpty()) "(none)"
                    else contactDisplays.take(60).joinToString(", ") +
                        if (contactDisplays.size > 60) " (+${contactDisplays.size - 60} more)" else "",
                )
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
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    PersonalKnowledgeStore.getInstance(this@SettingsActivity).unignoreAll()
                                }
                                renderRuntimeStates(McPheeRuntimeHolder.state.value, SwipeEngineHolder.state.value)
                            }
                        }
                    }
                }
                .show()
        }
    }

    private fun showPersonalStyleGuideDialog() {
        scope.launch {
            val store = PersonalKnowledgeStore.getInstance(this@SettingsActivity)
            val snap = withContext(Dispatchers.IO) { store.snapshot() }
            val message = buildString {
                append("Protected forms / custom words (${snap.customWords.size}):\n")
                val punct = snap.formIndex.punctuatedProtectedForms()
                if (punct.isNotEmpty()) {
                    append("  Punctuated: ").append(punct.joinToString(", ")).append('\n')
                }
                val plain = snap.customWords.values.filter { it !in punct }.sortedWith(String.CASE_INSENSITIVE_ORDER)
                append("  Words: ").append(
                    if (plain.isEmpty()) "(none)"
                    else plain.take(24).joinToString(", ") + if (plain.size > 24) " (+${plain.size - 24})" else "",
                )
                append("\n\nShorthands (${snap.shorthands.size}):\n")
                if (snap.shorthands.isEmpty()) {
                    append("  (none)")
                } else {
                    for (sh in snap.shorthands.take(20)) {
                        append("  ${sh.trigger} \u2192 ${sh.expansion.take(28)} [${sh.activation}; ${sh.profiles.joinToString("/")}]\n")
                    }
                }
                append("\n\nPreferred forms (${snap.preferredForms.size}):\n")
                if (snap.preferredForms.isEmpty()) {
                    append("  (none)")
                } else {
                    for (pf in snap.preferredForms.take(20)) {
                        val ctx = if (pf.contextDependent) ", ctx" else ""
                        append("  ${pf.from} \u2192 ${pf.to} [${pf.mode}$ctx; ${pf.profiles.joinToString("/")}]\n")
                    }
                }
                append("\n\nConsistency rules (${snap.consistencyRules.size}):\n")
                if (snap.consistencyRules.isEmpty() && snap.unreadableRules.isEmpty()) {
                    append("  (none)")
                } else {
                    for (cr in snap.consistencyRules.take(20)) {
                        val pref = cr.preferredForm?.let { " prefer=$it" }.orEmpty()
                        append("  ${cr.name}: ${cr.forms.joinToString(" / ")} [${cr.mode}$pref; ${cr.profiles.joinToString("/")}]\n")
                    }
                    for (name in snap.unreadableRules.values) append("  $name: cannot be read, but kept\n")
                }
                append("\n\nPersonal typos (${snap.personalTypos.size})")
            }

            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Personal Style Guide")
                .setMessage(message)
                .setPositiveButton("Add Rule") { _, _ ->
                    showAddPersonalStyleRuleMenu(store)
                }
                .setNeutralButton("Import / Export") { _, _ ->
                    showStyleBundleJsonDialog(store)
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    private fun showAddPersonalStyleRuleMenu(store: PersonalKnowledgeStore) {
        val actions = arrayOf(
            "Protect exact form (e.g. to', w/o, SpaceX)",
            "Add shorthand trigger (chip or auto)",
            "Add preferred form (from \u2192 to)",
            "Add consistency rule (variant group)",
            "Remove an existing style rule",
        )
        AlertDialog.Builder(this)
            .setTitle("Personal Style Action")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> showAddProtectedFormDialog(store)
                    1 -> showAddShorthandDialog(store)
                    2 -> showAddPreferredFormDialog(store)
                    3 -> showAddConsistencyRuleDialog(store)
                    4 -> showRemoveStyleRuleDialog(store)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAddProtectedFormDialog(store: PersonalKnowledgeStore) {
        val input = EditText(this).apply { hint = "Exact form (e.g. to', w/, w/o, SpaceX)" }
        AlertDialog.Builder(this)
            .setTitle("Protect Exact Form")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val form = input.text.toString().trim()
                if (form.isEmpty()) return@setPositiveButton
                scope.launch {
                    withContext(Dispatchers.IO) { store.addCustomWord(form) }
                    Toast.makeText(this@SettingsActivity, "Protected \"$form\"", Toast.LENGTH_SHORT).show()
                    showPersonalStyleGuideDialog()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAddShorthandDialog(store: PersonalKnowledgeStore) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
        }
        val trigInput = EditText(this).apply { hint = "Trigger (min 2 chars, e.g. addr)" }
        val expInput = EditText(this).apply { hint = "Expansion text" }
        val autoCheck = CheckBox(this).apply { text = "Auto-expand on Space (uncheck for tap chip)" }
        val profInput = EditText(this).apply {
            hint = "Profiles CSV (casual,standard,strict)"
            setText("casual,standard,strict")
        }
        box.addView(trigInput)
        box.addView(expInput)
        box.addView(autoCheck)
        box.addView(profInput)

        AlertDialog.Builder(this)
            .setTitle("Add Shorthand")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val rule = PersonalShorthandRule(
                    id = "",
                    trigger = trigInput.text.toString().trim(),
                    expansion = expInput.text.toString().trim(),
                    activation = if (autoCheck.isChecked) PersonalShorthandRule.ACTIVATION_AUTO else PersonalShorthandRule.ACTIVATION_CHIP,
                    profiles = profInput.text.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() },
                )
                scope.launch {
                    val (res, _) = withContext(Dispatchers.IO) { store.upsertShorthand(rule) }
                    if (res.valid) {
                        Toast.makeText(this@SettingsActivity, "Saved shorthand \"${rule.trigger}\"", Toast.LENGTH_SHORT).show()
                        showPersonalStyleGuideDialog()
                    } else {
                        Toast.makeText(
                            this@SettingsActivity,
                            res.errors.firstOrNull()?.message ?: "Invalid shorthand",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAddPreferredFormDialog(store: PersonalKnowledgeStore) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
        }
        val fromInput = EditText(this).apply { hint = "Replace from (e.g. theater or too)" }
        val toInput = EditText(this).apply { hint = "Preferred form (e.g. theatre or to')" }
        val enforceCheck = CheckBox(this).apply { text = "Enforce automatically in Fix All (uncheck for suggest only)" }
        val contextCheck = CheckBox(this).apply { text = "Context-dependent (restricts to suggest only)" }
        val profInput = EditText(this).apply {
            hint = "Profiles CSV (casual, standard, strict)"
            setText("standard,strict")
        }
        box.addView(fromInput)
        box.addView(toInput)
        box.addView(enforceCheck)
        box.addView(contextCheck)
        box.addView(profInput)

        AlertDialog.Builder(this)
            .setTitle("Add Preferred Style Form")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val rule = PreferredFormRule(
                    id = "",
                    from = fromInput.text.toString().trim(),
                    to = toInput.text.toString().trim(),
                    profiles = profInput.text.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() },
                    mode = if (enforceCheck.isChecked) PreferredFormRule.MODE_ENFORCE else PreferredFormRule.MODE_SUGGEST,
                    contextDependent = contextCheck.isChecked,
                )
                scope.launch {
                    val (res, _) = withContext(Dispatchers.IO) { store.upsertPreferredForm(rule) }
                    if (res.valid) {
                        Toast.makeText(this@SettingsActivity, "Saved \"${rule.from} \u2192 ${rule.to}\"", Toast.LENGTH_SHORT).show()
                        showPersonalStyleGuideDialog()
                    } else {
                        Toast.makeText(
                            this@SettingsActivity,
                            res.errors.firstOrNull()?.message ?: "Style rule conflict",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAddConsistencyRuleDialog(store: PersonalKnowledgeStore) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
        }
        val nameInput = EditText(this).apply { hint = "Rule name (e.g. grey-gray)" }
        val formsInput = EditText(this).apply { hint = "Variants CSV (e.g. grey, gray)" }
        val prefInput = EditText(this).apply { hint = "Preferred variant (optional; blank = warn on mixing)" }
        val profInput = EditText(this).apply {
            hint = "Profiles CSV (standard,strict)"
            setText("standard,strict")
        }
        box.addView(nameInput)
        box.addView(formsInput)
        box.addView(prefInput)
        box.addView(profInput)

        AlertDialog.Builder(this)
            .setTitle("Add Consistency Rule")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val forms = formsInput.text.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() }
                val pref = prefInput.text.toString().trim().ifEmpty { null }
                val rule = ConsistencyRule(
                    id = "",
                    name = nameInput.text.toString().trim(),
                    forms = forms,
                    preferredForm = pref,
                    mode = if (pref != null) ConsistencyRule.MODE_REQUIRE_PREFERRED else ConsistencyRule.MODE_WARN_MIXED,
                    profiles = profInput.text.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() },
                )
                scope.launch {
                    val (res, _) = withContext(Dispatchers.IO) { store.upsertConsistencyRule(rule) }
                    if (res.valid) {
                        Toast.makeText(this@SettingsActivity, "Saved consistency rule \"${rule.name}\"", Toast.LENGTH_SHORT).show()
                        showPersonalStyleGuideDialog()
                    } else {
                        Toast.makeText(
                            this@SettingsActivity,
                            res.errors.firstOrNull()?.message ?: "Invalid consistency rule",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showRemoveStyleRuleDialog(store: PersonalKnowledgeStore) {
        scope.launch {
            val snap = withContext(Dispatchers.IO) { store.snapshot() }
            val items = ArrayList<Pair<String, () -> Unit>>()
            for (sh in snap.shorthands) {
                items.add("Shorthand: ${sh.trigger} \u2192 ${sh.expansion.take(24)}" to { store.removeShorthand(sh.id) })
            }
            for (pf in snap.preferredForms) {
                items.add("Prefer: ${pf.from} \u2192 ${pf.to}" to { store.removePreferredForm(pf.id) })
            }
            for (cr in snap.consistencyRules) {
                items.add("Consistency: ${cr.name}" to { store.removeConsistencyRule(cr.id) })
            }
            for ((id, name) in snap.unreadableRules) {
                items.add("Consistency: $name (cannot be read)" to { store.removeConsistencyRule(id) })
            }
            if (items.isEmpty()) {
                Toast.makeText(this@SettingsActivity, "No style rules to remove", Toast.LENGTH_SHORT).show()
                return@launch
            }
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Remove Style Rule")
                .setItems(items.map { it.first }.toTypedArray()) { _, idx ->
                    scope.launch {
                        withContext(Dispatchers.IO) { items[idx].second() }
                        renderRuntimeStates(McPheeRuntimeHolder.state.value, SwipeEngineHolder.state.value)
                        Toast.makeText(this@SettingsActivity, "Removed rule", Toast.LENGTH_SHORT).show()
                        showPersonalStyleGuideDialog()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun showStyleBundleJsonDialog(store: PersonalKnowledgeStore) {
        scope.launch {
            val exported = withContext(Dispatchers.IO) { store.exportStyleBundleJson() }
            val edit = EditText(this@SettingsActivity).apply {
                setText(exported)
                textSize = 11f
                setLines(12)
                isHorizontalScrollBarEnabled = true
            }
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("Personal Style Bundle JSON")
                .setView(edit)
                .setPositiveButton("Import Edited JSON") { _, _ ->
                    val raw = edit.text.toString()
                    scope.launch {
                        val (res, _) = withContext(Dispatchers.IO) { store.importStyleBundleJson(raw) }
                        if (res.valid) {
                            Toast.makeText(this@SettingsActivity, "Imported personal style bundle", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(
                                this@SettingsActivity,
                                res.errors.firstOrNull()?.message ?: "Import validation failed",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                }
                .setNeutralButton("Copy JSON") { _, _ ->
                    val cm = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("Personal Style Bundle", exported))
                    Toast.makeText(this@SettingsActivity, "Style bundle copied", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showRequestedSection()
        maybeRequestMicPermissionFromIntent(intent)
    }

    /** Scrolls to the part of the page that the intent names, if any. */
    private fun showRequestedSection() {
        val header = when {
            intent.getBooleanExtra(EXTRA_FOCUS_VOICE, false) -> R.id.textVoiceSectionHeader
            intent.getBooleanExtra(EXTRA_FOCUS_IMAGE_GEN, false) -> R.id.textImageGenSectionHeader
            intent.getBooleanExtra(EXTRA_FOCUS_AI, false) -> R.id.textAiSectionHeader
            else -> return
        }
        scrollSettings.post { scrollSettings.smoothScrollTo(0, findViewById<View>(header).top) }
    }

    private fun maybeRequestMicPermissionFromIntent(sourceIntent: Intent?) {
        if (sourceIntent?.getBooleanExtra(EXTRA_REQUEST_MIC_PERMISSION, false) != true) return
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            Toast.makeText(
                this,
                "Microphone permission is already granted.",
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_RECORD_AUDIO)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_RECORD_AUDIO) {
            val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            if (granted) {
                Toast.makeText(this, "Microphone permission granted. Voice typing is available.", Toast.LENGTH_LONG).show()
                if (intent?.getBooleanExtra(EXTRA_REQUEST_MIC_PERMISSION, false) == true && unsavedEntries().isEmpty()) {
                    finish()
                }
            } else {
                val permanentlyDenied = !ActivityCompat.shouldShowRequestPermissionRationale(
                    this,
                    Manifest.permission.RECORD_AUDIO,
                )
                Toast.makeText(
                    this,
                    "Microphone permission denied. Voice typing is off.",
                    Toast.LENGTH_LONG,
                ).show()
                if (permanentlyDenied) {
                    val appSettings = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null),
                    )
                    runCatching { startActivity(appSettings) }
                }
            }
        } else if (requestCode == REQ_READ_CONTACTS) {
            val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            if (granted) {
                runContactsSyncAsync()
            } else {
                Toast.makeText(
                    this,
                    "Contacts permission denied — enable Contacts in App Settings to sync contact names",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    companion object {
        const val EXTRA_FOCUS_AI = "focus_ai_section"
        const val EXTRA_FOCUS_VOICE = "focus_voice_section"
        const val EXTRA_FOCUS_IMAGE_GEN = "focus_image_gen_section"
        const val EXTRA_REQUEST_MIC_PERMISSION = "request_mic_permission"
        private const val REQ_RECORD_AUDIO = 4101
        private const val REQ_READ_CONTACTS = 4102
        private const val STATE_SELECTED_IMG_PROVIDER = "selected_img_provider"
        private const val STATE_UNSAVED_IMG = "unsaved_img_entries"
        private const val STATE_FILLED_AI = "filled_ai_entries"
        private const val STATE_FILLED_VOICE = "filled_voice_entries"
        private const val STATE_AI_KEY_ORIGIN = "ai_key_origin"
        private const val SAMPLE_TEXT =
            "teh obstreperous cat went to thequick store in japanese and was obstreperous  today to commence."

        internal fun formatCalibrationStatus(
            design: PrefsStore.QwertyDesign,
            adaptMode: PrefsStore.TouchAdaptMode,
            profile: TouchCalibration.Profile?,
        ): String {
            if (profile == null) return "The recorded presses could not be read."
            val presses = "%,d".format(profile.presses)
            return when (adaptMode) {
                PrefsStore.TouchAdaptMode.OFF -> "${design.label}: $presses presses recorded to learn from. ${adaptMode.label} does not use them."
                else -> "${design.label}: borders learned from $presses presses (${adaptMode.label})."
            }
        }
    }
}
