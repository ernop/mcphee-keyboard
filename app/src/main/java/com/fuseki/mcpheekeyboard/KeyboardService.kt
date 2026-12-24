package com.fuseki.mcpheekeyboard

import android.content.BroadcastReceiver
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import com.fuseki.mcpheekeyboard.clipboard.ClipItem
import com.fuseki.mcpheekeyboard.clipboard.ClipboardHistoryActivity
import com.fuseki.mcpheekeyboard.clipboard.ClipboardRepository
import com.fuseki.mcpheekeyboard.clipboard.PhraseItem
import com.fuseki.mcpheekeyboard.image.CardSizePreset
import com.fuseki.mcpheekeyboard.image.HandwritingHandoff
import com.fuseki.mcpheekeyboard.image.HandwritingOutputActivity
import com.fuseki.mcpheekeyboard.image.ImageGenConfig
import com.fuseki.mcpheekeyboard.image.ImageGenResult
import com.fuseki.mcpheekeyboard.image.ImagePromptPreset
import com.fuseki.mcpheekeyboard.image.ImageProvider
import com.fuseki.mcpheekeyboard.image.ImageProviderClient
import com.fuseki.mcpheekeyboard.image.LocalHandwritingPreset
import com.fuseki.mcpheekeyboard.image.LocalHandwritingRenderer
import com.fuseki.mcpheekeyboard.image.PngStorageHelper
import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeSnapshot
import com.fuseki.mcpheekeyboard.knowledge.PersonalKnowledgeStore
import com.fuseki.mcpheekeyboard.knowledge.PersonalSnippet
import com.fuseki.mcpheekeyboard.knowledge.PreferredFormRule
import com.fuseki.mcpheekeyboard.llm.LlmAction
import com.fuseki.mcpheekeyboard.llm.LlmClient
import com.fuseki.mcpheekeyboard.llm.LlmConfig
import com.fuseki.mcpheekeyboard.llm.LlmConfigStore
import com.fuseki.mcpheekeyboard.llm.LlmResult
import com.fuseki.mcpheekeyboard.mcphee.ComposingWordState
import com.fuseki.mcpheekeyboard.mcphee.ContentWithheld
import com.fuseki.mcpheekeyboard.mcphee.EditMeter
import com.fuseki.mcpheekeyboard.mcphee.EditOutcome
import com.fuseki.mcpheekeyboard.mcphee.EditSession
import com.fuseki.mcpheekeyboard.mcphee.EditorWindow
import com.fuseki.mcpheekeyboard.mcphee.FieldEditing
import com.fuseki.mcpheekeyboard.mcphee.HeldEnter
import com.fuseki.mcpheekeyboard.mcphee.SelectAllObservation
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.mcphee.HarperGrammarBridge
import com.fuseki.mcpheekeyboard.mcphee.EditCountingInputConnection
import com.fuseki.mcpheekeyboard.mcphee.FieldEditClock
import com.fuseki.mcpheekeyboard.mcphee.InputBufferBorder
import com.fuseki.mcpheekeyboard.mcphee.KeystrokeEchoes
import com.fuseki.mcpheekeyboard.mcphee.OwnSelections
import com.fuseki.mcpheekeyboard.mcphee.Rewrite
import com.fuseki.mcpheekeyboard.mcphee.RewriteResult
import com.fuseki.mcpheekeyboard.mcphee.McPheeAnalysis
import com.fuseki.mcpheekeyboard.mcphee.McPheeBackwardFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeDictSummary
import com.fuseki.mcpheekeyboard.mcphee.McPheeFix
import com.fuseki.mcpheekeyboard.mcphee.McPheeFixSource
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssue
import com.fuseki.mcpheekeyboard.mcphee.McPheeIssueCategory
import com.fuseki.mcpheekeyboard.mcphee.McPheeOriginReport
import com.fuseki.mcpheekeyboard.mcphee.McPheeRuntimeHolder
import com.fuseki.mcpheekeyboard.mcphee.McPheeThesaurus
import com.fuseki.mcpheekeyboard.mcphee.MeteredInputConnection
import com.fuseki.mcpheekeyboard.mcphee.SharedHunspellCache
import com.fuseki.mcpheekeyboard.mcphee.ShiftMode
import com.fuseki.mcpheekeyboard.mcphee.ShiftStateMachine
import com.fuseki.mcpheekeyboard.mcphee.SpaceCleaner
import com.fuseki.mcpheekeyboard.mcphee.TargetWordSpan
import com.fuseki.mcpheekeyboard.mcphee.TextEditPlanner
import com.fuseki.mcpheekeyboard.mcphee.WordEnd
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.TapStreamBuffer
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.TypingShadow
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeEngineHolder
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.swipe.SwipeTextHelper
import com.fuseki.mcpheekeyboard.telemetry.DevicePostureTracker
import com.fuseki.mcpheekeyboard.telemetry.EnteredText
import com.fuseki.mcpheekeyboard.telemetry.FeedbackLatencyClock
import com.fuseki.mcpheekeyboard.telemetry.FieldReading
import com.fuseki.mcpheekeyboard.telemetry.LayoutTelemetryStats
import com.fuseki.mcpheekeyboard.telemetry.MessageIdentity
import com.fuseki.mcpheekeyboard.telemetry.RecordingProblem
import com.fuseki.mcpheekeyboard.telemetry.SessionEntry
import com.fuseki.mcpheekeyboard.telemetry.TapSurvivalTracker
import com.fuseki.mcpheekeyboard.telemetry.TelemetryIds
import com.fuseki.mcpheekeyboard.telemetry.TelemetryRepository
import com.fuseki.mcpheekeyboard.telemetry.TelemetryStore
import com.fuseki.mcpheekeyboard.trainer.KeyboardTrainerActivity
import com.fuseki.mcpheekeyboard.trainer.TrainerEngine
import com.fuseki.mcpheekeyboard.trainer.TrainerLiveBridge
import com.fuseki.mcpheekeyboard.ui.ClipboardPanelView
import com.fuseki.mcpheekeyboard.ui.EditCommand
import com.fuseki.mcpheekeyboard.ui.EditingRowState
import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyboardChangerState
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import com.fuseki.mcpheekeyboard.ui.KeyboardView
import com.fuseki.mcpheekeyboard.ui.LayoutSwitcherBarView
import com.fuseki.mcpheekeyboard.ui.McpheePanelView
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import com.fuseki.mcpheekeyboard.ui.UnifiedToolAreaView
import com.fuseki.mcpheekeyboard.ui.VoiceDeckMode
import com.fuseki.mcpheekeyboard.ui.VoiceDeckPlanner
import com.fuseki.mcpheekeyboard.voice.VoiceDictationController
import com.fuseki.mcpheekeyboard.voice.VoiceDraft
import com.fuseki.mcpheekeyboard.voice.VoiceDraftOrigin
import com.fuseki.mcpheekeyboard.voice.VoiceDraftStore
import com.fuseki.mcpheekeyboard.voice.VoiceEnd
import com.fuseki.mcpheekeyboard.voice.VoiceSegment
import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot
import com.fuseki.mcpheekeyboard.voice.VoiceSessionState
import com.fuseki.mcpheekeyboard.voice.VoiceTextFormatter
import com.fuseki.mcpheekeyboard.voice.toRecord
import com.fuseki.mcpheekeyboard.writing.WriterHandoff
import com.fuseki.mcpheekeyboard.writing.WritingArchiveHelper
import com.fuseki.mcpheekeyboard.writing.WritingArchiveStore
import com.fuseki.mcpheekeyboard.writing.WritingComposerActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Main InputMethodService combining precision-tap and slide QWERTY input,
 * SQLite clipboard history, adaptive touch calibration, and native Kotlin McPhee checking.
 */
class KeyboardService :
    InputMethodService(),
    KeyboardView.KeyboardActionListener,
    UnifiedToolAreaView.Listener,
    LayoutSwitcherBarView.Listener,
    McpheePanelView.Listener,
    ClipboardPanelView.Listener {

    private enum class DrawerMode {
        KEYS,
        MCPHEE_ISSUES,
        MCPHEE_AI,
        CLIPBOARD;

        val isMcpheePanelOpen: Boolean
            get() = this == MCPHEE_ISSUES || this == MCPHEE_AI
    }
    private enum class WordDeleteMode { WHOLE, BEFORE_CURSOR, AFTER_CURSOR }

    private data class LastSwipeState(
        val committedWord: String,
        val committedFullText: String,
        val hadLeadingSpace: Boolean,
        val wordStart: Int?,
        val wordEnd: Int?,
        val expectedCaret: Int?,
        val alternatives: List<String>,
        val operationId: String,
    )

    private data class LastAutoCorrectState(
        val originalWord: String,
        val correctedWord: String,
        val trailingText: String,
        val anchor: TextEditPlanner.PendingCaretAnchor,
        val operationId: String,
        val revertKind: String = "auto_correct_reverted",
    )

    private data class SurroundingSnapshot(
        val before: String,
        val after: String,
        val hasSelection: Boolean,
        val caret: Int? = null,
        /** True when the editor returned fewer characters after the caret than requested. */
        val afterIsFieldEnd: Boolean = false,
        /** True when the editor returned fewer characters before the caret than requested. */
        val beforeIsFieldStart: Boolean = false,
        val available: Boolean = true,
    )

    private data class AiTargetSnapshot(
        val fullText: String,
        val spanStart: Int,
        val spanEnd: Int,
        val targetText: String,
        val scope: McpheePanelView.AiScope,
        val baseOffset: Int,
        val packageName: String?,
        val fieldId: Int,
        val inputGeneration: Long,
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val icReadDispatcher: ExecutorCoroutineDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mcphee-ic-reader").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }.asCoroutineDispatcher()

    private lateinit var prefsStore: PrefsStore
    private var clipboardRepository: ClipboardRepository? = null
    private var telemetryRepository: TelemetryRepository? = null
    private var personalKnowledgeStore: PersonalKnowledgeStore? = null
    private var latestPersonalKnowledge: PersonalKnowledgeSnapshot = PersonalKnowledgeSnapshot()
    private var telemetrySessionOpen: Boolean = false
    private var telemetrySessionToken: Long = 0L
    /** The board the open session is typed on; prefs already hold the next one when a change closes it. */
    private var telemetrySessionDesign: String? = null
    private val editMeter = EditMeter()
    private var meteredConnection: MeteredInputConnection? = null
    /** What the open session's field shows, and what of it the user entered. */
    private var enteredText = EnteredText(editMeter.mark)
    private var fieldReadJob: Job? = null
    private var fieldReadWanted: Boolean = false
    private val messageIdentity = MessageIdentity { TelemetryIds.newOperationId("msg") }
    private val currentMessageId: String get() = messageIdentity.currentId
    private var currentWordSeq: Int = 1
    private val tapSurvivalTracker = TapSurvivalTracker()
    private lateinit var postureTracker: DevicePostureTracker
    private val feedbackLatency = FeedbackLatencyClock()
    private var lastRecordedRevisionKey: String? = null
    private var currentInputType: Int = 0
    private var unlockedServicesStarted: Boolean = false
    private var userUnlockedReceiver: BroadcastReceiver? = null
    private val shiftState = ShiftStateMachine()

    private var rootContainer: FrameLayout? = null
    private var unifiedToolAreaView: UnifiedToolAreaView? = null
    private var layoutSwitcherBarView: LayoutSwitcherBarView? = null
    private var keyboardView: KeyboardView? = null
    private var mcpheePanelView: McpheePanelView? = null
    private var clipboardPanelView: ClipboardPanelView? = null
    private var latestLayoutStats: Map<String, LayoutTelemetryStats> = emptyMap()
    private var layoutStatsJob: Job? = null

    private var drawerMode: DrawerMode = DrawerMode.KEYS
    private var layoutChangerOpen: Boolean = false
    private var pendingLayout: KeyboardLayout = KeyboardLayout.QWERTY
    private var pendingEnterLabel: String = "\u21b5"
    private var currentPackageName: String? = null
    private var currentFieldId: Int = 0
    private var currentProfile: String = PrefsStore.PROFILE_STANDARD
    private var currentFieldPolicy: FieldPolicy = FieldPolicy.DEFAULT
    private var currentFieldIsPassword: Boolean = false
    private var currentFieldIsIncognito: Boolean = false
    private var currentFieldSawSensitivePaste: Boolean = false
    private var currentFieldDisabledReason: String? = null
    private var activeTrainerSpec: TrainerEngine.PrivateImeSpec? = null

    /** Reports a press, or a swipe ([keyCode] 0), to the running drill before it changes the field. */
    private fun publishTrainerKey(keyCode: Int, text: String, tapMetrics: KeyboardView.KeyTapMetrics?) {
        val spec = activeTrainerSpec ?: return
        TrainerLiveBridge.publishKey(
            TrainerLiveBridge.KeyInput(
                runId = spec.runId,
                layoutId = spec.design.id,
                keyCode = keyCode,
                text = text,
                repeatIndex = tapMetrics?.repeatIndex ?: 0,
                downMs = tapMetrics?.downTsMs ?: SystemClock.uptimeMillis(),
            ),
        )
    }

    private fun publishTrainerWord(
        rawTyped: String,
        decoderWord: String,
        committedText: String,
        offered: List<String>,
        suggestionTapMs: Long? = null,
    ) {
        val spec = activeTrainerSpec ?: return
        TrainerLiveBridge.publishWord(
            TrainerLiveBridge.FinishedWord(
                runId = spec.runId,
                layoutId = spec.design.id,
                rawTyped = rawTyped,
                decoderWord = decoderWord,
                committedText = committedText,
                offeredCandidates = offered,
                suggestionTapMs = suggestionTapMs,
            ),
        )
    }

    /** What Space alone would make of [word] at the caret, as the strip marks it. */
    private fun automaticWordFor(word: String): String =
        activeSuggestions.firstOrNull { it.autoCommit && prefsStore.autoCorrectEnabled }?.word ?: word

    /** Reports a tap that changes the text other than by finishing the word at the caret. */
    private fun publishTrainerEditTap() {
        val spec = activeTrainerSpec ?: return
        TrainerLiveBridge.publishEditTap(TrainerLiveBridge.EditTap(spec.runId, spec.design.id, SystemClock.uptimeMillis()))
    }

    private var runtimeState: McPheeRuntimeHolder.RuntimeState = McPheeRuntimeHolder.RuntimeState()
    private var latestAnalysis: McPheeAnalysis? = null
    private var latestBackwardFix: McPheeBackwardFix? = null

    private data class PendingRetrospectiveCollision(
        val committedWord: String,
        val alternatives: List<String>,
        val prefixClause: String,
        val wordSeq: Int,
    )

    private data class PendingRetrospectiveSwap(
        val fromWord: String,
        val toWord: String,
        val alternatives: List<String>,
        val followingWord: String,
        val createdAtWordSeq: Int,
    )

    private var pendingRetroCollision: PendingRetrospectiveCollision? = null
    private var pendingRetrospectiveSwap: PendingRetrospectiveSwap? = null
    private var latestOriginReport: McPheeOriginReport? = null
    private var latestOriginSourceText: String? = null
    private var latestOriginBaseOffset: Int = 0
    private var wordChooserState: McpheePanelView.WordChooserState = McpheePanelView.WordChooserState()
    private var wordChooserSourceText: String? = null
    private var wordChooserBaseOffset: Int = 0
    private var wordChooserTarget: TargetWordSpan? = null
    private var wordChooserJob: Job? = null
    private var wordChooserAiJob: Job? = null
    private var latestDictSummary: McPheeDictSummary = McPheeDictSummary()
    private var latestTouchCalibration: TouchCalibration.Profile = TouchCalibration.EMPTY
    /** The geometry [latestTouchCalibration]'s presses were measured on. */
    private var latestTouchGeometry: KeyGeometry = SwipeGeometry.DEFAULT_GEOMETRY
    private var latestPersonalModel: PersonalTypingModel = PersonalTypingModel.EMPTY
    private var llmConfigStore: LlmConfigStore? = null
    private var latestLlmConfig: LlmConfig = LlmConfig()
    private var aiUiState: McpheePanelView.AiUiState = McpheePanelView.AiUiState()
    private var aiJob: Job? = null
    private var lastAiAction: LlmAction? = null
    private var lastAiTargetSnapshot: AiTargetSnapshot? = null
    private var pngUiState: McpheePanelView.PngUiState = McpheePanelView.PngUiState()
    private var pngJob: Job? = null
    private var lastPngLocalPreset: LocalHandwritingPreset? = null
    private var lastPngAiPrompt: ImagePromptPreset? = null
    private var touchCalibrationLoadedAtMs: Long = 0L
    private var touchCalibrationJob: Job? = null
    private var recentClips: List<ClipItem> = emptyList()
    private var savedPhrases: List<PhraseItem> = emptyList()
    private val editSession = EditSession { currentInputConnection }

    private fun setUndoRecord(record: TextEditPlanner.UndoRecord?, operationId: String?) {
        editSession.remember(record, operationId, isSensitiveFieldSession())
    }

    /** A return from Writer can be undone whatever its outcome, but only a proven one takes the place of a Clear's Undo. */
    private fun rememberWriterReturn(result: RewriteResult) {
        val record = result.undo ?: return
        editSession.remember(record, null, isSensitiveFieldSession(), proven = result.outcome == Rewrite.APPLIED)
    }

    private fun discardUndo() = setUndoRecord(null, null)

    private data class PendingEdit(val command: EditCommand, val id: String, val target: String?)
    private var pendingEdit: PendingEdit? = null
    private var selectingAll: SelectAllObservation? = null
    private var hasPrimaryClip = false
    private var autoInsertedSpaceAnchor: TextEditPlanner.PendingCaretAnchor? = null
    private var suppressedReSuggest: TextEditPlanner.SuppressedReSuggest? = null
    /** The field and cursor a dictation's words go to; the commit checks the field still matches. */
    private data class VoiceSessionAnchor(
        val sessionId: Long,
        val inputConnection: InputConnection,
        val packageName: String?,
        val fieldId: Int,
        val target: TextEditPlanner.VoiceTargetSnapshot,
    )

    private var voiceController: VoiceDictationController? = null

    /** Opened on first use; every use sits behind [isUserUnlocked], since it throws before unlock. */
    private val voiceDraftStore by lazy { VoiceDraftStore(this) }
    private var voiceSession: VoiceSessionSnapshot = VoiceSessionSnapshot()
    private var activeVoiceAnchor: VoiceSessionAnchor? = null
    private var lastSwipeState: LastSwipeState? = null
    private var suppressSwipeClearUntilMs: Long = 0L
    private var activeWord: String? = null
    private var activeSuggestions: List<TapSuggestion> = emptyList()
    private var activeSuggestionBinding: TextEditPlanner.ActiveSuggestionBinding? = null
    private var nextWordPredictions: List<String> = emptyList()
    private var activeCrossSpaceMerge: Triple<String, String, String>? = null
    private var currentFieldLooksEmpty: Boolean = true
    private val activeTapTrace = ArrayList<Pair<Char, SwipePoint?>>(24)
    private val tapStream = TapStreamBuffer(capacity = 32)
    private var cursorWordContext: TextEditPlanner.CursorWordContext? = null
    private var hasSelection: Boolean = false
    private var lastSelectionStart: Int = -1
    private var lastSelectionEnd: Int = -1
    private var lastAutoCorrectState: LastAutoCorrectState? = null
    private var lastRevertedAutoCorrect: Pair<String, String>? = null
        set(value) { field = value?.takeUnless { isSensitiveFieldSession() } }
    private val sessionRevertedWords = HashSet<String>()
    private val cachedContextWords = LinkedHashSet<String>()
    private var cachedContextSnapshot: Set<String> = emptySet()

    // In-memory shadow state for continuous forward typing so taps and Space commits avoid UI-thread Binder IPC.
    private var localTypingSynced: Boolean = false
    private val localShadow = TypingShadow()
    private val composingWord = ComposingWordState()

    private var heldEnter: HeldEnter? = null
    private var localPrevWord: String? = null
    private var expectedSelPos: Int = -1
    private val pendingExpectedSelections = KeystrokeEchoes()

    private var lastAnalyzedText: String? = null
    private var lastAnalyzedBaseOffset: Int = 0
    private var lastAnalyzedCaret: Int? = null
    private var lastAnalyzedProfile: String? = null
    private var lastAnalyzedWithCaps: Boolean = false

    private var analyzeJob: Job? = null
    private var refreshJob: Job? = null
    private val fieldEdits = FieldEditClock()
    private var countedConnection: EditCountingInputConnection? = null
    private var capsJob: Job? = null
    private var shiftCaretJob: Job? = null
    private var writerReturnJob: Job? = null
    private var writerLaunchJob: Job? = null
    private var transientNoticeJob: Job? = null
    private var transientNotice: String? = null
    private var inputGeneration: Long = 0L
    private var selectMode = false
    /** The selections the keyboard's own moves and replacements will report; their echoes skip analysis. */
    private val ownSelections = OwnSelections()
    private data class TelemetryConfigSnapshot(
        val qwertyDesign: PrefsStore.QwertyDesign,
        val heightPreset: PrefsStore.HeightPreset,
        val numberRowEnabled: Boolean,
        val touchAdaptMode: PrefsStore.TouchAdaptMode,
        val slideTypingEnabled: Boolean,
        val autoCorrectEnabled: Boolean,
        val autoCapEnabled: Boolean,
        val hapticsEnabled: Boolean,
        val telemetryEnabled: Boolean,
    )

    private var lastAppliedTelemetryConfig: TelemetryConfigSnapshot? = null
    private val prefsChangeListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        val prevConfig = lastAppliedTelemetryConfig
        val nextConfig = snapshotTelemetryConfig()
        val configChanged = prevConfig != null && prevConfig != nextConfig
        val telemetryDisabledNow = prevConfig != null && prevConfig.telemetryEnabled && !nextConfig.telemetryEnabled
        val geometryChanged = prevConfig != null && (
            prevConfig.qwertyDesign != nextConfig.qwertyDesign ||
                prevConfig.heightPreset != nextConfig.heightPreset ||
                prevConfig.numberRowEnabled != nextConfig.numberRowEnabled
            )
        if (geometryChanged) {
            // Clear stale layout calibration synchronously in BOTH KeyboardService and
            // SwipeEngineHolder/TapWordSuggester BEFORE applyPrefsToViews() so the old layout's
            // profile is never combined with the new physical layout geometry.
            latestTouchCalibration = TouchCalibration.EMPTY
            SwipeEngineHolder.updateTouchCalibration(TouchCalibration.EMPTY, latestTouchGeometry)
        }
        if (prevConfig != null && prevConfig.slideTypingEnabled && !nextConfig.slideTypingEnabled) {
            SwipeEngineHolder.releaseTemplates()
        }
        layoutChangerOpen = prefsStore.layoutChangerOpen
        val prevDisabledReason = currentFieldDisabledReason
        val refreshedPolicy = computeFieldPolicy(currentInputEditorInfo)
        currentFieldPolicy = refreshedPolicy
        currentFieldIsPassword = refreshedPolicy.isPasswordField
        currentFieldIsIncognito = refreshedPolicy.isIncognitoField
        currentFieldDisabledReason = refreshedPolicy.disabledReason
        applyPrefsToViews()
        syncDrawerVisibility()
        renderUtilityBar()
        if (prevDisabledReason != currentFieldDisabledReason) {
            scheduleSuggestionRefresh(delayMs = 0L)
            scheduleAnalyze(delayMs = 0L, force = true)
        }
        if (telemetryDisabledNow) {
            closeTelemetrySession(ic = null, captureFinalText = false, closeReason = "telemetry_disabled")
        } else if (configChanged) {
            // Keep telemetry sessions cleanly isolated whenever layout, geometry, or typing behavior changes.
            closeTelemetrySession(ic = currentInputConnection, closeReason = "config_change")
            openTelemetrySessionIfNeeded(openReason = "config_change")
        }
        if (geometryChanged) {
            refreshTouchCalibrationAsync(force = true)
        }
        renderUi()
    }

    private fun snapshotTelemetryConfig(): TelemetryConfigSnapshot = TelemetryConfigSnapshot(
        qwertyDesign = prefsStore.qwertyDesign,
        heightPreset = prefsStore.heightPreset,
        numberRowEnabled = prefsStore.numberRowEnabled,
        touchAdaptMode = prefsStore.touchAdaptMode,
        slideTypingEnabled = prefsStore.slideTypingEnabled,
        autoCorrectEnabled = prefsStore.autoCorrectEnabled,
        autoCapEnabled = prefsStore.autoCapEnabled,
        hapticsEnabled = prefsStore.hapticsEnabled,
        telemetryEnabled = prefsStore.telemetryEnabled,
    )

    override fun onCreate() {
        super.onCreate()
        prefsStore = PrefsStore(this)
        postureTracker = DevicePostureTracker(this)
        lastAppliedTelemetryConfig = snapshotTelemetryConfig()
        layoutChangerOpen = prefsStore.layoutChangerOpen
        prefsStore.registerChangeListener(prefsChangeListener)
        runCatching {
            com.fuseki.mcpheekeyboard.mcphee.McPheeSpec.load(
                com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeAssetLoader(this),
            )
        }.onFailure { err ->
            Log.e(TAG, "MCPHEE_SPEC_PRELOAD_FAILED err=${err.javaClass.simpleName}", err)
        }
        SwipeEngineHolder.updateLayoutGeometry(KeyboardLayout.computeKeyGeometry(prefsStore.qwertyDesign))
        SwipeEngineHolder.ensureStarted(this)
        HarperGrammarBridge.setScoringFailureListener { code ->
            Log.e(TAG, "HARPER_SCORE_FAILED code=$code")
            serviceScope.launch {
                recordUiTelemetry("grammar_scoring", "score", outcome = "error", errorCode = code)
            }
        }
        voiceController = VoiceDictationController(
            context = this,
            isOrdinaryWord = ::isOrdinaryDictatedWord,
            isContentWithheld = ::isContentWithheld,
            callback = object : VoiceDictationController.Callback {
                override fun onVoiceSessionChanged(snapshot: VoiceSessionSnapshot) {
                    voiceSession = snapshot
                    // Whatever ends a session decides about its stored draft: an insert, or onVoiceEnded.
                    if (snapshot.isActive) saveVoiceDraft(snapshot.persistableDraft)
                    renderStrip()
                }

                override fun onVoiceFinalText(finished: VoiceSessionSnapshot) = commitVoiceDictation(finished)

                override fun onVoiceEnded(ended: VoiceSessionSnapshot, how: VoiceEnd, errorCode: String?) {
                    activeVoiceAnchor = null
                    saveVoiceDraft(null)
                    recordVoiceDictation(ended, outcome = how.code, errorCode = errorCode)
                }

                override fun onVoiceError(errorCode: String, userMessage: String) {
                    recordUiTelemetry("voice_dictation", "error", outcome = "error", errorCode = errorCode)
                    if (errorCode == "VOICE_PERMISSION") {
                        launchMicPermissionRequest()
                    }
                    // An open deck states the error itself, for as long as it lasts.
                    if (voiceDeckMode() != VoiceDeckMode.DECK) showTransientNotice(userMessage)
                }
            },
        )

        serviceScope.launch {
            McPheeRuntimeHolder.state.collectLatest { state ->
                runtimeState = state
                if (state.status == McPheeRuntimeHolder.Status.READY) {
                    refreshDictSummary()
                    scheduleAnalyze(delayMs = 0L)
                } else {
                    renderUi()
                }
            }
        }

        serviceScope.launch {
            SwipeEngineHolder.state.collectLatest { state ->
                if (state.status == SwipeEngineHolder.Status.READY) {
                    SwipeEngineHolder.updatePersonalization(latestTouchCalibration, latestTouchGeometry, latestPersonalModel)
                    refreshTouchCalibrationAsync(force = !latestPersonalModel.isReady)
                    scheduleSuggestionRefresh(delayMs = 0L)
                }
            }
        }

        if (isUserUnlocked()) {
            startUnlockedServices()
        } else {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
                        startUnlockedServices()
                    }
                }
            }
            userUnlockedReceiver = receiver
            ContextCompat.registerReceiver(
                this,
                receiver,
                IntentFilter(Intent.ACTION_USER_UNLOCKED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            // Close race where user unlocks between initial check and receiver registration.
            if (isUserUnlocked()) {
                startUnlockedServices()
            }
        }
    }

    override fun onCreateInputView(): View {
        val toolArea = UnifiedToolAreaView(this).apply {
            listener = this@KeyboardService
        }
        val layoutSwitcher = LayoutSwitcherBarView(this).apply {
            listener = this@KeyboardService
            visibility = View.GONE
        }
        val kb = KeyboardView(this).apply {
            setKeyboardActionListener(this@KeyboardService)
            setLayout(pendingLayout)
            setEnterLabel(pendingEnterLabel)
        }
        val mPanel = McpheePanelView(this).apply {
            listener = this@KeyboardService
            visibility = View.GONE
        }
        val cPanel = ClipboardPanelView(this).apply {
            listener = this@KeyboardService
            visibility = View.GONE
        }

        val density = resources.displayMetrics.density
        val extraBottomClearance = (14 * density).toInt()
        kb.setExtraBottomTouchPaddingPx(extraBottomClearance)

        val contentColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(this@KeyboardService, R.color.keyboard_background))
            addView(toolArea)
            addView(layoutSwitcher)
            addView(kb)
            addView(mPanel)
            addView(cPanel)
        }

        val keyPreviewOverlay = TextView(this).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            isSingleLine = true
            setTextColor(ContextCompat.getColor(this@KeyboardService, R.color.key_text))
            textSize = 24f
            elevation = 4f * density
            visibility = View.INVISIBLE
            background = GradientDrawable().apply {
                setColor(ContextCompat.getColor(this@KeyboardService, R.color.key_popup_background))
                cornerRadius = 8f * density
                setStroke(
                    (1 * density).toInt().coerceAtLeast(1),
                    ContextCompat.getColor(this@KeyboardService, R.color.key_border),
                )
            }
        }
        kb.attachPreviewOverlay(keyPreviewOverlay)

        val root = FrameLayout(this).apply {
            setBackgroundColor(ContextCompat.getColor(this@KeyboardService, R.color.keyboard_background))
            addView(
                contentColumn,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            addView(
                keyPreviewOverlay,
                FrameLayout.LayoutParams((46 * density).toInt(), (52 * density).toInt()),
            )
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(0, 0, 0, navBottom)
            insets
        }

        unifiedToolAreaView = toolArea
        layoutSwitcherBarView = layoutSwitcher
        keyboardView = kb
        mcpheePanelView = mPanel
        clipboardPanelView = cPanel
        rootContainer = root

        applyPrefsToViews()
        refreshTouchCalibrationAsync(force = false)
        applyLightNavigationBar()
        syncDrawerVisibility()
        renderUi()
        return root
    }

    /**
     * The app's connection, wrapped once per connection of the app. Each edit sent through it ticks
     * [fieldEdits], and [editMeter] counts its text for [enteredText].
     */
    override fun getCurrentInputConnection(): InputConnection? {
        val host = super.getCurrentInputConnection() ?: return null
        val target = meteredConnection?.takeIf { it.host === host }
            ?: MeteredInputConnection(host, editMeter).also { meteredConnection = it }
        return countedConnection?.takeIf { it.target === target }
            ?: EditCountingInputConnection(target, fieldEdits).also { countedConnection = it }
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        val newPkg = attribute?.packageName
        val newFieldId = attribute?.fieldId ?: 0
        val newPolicy = computeFieldPolicy(attribute)
        val newIsPassword = newPolicy.isPasswordField
        val newIsIncognito = newPolicy.isIncognitoField
        val newTrainerSpec = TrainerEngine.parsePrivateImeOptions(
            raw = attribute?.privateImeOptions,
            callerPackage = newPkg,
            ownPackage = packageName,
        )
        val fieldChanged = !restarting ||
            newPkg != currentPackageName ||
            newFieldId != currentFieldId ||
            newIsPassword != currentFieldIsPassword ||
            newIsIncognito != currentFieldIsIncognito ||
            newPolicy.contentWithheld != currentFieldPolicy.contentWithheld ||
            newTrainerSpec != activeTrainerSpec
        // The fields of one web page look the same here but for their input type.
        val sameField = !fieldChanged && attribute?.inputType == currentInputType
        endEditSession(sameField)

        if (fieldChanged) {
            // While the app, field and policy are still the ones that the session and the text belong to.
            if (isContentWithheld()) tapStream.forgetWords()
            closeTelemetrySession(ic = null, closeReason = "field_change")
        }
        currentPackageName = newPkg
        currentFieldId = newFieldId
        activeTrainerSpec = newTrainerSpec
        currentProfile = prefsStore.profileForPackage(newPkg)
        currentFieldPolicy = newPolicy
        currentFieldIsPassword = newIsPassword
        currentFieldIsIncognito = newIsIncognito
        currentFieldDisabledReason = newPolicy.disabledReason
        pendingLayout = layoutForEditorInfo(attribute)
        pendingEnterLabel = enterLabelForEditorInfo(attribute)
        lastSelectionStart = attribute?.initialSelStart ?: -1
        lastSelectionEnd = attribute?.initialSelEnd ?: -1
        hasSelection = lastSelectionStart >= 0 && lastSelectionEnd >= 0 && lastSelectionStart != lastSelectionEnd
        editMeter.onInputStart(lastSelectionStart, lastSelectionEnd)
        // Caret at 0 or -1 does not prove the field is empty; wait for a confirmed surrounding read.
        currentFieldLooksEmpty = false
        if (activeVoiceAnchor != null && currentInputConnection !== activeVoiceAnchor?.inputConnection) {
            setAsideVoiceDictation()
        }

        if (fieldChanged) {
            startNewMessage()
            tapSurvivalTracker.resetSession()
            currentFieldSawSensitivePaste = false
            inputGeneration++
            refreshJob?.cancel()
            refreshJob = null
            capsJob?.cancel()
            capsJob = null
            writerReturnJob?.cancel()
            writerReturnJob = null
            composingWord.finish(currentInputConnection)
            invalidateLocalTypingState()
            clearAutoInsertedSpace()
            suppressedReSuggest = null
            setAsideVoiceDictation()
            lastSwipeState = null
            lastAutoCorrectState = null
            lastRevertedAutoCorrect = null
            clearActiveSuggestions(clearNextWords = true)
            activeTapTrace.clear()
            tapStream.enterField("$newPkg/$newFieldId")
            cursorWordContext = null
            clearTransientNotice(render = false)
            resetSelectMode()
            sessionRevertedWords.clear()
            cachedContextWords.clear()
            cachedContextSnapshot = emptySet()
            latestAnalysis = null
            latestBackwardFix = null
            pendingRetroCollision = null
            pendingRetrospectiveSwap = null
            // The editor's caret at the start of a new field predates any edit of the keyboard's there.
            expectedSelPos = if (lastSelectionStart >= 0 && lastSelectionStart == lastSelectionEnd) lastSelectionStart else -1
            latestOriginReport = null
            latestOriginSourceText = null
            latestOriginBaseOffset = 0
            wordChooserAiJob?.cancel()
            wordChooserAiJob = null
            aiJob?.cancel()
            aiJob = null
            lastAiTargetSnapshot = null
            aiUiState = aiUiState.copy(
                runningActionLabel = null,
                resultText = null,
                errorCode = null,
                errorMessage = null,
                disabledWhere = contentWithheldWhere(),
            )
            pngJob?.cancel()
            pngJob = null
            pngUiState = pngUiState.copy(
                runningLabel = null,
                previewFilePath = null,
                errorCode = null,
                errorMessage = null,
                disabledWhere = contentWithheldWhere(),
            )
            resetAnalysisDedupe()
            serviceScope.launch {
                runCatching { McPheeRuntimeHolder.engineOrNull()?.clearSessionRepeats() }
            }
        } else {
            // A restart in the same field may come with new text: results, the analyzed text and the
            // last reading from before it no longer describe the field, even when no edit of the
            // keyboard's came between.
            inputGeneration++
            resetAnalysisDedupe()
            composingWord.finish(currentInputConnection)
            invalidateLocalTypingState()
            readFieldSoon()
        }
        clipboardRepository?.setAutomaticCaptureSuppressed(isSensitiveFieldSession())
        val newInputType = attribute?.inputType ?: 0
        if (!fieldChanged && telemetrySessionOpen) {
            // Typing credit too: presses on either side of the restart may not be next to each other, so
            // the word being typed in this session never counts. With no session open there is none.
            recordKeyTelemetry("input_restart", 0, keyLabel = null, activeWordBefore = null, suggestions = emptyList())
            if (newInputType != currentInputType) {
                // A session records one input type, which tells learning whether the field capitalized words.
                // It is not read once more: the connection may be that of the page's next field by now.
                closeTelemetrySession(ic = null, closeReason = "input_type_change")
            }
        }
        currentInputType = newInputType
        if (fieldChanged) {
            openTelemetrySessionIfNeeded(openReason = "field_start")
        }
        val endedWriterAutoReturn = WriterHandoff.autoReturnGate.onInputStart(
            pending = WriterHandoff.peekPendingReturn(),
            pkg = newPkg,
            fieldId = newFieldId,
            isEditor = (attribute?.inputType ?: InputType.TYPE_NULL) != InputType.TYPE_NULL,
            ownApp = newPkg == packageName,
            sameEditor = !fieldChanged,
        )
        if (endedWriterAutoReturn) {
            recordUiTelemetry("strip_writer_return", "auto_apply", outcome = "aborted", errorCode = "OTHER_EDITOR_FIRST")
        }

        val activeDesign = effectiveQwertyDesign()
        SwipeEngineHolder.updateLayoutGeometry(KeyboardLayout.computeKeyGeometry(activeDesign))
        keyboardView?.let { kb ->
            kb.setQwertyDesign(activeDesign)
            kb.setLayout(pendingLayout)
            kb.setEnterLabel(pendingEnterLabel)
            kb.setSlideTypingEnabled(prefsStore.slideTypingEnabled && !currentFieldIsPassword)
        }
        shiftState.onStartInput(sameField)
        updateShiftDisplay()
        if (sameField) performHeldEnter() else heldEnter = null
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        postureTracker.start(currentDisplayRotation())
        if (!telemetrySessionOpen) {
            openTelemetrySessionIfNeeded(openReason = "view_start")
        }
        readFieldSoon()
        layoutChangerOpen = prefsStore.layoutChangerOpen
        val retiredNotice = prefsStore.pendingRetiredLayoutNotice
        if (retiredNotice != null) {
            prefsStore.pendingRetiredLayoutNotice = null
            layoutChangerOpen = true
            layoutSwitcherBarView?.setCatalogExpanded(true)
            showTransientNotice("Layout '$retiredNotice' was retired; using ${prefsStore.qwertyDesign.shortLabel}")
        }
        telemetryRepository?.problem?.value?.let(::showRecordingProblem)
        applyPrefsToViews()
        refreshTouchCalibrationAsync(force = false)
        applyLightNavigationBar()
        drawerMode = DrawerMode.KEYS
        renderLayoutSwitcher()
        syncDrawerVisibility()
        clipboardRepository?.setAutomaticCaptureSuppressed(isSensitiveFieldSession())
        clipboardRepository?.refreshAvailability()
        if (!isSensitiveFieldSession()) {
            clipboardRepository?.captureCurrentClipboard(currentPackageName)
        }
        inputGeneration++
        refreshJob?.cancel()
        refreshJob = null
        wordChooserJob?.cancel()
        wordChooserJob = null
        wordChooserAiJob?.cancel()
        wordChooserAiJob = null
        wordChooserTarget = null
        wordChooserSourceText = null
        wordChooserBaseOffset = 0
        wordChooserState = McpheePanelView.WordChooserState()
        clearActiveSuggestions()
        activeTapTrace.clear()
        tapStream.clear()
        composingWord.finish(currentInputConnection)
        invalidateLocalTypingState()
        maybeApplyPendingWriterReturn()
        maybeCommitPendingHandwritingPng()
        if (layoutChangerOpen) {
            refreshLayoutStatsAsync()
        }
        renderStrip()
        maybeAutoShiftAsync()
        scheduleSuggestionRefresh(delayMs = 0L)
        scheduleAnalyze(delayMs = 80L)
        // Said once, so only while the strip can show it.
        val stripFree = transientNotice == null && currentFieldDisabledReason == null && !voiceSession.isActive
        if (stripFree && prefsStore.showSuggestionRow) {
            personalKnowledgeStore?.takeNotice()?.let(::showTransientNotice)
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        // Android 10+ grants IME clipboard visibility once the window is shown.
        clipboardRepository?.refreshAvailability()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        val selectionChanged = newSelStart != oldSelStart || newSelEnd != oldSelEnd
        lastSelectionStart = newSelStart
        lastSelectionEnd = newSelEnd
        hasSelection = newSelStart >= 0 && newSelEnd >= 0 && newSelStart != newSelEnd
        editMeter.onReport(newSelStart, newSelEnd, candidatesStart)
        val ownSelection = selectionChanged && ownSelections.consume(newSelStart, newSelEnd)
        selectingAll?.let {
            it.observe(newSelStart, newSelEnd)
            // Typing stops there: the whole field is being selected to be read and replaced.
            if (selectionChanged) recordUnqueuedSelection(newSelStart, newSelEnd)
            return
        }
        readFieldSoon()

        val activeSwipe = lastSwipeState
        if (selectionChanged && activeSwipe != null) {
            val expected = activeSwipe.expectedCaret
            val keep = if (expected != null) {
                newSelStart == expected && newSelEnd == expected
            } else {
                SystemClock.uptimeMillis() <= suppressSwipeClearUntilMs
            }
            if (!keep) {
                lastSwipeState = null
                renderStrip()
            }
        }
        val nowMs = SystemClock.uptimeMillis()
        val activeAuto = lastAutoCorrectState
        if (selectionChanged && activeAuto != null) {
            val updatedAnchor = activeAuto.anchor.onSelectionUpdate(newSelStart, newSelEnd, nowMs)
            if (updatedAnchor == null) {
                lastAutoCorrectState = null
                renderStrip()
            } else if (updatedAnchor !== activeAuto.anchor) {
                lastAutoCorrectState = activeAuto.copy(anchor = updatedAnchor)
            }
        }
        val activeAutoSpace = autoInsertedSpaceAnchor
        if (selectionChanged && activeAutoSpace != null) {
            autoInsertedSpaceAnchor = activeAutoSpace.onSelectionUpdate(newSelStart, newSelEnd, nowMs)
        }
        val voiceAnchor = activeVoiceAnchor
        if (selectionChanged && voiceAnchor != null) {
            val newLo = minOf(newSelStart, newSelEnd)
            val newHi = maxOf(newSelStart, newSelEnd)
            val matchesAnchor = newLo == voiceAnchor.target.selStart && newHi == voiceAnchor.target.selEnd
            if (!matchesAnchor) {
                val wasListening = voiceSession.isCapturing
                setAsideVoiceDictation()
                if (wasListening) showTransientNotice("Voice stopped: cursor moved")
            }
        }
        if (ownSelection) {
            // A selection the keyboard's own move set, as far as coordinates tell: a user's selection at the
            // same place reads the same, so typing credit still treats it as a doubt.
            recordKeyTelemetry("own_move_selection", 0, keyLabel = null, activeWordBefore = null, suggestions = emptyList())
            refreshJob?.cancel()
            refreshJob = null
            inputGeneration++
            clearActiveSuggestions(clearNextWords = hasSelection)
            activeTapTrace.clear()
            tapStream.clear()
            invalidateLocalTypingState()
            renderStrip()
            scheduleSuggestionRefresh(delayMs = 0L)
            return
        }
        if (selectionChanged) {
            // Absorb expected host-app selection echoes from our own local keystrokes so typing never restarts the suggestions.
            if (localTypingSynced && newSelStart == newSelEnd && consumeExpectedSelectionEcho(newSelStart)) {
                composingWord.observeEditorCandidates(
                    candidatesStart = candidatesStart,
                    candidatesEnd = candidatesEnd,
                    noPendingEchoes = pendingExpectedSelections.isEmpty,
                )
                return
            }
            recordUnqueuedSelection(newSelStart, newSelEnd)
            composingWord.finish(currentInputConnection)
            refreshJob?.cancel()
            refreshJob = null
            inputGeneration++
            feedbackLatency.onInput(SystemClock.uptimeMillis())
            advanceWordBoundary()
            clearActiveSuggestions(clearNextWords = true)
            activeTapTrace.clear()
            tapStream.clear()
            // The caret stays unknown until a field read: a report may be the late echo of an edit made
            // before one of the keyboard's own that it did not track, so it may already be stale.
            invalidateLocalTypingState()
            renderStrip()
            scheduleSuggestionRefresh(REFRESH_DEBOUNCE_MS)
            scheduleAnalyze(delayMs = ANALYZE_DEBOUNCE_MS)
        } else {
            composingWord.observeEditorCandidates(
                candidatesStart = candidatesStart,
                candidatesEnd = candidatesEnd,
                noPendingEchoes = pendingExpectedSelections.isEmpty,
            )
        }
    }

    private fun expectOwnSelection(start: Int, end: Int) =
        ownSelections.expect(start, end, current = lastSelectionStart to lastSelectionEnd)

    /**
     * Records a selection the keyboard did not queue as its own: a paste, a tap in the text, the app's own
     * edit, or an echo of the keyboard's own edit that it did not queue, as when it does not know the
     * field or the echo comes after its last field read. The cause is unknown here; the record says
     * whether the keyboard knew the field and, if so, whether the editor's caret is the one it knew, as a
     * late echo's is.
     */
    private fun recordUnqueuedSelection(newSelStart: Int, newSelEnd: Int) {
        val selectionEvent = when {
            !localTypingSynced -> "unsynced_selection"
            newSelStart == newSelEnd && newSelStart == expectedSelPos -> "selection_at_known_caret"
            else -> "unexpected_selection"
        }
        recordKeyTelemetry(selectionEvent, 0, keyLabel = null, activeWordBefore = null, suggestions = emptyList())
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::postureTracker.isInitialized) {
            postureTracker.updateSurfaceRotation(currentDisplayRotation())
        }
        if (telemetrySessionOpen) {
            closeTelemetrySession(currentInputConnection, closeReason = "config_change")
            openTelemetrySessionIfNeeded(openReason = "config_change")
        }
    }

    override fun onFinishInput() {
        composingWord.resetLocalOnly()
        heldEnter = null
        endEditSession()
        super.onFinishInput()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        composingWord.finish(currentInputConnection)
        heldEnter = null
        endEditSession(sameField = !finishingInput)
        if (::postureTracker.isInitialized) {
            postureTracker.stop()
        }
        if (currentFieldIsPassword || currentFieldIsIncognito) {
            clipboardRepository?.markCurrentClipboardSuppressed()
        }
        closeTelemetrySession(currentInputConnection, closeReason = "view_finish")
        setAsideVoiceDictation()
        keyboardView?.dismissPopups()
        activeTapTrace.clear()
        invalidateLocalTypingState()
        analyzeJob?.cancel()
        refreshJob?.cancel()
        refreshJob = null
        wordChooserJob?.cancel()
        wordChooserJob = null
        wordChooserAiJob?.cancel()
        wordChooserAiJob = null
        wordChooserTarget = null
        wordChooserSourceText = null
        wordChooserBaseOffset = 0
        wordChooserState = McpheePanelView.WordChooserState()
        capsJob?.cancel()
        capsJob = null
        writerReturnJob?.cancel()
        writerReturnJob = null
        inputGeneration++
        clearTransientNotice(render = false)
        resetSelectMode()
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        if (::prefsStore.isInitialized) {
            prefsStore.unregisterChangeListener(prefsChangeListener)
        }
        if (::postureTracker.isInitialized) {
            postureTracker.stop()
        }
        activeVoiceAnchor = null
        voiceController?.destroy()
        voiceController = null
        HarperGrammarBridge.setScoringFailureListener(null)
        closeTelemetrySession(ic = null, closeReason = "service_destroy")
        unregisterUserUnlockedReceiver()
        endEditSession()
        transientNoticeJob?.cancel()
        transientNoticeJob = null
        analyzeJob?.cancel()
        refreshJob?.cancel()
        capsJob?.cancel()
        writerReturnJob?.cancel()
        writerLaunchJob?.cancel()
        touchCalibrationJob?.cancel()
        aiJob?.cancel()
        pngJob?.cancel()
        serviceScope.cancel()
        icReadDispatcher.close()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            keyboardView?.releaseCachedBitmap()
            SwipeEngineHolder.releaseTemplates()
        }
    }

    private fun isUserUnlocked(): Boolean =
        getSystemService(UserManager::class.java)?.isUserUnlocked ?: false

    private fun currentDisplayRotation(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { display?.rotation }.getOrNull() ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            runCatching { getSystemService(WindowManager::class.java)?.defaultDisplay?.rotation }
                .getOrNull() ?: Surface.ROTATION_0
        }
    }

    private fun isSensitiveFieldSession(): Boolean =
        currentFieldIsPassword || currentFieldIsIncognito || currentFieldSawSensitivePaste

    /** Where this field keeps its text out of storage, learning and AI requests; null when it does not. */
    private fun contentWithheldWhere(): String? = currentFieldPolicy.contentWithheld?.where
        ?: ContentWithheld.NO_LEARNING.where.takeIf { currentFieldSawSensitivePaste }

    private fun isContentWithheld(): Boolean = contentWithheldWhere() != null

    private fun markSensitivePasteForCurrentField(reason: String = "sensitive_paste") {
        currentFieldSawSensitivePaste = true
        discardUndo()
        lastAutoCorrectState = null
        setAsideVoiceDictation()
        if (voiceSession.hasAnyText) showTransientNotice("Dictation kept, hidden in this field")
        clipboardRepository?.setAutomaticCaptureSuppressed(true)
        aiJob?.cancel()
        aiJob = null
        wordChooserAiJob?.cancel()
        wordChooserAiJob = null
        wordChooserTarget = null
        wordChooserState = McpheePanelView.WordChooserState()
        aiUiState = aiUiState.copy(
            disabledWhere = contentWithheldWhere(),
            runningActionLabel = null,
            resultText = null,
            resultActionLabel = null,
        )
        pngJob?.cancel()
        pngJob = null
        pngUiState = pngUiState.copy(
            disabledWhere = contentWithheldWhere(),
            runningLabel = null,
            previewFilePath = null,
        )
        closeTelemetrySession(ic = null, captureFinalText = false, closeReason = reason)
    }

    private fun showRecordingProblem(problem: RecordingProblem) {
        if (prefsStore.telemetryEnabled) showTransientNotice(problem.notice)
    }

    private fun shouldRecordTelemetry(): Boolean =
        isUserUnlocked() &&
            !isContentWithheld() &&
            prefsStore.telemetryEnabled &&
            telemetryRepository != null

    private fun advanceWordBoundary() {
        tapSurvivalTracker.clearActiveWord()
        currentWordSeq++
    }

    private fun applyTapSurvival(update: TapSurvivalTracker.SurvivalUpdate) {
        if (update.isEmpty || !shouldRecordTelemetry() || !telemetrySessionOpen) return
        val token = telemetrySessionToken
        if (update.keptTokens.isNotEmpty()) {
            telemetryRepository?.markTapTokensOutcome(token, update.keptTokens, survived = true)
        }
        if (update.failedTokens.isNotEmpty()) {
            telemetryRepository?.markTapTokensOutcome(token, update.failedTokens, survived = false)
        }
    }

    /**
     * What the field shows now. [proveWhole] asks the app more, to know that nothing is hidden.
     * [asked] is what the keyboard had sent when the read was asked for.
     */
    private fun readField(
        ic: InputConnection,
        appPackage: String? = currentPackageName,
        proveWhole: Boolean = false,
        asked: EditMeter.Mark = editMeter.mark,
    ): FieldReading? {
        val extracted = readExtractedText(ic) ?: return null
        val raw = extracted.text?.toString() ?: return null
        val answered = editMeter.mark
        val window = EditorWindow(raw, extracted.startOffset, extracted.selectionStart, extracted.selectionEnd)
        val whole = proveWhole && runCatching { InputBufferBorder(ic, appPackage).complete(window) }.getOrNull() != null
        return FieldReading(
            text = InputBufferBorder.scrub(raw, appPackage),
            offset = window.offset,
            selectionStart = window.start,
            selectionEnd = window.end,
            whole = whole,
            asked = asked,
            answered = answered,
        )
    }

    /** [readField] where the next step cannot wait. A read under way was asked earlier and must not follow it. */
    private fun readFieldNow(ic: InputConnection): FieldReading? {
        fieldReadJob?.cancel()
        return readField(ic)
    }

    /**
     * Reads the field off the UI thread, for [enteredText]. A request during a read is answered by
     * one more read after it, so a slow app is asked no faster than it answers.
     */
    private fun readFieldSoon() {
        fieldReadWanted = true
        if (fieldReadJob?.isActive == true) return
        fieldReadJob = serviceScope.launch {
            while (fieldReadWanted) {
                fieldReadWanted = false
                if (!telemetrySessionOpen || !shouldRecordTelemetry()) return@launch
                val ic = currentInputConnection ?: return@launch
                val session = enteredText
                val appPackage = currentPackageName
                val asked = editMeter.mark
                val reading = withContext(icReadDispatcher) { readField(ic, appPackage, proveWhole = !session.begun, asked) }
                if (reading != null && session === enteredText) observeField(reading)
            }
        }
    }

    /** Takes in what the field shows. A message that left it through the app is kept as a draft row. */
    private fun observeField(reading: FieldReading) {
        // A private clip may have been pasted since the read began.
        if (!shouldRecordTelemetry()) return
        val left = enteredText.observe(reading)
        if (messageIdentity.onFieldTextObserved(reading.text)) {
            // Enter sent the text that was there, and wrote its row then.
            lastRecordedRevisionKey = null
        } else if (left != null && activeTrainerSpec == null) {
            telemetryRepository?.recordDraftCommit(
                sessionToken = telemetrySessionToken,
                tsMs = System.currentTimeMillis(),
                appPackage = currentPackageName,
                trigger = "app_cleared",
                text = left,
                issueCount = issueCountOf(left),
                messageId = currentMessageId,
                outcome = null,
            )
            startNewMessage()
        }
    }

    /** The shown analysis' issue count, when [text] is what was analyzed. */
    private fun issueCountOf(text: String?): Int? =
        latestAnalysis?.counts?.total?.takeIf { text != null && text == lastAnalyzedText }

    /** A field whose content is withheld gets its session row and nothing else ([shouldRecordTelemetry]). */
    private fun openTelemetrySessionIfNeeded(openReason: String = "lazy") {
        // The session a private clip was pasted into has ended; its field is recorded no further.
        if (!isUserUnlocked() || !prefsStore.telemetryEnabled || currentFieldSawSensitivePaste) return
        val repo = telemetryRepository ?: return
        telemetrySessionOpen = true
        currentWordSeq = 1
        tapSurvivalTracker.resetSession()
        // Opened by a key, the session begins after an edit: what was there before is not known.
        enteredText = EnteredText(startedAt = if (openReason == "lazy") EditMeter.Mark() else editMeter.mark)
        val kbW = keyboardView?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val kbH = keyboardView?.height?.takeIf { it > 0 } ?: keyboardView?.currentKeyboardHeightPx()
        val orient = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            "landscape"
        } else {
            "portrait"
        }
        val posture = if (::postureTracker.isInitialized) postureTracker.currentPosture() else DevicePostureTracker.PostureSnapshot()
        val activeDesign = effectiveQwertyDesign()
        telemetrySessionDesign = activeDesign.id
        val sessionOrigin = when {
            activeTrainerSpec != null -> TelemetryStore.SESSION_ORIGIN_TRAINER
            currentPackageName == packageName -> TelemetryStore.SESSION_ORIGIN_PLAYGROUND
            else -> TelemetryStore.SESSION_ORIGIN_ORGANIC
        }
        telemetrySessionToken = repo.beginSession(
            startedAtMs = System.currentTimeMillis(),
            appPackage = currentPackageName,
            fieldId = currentFieldId,
            inputType = currentInputType,
            profile = currentProfile,
            versionCode = BuildConfig.VERSION_CODE,
            gitRef = BuildConfig.GIT_REF,
            heightPreset = prefsStore.heightPreset.id,
            qwertyDesign = activeDesign.id,
            touchAdaptMode = if (activeTrainerSpec?.freezeCalibration == true) PrefsStore.TouchAdaptMode.OFF.id else prefsStore.touchAdaptMode.id,
            numberRow = prefsStore.numberRowEnabled,
            slideEnabled = prefsStore.slideTypingEnabled && activeDesign.supportsQwertySwipe,
            autoCorrectEnabled = prefsStore.autoCorrectEnabled,
            autoCapEnabled = prefsStore.autoCapEnabled,
            kbWidthPx = kbW,
            kbHeightPx = kbH,
            orientation = orient,
            messageId = currentMessageId,
            hapticsEnabled = prefsStore.hapticsEnabled,
            calibrationReady = latestTouchCalibration.isReady,
            calibrationSamples = latestTouchCalibration.totalSamples,
            pitchDeg = posture.pitchDeg,
            rollDeg = posture.rollDeg,
            rotationDeg = posture.rotationDeg ?: DevicePostureTracker.surfaceRotationToDegrees(currentDisplayRotation()),
            openReason = openReason,
            sessionOrigin = sessionOrigin,
            trainingRunId = activeTrainerSpec?.runId,
            contentWithheld = currentFieldPolicy.contentWithheld,
        )
        if (isInputViewShown) readFieldSoon()
    }

    private fun closeTelemetrySession(
        ic: InputConnection?,
        captureFinalText: Boolean = true,
        closeReason: String = "close",
    ) {
        feedbackLatency.onSessionClosed()
        if (!telemetrySessionOpen) return
        val allowCapture = captureFinalText && shouldRecordTelemetry()
        val readingIsCurrent = fieldReadJob?.isActive != true && enteredText.isCurrent(editMeter.mark)
        if (allowCapture && ic != null && !readingIsCurrent) readFieldNow(ic)?.let(::observeField)
        val closingToken = telemetrySessionToken
        telemetrySessionOpen = false
        telemetrySessionToken = 0L
        val session = enteredText
        enteredText = EnteredText(editMeter.mark)
        val repo = telemetryRepository ?: return
        val entry = when {
            currentFieldPolicy.contentWithheld != null -> null
            allowCapture -> session.end(editMeter.mark)
            else -> SessionEntry.unknown(closeReason)
        }
        val liveText = if (allowCapture) session.text else null
        // In a field the app has emptied, the last message it took is what the user saw last.
        val finalText = if (allowCapture && liveText.isNullOrBlank()) session.lastMessage ?: liveText else liveText
        val nowMs = System.currentTimeMillis()
        val nowMonoMs = SystemClock.uptimeMillis()
        // Text still in the field was not sent; a message that left it has its own row already.
        if (!liveText.isNullOrBlank()) {
            repo.recordDraftCommit(
                sessionToken = closingToken,
                tsMs = nowMs,
                appPackage = currentPackageName,
                trigger = "session_close_unsent",
                text = liveText,
                issueCount = issueCountOf(liveText),
                messageId = currentMessageId,
                outcome = null,
            )
            repo.recordMessageRevision(
                sessionToken = closingToken,
                messageId = currentMessageId,
                tsMs = nowMs,
                eventMonoMs = nowMonoMs,
                reason = "session_close",
                caretStart = lastSelectionStart.takeIf { it >= 0 },
                caretEnd = lastSelectionEnd.takeIf { it >= 0 },
                text = liveText,
                issueCount = issueCountOf(liveText),
                shadowDiverged = null,
                qwertyDesign = telemetrySessionDesign,
            )
        }
        if (
            prefsStore.writingArchiveEnabled &&
            !finalText.isNullOrBlank() &&
            // A text the user only looked at is not the user's writing.
            entry?.text != "" &&
            activeTrainerSpec == null &&
            currentPackageName != packageName
        ) {
            val archivedText = finalText
            val archivedPkg = currentPackageName
            serviceScope.launch(Dispatchers.IO) {
                runCatching {
                    WritingArchiveStore.getInstance(this@KeyboardService)
                        .archiveImeTextIfNew(archivedText, archivedPkg)
                }.onFailure { err ->
                    Log.w(TAG, "WRITING_ARCHIVE_IME_FAILED err=${err.javaClass.simpleName}")
                }
            }
        }
        repo.finishSession(
            sessionToken = closingToken,
            endedAtMs = nowMs,
            finalText = finalText,
            finalIssueCount = finalText?.takeIf { it.isNotBlank() }?.let(::issueCountOf),
            entry = entry,
            closeReason = closeReason,
            endMonoMs = nowMonoMs,
        )
        if (layoutChangerOpen) {
            refreshLayoutStatsAsync()
        }
    }

    private fun recordKeyTelemetry(
        eventType: String,
        keyCode: Int,
        keyLabel: String?,
        canonicalTap: SwipePoint? = null,
        activeWordBefore: String? = activeWord,
        prevWord: String? = null,
        suggestions: List<String> = activeSuggestions.map { it.word },
        swipePoints: List<SwipePoint>? = null,
        swipePointTimesMs: List<Long>? = null,
        tapMetrics: KeyboardView.KeyTapMetrics? = null,
        wordSeq: Int? = currentWordSeq,
        operationId: String? = null,
        tapToken: Int? = null,
        cancelReason: String? = null,
        cancelTargetCode: Int? = null,
    ) {
        if (!shouldRecordTelemetry()) return
        if (!telemetrySessionOpen) openTelemetrySessionIfNeeded()
        val posture = if (::postureTracker.isInitialized) postureTracker.currentPosture() else DevicePostureTracker.PostureSnapshot()
        val nowMono = tapMetrics?.eventMonoMs ?: SystemClock.uptimeMillis()
        telemetryRepository?.recordKeyEvent(
            sessionToken = telemetrySessionToken,
            tsMs = System.currentTimeMillis(),
            eventMonoMs = nowMono,
            eventType = eventType,
            keyCode = keyCode,
            keyLabel = keyLabel,
            canonicalTap = canonicalTap,
            shiftMode = shiftState.mode.name,
            layout = keyboardView?.currentLayout?.name,
            activeWordBefore = activeWordBefore,
            prevWord = prevWord,
            suggestions = suggestions,
            swipePoints = swipePoints,
            swipePointTimesMs = swipePointTimesMs,
            downTsMs = tapMetrics?.downTsMs,
            upTsMs = tapMetrics?.upTsMs,
            durationMs = tapMetrics?.durationMs,
            downX = tapMetrics?.downX,
            downY = tapMetrics?.downY,
            upX = tapMetrics?.upX,
            upY = tapMetrics?.upY,
            qwertyDesign = effectiveQwertyDesign().id,
            heightPreset = prefsStore.heightPreset.id,
            touchAdaptMode = prefsStore.touchAdaptMode.id,
            numberRow = prefsStore.numberRowEnabled,
            keyRow = tapMetrics?.keyRow,
            keyCol = tapMetrics?.keyCol,
            keyCenterX = tapMetrics?.keyCenterX,
            keyCenterY = tapMetrics?.keyCenterY,
            keyWidthPx = tapMetrics?.keyWidthPx,
            keyHeightPx = tapMetrics?.keyHeightPx,
            mergedChars = tapMetrics?.mergedChars,
            kbWidthPx = tapMetrics?.kbWidthPx ?: keyboardView?.width?.takeIf { it > 0 },
            kbHeightPx = tapMetrics?.kbHeightPx ?: keyboardView?.height?.takeIf { it > 0 },
            wordSeq = wordSeq,
            operationId = operationId,
            gestureId = tapMetrics?.gestureId,
            pointerId = tapMetrics?.pointerId,
            repeatIndex = tapMetrics?.repeatIndex,
            rolloverRelease = tapMetrics?.rolloverRelease,
            touchAngleRad = tapMetrics?.touchAngleRad,
            touchMajorPx = tapMetrics?.touchMajorPx,
            touchMinorPx = tapMetrics?.touchMinorPx,
            touchPressure = tapMetrics?.touchPressure,
            pitchDeg = posture.pitchDeg,
            rollDeg = posture.rollDeg,
            rotationDeg = posture.rotationDeg,
            adaptedActive = tapMetrics?.adaptedActive,
            layerBefore = tapMetrics?.layerBefore,
            tapToken = tapToken,
            cancelReason = cancelReason,
            cancelTargetCode = cancelTargetCode,
            geometryId = tapMetrics?.geometryId,
            keyChanged = tapMetrics?.keyChanged,
        )
    }

    private fun recordCorrectionTelemetry(
        kind: String,
        beforeWord: String?,
        afterWord: String?,
        contextBefore: String? = null,
        contextAfter: String? = null,
        offered: List<String> = emptyList(),
        chosenRank: Int? = null,
        latencyMs: Long? = null,
        operationId: String? = null,
        targetOperationId: String? = null,
        outcome: String = "applied",
        errorCode: String? = null,
    ) {
        if (!shouldRecordTelemetry()) return
        if (!telemetrySessionOpen) openTelemetrySessionIfNeeded()
        telemetryRepository?.recordCorrectionEvent(
            sessionToken = telemetrySessionToken,
            tsMs = System.currentTimeMillis(),
            eventMonoMs = SystemClock.uptimeMillis(),
            messageId = currentMessageId,
            kind = kind,
            beforeWord = beforeWord,
            afterWord = afterWord,
            contextBefore = contextBefore,
            contextAfter = contextAfter,
            offered = offered,
            chosenRank = chosenRank,
            latencyMs = latencyMs,
            operationId = operationId,
            targetOperationId = targetOperationId,
            outcome = outcome,
            errorCode = errorCode,
            qwertyDesign = effectiveQwertyDesign().id,
            heightPreset = prefsStore.heightPreset.id,
            touchAdaptMode = prefsStore.touchAdaptMode.id,
            numberRow = prefsStore.numberRowEnabled,
        )
    }

    /**
     * @param proseSummary words from the field (fixes, dictionary words, synonyms): stored only
     *   inside an open telemetry session
     * @param settingSummary keyboard setting identifiers or counts, never field text: always stored
     */
    private fun recordUiTelemetry(
        controlId: String,
        action: String,
        proseSummary: String? = null,
        settingSummary: String? = null,
        outcome: String = "applied",
        errorCode: String? = null,
        operationId: String? = null,
        targetOperationId: String? = null,
        includeActiveWord: Boolean = true,
    ) {
        if (!shouldRecordTelemetry()) return
        val sessionToken = telemetrySessionToken.takeIf { telemetrySessionOpen && it > 0L }
        telemetryRepository?.recordUiEvent(
            sessionToken = sessionToken,
            tsMs = System.currentTimeMillis(),
            eventMonoMs = SystemClock.uptimeMillis(),
            messageId = currentMessageId,
            controlId = controlId,
            action = action,
            drawerMode = drawerMode.name,
            proseSummary = proseSummary,
            settingSummary = settingSummary,
            issueCount = latestAnalysis?.counts?.total,
            activeWord = if (includeActiveWord) activeWord else null,
            outcome = outcome,
            errorCode = errorCode,
            operationId = operationId,
            targetOperationId = targetOperationId,
            qwertyDesign = prefsStore.qwertyDesign.id,
        )
    }

    private fun startNewMessage() {
        messageIdentity.startNew()
        lastRecordedRevisionKey = null
    }

    private fun recordMessageRevisionIfChanged(
        reason: String,
        text: String,
        caretStart: Int?,
        caretEnd: Int?,
        issueCount: Int?,
        shadowDiverged: Boolean? = null,
    ) {
        if (!shouldRecordTelemetry()) return
        if (!telemetrySessionOpen) openTelemetrySessionIfNeeded()
        val scrubbed = InputBufferBorder.scrub(text, currentPackageName)
        if (scrubbed.isBlank() && reason == "analyze") return
        val dedupeKey = "$currentMessageId|$reason|${caretStart ?: -1}|${caretEnd ?: -1}|${scrubbed.hashCode()}|${scrubbed.length}"
        if (dedupeKey == lastRecordedRevisionKey) return
        lastRecordedRevisionKey = dedupeKey
        telemetryRepository?.recordMessageRevision(
            sessionToken = telemetrySessionToken,
            messageId = currentMessageId,
            tsMs = System.currentTimeMillis(),
            eventMonoMs = SystemClock.uptimeMillis(),
            reason = reason,
            caretStart = caretStart,
            caretEnd = caretEnd,
            text = scrubbed,
            issueCount = issueCount,
            shadowDiverged = shadowDiverged,
            qwertyDesign = prefsStore.qwertyDesign.id,
        )
    }

    override fun onFeedbackRendered(snapshot: UnifiedToolAreaView.RenderedFeedbackSnapshot) {
        feedbackLatency.onRendered(snapshot.renderedMonoMs)
        if (!shouldRecordTelemetry()) return
        if (!telemetrySessionOpen) openTelemetrySessionIfNeeded()
        val triggerMs = feedbackLatency.triggerFor(snapshot.renderedMonoMs)
        val computedMs = feedbackLatency.computedFor(snapshot.renderedMonoMs, triggerMs)
        telemetryRepository?.recordFeedbackImpression(
            sessionToken = telemetrySessionToken,
            messageId = currentMessageId,
            tsMs = System.currentTimeMillis(),
            inputGeneration = snapshot.inputGeneration,
            triggerMonoMs = triggerMs,
            computedMonoMs = computedMs,
            renderedMonoMs = snapshot.renderedMonoMs,
            qwertyDesign = prefsStore.qwertyDesign.id,
            activeWord = snapshot.activeWord,
            visibleLowerChips = snapshot.visibleLowerChips,
            allLowerChips = snapshot.allLowerChips,
            visibleUpperChips = snapshot.visibleUpperChips,
            issueCount = snapshot.issueCount,
            lowerViewportPx = snapshot.lowerViewportPx,
        )
    }

    private fun startUnlockedServices() {
        unregisterUserUnlockedReceiver()
        if (unlockedServicesStarted) return
        unlockedServicesStarted = true

        val recording = TelemetryRepository.getInstance(this)
        telemetryRepository = recording
        serviceScope.launch { recording.problems.collect { showRecordingProblem(it) } }
        // Before any typing: a draft older builds left in device-protected storage moves out now.
        voiceDraftStore.adoptLegacyDraft(prefsStore)
        SwipeEngineHolder.subscribePersonalKnowledgeIfUnlocked(this)
        val pkStore = PersonalKnowledgeStore.getInstance(this)
        personalKnowledgeStore = pkStore
        latestPersonalKnowledge = pkStore.snapshot()
        latestDictSummary = dictSummaryFromKnowledge(latestPersonalKnowledge)
        serviceScope.launch {
            pkStore.state.collectLatest { snap ->
                val previous = latestPersonalKnowledge
                latestPersonalKnowledge = snap
                latestDictSummary = dictSummaryFromKnowledge(snap)
                resetAnalysisDedupe()
                scheduleSuggestionRefresh(delayMs = 0L)
                renderUi()
                // The model counts a word's uses only while the word is known, so a new word, name or
                // import of counts rebuilds it from this revision.
                if (
                    snap.customWords != previous.customWords ||
                    snap.contactNames != previous.contactNames ||
                    snap.ignoredWords != previous.ignoredWords ||
                    snap.typedCounts != previous.typedCounts
                ) {
                    refreshTouchCalibrationAsync(force = true)
                }
            }
        }
        llmConfigStore = LlmConfigStore(this)
        val repo = ClipboardRepository.getInstance(this)
        repo.setAutomaticCaptureSuppressed(isSensitiveFieldSession())
        clipboardRepository = repo
        serviceScope.launch {
            repo.hasPrimaryClip.collectLatest {
                hasPrimaryClip = it
                renderUtilityBar()
            }
        }
        serviceScope.launch {
            repo.recentClips.collectLatest { clips ->
                recentClips = clips
                clipboardPanelView?.updateClips(clips)
            }
        }
        refreshLayoutStatsAsync()
        serviceScope.launch {
            repo.phrases.collectLatest { phrases ->
                savedPhrases = phrases
                clipboardPanelView?.updatePhrases(phrases)
                renderStrip()
            }
        }

        McPheeRuntimeHolder.ensureStarted(this, prefsStore.defaultProfile)
        val unlockedPolicy = computeFieldPolicy(currentInputEditorInfo)
        currentFieldPolicy = unlockedPolicy
        currentFieldIsPassword = unlockedPolicy.isPasswordField
        currentFieldIsIncognito = unlockedPolicy.isIncognitoField
        currentFieldDisabledReason = unlockedPolicy.disabledReason
        reloadLlmConfig()
        openTelemetrySessionIfNeeded()
        refreshTouchCalibrationAsync(force = true)
        renderUi()
    }

    private fun dictSummaryFromKnowledge(snap: PersonalKnowledgeSnapshot): McPheeDictSummary =
        McPheeDictSummary(
            customWords = snap.customWords.values.sortedWith(String.CASE_INSENSITIVE_ORDER),
            ignoredWords = snap.ignoredWords.sorted(),
            notRareWords = snap.notRareWords.sorted(),
            personalTypos = LinkedHashMap(snap.personalTypos),
            repeatExemptWords = snap.repeatExemptWords.sorted(),
        )

    private fun unregisterUserUnlockedReceiver() {
        val receiver = userUnlockedReceiver ?: return
        userUnlockedReceiver = null
        runCatching { unregisterReceiver(receiver) }
    }

    // ---- KeyboardView.KeyboardActionListener ----

    override fun onKeyPress(
        keyCode: Int,
        keyLabel: String,
        canonicalTap: SwipePoint?,
        tapMetrics: KeyboardView.KeyTapMetrics?,
    ) {
        val ic = currentInputConnection ?: return
        publishTrainerKey(
            keyCode,
            text = if (keyCode == KeyCode.SPACE) " " else if (keyCode > 0) keyLabel else "",
            tapMetrics,
        )
        setAsideVoiceDictation()
        val isNonMutatingUiKey = keyCode == KeyCode.SHIFT ||
            keyCode == KeyCode.SYMBOLS ||
            keyCode == KeyCode.LETTERS ||
            keyCode == KeyCode.NAV ||
            keyCode == KeyCode.SELECT_TOGGLE ||
            keyCode == KeyCode.COPY
        if (!isNonMutatingUiKey) {
            inputGeneration++
            feedbackLatency.onInput(tapMetrics?.downTsMs ?: SystemClock.uptimeMillis())
        }
        if (handleNavKey(ic, keyCode, canonicalTap, tapMetrics)) return
        when (keyCode) {
            KeyCode.DELETE -> {
                clearAutoInsertedSpace()
                suppressedReSuggest = null
                handleDelete(ic, canonicalTap, tapMetrics)
            }
            KeyCode.FORWARD_DELETE -> {
                clearAutoInsertedSpace()
                suppressedReSuggest = null
                handleForwardDelete(ic, canonicalTap, tapMetrics)
            }
            KeyCode.ENTER -> {
                clearAutoInsertedSpace()
                suppressedReSuggest = null
                val info = currentInputEditorInfo
                handleBoundaryCommit(ic, enterOf(info), canonicalTap, tapMetrics)
            }
            KeyCode.SPACE -> {
                suppressedReSuggest = null
                if (tryAbsorbRedundantAutoSpace(ic, canonicalTap, tapMetrics)) {
                    return
                }
                clearAutoInsertedSpace()
                handleBoundaryCommit(ic, WordEnd.Typed(" "), canonicalTap, tapMetrics)
            }
            KeyCode.SHIFT -> {
                shiftState.onShiftTap(System.currentTimeMillis())
                updateShiftDisplay()
                readShiftTapCaretAsync(ic)
                recordKeyTelemetry(
                    eventType = "modifier",
                    keyCode = KeyCode.SHIFT,
                    keyLabel = shiftState.mode.name,
                    canonicalTap = canonicalTap,
                    tapMetrics = tapMetrics,
                )
            }
            KeyCode.SYMBOLS -> {
                toggleSymbolsLayout()
                recordKeyTelemetry(
                    eventType = "modifier",
                    keyCode = KeyCode.SYMBOLS,
                    keyLabel = keyboardView?.currentLayout?.name ?: "SYMBOLS",
                    canonicalTap = canonicalTap,
                    tapMetrics = tapMetrics,
                )
            }
            KeyCode.LETTERS -> {
                resetSelectMode()
                keyboardView?.setLayout(KeyboardLayout.QWERTY)
                renderUtilityBar()
                recordKeyTelemetry(
                    eventType = "modifier",
                    keyCode = KeyCode.LETTERS,
                    keyLabel = "QWERTY",
                    canonicalTap = canonicalTap,
                    tapMetrics = tapMetrics,
                )
            }
            else -> {
                suppressedReSuggest = null
                val text = if (shiftState.isUpperCase && keyLabel.length == 1 && keyLabel[0].isLetter()) {
                    keyLabel.uppercase()
                } else {
                    keyLabel
                }
                val inSymbolsLayout = keyboardView?.currentLayout.let {
                    it == KeyboardLayout.SYMBOLS_1 || it == KeyboardLayout.SYMBOLS_2
                }
                val charBeforeSymbolCommit = if (inSymbolsLayout) {
                    if (localTypingSynced) localShadow.lastChar
                    else runCatching { ic.getTextBeforeCursor(1, 0)?.toString()?.lastOrNull() }.getOrNull()
                } else {
                    null
                }
                if (tryCommitPunctuationWithAutoSpaceRetract(ic, text, keyCode, canonicalTap, tapMetrics)) {
                    maybeAutoReturnFromSymbols(text, charBeforeSymbolCommit)
                    return
                }
                clearAutoInsertedSpace()
                if (text.length == 1 && text[0] in AUTO_CORRECT_PUNCTUATION) {
                    shiftState.onCharacterCommitted()
                    handleBoundaryCommit(ic, WordEnd.Typed(text), canonicalTap, tapMetrics)
                    return
                }
                lastAutoCorrectState = null
                val activeBefore = activeWord
                val suggsBefore = if (shouldRecordTelemetry()) activeSuggestions.map { it.word } else emptyList()
                val isWordCharTap = text.length == 1 && isTapWordChar(text[0])
                val tapToken = if (isWordCharTap) {
                    activeTapTrace.add(text[0] to canonicalTap)
                    tapStream.recordChar(text[0], canonicalTap)
                    keyboardView?.setInActiveTapWord(true)
                    tapSurvivalTracker.recordCharTap(text[0], keyLetters = tapMetrics?.mergedChars ?: text)
                } else {
                    activeTapTrace.clear()
                    if (text == " ") tapStream.recordSpace(canonicalTap) else tapStream.clear()
                    keyboardView?.setInActiveTapWord(false)
                    advanceWordBoundary()
                    null
                }
                val composedChar = if (isWordCharTap && canComposeActiveWord() && !hasSelection) {
                    // A run that starts on a digit or `_` (`1990s`) is part of a token, never a word to compose.
                    val canStartFresh = localTypingSynced && !localShadow.hasRun &&
                        localShadow.lastChar?.let { TapWordSuggester.joinsRunToToken(it) } != true
                    composingWord.appendChar(ic, text[0], canStartFresh = canStartFresh)
                } else {
                    false
                }
                if (composedChar) {
                    onTextPutIn(accepted = true)
                } else {
                    composingWord.finish(ic)
                    commitTextWithUndoClear(ic, text)
                }
                recordKeyTelemetry(
                    eventType = "tap",
                    keyCode = keyCode,
                    keyLabel = text,
                    canonicalTap = canonicalTap,
                    activeWordBefore = activeBefore,
                    suggestions = suggsBefore,
                    tapMetrics = tapMetrics,
                    tapToken = tapToken,
                )
                shiftState.onCharacterCommitted()
                updateShiftDisplay()
                maybeAutoReturnFromSymbols(text, charBeforeSymbolCommit)

                if (localTypingSynced && !hasSelection) {
                    recordExpectedSelectionDelta(text.length)
                    if (isWordCharTap) {
                        localShadow.type(text)
                        val curW = localShadow.run
                        cursorWordContext = TextEditPlanner.CursorWordContext(curW, curW.length, 0)
                        renderUtilityBar()
                        scheduleLocalSuggestionRefresh(LOCAL_SUGGEST_DEBOUNCE_MS)
                    } else {
                        localPrevWord = if (localShadow.hasRun) localShadow.run else null
                        localShadow.type(text)
                        cursorWordContext = null
                        clearActiveSuggestions()
                        renderStrip()
                    }
                } else {
                    invalidateLocalTypingState()
                    scheduleSuggestionRefresh(REFRESH_DEBOUNCE_MS)
                }
                val debounce = if (text.any { !it.isLetterOrDigit() }) BOUNDARY_ANALYZE_DEBOUNCE_MS else ANALYZE_DEBOUNCE_MS
                scheduleAnalyze(delayMs = debounce)
            }
        }
    }

    override fun onShiftHeld(held: Boolean) {
        if (held) {
            shiftState.onShiftHeld()
        } else {
            shiftState.onShiftReleased()
            maybeAutoShiftAsync()
        }
        updateShiftDisplay()
    }

    override fun onKeyLongPressCommit(
        charText: String,
        canonicalTap: SwipePoint?,
        tapMetrics: KeyboardView.KeyTapMetrics?,
    ) {
        val ic = currentInputConnection ?: return
        publishTrainerKey(charText.firstOrNull()?.code ?: 0, charText, tapMetrics)
        inputGeneration++
        refreshJob?.cancel()
        refreshJob = null
        setAsideVoiceDictation()
        suppressedReSuggest = null
        if (tryCommitPunctuationWithAutoSpaceRetract(ic, charText, charText.firstOrNull()?.code ?: 0, canonicalTap, tapMetrics)) {
            return
        }
        clearAutoInsertedSpace()
        val activeBefore = activeWord
        lastAutoCorrectState = null
        val isWordChar = charText.length == 1 && isTapWordChar(charText[0])
        if (isWordChar) {
            activeTapTrace.add(charText[0] to canonicalTap)
            tapStream.recordChar(charText[0], canonicalTap, chosen = charText[0].isLetter())
            tapSurvivalTracker.recordPickedChar(charText[0])
        } else {
            activeTapTrace.clear()
            tapStream.clear()
        }
        composingWord.finish(ic)
        commitTextWithUndoClear(ic, charText)
        recordKeyTelemetry(
            eventType = "long_press",
            keyCode = charText.firstOrNull()?.code ?: 0,
            keyLabel = charText,
            canonicalTap = canonicalTap,
            activeWordBefore = activeBefore,
            tapMetrics = tapMetrics,
        )
        shiftState.onCharacterCommitted()
        updateShiftDisplay()
        if (isWordChar && localTypingSynced && !hasSelection) {
            // The caret report of this letter is expected, as a tap's is, so the presses of the word stay known.
            recordExpectedSelectionDelta(charText.length)
            localShadow.type(charText)
            val curW = localShadow.run
            cursorWordContext = TextEditPlanner.CursorWordContext(curW, curW.length, 0)
            renderUtilityBar()
            scheduleLocalSuggestionRefresh(delayMs = 0L)
        } else {
            invalidateLocalTypingState()
            scheduleSuggestionRefresh(delayMs = 0L)
        }
        scheduleAnalyze(delayMs = ANALYZE_DEBOUNCE_MS)
    }

    override fun onCursorStep(deltaChars: Int, tapMetrics: KeyboardView.KeyTapMetrics?) {
        if (deltaChars == 0) return
        val ic = currentInputConnection ?: return
        val dpad = if (deltaChars > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
        val count = kotlin.math.abs(deltaChars).coerceAtMost(12)
        val meta = if (selectMode) KeyEvent.META_SHIFT_ON else 0
        prepareForCaretMove()
        val now = SystemClock.uptimeMillis()
        repeat(count) {
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, dpad, 0, meta))
            ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, dpad, 0, meta))
        }
        recordKeyTelemetry(
            eventType = "trackpad",
            keyCode = KeyCode.SPACE,
            keyLabel = if (deltaChars > 0) "\u2192$count" else "\u2190$count",
            tapMetrics = tapMetrics,
        )
        scheduleSuggestionRefresh(REFRESH_DEBOUNCE_MS)
    }

    override fun onBackspaceSwipeDeleteWord(tapMetrics: KeyboardView.KeyTapMetrics?) {
        setAsideVoiceDictation()
        handleWordDelete(WordDeleteMode.WHOLE, tapMetrics)
    }

    /** A press that typed nothing changes no text; it is only recorded. */
    override fun onKeyPressCancelled(cancel: KeyboardView.KeyPressCancel) {
        recordKeyTelemetry(
            eventType = "press_cancel",
            keyCode = cancel.keyCode,
            keyLabel = cancel.keyLabel,
            suggestions = emptyList(),
            tapMetrics = cancel.metrics,
            cancelReason = cancel.reason.wireName,
            cancelTargetCode = cancel.targetKeyCode,
        )
    }

    override fun onSwipeGesture(
        points: List<SwipePoint>,
        pointTimesMs: List<Long>,
        tapMetrics: KeyboardView.KeyTapMetrics?,
    ) {
        val ic = currentInputConnection ?: return
        publishTrainerKey(keyCode = 0, text = "", tapMetrics)
        setAsideVoiceDictation()
        val decoder = SwipeEngineHolder.decoderOrNull() ?: return
        inputGeneration++
        feedbackLatency.onInput(tapMetrics?.downTsMs ?: SystemClock.uptimeMillis())
        refreshJob?.cancel()
        refreshJob = null
        invalidateLocalTypingState()
        advanceWordBoundary()
        val snap = readSurrounding(ic, 64, 0)
        val beforeCursor = snap.before
        val prevWord = SwipeTextHelper.extractPreviousWord(beforeCursor)
        val decodeStartMono = SystemClock.uptimeMillis()
        val candidates = decoder.decode(
            points = points,
            previousWord = prevWord,
            maxResults = 5,
            recentContextWords = cachedContextSnapshot,
        )
        val decodeLatencyMs = (SystemClock.uptimeMillis() - decodeStartMono).coerceAtLeast(0L)
        if (candidates.isEmpty()) {
            recordKeyTelemetry(
                eventType = "swipe_failed",
                keyCode = 0,
                keyLabel = "",
                prevWord = prevWord,
                swipePoints = points,
                swipePointTimesMs = pointTimesMs,
                tapMetrics = tapMetrics,
            )
            return
        }

        val usedShift = shiftState.mode
        val insertion = SwipeTextHelper.formatSwipeInsertion(
            word = candidates.first().word,
            textBeforeCursor = beforeCursor,
            shiftMode = usedShift,
        )
        val alts = SwipeTextHelper.buildAlternatives(
            candidates = candidates,
            chosenWord = insertion.committedWord,
            shiftMode = usedShift,
            maxAlternatives = 4,
        )
        val offeredWords = candidates.map { it.word }
        val swipeOpId = TelemetryIds.newOperationId("sw")
        publishTrainerWord(
            rawTyped = "",
            decoderWord = insertion.committedWord,
            committedText = insertion.committedWord,
            offered = offeredWords,
        )

        lastSwipeState = null
        lastAutoCorrectState = null
        clearAutoInsertedSpace()
        suppressedReSuggest = null
        clearActiveSuggestions()
        tapStream.putWhole(insertion.committedWord)
        activeTapTrace.clear()
        suppressSwipeClearUntilMs = SystemClock.uptimeMillis() + SWIPE_SELECTION_GRACE_MS
        val edit = replaceAroundCaretVerified(
            ic,
            TextEditPlanner.ReplacementExpectation.atCaret(beforeCursor, snap.beforeIsFieldStart, deleted = "", inserted = insertion.fullText),
        )
        editSession.afterWrite(edit.editorAccepted)
        recordKeyTelemetry(
            eventType = "swipe",
            keyCode = 0,
            keyLabel = insertion.committedWord,
            prevWord = prevWord,
            suggestions = offeredWords,
            swipePoints = points,
            swipePointTimesMs = pointTimesMs,
            tapMetrics = tapMetrics,
            operationId = swipeOpId,
        )
        recordCorrectionTelemetry(
            kind = "swipe_commit",
            beforeWord = prevWord,
            afterWord = insertion.committedWord,
            contextBefore = beforeCursor,
            offered = offeredWords,
            chosenRank = 0,
            latencyMs = decodeLatencyMs,
            operationId = swipeOpId,
            outcome = edit.code,
            errorCode = edit.errorCode,
        )
        if (!edit.editorAccepted) {
            renderStrip()
            return
        }
        shiftState.onCharacterCommitted()
        updateShiftDisplay()

        val postExtracted = readExtractedText(ic)
        val postText = postExtracted?.text?.toString()
        if (postExtracted != null && postText != null) {
            recordMessageRevisionIfChanged(
                reason = "swipe_commit",
                text = postText,
                caretStart = postExtracted.selectionStart.takeIf { it >= 0 },
                caretEnd = postExtracted.selectionEnd.takeIf { it >= 0 },
                issueCount = latestAnalysis?.counts?.total,
            )
        }
        val span = if (postExtracted != null && postText != null) {
            TextEditPlanner.spanBeforeCaret(
                postText, postExtracted.selectionStart, postExtracted.selectionEnd, insertion.committedWord,
            )
        } else {
            null
        }

        lastSwipeState = LastSwipeState(
            committedWord = insertion.committedWord,
            committedFullText = insertion.fullText,
            hadLeadingSpace = insertion.hadLeadingSpace,
            wordStart = span?.first,
            wordEnd = span?.let { it.last + 1 },
            expectedCaret = if (span != null && postExtracted != null) postExtracted.startOffset + span.last + 1 else null,
            alternatives = alts,
            operationId = swipeOpId,
        )
        refreshCursorWordContext(ic)
        renderStrip()
        scheduleAnalyze(delayMs = 120L)
    }

    // ---- UnifiedToolAreaView.Listener ----

    override fun onToggleMcpheePanel() {
        lastSwipeState = null
        val closing = drawerMode == DrawerMode.MCPHEE_ISSUES
        drawerMode = if (closing) DrawerMode.KEYS else DrawerMode.MCPHEE_ISSUES
        if (drawerMode == DrawerMode.MCPHEE_ISSUES) {
            mcpheePanelView?.openTab(McpheePanelView.Tab.ISSUES)
            refreshDictSummary()
            scheduleAnalyze(delayMs = 0L, force = true)
        }
        recordUiTelemetry("strip_mcphee", if (closing) "close" else "open")
        syncDrawerVisibility()
        renderUi()
    }

    override fun onToggleAiPanel() {
        lastSwipeState = null
        val closing = drawerMode == DrawerMode.MCPHEE_AI
        drawerMode = if (closing) DrawerMode.KEYS else DrawerMode.MCPHEE_AI
        if (drawerMode == DrawerMode.MCPHEE_AI) {
            reloadLlmConfig()
            refreshAiContextSnapshot()
            mcpheePanelView?.openTab(McpheePanelView.Tab.AI)
        }
        recordUiTelemetry("strip_ai", if (closing) "close" else "open")
        syncDrawerVisibility()
        renderUi()
    }

    override fun onTabChanged(tab: McpheePanelView.Tab) {
        if (!drawerMode.isMcpheePanelOpen) return
        val nextMode = if (tab == McpheePanelView.Tab.AI) DrawerMode.MCPHEE_AI else DrawerMode.MCPHEE_ISSUES
        if (drawerMode != nextMode) {
            drawerMode = nextMode
        }
        if (tab == McpheePanelView.Tab.AI || tab == McpheePanelView.Tab.PNG) {
            reloadLlmConfig()
            refreshAiContextSnapshot()
        }
        recordUiTelemetry("panel_tab", tab.name)
        renderUi()
    }

    override fun onRetryMcpheeInit() {
        if (!isUserUnlocked()) return
        recordUiTelemetry("strip_retry", "retry_init")
        McPheeRuntimeHolder.retry(this, prefsStore.defaultProfile)
    }

    override fun onApplyBackwardFix() {
        val bf = latestBackwardFix ?: return
        if (!bf.found || bf.to.isEmpty()) return
        pendingRetrospectiveSwap = null
        val offered = buildList {
            add(bf.to)
            for (alt in bf.alternatives) add(alt.to)
        }
        val opId = TelemetryIds.newOperationId("bf")
        val edit = applySpanEdit(
            start = bf.start,
            end = bf.end,
            expectedOriginal = bf.from,
            replacement = bf.to,
            operationId = opId,
        )
        recordCorrectionTelemetry(
            kind = "backward_fix_accepted",
            beforeWord = bf.from,
            afterWord = bf.to,
            offered = offered,
            chosenRank = 0,
            operationId = opId,
            outcome = edit.outcome,
            errorCode = edit.errorCode,
        )
        recordUiTelemetry("strip_backward_fix", "apply", proseSummary = "${bf.from}->${bf.to}", outcome = edit.outcome, errorCode = edit.errorCode, operationId = opId)
    }

    override fun onApplyBackwardAlternative(fix: McPheeFix) {
        val bf = latestBackwardFix
        pendingRetrospectiveSwap = null
        val expected = if (bf != null && bf.found && fix.start == bf.start && fix.end == bf.end) {
            bf.from
        } else {
            TextEditPlanner.sliceOrNull(lastAnalyzedText, fix.start, fix.end)
        }
        val offered = if (bf != null && bf.found) {
            buildList {
                add(bf.to)
                for (alt in bf.alternatives) add(alt.to)
            }
        } else {
            listOf(fix.to)
        }
        val altIdx = bf?.alternatives?.indexOfFirst { it.to == fix.to } ?: -1
        val opId = TelemetryIds.newOperationId("ba")
        val edit = applySpanEdit(
            start = fix.start,
            end = fix.end,
            expectedOriginal = expected,
            replacement = fix.to,
            operationId = opId,
        )
        recordCorrectionTelemetry(
            kind = "backward_alt_accepted",
            beforeWord = expected,
            afterWord = fix.to,
            offered = offered,
            chosenRank = if (altIdx >= 0) altIdx + 1 else null,
            operationId = opId,
            outcome = edit.outcome,
            errorCode = edit.errorCode,
        )
        recordUiTelemetry("strip_backward_alt", "apply", proseSummary = "$expected->${fix.to}", outcome = edit.outcome, errorCode = edit.errorCode, operationId = opId)
    }

    override fun onActiveSuggestionClicked(suggestion: TapSuggestion, generation: Long) {
        val ic = currentInputConnection ?: return
        val binding = activeSuggestionBinding
        val snap = readSurrounding(ic, 64, 32)
        val isGhost = TextEditPlanner.isHostGhostPlaceholder(snap.before + snap.after, currentPackageName)
        val effectiveBefore = if (isGhost) "" else TextEditPlanner.effectiveFieldText(snap.before, currentPackageName)
        val effectiveAfter = if (isGhost) "" else TextEditPlanner.effectiveFieldText(snap.after, currentPackageName)
        val slice = TapWordSuggester.extractActiveWord(effectiveBefore, effectiveAfter)
        val liveCaret = snap.caret ?: resolveLiveExtractedCaret(ic)
        val liveBeforePrefix = if (slice != null) {
            effectiveBefore.substring(0, (effectiveBefore.length - slice.charsBeforeCursor).coerceAtLeast(0))
        } else {
            ""
        }
        if (
            binding == null ||
            slice == null ||
            !binding.verifyForAcceptance(
                clickedGeneration = generation,
                currentGeneration = inputGeneration,
                liveWord = slice.word,
                liveCharsBeforeCursor = slice.charsBeforeCursor,
                liveCharsAfterCursor = slice.charsAfterCursor,
                liveBeforePrefix = liveBeforePrefix,
                liveCaret = liveCaret,
                liveHasSelection = hasSelection || snap.hasSelection,
                candidateWord = suggestion.word,
            )
        ) {
            Log.w(TAG, "STALE_SUGGESTION_REJECTED clickedGen=$generation curGen=$inputGeneration")
            recordUiTelemetry("active_strip_suggestion", "accept", outcome = "aborted_stale", errorCode = "STALE_BINDING")
            clearActiveSuggestions()
            renderStrip()
            scheduleSuggestionRefresh(delayMs = 0L)
            return
        }

        val offeredWords = binding.offeredWords
        val chosenIdx = offeredWords.indexOf(suggestion.word).takeIf { it >= 0 }
        val suggOpId = TelemetryIds.newOperationId("ts")
        val clickMonoMs = SystemClock.uptimeMillis()
        val dwellLatencyMs = feedbackLatency.shownForAt(clickMonoMs)
        val afterRemainder = effectiveAfter.substring(slice.charsAfterCursor.coerceAtMost(effectiveAfter.length))
        val addSpace = TextEditPlanner.shouldAppendTrailingSpace(afterRemainder)
        val trailing = if (addSpace) " " else ""
        val preCaret = liveCaret ?: currentKnownCollapsedCaret()
        val anchorStart = anchorStartCaret(liveCaret)
        val inFlightCarets = pendingExpectedSelections.carets()

        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null
        feedbackLatency.onInput(clickMonoMs)
        discardUndo()
        lastSwipeState = null
        publishTrainerWord(
            rawTyped = slice.word,
            decoderWord = automaticWordFor(slice.word),
            committedText = suggestion.word,
            offered = offeredWords,
            suggestionTapMs = clickMonoMs,
        )
        clearActiveSuggestions()
        val beforePart = slice.word.substring(0, slice.charsBeforeCursor)
        val afterPart = slice.word.substring(slice.charsBeforeCursor)
        val inserted = suggestion.word + trailing
        val expectedPostCaret = preCaret?.let { (it - beforePart.length).coerceAtLeast(0) + inserted.length }
        suppressedReSuggest = if (addSpace) {
            null
        } else {
            TextEditPlanner.SuppressedReSuggest(word = suggestion.word, expectedCaret = expectedPostCaret)
        }
        nextWordPredictions = if (addSpace) {
            SwipeEngineHolder.suggesterOrNull()?.predictNextWords(suggestion.word.substringAfterLast(' '), 3).orEmpty()
        } else {
            emptyList()
        }
        currentFieldLooksEmpty = false
        activeTapTrace.clear()
        tapStream.putWhole(suggestion.word)
        invalidateLocalTypingState()

        val editOutcome = replaceAroundCaretVerified(
            ic,
            TextEditPlanner.ReplacementExpectation(
                precedingText = liveBeforePrefix,
                deletedBefore = beforePart,
                deletedAfter = afterPart,
                inserted = inserted,
                followingText = afterRemainder,
                followingIsFieldEnd = snap.afterIsFieldEnd,
                caretBefore = null,
            ),
            useComposingCommit = afterPart.isEmpty() && composingWord.matchesWord(beforePart),
        )
        val applied = editOutcome.editorAccepted
        val outcome = editOutcome.code
        val errCode = editOutcome.errorCode
        // Resolve tap survival ONLY when the read-back shows the replacement; a rejected, no-op, or
        // unverifiable edit leaves the taps unknown (survived = NULL).
        applyTapSurvival(
            tapSurvivalTracker.onWordFinalizedIfApplied(
                applied = editOutcome == TextEditPlanner.ReplacementOutcome.APPLIED,
                typedWord = slice.word,
                finalWord = suggestion.word,
                isAutoCorrect = false,
            ),
        )
        if (applied) {
            currentWordSeq++
        }
        if (applied && shouldRecordTelemetry() && telemetrySessionOpen) {
            telemetryRepository?.resolveCurrentFeedbackImpression(telemetrySessionToken, clickMonoMs, "accepted")
        }
        recordCorrectionTelemetry(
            kind = "tap_suggestion_accepted",
            beforeWord = slice.word,
            afterWord = suggestion.word,
            contextBefore = effectiveBefore,
            contextAfter = effectiveAfter,
            offered = offeredWords,
            chosenRank = chosenIdx,
            latencyMs = dwellLatencyMs,
            operationId = suggOpId,
            outcome = outcome,
            errorCode = errCode,
        )
        recordUiTelemetry(
            "active_strip_suggestion",
            "accept",
            proseSummary = "${slice.word}->${suggestion.word}",
            outcome = outcome,
            errorCode = errCode,
            operationId = suggOpId,
        )

        lastAutoCorrectState = if (applied && suggestion.word != slice.word) {
            buildPostEditAnchor(
                preCaret = anchorStart,
                deletedBefore = beforePart.length,
                insertedText = inserted,
                expectedPrecedingText = inserted,
                echoGraceMs = SWIPE_SELECTION_GRACE_MS,
                inFlight = inFlightCarets,
            )?.let { anchor ->
                LastAutoCorrectState(
                    originalWord = slice.word,
                    correctedWord = suggestion.word,
                    trailingText = trailing,
                    anchor = anchor,
                    operationId = suggOpId,
                    revertKind = "suggestion_reverted",
                )
            }
        } else {
            null
        }
        if (applied && addSpace) {
            markAutoInsertedSpace(
                buildPostEditAnchor(
                    preCaret = anchorStart,
                    deletedBefore = beforePart.length,
                    insertedText = inserted,
                    expectedPrecedingText = inserted.takeLast(32),
                    echoGraceMs = AUTO_SPACE_SELECTION_GRACE_MS,
                    inFlight = inFlightCarets,
                ),
            )
        } else {
            clearAutoInsertedSpace()
        }
        shiftState.onCharacterCommitted()
        updateShiftDisplay()
        maybeAutoShift()
        refreshCursorWordContext(ic)
        renderStrip()
        scheduleAnalyze(delayMs = 80L)
    }

    override fun onCapitalizeActiveWord(word: String, generation: Long) {
        val ic = currentInputConnection ?: return
        val binding = activeSuggestionBinding
        val snap = readSurrounding(ic, 64, 32)
        val isGhost = TextEditPlanner.isHostGhostPlaceholder(snap.before + snap.after, currentPackageName)
        val effectiveBefore = if (isGhost) "" else TextEditPlanner.effectiveFieldText(snap.before, currentPackageName)
        val effectiveAfter = if (isGhost) "" else TextEditPlanner.effectiveFieldText(snap.after, currentPackageName)
        val slice = TapWordSuggester.extractActiveWord(effectiveBefore, effectiveAfter)
        val liveCaret = snap.caret ?: resolveLiveExtractedCaret(ic)
        val liveBeforePrefix = if (slice != null) {
            effectiveBefore.substring(0, (effectiveBefore.length - slice.charsBeforeCursor).coerceAtLeast(0))
        } else {
            ""
        }
        if (
            binding == null ||
            slice == null ||
            binding.sourceWord != word ||
            !binding.verifyForAcceptance(
                clickedGeneration = generation,
                currentGeneration = inputGeneration,
                liveWord = slice.word,
                liveCharsBeforeCursor = slice.charsBeforeCursor,
                liveCharsAfterCursor = slice.charsAfterCursor,
                liveBeforePrefix = liveBeforePrefix,
                liveCaret = liveCaret,
                liveHasSelection = hasSelection || snap.hasSelection,
            )
        ) {
            Log.w(TAG, "STALE_CAPITALIZE_REJECTED clickedGen=$generation curGen=$inputGeneration")
            clearActiveSuggestions()
            renderStrip()
            scheduleSuggestionRefresh(delayMs = 0L)
            return
        }
        val capitalized = slice.word.replaceFirstChar { it.titlecase(Locale.US) }
        if (capitalized == slice.word) return

        publishTrainerWord(
            rawTyped = slice.word,
            decoderWord = automaticWordFor(slice.word),
            committedText = capitalized,
            offered = binding.offeredWords,
            suggestionTapMs = SystemClock.uptimeMillis(),
        )
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null
        val preCaret = liveCaret ?: currentKnownCollapsedCaret()
        val anchorStart = anchorStartCaret(liveCaret)
        val inFlightCarets = pendingExpectedSelections.carets()
        clearAutoInsertedSpace()
        suppressedReSuggest = null
        discardUndo()
        lastSwipeState = null
        clearActiveSuggestions()
        activeTapTrace.clear()
        tapStream.clear()
        invalidateLocalTypingState()

        val beforePart = slice.word.substring(0, slice.charsBeforeCursor)
        val afterPart = slice.word.substring(slice.charsBeforeCursor)
        val capEdit = replaceAroundCaretVerified(
            ic,
            TextEditPlanner.ReplacementExpectation(
                precedingText = liveBeforePrefix,
                deletedBefore = beforePart,
                deletedAfter = afterPart,
                inserted = capitalized,
                followingText = effectiveAfter.substring(slice.charsAfterCursor.coerceAtMost(effectiveAfter.length)),
                followingIsFieldEnd = snap.afterIsFieldEnd,
                caretBefore = null,
            ),
            useComposingCommit = afterPart.isEmpty() && composingWord.matchesWord(beforePart),
        )
        val capApplied = capEdit.editorAccepted
        advanceWordBoundary()

        val capOpId = TelemetryIds.newOperationId("cap")
        lastAutoCorrectState = if (capApplied) {
            buildPostEditAnchor(
                preCaret = anchorStart,
                deletedBefore = beforePart.length,
                insertedText = capitalized,
                expectedPrecedingText = capitalized,
                echoGraceMs = SWIPE_SELECTION_GRACE_MS,
                inFlight = inFlightCarets,
            )?.let { anchor ->
                LastAutoCorrectState(
                    originalWord = slice.word,
                    correctedWord = capitalized,
                    trailingText = "",
                    anchor = anchor,
                    operationId = capOpId,
                    revertKind = "capitalize_reverted",
                )
            }
        } else {
            null
        }
        val capOutcome = capEdit.code
        val capErr = capEdit.errorCode
        recordCorrectionTelemetry(
            kind = "word_capitalized",
            beforeWord = slice.word,
            afterWord = capitalized,
            operationId = capOpId,
            outcome = capOutcome,
            errorCode = capErr,
        )
        recordUiTelemetry(
            "active_strip_cap",
            "capitalize",
            proseSummary = "${slice.word}->$capitalized",
            outcome = capOutcome,
            errorCode = capErr,
            operationId = capOpId,
        )
        currentFieldLooksEmpty = false
        shiftState.onCharacterCommitted()
        updateShiftDisplay()
        refreshCursorAndSuggestions(ic)
        renderStrip()
        scheduleAnalyze(delayMs = 120L)
    }

    override fun onSwipeAlternativeClicked(word: String, generation: Long) {
        if (generation != inputGeneration) {
            recordUiTelemetry("active_strip_swipe_alt", "accept", outcome = "aborted_stale", errorCode = "STALE_GENERATION")
            return
        }
        val state = lastSwipeState ?: return
        val ic = currentInputConnection ?: return
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null
        val nextFullText = if (state.hadLeadingSpace) " $word" else word
        val rotatedAlts = buildList {
            add(state.committedWord)
            addAll(state.alternatives.filterNot { it.equals(word, ignoreCase = true) })
        }.take(4)
        val chosenIdx = state.alternatives.indexOfFirst { it.equals(word, ignoreCase = true) }
        val altOpId = TelemetryIds.newOperationId("sa")
        val altOutcome: String
        val altErr: String?

        tapStream.putWhole(word)
        suppressSwipeClearUntilMs = SystemClock.uptimeMillis() + SWIPE_SELECTION_GRACE_MS
        // An alternative of the same length leaves the caret in place, so no selection update would expire the shadow.
        invalidateLocalTypingState()
        publishTrainerEditTap()

        if (state.wordStart != null && state.wordEnd != null) {
            val extracted = readExtractedText(ic)
            val currentText = extracted?.text?.toString()
            val plan = if (extracted != null && currentText != null) {
                TextEditPlanner.planReplacement(
                    currentText = currentText,
                    caretStart = extracted.selectionStart,
                    caretEnd = extracted.selectionEnd,
                    start = state.wordStart,
                    end = state.wordEnd,
                    expectedOriginal = state.committedWord,
                    replacement = word,
                    baseOffset = extracted.startOffset,
                )
            } else {
                null
            }
            if (extracted == null || plan == null) {
                Log.w(TAG, "Skipped stale swipe alternative replacement")
                recordCorrectionTelemetry(
                    kind = "swipe_alt_accepted",
                    beforeWord = state.committedWord,
                    afterWord = word,
                    offered = listOf(state.committedWord) + state.alternatives,
                    chosenRank = if (chosenIdx >= 0) chosenIdx + 1 else null,
                    operationId = altOpId,
                    targetOperationId = state.operationId,
                    outcome = "aborted_stale",
                    errorCode = "STALE_SPAN",
                )
                lastSwipeState = null
                renderStrip()
                return
            }
            val altEdit = replacePlannedVerified(ic, plan)
            altOutcome = altEdit.code
            altErr = altEdit.errorCode
            if (!altEdit.editorAccepted) {
                recordCorrectionTelemetry(
                    kind = "swipe_alt_accepted",
                    beforeWord = state.committedWord,
                    afterWord = word,
                    offered = listOf(state.committedWord) + state.alternatives,
                    chosenRank = if (chosenIdx >= 0) chosenIdx + 1 else null,
                    operationId = altOpId,
                    targetOperationId = state.operationId,
                    outcome = altOutcome,
                    errorCode = altErr,
                )
                lastSwipeState = null
                noticeUnlessChanged(altEdit, "Edit skipped: editor rejected selection")
                renderStrip()
                return
            }
            setUndoRecord(plan.undoRecord, altOpId)
            val newEnd = state.wordStart + word.length
            lastSwipeState = state.copy(
                committedWord = word,
                committedFullText = nextFullText,
                wordEnd = newEnd,
                expectedCaret = extracted.startOffset + newEnd,
                alternatives = rotatedAlts,
                operationId = altOpId,
            )
        } else {
            // Only reached on editors where getExtractedText() returned null; still fail-closed against text before cursor.
            val before = ic.getTextBeforeCursor(state.committedWord.length, 0)?.toString()
            if (before == null || !before.equals(state.committedWord, ignoreCase = true)) {
                Log.w(TAG, "Skipped stale swipe alternative (no ExtractedText match)")
                recordCorrectionTelemetry(
                    kind = "swipe_alt_accepted",
                    beforeWord = state.committedWord,
                    afterWord = word,
                    offered = listOf(state.committedWord) + state.alternatives,
                    chosenRank = if (chosenIdx >= 0) chosenIdx + 1 else null,
                    operationId = altOpId,
                    targetOperationId = state.operationId,
                    outcome = "aborted_stale",
                    errorCode = "BEFORE_MISMATCH",
                )
                lastSwipeState = null
                renderStrip()
                return
            }
            val altEdit = replaceAroundCaretVerified(
                ic,
                TextEditPlanner.ReplacementExpectation(
                    precedingText = null,
                    deletedBefore = state.committedWord,
                    deletedAfter = "",
                    inserted = word,
                    followingText = null,
                    followingIsFieldEnd = false,
                    caretBefore = null,
                ),
            )
            altOutcome = altEdit.code
            altErr = altEdit.errorCode
            lastSwipeState = if (altEdit.editorAccepted) {
                state.copy(
                    committedWord = word,
                    committedFullText = nextFullText,
                    alternatives = rotatedAlts,
                    operationId = altOpId,
                )
            } else {
                null
            }
        }

        recordCorrectionTelemetry(
            kind = "swipe_alt_accepted",
            beforeWord = state.committedWord,
            afterWord = word,
            offered = listOf(state.committedWord) + state.alternatives,
            chosenRank = if (chosenIdx >= 0) chosenIdx + 1 else null,
            operationId = altOpId,
            targetOperationId = state.operationId,
            outcome = altOutcome,
            errorCode = altErr,
        )
        recordUiTelemetry(
            "active_strip_swipe_alt",
            "accept",
            proseSummary = "${state.committedWord}->$word",
            outcome = altOutcome,
            errorCode = altErr,
            operationId = altOpId,
            targetOperationId = state.operationId,
        )
        refreshCursorWordContext(ic)
        renderStrip()
        scheduleAnalyze(delayMs = 0L)
    }

    /**
     * True, after saying so, where personal knowledge must not change: in a Trainer drill, and in a
     * field whose content is withheld, whose words must not shape anything that outlasts it.
     */
    private fun refusePersonalEdit(controlId: String, action: String): Boolean {
        val withheldWhere = contentWithheldWhere()
        when {
            activeTrainerSpec != null -> {
                recordUiTelemetry(controlId, action, outcome = "aborted", errorCode = "TRAINER_SESSION")
                showTransientNotice("Not saved during practice")
            }
            withheldWhere != null -> showTransientNotice("Nothing is saved $withheldWhere")
            else -> return false
        }
        return true
    }

    override fun onAddActiveWordToDict(word: String, generation: Long) {
        if (refusePersonalEdit("active_strip_dict_add", "add")) return
        val bindingGen = activeSuggestionBinding?.generation
        if (generation != inputGeneration || (bindingGen != null && generation != bindingGen)) {
            recordUiTelemetry("active_strip_dict_add", "add", outcome = "aborted_stale", errorCode = "STALE_GENERATION")
            return
        }
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return
        val opId = TelemetryIds.newOperationId("da")
        val pk = personalKnowledgeStore
        if (pk != null) {
            pk.addCustomWord(trimmed)
            recordCorrectionTelemetry(kind = "dict_add", beforeWord = trimmed, afterWord = trimmed, operationId = opId)
            recordUiTelemetry("active_strip_dict_add", "add", proseSummary = trimmed, operationId = opId)
            showTransientNotice("Added \"$trimmed\"")
            scheduleSuggestionRefresh(delayMs = 0L)
            scheduleAnalyze(delayMs = 0L, force = true)
            return
        }
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        serviceScope.launch {
            runCatching { engine.addCustomWord(trimmed) }
                .onSuccess {
                    refreshDictSummary()
                    showTransientNotice("Added \"$trimmed\"")
                    scheduleSuggestionRefresh(delayMs = 0L)
                    scheduleAnalyze(delayMs = 0L, force = true)
                }
                .onFailure { err ->
                    Log.e(TAG, "ADD_ACTIVE_WORD_TO_DICT_FAILED", err)
                    showTransientNotice("Failed to add \"$trimmed\"")
                }
        }
    }

    override fun onKeepRevertedWord(word: String) {
        if (refusePersonalEdit("reverted_keep", "keep")) return
        val trimmed = word.trim()
        lastRevertedAutoCorrect = null
        if (trimmed.isEmpty()) {
            renderStrip()
            return
        }
        val pk = personalKnowledgeStore
        if (pk != null) {
            pk.addCustomWord(trimmed)
            recordCorrectionTelemetry(
                kind = "dict_add",
                beforeWord = trimmed,
                afterWord = trimmed,
                operationId = TelemetryIds.newOperationId("kp"),
            )
            showTransientNotice("Protected \"$trimmed\"")
            scheduleSuggestionRefresh(delayMs = 0L)
            scheduleAnalyze(delayMs = 0L, force = true)
        }
        renderStrip()
    }

    override fun onPreferRevertedWord(preferred: String, overWord: String) {
        if (refusePersonalEdit("reverted_prefer", "prefer")) return
        val toClean = preferred.trim()
        val fromClean = overWord.trim()
        lastRevertedAutoCorrect = null
        val pk = personalKnowledgeStore
        if (pk == null || toClean.isEmpty() || fromClean.isEmpty()) {
            renderStrip()
            return
        }
        pk.addCustomWord(toClean)
        val (validation, _) = pk.upsertPreferredForm(
            PreferredFormRule(
                id = "",
                from = fromClean,
                to = toClean,
                profiles = listOf(currentProfile),
                mode = PreferredFormRule.MODE_SUGGEST,
                contextDependent = true,
            ),
        )
        if (validation.valid) {
            showTransientNotice("Prefer \"$toClean\" over \"$fromClean\" ($currentProfile)")
            scheduleAnalyze(delayMs = 0L, force = true)
        } else {
            val errMsg = validation.errors.firstOrNull()?.message ?: "Style rule conflict"
            showTransientNotice(errMsg.take(48))
        }
        renderStrip()
    }

    override fun onLongPressSuggestionWord(word: String) {
        if (refusePersonalEdit("suggestion_long_press", "protect")) return
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return
        val pk = personalKnowledgeStore ?: return
        pk.addCustomWord(trimmed)
        showTransientNotice("Protected \"$trimmed\"")
        scheduleSuggestionRefresh(delayMs = 0L)
        scheduleAnalyze(delayMs = 0L, force = true)
    }

    override fun onNextWordClicked(word: String, generation: Long) {
        if (generation != inputGeneration) {
            recordUiTelemetry("active_strip_next_word", "accept", outcome = "aborted_stale", errorCode = "STALE_GENERATION")
            return
        }
        val ic = currentInputConnection ?: return
        val snap = readSurrounding(ic, 64, 8)
        if (hasSelection || snap.hasSelection) return
        val before = snap.before
        val after = snap.after
        val needsLeadingSpace = before.isNotEmpty() && !before.last().isWhitespace() && before.last() !in "([{\"'"
        val addSpace = TextEditPlanner.shouldAppendTrailingSpace(after)
        val commit = (if (needsLeadingSpace) " " else "") + word + (if (addSpace) " " else "")
        val preCaret = snap.caret ?: currentKnownCollapsedCaret()
        val anchorStart = anchorStartCaret(snap.caret)
        val inFlightCarets = pendingExpectedSelections.carets()
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null
        lastSwipeState = null
        lastAutoCorrectState = null
        publishTrainerWord(
            rawTyped = "",
            decoderWord = "",
            committedText = word,
            offered = emptyList(),
            suggestionTapMs = SystemClock.uptimeMillis(),
        )
        clearActiveSuggestions()
        val expectedPostCaret = preCaret?.let { it + commit.length }
        suppressedReSuggest = if (addSpace) {
            null
        } else {
            TextEditPlanner.SuppressedReSuggest(word = word, expectedCaret = expectedPostCaret)
        }
        currentFieldLooksEmpty = false
        nextWordPredictions = if (addSpace) {
            SwipeEngineHolder.suggesterOrNull()?.predictNextWords(word, 3).orEmpty()
        } else {
            emptyList()
        }
        activeTapTrace.clear()
        tapStream.putWhole(word)
        invalidateLocalTypingState()
        advanceWordBoundary()
        val edit = replaceAroundCaretVerified(
            ic,
            TextEditPlanner.ReplacementExpectation.atCaret(before, snap.beforeIsFieldStart, deleted = "", inserted = commit),
        )
        val committed = edit.editorAccepted
        editSession.afterWrite(committed)
        if (committed && addSpace) {
            markAutoInsertedSpace(
                buildPostEditAnchor(
                    preCaret = anchorStart,
                    deletedBefore = 0,
                    insertedText = commit,
                    expectedPrecedingText = commit.takeLast(32),
                    echoGraceMs = AUTO_SPACE_SELECTION_GRACE_MS,
                    inFlight = inFlightCarets,
                ),
            )
        } else {
            clearAutoInsertedSpace()
        }
        val nwOpId = TelemetryIds.newOperationId("nw")
        val clickMono = SystemClock.uptimeMillis()
        val nwLatency = feedbackLatency.shownForAt(clickMono)
        if (committed && shouldRecordTelemetry() && telemetrySessionOpen) {
            telemetryRepository?.resolveCurrentFeedbackImpression(telemetrySessionToken, clickMono, "accepted")
        }
        recordCorrectionTelemetry(
            kind = "next_word_accepted",
            beforeWord = SwipeTextHelper.extractPreviousWord(before),
            afterWord = word,
            latencyMs = nwLatency,
            operationId = nwOpId,
            outcome = edit.code,
            errorCode = edit.errorCode,
        )
        recordUiTelemetry(
            "active_strip_next_word",
            "accept",
            proseSummary = word,
            outcome = edit.code,
            errorCode = edit.errorCode,
            operationId = nwOpId,
        )
        shiftState.onCharacterCommitted()
        updateShiftDisplay()
        renderStrip()
        scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
    }

    override fun onPersonalSnippetClicked(snippet: PersonalSnippet, generation: Long) {
        if (snippet.isPrivate && !currentFieldPolicy.allowPrivateSnippets) {
            recordUiTelemetry("active_strip_snippet", "blocked_policy", outcome = "aborted", errorCode = "PRIVATE_FIELD_POLICY")
            return
        }
        val ic = currentInputConnection ?: return
        val binding = activeSuggestionBinding
        val snap = readSurrounding(ic, 64, 32)
        val slice = TapWordSuggester.extractActiveWord(snap.before, snap.after)
        val liveCaret = snap.caret ?: resolveLiveExtractedCaret(ic)
        val liveBeforePrefix = if (slice != null) {
            snap.before.substring(0, (snap.before.length - slice.charsBeforeCursor).coerceAtLeast(0))
        } else {
            ""
        }
        if (
            binding == null ||
            slice == null ||
            !binding.verifyForAcceptance(
                clickedGeneration = generation,
                currentGeneration = inputGeneration,
                liveWord = slice.word,
                liveCharsBeforeCursor = slice.charsBeforeCursor,
                liveCharsAfterCursor = slice.charsAfterCursor,
                liveBeforePrefix = liveBeforePrefix,
                liveCaret = liveCaret,
                liveHasSelection = hasSelection || snap.hasSelection,
            )
        ) {
            recordUiTelemetry("active_strip_snippet", "accept", outcome = "aborted_stale", errorCode = "STALE_GENERATION")
            clearActiveSuggestions()
            renderStrip()
            scheduleSuggestionRefresh(delayMs = 0L)
            return
        }
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null
        discardUndo()
        lastSwipeState = null
        lastAutoCorrectState = null
        suppressedReSuggest = null
        clearActiveSuggestions()
        activeTapTrace.clear()
        tapStream.putWhole(snippet.expansion)
        invalidateLocalTypingState()
        advanceWordBoundary()
        // Strict no-leak guardrail: poison field telemetry BEFORE inserting any private snippet so
        // its expansion can never leak into final_text, draft_commits, message_revisions, or personal model.
        if (snippet.isPrivate) {
            markSensitivePasteForCurrentField(reason = "private_snippet")
        }
        val snippetEdit = replaceAroundCaretVerified(
            ic,
            TextEditPlanner.ReplacementExpectation(
                precedingText = liveBeforePrefix,
                deletedBefore = slice.word.substring(0, slice.charsBeforeCursor),
                deletedAfter = slice.word.substring(slice.charsBeforeCursor),
                inserted = snippet.expansion,
                followingText = snap.after.substring(slice.charsAfterCursor.coerceAtMost(snap.after.length)),
                followingIsFieldEnd = snap.afterIsFieldEnd,
                caretBefore = null,
            ),
        )
        recordInsertedText()
        if (!snippet.isPrivate) {
            recordUiTelemetry(
                "active_strip_snippet",
                "accept",
                proseSummary = snippet.trigger,
                outcome = snippetEdit.code,
                errorCode = snippetEdit.errorCode,
            )
        }
        currentFieldLooksEmpty = false
        refreshCursorAndSuggestions(ic)
        renderStrip()
        scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
    }

    override fun onPhraseShortcutClicked(phrase: PhraseItem, generation: Long) {
        val ic = currentInputConnection ?: return
        val binding = activeSuggestionBinding
        val snap = readSurrounding(ic, 64, 32)
        val isGhost = TextEditPlanner.isHostGhostPlaceholder(snap.before + snap.after, currentPackageName)
        val effectiveBefore = if (isGhost) "" else TextEditPlanner.effectiveFieldText(snap.before, currentPackageName)
        val effectiveAfter = if (isGhost) "" else TextEditPlanner.effectiveFieldText(snap.after, currentPackageName)
        val slice = TapWordSuggester.extractActiveWord(effectiveBefore, effectiveAfter)
        val liveCaret = snap.caret ?: resolveLiveExtractedCaret(ic)
        val liveBeforePrefix = if (slice != null) {
            effectiveBefore.substring(0, (effectiveBefore.length - slice.charsBeforeCursor).coerceAtLeast(0))
        } else {
            ""
        }
        if (
            binding == null ||
            slice == null ||
            !binding.verifyForAcceptance(
                clickedGeneration = generation,
                currentGeneration = inputGeneration,
                liveWord = slice.word,
                liveCharsBeforeCursor = slice.charsBeforeCursor,
                liveCharsAfterCursor = slice.charsAfterCursor,
                liveBeforePrefix = liveBeforePrefix,
                liveCaret = liveCaret,
                liveHasSelection = hasSelection || snap.hasSelection,
            )
        ) {
            Log.w(TAG, "STALE_PHRASE_SHORTCUT_REJECTED clickedGen=$generation curGen=$inputGeneration")
            clearActiveSuggestions()
            renderStrip()
            scheduleSuggestionRefresh(delayMs = 0L)
            return
        }
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null
        discardUndo()
        lastSwipeState = null
        lastAutoCorrectState = null
        suppressedReSuggest = null
        clearActiveSuggestions()
        activeTapTrace.clear()
        tapStream.putWhole(phrase.body)
        invalidateLocalTypingState()
        replaceAroundCaretVerified(
            ic,
            TextEditPlanner.ReplacementExpectation(
                precedingText = liveBeforePrefix,
                deletedBefore = slice.word.substring(0, slice.charsBeforeCursor),
                deletedAfter = slice.word.substring(slice.charsBeforeCursor),
                inserted = phrase.body,
                followingText = effectiveAfter.substring(slice.charsAfterCursor.coerceAtMost(effectiveAfter.length)),
                followingIsFieldEnd = snap.afterIsFieldEnd,
                caretBefore = null,
            ),
        )
        recordInsertedText()
        currentFieldLooksEmpty = false
        refreshCursorAndSuggestions(ic)
        renderStrip()
        scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
    }

    override fun onCrossSpaceMergeClicked(prevWord: String, currentWord: String, merged: String, generation: Long) {
        if (generation != (activeSuggestionBinding?.generation ?: inputGeneration)) {
            recordUiTelemetry("active_strip_cross_space", "accept", outcome = "aborted_stale", errorCode = "STALE_GENERATION")
            return
        }
        val ic = currentInputConnection ?: return
        val snap = readSurrounding(ic, 64, 8)
        if (hasSelection || snap.hasSelection) {
            showTransientNotice("Clear selection before merging")
            activeCrossSpaceMerge = null
            renderStrip()
            return
        }
        val before = snap.before
        val expectedTail = "$prevWord $currentWord"
        val charBeforeTail = if (before.length > expectedTail.length) {
            before[before.length - expectedTail.length - 1]
        } else {
            null
        }
        val validLeftBoundary = charBeforeTail == null ||
            (!charBeforeTail.isLetterOrDigit() && charBeforeTail != '_' && charBeforeTail != '\'' && charBeforeTail != '\u2019')
        val after = snap.after
        val charAfterTail = after.firstOrNull()
        val validRightBoundary = charAfterTail == null ||
            (!charAfterTail.isLetterOrDigit() && charAfterTail != '_')
        if (!before.endsWith(expectedTail) || !validLeftBoundary || !validRightBoundary) {
            showTransientNotice("Text changed before merge")
            activeCrossSpaceMerge = null
            renderStrip()
            return
        }
        val addSpace = TextEditPlanner.shouldAppendTrailingSpace(after)
        val trailing = if (addSpace) " " else ""
        val preCaret = snap.caret ?: currentKnownCollapsedCaret()
        val anchorStart = anchorStartCaret(snap.caret)
        val inFlightCarets = pendingExpectedSelections.carets()
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null
        discardUndo()
        lastSwipeState = null
        lastAutoCorrectState = null
        clearActiveSuggestions()
        val inserted = merged + trailing
        val expectedPostCaret = preCaret?.let { (it - expectedTail.length).coerceAtLeast(0) + inserted.length }
        suppressedReSuggest = if (addSpace) {
            null
        } else {
            TextEditPlanner.SuppressedReSuggest(word = merged, expectedCaret = expectedPostCaret)
        }
        activeTapTrace.clear()
        tapStream.putWhole(merged)
        invalidateLocalTypingState()
        advanceWordBoundary()
        publishTrainerEditTap()
        val mergeEdit = replaceAroundCaretVerified(
            ic,
            TextEditPlanner.ReplacementExpectation(
                precedingText = before.dropLast(expectedTail.length),
                deletedBefore = expectedTail,
                deletedAfter = "",
                inserted = inserted,
                followingText = null,
                followingIsFieldEnd = false,
                caretBefore = null,
            ),
        )
        val mergedApplied = mergeEdit.editorAccepted
        if (mergedApplied && addSpace) {
            markAutoInsertedSpace(
                buildPostEditAnchor(
                    preCaret = anchorStart,
                    deletedBefore = expectedTail.length,
                    insertedText = inserted,
                    expectedPrecedingText = inserted.takeLast(32),
                    echoGraceMs = AUTO_SPACE_SELECTION_GRACE_MS,
                    inFlight = inFlightCarets,
                ),
            )
        } else {
            clearAutoInsertedSpace()
        }
        val mergeOpId = TelemetryIds.newOperationId("cm")
        recordCorrectionTelemetry(
            kind = "cross_space_merge",
            beforeWord = expectedTail,
            afterWord = merged,
            operationId = mergeOpId,
            outcome = mergeEdit.code,
            errorCode = mergeEdit.errorCode,
        )
        currentFieldLooksEmpty = false
        refreshCursorAndSuggestions(ic)
        renderStrip()
        scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
    }

    override fun onIssueChipClicked(issue: McPheeIssue) {
        if (issue.category.isAuthorAdvisory) {
            recordUiTelemetry("strip_issue_chip", "jump_advisory", proseSummary = issue.value)
            jumpToNextOccurrence(issue)
            return
        }
        val fix = issue.bestFix
        if (fix != null) {
            val expected = if (fix.start == issue.start && fix.end == issue.end) {
                issue.value
            } else {
                TextEditPlanner.sliceOrNull(lastAnalyzedText, fix.start, fix.end)
            }
            val opId = TelemetryIds.newOperationId("ic")
            val edit = applySpanEdit(fix.start, fix.end, expected, fix.to, operationId = opId)
            recordCorrectionTelemetry(
                kind = "issue_chip_accepted",
                beforeWord = issue.value,
                afterWord = fix.to,
                offered = issue.suggestions.map { it.to },
                chosenRank = 0,
                operationId = opId,
                outcome = edit.outcome,
                errorCode = edit.errorCode,
            )
            recordUiTelemetry("strip_issue_chip", "apply", proseSummary = "${issue.value}->${fix.to}", outcome = edit.outcome, errorCode = edit.errorCode, operationId = opId)
            return
        }
        drawerMode = DrawerMode.MCPHEE_ISSUES
        recordUiTelemetry("strip_issue_chip", "open_panel", proseSummary = issue.value)
        syncDrawerVisibility()
        mcpheePanelView?.focusIssue(issue.id)
        if (!lastAnalyzedWithCaps) {
            scheduleAnalyze(delayMs = 0L)
        }
        renderUi()
    }

    private fun fieldEditing(ic: InputConnection, current: () -> Boolean, onSelectAll: () -> Unit = {}): FieldEditing =
        FieldEditing(ic, InputBufferBorder(ic, currentPackageName), currentPackageName, isSensitiveFieldSession(), current) { observation ->
            onSelectAll()
            selectingAll = observation
            try {
                // An ordered IPC read lets selection notifications arrive without a timer.
                withContext(icReadDispatcher) { ic.getSelectedText(0)?.toString() }
            } finally {
                if (selectingAll === observation) selectingAll = null
            }
        }

    /** Fields Writer may read whole and replace: unlocked, content not withheld, not this app. */
    private fun writerFieldEligible(): Boolean =
        isUserUnlocked() && !isContentWithheld() && currentPackageName != packageName

    /** The field a Writer step reads or writes, fixed when the step starts. */
    private inner class WriterField(val ic: InputConnection) {
        private val session = editSession.token()
        val pkg = currentPackageName
        val fieldId = currentFieldId

        /** Still the same input session, connection, and field, and still Writer-eligible. */
        fun live(): Boolean = editSession.active(session) && currentInputConnection === ic &&
            currentPackageName == pkg && currentFieldId == fieldId && writerFieldEligible()

        /** Field access that also stops at any later input or selection change. */
        fun editing(): FieldEditing {
            val generation = inputGeneration
            return fieldEditing(ic, current = { live() && generation == inputGeneration })
        }
    }

    /** Runs a Writer return step. Its handle stays set through every suspension, so input changes cancel it. */
    private fun startWriterReturnJob(block: suspend () -> Unit) {
        writerReturnJob?.cancel()
        val job = serviceScope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                if (writerReturnJob === coroutineContext[Job]) {
                    writerReturnJob = null
                    if (coroutineContext.isActive) renderStrip()
                }
            }
        }
        writerReturnJob = job
        job.start()
    }

    private fun startWriterActivity() {
        startActivity(
            Intent(this, WritingComposerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
    }

    override fun onOpenFullScreenWriter() {
        if (!isUserUnlocked()) return
        contentWithheldWhere()?.let { where ->
            showTransientNotice("McPhee Writer is disabled $where")
            return
        }
        setAsideVoiceDictation()
        writerReturnJob?.cancel()
        writerReturnJob = null
        val ic = currentInputConnection
        composingWord.finish(ic)
        if (currentPackageName == packageName) {
            // A field of this app has no host to send the draft back to.
            recordUiTelemetry("strip_writer", "open", settingSummary = "unbound")
            startWriterActivity()
            return
        }
        if (ic == null) {
            recordUiTelemetry("strip_writer", "open", outcome = "aborted", errorCode = "NO_CONNECTION")
            showTransientNotice(WRITER_WHOLE_FIELD_UNREADABLE)
            return
        }
        val field = WriterField(ic)
        writerLaunchJob?.cancel()
        writerLaunchJob = serviceScope.launch {
            // Send Back replaces the whole field, so Writer starts only from text proven to be all of it.
            val whole = field.editing().readWhole()
            if (!field.live()) return@launch
            if (whole == null) {
                recordUiTelemetry("strip_writer", "open", outcome = "aborted", errorCode = "INCOMPLETE_FIELD")
                showTransientNotice(WRITER_WHOLE_FIELD_UNREADABLE)
                return@launch
            }
            val text = InputBufferBorder.scrub(whole.text, field.pkg)
            // An undelivered draft stays pending; the new Writer keeps it one Undo away.
            WriterHandoff.setLaunchContext(
                WriterHandoff.LaunchContext(
                    hostPackage = field.pkg,
                    hostFieldId = field.fieldId,
                    originalText = text,
                    caretStart = minOf(whole.selStart, whole.selEnd).coerceIn(0, text.length),
                    caretEnd = maxOf(whole.selStart, whole.selEnd).coerceIn(0, text.length),
                    profile = currentProfile,
                ),
            )
            recordUiTelemetry("strip_writer", "open", settingSummary = "${WritingArchiveHelper.countWords(text)}w")
            startWriterActivity()
        }
    }

    override fun onApplyPendingWriterDraft() {
        if (!writerFieldEligible()) {
            showTransientNotice("Writer draft blocked in this field")
            return
        }
        val pending = WriterHandoff.peekPendingReturn() ?: return
        val ic = currentInputConnection ?: return
        composingWord.finish(ic)
        val field = WriterField(ic)
        tapStream.putWhole(pending.editedText)
        startWriterReturnJob {
            val result = field.editing().rewriteWhole(pending.editedText) { true }
            if (!field.live()) return@startWriterReturnJob
            // The rewrite may have changed the field or its selection whatever its outcome says.
            invalidateLocalTypingState()
            rememberWriterReturn(result)
            when (result.outcome) {
                Rewrite.MATCHES, Rewrite.APPLIED -> {
                    WriterHandoff.clearPendingReturnIfMatches(pending)
                    recordUiTelemetry("strip_writer_return", "insert_manual")
                    showTransientNotice("Updated from McPhee Writer")
                    refreshCursorAndSuggestions(ic)
                    scheduleAnalyze(delayMs = 0L)
                }
                else -> {
                    scheduleSuggestionRefresh(delayMs = 0L)
                    scheduleAnalyze(delayMs = 0L)
                    recordUiTelemetry("strip_writer_return", "insert_manual", outcome = "failed", errorCode = result.outcome.name)
                    showTransientNotice(
                        if (result.outcome == Rewrite.INCOMPLETE) {
                            WRITER_WHOLE_FIELD_UNREADABLE
                        } else {
                            "Could not verify Writer draft — tap Apply Writer to retry"
                        },
                    )
                }
            }
        }
    }

    /**
     * Delivers a Writer draft when the input view starts in the editor
     * [WriterHandoff.autoReturnGate] gives it: the first editor another app starts after Send Back,
     * when it is the draft's own field. It writes only while that field still holds exactly the
     * text Writer opened with, proves the field by reading alone (an automatic step never selects),
     * and counts as delivered only when a whole-field read after the settle interval shows the
     * draft. Anything else keeps the draft for Apply Writer.
     */
    private fun maybeApplyPendingWriterReturn() {
        writerReturnJob?.cancel()
        writerReturnJob = null
        val pending = WriterHandoff.peekPendingReturn() ?: return
        if (!WriterHandoff.autoReturnGate.allows(pending) || !writerFieldEligible()) return
        val ic = currentInputConnection ?: return
        composingWord.finish(ic)
        val field = WriterField(ic)
        tapStream.putWhole(pending.editedText)
        startWriterReturnJob {
            val first = field.editing().rewriteWhole(pending.editedText, passive = true) { it == pending.originalText }
            if (!field.live()) return@startWriterReturnJob
            // The rewrite may have changed the field or its selection whatever its outcome says.
            invalidateLocalTypingState()
            scheduleSuggestionRefresh(delayMs = 0L)
            scheduleAnalyze(delayMs = 0L)
            rememberWriterReturn(first)
            when (first.outcome) {
                Rewrite.MATCHES -> {
                    confirmWriterReturn(pending)
                    return@startWriterReturnJob
                }
                Rewrite.APPLIED -> Unit
                Rewrite.DECLINED -> return@startWriterReturnJob
                else -> {
                    recordUiTelemetry("strip_writer_return", "auto_apply", outcome = "failed", errorCode = first.outcome.name)
                    return@startWriterReturnJob
                }
            }
            // A host can reset the box while its activity resumes, after the write read back fine.
            delay(WRITER_RETURN_SETTLE_MS)
            if (!field.live() || WriterHandoff.peekPendingReturn() != pending) return@startWriterReturnJob
            val settled = field.editing().readWhole(passive = true)
            if (!field.live() || WriterHandoff.peekPendingReturn() != pending) return@startWriterReturnJob
            if (settled != null && InputBufferBorder.scrub(settled.text, field.pkg) == pending.editedText) {
                confirmWriterReturn(pending)
            } else {
                recordUiTelemetry("strip_writer_return", "auto_apply_unconfirmed", outcome = "unconfirmed")
            }
        }
    }

    private fun confirmWriterReturn(pending: WriterHandoff.PendingReturn) {
        WriterHandoff.clearPendingReturnIfMatches(pending)
        recordUiTelemetry("strip_writer_return", "auto_apply")
        showTransientNotice("Updated from McPhee Writer")
        invalidateLocalTypingState()
        scheduleSuggestionRefresh(delayMs = 0L)
        scheduleAnalyze(delayMs = 0L)
    }

    private fun refreshLayoutStatsAsync() {
        val repo = telemetryRepository ?: return
        if (!isUserUnlocked()) return
        layoutStatsJob?.cancel()
        layoutStatsJob = serviceScope.launch {
            val loaded = runCatching { repo.loadLayoutTelemetryStats() }.getOrNull() ?: return@launch
            latestLayoutStats = loaded
            renderLayoutSwitcher()
        }
    }

    override fun onToggleClipboardPanel() {
        lastSwipeState = null
        val opening = drawerMode != DrawerMode.CLIPBOARD
        drawerMode = if (!opening) DrawerMode.KEYS else DrawerMode.CLIPBOARD
        if (drawerMode == DrawerMode.CLIPBOARD) {
            clipboardRepository?.captureCurrentClipboard(currentPackageName)
        }
        recordUiTelemetry("strip_clip", if (opening) "open" else "close")
        syncDrawerVisibility()
        renderUi()
    }

    override fun onOpenSettings() {
        if (!isUserUnlocked()) return
        recordUiTelemetry("panel_settings", "open")
        setAsideVoiceDictation()
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    override fun onToggleLayoutChanger() {
        lastSwipeState = null
        val opening = drawerMode != DrawerMode.KEYS || !layoutChangerOpen
        if (opening) {
            drawerMode = DrawerMode.KEYS
            layoutChangerOpen = true
            refreshLayoutStatsAsync()
        } else {
            layoutChangerOpen = false
        }
        prefsStore.layoutChangerOpen = layoutChangerOpen
        recordUiTelemetry(
            "strip_layout_changer",
            if (opening) "open" else "close",
            settingSummary = prefsStore.qwertyDesign.id,
        )
        syncDrawerVisibility()
        renderUi()
    }

    override fun onQuickSwapPreviousLayout() {
        val target = KeyboardChangerState.swapTargetFor(
            current = prefsStore.qwertyDesign,
            previous = prefsStore.previousQwertyDesign,
        ) ?: return
        switchQwertyDesignLive(target, controlName = "strip_layout_quick_swap", action = "swap_prev")
    }

    override fun onSelectQwertyDesign(design: PrefsStore.QwertyDesign) {
        if (prefsStore.qwertyDesign == design) {
            ensureQwertyVisibleIfNeeded()
            return
        }
        switchQwertyDesignLive(design, controlName = "layout_changer_design", action = "select")
    }

    override fun onStepQwertyDesign(delta: Int) {
        val next = KeyboardChangerState.stepDesign(prefsStore.qwertyDesign, delta)
        switchQwertyDesignLive(
            next,
            controlName = "layout_changer_step",
            action = if (delta >= 0) "next" else "prev",
        )
    }

    override fun onSwapPreviousDesign() {
        val target = KeyboardChangerState.swapTargetFor(
            current = prefsStore.qwertyDesign,
            previous = prefsStore.previousQwertyDesign,
        ) ?: return
        switchQwertyDesignLive(target, controlName = "layout_changer_swap_prev", action = "swap_prev")
    }

    override fun onTogglePinDesign(design: PrefsStore.QwertyDesign) {
        val nowPinned = prefsStore.togglePinned(design)
        recordUiTelemetry(
            "layout_changer_pin",
            if (nowPinned) "pin" else "unpin",
            settingSummary = design.id,
        )
        renderLayoutSwitcher()
    }

    override fun onTrainDesign(design: PrefsStore.QwertyDesign) {
        recordUiTelemetry("layout_changer_train", "open", settingSummary = design.id)
        val intent = Intent(this, KeyboardTrainerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(KeyboardTrainerActivity.EXTRA_LAYOUT_A, design.id)
        }
        runCatching { startActivity(intent) }
            .onFailure { err -> Log.e(TAG, "OPEN_TRAINER_FAILED err=${err.javaClass.simpleName}", err) }
    }

    override fun onSelectHeightPreset(preset: PrefsStore.HeightPreset) {
        if (prefsStore.heightPreset == preset) return
        prefsStore.heightPreset = preset
        recordUiTelemetry("layout_changer_height", "select", settingSummary = preset.id)
    }

    override fun onSelectTouchAdaptMode(mode: PrefsStore.TouchAdaptMode) {
        if (prefsStore.touchAdaptMode == mode) return
        prefsStore.touchAdaptMode = mode
        recordUiTelemetry("layout_changer_touch_adapt", "select", settingSummary = mode.id)
    }

    override fun onToggleNumberRow() {
        val next = !prefsStore.numberRowEnabled
        prefsStore.numberRowEnabled = next
        recordUiTelemetry("layout_changer_number_row", if (next) "enable" else "disable")
    }

    override fun onToggleToolRow() {
        val next = !prefsStore.showToolRow
        prefsStore.showToolRow = next
        recordUiTelemetry("layout_changer_tool_row", if (next) "enable" else "disable")
    }

    override fun onToggleSuggestionRow() {
        val next = !prefsStore.showSuggestionRow
        prefsStore.showSuggestionRow = next
        recordUiTelemetry("layout_changer_suggestion_row", if (next) "enable" else "disable")
    }

    override fun onToggleAlphabeticalWithinKey() {
        val next = !prefsStore.alphabeticalWithinKey
        prefsStore.alphabeticalWithinKey = next
        recordUiTelemetry("layout_changer_alphabetical_keys", if (next) "enable" else "disable")
    }

    override fun onToggleSpreadKeyLetters() {
        val next = !prefsStore.spreadKeyLetters
        prefsStore.spreadKeyLetters = next
        recordUiTelemetry("layout_changer_spread_keys", if (next) "enable" else "disable")
    }

    override fun onToggleVowelAccent() {
        val next = !prefsStore.vowelAccentEnabled
        prefsStore.vowelAccentEnabled = next
        recordUiTelemetry("layout_changer_vowel_accent", if (next) "enable" else "disable")
    }

    override fun onToggleMuteRareLetters() {
        val next = !prefsStore.muteRareLetters
        prefsStore.muteRareLetters = next
        recordUiTelemetry("layout_changer_mute_rare", if (next) "enable" else "disable")
    }

    override fun onToggleAlwaysUppercaseKeys() {
        val next = !prefsStore.alwaysUppercaseKeys
        prefsStore.alwaysUppercaseKeys = next
        recordUiTelemetry("layout_changer_always_caps", if (next) "enable" else "disable")
    }

    override fun onToggleSlideTyping() {
        val next = !prefsStore.slideTypingEnabled
        prefsStore.slideTypingEnabled = next
        recordUiTelemetry("layout_changer_slide", if (next) "enable" else "disable")
    }

    override fun onToggleAutoCorrect() {
        val next = !prefsStore.autoCorrectEnabled
        prefsStore.autoCorrectEnabled = next
        recordUiTelemetry("layout_changer_autocorrect", if (next) "enable" else "disable")
    }

    override fun onToggleAutoCap() {
        val next = !prefsStore.autoCapEnabled
        prefsStore.autoCapEnabled = next
        recordUiTelemetry("layout_changer_autocap", if (next) "enable" else "disable")
    }

    override fun onToggleHaptics() {
        val next = !prefsStore.hapticsEnabled
        prefsStore.hapticsEnabled = next
        recordUiTelemetry("layout_changer_haptics", if (next) "enable" else "disable")
    }

    override fun onCloseLayoutChanger() {
        if (!layoutChangerOpen) return
        layoutChangerOpen = false
        prefsStore.layoutChangerOpen = false
        recordUiTelemetry("layout_changer_done", "close", settingSummary = prefsStore.qwertyDesign.id)
        syncDrawerVisibility()
        renderUi()
    }

    private fun switchQwertyDesignLive(
        design: PrefsStore.QwertyDesign,
        controlName: String,
        action: String,
    ) {
        lastSwipeState = null
        prefsStore.qwertyDesign = design
        ensureQwertyVisibleIfNeeded()
        recordUiTelemetry(controlName, action, settingSummary = design.id)
    }

    private fun ensureQwertyVisibleIfNeeded() {
        val kb = keyboardView ?: return
        if (kb.currentLayout != KeyboardLayout.QWERTY) {
            kb.setLayout(KeyboardLayout.QWERTY)
            pendingLayout = KeyboardLayout.QWERTY
        }
    }

    /** Writes or deletes the stored draft; a failure is logged and shown. */
    private fun saveVoiceDraft(draft: VoiceDraft?) {
        if (voiceDraftStore.save(draft)) return
        Log.e(TAG, "VOICE_DRAFT_WRITE_FAILED delete=${draft == null}")
        showTransientNotice(if (draft == null) "Voice draft not deleted from storage" else "Voice draft not saved")
    }

    /**
     * Something else took over: a field change, a key, a slide, Writer, Settings. Words spoken and
     * words still being recognized wait for Insert here. In a private field they stay hidden, and
     * only Cancel discards them.
     */
    private fun setAsideVoiceDictation() {
        activeVoiceAnchor = null
        voiceController?.setAside()
    }

    /** What this field may show of the dictation: in a private field, nothing. */
    private fun shownVoiceSession(): VoiceSessionSnapshot =
        if (isSensitiveFieldSession()) VoiceSessionSnapshot() else voiceSession

    private fun voiceDeckMode(): VoiceDeckMode =
        VoiceDeckPlanner.mode(shownVoiceSession(), prefsStore.showSuggestionRow)

    /** Until the word list has loaded no word counts as ordinary, and each keeps the capital it came with. */
    private fun isOrdinaryDictatedWord(word: String): Boolean =
        SharedHunspellCache.loaded?.let { VoiceTextFormatter.isOrdinaryWord(word, it.dict2026) } == true

    /** One row per dictation, however it ended: counts and times, and none where content is withheld. */
    private fun recordVoiceDictation(
        dictation: VoiceSessionSnapshot,
        outcome: String,
        errorCode: String?,
        operationId: String? = null,
        insertedAtMs: Long? = null,
    ) {
        // Showing the last dictation again is not another dictation.
        if (dictation.origin == VoiceDraftOrigin.LAST_DICTATION) return
        if (!shouldRecordTelemetry()) return
        telemetryRepository?.recordVoiceDictation(
            sessionToken = telemetrySessionToken.takeIf { telemetrySessionOpen && it > 0L },
            dictation = dictation.toRecord(outcome, errorCode, operationId, insertedAtMs, effectiveQwertyDesign().id),
        )
    }

    override fun onToggleVoiceInput() {
        if (!isUserUnlocked()) {
            recordUiTelemetry("voice_dictation", "toggle", outcome = "aborted", errorCode = "DEVICE_LOCKED")
            showTransientNotice("Voice available after unlock")
            return
        }
        if (currentFieldIsPassword) {
            recordUiTelemetry("voice_dictation", "toggle", outcome = "aborted", errorCode = "PASSWORD_FIELD")
            showTransientNotice("Voice disabled in password field")
            return
        }
        if (currentFieldIsIncognito || currentFieldSawSensitivePaste) {
            recordUiTelemetry("voice_dictation", "toggle", outcome = "aborted", errorCode = "PRIVATE_FIELD")
            showTransientNotice("Voice disabled in private field")
            return
        }
        val vc = voiceController ?: return
        if (voiceDeckMode() != VoiceDeckMode.HIDDEN) {
            if (voiceSession.setAside) onShowVoiceDeck() else onToggleVoicePause()
            return
        }
        if (!vc.hasRecordAudioPermission()) {
            recordUiTelemetry("voice_dictation", "toggle", outcome = "aborted", errorCode = "VOICE_PERMISSION")
            showTransientNotice("Mic permission needed")
            launchMicPermissionRequest()
            return
        }
        val ic = currentInputConnection ?: run {
            recordUiTelemetry("voice_dictation", "toggle", outcome = "aborted", errorCode = "NO_INPUT_CONNECTION")
            showTransientNotice("No active text field")
            return
        }
        if (drawerMode != DrawerMode.KEYS) {
            drawerMode = DrawerMode.KEYS
            syncDrawerVisibility()
        }
        clearTransientNotice(render = false)
        val recoveredDraft = voiceDraftStore.draft
        if (recoveredDraft != null) {
            // Nothing records which field an earlier process's draft was spoken for, so it opens
            // paused and reaches this field only through an explicit Insert here.
            if (vc.showPaused(recoveredDraft.toSegments(), VoiceDraftOrigin.RECOVERED, timing = null)) {
                recordUiTelemetry("voice_dictation", "recover_draft")
            }
            return
        }
        composingWord.finish(ic)
        val startTarget = readVoiceTargetSnapshot(ic)
        when (val check = TextEditPlanner.verifyVoiceStartTarget(startTarget)) {
            is TextEditPlanner.VoiceTargetVerification.Rejected -> {
                Log.w(TAG, "VOICE_START_ABORTED reason=${check.reason}")
                recordUiTelemetry("voice_dictation", "start", outcome = "aborted", errorCode = check.reason)
                showTransientNotice(check.userMessage)
                return
            }
            TextEditPlanner.VoiceTargetVerification.Verified -> Unit
        }
        val verifiedStart = startTarget!!
        if (vc.start()) {
            recordUiTelemetry("voice_dictation", "start")
            activeVoiceAnchor = VoiceSessionAnchor(
                sessionId = vc.activeSessionId,
                inputConnection = ic,
                packageName = currentPackageName,
                fieldId = currentFieldId,
                target = verifiedStart,
            )
        }
    }

    override fun onInsertVoiceInput() {
        val vc = voiceController ?: return
        if (!vc.isListening) return
        if (activeVoiceAnchor == null) {
            // Insert here: the words go to the field and cursor shown now, checked again on arrival.
            val ic = currentInputConnection ?: run {
                recordUiTelemetry("voice_dictation", "insert", outcome = "aborted", errorCode = "NO_INPUT_CONNECTION")
                showTransientNotice("No active text field")
                return
            }
            composingWord.finish(ic)
            val target = readVoiceTargetSnapshot(ic)
            when (val check = TextEditPlanner.verifyVoiceStartTarget(target)) {
                is TextEditPlanner.VoiceTargetVerification.Rejected -> {
                    Log.w(TAG, "VOICE_INSERT_ABORTED reason=${check.reason}")
                    recordUiTelemetry("voice_dictation", "insert", outcome = "aborted", errorCode = check.reason)
                    showTransientNotice(check.userMessage)
                    return
                }
                TextEditPlanner.VoiceTargetVerification.Verified -> Unit
            }
            activeVoiceAnchor = VoiceSessionAnchor(
                sessionId = vc.activeSessionId,
                inputConnection = ic,
                packageName = currentPackageName,
                fieldId = currentFieldId,
                target = target!!,
            )
        }
        recordUiTelemetry("voice_dictation", "insert")
        vc.stop()
    }

    override fun onToggleVoicePause() {
        val vc = voiceController ?: return
        if (!vc.isListening) return
        if (voiceSession.state == VoiceSessionState.PAUSED || voiceSession.state == VoiceSessionState.INTERRUPTED) {
            recordUiTelemetry("voice_dictation", "resume")
            vc.resume()
        } else {
            recordUiTelemetry("voice_dictation", "pause")
            vc.pause()
        }
    }

    override fun onUndoVoiceSegment() {
        val vc = voiceController ?: return
        if (vc.undoLastSegment()) {
            recordUiTelemetry("voice_dictation", "undo_segment")
        }
    }

    override fun onCancelVoiceInput() {
        recordUiTelemetry("voice_dictation", "cancel")
        voiceController?.cancel()
    }

    override fun onShowVoiceDeck() {
        recordUiTelemetry("voice_dictation", "show_deck")
        voiceController?.bringBack()
    }

    override fun onOpenLastDictation() {
        val last = voiceDraftStore.lastDictation ?: return
        if (voiceController?.showPaused(listOf(last), VoiceDraftOrigin.LAST_DICTATION, timing = null) == true) {
            recordUiTelemetry("voice_dictation", "show_last")
        }
    }

    private fun launchMicPermissionRequest() {
        if (!isUserUnlocked()) return
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
            putExtra(SettingsActivity.EXTRA_REQUEST_MIC_PERMISSION, true)
        }
        runCatching { startActivity(intent) }
            .onFailure { err ->
                Log.e(TAG, "MIC_PERMISSION_LAUNCH_FAILED err=${err.javaClass.simpleName}")
            }
    }

    /**
     * Inserts a finished dictation at the cursor it was anchored to, then reads the field once. Only
     * a field that reads exactly as before keeps the words on the deck: nothing was inserted. After
     * any change the draft leaves the deck, so Insert cannot repeat it unasked, and stays available
     * as the last dictation.
     */
    private fun commitVoiceDictation(finished: VoiceSessionSnapshot) {
        val anchor = activeVoiceAnchor
        activeVoiceAnchor = null
        fun keepOnDeck(notice: String) {
            voiceController?.showPaused(finished.segments, finished.origin, finished.timing)
            showTransientNotice(notice)
        }
        fun abort(reason: String, notice: String) {
            Log.w(TAG, "VOICE_COMMIT_ABORTED reason=$reason")
            recordUiTelemetry("voice_dictation", "insert", outcome = "aborted", errorCode = reason)
            keepOnDeck(notice)
        }
        if (isSensitiveFieldSession()) return abort("PRIVATE_FIELD", "Not inserted in private field; dictation kept")
        val ic = currentInputConnection ?: return abort("NO_INPUT_CONNECTION", "No active text field; dictation kept")
        val sameField = anchor != null &&
            anchor.sessionId == finished.sessionId &&
            ic === anchor.inputConnection &&
            currentPackageName == anchor.packageName &&
            currentFieldId == anchor.fieldId
        // The words were meant for another field or cursor; only Insert here sends them here.
        if (!sameField) return abort("target_not_anchored", "Field changed; dictation kept")
        val live = readVoiceTargetSnapshot(ic)
        val check = TextEditPlanner.verifyVoiceCommitTarget(anchor.target, live)
        if (check is TextEditPlanner.VoiceTargetVerification.Rejected) return abort(check.reason, check.userMessage)
        val target = live!!

        val spoken = finished.draft.text
        val before = target.beforeSnippet
        val after = target.afterSnippet
        val formatted = VoiceTextFormatter.formatDictationInsertion(
            spokenText = spoken,
            textBeforeCursor = before,
            appendTrailingSpace = TextEditPlanner.shouldAppendTrailingSpace(after),
            isOrdinaryWord = ::isOrdinaryDictatedWord,
        )
        val withheld = isContentWithheld() || finished.segments.any { it.withheld }
        // Words spoken where nothing is recorded are not recorded here either, like a private clip.
        if (withheld && !isContentWithheld()) markSensitivePasteForCurrentField(reason = "withheld_dictation")
        val operationId = TelemetryIds.newOperationId("voice")
        val inFlightCarets = pendingExpectedSelections.carets()
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        clearAutoInsertedSpace()
        lastSwipeState = null
        lastAutoCorrectState = null
        lastRevertedAutoCorrect = null
        clearActiveSuggestions()
        suppressedReSuggest = null
        activeTapTrace.clear()
        tapStream.putWhole(formatted)
        invalidateLocalTypingState()

        composingWord.finish(ic)
        val accepted = ic.commitText(formatted, 1)
        val post = if (accepted) readVoiceTargetSnapshot(ic) else null
        val outcome = if (accepted) {
            TextEditPlanner.judgeVoiceInsert(target, formatted, post)
        } else {
            TextEditPlanner.ReplacementOutcome.EDITOR_REJECTED
        }
        recordCorrectionTelemetry(
            kind = "voice_commit",
            operationId = operationId,
            beforeWord = SwipeTextHelper.extractPreviousWord(before),
            afterWord = spoken,
            contextBefore = before,
            contextAfter = after,
            outcome = outcome.code,
            errorCode = outcome.errorCode,
        )
        editSession.afterWrite(outcome.editorAccepted)
        if (outcome != TextEditPlanner.ReplacementOutcome.APPLIED) {
            Log.w(TAG, "VOICE_COMMIT_NOT_VERIFIED outcome=${outcome.name} chars=${formatted.length}")
        }
        if (!accepted || outcome == TextEditPlanner.ReplacementOutcome.NO_OP) {
            return keepOnDeck("Nothing inserted; dictation kept")
        }

        if (!voiceDraftStore.moveDraftToLast(VoiceSegment(spoken, withheld = withheld))) {
            Log.e(TAG, "VOICE_DRAFT_WRITE_FAILED move=true")
            showTransientNotice("Voice draft not deleted from storage")
        }
        recordVoiceDictation(finished, outcome.code, outcome.errorCode, operationId, insertedAtMs = System.currentTimeMillis())
        if (outcome == TextEditPlanner.ReplacementOutcome.APPLIED) {
            setUndoRecord(TextEditPlanner.voiceInsertUndo(target, formatted, post), operationId)
            if (formatted.endsWith(" ")) {
                markAutoInsertedSpace(
                    buildPostEditAnchor(
                        preCaret = target.selStart,
                        deletedBefore = 0,
                        insertedText = formatted,
                        expectedPrecedingText = formatted.takeLast(32),
                        echoGraceMs = AUTO_SPACE_SELECTION_GRACE_MS,
                        inFlight = inFlightCarets + target.selEnd,
                    ),
                )
            }
        } else {
            showTransientNotice("Insert not verified; kept as last dictation")
        }
        currentFieldLooksEmpty = false
        shiftState.onCharacterCommitted()
        updateShiftDisplay()
        maybeAutoShift()
        refreshCursorWordContext(ic)
        renderStrip()
        scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
    }

    override fun onDismissTransientNotice() {
        clearTransientNotice(render = true)
    }

    // ---- McpheePanelView.Listener ----

    override fun onClosePanel() {
        drawerMode = DrawerMode.KEYS
        syncDrawerVisibility()
        renderUi()
    }

    override fun onSelectProfile(profile: String) {
        val nextProfile = PrefsStore.normalizeProfile(profile)
        // A session records one profile, the one typing in it used.
        val splitSession = telemetrySessionOpen && nextProfile != currentProfile
        if (splitSession) closeTelemetrySession(currentInputConnection, closeReason = "profile_change")
        currentProfile = nextProfile
        if (splitSession) openTelemetrySessionIfNeeded(openReason = "profile_change")
        prefsStore.setProfileForPackage(currentPackageName, currentProfile)
        resetAnalysisDedupe()
        scheduleSuggestionRefresh(delayMs = 0L)
        scheduleAnalyze(delayMs = 0L, force = true)
    }

    override fun onRecheck() {
        latestOriginReport = null
        resetAnalysisDedupe()
        refreshDictSummary()
        scheduleAnalyze(delayMs = 0L, force = true)
    }

    override fun onFixSpaces() {
        val ic = currentInputConnection ?: return
        val extracted = readExtractedText(ic) ?: run {
            showTransientNotice("Cannot read field text")
            return
        }
        val currentText = extracted.text?.toString() ?: return
        val cleaned = SpaceCleaner.clean(currentText)
        if (cleaned.changeCount == 0 || cleaned.text == currentText) {
            showTransientNotice("Spaces already clean")
            return
        }
        val edit = applyFullRewrite(
            ic = ic,
            beforeText = currentText,
            caretStart = extracted.selectionStart,
            caretEnd = extracted.selectionEnd,
            afterText = cleaned.text,
        )
        if (edit.accepted) showTransientNotice("Fixed ${cleaned.changeCount} spacing issue(s)")
    }

    override fun onJumpPrevIssue() {
        jumpToAdjacentIssue(direction = -1)
    }

    override fun onJumpNextIssue() {
        jumpToAdjacentIssue(direction = +1)
    }

    override fun onFixAll() {
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        val ic = currentInputConnection ?: return
        val extracted = readExtractedText(ic) ?: return
        val currentText = extracted.text?.toString() ?: return
        val selStart = extracted.selectionStart
        val selEnd = extracted.selectionEnd

        serviceScope.launch {
            try {
                val plan = engine.planLocalFix(currentText, currentProfile)
                // The field was left: its text, maybe private, must not be recorded with another field's.
                if (currentInputConnection !== ic) return@launch
                if (plan.text == currentText) return@launch
                val opId = TelemetryIds.newOperationId("fa")
                val edit = applyFullRewrite(ic, currentText, selStart, selEnd, plan.text, operationId = opId)
                recordCorrectionTelemetry(
                    kind = "fix_all_accepted",
                    beforeWord = "${plan.wordChangeCount}w/${plan.spaceRuns}s",
                    afterWord = plan.text.take(64),
                    operationId = opId,
                    outcome = edit.outcome,
                    errorCode = edit.errorCode,
                )
                scheduleAnalyze(delayMs = 0L)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "Fix-all failed: ${t.javaClass.simpleName}")
            }
        }
    }

    override fun onApplyFix(issue: McPheeIssue, fix: McPheeFix) {
        val expected = if (fix.start == issue.start && fix.end == issue.end) {
            issue.value
        } else {
            TextEditPlanner.sliceOrNull(lastAnalyzedText, fix.start, fix.end)
        }
        val rank = issue.suggestions.indexOfFirst { it.to == fix.to }.takeIf { it >= 0 }
        val opId = TelemetryIds.newOperationId("pf")
        val edit = applySpanEdit(fix.start, fix.end, expected, fix.to, operationId = opId)
        recordCorrectionTelemetry(
            kind = "panel_fix_accepted",
            beforeWord = issue.value,
            afterWord = fix.to,
            offered = issue.suggestions.map { it.to },
            chosenRank = rank,
            operationId = opId,
            outcome = edit.outcome,
            errorCode = edit.errorCode,
        )
        recordUiTelemetry("panel_issue_fix", "apply", proseSummary = "${issue.value}->${fix.to}", outcome = edit.outcome, errorCode = edit.errorCode, operationId = opId)
    }

    override fun onJumpOccurrence(issue: McPheeIssue) {
        jumpToNextOccurrence(issue)
    }

    override fun onAddCustomWord(word: String) {
        if (refusePersonalEdit("panel_dict", "add")) return
        val pk = personalKnowledgeStore
        if (pk != null) {
            pk.addCustomWord(word)
            val opId = TelemetryIds.newOperationId("da")
            recordCorrectionTelemetry(kind = "dict_add", beforeWord = word, afterWord = word, operationId = opId)
            recordUiTelemetry("panel_dict", "add", proseSummary = word, operationId = opId)
            scheduleAnalyze(delayMs = 0L, force = true)
            return
        }
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        serviceScope.launch {
            runCatching { engine.addCustomWord(word) }
                .onFailure { Log.e(TAG, "addCustomWord failed: ${it.javaClass.simpleName}") }
            refreshDictSummary()
            scheduleAnalyze(delayMs = 0L)
        }
    }

    override fun isUndecidedWord(word: String): Boolean {
        val suggester = SwipeEngineHolder.suggesterOrNull() ?: return false
        val presses = tapStream.pickedPressesOf(word)
        val offered = if (presses.isEmpty()) emptyList() else suggester.suggest(word, presses = presses).map { it.word }
        return suggester.isUndecidedWord(word, presses, offered)
    }

    override fun onRemoveCustomWord(word: String) {
        if (refusePersonalEdit("panel_dict", "remove")) return
        recordUiTelemetry("panel_dict", "remove", proseSummary = word)
        val pk = personalKnowledgeStore
        if (pk != null) {
            pk.removeCustomWord(word)
            scheduleAnalyze(delayMs = 0L, force = true)
            return
        }
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        serviceScope.launch {
            runCatching { engine.removeCustomWord(word) }
                .onFailure { Log.e(TAG, "removeCustomWord failed: ${it.javaClass.simpleName}") }
            refreshDictSummary()
            scheduleAnalyze(delayMs = 0L)
        }
    }

    override fun onIgnoreWord(word: String) {
        if (refusePersonalEdit("panel_dict", "ignore")) return
        val pk = personalKnowledgeStore
        if (pk != null) {
            pk.ignoreWord(word)
            val opId = TelemetryIds.newOperationId("di")
            recordCorrectionTelemetry(kind = "dict_ignore", beforeWord = word, afterWord = word, operationId = opId)
            recordUiTelemetry("panel_dict", "ignore", proseSummary = word, operationId = opId)
            scheduleAnalyze(delayMs = 0L, force = true)
            return
        }
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        serviceScope.launch {
            runCatching { engine.ignoreWord(word) }
                .onFailure { Log.e(TAG, "ignoreWord failed: ${it.javaClass.simpleName}") }
            refreshDictSummary()
            scheduleAnalyze(delayMs = 0L)
        }
    }

    override fun onUnignoreWord(word: String) {
        if (refusePersonalEdit("panel_dict", "unignore")) return
        recordUiTelemetry("panel_dict", "unignore", proseSummary = word)
        val pk = personalKnowledgeStore
        if (pk != null) {
            pk.unignoreWord(word)
            scheduleAnalyze(delayMs = 0L, force = true)
            return
        }
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        serviceScope.launch {
            runCatching { engine.unignoreWord(word) }
                .onFailure { Log.e(TAG, "unignoreWord failed: ${it.javaClass.simpleName}") }
            refreshDictSummary()
            scheduleAnalyze(delayMs = 0L)
        }
    }

    override fun onUnignoreAll() {
        if (refusePersonalEdit("panel_dict", "unignore_all")) return
        recordUiTelemetry("panel_dict", "unignore_all")
        val pk = personalKnowledgeStore
        if (pk != null) {
            pk.unignoreAll()
            scheduleAnalyze(delayMs = 0L, force = true)
            return
        }
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        serviceScope.launch {
            runCatching { engine.unignoreAll() }
                .onFailure { Log.e(TAG, "unignoreAll failed: ${it.javaClass.simpleName}") }
            refreshDictSummary()
            scheduleAnalyze(delayMs = 0L)
        }
    }

    override fun onIgnoreRepeat(norm: String) {
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        recordUiTelemetry("panel_dict", "ignore_repeat", proseSummary = norm)
        serviceScope.launch {
            runCatching { engine.ignoreRepeat(norm) }
                .onFailure { Log.e(TAG, "ignoreRepeat failed: ${it.javaClass.simpleName}") }
            resetAnalysisDedupe()
            scheduleAnalyze(delayMs = 0L, force = true)
        }
    }

    override fun onMarkNotRare(word: String) {
        if (refusePersonalEdit("panel_dict", "mark_not_rare")) return
        val pk = personalKnowledgeStore
        if (pk != null) {
            pk.markNotRare(word)
            val opId = TelemetryIds.newOperationId("nr")
            recordCorrectionTelemetry(kind = "dict_not_rare", beforeWord = word, afterWord = word, operationId = opId)
            recordUiTelemetry("panel_dict", "mark_not_rare", proseSummary = word, operationId = opId)
            scheduleAnalyze(delayMs = 0L, force = true)
            return
        }
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        serviceScope.launch {
            runCatching { engine.markNotRare(word) }
                .onFailure { Log.e(TAG, "markNotRare failed: ${it.javaClass.simpleName}") }
            refreshDictSummary()
            scheduleAnalyze(delayMs = 0L)
        }
    }

    override fun onUnmarkNotRare(word: String) {
        if (refusePersonalEdit("panel_dict", "unmark_not_rare")) return
        recordUiTelemetry("panel_dict", "unmark_not_rare", proseSummary = word)
        val pk = personalKnowledgeStore
        if (pk != null) {
            pk.unmarkNotRare(word)
            scheduleAnalyze(delayMs = 0L, force = true)
            return
        }
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        serviceScope.launch {
            runCatching { engine.unmarkNotRare(word) }
                .onFailure { Log.e(TAG, "unmarkNotRare failed: ${it.javaClass.simpleName}") }
            refreshDictSummary()
            scheduleAnalyze(delayMs = 0L)
        }
    }

    override fun onConvertCaps(styleId: String) {
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        val ic = currentInputConnection ?: return
        val extracted = readExtractedText(ic) ?: return
        val currentText = extracted.text?.toString() ?: return
        val selStart = extracted.selectionStart
        val selEnd = extracted.selectionEnd

        serviceScope.launch {
            try {
                val res = engine.convertCaps(currentText, styleId, currentProfile)
                if (res.text != currentText) {
                    applyFullRewrite(ic, currentText, selStart, selEnd, res.text)
                    scheduleAnalyze(delayMs = 0L)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "convertCaps failed: ${t.javaClass.simpleName}")
            }
        }
    }

    override fun onRequestOrigins() {
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        val ic = currentInputConnection ?: return
        val extracted = readExtractedText(ic) ?: return
        val text = extracted.text?.toString() ?: return
        val baseOffset = extracted.startOffset
        serviceScope.launch {
            try {
                latestOriginReport = engine.originReport(text, currentProfile)
                latestOriginSourceText = text
                latestOriginBaseOffset = baseOffset
                renderUi()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "originReport failed: ${t.javaClass.simpleName}")
            }
        }
    }

    override fun onReplaceOriginWord(wordKey: String, replacement: String) {
        val report = latestOriginReport ?: return
        val suggestion = report.suggestions.firstOrNull { it.key == wordKey } ?: return
        val firstSpan = suggestion.spans.firstOrNull() ?: return
        if (firstSpan.size < 2) return
        val expected = TextEditPlanner.sliceOrNull(latestOriginSourceText, firstSpan[0], firstSpan[1])
        val styledReplacement = McPheeThesaurus.matchWordCase(expected ?: wordKey, replacement)
        val opId = TelemetryIds.newOperationId("or")
        val edit = applySpanEdit(
            start = firstSpan[0],
            end = firstSpan[1],
            expectedOriginal = expected,
            replacement = styledReplacement,
            expectedBaseOffset = latestOriginBaseOffset,
            operationId = opId,
        )
        recordUiTelemetry(
            "panel_origins",
            "replace_anglo",
            proseSummary = "${expected ?: wordKey}->$styledReplacement",
            operationId = opId,
            outcome = edit.outcome,
            errorCode = edit.errorCode,
        )
        latestOriginReport = null
        latestOriginSourceText = null
        latestOriginBaseOffset = 0
        onRequestOrigins()
    }

    override fun onOpenSynonymsForWord(word: String) {
        if (currentFieldIsPassword) return
        drawerMode = DrawerMode.MCPHEE_ISSUES
        mcpheePanelView?.openTab(McpheePanelView.Tab.ORIGINS)
        syncDrawerVisibility()
        recordUiTelemetry("active_strip_synonyms", "open", proseSummary = word)
        if (latestOriginReport == null) onRequestOrigins()
        onRequestWordChooser()
    }

    override fun onRequestWordChooser() {
        wordChooserJob?.cancel()
        wordChooserAiJob?.cancel()
        val engine = McPheeRuntimeHolder.engineOrNull()
        val ic = currentInputConnection
        val extracted = ic?.let { readExtractedText(it) }
        val text = extracted?.text?.toString()
        if (engine == null || extracted == null || text == null) {
            wordChooserTarget = null
            wordChooserSourceText = null
            wordChooserBaseOffset = 0
            wordChooserState = McpheePanelView.WordChooserState(
                errorMessage = if (engine == null) "McPhee engine is still loading." else null,
            )
            renderUi()
            return
        }
        val span = McPheeThesaurus.extractTargetWordSpan(text, extracted.selectionStart, extracted.selectionEnd)
        if (span == null) {
            wordChooserTarget = null
            wordChooserSourceText = null
            wordChooserBaseOffset = 0
            wordChooserState = McpheePanelView.WordChooserState()
            renderUi()
            return
        }
        reloadLlmConfig()
        val withheldWhere = contentWithheldWhere()
        val (canAi, aiReason) = when {
            withheldWhere != null -> false to "Contextual AI is disabled $withheldWhere."
            !latestLlmConfig.isConfigured -> false to "Configure an AI endpoint in AI Settings to enable Context (AI)."
            else -> true to null
        }
        wordChooserTarget = span
        wordChooserSourceText = text
        wordChooserBaseOffset = extracted.startOffset
        wordChooserState = McpheePanelView.WordChooserState(
            word = span.word,
            start = span.start,
            end = span.end,
            loading = true,
            canUseAi = canAi,
            aiDisabledReason = latestLlmConfig.unreadable?.takeUnless { isSensitiveFieldSession() } ?: aiReason,
        )
        renderUi()

        wordChooserJob = serviceScope.launch {
            try {
                val res = engine.lookupSynonyms(span.word, span.prevWord)
                if (wordChooserTarget != span) return@launch
                wordChooserState = wordChooserState.copy(
                    loading = false,
                    lookup = res,
                    errorMessage = null,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "wordChooser lookup failed: ${t.javaClass.simpleName}")
                if (wordChooserTarget != span) return@launch
                wordChooserState = wordChooserState.copy(
                    loading = false,
                    lookup = null,
                    errorMessage = "Thesaurus load failed (${t.javaClass.simpleName}).",
                )
            }
            renderUi()
        }
    }

    override fun onRequestContextualSynonyms() {
        val target = wordChooserTarget ?: return
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        if (isContentWithheld() || !isUserUnlocked()) return
        reloadLlmConfig()
        val cfg = latestLlmConfig
        if (!cfg.isConfigured) {
            wordChooserState = wordChooserState.copy(
                canUseAi = false,
                aiError = cfg.unreadable ?: "Configure an AI endpoint in AI Settings first.",
            )
            renderUi()
            return
        }
        wordChooserAiJob?.cancel()
        wordChooserState = wordChooserState.copy(
            aiRunning = true,
            aiError = null,
        )
        renderUi()

        val slotLabel = wordChooserState.lookup?.slotLabel.orEmpty()
        val prompt = McPheeThesaurus.buildContextualSynonymsPrompt(
            word = target.word,
            sentence = target.sentence,
            slotLabel = slotLabel,
        )
        wordChooserAiJob = serviceScope.launch {
            val result = LlmClient.runRawPrompt(cfg, prompt)
            if (wordChooserTarget != target || isContentWithheld()) return@launch
            when (result) {
                is LlmResult.Success -> {
                    val groups = runCatching {
                        engine.normalizeContextualSynonyms(target.word, result.outputText)
                    }.getOrNull()
                    if (groups == null) {
                        wordChooserState = wordChooserState.copy(
                            aiRunning = false,
                            aiError = "Model returned non-JSON contextual synonyms.",
                        )
                    } else if (groups.isEmpty()) {
                        wordChooserState = wordChooserState.copy(
                            aiRunning = false,
                            aiModel = result.model,
                            aiGroups = emptyList(),
                            aiError = "Model returned no usable synonyms.",
                        )
                    } else {
                        wordChooserState = wordChooserState.copy(
                            aiRunning = false,
                            aiModel = result.model,
                            aiGroups = groups,
                            aiError = null,
                        )
                    }
                }
                is LlmResult.Error -> {
                    wordChooserState = wordChooserState.copy(
                        aiRunning = false,
                        aiError = result.userMessage,
                    )
                }
            }
            renderUi()
        }
    }

    override fun onCancelContextualSynonyms() {
        wordChooserAiJob?.cancel()
        wordChooserAiJob = null
        wordChooserState = wordChooserState.copy(aiRunning = false)
        renderUi()
    }

    override fun onApplySynonymChoice(
        word: String,
        start: Int,
        end: Int,
        replacement: String,
        stratum: String,
        fromAi: Boolean,
    ) {
        val expected = TextEditPlanner.sliceOrNull(wordChooserSourceText, start, end) ?: word
        val opId = TelemetryIds.newOperationId(if (fromAi) "sa" else "sy")
        val edit = applySpanEdit(
            start = start,
            end = end,
            expectedOriginal = expected,
            replacement = replacement,
            expectedBaseOffset = wordChooserBaseOffset,
            operationId = opId,
        )
        recordCorrectionTelemetry(
            kind = if (fromAi) "synonym_ai_chosen" else "synonym_chosen",
            beforeWord = word,
            afterWord = replacement,
            operationId = opId,
            outcome = edit.outcome,
            errorCode = edit.errorCode,
        )
        recordUiTelemetry(
            if (fromAi) "word_chooser_ai" else "word_chooser_offline",
            "apply_$stratum",
            proseSummary = "$word->$replacement",
            operationId = opId,
            outcome = edit.outcome,
            errorCode = edit.errorCode,
        )
        if (edit.accepted) {
            wordChooserTarget = null
            wordChooserSourceText = null
            wordChooserState = McpheePanelView.WordChooserState()
            // Its Cancel has just gone from the screen.
            wordChooserAiJob?.cancel()
            wordChooserAiJob = null
            latestOriginReport = null
            drawerMode = DrawerMode.KEYS
            syncDrawerVisibility()
            renderUi()
        } else {
            wordChooserState = wordChooserState.copy(errorMessage = "Text changed (${edit.errorCode}); re-open Origins.")
            renderUi()
        }
    }

    override fun onIgnoreOriginWord(word: String) {
        val engine = McPheeRuntimeHolder.engineOrNull() ?: return
        serviceScope.launch {
            runCatching { engine.ignoreOriginSuggestion(word) }
            latestOriginReport = null
            onRequestOrigins()
        }
    }

    override fun onAiSelectScope(scope: McpheePanelView.AiScope) {
        aiUiState = aiUiState.copy(scope = scope)
        renderUi()
    }

    override fun onAiRunAction(action: LlmAction) {
        if (isContentWithheld() || !isUserUnlocked()) return
        reloadLlmConfig()
        val cfg = latestLlmConfig
        if (!cfg.isConfigured) {
            aiUiState = aiUiState.copy(
                config = cfg,
                errorCode = "LLM_NOT_CONFIGURED",
                errorMessage = "Configure an AI endpoint and model in AI Settings first.",
                errorRetryable = false,
            )
            renderUi()
            return
        }
        val snapshot = captureAiTargetSnapshot(aiUiState.scope)
        if (snapshot == null || snapshot.targetText.isBlank()) {
            aiUiState = aiUiState.copy(
                config = cfg,
                errorCode = "LLM_EMPTY_INPUT",
                errorMessage = "Type or select text first before running ${action.label}.",
                errorRetryable = false,
            )
            renderUi()
            return
        }
        lastAiAction = action
        lastAiTargetSnapshot = snapshot
        aiJob?.cancel()
        aiUiState = aiUiState.copy(
            config = cfg,
            scope = snapshot.scope,
            runningActionLabel = action.label,
            resultActionLabel = null,
            resultText = null,
            errorCode = null,
            errorMessage = null,
        )
        renderUi()

        aiJob = serviceScope.launch {
            val result = LlmClient.runAction(cfg, action, snapshot.targetText)
            if (lastAiTargetSnapshot !== snapshot || isContentWithheld()) {
                return@launch
            }
            aiJob = null
            when (result) {
                is LlmResult.Success -> {
                    Log.i(
                        TAG,
                        "LLM_ACTION_OK action=${action.id} latencyMs=${result.latencyMs} inChars=${snapshot.targetText.length} outChars=${result.outputText.length}",
                    )
                    aiUiState = aiUiState.copy(
                        runningActionLabel = null,
                        resultActionLabel = action.label,
                        resultText = result.outputText,
                        resultModel = result.model,
                        resultLatencyMs = result.latencyMs,
                        resultPreferInsert = action.isInsertDefault,
                        errorCode = null,
                        errorMessage = null,
                    )
                }
                is LlmResult.Error -> {
                    Log.w(
                        TAG,
                        "LLM_ACTION_FAILED code=${result.code} status=${result.httpStatus ?: 0} action=${action.id} inChars=${snapshot.targetText.length}",
                    )
                    aiUiState = aiUiState.copy(
                        runningActionLabel = null,
                        errorCode = result.code,
                        errorMessage = result.userMessage,
                        errorRetryable = result.retryable,
                    )
                }
            }
            renderUi()
        }
    }

    override fun onAiCancel() {
        aiJob?.cancel()
        aiJob = null
        aiUiState = aiUiState.copy(runningActionLabel = null)
        renderUi()
    }

    override fun onAiApplyReplace() {
        applyAiPreview(insertBelow = false)
    }

    override fun onAiApplyInsertBelow() {
        applyAiPreview(insertBelow = true)
    }

    private fun applyAiPreview(insertBelow: Boolean) {
        if (isContentWithheld() || !isUserUnlocked()) return
        val output = aiUiState.resultText ?: return
        val snapshot = lastAiTargetSnapshot ?: return
        val ic = currentInputConnection ?: return
        if (snapshot.packageName != currentPackageName || snapshot.fieldId != currentFieldId) {
            Log.w(TAG, "LLM_APPLY_FIELD_MISMATCH")
            aiUiState = aiUiState.copy(
                errorCode = "LLM_APPLY_STALE",
                errorMessage = "Active field changed while AI was running. Tap Copy to paste manually or Retry.",
                errorRetryable = true,
            )
            renderUi()
            return
        }
        val extracted = readExtractedText(ic)
        val liveText = extracted?.text?.toString()
        if (extracted == null || liveText == null) {
            Log.w(TAG, "LLM_APPLY_NO_EXTRACTED pkg=${currentPackageName ?: "unknown"}")
            aiUiState = aiUiState.copy(
                errorCode = "LLM_APPLY_UNSUPPORTED",
                errorMessage = "Could not verify field contents safely — tap Copy to paste manually.",
                errorRetryable = false,
            )
            renderUi()
            return
        }

        val plan = if (extracted.startOffset != snapshot.baseOffset) {
            null
        } else if (insertBelow) {
            TextEditPlanner.planInsertBelow(
                currentText = liveText,
                currentBaseOffset = extracted.startOffset,
                caretStart = extracted.selectionStart,
                caretEnd = extracted.selectionEnd,
                expectedBaseOffset = snapshot.baseOffset,
                expectedSourceStart = snapshot.spanStart,
                expectedSourceEnd = snapshot.spanEnd,
                expectedSourceText = snapshot.targetText,
                output = output,
            )
        } else {
            TextEditPlanner.planReplacement(
                currentText = liveText,
                caretStart = extracted.selectionStart,
                caretEnd = extracted.selectionEnd,
                start = snapshot.spanStart,
                end = snapshot.spanEnd,
                expectedOriginal = snapshot.targetText,
                replacement = output,
                baseOffset = extracted.startOffset,
            )
        }

        if (plan == null) {
            Log.w(TAG, "LLM_APPLY_STALE liveLen=${liveText.length} snapLen=${snapshot.fullText.length}")
            aiUiState = aiUiState.copy(
                errorCode = "LLM_APPLY_STALE",
                errorMessage = "Field changed while AI was running. Tap Copy to paste manually or Retry.",
                errorRetryable = true,
            )
            renderUi()
            return
        }

        clearAutoInsertedSpace()
        lastSwipeState = null
        lastAutoCorrectState = null
        val edit = replacePlannedVerified(ic, plan)
        val aiOpId = TelemetryIds.newOperationId("ai")
        recordCorrectionTelemetry(
            kind = if (insertBelow) "ai_insert_below" else "ai_replace",
            operationId = aiOpId,
            beforeWord = lastAiAction?.id,
            afterWord = aiUiState.resultModel,
            latencyMs = aiUiState.resultLatencyMs,
            outcome = edit.code,
            errorCode = edit.errorCode,
        )
        if (!edit.editorAccepted) {
            Log.w(TAG, "LLM_APPLY_COMMIT_FAILED outcome=${edit.name} pkg=${currentPackageName ?: "unknown"}")
            val changed = edit == TextEditPlanner.ReplacementOutcome.MISMATCH
            aiUiState = aiUiState.copy(
                errorCode = "LLM_APPLY_FAILED",
                errorMessage = if (changed) "Edit left unexpected text." else "Editor rejected text selection — tap Copy to paste manually.",
                errorRetryable = false,
            )
            renderUi()
            scheduleAnalyze(delayMs = 80L)
            return
        }
        setUndoRecord(plan.undoRecord, aiOpId)
        aiUiState = aiUiState.copy(
            resultText = null,
            resultActionLabel = null,
            errorCode = null,
            errorMessage = null,
        )
        lastAiTargetSnapshot = null
        refreshCursorAndSuggestions(ic)
        refreshAiContextSnapshot()
        showTransientNotice(if (insertBelow) "Inserted AI output (\u21b6 Undo available)" else "Applied AI edit (\u21b6 Undo available)")
        renderUi()
        scheduleAnalyze(delayMs = 80L)
    }

    override fun onAiCopyResult() {
        if (isContentWithheld() || !isUserUnlocked()) return
        val output = aiUiState.resultText ?: return
        val copied = clipboardRepository?.copyAndRecord(output, currentPackageName) == true
        showTransientNotice(if (copied) "Copied AI output" else "Clipboard copy unconfirmed")
    }

    override fun onAiRetry() {
        val action = lastAiAction ?: return
        onAiRunAction(action)
    }

    override fun onAiDiscardResult() {
        aiUiState = aiUiState.copy(
            resultText = null,
            resultActionLabel = null,
            errorCode = null,
            errorMessage = null,
        )
        renderUi()
    }

    override fun onAiOpenSettings() {
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(SettingsActivity.EXTRA_FOCUS_AI, true)
        }
        startActivity(intent)
    }

    private fun reloadLlmConfig() {
        if (!isUserUnlocked()) return
        val store = llmConfigStore ?: LlmConfigStore(this).also { llmConfigStore = it }
        latestLlmConfig = store.load()
        aiUiState = aiUiState.copy(
            config = latestLlmConfig,
            disabledWhere = contentWithheldWhere(),
        )
        pngUiState = pngUiState.copy(
            config = latestLlmConfig.effectiveImageGen(),
            disabledWhere = contentWithheldWhere(),
        )
    }

    private fun refreshAiContextSnapshot() {
        val ic = currentInputConnection
        val extracted = ic?.let { readExtractedText(it) }
        val rawText = extracted?.text?.toString().orEmpty()
        val effective = TextEditPlanner.effectiveFieldText(rawText, currentPackageName)
        val selStart = extracted?.selectionStart?.coerceIn(0, rawText.length) ?: 0
        val selEnd = extracted?.selectionEnd?.coerceIn(0, rawText.length) ?: 0
        val lo = minOf(selStart, selEnd)
        val hi = maxOf(selStart, selEnd)
        val hasSel = hi > lo && effective.isNotEmpty()
        val selText = if (hasSel) rawText.substring(lo, hi) else ""
        val selWords = countWords(selText)
        val fieldWords = countWords(effective)
        val scope = if (hasSel) McpheePanelView.AiScope.SELECTION else McpheePanelView.AiScope.FULL_FIELD
        aiUiState = aiUiState.copy(
            config = latestLlmConfig,
            scope = scope,
            hasSelection = hasSel,
            selectionWords = selWords,
            fieldWords = fieldWords,
            disabledWhere = contentWithheldWhere(),
        )
        pngUiState = pngUiState.copy(
            config = latestLlmConfig.effectiveImageGen(),
            scope = scope,
            hasSelection = hasSel,
            selectionWords = selWords,
            fieldWords = fieldWords,
            disabledWhere = contentWithheldWhere(),
        )
    }

    override fun onPngSelectMode(mode: McpheePanelView.PngMode) {
        if (pngUiState.mode == mode) return
        pngUiState = pngUiState.copy(
            mode = mode,
            errorCode = null,
            errorMessage = null,
        )
        renderUi()
    }

    override fun onPngSelectScope(scope: McpheePanelView.AiScope) {
        pngUiState = pngUiState.copy(scope = scope)
        renderUi()
    }

    override fun onPngSelectCardSize(cardSize: CardSizePreset) {
        if (!isUserUnlocked()) return
        reloadLlmConfig()
        val imgCfg = latestLlmConfig.effectiveImageGen()
        val updatedImg = imgCfg.copy(
            localStyle = imgCfg.localStyle.copy(cardSize = cardSize),
            aspectRatio = cardSize.aiAspectRatio,
        )
        val updatedFull = latestLlmConfig.copy(imageGen = updatedImg)
        (llmConfigStore ?: LlmConfigStore(this).also { llmConfigStore = it }).save(updatedFull)
        latestLlmConfig = updatedFull
        pngUiState = pngUiState.copy(config = updatedImg, errorCode = null, errorMessage = null)
        renderUi()
        if (pngUiState.mode == McpheePanelView.PngMode.LOCAL && pngUiState.previewFilePath != null) {
            val activePreset = lastPngLocalPreset ?: com.fuseki.mcpheekeyboard.image.LocalHandwritingPresets.ALL.first()
            onPngRunLocalPreset(activePreset)
        }
    }

    override fun onPngCycleProvider() {
        if (!isUserUnlocked()) return
        reloadLlmConfig()
        val imgCfg = latestLlmConfig.effectiveImageGen()
        val all = ImageProvider.entries
        val next = all[(all.indexOf(imgCfg.activeProvider) + 1) % all.size]
        val updatedImg = imgCfg.copy(activeProvider = next)
        val updatedFull = latestLlmConfig.copy(imageGen = updatedImg)
        (llmConfigStore ?: LlmConfigStore(this).also { llmConfigStore = it }).save(updatedFull)
        latestLlmConfig = updatedFull
        pngUiState = pngUiState.copy(config = updatedImg, errorCode = null, errorMessage = null)
        renderUi()
    }

    override fun onPngRunLocalPreset(preset: LocalHandwritingPreset) {
        if (isContentWithheld() || !isUserUnlocked()) return
        reloadLlmConfig()
        val imgCfg = latestLlmConfig.effectiveImageGen()
        val style = preset.applyTo(imgCfg.localStyle.cardSize)
        val snapshot = captureAiTargetSnapshot(pngUiState.scope)
        if (snapshot == null || snapshot.targetText.isBlank()) {
            pngUiState = pngUiState.copy(
                config = imgCfg,
                errorCode = "PNG_EMPTY_INPUT",
                errorMessage = "Type or select text first before rendering ${preset.label}.",
                errorRetryable = false,
            )
            renderUi()
            return
        }
        val updatedImg = imgCfg.copy(localStyle = style)
        val updatedFull = latestLlmConfig.copy(imageGen = updatedImg)
        (llmConfigStore ?: LlmConfigStore(this).also { llmConfigStore = it }).save(updatedFull)
        latestLlmConfig = updatedFull

        lastPngLocalPreset = preset
        lastPngAiPrompt = null
        pngJob?.cancel()
        pngUiState = pngUiState.copy(
            mode = McpheePanelView.PngMode.LOCAL,
            config = updatedImg,
            runningLabel = "${preset.label} (${style.cardSize.shortLabel})",
            errorCode = null,
            errorMessage = null,
        )
        renderUi()

        pngJob = serviceScope.launch {
            val res = withContext(Dispatchers.Default) {
                runCatching {
                    LocalHandwritingRenderer.renderToPng(
                        context = this@KeyboardService,
                        text = snapshot.targetText,
                        style = style,
                        presetLabel = preset.label,
                    )
                }
            }
            pngJob = null
            res.onSuccess { out ->
                Log.i(TAG, "PNG_LOCAL_OK preset=${preset.id} dims=${out.widthPx}x${out.heightPx} ms=${out.durationMs}")
                pngUiState = pngUiState.copy(
                    runningLabel = null,
                    previewFilePath = out.file.absolutePath,
                    previewWidthPx = out.widthPx,
                    previewHeightPx = out.heightPx,
                    previewEngineLabel = out.engineLabel,
                    previewStyleLabel = out.styleLabel,
                    previewLatencyMs = out.durationMs,
                    errorCode = null,
                    errorMessage = null,
                )
            }.onFailure { err ->
                Log.e(TAG, "PNG_LOCAL_FAILED err=${err.javaClass.simpleName}")
                pngUiState = pngUiState.copy(
                    runningLabel = null,
                    errorCode = "PNG_LOCAL_ERROR",
                    errorMessage = err.message ?: "Local PNG render failed (${err.javaClass.simpleName})",
                    errorRetryable = true,
                )
            }
            renderUi()
        }
    }

    override fun onPngRunAiPrompt(preset: ImagePromptPreset) {
        if (isContentWithheld() || !isUserUnlocked()) return
        reloadLlmConfig()
        val imgCfg = latestLlmConfig.effectiveImageGen()
        val provider = preset.preferredProvider ?: imgCfg.activeProvider
        if (!imgCfg.isProviderConfigured(provider)) {
            pngUiState = pngUiState.copy(
                config = imgCfg,
                errorCode = "IMG_MISSING_API_KEY",
                errorMessage = "Configure ${provider.displayName} (${provider.authHeaderHint} key) in Settings first.",
                errorRetryable = false,
            )
            renderUi()
            return
        }
        val snapshot = captureAiTargetSnapshot(pngUiState.scope)
        if (snapshot == null || snapshot.targetText.isBlank()) {
            pngUiState = pngUiState.copy(
                config = imgCfg,
                errorCode = "PNG_EMPTY_INPUT",
                errorMessage = "Type or select text first before generating ${preset.label}.",
                errorRetryable = false,
            )
            renderUi()
            return
        }
        lastPngAiPrompt = preset
        lastPngLocalPreset = null
        val model = imgCfg.effectiveModel(provider)
        val renderedPrompt = ImageGenConfig.renderOuterPrompt(preset.promptTemplate, snapshot.targetText)
        pngJob?.cancel()
        pngUiState = pngUiState.copy(
            mode = McpheePanelView.PngMode.AI,
            config = imgCfg,
            runningLabel = "${preset.label} via ${provider.shortLabel} ($model)",
            errorCode = null,
            errorMessage = null,
        )
        renderUi()

        pngJob = serviceScope.launch {
            val effectiveAr = imgCfg.localStyle.cardSize.aiAspectRatio
                .takeIf { it != "auto" } ?: preset.aspectRatio
            val result = ImageProviderClient.generateImage(
                config = imgCfg,
                renderedPrompt = renderedPrompt,
                aspectRatioOverride = effectiveAr,
                providerOverride = provider,
            )
            pngJob = null
            when (result) {
                is ImageGenResult.Success -> {
                    val file = withContext(Dispatchers.IO) {
                        PngStorageHelper.savePngBytes(
                            context = this@KeyboardService,
                            pngBytes = result.pngBytes,
                            stem = "ai_${result.provider.id}_${preset.id}",
                        )
                    }
                    Log.i(
                        TAG,
                        "PNG_AI_OK provider=${result.provider.id} model=${result.model} dims=${result.widthPx}x${result.heightPx} ms=${result.latencyMs}",
                    )
                    pngUiState = pngUiState.copy(
                        runningLabel = null,
                        previewFilePath = file.absolutePath,
                        previewWidthPx = result.widthPx,
                        previewHeightPx = result.heightPx,
                        previewEngineLabel = "${result.provider.shortLabel} \u00b7 ${result.model}",
                        previewStyleLabel = preset.label,
                        previewLatencyMs = result.latencyMs,
                        errorCode = null,
                        errorMessage = null,
                    )
                }
                is ImageGenResult.Error -> {
                    Log.w(
                        TAG,
                        "PNG_AI_FAILED code=${result.code} status=${result.httpStatus ?: 0} provider=${provider.id}",
                    )
                    pngUiState = pngUiState.copy(
                        runningLabel = null,
                        errorCode = result.code,
                        errorMessage = result.userMessage,
                        errorRetryable = result.retryable,
                    )
                }
            }
            renderUi()
        }
    }

    override fun onPngCancel() {
        pngJob?.cancel()
        pngJob = null
        pngUiState = pngUiState.copy(runningLabel = null)
        renderUi()
    }

    override fun onPngInsertResult() {
        val path = pngUiState.previewFilePath ?: return
        val file = java.io.File(path)
        val ok = commitPngFile(file, pngUiState.previewStyleLabel ?: "Handwritten PNG")
        if (ok) {
            drawerMode = DrawerMode.KEYS
            syncDrawerVisibility()
            renderUi()
        }
    }

    override fun onPngCopyResult() {
        val path = pngUiState.previewFilePath ?: return
        val ok = PngStorageHelper.copyPngToClipboard(this, java.io.File(path), clipboardRepository)
        showTransientNotice(if (ok) "Copied PNG to clipboard" else "Failed to copy PNG")
    }

    override fun onPngShareResult() {
        val path = pngUiState.previewFilePath ?: return
        val chooser = PngStorageHelper.buildShareIntent(this, java.io.File(path)) ?: run {
            showTransientNotice("Could not prepare PNG share")
            return
        }
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(chooser)
    }

    override fun onPngSaveResult() {
        val path = pngUiState.previewFilePath ?: return
        serviceScope.launch {
            val saved = withContext(Dispatchers.IO) {
                PngStorageHelper.saveToPicturesGallery(this@KeyboardService, java.io.File(path))
            }
            showTransientNotice(if (saved != null) "Saved PNG to Pictures/McPheeNotes" else "Failed to save PNG")
        }
    }

    override fun onPngRetry() {
        val ai = lastPngAiPrompt
        val local = lastPngLocalPreset
        when {
            pngUiState.mode == McpheePanelView.PngMode.AI && ai != null -> onPngRunAiPrompt(ai)
            local != null -> onPngRunLocalPreset(local)
        }
    }

    override fun onPngDiscardResult() {
        pngUiState = pngUiState.copy(
            previewFilePath = null,
            errorCode = null,
            errorMessage = null,
        )
        renderUi()
    }

    override fun onPngOpenStudio() {
        if (isContentWithheld() || !isUserUnlocked()) return
        val snapshot = captureAiTargetSnapshot(pngUiState.scope)
        HandwritingHandoff.setLaunchContext(
            HandwritingHandoff.LaunchContext(
                hostPackage = currentPackageName,
                hostFieldId = currentFieldId,
                text = snapshot?.targetText.orEmpty(),
                initialMode = if (pngUiState.mode == McpheePanelView.PngMode.AI) {
                    HandwritingHandoff.InitialMode.AI
                } else {
                    HandwritingHandoff.InitialMode.LOCAL
                },
            ),
        )
        val intent = Intent(this, HandwritingOutputActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    override fun onPngOpenSettings() {
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(SettingsActivity.EXTRA_FOCUS_IMAGE_GEN, true)
        }
        startActivity(intent)
    }

    private fun maybeCommitPendingHandwritingPng() {
        if (!isUserUnlocked() || isSensitiveFieldSession()) return
        val pending = HandwritingHandoff.peekPendingPngReturn() ?: return
        val ageMs = System.currentTimeMillis() - pending.returnedAtMs
        if (ageMs > 5 * 60_000L) {
            HandwritingHandoff.clearPendingPngReturn()
            return
        }
        if (pending.hostPackage != null && pending.hostPackage != currentPackageName) return
        if (pending.hostFieldId != 0 && pending.hostFieldId != currentFieldId) return
        val file = java.io.File(pending.pngFilePath)
        if (!file.isFile) {
            HandwritingHandoff.clearPendingPngReturn()
            showTransientNotice("Handwritten PNG file no longer exists")
            return
        }
        if (commitPngFile(file, pending.label)) {
            HandwritingHandoff.clearPendingPngReturn()
        }
    }

    private fun commitPngFile(file: java.io.File, descriptionLabel: String): Boolean {
        val ic = currentInputConnection ?: return false
        val editorInfo = currentInputEditorInfo ?: run {
            showTransientNotice("No active field for PNG output")
            return false
        }
        val contentUri = PngStorageHelper.getFileProviderUri(this, file) ?: run {
            showTransientNotice("PNG file could not be shared with host app")
            return false
        }
        val mime = "image/png"
        val targetPkg = editorInfo.packageName?.trim().orEmpty()
        if (targetPkg.isNotEmpty()) {
            runCatching {
                grantUriPermission(targetPkg, contentUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.onFailure { err ->
                Log.w(TAG, "PNG_URI_GRANT_FAILED pkg=$targetPkg err=${err.javaClass.simpleName}")
            }
        }
        val acceptedMimes = EditorInfoCompat.getContentMimeTypes(editorInfo)
        val acceptsCommitContent = acceptedMimes.any { accepted ->
            ClipDescription.compareMimeTypes(mime, accepted) ||
                ClipDescription.compareMimeTypes("image/*", accepted)
        }

        clearAutoInsertedSpace()
        invalidateLocalTypingState()

        if (acceptsCommitContent) {
            val contentInfo = InputContentInfoCompat(
                contentUri,
                ClipDescription(descriptionLabel, arrayOf(mime)),
                null,
            )
            val ok = runCatching {
                InputConnectionCompat.commitContent(
                    ic,
                    editorInfo,
                    contentInfo,
                    InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
                    null,
                )
            }.onFailure { err ->
                Log.e(TAG, "PNG_COMMIT_CONTENT_ERROR pkg=$targetPkg err=${err.javaClass.simpleName}")
            }.getOrDefault(false)
            if (ok) {
                showTransientNotice("Inserted PNG ($descriptionLabel)")
                recordKeyTelemetry("png_commit", KeyCode.PASTE, mime)
                return true
            }
            Log.w(TAG, "PNG_COMMIT_CONTENT_REJECTED pkg=$targetPkg")
            showTransientNotice("This field rejected PNG insertion — tap Copy or Share instead")
            return false
        }

        // Host editor (e.g. mobile browser) did not advertise commitContent MIME types;
        // place the FileProvider URI on the clipboard and invoke Paste so DOM paste listeners fire.
        val copied = PngStorageHelper.copyPngToClipboard(this, file, clipboardRepository)
        if (!copied) {
            showTransientNotice("Could not copy PNG to clipboard")
            return false
        }
        val pasted = runCatching { ic.performContextMenuAction(android.R.id.paste) }.getOrDefault(false)
        if (pasted) {
            showTransientNotice("Sent PNG via clipboard paste ($descriptionLabel)")
            recordKeyTelemetry("png_paste_menu", KeyCode.PASTE, mime)
            return true
        }
        showTransientNotice("PNG copied to clipboard — this app doesn't accept direct image paste")
        return false
    }

    private fun captureAiTargetSnapshot(preferredScope: McpheePanelView.AiScope): AiTargetSnapshot? {
        val ic = currentInputConnection ?: return null
        val extracted = readExtractedText(ic) ?: return null
        val rawText = extracted.text?.toString().orEmpty()
        val effective = TextEditPlanner.effectiveFieldText(rawText, currentPackageName)
        if (effective.isEmpty()) return null
        val selStart = extracted.selectionStart.coerceIn(0, rawText.length)
        val selEnd = extracted.selectionEnd.coerceIn(0, rawText.length)
        val lo = minOf(selStart, selEnd)
        val hi = maxOf(selStart, selEnd)
        return if (preferredScope == McpheePanelView.AiScope.SELECTION && hi > lo) {
            AiTargetSnapshot(
                fullText = rawText,
                spanStart = lo,
                spanEnd = hi,
                targetText = rawText.substring(lo, hi),
                scope = McpheePanelView.AiScope.SELECTION,
                baseOffset = extracted.startOffset,
                packageName = currentPackageName,
                fieldId = currentFieldId,
                inputGeneration = inputGeneration,
            )
        } else {
            AiTargetSnapshot(
                fullText = rawText,
                spanStart = 0,
                spanEnd = rawText.length,
                targetText = rawText,
                scope = McpheePanelView.AiScope.FULL_FIELD,
                baseOffset = extracted.startOffset,
                packageName = currentPackageName,
                fieldId = currentFieldId,
                inputGeneration = inputGeneration,
            )
        }
    }

    private fun countWords(text: String): Int {
        if (text.isBlank()) return 0
        var count = 0
        var inWord = false
        for (ch in text) {
            if (ch.isWhitespace()) {
                inWord = false
            } else if (!inWord) {
                inWord = true
                count++
            }
        }
        return count
    }

    // ---- ClipboardPanelView.Listener ----

    override fun onCloseClipboardPanel() {
        drawerMode = DrawerMode.KEYS
        syncDrawerVisibility()
        renderUi()
    }

    override fun onPasteClip(clip: ClipItem) {
        pasteClipContent(clip)
    }

    override fun onTogglePinClip(clip: ClipItem) {
        val repo = clipboardRepository ?: return
        serviceScope.launch {
            runCatching { repo.togglePinned(clip.id) }
                .onFailure { err ->
                    Log.e(TAG, "CLIP_PIN_FAILED err=${err.javaClass.simpleName}")
                    showTransientNotice("Could not update pin")
                }
        }
    }

    override fun onDeleteClip(clip: ClipItem) {
        val repo = clipboardRepository ?: return
        serviceScope.launch {
            runCatching { repo.deleteClip(clip.id) }
                .onFailure { err ->
                    Log.e(TAG, "CLIP_DELETE_FAILED err=${err.javaClass.simpleName}")
                    showTransientNotice("Could not delete clip")
                }
        }
    }

    override fun onClearUnpinnedClips() {
        val repo = clipboardRepository ?: return
        serviceScope.launch {
            runCatching { repo.clearUnpinned() }
                .onSuccess { showTransientNotice("Cleared unpinned clips") }
                .onFailure { err ->
                    Log.e(TAG, "CLIP_CLEAR_FAILED err=${err.javaClass.simpleName}")
                    showTransientNotice("Could not clear clips")
                }
        }
    }

    override fun onOpenFullHistory() {
        if (!isUserUnlocked()) return
        val intent = Intent(this, ClipboardHistoryActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    override fun onInsertPhrase(phrase: PhraseItem) {
        val ic = currentInputConnection ?: return
        lastSwipeState = null
        lastAutoCorrectState = null
        activeTapTrace.clear()
        tapStream.putWhole(phrase.body)
        invalidateLocalTypingState()
        composingWord.finish(ic)
        editSession.afterWrite(ic.commitText(phrase.body, 1))
        recordInsertedText()
        currentFieldLooksEmpty = false
        drawerMode = DrawerMode.KEYS
        syncDrawerVisibility()
        refreshCursorAndSuggestions(ic)
        renderStrip()
        scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
    }

    override fun onSaveFieldAsPhrase() {
        contentWithheldWhere()?.let { where ->
            showTransientNotice("Saving the field as a phrase is disabled $where")
            return
        }
        val repo = clipboardRepository ?: return
        val ic = currentInputConnection ?: return
        val selected = runCatching { ic.getSelectedText(0)?.toString() }.getOrNull()
        val raw = if (!selected.isNullOrBlank()) {
            selected
        } else {
            readExtractedText(ic)?.text?.toString().orEmpty()
        }.trim()
        if (raw.isEmpty()) {
            showTransientNotice("Field is empty — type or select text first")
            return
        }
        saveRawTextAsPhrase(repo, raw, "Saved phrase")
    }

    override fun onSaveLatestClipAsPhrase() {
        val repo = clipboardRepository ?: return
        val latest = recentClips.firstOrNull { !it.isImage }?.content?.trim().orEmpty()
        if (latest.isEmpty()) {
            showTransientNotice("No text clip in clipboard history")
            return
        }
        saveRawTextAsPhrase(repo, latest, "Saved clip as phrase")
    }

    private fun saveRawTextAsPhrase(repo: ClipboardRepository, raw: String, noticePrefix: String) {
        // Optional `shortcut: body` format (single alphanumeric token <= 12 chars before ": ").
        var shortcut = ""
        var body = raw
        val colonIdx = raw.indexOf(": ")
        if (colonIdx in 2..12) {
            val prefix = raw.substring(0, colonIdx)
            if (prefix.all { it.isLetterOrDigit() }) {
                shortcut = prefix.lowercase(Locale.US)
                body = raw.substring(colonIdx + 2).trim()
            }
        }
        serviceScope.launch {
            runCatching { repo.savePhrase(shortcut, body) }
                .onSuccess {
                    val msg = if (shortcut.isNotEmpty()) "$noticePrefix ($shortcut)" else noticePrefix
                    showTransientNotice(msg)
                }
                .onFailure { err ->
                    Log.e(TAG, "PHRASE_SAVE_FAILED", err)
                    showTransientNotice("Failed to save phrase")
                }
        }
    }

    override fun onTogglePinPhrase(phrase: PhraseItem) {
        val repo = clipboardRepository ?: return
        serviceScope.launch {
            repo.togglePhrasePinned(phrase.id)
        }
    }

    override fun onDeletePhrase(phrase: PhraseItem) {
        val repo = clipboardRepository ?: return
        serviceScope.launch {
            repo.deletePhrase(phrase.id)
        }
    }

    // ---- UnifiedToolAreaView.Listener (edit & utility actions) ----

    override fun onToggleNavPad() {
        val kb = keyboardView ?: return
        val opening: Boolean
        if (drawerMode != DrawerMode.KEYS) {
            drawerMode = DrawerMode.KEYS
            syncDrawerVisibility()
            kb.setLayout(KeyboardLayout.NAV)
            opening = true
        } else if (kb.currentLayout == KeyboardLayout.NAV) {
            resetSelectMode()
            kb.setLayout(KeyboardLayout.QWERTY)
            opening = false
        } else {
            kb.setLayout(KeyboardLayout.NAV)
            opening = true
        }
        recordUiTelemetry("utility_nav", if (opening) "open" else "close")
        renderUtilityBar()
    }

    private fun editingState() = EditingRowState(
        editable = currentInputConnection != null && currentInputType != InputType.TYPE_NULL &&
            isUserUnlocked() && pendingEdit == null,
        password = currentFieldIsPassword,
        hasText = !currentFieldLooksEmpty || hasSelection,
        hasSelection = hasSelection,
        hasClipboard = hasPrimaryClip,
        hasUndo = editSession.undo != null || lastAutoCorrectState != null,
        sensitive = isSensitiveFieldSession(),
    )

    private fun endEditSession(sameField: Boolean = false) {
        pendingEdit?.let { recordEdit(it, EditOutcome.CHANGED) }
        pendingEdit = null
        editSession.begin(sameField)
        selectingAll = null
        ownSelections.clear()
        lastAutoCorrectState = null
    }

    override fun onEditCommand(command: EditCommand) {
        val operationId = TelemetryIds.newOperationId("ed")
        val target = if (command == EditCommand.UNDO) editSession.operationId ?: lastAutoCorrectState?.operationId else null
        val tap = PendingEdit(command, operationId, target)
        val ic = currentInputConnection
        if (ic == null || !editingState().enabled(command)) {
            reportEdit(tap, EditOutcome.UNAVAILABLE)
            return
        }

        clearTransientNotice(render = false)
        composingWord.finish(ic)
        val session = editSession.token()
        val generation = inputGeneration
        val sensitive = isSensitiveFieldSession()
        val current = {
            editSession.active(session) && currentInputConnection === ic && generation == inputGeneration &&
                sensitive == isSensitiveFieldSession() && isUserUnlocked() && !currentFieldIsPassword
        }
        var requestedSelection = false
        val editor = fieldEditing(ic, current) { requestedSelection = true }
        pendingEdit = tap
        renderUtilityBar()
        serviceScope.launch {
            val result = runCatching {
                when (command) {
                    EditCommand.ALL -> editor.selectAll()
                    EditCommand.COPY_ALL -> editor.copyAll(::writeClipboard)
                    EditCommand.COPY, EditCommand.CUT -> editor.copySelection(command == EditCommand.CUT, ::writeClipboard)
                    EditCommand.PASTE -> pasteCurrent(ic, current)
                    EditCommand.UNDO -> undoCurrent(ic, editor, operationId, target)
                    EditCommand.CLEAR -> {
                        val result = editor.clear()
                        // Kept even when the result is unconfirmed: the text may already be gone.
                        if (result.undo != null) setUndoRecord(result.undo, operationId)
                        if (result.outcome == EditOutcome.APPLIED) clearFieldTransientStateAfterWipe()
                        result.outcome
                    }
                }
            }
            if (!editSession.active(session)) return@launch
            pendingEdit = null
            val error = result.exceptionOrNull()
            if (error is CancellationException) throw error
            if (error != null) Log.w(TAG, "EDIT_FAILED command=$command err=${error.javaClass.simpleName}")
            val outcome = result.getOrDefault(EditOutcome.FAILED)
            reportEdit(tap, outcome)
            val readOnlyCopy = command == EditCommand.COPY || (command == EditCommand.COPY_ALL && !requestedSelection)
            if (!readOnlyCopy) {
                refreshJob?.cancel()
                inputGeneration++
                clearAutoInsertedSpace()
                lastSwipeState = null
                invalidateLocalTypingState()
                if (command != EditCommand.UNDO) lastAutoCorrectState = null
                if (command == EditCommand.PASTE && outcome == EditOutcome.DISPATCHED) discardUndo()
                if (command == EditCommand.CUT || command == EditCommand.PASTE) editSession.forgetEdit()
                if (command == EditCommand.ALL && outcome == EditOutcome.APPLIED) hasSelection = true
                if (command == EditCommand.CLEAR && outcome == EditOutcome.APPLIED) {
                    startNewMessage()
                    advanceWordBoundary()
                    maybeAutoShiftAsync()
                }
                scheduleSuggestionRefresh(delayMs = 0L)
                scheduleAnalyze(delayMs = 0L)
            }
            renderStrip()
        }
    }

    private fun recordEdit(tap: PendingEdit, result: EditOutcome) {
        recordUiTelemetry(
            tap.command.controlId, tap.command.action, outcome = result.code, errorCode = result.error,
            operationId = tap.id, targetOperationId = tap.target, includeActiveWord = false,
        )
    }

    private fun reportEdit(tap: PendingEdit, result: EditOutcome) {
        recordEdit(tap, result)
        val command = tap.command
        val notice = when {
            result == EditOutcome.INCOMPLETE && command == EditCommand.CLEAR -> "Safe Clear unavailable in this field"
            result == EditOutcome.APPLIED && command in listOf(EditCommand.COPY_ALL, EditCommand.COPY) -> "Copied"
            result == EditOutcome.APPLIED && command == EditCommand.CLEAR && editSession.undo != null -> "Cleared · Undo available"
            command == EditCommand.CLEAR && editSession.undo != null && result.notice != null -> "${result.notice} · Undo available"
            else -> result.notice
        } ?: return
        showTransientNotice(notice)
    }

    private fun writeClipboard(text: String, sensitive: Boolean): Boolean {
        val repo = clipboardRepository ?: return false
        return if (sensitive) repo.copyToSystemClipboard(text, sensitive = true)
        else repo.copyAndRecord(text, currentPackageName)
    }

    private suspend fun pasteCurrent(ic: InputConnection, current: () -> Boolean): EditOutcome {
        val repo = clipboardRepository ?: return EditOutcome.UNAVAILABLE
        if (repo.hasSensitivePrimaryClip()) {
            markSensitivePasteForCurrentField()
        } else if (!isSensitiveFieldSession() && repo.hasImagePrimaryClip()) {
            val clip = repo.capturePrimaryImageNow(currentPackageName) ?: return EditOutcome.UNAVAILABLE
            if (!current()) return EditOutcome.CHANGED
            return if (pasteImageClip(clip)) EditOutcome.DISPATCHED else EditOutcome.REJECTED
        }
        // The clipboard drawer is asynchronous. Its first entry can belong to a previous clip.
        return if (ic.performContextMenuAction(android.R.id.paste)) EditOutcome.DISPATCHED else EditOutcome.REJECTED
    }

    private fun undoCurrent(ic: InputConnection, editor: FieldEditing, id: String, target: String?): EditOutcome {
        val record = editSession.undo
        if (record != null) {
            // Only the Undo of a Clear lasts into another session, which did not see its text taken out.
            if (record.isFullFieldClear) enteredText.onUndo(record.beforeSlice)
            val outcome = editor.undo(record)
            editSession.afterUndo(outcome)
            lastAutoCorrectState = null
            recordCorrectionTelemetry(
                kind = "edit_undone", beforeWord = null, afterWord = null,
                operationId = id, targetOperationId = target, outcome = outcome.code, errorCode = outcome.error,
            )
            return outcome
        }
        val auto = lastAutoCorrectState ?: return EditOutcome.UNAVAILABLE
        return when (revertAutoCorrectState(ic, auto, readExtractedText(ic), id)) {
            RevertResult.REVERTED -> EditOutcome.APPLIED
            RevertResult.STALE -> {
                lastAutoCorrectState = null
                EditOutcome.CHANGED
            }
            RevertResult.NOT_APPLIED -> EditOutcome.REJECTED
            RevertResult.PARTIAL -> EditOutcome.UNCONFIRMED
        }
    }

    override fun onJumpWordEnd() {
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null
        val ic = currentInputConnection ?: return
        lastSwipeState = null
        lastAutoCorrectState = null
        activeTapTrace.clear()
        advanceWordBoundary()
        invalidateLocalTypingState()

        val extracted = readExtractedText(ic)
        val extractedText = extracted?.text?.toString()
        if (extracted != null && extractedText != null) {
            if (extracted.selectionStart != extracted.selectionEnd) return
            val caret = extracted.selectionStart.coerceIn(0, extractedText.length)
            val ctx = TextEditPlanner.findCursorWord(
                extractedText.substring(0, caret),
                extractedText.substring(caret),
            ) ?: return
            if (ctx.charsAfter <= 0) return
            val target = extracted.startOffset + caret + ctx.charsAfter
            if (!composingWord.finish(ic)) ic.finishComposingText()
            if (ic.setSelection(target, target)) expectOwnSelection(target, target)
        } else {
            val before = runCatching { ic.getTextBeforeCursor(64, 0)?.toString() }.getOrNull().orEmpty()
            val after = runCatching { ic.getTextAfterCursor(64, 0)?.toString() }.getOrNull().orEmpty()
            val ctx = TextEditPlanner.findCursorWord(before, after) ?: return
            if (ctx.charsAfter <= 0) return
            if (!composingWord.finish(ic)) ic.finishComposingText()
            if (lastSelectionEnd >= 0 && lastSelectionStart == lastSelectionEnd) {
                val target = lastSelectionEnd + ctx.charsAfter
                if (ic.setSelection(target, target)) expectOwnSelection(target, target)
            } else {
                repeat(ctx.charsAfter) {
                    val now = SystemClock.uptimeMillis()
                    ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 0, 0))
                    ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT, 0, 0))
                }
            }
        }
        refreshCursorAndSuggestions(ic)
        renderUi()
    }

    override fun onDeleteWholeWord() {
        handleWordDelete(WordDeleteMode.WHOLE)
    }

    override fun onDeleteWordBeforeCursor() {
        handleWordDelete(WordDeleteMode.BEFORE_CURSOR)
    }

    override fun onDeleteWordAfterCursor() {
        handleWordDelete(WordDeleteMode.AFTER_CURSOR)
    }

    // ---- Internals ----

    private fun applyLightNavigationBar() {
        window?.window?.let { win ->
            WindowInsetsControllerCompat(win, win.decorView).isAppearanceLightNavigationBars = true
        }
    }

    private fun effectiveQwertyDesign(): PrefsStore.QwertyDesign {
        val chosen = activeTrainerSpec?.design ?: prefsStore.qwertyDesign
        return if (currentFieldIsPassword && KeyboardLayout.computeKeyGeometry(chosen).hasMergedKeys) {
            PrefsStore.QwertyDesign.QWERTY_CLASSIC
        } else {
            chosen
        }
    }

    private fun applyPrefsToViews() {
        val design = effectiveQwertyDesign()
        val freezeAdaptation = design != prefsStore.qwertyDesign || activeTrainerSpec?.freezeCalibration == true
        lastAppliedTelemetryConfig = snapshotTelemetryConfig()
        SwipeEngineHolder.updateLayoutGeometry(KeyboardLayout.computeKeyGeometry(design))
        keyboardView?.apply {
            setHapticsEnabled(prefsStore.hapticsEnabled)
            setQwertyDesign(design)
            setNumberRowEnabled(prefsStore.numberRowEnabled)
            setAlphabeticalWithinKey(prefsStore.alphabeticalWithinKey)
            setSpreadKeyLetters(prefsStore.spreadKeyLetters)
            setVowelAccentEnabled(prefsStore.vowelAccentEnabled)
            setMuteRareLetters(prefsStore.muteRareLetters)
            setAlwaysUppercaseKeys(prefsStore.alwaysUppercaseKeys)
            setHeightScale(prefsStore.heightPreset.scale)
            setSlideTypingEnabled(prefsStore.slideTypingEnabled && !currentFieldIsPassword)
            if (freezeAdaptation) {
                setTouchAdaptation(PrefsStore.TouchAdaptMode.OFF, TouchCalibration.EMPTY)
            } else {
                setTouchAdaptation(prefsStore.touchAdaptMode, latestTouchCalibration)
            }
            val kbH = currentKeyboardHeightPx()
            mcpheePanelView?.setPanelHeightPx(kbH)
            clipboardPanelView?.setPanelHeightPx(kbH)
        }
        unifiedToolAreaView?.setRowVisibility(
            showToolRow = prefsStore.showToolRow,
            showSuggestionRow = prefsStore.showSuggestionRow,
        )
    }

    private fun refreshTouchCalibrationAsync(force: Boolean) {
        if (activeTrainerSpec?.freezeCalibration == true) return
        val mode = prefsStore.touchAdaptMode
        val repo = telemetryRepository ?: return
        // The model is built from the saved words, once they are loaded.
        if (personalKnowledgeStore == null) return
        if (!isUserUnlocked()) return
        val now = SystemClock.uptimeMillis()
        if (
            !force &&
            (latestTouchCalibration.isReady || latestPersonalModel.isReady) &&
            (now - touchCalibrationLoadedAtMs) < TOUCH_CALIBRATION_REFRESH_MS
        ) {
            if (effectiveQwertyDesign() == prefsStore.qwertyDesign) {
                keyboardView?.setTouchAdaptation(mode, latestTouchCalibration)
            }
            return
        }
        val suggester = SwipeEngineHolder.suggesterOrNull()
        // Words and counts of one revision: the suggester's own lists may not have it yet.
        val knowledge = latestPersonalKnowledge
        val design = prefsStore.qwertyDesign
        val heightPreset = prefsStore.heightPreset
        val designGeom = KeyboardLayout.computeKeyGeometry(design)
        touchCalibrationJob?.cancel()
        touchCalibrationJob = serviceScope.launch {
            var anyUpdated = false
            var allSucceeded = true
            val loadedProfile = try {
                repo.loadTouchCalibration(
                    qwertyDesign = design,
                    heightPreset = heightPreset.id,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                allSucceeded = false
                Log.e(TAG, "TOUCH_CALIBRATION_LOAD_FAILED", err)
                null
            }
            val loadedPersonal = if (suggester != null) {
                try {
                    repo.loadPersonalTypingModel(
                        isVerifiedWord = suggester.verifiedWordCheck(
                            customWords = knowledge.customWords.values,
                            ignoredWords = knowledge.ignoredWords,
                            contactNames = knowledge.contactNames.values,
                        ),
                        typedElsewhere = knowledge.typedCounts,
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    allSucceeded = false
                    Log.e(TAG, "PERSONAL_MODEL_LOAD_FAILED", err)
                    null
                }
            } else {
                null
            }
            val currentGeomKey = TouchCalibration.profileKey(
                KeyboardLayout.geometryId(prefsStore.qwertyDesign),
                prefsStore.heightPreset.id,
            )
            if (loadedProfile != null && loadedProfile.geometryKey == currentGeomKey) {
                latestTouchCalibration = loadedProfile
                latestTouchGeometry = designGeom
                anyUpdated = true
            }
            if (loadedPersonal != null) {
                latestPersonalModel = loadedPersonal
                anyUpdated = true
            }
            if (allSucceeded) {
                touchCalibrationLoadedAtMs = SystemClock.uptimeMillis()
            }
            if (anyUpdated) {
                SwipeEngineHolder.updatePersonalization(latestTouchCalibration, latestTouchGeometry, latestPersonalModel)
                if (effectiveQwertyDesign() == prefsStore.qwertyDesign) {
                    keyboardView?.setTouchAdaptation(prefsStore.touchAdaptMode, latestTouchCalibration)
                }
            }
        }
    }

    private fun syncDrawerVisibility() {
        layoutSwitcherBarView?.visibility =
            if (drawerMode == DrawerMode.KEYS && layoutChangerOpen) View.VISIBLE else View.GONE
        keyboardView?.visibility = if (drawerMode == DrawerMode.KEYS) View.VISIBLE else View.GONE
        mcpheePanelView?.visibility = if (drawerMode.isMcpheePanelOpen) View.VISIBLE else View.GONE
        clipboardPanelView?.visibility = if (drawerMode == DrawerMode.CLIPBOARD) View.VISIBLE else View.GONE
    }

    private fun handleDelete(
        ic: InputConnection,
        canonicalTap: SwipePoint? = null,
        tapMetrics: KeyboardView.KeyTapMetrics? = null,
    ) {
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null
        editSession.forgetEdit()
        val autoState = lastAutoCorrectState
        val swipeState = lastSwipeState

        if (autoState != null || swipeState != null) {
            val extracted = readExtractedText(ic)
            val selectionNonEmpty = (extracted != null && extracted.selectionStart != extracted.selectionEnd) ||
                hasSelection
            if (autoState != null && !selectionNonEmpty) {
                val reverted = revertAutoCorrectState(ic, autoState, extracted) {
                    recordKeyTelemetry(
                        eventType = "backspace",
                        keyCode = KeyCode.DELETE,
                        keyLabel = "\u232b",
                        canonicalTap = canonicalTap,
                        activeWordBefore = autoState.correctedWord,
                        tapMetrics = tapMetrics,
                    )
                }
                // The press was spent on the revert, also on one that failed; deleting a character instead
                // would edit a word the user asked to restore.
                if (reverted != RevertResult.STALE) return
                lastAutoCorrectState = null
            }

            if (swipeState != null && !selectionNonEmpty) {
                val expectedMatches = swipeState.wordEnd == null ||
                    (extracted != null && extracted.selectionStart == swipeState.wordEnd && extracted.selectionEnd == swipeState.wordEnd)
                val swiped = swipeState.committedFullText
                val asked = swiped.length + 64
                val textBefore = ic.getTextBeforeCursor(asked, 0)?.toString()
                if (expectedMatches && textBefore != null && textBefore.endsWith(swiped, ignoreCase = true)) {
                    val edit = replaceAroundCaretVerified(
                        ic,
                        TextEditPlanner.ReplacementExpectation.atCaret(
                            textBefore, textBefore.length < asked, deleted = textBefore.takeLast(swiped.length), inserted = "",
                        ),
                    )
                    recordKeyTelemetry(
                        eventType = "backspace",
                        keyCode = KeyCode.DELETE,
                        keyLabel = "\u232b",
                        canonicalTap = canonicalTap,
                        activeWordBefore = swipeState.committedWord,
                        tapMetrics = tapMetrics,
                    )
                    val revOpId = TelemetryIds.newOperationId("sr")
                    recordCorrectionTelemetry(
                        kind = "swipe_reverted",
                        beforeWord = swipeState.committedWord,
                        afterWord = "",
                        offered = listOf(swipeState.committedWord) + swipeState.alternatives,
                        operationId = revOpId,
                        targetOperationId = swipeState.operationId,
                        outcome = edit.code,
                        errorCode = edit.errorCode,
                    )
                    lastSwipeState = null
                    activeTapTrace.clear()
                    advanceWordBoundary()
                    invalidateLocalTypingState()
                    finishDeleteUpdateAsync(hadTransientStripState = true)
                    return
                }
            }
        }

        val activeBefore = activeWord
        val hadTransientStripState = lastSwipeState != null || lastAutoCorrectState != null
        lastSwipeState = null
        lastAutoCorrectState = null
        val deletedSelection = hasSelection
        // Tap evidence, the local word, and the expected caret follow only a deletion the editor accepted.
        val deletedOk = if (deletedSelection) {
            if (activeTapTrace.isNotEmpty()) activeTapTrace.removeAt(activeTapTrace.lastIndex)
            tapStream.clear()
            hasSelection = false
            advanceWordBoundary()
            composingWord.finish(ic)
            ic.commitText("", 1)
        } else {
            val ok = composingWord.backspace(ic) ?: deleteCodePointBeforeCaret(ic)
            if (ok) {
                if (activeTapTrace.isNotEmpty()) activeTapTrace.removeAt(activeTapTrace.lastIndex)
                tapStream.popLast()
            }
            applyTapSurvival(tapSurvivalTracker.onSingleBackspaceIfApplied(ok))
            ok
        }
        recordKeyTelemetry(
            eventType = "backspace",
            keyCode = KeyCode.DELETE,
            keyLabel = "\u232b",
            canonicalTap = canonicalTap,
            activeWordBefore = activeBefore,
            tapMetrics = tapMetrics,
        )
        if (!deletedSelection && deletedOk && localTypingSynced && localShadow.hasRun) {
            localShadow.deleteLast()
            recordExpectedSelectionDelta(-1)
            // A trimmed run can need text from before the kept span; the field read below gives it.
            if (localShadow.hasRun && localShadow.isSettled) {
                val curW = localShadow.run
                cursorWordContext = TextEditPlanner.CursorWordContext(curW, curW.length, 0)
                if (hadTransientStripState) renderStrip() else renderUtilityBar()
                scheduleLocalSuggestionRefresh(DELETE_REFRESH_DEBOUNCE_MS)
                scheduleAnalyze(delayMs = ANALYZE_DEBOUNCE_MS)
                return
            }
        }
        invalidateLocalTypingState()
        finishDeleteUpdateAsync(hadTransientStripState)
    }

    /** Deletes the one code point before the caret; false, deleting nothing, when its length is unknown. */
    private fun deleteCodePointBeforeCaret(ic: InputConnection): Boolean {
        val units = TextEditPlanner.utf16LengthOfLastCodePoint(ic.getTextBeforeCursor(2, 0)) ?: run {
            Log.w(TAG, "DELETE_SKIPPED_UNREADABLE side=before")
            return false
        }
        return ic.deleteSurroundingText(units, 0)
    }

    /** Deletes the one code point after the caret; false, deleting nothing, when its length is unknown. */
    private fun deleteCodePointAfterCaret(ic: InputConnection): Boolean {
        val units = TextEditPlanner.utf16LengthOfFirstCodePoint(ic.getTextAfterCursor(2, 0)) ?: run {
            Log.w(TAG, "DELETE_SKIPPED_UNREADABLE side=after")
            return false
        }
        return ic.deleteSurroundingText(0, units)
    }

    private fun handleForwardDelete(
        ic: InputConnection,
        canonicalTap: SwipePoint? = null,
        tapMetrics: KeyboardView.KeyTapMetrics? = null,
    ) {
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null
        editSession.forgetEdit()
        val activeBefore = activeWord
        val hadTransientStripState = lastSwipeState != null || lastAutoCorrectState != null
        lastSwipeState = null
        lastAutoCorrectState = null
        activeTapTrace.clear()
        advanceWordBoundary()
        invalidateLocalTypingState()
        composingWord.finish(ic)
        if (hasSelection) {
            hasSelection = false
            ic.commitText("", 1)
        } else if (deleteCodePointAfterCaret(ic)) {
            tapStream.deleteAfterCaret()
        }
        recordKeyTelemetry(
            eventType = "forward_delete",
            keyCode = KeyCode.FORWARD_DELETE,
            keyLabel = "Del",
            canonicalTap = canonicalTap,
            activeWordBefore = activeBefore,
            tapMetrics = tapMetrics,
        )
        finishDeleteUpdateAsync(hadTransientStripState)
    }

    private fun finishDeleteUpdateAsync(hadTransientStripState: Boolean) {
        if (hadTransientStripState) {
            cursorWordContext = null
            renderStrip()
        }
        scheduleSuggestionRefresh(delayMs = DELETE_REFRESH_DEBOUNCE_MS)
        scheduleAnalyze(delayMs = ANALYZE_DEBOUNCE_MS)
    }

    private fun enterOf(info: EditorInfo?) = WordEnd.Enter.of(info?.imeOptions ?: 0, info?.inputType ?: 0)

    /**
     * Enter once the word before it has been changed to [word]. False when the editor refused it. Some apps begin
     * their input anew at that change; Enter would reach no field through [ic] then and is held for the same field.
     */
    private fun performEnterAfterChange(ic: InputConnection, enter: WordEnd.Enter, word: String): Boolean {
        if (ic.getTextBeforeCursor(1, 0) != null) return performEnter(ic, enter)
        heldEnter = HeldEnter(enter, word, editMeter.mark)
        return true
    }

    private fun performHeldEnter() {
        val held = heldEnter ?: return
        val ic = currentInputConnection ?: return
        // No answer: the app has begun anew once more, and this is called again.
        val shown = ic.getTextBeforeCursor(held.word.length, 0)?.toString() ?: return
        heldEnter = null
        when (held.actsAt(shown, enterOf(currentInputEditorInfo), editMeter.mark)) {
            true -> performEnter(ic, held.enter)
            false -> showTransientNotice("Enter skipped: the field changed")
            null -> Unit
        }
    }

    /** What Enter does once the word before it stands in the field. False when the editor refused it. */
    private fun performEnter(ic: InputConnection, enter: WordEnd.Enter): Boolean {
        heldEnter = null
        // An app can send on any kind of Enter: read before it, the field shows what is sent.
        val sending = if (shouldRecordTelemetry()) readFieldNow(ic) else null
        val sentDraft = sending?.text?.takeIf { it.isNotBlank() }
        if (sentDraft != null) {
            if (!telemetrySessionOpen) openTelemetrySessionIfNeeded()
            // Text that differs from a pending earlier send is a new message.
            observeField(sending)
        }
        val enterApplied: Boolean
        if (enter == WordEnd.Enter.ACTION) {
            val action = (currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
            val sendIssueCount = issueCountOf(sentDraft)
            invalidateLocalTypingState()
            enterApplied = ic.performEditorAction(action)
            if (sentDraft != null) {
                // Recorded after the action so the row carries the editor's real outcome; the
                // message id is still the one this text belongs to.
                telemetryRepository?.recordDraftCommit(
                    sessionToken = telemetrySessionToken,
                    tsMs = System.currentTimeMillis(),
                    appPackage = currentPackageName,
                    trigger = "enter_send",
                    text = sentDraft,
                    issueCount = sendIssueCount,
                    messageId = currentMessageId,
                    outcome = if (enterApplied) "applied" else "editor_rejected",
                )
                recordMessageRevisionIfChanged(
                    reason = "enter_send",
                    text = sentDraft,
                    caretStart = sending.selectionStart.takeIf { it >= 0 },
                    caretEnd = sending.selectionEnd.takeIf { it >= 0 },
                    issueCount = sendIssueCount,
                )
            }
            val afterSend = if (enterApplied && sentDraft != null) readFieldNow(ic) else null
            // The row above keeps this message, so it needs none for leaving the field.
            afterSend?.let(enteredText::observe)
            if (messageIdentity.onSendResult(enterApplied, sentDraft, afterSend?.text)) {
                lastRecordedRevisionKey = null
            }
        } else if (enter == WordEnd.Enter.KEY) {
            invalidateLocalTypingState()
            val downOk = ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            val upOk = ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            enterApplied = downOk && upOk
        } else {
            if (localTypingSynced && !hasSelection) {
                localPrevWord = null
                localShadow.type("\n")
                recordExpectedSelectionDelta(1)
            } else {
                invalidateLocalTypingState()
            }
            enterApplied = ic.commitText("\n", 1)
        }
        return enterApplied
    }

    /**
     * Space, a mark or Enter ends the word before the caret: works out which word its letters and
     * presses mean, writes that one where it is another, and does what the key does.
     */
    private fun handleBoundaryCommit(
        ic: InputConnection,
        end: WordEnd,
        canonicalTap: SwipePoint? = null,
        tapMetrics: KeyboardView.KeyTapMetrics? = null,
    ) {
        val boundaryText = end.boundary
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null

        val prevActiveWord = activeWord
        val prevBinding = activeSuggestionBinding
        var currentWord: String? = null
        var currentSuggestions: List<TapSuggestion> = emptyList()
        var textBeforeForContext = ""
        var localPrefixClause = ""
        var lastCharBeforeBoundary: Char? = localShadow.lastChar
        var boundaryLiveCaret: Int? = null
        val canAuto = prefsStore.autoCorrectEnabled && currentFieldPolicy.allowAutoCorrect
        var mayChange = false
        val suggester = SwipeEngineHolder.suggesterOrNull()
        // Punctuated personal forms (`w/o`, `/sig`) are one word at Space, on both paths.
        val boundaryFormIndex = latestPersonalKnowledge.formIndex
        val useLocalShadow = localTypingSynced && !hasSelection && localShadow.isSettled(boundaryFormIndex)
        var boundaryScoreLatencyMs: Long? = null

        if (useLocalShadow) {
            val shadowWord = localShadow.activeWord(boundaryFormIndex)
            currentWord = shadowWord
            if (shadowWord != null) {
                lastCharBeforeBoundary = shadowWord[shadowWord.length - 1]
                textBeforeForContext = shadowWord
                localPrefixClause = localShadow.textBeforeActiveWord(boundaryFormIndex)
                val presses = tapStream.pressesOf(shadowWord)
                mayChange = canAuto && end.mayChangeWord(currentFieldPolicy, presses, suggester?.isUndecidedWord(shadowWord, presses) == true)
                if (mayChange && suggester != null && suggester.needsBoundaryAutoCorrectCheck(shadowWord, currentProfile, sessionRevertedWords, presses = presses, autoShorthand = activeTrainerSpec == null)) {
                    // Always evaluate boundary auto-correct without prefix completions so fuzzy completions
                    // (e.g. "doctors"/"legal"/"so") never mask exact corrections ("doctor"/"leg"/"a").
                    val traceMatches = activeTapTrace.size == shadowWord.length &&
                        activeTapTrace.indices.all { i -> activeTapTrace[i].first == shadowWord[i] }
                    val tapPoints = if (traceMatches) activeTapTrace.map { it.second } else null
                    val scoreT0 = SystemClock.uptimeMillis()
                    currentSuggestions = suggester.suggestForBoundary(
                        rawWord = shadowWord,
                        previousWord = localPrevWord,
                        tapPoints = tapPoints,
                        profile = currentProfile,
                        sessionReverted = sessionRevertedWords,
                        recentContextWords = cachedContextSnapshot,
                        maxResults = 4,
                        leadingCapsAreAutomatic = fieldAutoCapitalizesWords(),
                        prefixClause = localPrefixClause,
                        grammarScorer = HarperGrammarBridge::scoreCandidatesIfLoaded,
                        // Drills measure the layout, so personal shorthands do not rewrite their words.
                        autoShorthand = activeTrainerSpec == null,
                        presses = presses,
                        boundary = boundaryText,
                    )
                    boundaryScoreLatencyMs = (SystemClock.uptimeMillis() - scoreT0).coerceAtLeast(0L)
                } else if (shadowWord == prevActiveWord && activeSuggestions.isNotEmpty()) {
                    currentSuggestions = activeSuggestions
                }
            }
        } else if (canAuto) {
            val snap = readSurrounding(ic, 64, 16)
            boundaryLiveCaret = snap.caret
            textBeforeForContext = snap.before
            lastCharBeforeBoundary = snap.before.lastOrNull()
            val found = if (!snap.hasSelection) {
                TapWordSuggester.extractActiveWord(snap.before, snap.after, boundaryFormIndex)
            } else {
                null
            }
            val presses = found?.let { tapStream.pressesOf(it.word, it.charsBeforeCursor).take(it.charsBeforeCursor) }.orEmpty()
            val slice = found?.let { end.wordBefore(found, presses) }
            if (slice != null) {
                currentWord = slice.word
                localPrefixClause = snap.before.dropLast(slice.charsBeforeCursor)
                val bindingMatchesBoundary = prevBinding != null &&
                    prevBinding.sourceWord == slice.word &&
                    prevBinding.charsBeforeCursor == slice.charsBeforeCursor &&
                    prevBinding.charsAfterCursor == slice.charsAfterCursor &&
                    (prevBinding.caret == null || boundaryLiveCaret == null || prevBinding.caret == boundaryLiveCaret)
                mayChange = end.mayChangeWord(currentFieldPolicy, presses, suggester?.isUndecidedWord(slice.word, presses) == true)
                if (mayChange && suggester != null && suggester.needsBoundaryAutoCorrectCheck(slice.word, currentProfile, sessionRevertedWords, presses = presses, autoShorthand = activeTrainerSpec == null)) {
                    val traceMatches = activeTapTrace.size == slice.word.length &&
                        activeTapTrace.indices.all { i -> activeTapTrace[i].first == slice.word[i] }
                    val tapPoints = if (traceMatches) activeTapTrace.map { it.second } else null
                    val scoreT0 = SystemClock.uptimeMillis()
                    currentSuggestions = suggester.suggestForBoundary(
                        rawWord = slice.word,
                        previousWord = slice.previousWord,
                        tapPoints = tapPoints,
                        profile = currentProfile,
                        sessionReverted = sessionRevertedWords,
                        recentContextWords = cachedContextSnapshot,
                        maxResults = 4,
                        leadingCapsAreAutomatic = fieldAutoCapitalizesWords(),
                        prefixClause = localPrefixClause,
                        grammarScorer = HarperGrammarBridge::scoreCandidatesIfLoaded,
                        // Drills measure the layout, so personal shorthands do not rewrite their words.
                        autoShorthand = activeTrainerSpec == null,
                        presses = presses,
                        boundary = boundaryText,
                    )
                    boundaryScoreLatencyMs = (SystemClock.uptimeMillis() - scoreT0).coerceAtLeast(0L)
                } else if (bindingMatchesBoundary && activeSuggestions.isNotEmpty()) {
                    currentSuggestions = activeSuggestions
                }
            }
        }

        val recordTelem = shouldRecordTelemetry()
        val offeredWords = if (recordTelem) currentSuggestions.map { it.word } else emptyList()
        val boundaryKeyCode = when {
            end is WordEnd.Enter -> KeyCode.ENTER
            boundaryText == " " -> KeyCode.SPACE
            else -> boundaryText.firstOrNull()?.code ?: 0
        }
        if (recordTelem) {
            recordKeyTelemetry(
                eventType = if (end is WordEnd.Enter) "enter" else "boundary",
                keyCode = boundaryKeyCode,
                keyLabel = boundaryText,
                canonicalTap = canonicalTap,
                // The word this boundary read, never the word last known, which can be older than the field.
                activeWordBefore = if (useLocalShadow || canAuto) currentWord else wordBeforeCaret(ic, boundaryFormIndex),
                suggestions = if (end is WordEnd.Enter) emptyList() else offeredWords,
                tapMetrics = tapMetrics,
            )
        }

        val candidate = if (mayChange && currentWord != null) {
            currentSuggestions.firstOrNull { it.autoCommit }
        } else {
            null
        }
        val verifiedForAutoCorrect = if (
            candidate != null &&
            currentWord != null &&
            !candidate.word.equals(currentWord, ignoreCase = false)
        ) {
            if (!useLocalShadow) {
                true
            } else {
                val liveBefore = runCatching { ic.getTextBeforeCursor(currentWord.length + 2, 0)?.toString() }.getOrNull()
                val liveAfter = runCatching { ic.getTextAfterCursor(1, 0)?.toString() }.getOrNull()
                val liveSelected = runCatching { ic.getSelectedText(0) }.getOrNull()
                val wordMatchesLive = liveBefore != null &&
                    liveSelected.isNullOrEmpty() &&
                    TypingShadow.matchesLiveText(currentWord, liveBefore, liveAfter.orEmpty(), boundaryFormIndex)
                if (!wordMatchesLive) {
                    Log.w(TAG, "BOUNDARY_AUTOCORRECT_ABORTED reason=shadow_mismatch")
                    invalidateLocalTypingState()
                }
                wordMatchesLive
            }
        } else {
            false
        }
        if (currentWord != null) {
            val committedWord = if (verifiedForAutoCorrect && candidate != null) candidate.word else currentWord
            publishTrainerWord(
                rawTyped = currentWord,
                decoderWord = committedWord,
                committedText = committedWord,
                offered = currentSuggestions.map { it.word },
            )
        }
        if (
            verifiedForAutoCorrect &&
            candidate != null &&
            currentWord != null &&
            !candidate.word.equals(currentWord, ignoreCase = false)
        ) {
            discardUndo()
            lastSwipeState = null
            clearActiveSuggestions()
            nextWordPredictions = if (boundaryText == " ") {
                suggester?.predictNextWords(candidate.word.substringAfterLast(' '), 3).orEmpty()
            } else {
                emptyList()
            }
            currentFieldLooksEmpty = false
            activeTapTrace.clear()
            if (boundaryText == " ") tapStream.recordSpace() else tapStream.clear()
            cursorWordContext = null
            hasSelection = false
            val preCaret = boundaryLiveCaret ?: currentKnownCollapsedCaret()
            val anchorStart = anchorStartCaret(boundaryLiveCaret)
            val inFlightCarets = pendingExpectedSelections.carets()
            val inserted = end.written(candidate.word)

            if (useLocalShadow) {
                localPrevWord = if (boundaryText == " ") candidate.word else null
                localShadow.replaceWord(currentWord, inserted, boundaryFormIndex)
                recordExpectedSelectionDelta(inserted.length - currentWord.length)
                // A long word replaced by a short one can leave too little kept text to settle the next word.
                if (!localShadow.isSettled) invalidateLocalTypingState()
            } else {
                invalidateLocalTypingState()
            }

            val autoEdit = replaceAroundCaretVerified(
                ic,
                TextEditPlanner.ReplacementExpectation(
                    precedingText = null,
                    deletedBefore = currentWord,
                    deletedAfter = "",
                    inserted = inserted,
                    followingText = null,
                    followingIsFieldEnd = false,
                    caretBefore = null,
                ),
                useComposingCommit = composingWord.matchesWord(currentWord),
            )
            val autoApplied = autoEdit.editorAccepted
            // The field does not show the word noted above.
            if (!autoApplied) invalidateLocalTypingState()
            val acOpId = TelemetryIds.newOperationId("ac")
            applyTapSurvival(
                tapSurvivalTracker.onWordFinalizedIfApplied(
                    applied = autoEdit == TextEditPlanner.ReplacementOutcome.APPLIED,
                    typedWord = currentWord,
                    finalWord = candidate.word,
                    isAutoCorrect = true,
                ),
            )
            if (recordTelem) {
                if (autoApplied && telemetrySessionOpen) {
                    telemetryRepository?.resolveCurrentFeedbackImpression(
                        telemetrySessionToken,
                        SystemClock.uptimeMillis(),
                        "auto_committed",
                    )
                }
                recordCorrectionTelemetry(
                    kind = "auto_correct",
                    beforeWord = currentWord,
                    afterWord = candidate.word,
                    contextBefore = textBeforeForContext,
                    offered = offeredWords,
                    chosenRank = 0,
                    latencyMs = boundaryScoreLatencyMs,
                    operationId = acOpId,
                    outcome = autoEdit.code,
                    errorCode = autoEdit.errorCode,
                )
            }

            if (end is WordEnd.Enter && !end.actsAfter(autoEdit)) {
                // The next Enter takes the text as it stands now, also where the editor garbles every change.
                wordBeforeCaret(ic, boundaryFormIndex)?.let { sessionRevertedWords.add(it.replace('\u2019', '\'').lowercase(Locale.US)) }
                lastAutoCorrectState = null
                showTransientNotice("Enter skipped: edit left unexpected text")
                renderStrip()
                scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
                return
            }
            val ended = if (end is WordEnd.Enter) performEnterAfterChange(ic, end, candidate.word) else autoApplied
            if (ended) {
                currentWordSeq++
                if (boundaryText == " ") {
                    updateRetrospectiveCollisionAfterSpace(
                        committedWord = candidate.word,
                        suggestions = currentSuggestions,
                        prefixClause = localPrefixClause,
                    )
                } else {
                    pendingRetroCollision = null
                    pendingRetrospectiveSwap = null
                }
            }
            lastAutoCorrectState = if (autoApplied && ended && end.canBeTakenBack) {
                buildPostEditAnchor(
                    preCaret = anchorStart,
                    deletedBefore = currentWord.length,
                    insertedText = candidate.word + boundaryText,
                    expectedPrecedingText = candidate.word + boundaryText,
                    echoGraceMs = SWIPE_SELECTION_GRACE_MS,
                    inFlight = inFlightCarets,
                    insertedFirst = inserted,
                )?.let { anchor ->
                    LastAutoCorrectState(
                        originalWord = currentWord,
                        correctedWord = candidate.word,
                        trailingText = boundaryText,
                        anchor = anchor,
                        operationId = acOpId,
                        revertKind = "auto_correct_reverted",
                    )
                }
            } else {
                null
            }
            renderStrip()
            applyLocalAutoShiftAfterBoundary(boundaryText, lastCharBeforeBoundary)
            maybeAutoReturnFromSymbols(boundaryText, lastCharBeforeBoundary)
            scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
            return
        }

        if (recordTelem && currentWord != null && offeredWords.isNotEmpty() && !offeredWords.first().equals(currentWord, ignoreCase = false)) {
            recordCorrectionTelemetry(
                kind = "suggestion_ignored",
                beforeWord = currentWord,
                afterWord = currentWord,
                offered = offeredWords,
                chosenRank = null,
                operationId = TelemetryIds.newOperationId("ig"),
            )
        }
        lastAutoCorrectState = null
        suppressedReSuggest = null
        clearActiveSuggestions()
        nextWordPredictions = if (boundaryText == " " && currentWord != null) {
            suggester?.predictNextWords(currentWord, 3).orEmpty()
        } else {
            emptyList()
        }
        activeTapTrace.clear()
        if (boundaryText == " ") {
            tapStream.recordSpace()
        } else {
            tapStream.clear()
        }
        cursorWordContext = null
        val boundaryCommitted = if (end is WordEnd.Enter) {
            lastSwipeState = null
            composingWord.finish(ic)
            performEnter(ic, end).also(editSession::afterWrite)
        } else {
            currentFieldLooksEmpty = false
            hasSelection = false
            if (useLocalShadow) {
                localPrevWord = if (boundaryText == " ") currentWord else null
                localShadow.type(boundaryText)
                recordExpectedSelectionDelta(boundaryText.length)
            } else {
                invalidateLocalTypingState()
            }
            if (composingWord.isActive) {
                var ok = false
                ic.beginBatchEdit()
                try {
                    composingWord.finish(ic)
                    ok = commitTextWithUndoClear(ic, boundaryText)
                } finally {
                    ic.endBatchEdit()
                }
                ok
            } else {
                commitTextWithUndoClear(ic, boundaryText)
            }
        }
        if (currentWord != null) {
            applyTapSurvival(tapSurvivalTracker.onWordCommittedUnchangedIfApplied(boundaryCommitted))
            if (boundaryCommitted) {
                currentWordSeq++
                if (boundaryText == " ") {
                    updateRetrospectiveCollisionAfterSpace(
                        committedWord = currentWord,
                        suggestions = currentSuggestions,
                        prefixClause = localPrefixClause,
                    )
                } else {
                    pendingRetroCollision = null
                    pendingRetrospectiveSwap = null
                }
            }
        } else {
            tapSurvivalTracker.clearActiveWord()
            // Enter ends what was typed also where no word was read.
            if (boundaryCommitted && end is WordEnd.Enter) currentWordSeq++
            if (boundaryText != " ") {
                pendingRetroCollision = null
                pendingRetrospectiveSwap = null
            }
        }
        renderStrip()
        applyLocalAutoShiftAfterBoundary(boundaryText, lastCharBeforeBoundary)
        maybeAutoReturnFromSymbols(boundaryText, lastCharBeforeBoundary)
        scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
    }

    /**
     * One-word retrospective grammar disambiguation for merged-key collisions (e.g. typing
     * `a ride road ` after `ride` collided with `wide`): checks whether the newly committed
     * following word resolves the previous word's ambiguity, and queues a 1-tap swap chip.
     */
    private fun updateRetrospectiveCollisionAfterSpace(
        committedWord: String,
        suggestions: List<TapSuggestion>,
        prefixClause: String,
    ) {
        pendingRetrospectiveSwap = null
        val prev = pendingRetroCollision
        if (
            prev != null &&
            prev.wordSeq == currentWordSeq - 1 &&
            prev.alternatives.isNotEmpty() &&
            HarperGrammarBridge.isLoaded
        ) {
            val candidates = buildList(prev.alternatives.size + 1) {
                add(prev.committedWord)
                for (alt in prev.alternatives) {
                    if (!alt.equals(prev.committedWord, ignoreCase = false)) add(alt)
                }
            }
            if (candidates.size >= 2) {
                val deltas = HarperGrammarBridge.scoreCandidatesIfLoaded(
                    prefixClause = prev.prefixClause,
                    suffixClause = committedWord,
                    candidates = candidates,
                )
                if (deltas != null && deltas.size == candidates.size) {
                    val committedScore = deltas[0]
                    var bestIdx = 0
                    var bestScore = committedScore
                    for (i in 1 until deltas.size) {
                        if (deltas[i] < bestScore) {
                            bestScore = deltas[i]
                            bestIdx = i
                        }
                    }
                    if (bestIdx > 0 && committedScore - bestScore >= RETROSPECTIVE_COLLISION_MARGIN_BITS) {
                        val winner = candidates[bestIdx]
                        val others = candidates.drop(1).filterIndexed { idx, _ -> idx + 1 != bestIdx }
                        pendingRetrospectiveSwap = PendingRetrospectiveSwap(
                            fromWord = prev.committedWord,
                            toWord = winner,
                            alternatives = others,
                            followingWord = committedWord,
                            createdAtWordSeq = currentWordSeq,
                        )
                    }
                }
            }
        }

        val hasMerged = KeyboardLayout.computeKeyGeometry(effectiveQwertyDesign()).hasMergedKeys
        if (hasMerged) {
            val alts = suggestions.asSequence()
                .filter { it.kind != TapSuggestion.Kind.COMPLETION && it.kind != TapSuggestion.Kind.SPLIT }
                .map { it.word }
                .filter { !it.equals(committedWord, ignoreCase = true) && it.none { ch -> ch.isWhitespace() } }
                .distinctBy { it.lowercase(Locale.US) }
                .take(3)
                .toList()
            pendingRetroCollision = if (alts.isNotEmpty()) {
                PendingRetrospectiveCollision(
                    committedWord = committedWord,
                    alternatives = alts,
                    prefixClause = prefixClause,
                    wordSeq = currentWordSeq,
                )
            } else {
                null
            }
        } else {
            pendingRetroCollision = null
        }
    }

    private fun resolveRetrospectiveSwapBackwardFix(
        text: String,
        backwardCaret: Int,
    ): McPheeBackwardFix? {
        val swap = pendingRetrospectiveSwap ?: return null
        if (swap.createdAtWordSeq != currentWordSeq) {
            pendingRetrospectiveSwap = null
            return null
        }
        val limit = backwardCaret.coerceIn(0, text.length)
        var pos = limit
        while (pos > 0 && text[pos - 1].isWhitespace()) pos--
        val folLen = swap.followingWord.length
        if (pos < folLen || !text.regionMatches(pos - folLen, swap.followingWord, 0, folLen)) {
            return null
        }
        val folStart = pos - folLen
        if (folStart <= 0 || !text[folStart - 1].isWhitespace()) return null
        var prevEnd = folStart
        while (prevEnd > 0 && text[prevEnd - 1].isWhitespace()) prevEnd--
        val fromLen = swap.fromWord.length
        if (prevEnd < fromLen || !text.regionMatches(prevEnd - fromLen, swap.fromWord, 0, fromLen)) {
            return null
        }
        val prevStart = prevEnd - fromLen
        if (prevStart > 0 && text[prevStart - 1].isLetterOrDigit()) return null
        return McPheeBackwardFix(
            found = true,
            issueId = "retro_collision",
            start = prevStart,
            end = prevEnd,
            from = swap.fromWord,
            to = swap.toWord,
            automatic = false,
            viterbi = false,
            source = McPheeFixSource.HARPER_GRAMMAR,
            alternatives = swap.alternatives.map { alt ->
                McPheeFix(
                    start = prevStart,
                    end = prevEnd,
                    to = alt,
                    source = McPheeFixSource.HARPER_GRAMMAR,
                    from = swap.fromWord,
                )
            },
        )
    }

    /** In these fields every word starts shifted, so a leading capital is not a deliberate Shift. */
    private fun fieldAutoCapitalizesWords(): Boolean {
        if (!prefsStore.autoCapEnabled || currentFieldDisabledReason != null) return false
        val type = currentInputEditorInfo?.inputType ?: currentInputType
        return (type and (InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)) != 0
    }

    private fun applyLocalAutoShiftAfterBoundary(boundaryText: String, charBeforeBoundary: Char?) {
        if (!prefsStore.autoCapEnabled || currentFieldDisabledReason != null) {
            updateShiftDisplay()
            return
        }
        val type = currentInputEditorInfo?.inputType ?: currentInputType
        val startsWord = boundaryText == " " || boundaryText == "\n"
        val startsSentence = boundaryText == "\n" ||
            (boundaryText == " " && charBeforeBoundary != null && charBeforeBoundary in SENTENCE_END_CHARS)
        val wanted = when {
            type and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0 -> ShiftMode.CAPS_LOCK
            type and InputType.TYPE_TEXT_FLAG_CAP_WORDS != 0 && startsWord -> ShiftMode.SHIFTED
            type and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES != 0 && startsSentence -> ShiftMode.SHIFTED
            else -> ShiftMode.OFF
        }
        shiftState.onCharacterCommitted()
        shiftState.applyAutoShift(wanted)
        updateShiftDisplay()
    }

    private enum class RevertResult {
        /** The original word is back (or the editor accepted the edit without proof either way). */
        REVERTED,
        /** The text around the caret no longer matches the correction; its revert state is spent. */
        STALE,
        /** The editor refused the edit or left the text unchanged; the revert state is kept for a retry. */
        NOT_APPLIED,
        /**
         * The field shows neither the correction nor the original word. The correction's anchor no
         * longer describes the field, so it is not retried; Undo restores the pre-revert text instead.
         */
        PARTIAL,
    }

    /** [beforeEdit] runs once the correction is known to stand, so the press that takes it back is recorded before it. */
    private fun revertAutoCorrectState(
        ic: InputConnection,
        state: LastAutoCorrectState,
        extracted: ExtractedText?,
        undoOperationId: String? = null,
        beforeEdit: () -> Unit = {},
    ): RevertResult {
        val revOpId = undoOperationId ?: TelemetryIds.newOperationId("rv")
        val full = state.correctedWord + state.trailingText
        // The text before the correction too: [full] ends with the typed boundary, so a read-back
        // ending with the restored word proves the deletion landed only when it also shows the
        // text that preceded the correction (or the caret moved back by the length change).
        val textBefore = runCatching { ic.getTextBeforeCursor(full.length + 64, 0)?.toString() }.getOrNull()
        val (liveCaret, caretIsLive) = resolveAnchorCaret(extracted)
        val verified = state.anchor.verifyAtExecution(
            liveCaret = liveCaret,
            textBeforeCursor = textBefore,
            nowMs = SystemClock.uptimeMillis(),
        )
        if (!verified) {
            return RevertResult.STALE
        }
        beforeEdit()
        // A complete field read taken before the edit, so a partial revert can be undone exactly.
        val fieldBeforeRevert = if (isSensitiveFieldSession()) null else InputBufferBorder(ic, currentPackageName).complete()
        val revertEdit = replaceAroundCaretVerified(
            ic,
            TextEditPlanner.ReplacementExpectation(
                precedingText = TextEditPlanner.revertPrecedingText(textBefore, full, state.originalWord),
                deletedBefore = full,
                deletedAfter = "",
                inserted = state.originalWord,
                followingText = null,
                followingIsFieldEnd = false,
                caretBefore = liveCaret.takeIf { caretIsLive },
            ),
        )
        val revOutcome = revertEdit.code
        val revErr = revertEdit.errorCode
        recordCorrectionTelemetry(
            kind = state.revertKind,
            beforeWord = state.correctedWord,
            afterWord = state.originalWord,
            operationId = revOpId,
            targetOperationId = state.operationId,
            outcome = revOutcome,
            errorCode = revErr,
        )
        if (undoOperationId == null) recordUiTelemetry(
            "auto_correct_revert",
            "revert",
            proseSummary = "${state.correctedWord}->${state.originalWord}",
            outcome = revOutcome,
            errorCode = revErr,
            operationId = revOpId,
            targetOperationId = state.operationId,
        )
        if (revertEdit == TextEditPlanner.ReplacementOutcome.MISMATCH) {
            // The original word is not back, so it is not suppressed. The recovery path is an undo
            // record built from two reads proven to cover the whole field (before and after this
            // edit); planUndo applies it only while the field still reads exactly what this edit left.
            val fieldAfterRevert = if (fieldBeforeRevert != null) InputBufferBorder(ic, currentPackageName).complete() else null
            val restore = if (fieldBeforeRevert != null && fieldAfterRevert != null) {
                TextEditPlanner.undoRecordRestoring(
                    beforeText = fieldBeforeRevert.text,
                    afterText = fieldAfterRevert.text,
                    restoreCaretStart = fieldBeforeRevert.start,
                    restoreCaretEnd = fieldBeforeRevert.end,
                    baseOffset = 0,
                )
            } else {
                null
            }
            lastAutoCorrectState = null
            setUndoRecord(restore, revOpId)
            activeTapTrace.clear()
            invalidateLocalTypingState()
            refreshCursorAndSuggestions(ic)
            showTransientNotice(if (restore != null) "Revert left unexpected text; Undo restores it" else "Revert left unexpected text")
            renderStrip()
            return RevertResult.PARTIAL
        }
        if (!revertEdit.editorAccepted) {
            // Nothing changed in the field: keep the correction's revert state (and do not suppress
            // the original word) so the same Backspace or Undo can try again.
            showTransientNotice("Revert skipped: editor rejected edit")
            renderStrip()
            return RevertResult.NOT_APPLIED
        }
        sessionRevertedWords.add(state.originalWord.replace('\u2019', '\'').lowercase(Locale.US))
        tapStream.resumeWord(state.originalWord)
        val undecided = SwipeEngineHolder.suggesterOrNull()
            ?.isUndecidedWord(state.originalWord, tapStream.pressesOf(state.originalWord), listOf(state.correctedWord)) == true
        lastRevertedAutoCorrect = if (undecided) null else state.originalWord to state.correctedWord
        lastAutoCorrectState = null
        discardUndo()
        activeTapTrace.clear()
        invalidateLocalTypingState()
        refreshCursorAndSuggestions(ic)
        renderStrip()
        maybeAutoShift()
        scheduleAnalyze(delayMs = ANALYZE_DEBOUNCE_MS)
        return RevertResult.REVERTED
    }

    private fun updateActiveSuggestionsFromText(
        rawBefore: String,
        rawAfter: String,
        liveCaret: Int? = currentKnownCollapsedCaret(),
    ) {
        val isGhost = TextEditPlanner.isHostGhostPlaceholder(rawBefore + rawAfter, currentPackageName)
        val before = if (isGhost) "" else TextEditPlanner.effectiveFieldText(rawBefore, currentPackageName)
        val after = if (isGhost) "" else TextEditPlanner.effectiveFieldText(rawAfter, currentPackageName)
        currentFieldLooksEmpty = before.isEmpty() && after.isEmpty()
        if (currentFieldDisabledReason != null) {
            clearActiveSuggestions(clearNextWords = true)
            activeTapTrace.clear()
            return
        }
        val suggester = SwipeEngineHolder.suggesterOrNull()
        if (suggester == null) {
            clearActiveSuggestions(clearNextWords = true)
            return
        }
        val slice = TapWordSuggester.extractActiveWord(before, after)
        if (slice == null) {
            suppressedReSuggest = null
            clearActiveSuggestions()
            nextWordPredictions = suggester.predictNextWords(SwipeTextHelper.extractPreviousWord(before), 3)
            activeTapTrace.clear()
            return
        }
        val suppressed = suppressedReSuggest
        if (suppressed != null) {
            if (suppressed.shouldSuppress(slice.word, slice.charsAfterCursor, liveCaret)) {
                clearActiveSuggestions(clearNextWords = true)
                activeTapTrace.clear()
                return
            }
            suppressedReSuggest = null
        }
        tapStream.resumeWord(slice.word, slice.charsBeforeCursor)
        val traceMatches = !slice.isMidWord &&
            activeTapTrace.size == slice.word.length &&
            activeTapTrace.indices.all { i -> activeTapTrace[i].first == slice.word[i] }
        val tapPoints = if (traceMatches) {
            activeTapTrace.map { it.second }
        } else {
            activeTapTrace.clear()
            null
        }
        val prefixLen = (before.length - slice.charsBeforeCursor).coerceAtLeast(0)
        val mergedCtx = LinkedHashSet(cachedContextWords).apply {
            addAll(TapWordSuggester.extractContextWords(before.substring(0, prefixLen)))
        }
        val suggestions = suggester.suggest(
            rawWord = slice.word,
            previousWord = slice.previousWord,
            tapPoints = tapPoints,
            profile = currentProfile,
            sessionReverted = sessionRevertedWords,
            recentContextWords = mergedCtx,
            maxResults = 4,
            leadingCapsAreAutomatic = fieldAutoCapitalizesWords(),
            presses = tapStream.pressesOf(slice.word, slice.charsBeforeCursor),
        )
        activeWord = slice.word
        nextWordPredictions = emptyList()
        activeSuggestions = suggestions
        activeSuggestionBinding = TextEditPlanner.ActiveSuggestionBinding(
            sourceWord = slice.word,
            charsBeforeCursor = slice.charsBeforeCursor,
            charsAfterCursor = slice.charsAfterCursor,
            caret = liveCaret,
            expectedBeforeSuffix = TextEditPlanner.ActiveSuggestionBinding.captureBeforeSuffix(
                before,
                slice.charsBeforeCursor,
            ),
            generation = inputGeneration,
            offeredWords = suggestions.map { it.word },
        )
    }

    private fun refreshCursorAndSuggestions(ic: InputConnection?) {
        if (ic == null) {
            cursorWordContext = null
            hasSelection = false
            clearActiveSuggestions(clearNextWords = true)
            activeTapTrace.clear()
            return
        }
        val snap = readSurrounding(ic, 512, 64)
        if (hasSelection || snap.hasSelection) {
            if (snap.hasSelection) hasSelection = true
            cursorWordContext = null
            clearActiveSuggestions(clearNextWords = true)
            currentFieldLooksEmpty = false
            activeTapTrace.clear()
            return
        }
        cursorWordContext = TextEditPlanner.findCursorWord(snap.before, snap.after)
        updateActiveSuggestionsFromText(snap.before, snap.after, snap.caret ?: currentKnownCollapsedCaret())
    }

    private fun refreshCursorWordContext(ic: InputConnection?) {
        if (ic == null) {
            cursorWordContext = null
            hasSelection = false
            return
        }
        val snap = readSurrounding(ic, 64, 64)
        if (hasSelection || snap.hasSelection) {
            if (snap.hasSelection) hasSelection = true
            cursorWordContext = null
            return
        }
        cursorWordContext = TextEditPlanner.findCursorWord(snap.before, snap.after)
    }

    private fun handleWordDelete(
        mode: WordDeleteMode,
        tapMetrics: KeyboardView.KeyTapMetrics? = null,
    ) {
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null
        val ic = currentInputConnection ?: return
        lastSwipeState = null
        lastAutoCorrectState = null
        activeTapTrace.clear()
        invalidateLocalTypingState()

        val extracted = readExtractedText(ic)
        val currentText = extracted?.text?.toString()
        if (extracted != null && currentText != null) {
            if (extracted.selectionStart != extracted.selectionEnd) {
                tapSurvivalTracker.clearActiveWord()
                return
            }
            val caret = extracted.selectionStart.coerceIn(0, currentText.length)
            val ctx = TextEditPlanner.findCursorWord(
                currentText.substring(0, caret),
                currentText.substring(caret),
            ) ?: run {
                tapSurvivalTracker.clearActiveWord()
                return
            }
            val (delStart, delEnd) = when (mode) {
                WordDeleteMode.WHOLE -> (caret - ctx.charsBefore) to (caret + ctx.charsAfter)
                WordDeleteMode.BEFORE_CURSOR -> (caret - ctx.charsBefore) to caret
                WordDeleteMode.AFTER_CURSOR -> caret to (caret + ctx.charsAfter)
            }
            if (delStart >= delEnd) {
                tapSurvivalTracker.clearActiveWord()
                return
            }
            val deletedSlice = currentText.substring(delStart, delEnd)
            val plan = TextEditPlanner.planReplacement(
                currentText = currentText,
                caretStart = caret,
                caretEnd = caret,
                start = delStart,
                end = delEnd,
                expectedOriginal = deletedSlice,
                replacement = "",
                baseOffset = extracted.startOffset,
            ) ?: run {
                tapSurvivalTracker.clearActiveWord()
                return
            }
            val edit = replacePlannedVerified(ic, plan)
            applyTapSurvival(tapSurvivalTracker.onWordDeletedIfApplied(edit == TextEditPlanner.ReplacementOutcome.APPLIED))
            val delOpId = TelemetryIds.newOperationId("wd")
            if (edit.editorAccepted) {
                currentWordSeq++
                hasSelection = false
                setUndoRecord(if (currentFieldIsPassword) null else plan.undoRecord, delOpId)
            }
            if (tapMetrics != null) {
                recordKeyTelemetry(
                    eventType = "backspace_swipe",
                    keyCode = KeyCode.DEL_WORD,
                    keyLabel = "\u2715w",
                    activeWordBefore = deletedSlice,
                    tapMetrics = tapMetrics,
                    operationId = delOpId,
                )
            }
            recordCorrectionTelemetry(
                kind = "word_deleted",
                beforeWord = deletedSlice,
                afterWord = mode.name,
                operationId = delOpId,
                outcome = edit.code,
                errorCode = edit.errorCode,
            )
            if (!edit.editorAccepted) {
                noticeUnlessChanged(edit, "Delete skipped: editor rejected selection")
                return
            }
        } else {
            if (hasSelection || !runCatching { ic.getSelectedText(0) }.getOrNull().isNullOrEmpty()) {
                tapSurvivalTracker.clearActiveWord()
                return
            }
            val readBefore = runCatching { ic.getTextBeforeCursor(64, 0)?.toString() }.getOrNull()
            val before = readBefore.orEmpty()
            val after = runCatching { ic.getTextAfterCursor(64, 0)?.toString() }.getOrNull().orEmpty()
            val ctx = TextEditPlanner.findCursorWord(before, after) ?: run {
                tapSurvivalTracker.clearActiveWord()
                return
            }
            val beforeSlice = before.substring((before.length - ctx.charsBefore).coerceIn(0, before.length))
            val afterSlice = after.substring(0, ctx.charsAfter.coerceIn(0, after.length))
            val beforeLen = if (mode != WordDeleteMode.AFTER_CURSOR) beforeSlice.length else 0
            val afterLen = if (mode != WordDeleteMode.BEFORE_CURSOR) afterSlice.length else 0
            if (beforeLen == 0 && afterLen == 0) {
                tapSurvivalTracker.clearActiveWord()
                return
            }

            val edit = replaceAroundCaretVerified(
                ic,
                TextEditPlanner.ReplacementExpectation(
                    precedingText = before.dropLast(beforeLen),
                    deletedBefore = before.takeLast(beforeLen),
                    deletedAfter = after.take(afterLen),
                    inserted = "",
                    followingText = after.drop(afterLen),
                    followingIsFieldEnd = after.length < 64,
                    caretBefore = null,
                    precedingIsFieldStart = readBefore != null && before.length < 64,
                ),
            )
            applyTapSurvival(tapSurvivalTracker.onWordDeletedIfApplied(edit == TextEditPlanner.ReplacementOutcome.APPLIED))
            if (edit.editorAccepted) {
                currentWordSeq++
            }
            val deletedSlice = when (mode) {
                WordDeleteMode.WHOLE -> beforeSlice + afterSlice
                WordDeleteMode.BEFORE_CURSOR -> beforeSlice
                WordDeleteMode.AFTER_CURSOR -> afterSlice
            }
            val delOpId = TelemetryIds.newOperationId("wd")
            if (tapMetrics != null) {
                recordKeyTelemetry(
                    eventType = "backspace_swipe",
                    keyCode = KeyCode.DEL_WORD,
                    keyLabel = "\u2715w",
                    activeWordBefore = deletedSlice,
                    tapMetrics = tapMetrics,
                    operationId = delOpId,
                )
            }
            recordCorrectionTelemetry(
                kind = "word_deleted",
                beforeWord = deletedSlice,
                afterWord = mode.name,
                operationId = delOpId,
                outcome = edit.code,
                errorCode = edit.errorCode,
            )
            hasSelection = false
            discardUndo()
        }

        refreshCursorAndSuggestions(ic)
        renderUi()
        maybeAutoShift()
        scheduleAnalyze(delayMs = 120L)
    }

    private fun clearActiveSuggestions(clearNextWords: Boolean = false) {
        activeWord = null
        activeSuggestions = emptyList()
        activeSuggestionBinding = null
        activeCrossSpaceMerge = null
        if (clearNextWords) {
            nextWordPredictions = emptyList()
        }
    }

    private fun resolveLiveExtractedCaret(ic: InputConnection): Int? {
        val extracted = readExtractedText(ic) ?: return null
        if (extracted.selectionStart < 0 || extracted.selectionStart != extracted.selectionEnd) return null
        return extracted.startOffset + extracted.selectionEnd
    }

    private fun clearFieldTransientStateAfterWipe() {
        lastSelectionStart = 0
        lastSelectionEnd = 0
        inputGeneration++
        cachedContextWords.clear()
        cachedContextSnapshot = emptySet()
        invalidateLocalTypingState()
        resetAnalysisDedupe()
        lastSwipeState = null
        lastAutoCorrectState = null
        suppressedReSuggest = null
        clearActiveSuggestions(clearNextWords = true)
        currentFieldLooksEmpty = true
        activeTapTrace.clear()
        tapStream.clear()
        latestAnalysis = null
        latestBackwardFix = null
        pendingRetroCollision = null
        pendingRetrospectiveSwap = null
        cursorWordContext = null
        hasSelection = false
    }

    private fun anchorStartCaret(readCaret: Int?): Int? =
        TextEditPlanner.anchorStartCaret(readCaret, localTypingSynced, expectedSelPos)

    private fun currentKnownCollapsedCaret(): Int? {
        if (localTypingSynced && expectedSelPos >= 0) return expectedSelPos
        if (lastSelectionStart >= 0 && lastSelectionStart == lastSelectionEnd) return lastSelectionStart
        return null
    }

    private fun resolveAnchorCaret(extracted: ExtractedText?): Pair<Int?, Boolean> {
        if (extracted != null && extracted.selectionStart >= 0 && extracted.selectionEnd >= 0) {
            val caret = if (extracted.selectionStart == extracted.selectionEnd) {
                extracted.startOffset + extracted.selectionEnd
            } else {
                null
            }
            return caret to true
        }
        val cached = if (lastSelectionStart >= 0 && lastSelectionStart == lastSelectionEnd) {
            lastSelectionStart
        } else {
            null
        }
        return cached to false
    }

    private fun buildPostEditAnchor(
        preCaret: Int?,
        deletedBefore: Int,
        insertedText: String,
        expectedPrecedingText: String,
        echoGraceMs: Long,
        maxLifetimeMs: Long? = null,
        inFlight: Set<Int> = emptySet(),
        insertedFirst: String = insertedText,
    ): TextEditPlanner.PendingCaretAnchor? = TextEditPlanner.postEditAnchor(
        preCaret = preCaret,
        deletedBefore = deletedBefore,
        insertedText = insertedText,
        lastReportedCaret = lastSelectionStart.takeIf { it >= 0 && it == lastSelectionEnd },
        inFlight = inFlight,
        expectedPrecedingText = expectedPrecedingText,
        nowMs = SystemClock.uptimeMillis(),
        echoGraceMs = echoGraceMs,
        maxLifetimeMs = maxLifetimeMs,
        insertedFirst = insertedFirst,
    )

    /** A null [anchor] (the edit's caret is unknown) leaves no added space to clean up. */
    private fun markAutoInsertedSpace(anchor: TextEditPlanner.PendingCaretAnchor?) {
        autoInsertedSpaceAnchor = anchor
    }

    private fun clearAutoInsertedSpace() {
        autoInsertedSpaceAnchor = null
    }

    /**
     * Absorbs a single reflexive Space tap right after a suggestion/next-word chip already
     * auto-inserted a trailing space, preventing accidental double spaces (`"word  |"`).
     * A second consecutive Space inserts normally.
     */
    private fun tryAbsorbRedundantAutoSpace(
        ic: InputConnection,
        canonicalTap: SwipePoint? = null,
        tapMetrics: KeyboardView.KeyTapMetrics? = null,
    ): Boolean {
        val anchor = autoInsertedSpaceAnchor ?: return false
        clearAutoInsertedSpace()
        val checkLen = anchor.expectedPrecedingText.length.coerceAtLeast(1)
        val before = runCatching { ic.getTextBeforeCursor(checkLen, 0)?.toString() }.getOrNull()
        val (liveCaret, _) = resolveAnchorCaret(readExtractedText(ic))
        if (
            !anchor.verifyAtExecution(
                liveCaret = liveCaret,
                textBeforeCursor = before,
                nowMs = SystemClock.uptimeMillis(),
            )
        ) {
            return false
        }
        recordKeyTelemetry(
            eventType = "boundary_absorbed",
            keyCode = KeyCode.SPACE,
            keyLabel = " ",
            canonicalTap = canonicalTap,
            activeWordBefore = null,
            tapMetrics = tapMetrics,
        )
        maybeAutoReturnFromSymbols(" ", null)
        renderStrip()
        return true
    }

    private fun maybeAutoReturnFromSymbols(committedText: String, charBeforeCommit: Char?) {
        val kb = keyboardView ?: return
        val cur = kb.currentLayout
        if (cur != KeyboardLayout.SYMBOLS_1 && cur != KeyboardLayout.SYMBOLS_2) return
        if (!TextEditPlanner.shouldAutoReturnFromSymbols(committedText, charBeforeCommit)) return
        kb.setLayout(KeyboardLayout.QWERTY)
        updateShiftDisplay()
    }

    private fun tryCommitPunctuationWithAutoSpaceRetract(
        ic: InputConnection,
        text: String,
        keyCode: Int,
        canonicalTap: SwipePoint? = null,
        tapMetrics: KeyboardView.KeyTapMetrics? = null,
    ): Boolean {
        val anchor = autoInsertedSpaceAnchor ?: return false
        if (text.length != 1) return false
        val before = runCatching { ic.getTextBeforeCursor(64, 0)?.toString() }.getOrNull() ?: return false
        val (liveCaret, _) = resolveAnchorCaret(readExtractedText(ic))
        if (
            !anchor.verifyAtExecution(
                liveCaret = liveCaret,
                textBeforeCursor = before,
                nowMs = SystemClock.uptimeMillis(),
            )
        ) {
            clearAutoInsertedSpace()
            return false
        }
        if (!before.endsWith(" ")) return false
        val textBeforeSpace = before.substring(0, before.length - 1)
        if (!TextEditPlanner.shouldRetractAutoSpaceBefore(text[0], textBeforeSpace)) return false
        clearAutoInsertedSpace()

        refreshJob?.cancel()
        refreshJob = null
        discardUndo()
        lastSwipeState = null
        lastAutoCorrectState = null
        suppressedReSuggest = null
        clearActiveSuggestions(clearNextWords = true)
        activeTapTrace.clear()
        tapStream.clear()
        cursorWordContext = null
        hasSelection = false
        invalidateLocalTypingState()

        ic.beginBatchEdit()
        try {
            if (!composingWord.finish(ic)) ic.finishComposingText()
            ic.deleteSurroundingText(1, 0)
            ic.commitText(text, 1)
        } finally {
            ic.endBatchEdit()
        }
        recordKeyTelemetry(
            eventType = "boundary",
            keyCode = keyCode,
            keyLabel = text,
            canonicalTap = canonicalTap,
            activeWordBefore = null,
            tapMetrics = tapMetrics,
        )
        shiftState.onCharacterCommitted()
        updateShiftDisplay()
        renderStrip()
        applyLocalAutoShiftAfterBoundary(text, null)
        scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
        return true
    }

    private fun isTapWordChar(ch: Char): Boolean =
        (ch in 'a'..'z') || (ch in 'A'..'Z') || ch == '\'' || ch == '\u2019'

    private fun canComposeActiveWord(): Boolean =
        currentFieldPolicy.allowComposing

    /** After text was sent to the field, and [accepted] or not. */
    private fun onTextPutIn(accepted: Boolean) {
        editSession.afterWrite(accepted)
        if (lastSwipeState != null) {
            lastSwipeState = null
            renderStrip()
        }
    }

    private fun commitTextWithUndoClear(ic: InputConnection, text: String): Boolean =
        ic.commitText(text, 1).also(::onTextPutIn)

    /** The text came from no key press, so the presses before it no longer tell what precedes the caret. */
    private fun recordInsertedText() =
        recordKeyTelemetry("clip_paste", KeyCode.PASTE, keyLabel = null, activeWordBefore = null, suggestions = emptyList())

    private fun pasteClipContent(clip: ClipItem) {
        if (clip.isImage) {
            pasteImageClip(clip)
            return
        }
        val ic = currentInputConnection ?: return
        clearAutoInsertedSpace()
        activeTapTrace.clear()
        tapStream.putWhole(clip.content)
        invalidateLocalTypingState()
        composingWord.finish(ic)
        commitTextWithUndoClear(ic, clip.content)
        recordInsertedText()
        hasSelection = false
        scheduleSuggestionRefresh(delayMs = 0L)
        scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
    }

    /**
     * Inserts a cached clipboard image directly into the active field:
     * - If the app advertises image MIME support in [EditorInfoCompat.getContentMimeTypes] (Signal,
     *   Discord, Messages, Gmail, ChatGPT, Claude, etc.), uses Android's native
     *   [InputConnectionCompat.commitContent] with a [androidx.core.content.FileProvider] URI.
     * - Otherwise (e.g. mobile Chrome/Firefox web editors that handle DOM `paste` events), places
     *   the FileProvider image URI on the system clipboard and triggers [android.R.id.paste].
     */
    private fun pasteImageClip(clip: ClipItem): Boolean {
        val ic = currentInputConnection ?: return false
        val editorInfo = currentInputEditorInfo ?: run {
            showTransientNotice("No active field for image paste")
            return false
        }
        val repo = clipboardRepository ?: return false
        val contentUri = repo.getFileProviderUri(clip) ?: run {
            Log.w(TAG, "IMAGE_CLIP_FILE_MISSING id=${clip.id}")
            showTransientNotice("Image file no longer available")
            return false
        }
        val mime = clip.mimeType?.takeIf { it.startsWith("image/", ignoreCase = true) } ?: "image/png"
        val targetPkg = editorInfo.packageName?.trim().orEmpty()
        if (targetPkg.isNotEmpty()) {
            runCatching {
                grantUriPermission(targetPkg, contentUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.onFailure { err ->
                Log.w(TAG, "IMAGE_URI_GRANT_FAILED pkg=$targetPkg err=${err.javaClass.simpleName}")
            }
        }

        val acceptedMimes = EditorInfoCompat.getContentMimeTypes(editorInfo)
        val acceptsCommitContent = acceptedMimes.any { accepted ->
            ClipDescription.compareMimeTypes(mime, accepted) ||
                ClipDescription.compareMimeTypes("image/*", accepted)
        }

        clearAutoInsertedSpace()
        invalidateLocalTypingState()

        if (acceptsCommitContent) {
            val contentInfo = InputContentInfoCompat(
                contentUri,
                ClipDescription("Image", arrayOf(mime)),
                null,
            )
            val ok = runCatching {
                InputConnectionCompat.commitContent(
                    ic,
                    editorInfo,
                    contentInfo,
                    InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
                    null,
                )
            }.onFailure { err ->
                Log.e(TAG, "IMAGE_COMMIT_CONTENT_ERROR pkg=$targetPkg mime=$mime err=${err.javaClass.simpleName}")
            }.getOrDefault(false)
            if (ok) {
                if (drawerMode == DrawerMode.CLIPBOARD) {
                    drawerMode = DrawerMode.KEYS
                    syncDrawerVisibility()
                    renderUi()
                }
                recordKeyTelemetry("image_paste", KeyCode.PASTE, mime)
            } else {
                Log.w(TAG, "IMAGE_COMMIT_CONTENT_REJECTED pkg=$targetPkg mime=$mime")
                showTransientNotice("This field rejected image paste")
            }
            return ok
        }

        // Host editor (e.g. mobile browser web input) did not advertise commitContent MIME types;
        // stage the FileProvider URI on the system clipboard and invoke native Paste so DOM `paste` listeners fire.
        repo.copyImageToSystemClipboard(contentUri)
        val pasted = runCatching { ic.performContextMenuAction(android.R.id.paste) }.getOrDefault(false)
        if (pasted) {
            if (drawerMode == DrawerMode.CLIPBOARD) {
                drawerMode = DrawerMode.KEYS
                syncDrawerVisibility()
                renderUi()
            }
            recordKeyTelemetry("image_paste_menu", KeyCode.PASTE, mime)
        } else {
            Log.w(TAG, "IMAGE_PASTE_UNSUPPORTED pkg=$targetPkg mime=$mime accepted=${acceptedMimes.joinToString(",")}")
            showTransientNotice("This field doesn't accept pasted images")
        }
        return pasted
    }

    private fun toggleSymbolsLayout() {
        val kb = keyboardView ?: return
        val next = when (kb.currentLayout) {
            KeyboardLayout.QWERTY -> KeyboardLayout.SYMBOLS_1
            KeyboardLayout.SYMBOLS_1 -> KeyboardLayout.SYMBOLS_2
            KeyboardLayout.SYMBOLS_2 -> KeyboardLayout.QWERTY
            else -> KeyboardLayout.SYMBOLS_1
        }
        kb.setLayout(next)
    }

    private fun maybeAutoShift() {
        maybeAutoShiftAsync()
    }

    private fun maybeAutoShiftAsync() {
        if (!prefsStore.autoCapEnabled) return
        if (currentFieldDisabledReason != null) return
        val ic = currentInputConnection ?: return
        val gen = inputGeneration
        val editMark = fieldEdits.mark()
        val inputType = currentInputEditorInfo?.inputType ?: InputType.TYPE_CLASS_TEXT
        capsJob?.cancel()
        capsJob = serviceScope.launch {
            val setByHand = shiftState.isSetByHand
            val (capsMode, caret) = withContext(icReadDispatcher) {
                val caps = runCatching { ic.getCursorCapsMode(inputType) }.getOrDefault(0)
                caps to (if (setByHand) readSurrounding(ic, 1, 0).caret else null)
            }
            if (gen != inputGeneration || !fieldEdits.unchangedSince(editMark)) return@launch
            shiftState.applyAutoShift(ShiftMode.ofCapsMode(capsMode), caret)
            updateShiftDisplay()
        }
    }

    /** The editor answers after the edits sent before the tap, so this is the caret the user saw. */
    private fun readShiftTapCaretAsync(ic: InputConnection) {
        shiftCaretJob?.cancel()
        shiftCaretJob = serviceScope.launch {
            shiftState.onTapCaretRead(withContext(icReadDispatcher) { readSurrounding(ic, 1, 0).caret })
        }
    }

    private fun updateShiftDisplay() {
        keyboardView?.setShiftMode(shiftState.mode)
    }

    private fun invalidateLocalTypingState() {
        localTypingSynced = false
        localShadow.clear()
        localPrevWord = null
        expectedSelPos = -1
        pendingExpectedSelections.clear()
    }

    private fun recordExpectedSelectionDelta(delta: Int) {
        if (expectedSelPos < 0) return
        val next = expectedSelPos + delta
        if (next < 0) {
            expectedSelPos = -1
            pendingExpectedSelections.clear()
            return
        }
        expectedSelPos = next
        pendingExpectedSelections.expect(next, reported = lastSelectionStart.takeIf { it >= 0 && it == lastSelectionEnd })
    }

    /** Whether [newSel] is the echo of the keyboard's own keystrokes ([KeystrokeEchoes.consume]). */
    private fun consumeExpectedSelectionEcho(newSel: Int): Boolean =
        newSel >= 0 && pendingExpectedSelections.consume(newSel)

    private fun resetAnalysisDedupe() {
        lastAnalyzedText = null
        lastAnalyzedBaseOffset = 0
        lastAnalyzedCaret = null
        lastAnalyzedProfile = null
        lastAnalyzedWithCaps = false
    }

    private fun mergeContextWords(words: Collection<String>) {
        if (words.isEmpty()) return
        if (cachedContextWords.addAll(words)) {
            cachedContextSnapshot = HashSet(cachedContextWords)
        }
    }

    /**
     * Zero-IPC local suggestion scoring for continuous forward typing using the shadow word buffer.
     * Runs scoring strictly on [Dispatchers.Default] with minimal coalescing delay.
     */
    private fun scheduleLocalSuggestionRefresh(delayMs: Long = LOCAL_SUGGEST_DEBOUNCE_MS) {
        refreshJob?.cancel()
        val gen = inputGeneration
        // The snapshots below are stale once the keyboard edits the field (a Writer rewrite, a paste).
        val editMark = fieldEdits.mark()
        val wordSnapshot = localShadow.activeWord().orEmpty()
        val beforeSuffixSnapshot = localShadow.bindingBeforeSuffix()
        val prevSnapshot = localPrevWord
        val caretSnapshot = if (expectedSelPos >= 0) expectedSelPos else null
        val traceSnapshot = ArrayList(activeTapTrace)
        val streamSnapshot = tapStream.snapshot()
        val pressesSnapshot = tapStream.pressesOf(wordSnapshot)
        val ctxSnapshot = cachedContextSnapshot
        val revertedSnapshot = if (sessionRevertedWords.isEmpty()) emptySet() else HashSet(sessionRevertedWords)
        val profileSnapshot = currentProfile
        val autoCapsSnapshot = fieldAutoCapitalizesWords()
        val fieldDisabled = currentFieldDisabledReason != null
        val suggester = SwipeEngineHolder.suggesterOrNull()

        refreshJob = serviceScope.launch {
            if (delayMs > 0L) delay(delayMs)
            if (gen != inputGeneration || !fieldEdits.unchangedSince(editMark)) return@launch
            if (fieldDisabled || suggester == null || wordSnapshot.isEmpty()) {
                clearActiveSuggestions()
                renderStrip()
                return@launch
            }
            var nextSuggestions: List<TapSuggestion> = emptyList()
            var nextMerge: Triple<String, String, String>? = null
            var traceMatched = false
            withContext(Dispatchers.Default) {
                traceMatched = traceSnapshot.size == wordSnapshot.length &&
                    traceSnapshot.indices.all { i -> traceSnapshot[i].first == wordSnapshot[i] }
                val tapPoints = if (traceMatched) {
                    traceSnapshot.map { it.second }
                } else {
                    TapStreamBuffer.traceForWord(streamSnapshot, wordSnapshot)
                }
                nextSuggestions = suggester.suggest(
                    rawWord = wordSnapshot,
                    previousWord = prevSnapshot,
                    tapPoints = tapPoints,
                    profile = profileSnapshot,
                    sessionReverted = revertedSnapshot,
                    recentContextWords = ctxSnapshot,
                    maxResults = 4,
                    leadingCapsAreAutomatic = autoCapsSnapshot,
                    presses = pressesSnapshot,
                )
                if (!prevSnapshot.isNullOrEmpty()) {
                    suggester.suggestCrossSpaceMerge(prevSnapshot, wordSnapshot)?.let { merged ->
                        nextMerge = Triple(prevSnapshot, wordSnapshot, merged)
                    }
                }
            }
            if (gen != inputGeneration || !fieldEdits.unchangedSince(editMark)) return@launch
            activeWord = wordSnapshot
            activeSuggestions = nextSuggestions
            activeSuggestionBinding = TextEditPlanner.ActiveSuggestionBinding(
                sourceWord = wordSnapshot,
                charsBeforeCursor = wordSnapshot.length,
                charsAfterCursor = 0,
                caret = caretSnapshot,
                expectedBeforeSuffix = beforeSuffixSnapshot,
                generation = gen,
                offeredWords = nextSuggestions.map { it.word },
            )
            activeCrossSpaceMerge = nextMerge
            nextWordPredictions = emptyList()
            currentFieldLooksEmpty = false
            if (!traceMatched) {
                activeTapTrace.clear()
            }
            feedbackLatency.onComputed(SystemClock.uptimeMillis())
            renderStrip()
        }
    }

    // Read InputConnection off the UI thread on [icReadDispatcher] and score suggestions on [Dispatchers.Default].
    private fun scheduleSuggestionRefresh(delayMs: Long = REFRESH_DEBOUNCE_MS) {
        refreshJob?.cancel()
        refreshJob = serviceScope.launch {
            if (delayMs > 0L) delay(delayMs)
            runSuggestionRefresh()
        }
    }

    private suspend fun runSuggestionRefresh() {
        val gen = inputGeneration
        val ic = currentInputConnection ?: return
        val caretLost = expectedSelPos < 0
        // A read is stale if the keyboard edited the field while it ran (a paste, a keystroke).
        val editMark = fieldEdits.mark()
        val snap = withContext(icReadDispatcher) {
            val read = readSurrounding(ic, TypingShadow.TAIL_CHARS, 32)
            // A lost caret comes back only from a read; the surrounding text may not give its offset.
            if (caretLost && read.available && !read.hasSelection && read.caret == null) {
                read.copy(caret = resolveLiveExtractedCaret(ic))
            } else {
                read
            }
        }
        if (gen != inputGeneration || !fieldEdits.unchangedSince(editMark)) return

        // A delayed Select All notification can arrive after Clear. Use the live field to expire Undo.
        if (editSession.undo?.isFullFieldClear == true &&
            EditSession.clearOutlived(snap.available, snap.hasSelection, snap.before, snap.after)
        ) discardUndo()
        if (!snap.available) {
            // A failed context read cannot prove the field is empty; keep whole-field actions reachable.
            currentFieldLooksEmpty = false
            invalidateLocalTypingState()
            clearActiveSuggestions(clearNextWords = true)
            cursorWordContext = null
            renderStrip()
            return
        }
        if (snap.hasSelection) {
            hasSelection = true
            invalidateLocalTypingState()
            cursorWordContext = null
            clearActiveSuggestions(clearNextWords = true)
            currentFieldLooksEmpty = false
            activeTapTrace.clear()
            maybeAutoShiftAsync()
            renderStrip()
            return
        }
        hasSelection = false

        val liveCaret = snap.caret ?: currentKnownCollapsedCaret()
        val suppressedSnapshot = suppressedReSuggest
        val traceSnapshot = ArrayList(activeTapTrace)
        val ctxSnapshot = cachedContextSnapshot
        val revertedSnapshot = if (sessionRevertedWords.isEmpty()) emptySet() else HashSet(sessionRevertedWords)
        val profileSnapshot = currentProfile
        val autoCapsSnapshot = fieldAutoCapitalizesWords()
        val fieldDisabled = currentFieldDisabledReason != null
        val suggester = SwipeEngineHolder.suggesterOrNull()
        val isGhostSnap = TextEditPlanner.isHostGhostPlaceholder(snap.before + snap.after, currentPackageName)
        val effectiveBefore = if (isGhostSnap) "" else TextEditPlanner.effectiveFieldText(snap.before, currentPackageName)
        val effectiveAfter = if (isGhostSnap) "" else TextEditPlanner.effectiveFieldText(snap.after, currentPackageName)
        val fieldEmpty = effectiveBefore.isEmpty() && effectiveAfter.isEmpty() && (liveCaret ?: 0) <= 0
        val pressesSnapshot = TapWordSuggester.extractActiveWord(effectiveBefore, effectiveAfter)?.let {
            tapStream.resumeWord(it.word, it.charsBeforeCursor)
            tapStream.pressesOf(it.word, it.charsBeforeCursor)
        }.orEmpty()
        val streamSnapshot = tapStream.snapshot()

        var nextCursorCtx: TextEditPlanner.CursorWordContext? = null
        var nextActiveWord: String? = null
        var nextPrevWord: String? = null
        var nextSuggestions: List<TapSuggestion> = emptyList()
        var nextBinding: TextEditPlanner.ActiveSuggestionBinding? = null
        var nextPredictions: List<String> = emptyList()
        var nextMerge: Triple<String, String, String>? = null
        var traceMatched = false
        var wasSuppressed = false

        withContext(Dispatchers.Default) {
            nextCursorCtx = TextEditPlanner.findCursorWord(effectiveBefore, effectiveAfter)
            if (!fieldDisabled && suggester != null) {
                val slice = TapWordSuggester.extractActiveWord(effectiveBefore, effectiveAfter)
                if (slice != null) {
                    nextPrevWord = slice.previousWord
                    if (suppressedSnapshot?.shouldSuppress(slice.word, slice.charsAfterCursor, liveCaret) == true) {
                        wasSuppressed = true
                    } else {
                        nextActiveWord = slice.word
                        traceMatched = !slice.isMidWord &&
                            traceSnapshot.size == slice.word.length &&
                            traceSnapshot.indices.all { i -> traceSnapshot[i].first == slice.word[i] }
                        val tapPoints = if (traceMatched) {
                            traceSnapshot.map { it.second }
                        } else if (!slice.isMidWord) {
                            TapStreamBuffer.traceForWord(streamSnapshot, slice.word)
                        } else {
                            null
                        }
                        val prefixLen = (effectiveBefore.length - slice.charsBeforeCursor).coerceAtLeast(0)
                        val mergedCtx = if (prefixLen > 0) {
                            val beforeWords = TapWordSuggester.extractContextWords(effectiveBefore.substring(0, prefixLen))
                            if (beforeWords.isEmpty()) ctxSnapshot else LinkedHashSet(ctxSnapshot).apply { addAll(beforeWords) }
                        } else {
                            ctxSnapshot
                        }
                        nextSuggestions = suggester.suggest(
                            rawWord = slice.word,
                            previousWord = slice.previousWord,
                            tapPoints = tapPoints,
                            profile = profileSnapshot,
                            sessionReverted = revertedSnapshot,
                            recentContextWords = mergedCtx,
                            maxResults = 4,
                            leadingCapsAreAutomatic = autoCapsSnapshot,
                            presses = pressesSnapshot,
                        )
                        nextBinding = TextEditPlanner.ActiveSuggestionBinding(
                            sourceWord = slice.word,
                            charsBeforeCursor = slice.charsBeforeCursor,
                            charsAfterCursor = slice.charsAfterCursor,
                            caret = liveCaret,
                            expectedBeforeSuffix = TextEditPlanner.ActiveSuggestionBinding.captureBeforeSuffix(
                                effectiveBefore,
                                slice.charsBeforeCursor,
                            ),
                            generation = gen,
                            offeredWords = nextSuggestions.map { it.word },
                        )
                        if (!slice.isMidWord && !slice.previousWord.isNullOrEmpty() &&
                            effectiveBefore.endsWith("${slice.previousWord} ${slice.word}")
                        ) {
                            suggester.suggestCrossSpaceMerge(slice.previousWord, slice.word)?.let { merged ->
                                nextMerge = Triple(slice.previousWord, slice.word, merged)
                            }
                        }
                    }
                } else {
                    nextPrevWord = SwipeTextHelper.extractPreviousWord(effectiveBefore)
                    if (!nextPrevWord.isNullOrEmpty()) {
                        nextPredictions = suggester.predictNextWords(nextPrevWord, 3)
                    }
                }
            }
        }

        if (gen != inputGeneration || !fieldEdits.unchangedSince(editMark)) return
        val liveSuppressed = suppressedReSuggest
        val suppressNow = wasSuppressed ||
            (nextBinding != null && liveSuppressed?.shouldSuppress(nextBinding.sourceWord, nextBinding.charsAfterCursor, liveCaret) == true)
        cursorWordContext = nextCursorCtx
        if (suppressNow) {
            clearActiveSuggestions(clearNextWords = true)
            activeTapTrace.clear()
        } else {
            suppressedReSuggest = null
            activeWord = nextActiveWord
            activeSuggestions = nextSuggestions
            activeSuggestionBinding = nextBinding
            activeCrossSpaceMerge = nextMerge
            nextWordPredictions = nextPredictions
            if (nextActiveWord == null || !traceMatched) {
                activeTapTrace.clear()
            }
        }
        currentFieldLooksEmpty = fieldEmpty

        // Sync local shadow buffer whenever cursor is not inside a word or identifier.
        val afterBlocksWordEnd = effectiveAfter.isNotEmpty() &&
            (isTapWordChar(effectiveAfter[0]) || effectiveAfter[0].isDigit() || effectiveAfter[0] == '_')
        val syncCaret = TextEditPlanner.syncCaret(snap.caret, expectedSelPos)
        if (!afterBlocksWordEnd && syncCaret != null) {
            localPrevWord = localShadow.syncFrom(effectiveBefore)
            localTypingSynced = true
            pendingExpectedSelections.clear()
            expectedSelPos = syncCaret
        } else {
            invalidateLocalTypingState()
        }

        maybeAutoShiftAsync()
        feedbackLatency.onComputed(SystemClock.uptimeMillis())
        renderStrip()
    }

    private fun resetSelectMode() {
        if (!selectMode) return
        selectMode = false
        keyboardView?.setSelectMode(false)
    }

    /** Shown on the voice deck when it is open, else among the suggestions; without either row, as a toast. */
    private fun showTransientNotice(message: String) {
        if (!prefsStore.showSuggestionRow && voiceDeckMode() != VoiceDeckMode.DECK) {
            android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        transientNoticeJob?.cancel()
        transientNotice = message
        renderStrip()
        transientNoticeJob = serviceScope.launch {
            delay(TRANSIENT_NOTICE_MS)
            transientNotice = null
            transientNoticeJob = null
            renderStrip()
        }
    }

    private fun clearTransientNotice(render: Boolean) {
        transientNoticeJob?.cancel()
        transientNoticeJob = null
        if (transientNotice != null) {
            transientNotice = null
            if (render) renderStrip()
        }
    }

    private fun handleNavKey(
        ic: InputConnection,
        keyCode: Int,
        canonicalTap: SwipePoint? = null,
        tapMetrics: KeyboardView.KeyTapMetrics? = null,
    ): Boolean {
        val dpad = when (keyCode) {
            KeyCode.LEFT, KeyCode.WORD_LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
            KeyCode.RIGHT, KeyCode.WORD_RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
            KeyCode.UP -> KeyEvent.KEYCODE_DPAD_UP
            KeyCode.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
            KeyCode.HOME -> KeyEvent.KEYCODE_MOVE_HOME
            KeyCode.END -> KeyEvent.KEYCODE_MOVE_END
            else -> null
        }
        if (dpad != null) {
            var meta = 0
            if (keyCode == KeyCode.WORD_LEFT || keyCode == KeyCode.WORD_RIGHT) meta = meta or KeyEvent.META_CTRL_ON
            if (selectMode) meta = meta or KeyEvent.META_SHIFT_ON
            prepareForCaretMove()
            val now = SystemClock.uptimeMillis()
            val downOk = runCatching {
                ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, dpad, 0, meta))
            }.getOrDefault(false)
            val upOk = runCatching {
                ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, dpad, 0, meta))
            }.getOrDefault(false)
            if (!downOk || !upOk) {
                Log.w(
                    TAG,
                    "nav_key_rejected code=$keyCode dpad=$dpad meta=$meta down=$downOk up=$upOk pkg=${currentPackageName ?: "unknown"}",
                )
                showTransientNotice("Field rejected cursor move")
            }
            recordKeyTelemetry("nav", keyCode, dpad.toString(), canonicalTap = canonicalTap, tapMetrics = tapMetrics)
            return true
        }
        when (keyCode) {
            KeyCode.NAV -> {
                keyboardView?.setLayout(KeyboardLayout.NAV)
                renderUtilityBar()
                recordKeyTelemetry("nav", keyCode, "Nav", canonicalTap = canonicalTap, tapMetrics = tapMetrics)
            }
            KeyCode.SELECT_TOGGLE -> {
                selectMode = !selectMode
                keyboardView?.setSelectMode(selectMode)
                recordKeyTelemetry("nav", keyCode, "Sel", canonicalTap = canonicalTap, tapMetrics = tapMetrics)
            }
            KeyCode.ERR_PREV -> {
                jumpToAdjacentIssue(direction = -1)
                recordKeyTelemetry("nav", keyCode, "ErrPrev", canonicalTap = canonicalTap, tapMetrics = tapMetrics)
            }
            KeyCode.ERR_NEXT -> {
                jumpToAdjacentIssue(direction = +1)
                recordKeyTelemetry("nav", keyCode, "ErrNext", canonicalTap = canonicalTap, tapMetrics = tapMetrics)
            }
            KeyCode.DEL_WORD_BEFORE -> {
                recordKeyTelemetry("nav", keyCode, "DelWordBefore", canonicalTap = canonicalTap, tapMetrics = tapMetrics)
                onDeleteWordBeforeCursor()
            }
            KeyCode.DEL_WORD -> {
                recordKeyTelemetry("nav", keyCode, "\u2715w", canonicalTap = canonicalTap, tapMetrics = tapMetrics)
                onDeleteWholeWord()
            }
            KeyCode.DEL_WORD_AFTER -> {
                recordKeyTelemetry("nav", keyCode, "DelWordAfter", canonicalTap = canonicalTap, tapMetrics = tapMetrics)
                onDeleteWordAfterCursor()
            }
            KeyCode.SELECT_ALL -> onEditCommand(EditCommand.ALL)
            KeyCode.CUT -> onEditCommand(EditCommand.CUT)
            KeyCode.COPY -> onEditCommand(EditCommand.COPY)
            KeyCode.PASTE -> onEditCommand(EditCommand.PASTE)
            else -> return false
        }
        return true
    }

    private fun prepareForCaretMove() {
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null
        feedbackLatency.onInput(SystemClock.uptimeMillis())
        composingWord.finish(currentInputConnection)
        advanceWordBoundary()
        editSession.forgetEdit()
        lastSwipeState = null
        lastAutoCorrectState = null
        clearAutoInsertedSpace()
        suppressedReSuggest = null
        clearActiveSuggestions()
        activeTapTrace.clear()
        tapStream.clear()
        invalidateLocalTypingState()
        renderStrip()
    }

    private fun scheduleAnalyze(delayMs: Long, force: Boolean = false) {
        analyzeJob?.cancel()
        if (currentFieldDisabledReason != null) {
            latestAnalysis = null
            latestBackwardFix = null
            resetAnalysisDedupe()
            renderUi()
            return
        }
        val engine = McPheeRuntimeHolder.engineOrNull()
        if (engine == null) {
            renderUi()
            return
        }
        analyzeJob = serviceScope.launch {
            if (delayMs > 0L) delay(delayMs)
            val ic = currentInputConnection ?: return@launch
            val genAtStart = inputGeneration
            // A read the keyboard's own edit overtook (a Writer rewrite the editor did not confirm) is stale.
            val editMark = fieldEdits.mark()
            val extracted = withContext(icReadDispatcher) { readExtractedText(ic) } ?: return@launch
            if (genAtStart != inputGeneration || !fieldEdits.unchangedSince(editMark)) return@launch
            val rawText = extracted.text?.toString() ?: return@launch
            val text = TextEditPlanner.effectiveFieldText(rawText, currentPackageName)
            if (text.isEmpty() && rawText.isNotEmpty()) {
                // Host-injected ghost placeholder (e.g. Gmail's "\u200bHelp me writeSwipe ➞"): treat as empty.
                latestAnalysis = null
                latestBackwardFix = null
                currentFieldLooksEmpty = true
                lastAnalyzedText = ""
                lastAnalyzedBaseOffset = extracted.startOffset
                lastAnalyzedCaret = 0
                lastAnalyzedProfile = currentProfile
                lastAnalyzedWithCaps = drawerMode.isMcpheePanelOpen
                renderUi()
                return@launch
            }
            val caret = if (extracted.selectionStart == extracted.selectionEnd) {
                extracted.selectionStart.coerceIn(0, text.length)
            } else {
                null
            }
            val backwardCaret = extracted.selectionEnd.coerceIn(0, text.length)
            val includeCaps = drawerMode.isMcpheePanelOpen
            val profileSnapshot = currentProfile

            if (
                !force &&
                text == lastAnalyzedText &&
                extracted.startOffset == lastAnalyzedBaseOffset &&
                caret == lastAnalyzedCaret &&
                profileSnapshot == lastAnalyzedProfile &&
                (!includeCaps || lastAnalyzedWithCaps)
            ) {
                return@launch
            }

            try {
                val imeCheck = engine.analyzeForIme(
                    text = text,
                    profile = profileSnapshot,
                    caret = caret,
                    backwardCaret = backwardCaret,
                    includeCaps = includeCaps,
                )
                if (genAtStart != inputGeneration || !fieldEdits.unchangedSince(editMark)) return@launch
                latestAnalysis = imeCheck.analysis
                latestBackwardFix = if (imeCheck.backwardFix.found) {
                    imeCheck.backwardFix
                } else {
                    resolveRetrospectiveSwapBackwardFix(text, backwardCaret) ?: imeCheck.backwardFix
                }
                lastAnalyzedText = text
                lastAnalyzedBaseOffset = extracted.startOffset
                lastAnalyzedCaret = caret
                lastAnalyzedProfile = profileSnapshot
                lastAnalyzedWithCaps = includeCaps
                if (text.isNotBlank() && shouldRecordTelemetry()) {
                    val shadowDiverged = if (localTypingSynced && caret != null) {
                        val liveSlice = TapWordSuggester.extractActiveWord(
                            text.substring(0, caret),
                            text.substring(caret),
                        )
                        val expectedWord = localShadow.activeWord()
                        val liveWord = liveSlice?.word
                        expectedWord != liveWord
                    } else {
                        null
                    }
                    recordMessageRevisionIfChanged(
                        reason = "analyze",
                        text = text,
                        caretStart = extracted.selectionStart.takeIf { it >= 0 },
                        caretEnd = extracted.selectionEnd.takeIf { it >= 0 },
                        issueCount = imeCheck.analysis.counts.total,
                        shadowDiverged = shadowDiverged,
                    )
                }
                val flaggedLowers = imeCheck.analysis.issues
                    .filter { it.classification == "misspelled" || it.classification == "unknown" }
                    .mapTo(HashSet()) { it.value.lowercase(Locale.US) }
                val suggester = SwipeEngineHolder.suggesterOrNull()
                val ctxFromText = withContext(Dispatchers.Default) {
                    TapWordSuggester.extractContextWords(text).filterTo(LinkedHashSet()) { w ->
                        w !in flaggedLowers && (suggester == null || suggester.isKnownWord(w))
                    }
                }
                if (genAtStart != inputGeneration || !fieldEdits.unchangedSince(editMark)) return@launch
                mergeContextWords(ctxFromText)
                renderUi()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "Analyze error: ${t.javaClass.simpleName}")
            }
        }
    }

    /**
     * Deletes the expected spans around the caret and inserts the replacement as one batch edit,
     * never inserting when the editor refused the deletion, then reads back both sides of the
     * caret to classify what the editor actually did ([TextEditPlanner.classifyReplacementReadback]).
     */
    private fun replaceAroundCaretVerified(
        ic: InputConnection,
        expect: TextEditPlanner.ReplacementExpectation,
        useComposingCommit: Boolean = false,
    ): TextEditPlanner.ReplacementOutcome {
        var deletedOk = false
        var committedOk = false
        if (useComposingCommit && expect.deletedAfter.isEmpty() && composingWord.matchesWord(expect.deletedBefore)) {
            committedOk = composingWord.commitReplacement(ic, expect.inserted)
            deletedOk = committedOk
        } else {
            ic.beginBatchEdit()
            try {
                if (!composingWord.finish(ic)) ic.finishComposingText()
                val deletes = expect.deletedBefore.isNotEmpty() || expect.deletedAfter.isNotEmpty()
                deletedOk = !deletes || ic.deleteSurroundingText(expect.deletedBefore.length, expect.deletedAfter.length)
                committedOk = deletedOk && (expect.inserted.isEmpty() || ic.commitText(expect.inserted, 1))
            } finally {
                ic.endBatchEdit()
            }
        }
        // Read back after every attempt: a refused call can still follow a partial change (for
        // example a deletion that landed before the insertion was refused). Read-backs pass the
        // same border scrub as the windows the expectation was built from.
        val readBefore =
            ic.getTextBeforeCursor(expect.beforeWindow, 0)?.toString()?.let { InputBufferBorder.scrub(it, currentPackageName) }
        val readAfter = if (expect.afterWindow > 0) {
            ic.getTextAfterCursor(expect.afterWindow, 0)?.toString()?.let { InputBufferBorder.scrub(it, currentPackageName) }
        } else {
            null
        }
        val caretAfter = if (expect.caretBefore != null) resolveLiveExtractedCaret(ic) else null
        val outcome = TextEditPlanner.classifyReplacementReadback(
            deletedOk = deletedOk,
            committedOk = committedOk,
            readBefore = readBefore,
            readAfter = readAfter,
            caretAfter = caretAfter,
            expect = expect,
            packageName = currentPackageName,
        )
        if (outcome != TextEditPlanner.ReplacementOutcome.APPLIED) {
            Log.w(TAG, "REPLACEMENT_NOT_VERIFIED outcome=${outcome.name} caretBefore=${expect.caretBefore} caretAfter=$caretAfter")
        }
        if (outcome == TextEditPlanner.ReplacementOutcome.MISMATCH) onUnexpectedText()
        return outcome
    }

    /** [commitPlannedReplacement], judged by what the field shows afterwards. */
    private fun replacePlannedVerified(
        ic: InputConnection,
        plan: TextEditPlanner.PlannedReplacement,
    ): TextEditPlanner.ReplacementOutcome {
        val committed = commitPlannedReplacement(ic, plan.undoRecord.baseOffset, plan)
        val after = readExtractedText(ic)
        val outcome = TextEditPlanner.classifyPlannedReadback(
            committedOk = committed,
            plan = plan,
            readText = after?.text?.toString(),
            readOffset = after?.startOffset ?: 0,
        )
        if (outcome != TextEditPlanner.ReplacementOutcome.APPLIED) {
            Log.w(TAG, "PLANNED_REPLACEMENT_NOT_VERIFIED outcome=${outcome.name}")
        }
        if (outcome == TextEditPlanner.ReplacementOutcome.MISMATCH) onUnexpectedText()
        return outcome
    }

    /**
     * The field no longer matches what local typing state assumes; callers skip every acceptance
     * effect ([TextEditPlanner.ReplacementOutcome.editorAccepted] is false).
     */
    private fun onUnexpectedText() {
        invalidateLocalTypingState()
        showTransientNotice("Edit left unexpected text")
    }

    /** Says that nothing was changed; [onUnexpectedText] has said it where something was. */
    private fun noticeUnlessChanged(outcome: TextEditPlanner.ReplacementOutcome, notice: String) {
        if (outcome != TextEditPlanner.ReplacementOutcome.MISMATCH) showTransientNotice(notice)
    }

    /** What an edit did, as its telemetry rows say it (`outcome`, `error_code`). */
    private class EditResult(val outcome: String, val errorCode: String?, val accepted: Boolean) {
        constructor(seen: TextEditPlanner.ReplacementOutcome) : this(seen.code, seen.errorCode, seen.editorAccepted)
    }

    /** The edit was given up before anything was sent to the editor. */
    private fun editAborted(reason: String) = EditResult("aborted", reason, accepted = false)

    private fun applySpanEdit(
        start: Int,
        end: Int,
        expectedOriginal: String?,
        replacement: String,
        expectedBaseOffset: Int? = lastAnalyzedBaseOffset,
        operationId: String? = null,
    ): EditResult {
        lastSwipeState = null
        lastAutoCorrectState = null
        clearAutoInsertedSpace()
        activeTapTrace.clear()
        if (expectedOriginal == null) {
            Log.w(TAG, "SPAN_EDIT_REJECTED_NO_EXPECTED start=$start end=$end")
            showTransientNotice("Edit skipped: text changed")
            scheduleAnalyze(delayMs = 0L)
            return editAborted("NO_EXPECTED")
        }
        val ic = currentInputConnection ?: return editAborted("NO_IC")
        val extracted = readExtractedText(ic) ?: return editAborted("NO_EXTRACTED")
        if (expectedBaseOffset != null && extracted.startOffset != expectedBaseOffset) {
            Log.w(
                TAG,
                "SPAN_EDIT_REJECTED_BASE_DRIFT expected=$expectedBaseOffset actual=${extracted.startOffset}",
            )
            showTransientNotice("Edit skipped: field scrolled")
            scheduleAnalyze(delayMs = 0L)
            return editAborted("BASE_DRIFT")
        }
        val currentText = extracted.text?.toString() ?: return editAborted("NO_TEXT")
        val plan = TextEditPlanner.planReplacement(
            currentText = currentText,
            caretStart = extracted.selectionStart,
            caretEnd = extracted.selectionEnd,
            start = start,
            end = end,
            expectedOriginal = expectedOriginal,
            replacement = replacement,
            baseOffset = extracted.startOffset,
        )
        publishTrainerEditTap()
        if (plan == null) {
            Log.w(TAG, "Skipped stale McPhee span edit")
            scheduleAnalyze(delayMs = 0L)
            return editAborted("STALE_SPAN")
        }
        val edit = replacePlannedVerified(ic, plan)
        if (!edit.editorAccepted) {
            noticeUnlessChanged(edit, "Edit skipped: editor rejected selection")
            scheduleAnalyze(delayMs = 0L)
            return EditResult(edit)
        }
        hasSelection = false
        setUndoRecord(plan.undoRecord, operationId)
        refreshCursorAndSuggestions(ic)
        renderStrip()
        scheduleAnalyze(delayMs = 0L)
        return EditResult(edit)
    }

    private fun applyFullRewrite(
        ic: InputConnection,
        beforeText: String,
        caretStart: Int,
        caretEnd: Int,
        afterText: String,
        operationId: String? = null,
    ): EditResult {
        lastSwipeState = null
        val skipped = editAborted("REWRITE_SKIPPED")
        if (beforeText == afterText) return skipped
        var prefix = 0
        val minLen = minOf(beforeText.length, afterText.length)
        while (prefix < minLen && beforeText[prefix] == afterText[prefix]) {
            prefix++
        }
        var suffix = 0
        while (
            suffix < (minLen - prefix) &&
            beforeText[beforeText.length - 1 - suffix] == afterText[afterText.length - 1 - suffix]
        ) {
            suffix++
        }
        val sliceStart = prefix
        val sliceEnd = beforeText.length - suffix
        val sliceReplacement = afterText.substring(prefix, afterText.length - suffix)

        val extracted = readExtractedText(ic) ?: return skipped
        val latest = extracted.text?.toString() ?: return skipped
        if (latest != beforeText) {
            Log.w(TAG, "Skipped stale McPhee full rewrite")
            return skipped
        }
        publishTrainerEditTap()
        val plan = TextEditPlanner.planReplacement(
            currentText = latest,
            caretStart = caretStart,
            caretEnd = caretEnd,
            start = sliceStart,
            end = sliceEnd,
            expectedOriginal = latest.substring(sliceStart, sliceEnd),
            replacement = sliceReplacement,
            baseOffset = extracted.startOffset,
        ) ?: return skipped
        val edit = replacePlannedVerified(ic, plan)
        if (edit.editorAccepted) {
            setUndoRecord(plan.undoRecord, operationId)
        } else {
            noticeUnlessChanged(edit, "Rewrite skipped: editor rejected selection")
        }
        return EditResult(edit)
    }

    private fun commitPlannedReplacement(
        ic: InputConnection,
        baseOffset: Int,
        plan: TextEditPlanner.PlannedReplacement,
    ): Boolean {
        invalidateLocalTypingState()
        var applied = false
        var restored = false
        ic.beginBatchEdit()
        try {
            if (!composingWord.finish(ic)) ic.finishComposingText()
            // Fail closed: never call commitText at an unrelated caret/selection if setSelection fails.
            val selected = ic.setSelection(baseOffset + plan.selectStart, baseOffset + plan.selectEnd)
            if (selected) {
                applied = ic.commitText(plan.replacement, 1)
                if (applied) {
                    restored = ic.setSelection(baseOffset + plan.newCaretStart, baseOffset + plan.newCaretEnd)
                }
            }
        } finally {
            ic.endBatchEdit()
        }
        if (applied) {
            // Where the calls left the caret: the planned one if it was set, else after the committed text.
            if (restored) {
                expectOwnSelection(baseOffset + plan.newCaretStart, baseOffset + plan.newCaretEnd)
            } else {
                val afterCommit = baseOffset + plan.selectStart + plan.replacement.length
                expectOwnSelection(afterCommit, afterCommit)
            }
        } else {
            Log.w(
                TAG,
                "PLANNED_REPLACEMENT_FAILED start=${plan.selectStart} end=${plan.selectEnd} base=$baseOffset pkg=${currentPackageName ?: "unknown"}",
            )
        }
        return applied
    }

    private fun jumpToAdjacentIssue(direction: Int) {
        val ic = currentInputConnection ?: return
        val issues = latestAnalysis?.issues.orEmpty()
        if (issues.isEmpty()) {
            showTransientNotice(latestAnalysis?.grammarFailureNote ?: "No McPhee issues")
            return
        }
        val extracted = readExtractedText(ic) ?: return
        val textLen = extracted.text?.length ?: return
        val caret = extracted.selectionStart.coerceIn(0, textLen)
        val sorted = issues.sortedBy { it.start }
        val target = if (direction >= 0) {
            sorted.firstOrNull { it.start > caret } ?: sorted.first()
        } else {
            sorted.lastOrNull { it.end < caret } ?: sorted.last()
        }
        val s = target.start.coerceIn(0, textLen)
        val e = target.end.coerceIn(s, textLen)
        val base = extracted.startOffset
        prepareForCaretMove()
        if (ic.setSelection(base + s, base + e)) expectOwnSelection(base + s, base + e)
        scheduleSuggestionRefresh(delayMs = 0L)
    }

    private fun jumpToNextOccurrence(issue: McPheeIssue) {
        val ic = currentInputConnection ?: return
        val extracted = readExtractedText(ic) ?: return
        val textLen = extracted.text?.length ?: return
        val (rawStart, rawEnd) = if (issue.occurrences.isNotEmpty()) {
            val idx = TextEditPlanner.nextOccurrenceIndex(
                occurrences = issue.occurrences,
                currentSelStart = extracted.selectionStart,
                currentSelEnd = extracted.selectionEnd,
            )
            val span = issue.occurrences.getOrNull(idx) ?: return
            span.start to span.end
        } else if (issue.end > issue.start) {
            issue.start to issue.end
        } else {
            return
        }
        val s = rawStart.coerceIn(0, textLen)
        val e = rawEnd.coerceIn(s, textLen)
        val base = extracted.startOffset
        prepareForCaretMove()
        if (ic.setSelection(base + s, base + e)) expectOwnSelection(base + s, base + e)
    }

    private fun refreshDictSummary() {
        // Until the personal store is open there is nothing to show: the checker's lists hold lowercase keys only.
        personalKnowledgeStore?.let {
            latestPersonalKnowledge = it.snapshot()
            latestDictSummary = dictSummaryFromKnowledge(latestPersonalKnowledge)
        }
        resetAnalysisDedupe()
        scheduleSuggestionRefresh(delayMs = 0L)
        renderUi()
    }

    private fun renderUi() {
        renderStrip()
        renderLayoutSwitcher()
        mcpheePanelView?.updateState(
            profile = currentProfile,
            analysis = latestAnalysis,
            originReport = latestOriginReport,
            dictSummary = latestDictSummary,
            aiState = aiUiState,
            wordChooser = wordChooserState,
            pngState = pngUiState,
        )
        clipboardPanelView?.updateClips(recentClips)
        clipboardPanelView?.updatePhrases(savedPhrases)
    }

    private fun renderLayoutSwitcher() {
        layoutSwitcherBarView?.render(
            KeyboardChangerState.Snapshot(
                design = prefsStore.qwertyDesign,
                previousDesign = prefsStore.previousQwertyDesign,
                heightPreset = prefsStore.heightPreset,
                numberRowEnabled = prefsStore.numberRowEnabled,
                showToolRow = prefsStore.showToolRow,
                showSuggestionRow = prefsStore.showSuggestionRow,
                alphabeticalWithinKey = prefsStore.alphabeticalWithinKey,
                spreadKeyLetters = prefsStore.spreadKeyLetters,
                vowelAccentEnabled = prefsStore.vowelAccentEnabled,
                muteRareLetters = prefsStore.muteRareLetters,
                alwaysUppercaseKeys = prefsStore.alwaysUppercaseKeys,
                touchAdaptMode = prefsStore.touchAdaptMode,
                slideTypingEnabled = prefsStore.slideTypingEnabled,
                autoCorrectEnabled = prefsStore.autoCorrectEnabled,
                autoCapEnabled = prefsStore.autoCapEnabled,
                hapticsEnabled = prefsStore.hapticsEnabled,
                layoutStats = latestLayoutStats,
                pinnedDesigns = prefsStore.pinnedDesigns(),
            ),
        )
    }

    private fun renderUtilityBar() {
        unifiedToolAreaView?.renderUtilityControls(
            cursorWord = cursorWordContext,
            editing = editingState(),
            navActive = drawerMode == DrawerMode.KEYS && keyboardView?.currentLayout == KeyboardLayout.NAV,
            showNavButton = !effectiveQwertyDesign().hasTopLevelNav,
        )
    }

    private fun renderStrip() {
        renderUtilityBar()
        val curWord = activeWord
        val tapWordActive = lastSwipeState == null &&
            (curWord != null || (localTypingSynced && localShadow.hasRun))
        keyboardView?.setInActiveTapWord(tapWordActive)
        val activeUnknown = curWord != null &&
            SwipeEngineHolder.suggesterOrNull()?.isVerifiedWord(curWord) == false
        val activeUndecided = curWord != null && SwipeEngineHolder.suggesterOrNull()?.isUndecidedWord(
            curWord,
            tapStream.pressesOf(curWord, activeSuggestionBinding?.charsBeforeCursor ?: curWord.length),
            activeSuggestions.map { it.word },
        ) == true
        val matchingPhrases = if (curWord != null && savedPhrases.isNotEmpty()) {
            val low = curWord.lowercase(Locale.US)
            savedPhrases.filter { it.shortcut.isNotEmpty() && it.shortcut == low }
        } else {
            emptyList()
        }
        val allowPrivateSnippets = currentFieldPolicy.allowPrivateSnippets && !currentFieldSawSensitivePaste
        val matchingSnippets = if (curWord != null) {
            latestPersonalKnowledge.matchSnippets(
                curWord,
                allowPrivate = allowPrivateSnippets,
                limit = 2,
                profile = currentProfile,
            )
        } else {
            emptyList()
        }
        val selectedSynWord = if (
            hasSelection &&
            !currentFieldIsPassword &&
            curWord == null &&
            currentFieldDisabledReason == null &&
            lastSelectionStart >= 0 &&
            lastSelectionEnd >= 0 &&
            kotlin.math.abs(lastSelectionEnd - lastSelectionStart) in 2..32
        ) {
            val rawSel = runCatching { currentInputConnection?.getSelectedText(0)?.toString()?.trim() }.getOrNull()
            if (!rawSel.isNullOrEmpty() && rawSel.length in 2..28 && rawSel.all { it.isLetter() || it == '\'' || it == '\u2019' }) {
                rawSel
            } else {
                null
            }
        } else {
            null
        }
        val pendingDraftWords = if (writerReturnJob == null) {
            WriterHandoff.peekPendingReturn()
                ?.takeIf { writerFieldEligible() }
                ?.let { WritingArchiveHelper.countWords(it.editedText) }
        } else {
            null
        }
        unifiedToolAreaView?.render(
            runtimeState = runtimeState,
            analysis = latestAnalysis,
            backwardFix = latestBackwardFix,
            fieldDisabledReason = currentFieldDisabledReason,
            activeMcpheePanel = drawerMode == DrawerMode.MCPHEE_ISSUES,
            activeAiPanel = drawerMode == DrawerMode.MCPHEE_AI,
            activeClipPanel = drawerMode == DrawerMode.CLIPBOARD,
            activeLayoutChanger = drawerMode == DrawerMode.KEYS && layoutChangerOpen,
            activeLayoutCode = effectiveQwertyDesign().chipCode,
            transientNotice = transientNotice,
            voiceSession = shownVoiceSession(),
            hasLastDictation = voiceSession.isActive && voiceDraftStore.lastDictation != null,
            swipeAlternatives = lastSwipeState?.alternatives.orEmpty(),
            activeSuggestions = activeSuggestions,
            activeWord = curWord,
            activeWordIsUnknown = activeUnknown,
            activeWordIsUndecided = activeUndecided,
            suggestionGeneration = activeSuggestionBinding?.generation ?: inputGeneration,
            nextWordPredictions = nextWordPredictions,
            // Drills measure the layout and store what they typed, so they offer no personal shortcuts.
            matchingPhrases = if (activeTrainerSpec == null) matchingPhrases else emptyList(),
            matchingSnippets = if (activeTrainerSpec == null) matchingSnippets else emptyList(),
            crossSpaceMerge = activeCrossSpaceMerge,
            selectedWordForSynonyms = selectedSynWord,
            pendingWriterDraftWords = pendingDraftWords,
            revertedAutoCorrect = lastRevertedAutoCorrect,
        )
    }

    private fun readSurrounding(
        ic: InputConnection,
        beforeChars: Int,
        afterChars: Int,
    ): SurroundingSnapshot {
        val rawBefore: String
        val rawAfter: String
        val startShown: Boolean
        val hasSel: Boolean
        val absCaret: Int?
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val st = runCatching { ic.getSurroundingText(beforeChars, afterChars, 0) }.getOrNull()
                ?: return SurroundingSnapshot("", "", hasSelection = false, available = false)
            val text = st.text
            val low = minOf(st.selectionStart, st.selectionEnd).coerceIn(0, text.length)
            val high = maxOf(st.selectionStart, st.selectionEnd).coerceIn(0, text.length)
            rawBefore = text.subSequence(0, low).toString()
            rawAfter = text.subSequence(high, text.length).toString()
            startShown = low < beforeChars
            hasSel = low != high
            absCaret = if (low == high && st.offset >= 0 && st.selectionStart >= 0) st.offset + low else null
        } else {
            val selected = runCatching { ic.getSelectedText(0) }.getOrNull()
            if (!selected.isNullOrEmpty()) {
                return SurroundingSnapshot("", "", hasSelection = true, caret = null)
            }
            val readBefore = runCatching { ic.getTextBeforeCursor(beforeChars, 0)?.toString() }.getOrNull()
            rawBefore = readBefore.orEmpty()
            startShown = readBefore != null && readBefore.length < beforeChars
            rawAfter = runCatching { ic.getTextAfterCursor(afterChars, 0)?.toString() }.getOrNull().orEmpty()
            hasSel = false
            absCaret = null
        }
        // Single border quarantine: scrub Gmail/WebView ghost placeholders ONCE at the InputConnection boundary.
        val isGhost = TextEditPlanner.isHostGhostPlaceholder(rawBefore + rawAfter, currentPackageName)
        val cleanBefore = if (isGhost) "" else InputBufferBorder.scrub(rawBefore, currentPackageName)
        val cleanAfter = if (isGhost) "" else InputBufferBorder.scrub(rawAfter, currentPackageName)
        return SurroundingSnapshot(
            before = cleanBefore,
            after = cleanAfter,
            hasSelection = hasSel,
            caret = if (isGhost) 0 else absCaret,
            afterIsFieldEnd = rawAfter.length < afterChars,
            beforeIsFieldStart = startShown,
        )
    }

    private fun readExtractedText(ic: InputConnection): ExtractedText? {
        return runCatching { ic.getExtractedText(ExtractedTextRequest(), 0) }.getOrNull()
    }

    /**
     * Reads a complete, atomic editor target snapshot for voice dictation without ever treating
     * a null/failed `getSelectedText(0)` or cached selection as proof of an empty selection.
     */
    private fun readVoiceTargetSnapshot(ic: InputConnection): TextEditPlanner.VoiceTargetSnapshot? =
        readExtractedVoiceTarget(ic) ?: readSurroundingVoiceTarget(ic)

    private fun readExtractedVoiceTarget(ic: InputConnection): TextEditPlanner.VoiceTargetSnapshot? {
        val extracted = readExtractedText(ic) ?: return null
        val isPartial = extracted.partialStartOffset >= 0 || extracted.partialEndOffset >= 0
        return TextEditPlanner.buildVoiceTargetFromExtracted(
            text = extracted.text?.toString(),
            startOffset = extracted.startOffset,
            selectionStart = extracted.selectionStart,
            selectionEnd = extracted.selectionEnd,
            isPartialWindow = isPartial,
        )
    }

    /** The word that ends at the caret, read from the field; null with a selection or inside a word. */
    private fun wordBeforeCaret(ic: InputConnection, formIndex: PersonalFormIndex?): String? {
        val snap = readSurrounding(ic, 64, 16)
        if (snap.hasSelection) return null
        val slice = TapWordSuggester.extractActiveWord(snap.before, snap.after, formIndex) ?: return null
        return if (slice.isMidWord) null else slice.word
    }

    private fun readSurroundingVoiceTarget(ic: InputConnection): TextEditPlanner.VoiceTargetSnapshot? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val st = runCatching {
            ic.getSurroundingText(TextEditPlanner.VOICE_BEFORE_CAPTURE_CHARS, TextEditPlanner.VOICE_AFTER_CAPTURE_CHARS, 0)
        }.getOrNull() ?: return null
        return TextEditPlanner.buildVoiceTargetFromSurrounding(
            text = st.text.toString(),
            offset = st.offset,
            selectionStart = st.selectionStart,
            selectionEnd = st.selectionEnd,
        )
    }

    private fun computeFieldPolicy(attribute: EditorInfo?): FieldPolicy =
        FieldPolicy.fromEditorInfo(
            info = attribute,
            honorAppNoSuggestions = if (::prefsStore.isInitialized) prefsStore.honorAppNoSuggestions else false,
            isUserUnlocked = isUserUnlocked(),
        )

    private fun layoutForEditorInfo(attribute: EditorInfo?): KeyboardLayout {
        val cls = (attribute?.inputType ?: EditorInfo.TYPE_CLASS_TEXT) and EditorInfo.TYPE_MASK_CLASS
        return when (cls) {
            EditorInfo.TYPE_CLASS_NUMBER -> KeyboardLayout.NUMBER
            EditorInfo.TYPE_CLASS_PHONE -> KeyboardLayout.PHONE
            else -> KeyboardLayout.QWERTY
        }
    }

    private fun enterLabelForEditorInfo(attribute: EditorInfo?): String {
        val opts = attribute?.imeOptions ?: 0
        if ((opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return "\u21b5"
        return when (opts and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> "Go"
            EditorInfo.IME_ACTION_SEARCH -> "Search"
            EditorInfo.IME_ACTION_SEND -> "Send"
            EditorInfo.IME_ACTION_NEXT -> "Next"
            EditorInfo.IME_ACTION_DONE -> "Done"
            else -> "\u21b5"
        }
    }

    companion object {
        private const val TAG = "KeyboardService"
        private const val ANALYZE_DEBOUNCE_MS = 450L
        private const val BOUNDARY_ANALYZE_DEBOUNCE_MS = 280L
        private const val LOCAL_SUGGEST_DEBOUNCE_MS = 16L
        private const val REFRESH_DEBOUNCE_MS = 60L
        private const val DELETE_REFRESH_DEBOUNCE_MS = 55L
        private const val TRANSIENT_NOTICE_MS = 2500L
        private const val WRITER_RETURN_SETTLE_MS = 350L
        private const val WRITER_WHOLE_FIELD_UNREADABLE = "Could not read the whole field for McPhee Writer"
        private const val SWIPE_SELECTION_GRACE_MS = 600L
        private const val AUTO_SPACE_SELECTION_GRACE_MS = 1200L
        private const val TOUCH_CALIBRATION_REFRESH_MS = 60_000L
        private const val RETROSPECTIVE_COLLISION_MARGIN_BITS = 1.5f
        private val SENTENCE_END_CHARS = charArrayOf('.', '!', '?', '\n')
        private val AUTO_CORRECT_PUNCTUATION = hashSetOf('.', ',', '!', '?', ';', ':')
    }
}
