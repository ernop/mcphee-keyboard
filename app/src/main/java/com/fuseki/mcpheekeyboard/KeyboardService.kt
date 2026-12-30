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
import com.fuseki.mcpheekeyboard.image.RenderedPngOutput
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
import com.fuseki.mcpheekeyboard.mcphee.BackspaceScrubSession
import com.fuseki.mcpheekeyboard.mcphee.ComposingWordState
import com.fuseki.mcpheekeyboard.mcphee.ContentWithheld
import com.fuseki.mcpheekeyboard.mcphee.Deletion
import com.fuseki.mcpheekeyboard.mcphee.EditActivity
import com.fuseki.mcpheekeyboard.mcphee.EditMeter
import com.fuseki.mcpheekeyboard.mcphee.EditOutcome
import com.fuseki.mcpheekeyboard.mcphee.EditSession
import com.fuseki.mcpheekeyboard.mcphee.EditorWindow
import com.fuseki.mcpheekeyboard.mcphee.FieldEditing
import com.fuseki.mcpheekeyboard.mcphee.HeldEnter
import com.fuseki.mcpheekeyboard.mcphee.SelectAllObservation
import com.fuseki.mcpheekeyboard.mcphee.FieldPolicy
import com.fuseki.mcpheekeyboard.mcphee.HarperGrammarBridge
import com.fuseki.mcpheekeyboard.mcphee.FieldEditClock
import com.fuseki.mcpheekeyboard.mcphee.InputBufferBorder
import com.fuseki.mcpheekeyboard.mcphee.KeystrokeEchoes
import com.fuseki.mcpheekeyboard.mcphee.LiteralChoiceTracker
import com.fuseki.mcpheekeyboard.mcphee.LiteralQwertySession
import com.fuseki.mcpheekeyboard.mcphee.OwnSelections
import com.fuseki.mcpheekeyboard.mcphee.PrivateTexts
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
import com.fuseki.mcpheekeyboard.mcphee.UnexpectedSelectionLog
import com.fuseki.mcpheekeyboard.mcphee.WordDeleteMode
import com.fuseki.mcpheekeyboard.mcphee.WordEnd
import com.fuseki.mcpheekeyboard.mcphee.resolveShiftUpLevel
import com.fuseki.mcpheekeyboard.suggest.ContinuationAdvice
import com.fuseki.mcpheekeyboard.suggest.FieldTyping
import com.fuseki.mcpheekeyboard.suggest.LetterInputOrigin
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.RuleVerdict
import com.fuseki.mcpheekeyboard.suggest.ActiveWordSlice
import com.fuseki.mcpheekeyboard.suggest.TapSuggestion
import com.fuseki.mcpheekeyboard.suggest.TapWordSuggester
import com.fuseki.mcpheekeyboard.suggest.TypingShadow
import com.fuseki.mcpheekeyboard.suggest.WordDecision
import com.fuseki.mcpheekeyboard.suggest.WordRules
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeEngineHolder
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
import com.fuseki.mcpheekeyboard.ui.AimPointsInUse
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
import com.fuseki.mcpheekeyboard.voice.DictationWordPicker
import com.fuseki.mcpheekeyboard.voice.DictationWords
import com.fuseki.mcpheekeyboard.voice.VoiceDictationController
import com.fuseki.mcpheekeyboard.voice.VoiceDraftOrigin
import com.fuseki.mcpheekeyboard.voice.VoiceDraftStore
import com.fuseki.mcpheekeyboard.voice.VoiceEnd
import com.fuseki.mcpheekeyboard.voice.VoiceSessionSnapshot
import com.fuseki.mcpheekeyboard.voice.VoiceSessionState
import com.fuseki.mcpheekeyboard.voice.VoiceTextFormatter
import com.fuseki.mcpheekeyboard.voice.newDictationId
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
        /** Whether the strip offers [originalWord], to be put back in front of [trailingText]. */
        val offersOriginal: Boolean = false,
    )

    /** [word] is back in the place of its [correction]; [end], the Space or mark after it, still stands there. */
    private data class RevertedAutoCorrect(val word: String, val correction: String, val end: String)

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

    private val serviceScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + toldWhenNotStored { showTransientNotice("Not done: $it") })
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
    private val literalQwertySession = LiteralQwertySession()
    private val literalChoiceTracker = LiteralChoiceTracker()
    private var lastShownContinuationKey: String? = null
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

    /** What the keyboard knows of a field goes by this name, for the way back to it. */
    private val fieldName: String get() = "$currentPackageName/$currentFieldId"
    private var currentProfile: String = PrefsStore.PROFILE_STANDARD
    private var currentFieldPolicy: FieldPolicy = FieldPolicy.DEFAULT
    private var currentFieldIsPassword: Boolean = false
    private var currentFieldIsIncognito: Boolean = false
    private var currentFieldSawSensitivePaste: Boolean = false
    private val privateTexts = PrivateTexts()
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
    private fun automaticWordFor(word: String): String = typing.shown?.written ?: word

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

    private data class PendingRetrospectiveCheck(
        val collision: PendingRetrospectiveCollision,
        val followingWord: String,
        val createdAtWordSeq: Int,
    )

    private var pendingRetroCollision: PendingRetrospectiveCollision? = null
    private var pendingRetrospectiveCheck: PendingRetrospectiveCheck? = null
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
    private val aimPoints = AimPointsInUse()

    /** What was learned of how the keys are pressed. The Standard setting goes by the painted keys alone, in finding words too. */
    private val touchCalibrationInUse: TouchCalibration.Profile
        get() = if (prefsStore.touchAdaptMode == PrefsStore.TouchAdaptMode.OFF) TouchCalibration.EMPTY else aimPoints.profile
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
        record?.let {
            noticePrivateText(it.textBefore)
            noticePrivateText(it.expectedAfterText)
        }
        val hadUndo = editSession.hasUndo
        editSession.remember(record, operationId, isContentWithheld(), nowMs = SystemClock.uptimeMillis())
        if (hadUndo != editSession.hasUndo) renderUtilityBar()
    }

    /** A return from Writer can be undone whatever its outcome, but only a proven one takes the place of a Clear's Undo. */
    private fun rememberWriterReturn(result: RewriteResult) {
        val record = result.undo ?: return
        noticePrivateText(record.textBefore)
        noticePrivateText(record.expectedAfterText)
        val hadUndo = editSession.hasUndo
        editSession.remember(
            record,
            null,
            isContentWithheld(),
            proven = result.outcome == Rewrite.APPLIED,
            nowMs = SystemClock.uptimeMillis(),
        )
        if (hadUndo != editSession.hasUndo) renderUtilityBar()
    }

    /** Captures a pre-edit field snapshot waypoint when starting a new editing run, pausing, or editing a selection. */
    private fun captureWaypointIfNeeded(
        ic: InputConnection,
        nextActivity: EditActivity,
        force: Boolean = false,
        reason: String = "",
        nowMs: Long = SystemClock.uptimeMillis(),
    ) {
        if (currentFieldIsPassword || isContentWithheld()) return
        if (!force && !editSession.shouldSnapshotBefore(nextActivity, hasSelection, nowMs)) return
        val snap = InputBufferBorder(ic, currentPackageName).snapshot() ?: return
        noticePrivateText(snap.text)
        if (isContentWithheld()) return
        val hadUndo = editSession.hasUndo
        editSession.recordWaypoint(
            text = snap.text,
            caretStart = snap.start,
            caretEnd = snap.end,
            baseOffset = snap.offset,
            sensitive = false,
            reason = reason.ifEmpty { nextActivity.name.lowercase() },
            dirtyAfter = false,
            nowMs = nowMs,
        )
        if (hadUndo != editSession.hasUndo) renderUtilityBar()
    }

    /** Captures a pre-delete waypoint only when there is actually text on the side being deleted. */
    private fun captureDeleteWaypointIfNeeded(
        ic: InputConnection,
        nextActivity: EditActivity,
        nowMs: Long = SystemClock.uptimeMillis(),
    ) {
        if (currentFieldIsPassword || isContentWithheld()) return
        if (!editSession.shouldSnapshotBefore(nextActivity, hasSelection = false, nowMs)) return
        val snap = InputBufferBorder(ic, currentPackageName).snapshot() ?: return
        if (nextActivity == EditActivity.BACKSPACE && snap.offset == 0 && snap.low == 0 && snap.high == 0) return
        if (nextActivity == EditActivity.FORWARD_DELETE && snap.low == snap.high && snap.high >= snap.text.length) return
        noticePrivateText(snap.text)
        if (isContentWithheld()) return
        val hadUndo = editSession.hasUndo
        editSession.recordWaypoint(
            text = snap.text,
            caretStart = snap.start,
            caretEnd = snap.end,
            baseOffset = snap.offset,
            sensitive = false,
            reason = nextActivity.name.lowercase(),
            dirtyAfter = false,
            nowMs = nowMs,
        )
        if (hadUndo != editSession.hasUndo) renderUtilityBar()
    }

    /** Captures a post-edit structural waypoint (such as sentence end or newline) so Undo stops cleanly there. */
    private fun capturePostEditWaypoint(
        ic: InputConnection,
        reason: String,
        nowMs: Long = SystemClock.uptimeMillis(),
    ) {
        if (currentFieldIsPassword || isContentWithheld()) return
        val snap = InputBufferBorder(ic, currentPackageName).snapshot() ?: return
        noticePrivateText(snap.text)
        if (isContentWithheld()) return
        val hadUndo = editSession.hasUndo
        editSession.recordWaypoint(
            text = snap.text,
            caretStart = snap.start,
            caretEnd = snap.end,
            baseOffset = snap.offset,
            sensitive = false,
            reason = reason,
            dirtyAfter = false,
            nowMs = nowMs,
        )
        if (hadUndo != editSession.hasUndo) renderUtilityBar()
    }

    private fun noteFieldMutated(
        activity: EditActivity,
        mutated: Boolean = true,
        nowMs: Long = SystemClock.uptimeMillis(),
    ) {
        val hadUndo = editSession.hasUndo
        editSession.noteActivity(activity, nowMs = nowMs, mutated = mutated)
        if (hadUndo != editSession.hasUndo) renderUtilityBar()
    }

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

    /** Told of everything that happens to the text, and asked what becomes of the word at the caret. */
    private val typing = FieldTyping(::recordMeantLetters, SwipeEngineHolder::suggesterOrNull)
    private val activeWord: String? get() = typing.shown?.question?.word
    private val offeredWords: List<String> get() = typing.row?.words.orEmpty()
    private var activeSuggestionBinding: TextEditPlanner.ActiveSuggestionBinding? = null
    private var nextWordPredictions: List<String> = emptyList()
    private var activeCrossSpaceMerge: Triple<String, String, String>? = null
    private var currentFieldLooksEmpty: Boolean = true
    private var cursorWordContext: TextEditPlanner.CursorWordContext? = null
    private var hasSelection: Boolean = false
    private var lastSelectionStart: Int = -1
    private var lastSelectionEnd: Int = -1
    private var lastAutoCorrectState: LastAutoCorrectState? = null
    private var lastWordReadOp: Triple<String, String, String>? = null
    private var lastRevertedAutoCorrect: RevertedAutoCorrect? = null
        set(value) { field = value?.takeUnless { isSensitiveFieldSession() } }

    /**
     * What is still offered for the last word: that Backspace takes back its correction or its swipe, its other
     * readings, and Keep and Prefer. Over once the field changes in another way or the keyboard is hidden.
     */
    private fun forgetLastWord() {
        lastSwipeState = null
        lastAutoCorrectState = null
        lastWordReadOp = null
        lastRevertedAutoCorrect = null
        suppressedReSuggest = null
    }

    /** Keep and Prefer are about the word at the caret, and go with it. */
    private fun forgetRevertedWordUnlessAt(textBefore: String, textAfter: String) {
        val back = lastRevertedAutoCorrect ?: return
        if (!TypingShadow.matchesLiveText(back.word, textBefore, textAfter, latestPersonalKnowledge.formIndex, back.end)) lastRevertedAutoCorrect = null
    }

    private val cachedContextWords = LinkedHashSet<String>()
    private var cachedContextSnapshot: Set<String> = emptySet()

    /** Letters that already stood in the field were changed: with them it should show [word] before [caret]. No longer known after an edit since [mark]. */
    private data class ChangedLetters(val word: String, val caret: Int, val mark: Long)

    /** Until a read shows what the field made of it ([checkChangedLetters]). */
    private var changedLetters: ChangedLetters? = null

    /** This field refused or garbled such a change, so the letters that stand in it are left alone while typing. */
    private var leavesLetters = false

    // In-memory shadow state for continuous forward typing so taps and Space commits avoid UI-thread Binder IPC.
    private var localTypingSynced: Boolean = false
    private val localShadow = TypingShadow()

    /** What [localShadow] held when the keyboard last lost track of the text: by it the field is known again after it was left. */
    private var lastKnownText: TypingShadow.Snapshot? = null
    private val composingWord = ComposingWordState()

    private var heldEnter: HeldEnter? = null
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
    private var capsJob: Job? = null
    private var shiftCaretJob: Job? = null
    private var writerReturnJob: Job? = null
    private var writerLaunchJob: Job? = null
    private var transientNoticeJob: Job? = null
    private val noticeLine = NoticeLine()
    private var inputGeneration: Long = 0L
    private var selectMode = false
    /** The selections the keyboard's own moves and replacements will report; their echoes skip analysis. */
    private val ownSelections = OwnSelections()
    /** Active horizontal Backspace scrub session while the finger holds the ruler track. */
    private data class ScrubTarget(val ic: InputConnection, val original: EditorWindow, val session: BackspaceScrubSession)
    private var activeBackspaceScrub: ScrubTarget? = null
    private data class TelemetryConfigSnapshot(
        val qwertyDesign: PrefsStore.QwertyDesign,
        val heightPreset: PrefsStore.HeightPreset,
        val numberRowEnabled: Boolean,
        val touchAdaptMode: PrefsStore.TouchAdaptMode,
        val slideTypingEnabled: Boolean,
        val lettersFollow: Boolean,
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
        // Clear stale layout calibration synchronously in BOTH KeyboardService and
        // SwipeEngineHolder/TapWordSuggester BEFORE applyPrefsToViews() so the old layout's
        // profile is never combined with the new physical layout geometry.
        if (geometryChanged) aimPoints.forget()
        if (geometryChanged || (prevConfig != null && prevConfig.touchAdaptMode != nextConfig.touchAdaptMode)) {
            SwipeEngineHolder.updateTouchCalibration(touchCalibrationInUse, aimPoints.geometry)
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
        if (prevConfig != null && prevConfig.qwertyDesign != nextConfig.qwertyDesign) {
            finishLiteralQwerty(literalQwertySession.exit("exit_layer"), refreshBoard = false)
        }
        applyPrefsToViews()
        syncDrawerVisibility()
        renderUtilityBar()
        val fieldChanged = prevDisabledReason != currentFieldDisabledReason
        // The strip marks what Space writes, which the layout and the switches for corrections and capitals decide too.
        if (fieldChanged || configChanged) scheduleSuggestionRefresh(delayMs = 0L)
        if (fieldChanged) scheduleAnalyze(delayMs = 0L, force = true)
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
        lettersFollow = prefsStore.lettersFollow(chosenLayoutHasMergedKeys),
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
        useBoard(prefsStore.qwertyDesign)
        SwipeEngineHolder.ensureStarted(this)
        HarperGrammarBridge.setScoringFailureListener { code ->
            Log.e(TAG, "HARPER_SCORE_FAILED code=$code")
            serviceScope.launch {
                recordUiTelemetry("grammar_scoring", "score", outcome = "error", errorCode = code)
            }
        }
        voiceController = VoiceDictationController(
            context = this,
            configProvider = ::voiceLlmConfig,
            isOrdinaryWord = ::isOrdinaryDictatedWord,
            isContentWithheld = ::voiceContentWithheld,
            dictationWords = ::dictationWords,
            callback = object : VoiceDictationController.Callback {
                override fun onVoiceSessionChanged(snapshot: VoiceSessionSnapshot) {
                    voiceSession = snapshot
                    // Whatever ends a session decides about its stored draft: an insert, or onVoiceEnded.
                    if (snapshot.isActive && !voiceDraftStore.save(snapshot.persistableDraft)) {
                        reportVoiceDraftWriteFailure(deleting = snapshot.persistableDraft == null)
                    }
                    renderStrip()
                }

                override fun onVoiceUndo(all: VoiceSessionSnapshot) {
                    if (!voiceDraftStore.keepBeforeUndo(all.asPast)) reportVoiceDraftWriteFailure(deleting = false)
                }

                override fun onVoiceFinalText(finished: VoiceSessionSnapshot) = commitVoiceDictation(finished)

                override fun onVoiceEnded(ended: VoiceSessionSnapshot, how: VoiceEnd, errorCode: String?) {
                    activeVoiceAnchor = null
                    if (!voiceDraftStore.closeWithoutInsert(ended.asPast)) reportVoiceDraftWriteFailure(deleting = true)
                    recordVoiceDictation(ended, outcome = how.code, errorCode = errorCode)
                }

                override fun onVoiceError(errorCode: String, userMessage: String) {
                    recordUiTelemetry("voice_dictation", "error", outcome = "error", errorCode = errorCode)
                    if (errorCode == "VOICE_PERMISSION") {
                        launchMicPermissionRequest()
                    } else if (errorCode == "VOICE_API_KEY_MISSING" || errorCode == "VOICE_CONFIG_UNREADABLE") {
                        launchVoiceSettings()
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
                    SwipeEngineHolder.updatePersonalization(touchCalibrationInUse, aimPoints.geometry, latestPersonalModel)
                    if (!latestPersonalModel.isReady) refreshTouchCalibrationAsync(force = true)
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
        return meteredConnection?.takeIf { it.host === host }
            ?: MeteredInputConnection(host, editMeter, fieldEdits).also { it.undoSession = editSession; meteredConnection = it }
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
        changedLetters = null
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
            if (isContentWithheld()) typing.forgetField()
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
            setAsideVoiceDictation()
            forgetLastWord()
            leavesLetters = false
            typing.startField(fieldName, textLeft = lastKnownText)
            lastKnownText = null
            clearActiveSuggestions(clearNextWords = true)
            cursorWordContext = null
            endNotices()
            resetSelectMode()
            cachedContextWords.clear()
            cachedContextSnapshot = emptySet()
            latestAnalysis = null
            latestBackwardFix = null
            pendingRetroCollision = null
            pendingRetrospectiveCheck = null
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
                preview = null,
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
            finishLiteralQwerty(literalQwertySession.exit("exit_field"), refreshBoard = false)
            literalChoiceTracker.clearUnknown()
            openTelemetrySessionIfNeeded(openReason = "field_start")
        }
        val endedWriterAutoReturn = WriterHandoff.autoReturnGate.onInputStart(
            pending = WriterHandoff.peekPendingReturn(),
            pkg = newPkg,
            fieldId = newFieldId,
            isEditor = (attribute?.inputType ?: InputType.TYPE_NULL) != InputType.TYPE_NULL,
            ownApp = newPkg == packageName,
            sameEditor = sameField,
        )
        if (endedWriterAutoReturn) {
            recordUiTelemetry("strip_writer_return", "auto_apply", outcome = "aborted", errorCode = "OTHER_EDITOR_FIRST")
        }

        val activeDesign = effectiveQwertyDesign()
        useBoard(activeDesign)
        keyboardView?.let { kb ->
            kb.setQwertyDesign(activeDesign)
            kb.setLayout(pendingLayout)
            kb.setEnterLabel(pendingEnterLabel)
            kb.setSlideTypingEnabled(prefsStore.slideTypingEnabled && !currentFieldIsPassword && !literalQwertySession.isBoardActive)
            kb.setCornerFlickEnabled(prefsStore.cornerFlickEnabled && !literalQwertySession.isBoardActive)
            kb.setContinuationCueMode(prefsStore.continuationCueMode)
        }
        shiftState.onStartInput(sameField)
        updateShiftDisplay()
        if (sameField) performHeldEnter() else heldEnter = null
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        postureTracker.start(currentDisplayRotation())
        if (!restarting && aimPoints.openField()) useAimPoints()
        if (!telemetrySessionOpen) {
            openTelemetrySessionIfNeeded(openReason = "view_start")
        }
        readFieldSoon()
        layoutChangerOpen = prefsStore.layoutChangerOpen
        val layoutNotice = prefsStore.pendingLayoutNotice
        if (layoutNotice != null) {
            prefsStore.pendingLayoutNotice = null
            layoutChangerOpen = true
            layoutSwitcherBarView?.setCatalogExpanded(true)
            reportNotice(layoutNotice)
        }
        telemetryRepository?.problem?.value?.let(::showRecordingProblem)
        applyPrefsToViews()
        if (aimPoints.none) refreshTouchCalibrationAsync(force = false)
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
        typing.caretMoved()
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
        personalKnowledgeStore?.run {
            openIfRefused()
            takeNotice()?.let(::reportNotice)
        }
        showDueReport()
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
            if (selectionChanged) recordUnqueuedSelection(oldSelStart, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
            return
        }
        if (activeBackspaceScrub != null && ownSelection) {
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
            typing.caretMoved()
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
            recordUnqueuedSelection(oldSelStart, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
            composingWord.finish(currentInputConnection)
            refreshJob?.cancel()
            refreshJob = null
            inputGeneration++
            feedbackLatency.onInput(SystemClock.uptimeMillis())
            advanceWordBoundary()
            finishLiteralQwerty(literalQwertySession.exit("exit_field"))
            clearActiveSuggestions(clearNextWords = true)
            editSession.onCaretMoved()
            typing.caretMoved()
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
    private fun recordUnqueuedSelection(
        oldSelStart: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        val selectionEvent = when {
            !localTypingSynced -> "unsynced_selection"
            newSelStart == newSelEnd && newSelStart == expectedSelPos -> "selection_at_known_caret"
            else -> "unexpected_selection"
        }
        // Logged only where the key rows are recorded: never in a password or private field, after a
        // sensitive paste, or with telemetry off.
        if (selectionEvent == "unexpected_selection" && shouldRecordTelemetry()) {
            Log.i(
                TAG,
                UnexpectedSelectionLog.line(
                    knownCaret = expectedSelPos,
                    oldSelStart = oldSelStart,
                    newSelStart = newSelStart,
                    newSelEnd = newSelEnd,
                    candidatesStart = candidatesStart,
                    candidatesEnd = candidatesEnd,
                    awaitedCarets = pendingExpectedSelections.carets(),
                    composing = composingWord.isActive,
                ),
            )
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
        onBackspaceScrubCancel()
        composingWord.resetLocalOnly()
        heldEnter = null
        endEditSession()
        super.onFinishInput()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        onBackspaceScrubCancel()
        composingWord.finish(currentInputConnection)
        heldEnter = null
        forgetLastWord()
        endEditSession(sameField = !finishingInput)
        if (::postureTracker.isInitialized) {
            postureTracker.stop()
        }
        if (currentFieldIsPassword || currentFieldIsIncognito) {
            clipboardRepository?.markCurrentClipboardSuppressed()
        }
        closeTelemetrySession(currentInputConnection, closeReason = "view_finish")
        refreshTouchCalibrationAsync(force = false)
        setAsideVoiceDictation()
        finishLiteralQwerty(literalQwertySession.exit("exit_field"), refreshBoard = false)
        literalChoiceTracker.clearUnknown()
        updateContinuationAdvice(null)
        keyboardView?.dismissPopups()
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
        endNotices()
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

    /** The private [text] goes into this field, whose content is withheld from here on, also when it is entered again. */
    private fun withholdFor(text: String?, reason: String) {
        text?.let { privateTexts.putInto(fieldName, it) }
        markSensitivePasteForCurrentField(reason)
    }

    /**
     * Before [text], as the field shows it, is stored: an app pastes a private clip without telling the keyboard, and what
     * was put into this field may still be there from the last time.
     */
    private fun noticePrivateText(text: String) {
        if (isContentWithheld()) return
        if (privateTexts.standIn(fieldName, text, clipboardRepository?.privateClip)) markSensitivePasteForCurrentField("private_text")
    }

    private fun markSensitivePasteForCurrentField(reason: String) {
        currentFieldSawSensitivePaste = true
        editSession.clearSensitive()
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
            preview = null,
        )
        closeTelemetrySession(ic = null, captureFinalText = false, closeReason = reason)
    }

    private fun showRecordingProblem(problem: RecordingProblem) {
        if (prefsStore.telemetryEnabled) reportNotice(problem.notice)
    }

    private fun shouldRecordTelemetry(): Boolean =
        isUserUnlocked() &&
            !isContentWithheld() &&
            prefsStore.telemetryEnabled &&
            telemetryRepository != null

    private fun advanceWordBoundary() {
        tapSurvivalTracker.clearActiveWord()
        literalChoiceTracker.clearUnknown()
        literalQwertySession.clearTokenFlagsOnly()
        currentWordSeq++
    }

    private fun emitLiteralChoiceOutcomes(outcomes: List<LiteralChoiceTracker.ChoiceOutcome>) {
        if (outcomes.isEmpty()) return
        for (o in outcomes) {
            recordUiTelemetry(
                controlId = "literal_choice",
                action = o.action,
                settingSummary = o.sourceEventType,
                targetOperationId = o.keyOperationId,
                includeActiveWord = false,
            )
        }
    }

    private fun finishLiteralQwerty(
        exitRecord: LiteralQwertySession.ExitRecord?,
        refreshBoard: Boolean = true,
    ) {
        if (exitRecord == null) return
        val elapsedMs = (SystemClock.uptimeMillis() - exitRecord.enteredMonoMs).coerceAtLeast(0L)
        recordUiTelemetry(
            controlId = "literal_qwerty",
            action = exitRecord.action,
            settingSummary = "base=${exitRecord.baseDesign.id};letters=${exitRecord.lettersTyped};mid=${if (exitRecord.startedMidWord) 1 else 0};ms=$elapsedMs",
            operationId = TelemetryIds.newOperationId("lq"),
            targetOperationId = exitRecord.entryOperationId,
            includeActiveWord = false,
        )
        if (refreshBoard) {
            applyPrefsToViews()
            renderStrip()
        }
    }

    private fun updateContinuationAdvice(advice: ContinuationAdvice?) {
        val effective = advice?.takeIf {
            it.hasCue && prefsStore.continuationCueMode != PrefsStore.ContinuationCueMode.OFF
        }
        keyboardView?.setContinuationAdvice(effective)
        val key = effective?.let {
            "${it.exactLongerCount}:${it.exactKeys}:${it.possibleKeys}:${prefsStore.continuationCueMode.id}"
        }
        if (key != lastShownContinuationKey) {
            if (effective != null) {
                recordUiTelemetry(
                    controlId = "continuation",
                    action = "shown",
                    settingSummary = "n=${effective.exactLongerCount};ex=${effective.exactKeys};po=${effective.possibleKeys};all=${effective.allLetterKeys};m=${prefsStore.continuationCueMode.id}",
                    includeActiveWord = false,
                )
            } else if (lastShownContinuationKey != null) {
                recordUiTelemetry(
                    controlId = "continuation",
                    action = "cleared",
                    settingSummary = "m=${prefsStore.continuationCueMode.id}",
                    includeActiveWord = false,
                )
            }
            lastShownContinuationKey = key
        }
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

    /** The letters that taps of the open session were meant for, by their tokens; null for one that is not known any more. */
    private fun recordMeantLetters(letters: Map<Int, Char?>) {
        if (!shouldRecordTelemetry() || !telemetrySessionOpen) return
        telemetryRepository?.markMeantLetters(telemetrySessionToken, letters)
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
        noticePrivateText(reading.text)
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
        typing.startSession()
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
            calibrationReady = !aimPoints.none,
            calibrationSamples = aimPoints.profile.presses,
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
        val readingIsCurrent = fieldReadJob?.isActive != true && enteredText.isCurrent(editMeter.mark)
        if (captureFinalText && shouldRecordTelemetry() && ic != null && !readingIsCurrent) readFieldNow(ic)?.let(::observeField)
        // Private text shown by that read has ended the session.
        if (!telemetrySessionOpen) return
        val allowCapture = captureFinalText && shouldRecordTelemetry()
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

    /**
     * The word before the caret by the letters of the keys touched, as a recorded key shows it, whatever stands on the screen
     * for them: the one that the keyboard knows to be there now, else the one that the row is about.
     */
    private fun touchedWord(): String? {
        val forms = latestPersonalKnowledge.formIndex
        val knowsText = localTypingSynced && !hasSelection && localShadow.isSettled(forms)
        return if (knowsText) localShadow.activeWord(forms)?.let { typing.touched(it) } else typing.shown?.question?.touched
    }

    private fun recordKeyTelemetry(
        eventType: String,
        keyCode: Int,
        keyLabel: String?,
        canonicalTap: SwipePoint? = null,
        activeWordBefore: String? = touchedWord(),
        prevWord: String? = null,
        suggestions: List<String> = offeredWords,
        swipePoints: List<SwipePoint>? = null,
        swipePointTimesMs: List<Long>? = null,
        tapMetrics: KeyboardView.KeyTapMetrics? = null,
        wordSeq: Int? = currentWordSeq,
        operationId: String? = null,
        tapToken: Int? = null,
        cancelReason: String? = null,
        cancelTargetCode: Int? = null,
        verdict: RuleVerdict? = null,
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
            verdict = verdict,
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
        verdict: RuleVerdict? = null,
        wordsInDoubt: List<Int>? = null,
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
            verdict = verdict,
            wordsInDoubt = wordsInDoubt,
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
        // So that the next dictation knows the words put in for misheard ones.
        serviceScope.launch { recording.dictatedTexts.collect { refreshTouchCalibrationAsync(force = true) } }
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
        serviceScope.launch { repo.notices.collect(::reportNotice) }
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
        val upLeveledCode = resolveShiftUpLevel(
            keyCode = keyCode,
            isManuallyShifted = shiftState.isManuallyShifted,
            shiftUpLevelsArrows = prefsStore.shiftUpLevelsArrows,
            shiftUpLevelsDelete = prefsStore.shiftUpLevelsDelete,
        )
        val effectiveKeyCode = upLeveledCode ?: keyCode
        if (upLeveledCode != null) {
            shiftState.onShiftUpLevelAction(consumeOneShot = true)
            updateShiftDisplay()
        }
        if (handleNavKey(ic, effectiveKeyCode, canonicalTap, tapMetrics)) return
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
                if (commitMark(ic, text, keyCode, "boundary", canonicalTap, tapMetrics)) return
                typeText(ic, text, keyCode, LetterInputOrigin.TAP, canonicalTap, tapMetrics)
                maybeAutoReturnFromSymbols(text, charBeforeSymbolCommit)
            }
        }
    }

    /** Puts [text] into the field with [origin]; a letter as the word is read with it ([writeLetter]). */
    private fun typeText(
        ic: InputConnection,
        text: String,
        keyCode: Int,
        origin: LetterInputOrigin,
        canonicalTap: SwipePoint?,
        tapMetrics: KeyboardView.KeyTapMetrics?,
    ) {
        val touchedBefore = touchedWord()
        val suggestionsBefore = if (shouldRecordTelemetry()) offeredWords else emptyList()
        val letter = text.singleOrNull()?.takeIf(TapWordSuggester::isWordChar)
        val effectiveOrigin = if (origin == LetterInputOrigin.TAP && literalQwertySession.isBoardActive && letter != null) {
            LetterInputOrigin.SPELL
        } else {
            origin
        }
        val keyOpId = if (letter != null && effectiveOrigin.isExplicitLetter) TelemetryIds.newOperationId("lc") else null
        keyboardView?.setInActiveTapWord(letter != null)
        val tapToken = when {
            letter == null -> null.also { advanceWordBoundary() }
            effectiveOrigin.isExplicitLetter -> null.also {
                tapSurvivalTracker.recordPickedChar(letter)
                literalChoiceTracker.recordLetter(letter, keyOpId, effectiveOrigin.eventType)
            }
            else -> {
                // The tokens are counted from the opening of the session, so it opens before the tap gets one.
                if (shouldRecordTelemetry() && !telemetrySessionOpen) openTelemetrySessionIfNeeded()
                literalChoiceTracker.recordLetter(letter, null, null)
                tapSurvivalTracker.recordCharTap(letter, keyLetters = tapMetrics?.mergedChars ?: text)
            }
        }
        typing.typed(text, canonicalTap, tapToken, effectiveOrigin)
        captureWaypointIfNeeded(ic, EditActivity.TYPING)
        val unread = changedLetters?.takeIf { fieldEdits.unchangedSince(it.mark) }
        val knowsText = localTypingSynced && !hasSelection
        val isKnown = if (letter != null && knowsText) writeLetter(ic, letter) else putInAsTouched(ic, text, letter) && knowsText
        noteFieldMutated(EditActivity.TYPING, mutated = false)
        // What is typed behind them leaves the changed letters where they are.
        if (changedLetters === unread) changedLetters = unread?.copy(mark = fieldEdits.mark())
        if (letter != null) {
            val inCapsOnMerged = board.hasMergedKeys && shiftState.mode == ShiftMode.CAPS_LOCK
            literalQwertySession.onLetterTyped(inCapsLockOnMergedBoard = inCapsOnMerged)
        }
        recordKeyTelemetry(
            eventType = effectiveOrigin.eventType,
            keyCode = keyCode,
            keyLabel = text,
            canonicalTap = canonicalTap,
            activeWordBefore = touchedBefore,
            suggestions = suggestionsBefore,
            tapMetrics = tapMetrics,
            operationId = keyOpId,
            tapToken = tapToken,
        )
        shiftState.onCharacterCommitted()
        updateShiftDisplay()
        if (letter == null && text.length == 1) {
            finishLiteralQwerty(literalQwertySession.onWordBoundaryCommitted())
        }
        if (isKnown) {
            if (letter != null) {
                val run = localShadow.run
                cursorWordContext = TextEditPlanner.CursorWordContext(run, run.length, 0)
                renderUtilityBar()
            } else {
                localShadow.type(text)
                recordExpectedSelectionDelta(text.length)
                cursorWordContext = null
                clearActiveSuggestions()
                renderStrip()
            }
            // Behind a mark too: a saved form may end in it (`w/`), and Space writes out what it stands for.
            scheduleLocalSuggestionRefresh()
        } else {
            invalidateLocalTypingState()
            scheduleSuggestionRefresh()
        }
        scheduleAnalyze(delayMs = if (text.any { !it.isLetterOrDigit() }) BOUNDARY_ANALYZE_DEBOUNCE_MS else ANALYZE_DEBOUNCE_MS)
    }

    /**
     * Writes [letter], the one of the key just touched, behind the text that the keyboard knows: as the word before the caret
     * is read with it, and in one edit with the letters before it that read otherwise now. Those stay as they stand until the
     * editor has reported the keystrokes before. False when it is no longer known what stands there.
     */
    private fun writeLetter(ic: InputConnection, letter: Char): Boolean {
        val forms = latestPersonalKnowledge.formIndex
        // A run that starts on a digit, `_` or accented letter (`1990s`) is part of a token, never a word to compose.
        val startsWord = !localShadow.hasRun && localShadow.lastChar?.let { TapWordSuggester.joinsRunToToken(it) } != true
        localShadow.type(letter.toString())
        val word = if (localShadow.isSettled(forms)) localShadow.activeWord(forms) else null
        val isSure = pendingExpectedSelections.areDone && !leavesLetters
        val read = word?.let { typing.read(it, localShadow.textBeforeActiveWord(forms), wordRules(), mayChangeEarlier = isSure) }
        if (word == null || read == null) {
            return (putInWord(ic, replaced = 0, text = letter.toString(), startsWord = startsWord) == PutOutcome.APPLIED)
                .also { if (!it) typing.deletedBeforeCaret() }
        }
        val from = minOf(word.commonPrefixWith(read).length, word.length - 1)
        val changed = word.length - 1 - from
        val restoreDeleted = if (changed > 0) word.substring(from, word.length - 1) else ""
        when (putInWord(ic, replaced = changed, text = read.substring(from), startsWord = startsWord, restoreDeleted = restoreDeleted)) {
            PutOutcome.APPLIED -> {
                localShadow.replaceWord(word, read, forms)
                typing.shows(read)
                if (changed > 0) changedLetters = ChangedLetters(read, expectedSelPos, fieldEdits.mark())
                return true
            }
            PutOutcome.REFUSED_UNCHANGED -> {
                leavesLetters = leavesLetters || changed > 0
                putInAsTouched(ic, letter.toString(), letter)
                return false
            }
            PutOutcome.PARTIAL_DELETE -> {
                // Deletion succeeded while replacement and restore both failed; do not append bare letter onto truncated text.
                leavesLetters = true
                typing.deletedBeforeCaret()
                return false
            }
        }
    }

    private enum class PutOutcome { APPLIED, REFUSED_UNCHANGED, PARTIAL_DELETE }

    /** Puts [text] behind whatever stands there. False when the editor refused it, and then no [letter] of a word was typed. */
    private fun putInAsTouched(ic: InputConnection, text: String, letter: Char?): Boolean {
        composingWord.finish(ic)
        return commitTextWithUndoClear(ic, text).also { if (!it && letter != null) typing.deletedBeforeCaret() }
    }

    /** Puts [text] in place of the last [replaced] letters before the caret, as one edit. */
    private fun putInWord(
        ic: InputConnection,
        replaced: Int,
        text: String,
        startsWord: Boolean,
        restoreDeleted: String = "",
    ): PutOutcome {
        val composed = canComposeActiveWord() && composingWord.write(ic, replaced, text, canStartFresh = startsWord)
        if (composed) {
            onTextPutIn(accepted = true)
            recordExpectedSelectionDelta(text.length - replaced)
            return PutOutcome.APPLIED
        }
        ic.beginBatchEdit()
        var deleted = false
        var restored = false
        val accepted = try {
            composingWord.finish(ic)
            deleted = replaced > 0 && ic.deleteSurroundingText(replaced, 0)
            val canCommit = replaced == 0 || deleted
            val committed = canCommit && commitTextWithUndoClear(ic, text)
            if (!committed && deleted && restoreDeleted.isNotEmpty()) {
                restored = commitTextWithUndoClear(ic, restoreDeleted)
            }
            committed
        } finally {
            ic.endBatchEdit()
        }
        if (accepted) {
            // Some editors report each step.
            if (replaced > 0) recordExpectedSelectionDelta(-replaced)
            recordExpectedSelectionDelta(text.length)
            return PutOutcome.APPLIED
        }
        return if (deleted && !restored) PutOutcome.PARTIAL_DELETE else PutOutcome.REFUSED_UNCHANGED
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
        val keyCode = charText.firstOrNull()?.code ?: 0
        publishTrainerKey(keyCode, charText, tapMetrics)
        inputGeneration++
        refreshJob?.cancel()
        refreshJob = null
        setAsideVoiceDictation()
        suppressedReSuggest = null
        if (commitMark(ic, charText, keyCode, "long_press", canonicalTap, tapMetrics)) return
        typeText(ic, charText, keyCode, LetterInputOrigin.POPUP, canonicalTap, tapMetrics)
    }

    override fun onKeyFlickCommit(
        charText: String,
        slot: Int,
        canonicalTap: SwipePoint?,
        tapMetrics: KeyboardView.KeyTapMetrics?,
    ) {
        val ic = currentInputConnection ?: return
        val keyCode = charText.firstOrNull()?.code ?: 0
        publishTrainerKey(keyCode, charText, tapMetrics)
        inputGeneration++
        refreshJob?.cancel()
        refreshJob = null
        setAsideVoiceDictation()
        suppressedReSuggest = null
        typeText(ic, charText, keyCode, LetterInputOrigin.FLICK, canonicalTap, tapMetrics)
    }

    override fun onContinuationTransfer(
        originalKeyCode: Int,
        finalKeyCode: Int,
        exactLongerCount: Int,
        modeId: String,
    ) {
        recordUiTelemetry(
            controlId = "continuation",
            action = "transfer",
            settingSummary = "orig=$originalKeyCode;final=$finalKeyCode;n=$exactLongerCount;m=$modeId",
            includeActiveWord = false,
        )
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

    override fun onBackspaceScrubStart(): Int {
        setAsideVoiceDictation()
        val ic = currentInputConnection ?: return 0
        if (!composingWord.finish(ic)) ic.finishComposingText()
        if (isContentWithheld()) return 0
        val w = InputBufferBorder(ic, currentPackageName).snapshot() ?: return 0
        noticePrivateText(w.text)
        if (isContentWithheld() || w.offset != 0 || TextEditPlanner.isHostGhostPlaceholder(w.text, currentPackageName)) return 0
        val session = BackspaceScrubSession.at(w)
        activeBackspaceScrub = ScrubTarget(ic, w, session)
        return session.maxStep
    }

    private fun scrubIsCurrent(target: ScrubTarget): Boolean =
        currentInputConnection === target.ic && !isContentWithheld() &&
            target.session.matches(target.original, InputBufferBorder(target.ic, currentPackageName).snapshot())

    override fun onBackspaceScrubStep(step: Int) {
        val target = activeBackspaceScrub ?: return
        if (!scrubIsCurrent(target)) {
            activeBackspaceScrub = null
            showTransientNotice("Delete skipped · field changed")
            return
        }
        val (selStart, selEnd) = checkNotNull(target.session.previewSelectionFor(step))
        if (!target.ic.setSelection(selStart, selEnd)) {
            onBackspaceScrubCancel()
            showTransientNotice("Selection unavailable")
            return
        }
        expectOwnSelection(selStart, selEnd)
        target.session.markPreviewed(step)
        hasSelection = selStart != selEnd
    }

    override fun onBackspaceScrubCommit(step: Int, tapMetrics: KeyboardView.KeyTapMetrics?) {
        if (step == 0) return onBackspaceScrubCancel()
        if (activeBackspaceScrub?.session?.previewedStep != step) onBackspaceScrubStep(step)
        val target = activeBackspaceScrub ?: return
        activeBackspaceScrub = null
        if (!scrubIsCurrent(target)) {
            showTransientNotice("Delete skipped · field changed")
            return
        }
        handleWordDelete(WordDeleteMode.BEFORE_CURSOR, tapMetrics, scrub = target)
    }

    override fun onBackspaceScrubCancel() {
        val target = activeBackspaceScrub ?: return
        activeBackspaceScrub = null
        if (target.session.previewedStep == 0 || !scrubIsCurrent(target)) return
        val session = target.session
        if (target.ic.setSelection(session.origStart, session.origEnd)) {
            expectOwnSelection(session.origStart, session.origEnd)
            hasSelection = session.origStart != session.origEnd
        } else {
            showTransientNotice("Selection not restored")
        }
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
            return scheduleSuggestionRefresh(delayMs = 0L)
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

        forgetLastWord()
        clearAutoInsertedSpace()
        clearActiveSuggestions()
        captureWaypointIfNeeded(ic, EditActivity.IDLE, force = true, reason = "swipe")
        typing.putIn(insertion.committedWord)
        suppressSwipeClearUntilMs = SystemClock.uptimeMillis() + SWIPE_SELECTION_GRACE_MS
        val edit = replaceAroundCaretVerified(
            ic,
            TextEditPlanner.ReplacementExpectation.atCaret(beforeCursor, snap.beforeIsFieldStart, deleted = "", inserted = insertion.fullText),
        )
        onWritten(edit.editorAccepted)
        noteFieldMutated(EditActivity.IDLE, mutated = edit.editorAccepted)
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
            return scheduleSuggestionRefresh(delayMs = 0L)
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
        pendingRetrospectiveCheck = null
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
        pendingRetrospectiveCheck = null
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
        val slice = typing.wordAt(effectiveBefore, effectiveAfter, latestPersonalKnowledge.formIndex)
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
        val verdict = typing.shown?.verdict
        val touched = typing.touched(slice.word, slice.charsBeforeCursor)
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
        val revertedAutoOpId = lastAutoCorrectState
            ?.takeIf {
                it.revertKind == "auto_correct_reverted" &&
                    suggestion.word.equals(touched, ignoreCase = true) &&
                    slice.word.equals(it.correctedWord, ignoreCase = true)
            }
            ?.operationId
            ?: lastWordReadOp
                ?.takeIf { (readTouched, readWord, _) ->
                    suggestion.word.equals(readTouched, ignoreCase = true) &&
                        slice.word.equals(readWord, ignoreCase = true)
                }
                ?.third

        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        forgetLastWord()
        feedbackLatency.onInput(clickMonoMs)
        captureWaypointIfNeeded(ic, EditActivity.IDLE, force = true, reason = "suggestion")
        publishTrainerWord(
            rawTyped = slice.word,
            decoderWord = automaticWordFor(slice.word),
            committedText = suggestion.word,
            offered = offeredWords,
            suggestionTapMs = clickMonoMs,
        )
        typing.tapped(suggestion.word, trailing, slice.charsAfterCursor)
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
        currentFieldLooksEmpty = false
        invalidateLocalTypingState()

        val editOutcome = if (afterPart.isEmpty() && suggestion.word == beforePart) {
            // It stands there already, so only the Space goes in.
            composingWord.finish(ic)
            val accepted = trailing.isEmpty() || commitTextWithUndoClear(ic, trailing)
            learnTextAfterEdit()
            if (accepted) TextEditPlanner.ReplacementOutcome.APPLIED else TextEditPlanner.ReplacementOutcome.EDITOR_REJECTED
        } else {
            replaceAroundCaretVerified(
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
        }
        val applied = editOutcome.editorAccepted
        if (applied) {
            emitLiteralChoiceOutcomes(literalChoiceTracker.onWordFinalized(true, suggestion.word))
            finishLiteralQwerty(literalQwertySession.onWordBoundaryCommitted())
        } else {
            literalChoiceTracker.clearUnknown()
        }
        offerNextWords(suggestion.word, stands = applied && addSpace)
        if (!applied) scheduleSuggestionRefresh(delayMs = 0L)
        val outcome = editOutcome.code
        val errCode = editOutcome.errorCode
        // Resolve tap survival ONLY when the read-back shows the replacement; a rejected, no-op, or
        // unverifiable edit leaves the taps unknown (survived = NULL).
        applyTapSurvival(
            tapSurvivalTracker.onWordFinalizedIfApplied(
                applied = editOutcome == TextEditPlanner.ReplacementOutcome.APPLIED,
                typedWord = touched,
                finalWord = suggestion.word,
                isAutoCorrect = false,
            ),
        )
        if (editOutcome == TextEditPlanner.ReplacementOutcome.APPLIED) typing.becomes(slice.word, suggestion.word)
        if (applied) {
            currentWordSeq++
            noteFieldMutated(EditActivity.IDLE, mutated = true)
        }
        if (applied && shouldRecordTelemetry() && telemetrySessionOpen) {
            telemetryRepository?.resolveCurrentFeedbackImpression(telemetrySessionToken, clickMonoMs, "accepted")
        }
        recordCorrectionTelemetry(
            kind = "tap_suggestion_accepted",
            beforeWord = touched,
            afterWord = suggestion.word,
            contextBefore = effectiveBefore,
            contextAfter = effectiveAfter,
            offered = offeredWords,
            chosenRank = chosenIdx,
            latencyMs = dwellLatencyMs,
            operationId = suggOpId,
            targetOperationId = revertedAutoOpId,
            outcome = outcome,
            errorCode = errCode,
            verdict = verdict,
        )
        recordUiTelemetry(
            "active_strip_suggestion",
            "accept",
            proseSummary = "$touched->${suggestion.word}",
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
        val slice = typing.wordAt(effectiveBefore, effectiveAfter, latestPersonalKnowledge.formIndex)
        val liveCaret = snap.caret ?: resolveLiveExtractedCaret(ic)
        val liveBeforePrefix = if (slice != null) {
            effectiveBefore.substring(0, (effectiveBefore.length - slice.charsBeforeCursor).coerceAtLeast(0))
        } else {
            ""
        }
        // Also those touched, where others stand on the screen.
        val touched = slice?.let { typing.touched(it.word, it.charsBeforeCursor) }
        if (
            binding == null ||
            slice == null ||
            (word != binding.sourceWord && word != touched) ||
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
        val capitalized = word.replaceFirstChar { it.titlecase(Locale.US) }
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
        forgetLastWord()
        val preCaret = liveCaret ?: currentKnownCollapsedCaret()
        val anchorStart = anchorStartCaret(liveCaret)
        val inFlightCarets = pendingExpectedSelections.carets()
        clearAutoInsertedSpace()
        captureWaypointIfNeeded(ic, EditActivity.IDLE, force = true, reason = "capitalize")
        clearActiveSuggestions()
        if (word == slice.word) {
            // The capital says nothing about which letters were meant, so the word is not put in whole.
            typing.caretMoved()
        } else {
            typing.keep(word)
            typing.putIn(capitalized)
        }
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
        if (capApplied) noteFieldMutated(EditActivity.IDLE, mutated = true)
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
            beforeWord = touched,
            afterWord = capitalized,
            operationId = capOpId,
            outcome = capOutcome,
            errorCode = capErr,
        )
        recordUiTelemetry(
            "active_strip_cap",
            "capitalize",
            proseSummary = "$touched->$capitalized",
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
        // The row is drawn as of what it says about the word: left there, that would have the next pick refused as an old one.
        clearActiveSuggestions()
        val nextFullText = if (state.hadLeadingSpace) " $word" else word
        val rotatedAlts = buildList {
            add(state.committedWord)
            addAll(state.alternatives.filterNot { it.equals(word, ignoreCase = true) })
        }.take(4)
        val chosenIdx = state.alternatives.indexOfFirst { it.equals(word, ignoreCase = true) }
        val altOpId = TelemetryIds.newOperationId("sa")
        val altOutcome: String
        val altErr: String?

        typing.putIn(word)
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
                return scheduleSuggestionRefresh(delayMs = 0L)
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
                return scheduleSuggestionRefresh(delayMs = 0L)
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
                return scheduleSuggestionRefresh(delayMs = 0L)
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
        scheduleSuggestionRefresh(delayMs = 0L)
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

    /** Runs [change] on the saved words, then [saved]. A store that cannot be written ends it, and the row says so. */
    private fun changeSavedWords(change: (PersonalKnowledgeStore) -> Unit, saved: () -> Unit) {
        val store = personalKnowledgeStore ?: return
        serviceScope.launch {
            change(store)
            saved()
        }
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
        changeSavedWords({ it.addCustomWord(trimmed) }) {
            recordCorrectionTelemetry(kind = "dict_add", beforeWord = trimmed, afterWord = trimmed, operationId = opId)
            recordUiTelemetry("active_strip_dict_add", "add", proseSummary = trimmed, operationId = opId)
            refreshSuggestionsNow()
            showTransientNotice("Added \"$trimmed\"")
            scheduleAnalyze(delayMs = 0L, force = true)
        }
    }

    override fun onOriginalWordClicked() {
        val ic = currentInputConnection ?: return
        val state = lastAutoCorrectState?.takeIf { it.offersOriginal }
        if (state == null) {
            // A key was pressed since the strip was drawn.
            recordUiTelemetry("strip_original_word", "revert", outcome = "aborted_stale", errorCode = "STALE_GENERATION")
            return
        }
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        publishTrainerEditTap()
        if (revertAutoCorrectState(ic, state, readExtractedText(ic), keepsEnd = true) == RevertResult.STALE) {
            recordUiTelemetry("strip_original_word", "revert", outcome = "aborted_stale", errorCode = "STALE_ANCHOR", targetOperationId = state.operationId)
            lastAutoCorrectState = null
            renderStrip()
            scheduleSuggestionRefresh(delayMs = 0L)
        }
    }

    override fun onKeepRevertedWord(word: String) {
        if (refusePersonalEdit("reverted_keep", "keep")) return
        val trimmed = word.trim()
        lastRevertedAutoCorrect = null
        renderStrip()
        if (trimmed.isEmpty()) return
        changeSavedWords({ it.addCustomWord(trimmed) }) {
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
    }

    override fun onPreferRevertedWord(preferred: String, overWord: String) {
        if (refusePersonalEdit("reverted_prefer", "prefer")) return
        val toClean = preferred.trim()
        val fromClean = overWord.trim()
        lastRevertedAutoCorrect = null
        renderStrip()
        if (toClean.isEmpty() || fromClean.isEmpty()) return
        val rule = PreferredFormRule(
            id = "",
            from = fromClean,
            to = toClean,
            profiles = listOf(currentProfile),
            mode = PreferredFormRule.MODE_SUGGEST,
            contextDependent = true,
        )
        var problem: String? = null
        changeSavedWords({
            it.addCustomWord(toClean)
            val (validation, _) = it.upsertPreferredForm(rule)
            if (!validation.valid) problem = validation.errors.firstOrNull()?.message ?: "Style rule conflict"
        }) {
            showTransientNotice(problem ?: "Prefer \"$toClean\" over \"$fromClean\" ($currentProfile)")
            if (problem == null) scheduleAnalyze(delayMs = 0L, force = true)
        }
    }

    override fun onLongPressSuggestionWord(word: String) {
        if (refusePersonalEdit("suggestion_long_press", "protect")) return
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return
        changeSavedWords({ it.addCustomWord(trimmed) }) {
            refreshSuggestionsNow()
            showTransientNotice("Protected \"$trimmed\"")
            scheduleAnalyze(delayMs = 0L, force = true)
        }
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
        forgetLastWord()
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
        captureWaypointIfNeeded(ic, EditActivity.IDLE, force = true, reason = "next_word")
        typing.putIn(commit)
        invalidateLocalTypingState()
        advanceWordBoundary()
        val edit = replaceAroundCaretVerified(
            ic,
            TextEditPlanner.ReplacementExpectation.atCaret(before, snap.beforeIsFieldStart, deleted = "", inserted = commit),
        )
        val committed = edit.editorAccepted
        onWritten(committed)
        noteFieldMutated(EditActivity.IDLE, mutated = committed)
        offerNextWords(word, stands = committed && addSpace)
        if (!committed) scheduleSuggestionRefresh(delayMs = 0L)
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
        val slice = typing.wordAt(snap.before, snap.after, latestPersonalKnowledge.formIndex)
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
        forgetLastWord()
        if (!snippet.isPrivate) captureWaypointIfNeeded(ic, EditActivity.IDLE, force = true, reason = "snippet")
        clearActiveSuggestions()
        typing.putIn(snippet.expansion)
        invalidateLocalTypingState()
        advanceWordBoundary()
        // Strict no-leak guardrail: poison field telemetry BEFORE inserting any private snippet so
        // its expansion can never leak into final_text, draft_commits, message_revisions, or personal model.
        if (snippet.isPrivate) {
            withholdFor(snippet.expansion, reason = "private_snippet")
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
        if (!snippetEdit.leftTheText) recordInsertedText()
        if (snippetEdit.editorAccepted) noteFieldMutated(EditActivity.IDLE, mutated = true)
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
        val slice = typing.wordAt(effectiveBefore, effectiveAfter, latestPersonalKnowledge.formIndex)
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
        forgetLastWord()
        captureWaypointIfNeeded(ic, EditActivity.IDLE, force = true, reason = "phrase")
        clearActiveSuggestions()
        typing.putIn(phrase.body)
        invalidateLocalTypingState()
        val phraseEdit = replaceAroundCaretVerified(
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
        if (!phraseEdit.leftTheText) recordInsertedText()
        if (phraseEdit.editorAccepted) noteFieldMutated(EditActivity.IDLE, mutated = true)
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
        forgetLastWord()
        captureWaypointIfNeeded(ic, EditActivity.IDLE, force = true, reason = "merge")
        clearActiveSuggestions()
        val inserted = merged + trailing
        val expectedPostCaret = preCaret?.let { (it - expectedTail.length).coerceAtLeast(0) + inserted.length }
        suppressedReSuggest = if (addSpace) {
            null
        } else {
            TextEditPlanner.SuppressedReSuggest(word = merged, expectedCaret = expectedPostCaret)
        }
        typing.putIn(inserted)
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
        if (mergedApplied) noteFieldMutated(EditActivity.IDLE, mutated = true)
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
        typing.rewritten(pending.editedText)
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
                        if (result.outcome == Rewrite.INCOMPLETE) WRITER_WHOLE_FIELD_UNREADABLE else WRITER_DRAFT_KEPT,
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
     * draft. Anything else keeps the draft for Apply Writer, and says so: that chip can be out of
     * view at the end of a full row.
     */
    private fun maybeApplyPendingWriterReturn() {
        writerReturnJob?.cancel()
        writerReturnJob = null
        val pending = WriterHandoff.peekPendingReturn() ?: return
        if (!WriterHandoff.autoReturnGate.allows(pending) || !writerFieldEligible()) return
        val ic = currentInputConnection ?: return
        composingWord.finish(ic)
        val field = WriterField(ic)
        typing.rewritten(pending.editedText)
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
                else -> {
                    if (first.outcome != Rewrite.DECLINED) {
                        recordUiTelemetry("strip_writer_return", "auto_apply", outcome = "failed", errorCode = first.outcome.name)
                    }
                    reportNotice(WRITER_DRAFT_KEPT)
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
                reportNotice(WRITER_DRAFT_KEPT)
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
        if (layoutChangerOpen) {
            layoutChangerOpen = false
            prefsStore.layoutChangerOpen = false
            syncDrawerVisibility()
        }
        openOverTheApp(Intent(this, KeyboardSettingsActivity::class.java))
    }

    override fun onToggleLayoutChanger() {
        lastSwipeState = null
        val opening = drawerMode != DrawerMode.KEYS || !layoutChangerOpen
        if (opening) {
            com.fuseki.mcpheekeyboard.board.BoardFiles.reload()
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

    override fun onToggleSpellMode(downMonoMs: Long?) {
        if (currentFieldIsPassword || activeTrainerSpec != null) return
        if (literalQwertySession.isBoardActive) {
            inputGeneration++
            refreshJob?.cancel()
            refreshJob = null
            finishLiteralQwerty(literalQwertySession.exitByToggle(), refreshBoard = true)
            scheduleSuggestionRefresh(delayMs = 0L)
            return
        }
        if (!chosenLayoutHasMergedKeys) return
        setAsideVoiceDictation()
        if (drawerMode != DrawerMode.KEYS) {
            drawerMode = DrawerMode.KEYS
            syncDrawerVisibility()
        }
        ensureQwertyVisibleIfNeeded()

        // Mid-word activation freezes the visible active token (never substitutes first printed key or pre-replaces selection).
        val forms = latestPersonalKnowledge.formIndex
        val activeSlice = if (!hasSelection) {
            if (localTypingSynced && localShadow.isSettled(forms)) {
                localShadow.activeWord(forms)?.let { ActiveWordSlice(it, it.length, 0) }
            } else {
                currentInputConnection?.let { ic -> wordAtCaret(ic, forms) }
            }
        } else {
            null
        }
        if (activeSlice != null) {
            typing.freezeActiveToken(activeSlice.word, activeSlice.charsBeforeCursor)
        }
        val nowMono = SystemClock.uptimeMillis()
        val opId = TelemetryIds.newOperationId("lq")
        val base = prefsStore.qwertyDesign
        literalQwertySession.enter(
            baseDesign = base,
            hasActiveWord = activeSlice != null,
            operationId = opId,
            nowMonoMs = nowMono,
            downMonoMs = downMonoMs,
        )
        val downDelta = downMonoMs?.let { (nowMono - it).coerceAtLeast(0L) } ?: -1L
        recordUiTelemetry(
            controlId = "literal_qwerty",
            action = "enter",
            settingSummary = "base=${base.id};mid=${if (activeSlice != null) 1 else 0};downMs=$downDelta",
            operationId = opId,
            includeActiveWord = false,
        )
        inputGeneration++
        refreshJob?.cancel()
        refreshJob = null
        updateContinuationAdvice(null)
        applyPrefsToViews()
        renderStrip()
        scheduleSuggestionRefresh(delayMs = 0L)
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
        openOverTheApp(
            Intent(this, KeyboardTrainerActivity::class.java)
                .putExtra(KeyboardTrainerActivity.EXTRA_LAYOUT_A, design.id),
        )
    }

    /**
     * Opens a screen that closes to the app he types in, so in a task of its own: in the one that McPhee already has,
     * Settings can lie open in the background, and would come up when the screen is closed.
     */
    private fun openOverTheApp(intent: Intent) {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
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

    private fun reportVoiceDraftWriteFailure(deleting: Boolean) {
        Log.e(TAG, "VOICE_DRAFT_WRITE_FAILED delete=$deleting")
        reportNotice(if (deleting) "Voice draft not deleted from storage" else "Voice draft not saved")
    }

    /**
     * Something else took over: a field change, a key, a slide, Writer, Settings. Words spoken and
     * words still being recognized wait for Insert here. In a private field they stay hidden, and
     * only Cancel takes them off the deck.
     */
    private fun setAsideVoiceDictation() {
        activeVoiceAnchor = null
        voiceController?.setAside()
    }

    /** What this field may show of the dictation: in a private field, nothing. */
    private fun shownVoiceSession(): VoiceSessionSnapshot =
        if (isContentWithheld()) VoiceSessionSnapshot() else voiceSession

    private fun voiceDeckMode(): VoiceDeckMode =
        VoiceDeckPlanner.mode(shownVoiceSession(), prefsStore.showSuggestionRow)

    /** Until the word list has loaded no word counts as ordinary, and each keeps the capital it came with. */
    private fun isOrdinaryDictatedWord(word: String): Boolean =
        SharedHunspellCache.loaded?.let { VoiceTextFormatter.isOrdinaryWord(word, it.dict2026) } == true

    /** Each pass can begin in a field changed by the host since the previous one. */
    private fun voiceContentWithheld(): Boolean {
        if (isContentWithheld()) return true
        val target = currentInputConnection?.let(::readVoiceTargetSnapshot) ?: return true
        checkVoicePrivacy(target)
        return isContentWithheld()
    }

    /**
     * Picks non-withheld personal dictionary terms and surrounding field text for Gemini Transcribe
     * Live `customVocabulary`. Withheld fields send nothing; contacts stay excluded.
     */
    private fun dictationWords(said: String): DictationWords {
        if (isContentWithheld()) return DictationWords()
        val suggester = SwipeEngineHolder.suggesterOrNull() ?: return DictationWords()
        val field = currentInputConnection?.let(::readVoiceTargetSnapshot)
        field?.let(::checkVoicePrivacy)
        if (isContentWithheld()) return DictationWords()
        return DictationWordPicker(suggester::isCommonWord, suggester::dictionaryFormOf, latestPersonalKnowledge, latestPersonalModel)
            .pick(said, textBefore = field?.textToCursor.orEmpty(), textAfter = field?.textFromCursor.orEmpty())
    }

    /** One row per dictation, however it ended: counts and times, and none where content is withheld. */
    private fun recordVoiceDictation(
        dictation: VoiceSessionSnapshot,
        outcome: String,
        errorCode: String?,
        insertedAtMs: Long? = null,
        insertMs: Long? = null,
    ) {
        // Showing a past dictation again is not another one.
        if (dictation.origin == VoiceDraftOrigin.LAST_DICTATION) return
        // It may have been spoken in another field than the one it ends in.
        if (dictation.withheld || !shouldRecordTelemetry()) return
        telemetryRepository?.recordVoiceDictation(
            sessionToken = telemetrySessionToken.takeIf { telemetrySessionOpen && it > 0L },
            dictation = dictation.toRecord(outcome, errorCode, insertedAtMs, insertMs, effectiveQwertyDesign().id),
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
        if (isContentWithheld()) {
            recordUiTelemetry("voice_dictation", "toggle", outcome = "aborted", errorCode = "PRIVATE_FIELD")
            showTransientNotice("Voice disabled in private field")
            return
        }
        val vc = voiceController ?: return
        if (voiceDeckMode() != VoiceDeckMode.HIDDEN) {
            if (voiceSession.setAside) onShowVoiceDeck() else onToggleVoicePause()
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
        finishLiteralQwerty(literalQwertySession.exit("cancel"))
        takeNoticeAway()
        val recoveredDraft = voiceDraftStore.draft
        if (recoveredDraft != null) {
            // Nothing records which field an earlier process's draft was spoken for, so it opens
            // paused and reaches this field only through an explicit Insert here.
            if (vc.showRecovered(recoveredDraft)) {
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
        checkVoicePrivacy(verifiedStart)
        if (isContentWithheld()) return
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
        if (isContentWithheld()) return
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
            if (isContentWithheld()) return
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
        if (voiceController?.showPast(voiceDraftStore.past) == true) {
            recordUiTelemetry("voice_dictation", "show_last")
        }
    }

    private fun checkVoicePrivacy(target: TextEditPlanner.VoiceTargetSnapshot) {
        noticePrivateText(target.fullText ?: (target.beforeSnippet + target.selectedText + target.afterSnippet))
    }

    private fun voiceLlmConfig(): LlmConfig {
        reloadLlmConfig()
        return latestLlmConfig
    }

    private fun launchVoiceSettings() {
        if (!isUserUnlocked()) return
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
            putExtra(SettingsActivity.EXTRA_FOCUS_VOICE, true)
        }
        runCatching { startActivity(intent) }
            .onFailure { err ->
                Log.e(TAG, "VOICE_SETTINGS_LAUNCH_FAILED err=${err.javaClass.simpleName}")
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
     * any change the draft leaves the deck, so Insert cannot repeat it unasked, and `Last` can show it again.
     */
    private fun commitVoiceDictation(finished: VoiceSessionSnapshot) {
        val anchor = activeVoiceAnchor
        activeVoiceAnchor = null
        fun keepOnDeck(notice: String) {
            voiceController?.putBack(finished)
            showTransientNotice(notice)
        }
        fun abort(reason: String, notice: String) {
            Log.w(TAG, "VOICE_COMMIT_ABORTED reason=$reason")
            recordUiTelemetry("voice_dictation", "insert", outcome = "aborted", errorCode = reason)
            keepOnDeck(notice)
        }
        if (isContentWithheld()) return abort("PRIVATE_FIELD", "Not inserted in private field; dictation kept")
        val ic = currentInputConnection ?: return abort("NO_INPUT_CONNECTION", "No active text field; dictation kept")
        val sameField = anchor != null &&
            anchor.sessionId == finished.sessionId &&
            ic === anchor.inputConnection &&
            currentPackageName == anchor.packageName &&
            currentFieldId == anchor.fieldId
        // The words were meant for another field or cursor; only Insert here sends them here.
        if (!sameField) return abort("target_not_anchored", "Field changed; dictation kept")
        val live = readVoiceTargetSnapshot(ic)
        live?.let(::checkVoicePrivacy)
        if (isContentWithheld()) return abort("PRIVATE_FIELD", "Dictation kept")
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
        val fieldWithheld = isContentWithheld()
        // Words spoken where nothing is recorded are not recorded here either, like a private clip.
        if (finished.draft.withheld.isNotEmpty() && !fieldWithheld) withholdFor(formatted, reason = "withheld_dictation")
        val inFlightCarets = pendingExpectedSelections.carets()
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        clearAutoInsertedSpace()
        forgetLastWord()
        clearActiveSuggestions()
        typing.putIn(formatted)
        invalidateLocalTypingState()

        composingWord.finish(ic)
        val accepted = ic.commitText(formatted, 1)
        val post = if (accepted) readVoiceTargetSnapshot(ic) else null
        val outcome = if (accepted) {
            TextEditPlanner.judgeVoiceInsert(target, formatted, post)
        } else {
            TextEditPlanner.ReplacementOutcome.EDITOR_REJECTED
        }
        val nothingInserted = !accepted || outcome == TextEditPlanner.ReplacementOutcome.NO_OP
        val operationId = if (nothingInserted) newDictationId() else finished.id
        recordCorrectionTelemetry(
            kind = "voice_commit",
            operationId = operationId,
            beforeWord = SwipeTextHelper.extractPreviousWord(before),
            afterWord = spoken,
            contextBefore = before,
            contextAfter = after,
            outcome = outcome.code,
            errorCode = outcome.errorCode,
            wordsInDoubt = finished.draft.unconfirmedPlaces,
        )
        onWritten(outcome.editorAccepted)
        if (outcome != TextEditPlanner.ReplacementOutcome.APPLIED) {
            Log.w(TAG, "VOICE_COMMIT_NOT_VERIFIED outcome=${outcome.name} chars=${formatted.length}")
        }
        if (nothingInserted) {
            keepOnDeck("Nothing inserted; dictation kept")
            return scheduleSuggestionRefresh(delayMs = 0L)
        }

        val insertedAtMs = System.currentTimeMillis()
        val insertMs = finished.insertTappedAtMs?.let { SystemClock.uptimeMillis() - it }

        val again = finished.origin == VoiceDraftOrigin.LAST_DICTATION
        val kept = voiceDraftStore.closeInserted(finished.asPast, again, fieldWithheld)
        if (!kept) reportVoiceDraftWriteFailure(deleting = true)
        recordVoiceDictation(finished, outcome.code, outcome.errorCode, insertedAtMs, insertMs)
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
            showTransientNotice(if (kept) "Insert not verified; kept as last dictation" else "Insert not verified")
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
        nextNotice()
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
        changeSavedWords({ it.addCustomWord(word) }) {
            val opId = TelemetryIds.newOperationId("da")
            recordCorrectionTelemetry(kind = "dict_add", beforeWord = word, afterWord = word, operationId = opId)
            recordUiTelemetry("panel_dict", "add", proseSummary = word, operationId = opId)
            scheduleAnalyze(delayMs = 0L, force = true)
        }
    }

    override fun isUndecidedWord(word: String): Boolean = typing.isUndecidedWord(word, wordRules(), cachedContextSnapshot)

    override fun onRemoveCustomWord(word: String) {
        if (refusePersonalEdit("panel_dict", "remove")) return
        recordUiTelemetry("panel_dict", "remove", proseSummary = word)
        changeSavedWords({ it.removeCustomWord(word) }) {
            scheduleAnalyze(delayMs = 0L, force = true)
        }
    }

    override fun onIgnoreWord(word: String) {
        if (refusePersonalEdit("panel_dict", "ignore")) return
        changeSavedWords({ it.ignoreWord(word) }) {
            val opId = TelemetryIds.newOperationId("di")
            recordCorrectionTelemetry(kind = "dict_ignore", beforeWord = word, afterWord = word, operationId = opId)
            recordUiTelemetry("panel_dict", "ignore", proseSummary = word, operationId = opId)
            scheduleAnalyze(delayMs = 0L, force = true)
        }
    }

    override fun onUnignoreWord(word: String) {
        if (refusePersonalEdit("panel_dict", "unignore")) return
        recordUiTelemetry("panel_dict", "unignore", proseSummary = word)
        changeSavedWords({ it.unignoreWord(word) }) {
            scheduleAnalyze(delayMs = 0L, force = true)
        }
    }

    override fun onUnignoreAll() {
        if (refusePersonalEdit("panel_dict", "unignore_all")) return
        recordUiTelemetry("panel_dict", "unignore_all")
        changeSavedWords({ it.unignoreAll() }) {
            scheduleAnalyze(delayMs = 0L, force = true)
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
        changeSavedWords({ it.markNotRare(word) }) {
            val opId = TelemetryIds.newOperationId("nr")
            recordCorrectionTelemetry(kind = "dict_not_rare", beforeWord = word, afterWord = word, operationId = opId)
            recordUiTelemetry("panel_dict", "mark_not_rare", proseSummary = word, operationId = opId)
            scheduleAnalyze(delayMs = 0L, force = true)
        }
    }

    override fun onUnmarkNotRare(word: String) {
        if (refusePersonalEdit("panel_dict", "unmark_not_rare")) return
        recordUiTelemetry("panel_dict", "unmark_not_rare", proseSummary = word)
        changeSavedWords({ it.unmarkNotRare(word) }) {
            scheduleAnalyze(delayMs = 0L, force = true)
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
                // The field was left, and the rewrite is about its text.
                if (currentInputConnection !== ic) return@launch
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
                val report = engine.originReport(text, currentProfile)
                // The field was left, and the report is about its text.
                if (currentInputConnection !== ic) return@launch
                latestOriginReport = report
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
        forgetLastWord()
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

    private fun saveImageConfig(imageGen: ImageGenConfig) {
        val updated = latestLlmConfig.copy(imageGen = imageGen)
        latestLlmConfig = updated
        serviceScope.launch { llmConfigStore?.save(updated) }
    }

    private fun reloadLlmConfig() {
        latestLlmConfig = (llmConfigStore ?: return).load()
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
        saveImageConfig(updatedImg)
        pngUiState = pngUiState.copy(config = updatedImg, errorCode = null, errorMessage = null)
        renderUi()
        if (pngUiState.mode == McpheePanelView.PngMode.LOCAL && pngUiState.preview != null) {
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
        saveImageConfig(updatedImg)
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
        saveImageConfig(updatedImg)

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
                    LocalHandwritingRenderer.render(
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
                    preview = out,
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
                    Log.i(
                        TAG,
                        "PNG_AI_OK provider=${result.provider.id} model=${result.model} dims=${result.widthPx}x${result.heightPx} ms=${result.latencyMs}",
                    )
                    val picture = RenderedPngOutput(
                        pngBytes = result.pngBytes,
                        widthPx = result.widthPx,
                        heightPx = result.heightPx,
                        durationMs = result.latencyMs,
                        engineLabel = "${result.provider.shortLabel} \u00b7 ${result.model}",
                        styleLabel = preset.label,
                        isAiGenerated = true,
                        store = { PngStorageHelper.savePngBytes(this@KeyboardService, it, "ai_${result.provider.id}_${preset.id}") },
                    )
                    pngUiState = pngUiState.copy(
                        runningLabel = null,
                        preview = picture,
                        errorCode = null,
                        errorMessage = null,
                    )
                    renderUi()
                    // It was paid for, so it is stored whether it is used or not.
                    serviceScope.launch(toldWhenNotStored { reportNotice("Picture not stored: $it") }) { storedFile(picture) }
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
                    renderUi()
                }
            }
        }
    }

    override fun onPngCancel() {
        pngJob?.cancel()
        pngJob = null
        pngUiState = pngUiState.copy(runningLabel = null)
        renderUi()
    }

    /** Hands the file of the picture shown to [use]. A picture is stored when it is first used. */
    private fun usePngResult(use: suspend (RenderedPngOutput, java.io.File) -> Unit) {
        val picture = pngUiState.preview ?: return
        serviceScope.launch { use(picture, storedFile(picture)) }
    }

    private suspend fun storedFile(picture: RenderedPngOutput): java.io.File = withContext(Dispatchers.IO) { picture.file }

    override fun onPngInsertResult() {
        val ic = currentInputConnection
        usePngResult { picture, file ->
            if (currentInputConnection === ic && commitPngFile(file, picture.styleLabel)) {
                drawerMode = DrawerMode.KEYS
                syncDrawerVisibility()
                renderUi()
            }
        }
    }

    override fun onPngCopyResult() = usePngResult { _, file ->
        val ok = PngStorageHelper.copyPngToClipboard(this, file, clipboardRepository)
        showTransientNotice(if (ok) "Copied PNG to clipboard" else "Failed to copy PNG")
    }

    override fun onPngShareResult() = usePngResult { _, file ->
        val chooser = PngStorageHelper.buildShareIntent(this, file)
        if (chooser == null) {
            showTransientNotice("Could not prepare PNG share")
        } else {
            startActivity(chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override fun onPngSaveResult() = usePngResult { _, file ->
        val saved = withContext(Dispatchers.IO) { PngStorageHelper.saveToPicturesGallery(this@KeyboardService, file) }
        showTransientNotice(if (saved != null) "Saved PNG to Pictures/McPheeNotes" else "Failed to save PNG")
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
            preview = null,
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
        openOverTheApp(Intent(this, HandwritingOutputActivity::class.java))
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
        serviceScope.launch { repo.togglePinned(clip.id) }
    }

    override fun onDeleteClip(clip: ClipItem) {
        val repo = clipboardRepository ?: return
        serviceScope.launch { repo.deleteClip(clip.id) }
    }

    override fun onClearUnpinnedClips() {
        val repo = clipboardRepository ?: return
        serviceScope.launch {
            repo.clearUnpinned()
            showTransientNotice("Cleared unpinned clips")
        }
    }

    override fun onOpenFullHistory() {
        if (!isUserUnlocked()) return
        openOverTheApp(Intent(this, ClipboardHistoryActivity::class.java))
    }

    override fun onInsertPhrase(phrase: PhraseItem) {
        val ic = currentInputConnection ?: return
        forgetLastWord()
        captureWaypointIfNeeded(ic, EditActivity.IDLE, force = true, reason = "phrase")
        typing.putIn(phrase.body)
        invalidateLocalTypingState()
        composingWord.finish(ic)
        if (commitTextWithUndoClear(ic, phrase.body)) recordInsertedText()
        editSession.onCaretMoved()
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
            repo.savePhrase(shortcut, body)
            showTransientNotice(if (shortcut.isNotEmpty()) "$noticePrefix ($shortcut)" else noticePrefix)
        }
    }

    override fun onTogglePinPhrase(phrase: PhraseItem) {
        val repo = clipboardRepository ?: return
        serviceScope.launch { repo.togglePhrasePinned(phrase.id) }
    }

    override fun onDeletePhrase(phrase: PhraseItem) {
        val repo = clipboardRepository ?: return
        serviceScope.launch { repo.deletePhrase(phrase.id) }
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
        hasUndo = editSession.hasUndo || lastAutoCorrectState != null,
        sensitive = isSensitiveFieldSession(),
    )

    private fun endEditSession(sameField: Boolean = false) {
        pendingEdit?.let { recordEdit(it, EditOutcome.CHANGED) }
        pendingEdit = null
        if (sameField) onBackspaceScrubCancel()
        editSession.begin(sameField)
        selectingAll = null
        activeBackspaceScrub = null
        ownSelections.clear()
        lastAutoCorrectState = null
    }

    override fun onEditCommand(command: EditCommand) {
        val operationId = TelemetryIds.newOperationId("ed")
        val target = when {
            command != EditCommand.UNDO -> null
            lastAutoCorrectState != null -> lastAutoCorrectState?.operationId
            else -> editSession.operationId
        }
        val tap = PendingEdit(command, operationId, target)
        val ic = currentInputConnection
        if (ic == null || !editingState().enabled(command)) {
            reportEdit(tap, EditOutcome.UNAVAILABLE)
            return
        }

        takeNoticeAway()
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
        val preEditSnap = if ((command == EditCommand.CUT || command == EditCommand.PASTE) && !isContentWithheld()) {
            editor.liveSnapshot()?.also { noticePrivateText(it.text) }?.takeUnless { isContentWithheld() }
        } else null
        pendingEdit = tap
        renderUtilityBar()
        serviceScope.launch {
            val result = runCatching {
                when (command) {
                    EditCommand.ALL -> editor.selectAll()
                    EditCommand.COPY_ALL -> editor.copyAll(::writeClipboard)
                    EditCommand.COPY -> editor.copySelection(false, ::writeClipboard)
                    EditCommand.CUT, EditCommand.PASTE -> {
                        val cut = command == EditCommand.CUT
                        val inserted = if (cut) "" else clipboardRepository?.primaryClipText()
                        val outcome = if (cut) editor.copySelection(true, ::writeClipboard) else pasteCurrent(ic, current)
                        if (preEditSnap != null && inserted != null && current() && !isContentWithheld() &&
                            outcome in setOf(EditOutcome.APPLIED, EditOutcome.UNCONFIRMED, EditOutcome.DISPATCHED)
                        ) {
                            val after = editor.liveSnapshot()
                            val before = preEditSnap
                            if (after != null && after.offset == before.offset &&
                                after.text == before.text.replaceRange(before.low, before.high, inserted)
                            ) {
                                noticePrivateText(after.text)
                                setUndoRecord(TextEditPlanner.undoRecordRestoring(
                                    before.text, after.text, before.start, before.end, before.offset,
                                ), operationId)
                            }
                        }
                        outcome
                    }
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
                // Undo can have been that of the last correction, and Keep and Prefer follow it.
                if (command == EditCommand.UNDO) lastSwipeState = null else forgetLastWord()
                invalidateLocalTypingState()
                if (command == EditCommand.CUT || command == EditCommand.PASTE) editSession.onCaretMoved()
                // What the edit left selected, whenever the app reports that; Undo sees to its own.
                when {
                    command == EditCommand.ALL && outcome == EditOutcome.APPLIED -> hasSelection = true
                    command == EditCommand.CUT && outcome == EditOutcome.APPLIED -> hasSelection = false
                    command == EditCommand.PASTE && outcome == EditOutcome.DISPATCHED -> hasSelection = false
                }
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
            result == EditOutcome.APPLIED && command == EditCommand.CLEAR && editSession.hasUndo -> "Cleared · Undo available"
            command == EditCommand.CLEAR && editSession.hasUndo && result.notice != null -> "${result.notice} · Undo available"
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
            withholdFor(repo.primaryClipText(), reason = "sensitive_paste")
        } else if (!isSensitiveFieldSession() && repo.hasImagePrimaryClip()) {
            val clip = repo.capturePrimaryImageNow(currentPackageName) ?: return EditOutcome.UNAVAILABLE
            if (!current()) return EditOutcome.CHANGED
            return if (pasteImageClip(clip)) EditOutcome.DISPATCHED else EditOutcome.REJECTED
        }
        // The clipboard drawer is asynchronous. Its first entry can belong to a previous clip.
        if (!ic.performContextMenuAction(android.R.id.paste)) return EditOutcome.REJECTED
        // Also of a private clip: its words are kept in memory only.
        repo.primaryClipText()?.let(typing::putIn)
        finishLiteralQwerty(literalQwertySession.exit("cancel"))
        return EditOutcome.DISPATCHED
    }

    private fun undoCurrent(ic: InputConnection, editor: FieldEditing, id: String, target: String?): EditOutcome {
        val auto = lastAutoCorrectState
        if (auto != null) {
            when (revertAutoCorrectState(ic, auto, readExtractedText(ic), id)) {
                RevertResult.REVERTED -> return EditOutcome.APPLIED
                RevertResult.STALE -> lastAutoCorrectState = null
                RevertResult.NOT_APPLIED -> return EditOutcome.REJECTED
                RevertResult.PARTIAL -> return EditOutcome.UNCONFIRMED
            }
        }
        val live = editor.liveSnapshot()
        live?.let { noticePrivateText(it.text) }
        if (isContentWithheld()) return EditOutcome.UNAVAILABLE
        val resolved = editSession.resolveUndo(live, currentPackageName)
        if (resolved == null) {
            return if (live == null && editSession.hasUndo) EditOutcome.INCOMPLETE else EditOutcome.UNAVAILABLE
        }
        val record = resolved.record
        // Only the Undo of a Clear lasts into another session, which did not see its text taken out.
        val outcome = editor.undo(record)
        if (outcome == EditOutcome.APPLIED && record.isFullFieldClear) enteredText.onUndo(record.beforeSlice)
        editSession.afterUndo(outcome, popCount = resolved.popCount)
        if (outcome == EditOutcome.APPLIED) typing.becomes(record.wordsPutIn, record.wordsTakenOut)
        if (outcome == EditOutcome.APPLIED) {
            hasSelection = record.restoreCaretStart != record.restoreCaretEnd
            expectOwnSelection(record.baseOffset + record.restoreCaretStart, record.baseOffset + record.restoreCaretEnd)
        }
        lastAutoCorrectState = null
        recordCorrectionTelemetry(
            kind = "edit_undone", beforeWord = null, afterWord = null,
            operationId = id, targetOperationId = resolved.operationId ?: target, outcome = outcome.code, errorCode = outcome.error,
        )
        return outcome
    }

    override fun onJumpWordEnd() {
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        forgetLastWord()
        editSession.onCaretMoved()
        val ic = currentInputConnection ?: return
        advanceWordBoundary()
        invalidateLocalTypingState()

        val extracted = readExtractedText(ic)
        val extractedText = extracted?.text?.toString()
        if (extracted != null && extractedText != null) {
            if (extracted.selectionStart != extracted.selectionEnd) return scheduleSuggestionRefresh(delayMs = 0L)
            val caret = extracted.selectionStart.coerceIn(0, extractedText.length)
            val ctx = TextEditPlanner.findCursorWord(
                extractedText.substring(0, caret),
                extractedText.substring(caret),
            )
            if (ctx == null || ctx.charsAfter <= 0) return scheduleSuggestionRefresh(delayMs = 0L)
            val target = extracted.startOffset + caret + ctx.charsAfter
            if (!composingWord.finish(ic)) ic.finishComposingText()
            if (ic.setSelection(target, target)) expectOwnSelection(target, target)
        } else {
            val before = runCatching { ic.getTextBeforeCursor(64, 0)?.toString() }.getOrNull().orEmpty()
            val after = runCatching { ic.getTextAfterCursor(64, 0)?.toString() }.getOrNull().orEmpty()
            val ctx = TextEditPlanner.findCursorWord(before, after)
            if (ctx == null || ctx.charsAfter <= 0) return scheduleSuggestionRefresh(delayMs = 0L)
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
        return when {
            literalQwertySession.isBoardActive && !currentFieldIsPassword && activeTrainerSpec == null ->
                PrefsStore.QwertyDesign.QWERTY_CLASSIC
            currentFieldIsPassword && KeyboardLayout.computeKeyGeometry(chosen).hasMergedKeys ->
                PrefsStore.QwertyDesign.QWERTY_CLASSIC
            else -> chosen
        }
    }

    /** Where the letters lie on the board in use. */
    private val board: KeyGeometry get() = KeyboardLayout.computeKeyGeometry(effectiveQwertyDesign())

    /** "Letters while typing" is set for such layouts and for the others. */
    private val chosenLayoutHasMergedKeys: Boolean get() = KeyboardLayout.computeKeyGeometry(prefsStore.qwertyDesign).hasMergedKeys

    /** The letters lie as in [design] from now on: for the words to be found, and for the places the keys are pressed at. */
    private fun useBoard(design: PrefsStore.QwertyDesign) {
        val board = KeyboardLayout.computeKeyGeometry(design)
        SwipeEngineHolder.updateLayoutGeometry(board)
        typing.useBoard(board)
    }

    private fun applyPrefsToViews() {
        val design = effectiveQwertyDesign()
        lastAppliedTelemetryConfig = snapshotTelemetryConfig()
        useBoard(design)
        keyboardView?.apply {
            setHapticsEnabled(prefsStore.hapticsEnabled)
            setQwertyDesign(design)
            setNumberRowEnabled(prefsStore.numberRowEnabled)
            setAlphabeticalWithinKey(prefsStore.alphabeticalWithinKey)
            setSpreadKeyLetters(prefsStore.spreadKeyLetters)
            setVowelAccentEnabled(prefsStore.vowelAccentEnabled)
            setMuteRareLetters(prefsStore.muteRareLetters)
            setAlwaysUppercaseKeys(prefsStore.alwaysUppercaseKeys)
            setCenterDotEnabled(prefsStore.centerDotEnabled)
            setShiftUpLeveling(
                arrows = prefsStore.shiftUpLevelsArrows,
                delete = prefsStore.shiftUpLevelsDelete,
            )
            setHeightScale(prefsStore.heightPreset.scale)
            setSlideTypingEnabled(prefsStore.slideTypingEnabled && !currentFieldIsPassword && !literalQwertySession.isBoardActive)
            setCornerFlickEnabled(prefsStore.cornerFlickEnabled && !literalQwertySession.isBoardActive)
            setContinuationCueMode(prefsStore.continuationCueMode)
            applyTouchAdaptation()
            val kbH = currentKeyboardHeightPx()
            mcpheePanelView?.setPanelHeightPx(kbH)
            clipboardPanelView?.setPanelHeightPx(kbH)
        }
        unifiedToolAreaView?.apply {
            setToolRowHeightDp(design.board?.toolRowDp?.takeIf { it > 0 } ?: prefsStore.toolRowHeightDp)
            setRowVisibility(
                showToolRow = prefsStore.showToolRow,
                showSuggestionRow = prefsStore.showSuggestionRow,
            )
        }
    }

    /** Other aim points are in use from now on: for the words to be found, for the keys, and in the record of the field. */
    private fun useAimPoints() {
        SwipeEngineHolder.updateTouchCalibration(touchCalibrationInUse, aimPoints.geometry)
        applyTouchAdaptation()
        if (telemetrySessionOpen && shouldRecordTelemetry()) {
            telemetryRepository?.recordAimPoints(telemetrySessionToken, aimPoints.profile.presses)
        }
    }

    /** On another layout than the chosen one, and where a practice asks for it, the painted keys count. */
    private fun applyTouchAdaptation() {
        val asPainted = effectiveQwertyDesign() != prefsStore.qwertyDesign || activeTrainerSpec?.freezeCalibration == true
        val mode = if (asPainted) PrefsStore.TouchAdaptMode.OFF else prefsStore.touchAdaptMode
        keyboardView?.setTouchAdaptation(mode, if (asPainted) TouchCalibration.EMPTY else touchCalibrationInUse)
    }

    /**
     * Learns anew from the recording how the keys are pressed, and which words are typed: at once with [force] and while no aim
     * points are in use, else no sooner than a minute after the last time.
     */
    private fun refreshTouchCalibrationAsync(force: Boolean) {
        if (activeTrainerSpec?.freezeCalibration == true) return
        val repo = telemetryRepository ?: return
        // The model is built from the saved words, once they are loaded.
        if (personalKnowledgeStore == null) return
        if (!isUserUnlocked()) return
        // One that still waits for its minute will know this field as well. One that is reading now leaves it to the next time.
        if (!force && touchCalibrationJob?.isActive == true) return
        touchCalibrationJob?.cancel()
        touchCalibrationJob = serviceScope.launch {
            if (!force && !aimPoints.none) delay(touchCalibrationLoadedAtMs + TOUCH_CALIBRATION_REFRESH_MS - SystemClock.uptimeMillis())
            val suggester = SwipeEngineHolder.suggesterOrNull()
            // Words and counts of one revision: the suggester's own lists may not have it yet.
            val knowledge = latestPersonalKnowledge
            val design = prefsStore.qwertyDesign
            var allSucceeded = true
            val loadedProfile = try {
                repo.loadTouchCalibration(
                    qwertyDesign = design,
                    heightPreset = prefsStore.heightPreset.id,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                allSucceeded = false
                Log.e(TAG, "TOUCH_CALIBRATION_LOAD_FAILED", err)
                null
            }
            val currentGeomKey = TouchCalibration.profileKey(
                KeyboardLayout.geometryId(prefsStore.qwertyDesign),
                prefsStore.heightPreset.id,
            )
            if (loadedProfile != null && loadedProfile.geometryKey == currentGeomKey) {
                if (aimPoints.learned(loadedProfile, KeyboardLayout.computeKeyGeometry(design))) useAimPoints()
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
            if (loadedPersonal != null) {
                latestPersonalModel = loadedPersonal
                SwipeEngineHolder.updatePersonalization(touchCalibrationInUse, aimPoints.geometry, latestPersonalModel)
            }
            if (allSucceeded) {
                touchCalibrationLoadedAtMs = SystemClock.uptimeMillis()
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
                    captureWaypointIfNeeded(ic, EditActivity.IDLE, force = true, reason = "swipe_revert")
                    val edit = replaceAroundCaretVerified(
                        ic,
                        TextEditPlanner.ReplacementExpectation.atCaret(
                            textBefore, textBefore.length < asked, deleted = textBefore.takeLast(swiped.length), inserted = "",
                        ),
                    )
                    if (edit.editorAccepted) noteFieldMutated(EditActivity.IDLE, mutated = true)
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
                    advanceWordBoundary()
                    typing.caretMoved()
                    invalidateLocalTypingState()
                    finishDeleteUpdateAsync(hadTransientStripState = true)
                    return
                }
            }
        }

        val touchedBefore = touchedWord()
        val hadTransientStripState = lastSwipeState != null || lastAutoCorrectState != null
        lastSwipeState = null
        lastAutoCorrectState = null
        val deletedSelection = hasSelection
        if (deletedSelection) {
            captureWaypointIfNeeded(ic, EditActivity.BACKSPACE, force = true, reason = "delete_selection")
        } else {
            captureDeleteWaypointIfNeeded(ic, EditActivity.BACKSPACE)
        }
        // Tap evidence, the local word, and the expected caret follow only a deletion the editor accepted.
        val deletedOk = if (deletedSelection) {
            typing.caretMoved()
            hasSelection = false
            advanceWordBoundary()
            composingWord.finish(ic)
            ic.commitText("", 1)
        } else {
            val ok = composingWord.backspace(ic) ?: deleteSignBeforeCaret(ic)
            if (ok) typing.deletedBeforeCaret()
            applyTapSurvival(tapSurvivalTracker.onSingleBackspaceIfApplied(ok))
            literalChoiceTracker.onSingleBackspace(ok)?.let { emitLiteralChoiceOutcomes(listOf(it)) }
            ok
        }
        if (deletedOk) {
            noteFieldMutated(if (deletedSelection) EditActivity.IDLE else EditActivity.BACKSPACE, mutated = true)
        }
        recordKeyTelemetry(
            eventType = "backspace",
            keyCode = KeyCode.DELETE,
            keyLabel = "\u232b",
            canonicalTap = canonicalTap,
            activeWordBefore = touchedBefore,
            tapMetrics = tapMetrics,
        )
        if (!deletedSelection && deletedOk && localTypingSynced && localShadow.hasRun) {
            localShadow.deleteLast()
            recordExpectedSelectionDelta(-1)
            literalQwertySession.onBackspace(activeWordNowEmpty = !localShadow.hasRun)
            // A trimmed run can need text from before the kept span; the field read below gives it.
            if (localShadow.hasRun && localShadow.isSettled(latestPersonalKnowledge.formIndex)) {
                val curW = localShadow.run
                cursorWordContext = TextEditPlanner.CursorWordContext(curW, curW.length, 0)
                if (hadTransientStripState) renderStrip() else renderUtilityBar()
                scheduleLocalSuggestionRefresh(DELETE_REFRESH_DEBOUNCE_MS)
                scheduleAnalyze(delayMs = ANALYZE_DEBOUNCE_MS)
                return
            }
        } else if (deletedOk && !deletedSelection) {
            literalQwertySession.onBackspace(activeWordNowEmpty = touchedBefore.isNullOrEmpty() || touchedBefore.length <= 1)
        }
        invalidateLocalTypingState()
        finishDeleteUpdateAsync(hadTransientStripState)
    }

    /** Deletes the sign before the caret; false, deleting nothing, when its length is unknown. */
    private fun deleteSignBeforeCaret(ic: InputConnection): Boolean {
        val units = Deletion.lastSign(ic.getTextBeforeCursor(Deletion.SIGN_WINDOW, 0)) ?: run {
            Log.w(TAG, "DELETE_SKIPPED_UNREADABLE side=before")
            return false
        }
        return ic.deleteSurroundingText(units, 0)
    }

    /** Deletes the sign after the caret; false, deleting nothing, when its length is unknown. */
    private fun deleteSignAfterCaret(ic: InputConnection): Boolean {
        val units = Deletion.firstSign(ic.getTextAfterCursor(Deletion.SIGN_WINDOW, 0)) ?: run {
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
        val touchedBefore = touchedWord()
        val hadTransientStripState = lastSwipeState != null || lastAutoCorrectState != null
        forgetLastWord()
        advanceWordBoundary()
        invalidateLocalTypingState()
        composingWord.finish(ic)
        val deletedSelection = hasSelection
        if (deletedSelection) {
            captureWaypointIfNeeded(ic, EditActivity.FORWARD_DELETE, force = true, reason = "delete_selection")
        } else {
            captureDeleteWaypointIfNeeded(ic, EditActivity.FORWARD_DELETE)
        }
        if (hasSelection) {
            hasSelection = false
            if (ic.commitText("", 1)) noteFieldMutated(EditActivity.IDLE, mutated = true)
        } else if (deleteSignAfterCaret(ic)) {
            typing.deletedAfterCaret()
            noteFieldMutated(EditActivity.FORWARD_DELETE, mutated = true)
        }
        recordKeyTelemetry(
            eventType = "forward_delete",
            keyCode = KeyCode.FORWARD_DELETE,
            keyLabel = "Del",
            canonicalTap = canonicalTap,
            activeWordBefore = touchedBefore,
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
        if (sending != null && sending.text.isNotBlank()) {
            if (!telemetrySessionOpen) openTelemetrySessionIfNeeded()
            // Text that differs from a pending earlier send is a new message.
            observeField(sending)
        }
        // The field may have turned out to hold private text.
        val sentDraft = sending?.text?.takeIf { it.isNotBlank() && shouldRecordTelemetry() }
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
                localShadow.type("\n")
                recordExpectedSelectionDelta(1)
            } else {
                invalidateLocalTypingState()
            }
            enterApplied = ic.commitText("\n", 1)
            if (enterApplied) {
                currentFieldLooksEmpty = false
                hasSelection = false
            }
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
        canonicalTap: SwipePoint?,
        tapMetrics: KeyboardView.KeyTapMetrics?,
        eventType: String = if (end is WordEnd.Enter) "enter" else "boundary",
    ) {
        val boundaryText = end.boundary
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        lastRevertedAutoCorrect = null

        val rules = wordRules()
        captureWaypointIfNeeded(ic, EditActivity.TYPING)
        var currentWord: String? = null
        var textBeforeForContext = ""
        var localPrefixClause = ""
        var lastCharBeforeBoundary: Char? = localShadow.lastChar
        var boundaryLiveCaret: Int? = null
        // Punctuated personal forms (`w/o`, `/sig`) are one word at Space, on both paths.
        val useLocalShadow = localTypingSynced && !hasSelection && localShadow.isSettled(rules.forms)
        val readsField = !useLocalShadow && rules.mayChange

        if (useLocalShadow) {
            val shadowWord = localShadow.activeWord(rules.forms)
            currentWord = shadowWord
            if (shadowWord != null) {
                lastCharBeforeBoundary = shadowWord[shadowWord.length - 1]
                textBeforeForContext = shadowWord
                localPrefixClause = localShadow.textBeforeActiveWord(rules.forms)
            }
        } else if (readsField) {
            val snap = readSurrounding(ic, TypingShadow.TAIL_CHARS, 16)
            boundaryLiveCaret = snap.caret
            textBeforeForContext = snap.before
            lastCharBeforeBoundary = snap.before.lastOrNull()
            val found = if (!snap.hasSelection) {
                TapWordSuggester.extractActiveWord(snap.before, snap.after, rules.forms)
            } else {
                null
            }
            val slice = found?.let { typing.endedBy(end, it, snap.before) }
            if (slice != null) {
                currentWord = slice.word
                localPrefixClause = snap.before.dropLast(slice.charsBeforeCursor)
            }
        }
        // What was typed, by the keys: so the recording and the learned key centers call the word, whatever was read for them.
        val touched = currentWord?.let { typing.touched(it) }
        val boundaryRules = if (literalQwertySession.isLiteralAtBoundary && !rules.literalWord) {
            rules.copy(literalWord = true)
        } else {
            rules
        }
        val askedAt = SystemClock.uptimeMillis()
        val decision = currentWord?.let { typing.atEnd(end, it, localPrefixClause, boundaryRules, cachedContextSnapshot) }
        val boundaryScoreLatencyMs = SystemClock.uptimeMillis() - askedAt
        val currentSuggestions = when {
            decision != null -> decision.candidates
            currentWord != null -> typing.offered(currentWord, localPrefixClause, boundaryRules)
            else -> emptyList()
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
                eventType = eventType,
                keyCode = boundaryKeyCode,
                keyLabel = boundaryText,
                canonicalTap = canonicalTap,
                // The word this boundary read, never the word last known, which can be older than the field.
                activeWordBefore = if (useLocalShadow || readsField) touched else wordBeforeCaret(ic, rules.forms)?.let { typing.touched(it) },
                suggestions = offeredWords,
                tapMetrics = tapMetrics,
                verdict = decision?.verdict,
            )
        }

        val candidate = decision?.change
        val verifiedForAutoCorrect = if (candidate != null) {
            if (!useLocalShadow) {
                true
            } else {
                val liveBefore = runCatching { ic.getTextBeforeCursor(currentWord.length + 2, 0)?.toString() }.getOrNull()
                val liveAfter = runCatching { ic.getTextAfterCursor(1, 0)?.toString() }.getOrNull()
                val liveSelected = runCatching { ic.getSelectedText(0) }.getOrNull()
                val wordMatchesLive = liveBefore != null &&
                    liveSelected.isNullOrEmpty() &&
                    TypingShadow.matchesLiveText(currentWord, liveBefore, liveAfter.orEmpty(), rules.forms)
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
        if (verifiedForAutoCorrect && candidate != null) {
            val offersOriginal = end.canBeWrittenAgain && !typing.namesKeys(currentWord, candidate.word, rules)
            lastSwipeState = null
            clearActiveSuggestions()
            currentFieldLooksEmpty = false
            typing.typed(boundaryText, place = null)
            cursorWordContext = null
            hasSelection = false
            val preCaret = boundaryLiveCaret ?: currentKnownCollapsedCaret()
            val anchorStart = anchorStartCaret(boundaryLiveCaret)
            val inFlightCarets = pendingExpectedSelections.carets()
            val inserted = end.written(candidate.word)

            if (useLocalShadow) {
                localShadow.replaceWord(currentWord, inserted, rules.forms)
                recordExpectedSelectionDelta(inserted.length - currentWord.length)
                // A long word replaced by a short one can leave too little kept text to settle the next word.
                if (!localShadow.isSettled(rules.forms)) invalidateLocalTypingState()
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
            offerNextWords(candidate.word, stands = autoApplied && boundaryText == " ")
            // The field does not show the word noted above.
            if (!autoApplied) {
                invalidateLocalTypingState()
                scheduleSuggestionRefresh(delayMs = 0L)
            }
            // Where the app kept the word as it was, what ends it still goes in.
            val endedAsItStood = end is WordEnd.Typed && autoEdit.leftTheText && commitTextWithUndoClear(ic, boundaryText)
            val acOpId = TelemetryIds.newOperationId("ac")
            applyTapSurvival(
                tapSurvivalTracker.onWordFinalizedIfApplied(
                    applied = autoEdit == TextEditPlanner.ReplacementOutcome.APPLIED,
                    typedWord = touched ?: currentWord,
                    finalWord = candidate.word,
                    isAutoCorrect = true,
                ),
            )
            if (autoEdit == TextEditPlanner.ReplacementOutcome.APPLIED) typing.becomes(currentWord, candidate.word)
            if (recordTelem) {
                if (autoApplied && telemetrySessionOpen) {
                    telemetryRepository?.resolveCurrentFeedbackImpression(
                        telemetrySessionToken,
                        SystemClock.uptimeMillis(),
                        "auto_committed",
                    )
                }
                // The letters touched, written again in place of those read for them, are no correction.
                if (candidate.word != touched) recordCorrectionTelemetry(
                    kind = "auto_correct",
                    beforeWord = touched,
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

            if (end is WordEnd.Enter && !end.actsAfter(autoEdit, currentWord, candidate.word) { ic.getTextBeforeCursor(it, 0)?.toString() }) {
                // The next Enter takes the text as it stands now, also where the editor garbles every change.
                wordBeforeCaret(ic, rules.forms)?.let(typing::keep)
                lastAutoCorrectState = null
                showTransientNotice("Enter skipped: edit left unexpected text")
                renderStrip()
                scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
                return
            }
            val ended = if (end is WordEnd.Enter) performEnterAfterChange(ic, end, candidate.word) else autoApplied || endedAsItStood
            noteFieldMutated(EditActivity.TYPING, mutated = autoApplied || ended)
            if (ended) {
                if (autoEdit.leftTheText) recordWordAsRead(touched, currentWord, textBeforeForContext, offeredWords, stands = true)
                emitLiteralChoiceOutcomes(
                    literalChoiceTracker.onWordFinalized(
                        applied = autoEdit == TextEditPlanner.ReplacementOutcome.APPLIED || endedAsItStood,
                        finalWord = if (endedAsItStood) currentWord else candidate.word,
                    ),
                )
                finishLiteralQwerty(literalQwertySession.onWordBoundaryCommitted())
                if (end is WordEnd.Enter && end != WordEnd.Enter.ACTION) {
                    capturePostEditWaypoint(ic, reason = "newline")
                } else if (boundaryText == " " && lastCharBeforeBoundary != null && lastCharBeforeBoundary in SENTENCE_PUNCT) {
                    capturePostEditWaypoint(ic, reason = "sentence")
                }
                currentWordSeq++
                if (boundaryText == " ") {
                    updateRetrospectiveCollisionAfterSpace(
                        committedWord = if (endedAsItStood) currentWord else candidate.word,
                        suggestions = currentSuggestions,
                        prefixClause = localPrefixClause,
                    )
                } else {
                    pendingRetroCollision = null
                    pendingRetrospectiveCheck = null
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
                        offersOriginal = offersOriginal,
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

        if (recordTelem && currentWord != null && currentWord == touched && offeredWords.isNotEmpty() && offeredWords.first() != currentWord) {
            recordCorrectionTelemetry(
                kind = "suggestion_ignored",
                beforeWord = currentWord,
                afterWord = currentWord,
                offered = offeredWords,
                chosenRank = null,
                operationId = TelemetryIds.newOperationId("ig"),
            )
        }
        forgetLastWord()
        clearActiveSuggestions()
        typing.typed(boundaryText, place = null)
        cursorWordContext = null
        val boundaryCommitted = if (end is WordEnd.Enter) {
            composingWord.finish(ic)
            performEnter(ic, end).also(editSession::afterWrite)
        } else {
            hasSelection = false
            if (useLocalShadow) {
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
        noteFieldMutated(EditActivity.TYPING, mutated = boundaryCommitted)
        if (boundaryCommitted) {
            if (end is WordEnd.Enter && end != WordEnd.Enter.ACTION) {
                capturePostEditWaypoint(ic, reason = "newline")
            } else if (boundaryText == " " && lastCharBeforeBoundary != null && lastCharBeforeBoundary in SENTENCE_PUNCT) {
                capturePostEditWaypoint(ic, reason = "sentence")
            }
        }
        offerNextWords(currentWord, stands = boundaryCommitted && boundaryText == " ")
        if (currentWord != null && touched != null) {
            applyTapSurvival(
                tapSurvivalTracker.onWordFinalizedIfApplied(boundaryCommitted, typedWord = touched, finalWord = currentWord, isAutoCorrect = true),
            )
            recordWordAsRead(touched, currentWord, textBeforeForContext, offeredWords, stands = boundaryCommitted)
            if (boundaryCommitted) {
                typing.stays()
                emitLiteralChoiceOutcomes(literalChoiceTracker.onWordFinalized(true, currentWord))
                finishLiteralQwerty(literalQwertySession.onWordBoundaryCommitted())
                currentWordSeq++
                if (boundaryText == " ") {
                    updateRetrospectiveCollisionAfterSpace(
                        committedWord = currentWord,
                        suggestions = currentSuggestions,
                        prefixClause = localPrefixClause,
                    )
                } else {
                    pendingRetroCollision = null
                    pendingRetrospectiveCheck = null
                }
            }
        } else {
            tapSurvivalTracker.clearActiveWord()
            // Enter ends what was typed also where no word was read.
            if (boundaryCommitted) {
                literalChoiceTracker.clearUnknown()
                finishLiteralQwerty(literalQwertySession.onWordBoundaryCommitted())
                if (end is WordEnd.Enter) currentWordSeq++
            }
            if (boundaryText != " ") {
                pendingRetroCollision = null
                pendingRetrospectiveCheck = null
            }
        }
        renderStrip()
        applyLocalAutoShiftAfterBoundary(boundaryText, lastCharBeforeBoundary)
        maybeAutoReturnFromSymbols(boundaryText, lastCharBeforeBoundary)
        scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
    }

    /**
     * The word that has ended stands as its letters were read while it was typed. Where those touched were others, that is
     * a correction for the recording, like one which the key at the end makes. [stands]: the app took what ended it.
     */
    private fun recordWordAsRead(touched: String?, word: String, contextBefore: String, offered: List<String>, stands: Boolean) {
        lastWordReadOp = null
        if (word == touched) return
        val opId = TelemetryIds.newOperationId("ac")
        recordCorrectionTelemetry(
            kind = "auto_correct",
            beforeWord = touched,
            afterWord = word,
            contextBefore = contextBefore,
            offered = offered,
            chosenRank = offered.indexOf(word).takeIf { it >= 0 },
            operationId = opId,
            outcome = if (stands) "applied" else "editor_rejected",
        )
        if (stands && touched != null) lastWordReadOp = Triple(touched, word, opId)
    }

    /**
     * One-word retrospective grammar disambiguation for merged-key collisions (e.g. typing
     * `a ride road ` after `ride` collided with `wide`): the newly committed following word may
     * resolve the previous word's ambiguity. [resolveRetrospectiveSwapBackwardFix] looks at the two.
     */
    private fun updateRetrospectiveCollisionAfterSpace(
        committedWord: String,
        suggestions: List<TapSuggestion>,
        prefixClause: String,
    ) {
        pendingRetrospectiveCheck = pendingRetroCollision?.takeIf { it.wordSeq == currentWordSeq - 1 }
            ?.let { PendingRetrospectiveCheck(it, followingWord = committedWord, createdAtWordSeq = currentWordSeq) }

        if (board.hasMergedKeys) {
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

    /** The 1-tap swap chip for the word before the last one. Harper weighs it off the main thread: the next key press would wait. */
    private suspend fun resolveRetrospectiveSwapBackwardFix(
        text: String,
        backwardCaret: Int,
    ): McPheeBackwardFix? {
        val check = pendingRetrospectiveCheck ?: return null
        if (check.createdAtWordSeq != currentWordSeq) {
            pendingRetrospectiveCheck = null
            return null
        }
        val fromWord = check.collision.committedWord
        val limit = backwardCaret.coerceIn(0, text.length)
        var pos = limit
        while (pos > 0 && text[pos - 1].isWhitespace()) pos--
        val folLen = check.followingWord.length
        if (pos < folLen || !text.regionMatches(pos - folLen, check.followingWord, 0, folLen)) {
            return null
        }
        val folStart = pos - folLen
        if (folStart <= 0 || !text[folStart - 1].isWhitespace()) return null
        var prevEnd = folStart
        while (prevEnd > 0 && text[prevEnd - 1].isWhitespace()) prevEnd--
        val fromLen = fromWord.length
        if (prevEnd < fromLen || !text.regionMatches(prevEnd - fromLen, fromWord, 0, fromLen)) {
            return null
        }
        val prevStart = prevEnd - fromLen
        if (prevStart > 0 && text[prevStart - 1].isLetterOrDigit()) return null
        val candidates = listOf(fromWord) + check.collision.alternatives
        val bits = withContext(Dispatchers.Default) {
            HarperGrammarBridge.scoreCandidatesIfLoaded(check.collision.prefixClause, check.followingWord, candidates)
        } ?: return null
        val best = candidates.indices.minBy { bits[it] }
        if (bits[0] - bits[best] < RETROSPECTIVE_COLLISION_MARGIN_BITS) return null
        return McPheeBackwardFix(
            found = true,
            issueId = "retro_collision",
            start = prevStart,
            end = prevEnd,
            from = fromWord,
            to = candidates[best],
            automatic = false,
            viterbi = false,
            source = McPheeFixSource.HARPER_GRAMMAR,
            alternatives = check.collision.alternatives.filter { it != candidates[best] }.map { alt ->
                McPheeFix(
                    start = prevStart,
                    end = prevEnd,
                    to = alt,
                    source = McPheeFixSource.HARPER_GRAMMAR,
                    from = fromWord,
                )
            },
        )
    }

    private fun wordRules() = WordRules(
        autoCorrects = prefsStore.autoCorrectEnabled,
        autoCapitalizes = prefsStore.autoCapEnabled,
        policy = currentFieldPolicy,
        contentWithheld = isContentWithheld(),
        isDrill = activeTrainerSpec != null,
        lettersFollow = lettersFollow(),
        literalWord = literalQwertySession.isLiteralWhileTyping,
        profile = currentProfile,
        forms = latestPersonalKnowledge.formIndex,
    )

    /**
     * The setting "Letters while typing" for the board in use. With a key for each letter they stay as touched on a board that
     * is wider than on a phone held upright: no typing has been recorded there yet that would say how its keys are hit.
     */
    private fun lettersFollow(): Boolean {
        val hasMergedKeys = board.hasMergedKeys
        val isWide = resources.configuration.let { it.orientation == Configuration.ORIENTATION_LANDSCAPE || it.screenWidthDp >= WIDE_SCREEN_DP }
        return prefsStore.lettersFollow(hasMergedKeys) && (hasMergedKeys || !isWide)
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

    /**
     * Backspace and Undo take the Space or mark behind the word along; with [keepsEnd] it stays, and typing goes on
     * after it. [beforeEdit] runs once the correction is known to stand, so the press that takes it back is recorded
     * before it.
     */
    private fun revertAutoCorrectState(
        ic: InputConnection,
        state: LastAutoCorrectState,
        extracted: ExtractedText?,
        undoOperationId: String? = null,
        keepsEnd: Boolean = false,
        beforeEdit: () -> Unit = {},
    ): RevertResult {
        val revOpId = undoOperationId ?: TelemetryIds.newOperationId("rv")
        val full = state.correctedWord + state.trailingText
        val end = if (keepsEnd) state.trailingText else ""
        val restored = state.originalWord + end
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
                precedingText = TextEditPlanner.revertPrecedingText(textBefore, full, restored),
                deletedBefore = full,
                deletedAfter = "",
                inserted = restored,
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
            // Null where a Backspace, which has a row of its own, took it along.
            contextAfter = state.trailingText.takeIf { keepsEnd },
            operationId = revOpId,
            targetOperationId = state.operationId,
            outcome = revOutcome,
            errorCode = revErr,
        )
        if (undoOperationId == null) recordUiTelemetry(
            if (keepsEnd) "strip_original_word" else "auto_correct_revert",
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
        val rules = wordRules()
        typing.tookBack(state.originalWord, state.correctedWord, rules, atCaret = !keepsEnd)
        lastRevertedAutoCorrect = RevertedAutoCorrect(state.originalWord, state.correctedWord, end).takeIf {
            state.offersOriginal || !typing.namesKeys(state.originalWord, state.correctedWord, rules)
        }
        lastAutoCorrectState = null
        noteFieldMutated(EditActivity.IDLE, mutated = true)
        invalidateLocalTypingState()
        learnTextAfterEdit()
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
        forgetRevertedWordUnlessAt(before, after)
        if (currentFieldDisabledReason != null) {
            clearActiveSuggestions(clearNextWords = true)
            return
        }
        val suggester = SwipeEngineHolder.suggesterOrNull()
        if (suggester == null) {
            clearActiveSuggestions(clearNextWords = true)
            return
        }
        val slice = typing.wordAt(before, after, latestPersonalKnowledge.formIndex)
        if (slice == null) {
            suppressedReSuggest = null
            clearActiveSuggestions()
            nextWordPredictions = suggester.predictNextWords(SwipeTextHelper.extractPreviousWord(before), 3)
            return
        }
        val suppressed = suppressedReSuggest
        if (suppressed != null) {
            if (suppressed.shouldSuppress(slice.word, slice.charsAfterCursor, liveCaret)) {
                clearActiveSuggestions(clearNextWords = true)
                return
            }
            suppressedReSuggest = null
        }
        val question = typing.question(slice, before.dropLast(slice.charsBeforeCursor), wordRules())
        offer(
            suggester.decide(question, cachedContextSnapshot, includeRow = true),
            slice,
            beforeSuffix = TextEditPlanner.ActiveSuggestionBinding.captureBeforeSuffix(before, slice.charsBeforeCursor),
            caret = liveCaret,
        )
        nextWordPredictions = emptyList()
    }

    /** The row is about the word [at] the caret from now on: about what [decision] says of it, while [beforeSuffix] stands in front of it. */
    private fun offer(decision: WordDecision, at: ActiveWordSlice, beforeSuffix: String?, caret: Int?) {
        typing.shown = decision
        activeSuggestionBinding = TextEditPlanner.ActiveSuggestionBinding(
            sourceWord = at.word,
            charsBeforeCursor = at.charsBeforeCursor,
            charsAfterCursor = at.charsAfterCursor,
            caret = caret,
            expectedBeforeSuffix = beforeSuffix,
            generation = inputGeneration,
            offeredWords = offeredWords,
        )
        val eligibleAdvice = decision.continuation?.takeIf {
            !at.isMidWord &&
                !isContentWithheld() &&
                !currentFieldIsPassword &&
                activeTrainerSpec == null &&
                !literalQwertySession.isLiteralWhileTyping &&
                !hasSelection &&
                lastSwipeState == null &&
                keyboardView?.currentLayout == KeyboardLayout.QWERTY
        }
        updateContinuationAdvice(eligibleAdvice)
    }

    /** For a word saved from the strip while it is typed: a Space right behind must not find what the strip said before. */
    private fun refreshSuggestionsNow() {
        refreshJob?.cancel()
        refreshJob = null
        refreshCursorAndSuggestions(currentInputConnection)
    }

    private fun refreshCursorAndSuggestions(ic: InputConnection?) {
        if (ic == null) {
            cursorWordContext = null
            hasSelection = false
            clearActiveSuggestions(clearNextWords = true)
            return
        }
        val snap = readSurrounding(ic, TypingShadow.TAIL_CHARS, 64)
        if (hasSelection || snap.hasSelection) {
            if (snap.hasSelection) hasSelection = true
            cursorWordContext = null
            clearActiveSuggestions(clearNextWords = true)
            currentFieldLooksEmpty = false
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
        scrub: ScrubTarget? = null,
    ) {
        refreshJob?.cancel()
        refreshJob = null
        inputGeneration++
        forgetLastWord()
        val ic = currentInputConnection ?: return
        invalidateLocalTypingState()

        // What the keyboard knows of the typing follows the text: so many characters around the caret are gone, or none.
        fun deleted(edit: TextEditPlanner.ReplacementOutcome?, before: Int, after: Int) {
            val applied = edit == TextEditPlanner.ReplacementOutcome.APPLIED
            applyTapSurvival(tapSurvivalTracker.onWordDeletedIfApplied(applied))
            emitLiteralChoiceOutcomes(literalChoiceTracker.onWordDeleted(applied))
            if (applied) {
                literalQwertySession.onBackspace(activeWordNowEmpty = true)
                typing.deletedAround(before, after)
            } else {
                typing.caretMoved()
            }
        }

        val live = InputBufferBorder(ic, currentPackageName).snapshot()
        if (scrub != null && (ic !== scrub.ic || !scrub.session.matches(scrub.original, live))) {
            showTransientNotice("Delete skipped · field changed")
            return scheduleSuggestionRefresh(delayMs = 0L)
        }
        if (live != null) {
            val currentText = live.text
            val anchor = live.start
            val caret = live.end
            val (delStart, delEnd) = if (anchor != caret) {
                live.low to live.high
            } else {
                val (before, after) = mode.lengths(currentText.substring(0, caret), currentText.substring(caret))
                (caret - before) to (caret + after)
            }
            if (delStart == delEnd) {
                deleted(edit = null, 0, 0)
                return scheduleSuggestionRefresh(delayMs = 0L)
            }
            val deletedSlice = currentText.substring(delStart, delEnd)
            val plan = TextEditPlanner.planReplacement(
                currentText = currentText,
                caretStart = scrub?.original?.start ?: anchor,
                caretEnd = scrub?.original?.end ?: caret,
                start = delStart,
                end = delEnd,
                expectedOriginal = deletedSlice,
                replacement = "",
                baseOffset = live.offset,
            ) ?: run {
                deleted(edit = null, 0, 0)
                return scheduleSuggestionRefresh(delayMs = 0L)
            }
            val edit = replacePlannedVerified(ic, plan)
            deleted(edit, before = caret - delStart, after = delEnd - caret)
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
                return scheduleSuggestionRefresh(delayMs = 0L)
            }
        } else {
            if (hasSelection || !runCatching { ic.getSelectedText(0) }.getOrNull().isNullOrEmpty()) {
                // An app that does not tell where its text is selected: the selection goes as with Backspace.
                hasSelection = true
                handleDelete(ic, tapMetrics = tapMetrics)
                return
            }
            val readLen = Deletion.SIGN_WINDOW
            val readBefore = runCatching { ic.getTextBeforeCursor(readLen, 0)?.toString() }.getOrNull()
            val before = readBefore.orEmpty()
            val after = runCatching { ic.getTextAfterCursor(64, 0)?.toString() }.getOrNull().orEmpty()
            val (beforeLen, afterLen) = mode.lengths(before, after)
            if (beforeLen == 0 && afterLen == 0) {
                deleted(edit = null, 0, 0)
                return scheduleSuggestionRefresh(delayMs = 0L)
            }

            captureWaypointIfNeeded(ic, EditActivity.IDLE, force = true, reason = "word_delete")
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
                    precedingIsFieldStart = readBefore != null && before.length < readLen,
                ),
            )
            deleted(edit, before = beforeLen, after = afterLen)
            if (edit.editorAccepted) {
                currentWordSeq++
                noteFieldMutated(EditActivity.IDLE, mutated = true)
            }
            val deletedSlice = before.takeLast(beforeLen) + after.take(afterLen)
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
        }

        refreshCursorAndSuggestions(ic)
        renderUi()
        maybeAutoShift()
        scheduleAnalyze(delayMs = 120L)
    }

    /** Offers what may follow [word], if the field shows it with a space behind it. */
    private fun offerNextWords(word: String?, stands: Boolean) {
        nextWordPredictions = if (stands) {
            SwipeEngineHolder.suggesterOrNull()?.predictNextWords(word?.substringAfterLast(' '), 3).orEmpty()
        } else {
            emptyList()
        }
    }

    private fun clearActiveSuggestions(clearNextWords: Boolean = false) {
        typing.shown = null
        activeSuggestionBinding = null
        activeCrossSpaceMerge = null
        updateContinuationAdvice(null)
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
        forgetLastWord()
        clearActiveSuggestions(clearNextWords = true)
        currentFieldLooksEmpty = true
        typing.caretMoved()
        latestAnalysis = null
        latestBackwardFix = null
        pendingRetroCollision = null
        pendingRetrospectiveCheck = null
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

    /**
     * Whether [mark] ends the word before the caret, which is then worked out. Where keys carry several letters every mark
     * does that cannot belong to a word: letters in front of it may only name keys. A saved form can go on with it (`w/o`).
     */
    private fun endsWord(ic: InputConnection, mark: Char): Boolean {
        if (mark in AUTO_CORRECT_PUNCTUATION) return true
        if (!board.hasMergedKeys || TapWordSuggester.continuesWord(mark)) return false
        val forms = latestPersonalKnowledge.formIndex
        val knowsText = localTypingSynced && !hasSelection && localShadow.isSettled(forms)
        // Directly in front of another word the letters typed are one of their own, and the end of the word finds that.
        val letters = if (knowsText) localShadow.activeWord(forms) else wordAtCaret(ic, forms)?.let { it.word.take(it.charsBeforeCursor) }
        return !letters.isNullOrEmpty() && forms.punctuatedProtectedForms().none { it.startsWith(letters + mark, ignoreCase = true) }
    }

    /**
     * Commits a mark that ends the word before it or takes the place of an automatic space, whether it was
     * tapped or picked from a popup, as [eventType] records it. False for any other text, which is still to go in.
     */
    private fun commitMark(
        ic: InputConnection,
        text: String,
        keyCode: Int,
        eventType: String,
        canonicalTap: SwipePoint?,
        tapMetrics: KeyboardView.KeyTapMetrics?,
    ): Boolean {
        if (tryCommitPunctuationWithAutoSpaceRetract(ic, text, keyCode, eventType, canonicalTap, tapMetrics)) return true
        clearAutoInsertedSpace()
        if (text.length != 1 || !endsWord(ic, text[0])) return false
        shiftState.onCharacterCommitted()
        handleBoundaryCommit(ic, WordEnd.Typed(text), canonicalTap, tapMetrics, eventType)
        return true
    }

    private fun tryCommitPunctuationWithAutoSpaceRetract(
        ic: InputConnection,
        text: String,
        keyCode: Int,
        eventType: String,
        canonicalTap: SwipePoint?,
        tapMetrics: KeyboardView.KeyTapMetrics?,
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
        captureWaypointIfNeeded(ic, EditActivity.TYPING)
        forgetLastWord()
        clearActiveSuggestions(clearNextWords = true)
        typing.typed(text, canonicalTap)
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
        noteFieldMutated(EditActivity.TYPING, mutated = true)
        learnTextAfterEdit()
        recordKeyTelemetry(
            eventType = eventType,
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
        maybeAutoReturnFromSymbols(text, ' ')
        scheduleAnalyze(delayMs = BOUNDARY_ANALYZE_DEBOUNCE_MS)
        return true
    }

    private fun canComposeActiveWord(): Boolean =
        currentFieldPolicy.allowComposing

    /** After text was sent to the field, and [accepted] or not. */
    private fun onWritten(accepted: Boolean) {
        val hadUndo = editSession.hasUndo
        editSession.afterWrite(accepted, nowMs = SystemClock.uptimeMillis())
        if (hadUndo != editSession.hasUndo) renderUtilityBar()
        if (!accepted) return
        currentFieldLooksEmpty = false
        // It took the place of what was selected, whenever the app reports that.
        hasSelection = false
    }

    /** As [onWritten], where the row still offers to take the last change back. */
    private fun onTextPutIn(accepted: Boolean) {
        onWritten(accepted)
        val shown = lastSwipeState != null || lastRevertedAutoCorrect != null || lastAutoCorrectState?.offersOriginal == true
        forgetLastWord()
        if (shown) renderStrip()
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
        captureWaypointIfNeeded(ic, EditActivity.IDLE, force = true, reason = "clip_paste")
        typing.putIn(clip.content)
        finishLiteralQwerty(literalQwertySession.exit("cancel"))
        invalidateLocalTypingState()
        composingWord.finish(ic)
        if (commitTextWithUndoClear(ic, clip.content)) recordInsertedText()
        editSession.onCaretMoved()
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
        keyboardView?.setShiftMode(shiftState.mode, manuallyShifted = shiftState.isManuallyShifted)
    }

    private fun invalidateLocalTypingState() {
        if (localTypingSynced) lastKnownText = localShadow.snapshot
        localTypingSynced = false
        localShadow.clear()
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

    /** The word before [word] in the text before it, [word], and the one word they spell without the Space between them. */
    private fun crossSpaceMerge(suggester: TapWordSuggester, textBefore: String, word: String): Triple<String, String, String>? {
        if (!textBefore.endsWith(' ')) return null
        val previous = textBefore.dropLast(1).takeLastWhile { it in 'a'..'z' || it in 'A'..'Z' }
        return suggester.suggestCrossSpaceMerge(previous, word)?.let { Triple(previous, word, it) }
    }

    /**
     * Zero-IPC local suggestion scoring for continuous forward typing using the shadow word buffer.
     * Runs scoring strictly on [Dispatchers.Default].
     */
    private fun scheduleLocalSuggestionRefresh(delayMs: Long = LOCAL_SUGGEST_DEBOUNCE_MS) {
        val formIndex = latestPersonalKnowledge.formIndex
        // A form saved since the last letter may begin before the text kept.
        if (!localShadow.isSettled(formIndex)) {
            invalidateLocalTypingState()
            scheduleSuggestionRefresh()
            return
        }
        refreshJob?.cancel()
        val gen = inputGeneration
        // The snapshots below are stale once the keyboard edits the field (a Writer rewrite, a paste).
        val editMark = fieldEdits.mark()
        val wordSnapshot = localShadow.activeWord(formIndex)
        val beforeSuffixSnapshot = localShadow.bindingBeforeSuffix(formIndex)
        val textBeforeSnapshot = localShadow.textBeforeActiveWord(formIndex)
        val caretSnapshot = if (expectedSelPos >= 0) expectedSelPos else null
        val question = wordSnapshot?.let { typing.question(it, textBeforeSnapshot, wordRules()) }
        val ctxSnapshot = cachedContextSnapshot
        val fieldDisabled = currentFieldDisabledReason != null
        val suggester = SwipeEngineHolder.suggesterOrNull()

        refreshJob = serviceScope.launch {
            if (delayMs > 0L) delay(delayMs)
            if (gen != inputGeneration || !fieldEdits.unchangedSince(editMark)) return@launch
            if (fieldDisabled || suggester == null || question == null) {
                clearActiveSuggestions()
                renderStrip()
                return@launch
            }
            val (nextDecision, nextMerge) = withContext(Dispatchers.Default) {
                val decided = suggester.decide(question, ctxSnapshot, includeRow = true)
                decided to crossSpaceMerge(suggester, textBeforeSnapshot, question.word)
            }
            if (gen != inputGeneration || !fieldEdits.unchangedSince(editMark)) return@launch
            offer(nextDecision, ActiveWordSlice(question.word), beforeSuffixSnapshot, caretSnapshot)
            activeCrossSpaceMerge = nextMerge
            nextWordPredictions = emptyList()
            currentFieldLooksEmpty = false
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
        snap.caret?.let { checkChangedLetters(snap.before + snap.after, offset = it - snap.before.length) }

        // A delayed Select All notification can arrive after Clear. Expire only an outlived top Clear.
        if (editSession.topEntry?.isFullFieldClear == true &&
            EditSession.clearOutlived(snap.available, snap.hasSelection, snap.before, snap.after)
        ) editSession.expireTopClear()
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
            maybeAutoShiftAsync()
            renderStrip()
            return
        }
        hasSelection = false

        val liveCaret = snap.caret ?: currentKnownCollapsedCaret()
        val suppressedSnapshot = suppressedReSuggest
        val ctxSnapshot = cachedContextSnapshot
        val fieldDisabled = currentFieldDisabledReason != null
        val suggester = SwipeEngineHolder.suggesterOrNull()
        val isGhostSnap = TextEditPlanner.isHostGhostPlaceholder(snap.before + snap.after, currentPackageName)
        val effectiveBefore = if (isGhostSnap) "" else TextEditPlanner.effectiveFieldText(snap.before, currentPackageName)
        val effectiveAfter = if (isGhostSnap) "" else TextEditPlanner.effectiveFieldText(snap.after, currentPackageName)
        val fieldEmpty = effectiveBefore.isEmpty() && effectiveAfter.isEmpty() && (liveCaret ?: 0) <= 0
        val afterBlocksWordEnd = effectiveAfter.firstOrNull()?.let(TapWordSuggester::continuesWord) == true
        val slice = typing.wordAt(effectiveBefore, effectiveAfter, latestPersonalKnowledge.formIndex)
        val textBefore = effectiveBefore.dropLast(slice?.charsBeforeCursor ?: 0)
        val question = slice?.let { typing.question(it, textBefore, wordRules()) }

        var nextCursorCtx: TextEditPlanner.CursorWordContext? = null
        var nextDecision: WordDecision? = null
        var nextPredictions: List<String> = emptyList()
        var nextMerge: Triple<String, String, String>? = null
        var wasSuppressed = false

        withContext(Dispatchers.Default) {
            nextCursorCtx = TextEditPlanner.findCursorWord(effectiveBefore, effectiveAfter)
            if (!fieldDisabled && suggester != null) {
                if (slice != null && question != null) {
                    if (suppressedSnapshot?.shouldSuppress(slice.word, slice.charsAfterCursor, liveCaret) == true) {
                        wasSuppressed = true
                    } else {
                        nextDecision = suggester.decide(question, ctxSnapshot, includeRow = true)
                        if (!afterBlocksWordEnd) nextMerge = crossSpaceMerge(suggester, textBefore, slice.word)
                    }
                } else {
                    nextPredictions = suggester.predictNextWords(SwipeTextHelper.extractPreviousWord(effectiveBefore), 3)
                }
            }
        }

        if (gen != inputGeneration || !fieldEdits.unchangedSince(editMark)) return
        forgetRevertedWordUnlessAt(effectiveBefore, effectiveAfter)
        val liveSuppressed = suppressedReSuggest
        val suppressNow = wasSuppressed ||
            (slice != null && nextDecision != null && liveSuppressed?.shouldSuppress(slice.word, slice.charsAfterCursor, liveCaret) == true)
        cursorWordContext = nextCursorCtx
        if (suppressNow) {
            clearActiveSuggestions(clearNextWords = true)
        } else {
            suppressedReSuggest = null
            if (slice != null && nextDecision != null) {
                val beforeSuffix = TextEditPlanner.ActiveSuggestionBinding.captureBeforeSuffix(effectiveBefore, slice.charsBeforeCursor)
                offer(nextDecision, slice, beforeSuffix, liveCaret)
            } else {
                clearActiveSuggestions()
            }
            activeCrossSpaceMerge = nextMerge
            nextWordPredictions = nextPredictions
        }
        currentFieldLooksEmpty = fieldEmpty

        // Sync local shadow buffer whenever cursor is not inside a word or identifier.
        val syncCaret = TextEditPlanner.syncCaret(snap.caret, expectedSelPos)
        if (!afterBlocksWordEnd && syncCaret != null) {
            localShadow.syncFrom(effectiveBefore)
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

    /** The answer to what was just done, at once. */
    private fun showTransientNotice(message: String) {
        if (toastWithoutRow(message)) return
        noticeLine.answer(message)
        timeNotice()
        renderStrip()
    }

    /** What nobody asked for: it waits for its turn, and for the keyboard to be in view. */
    private fun reportNotice(message: String) {
        if (toastWithoutRow(message)) return
        noticeLine.report(message)
        showDueReport()
    }

    /** Notices stand on the voice deck when it is open, else beside the suggestions; without either row they are toasts. */
    private fun toastWithoutRow(message: String): Boolean {
        val rowless = !prefsStore.showSuggestionRow && voiceDeckMode() != VoiceDeckMode.DECK
        if (rowless) android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
        return rowless
    }

    private fun showDueReport() {
        if (isInputViewShown && noticeLine.shown == null && !noticeLine.isIdle) nextNotice()
    }

    private fun nextNotice() {
        noticeLine.next()
        timeNotice()
        renderStrip()
    }

    /** Gives the notice its time, after which the next one follows. */
    private fun timeNotice() {
        transientNoticeJob?.cancel()
        transientNoticeJob = if (noticeLine.isIdle) {
            null
        } else {
            serviceScope.launch {
                delay(TRANSIENT_NOTICE_MS)
                nextNotice()
            }
        }
    }

    /** Something new begins in its place. */
    private fun takeNoticeAway() {
        noticeLine.takeAway()
        timeNotice()
    }

    /** Another field, or a hidden keyboard: what is due comes with the next showing. */
    private fun endNotices() {
        noticeLine.takeAway()
        transientNoticeJob?.cancel()
        transientNoticeJob = null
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
        feedbackLatency.onInput(SystemClock.uptimeMillis())
        composingWord.finish(currentInputConnection)
        advanceWordBoundary()
        editSession.onCaretMoved()
        forgetLastWord()
        clearAutoInsertedSpace()
        clearActiveSuggestions()
        typing.caretMoved()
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
            checkChangedLetters(rawText, extracted.startOffset)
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
            noticePrivateText(text)
            val caret = if (extracted.selectionStart == extracted.selectionEnd) {
                extracted.selectionStart.coerceIn(0, text.length)
            } else {
                null
            }
            val formIndex = latestPersonalKnowledge.formIndex
            val shadowDiverged = if (localTypingSynced && caret != null && localShadow.isSettled(formIndex)) {
                localShadow.activeWord(formIndex) != TapWordSuggester.extractActiveWord(text.substring(0, caret), text.substring(caret), formIndex)?.word
            } else {
                null
            }
            if (caret != null) compareWithField(textBefore = text.substring(0, caret))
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
                    withheld = isContentWithheld(),
                )
                val swap = if (imeCheck.backwardFix.found) null else resolveRetrospectiveSwapBackwardFix(text, backwardCaret)
                if (genAtStart != inputGeneration || !fieldEdits.unchangedSince(editMark)) return@launch
                latestAnalysis = imeCheck.analysis
                latestBackwardFix = swap ?: imeCheck.backwardFix
                lastAnalyzedText = text
                lastAnalyzedBaseOffset = extracted.startOffset
                lastAnalyzedCaret = caret
                lastAnalyzedProfile = profileSnapshot
                lastAnalyzedWithCaps = includeCaps
                if (text.isNotBlank() && shouldRecordTelemetry()) {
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
     * The field was read with [textBefore] the caret after a pause. That tells whether the text kept for typing on is what
     * stands there, also in an app that reports no caret or takes only a part of what is typed.
     */
    private fun compareWithField(textBefore: String) {
        if (!localTypingSynced) return
        if (localShadow.endsText(textBefore)) return pendingExpectedSelections.onSeen()
        invalidateLocalTypingState()
        scheduleSuggestionRefresh(delayMs = 0L)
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
                deletedOk = !expect.deletes || ic.deleteSurroundingText(expect.deletedBefore.length, expect.deletedAfter.length)
                committedOk = deletedOk && expect.pieces.all { ic.commitText(it, 1) }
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
        learnTextAfterEdit()
        return outcome
    }

    /**
     * Has the field read where an edit has left unknown what stands there. The app's report of the caret would do that as well,
     * but there is none when the caret stands where it stood: behind a word that is as long, with its Space, as the letters
     * it took the place of, and behind a capital.
     */
    private fun learnTextAfterEdit() {
        if (!localTypingSynced) scheduleSuggestionRefresh()
    }

    /** [commitPlannedReplacement], judged by what the field shows afterwards. */
    private fun replacePlannedVerified(
        ic: InputConnection,
        plan: TextEditPlanner.PlannedReplacement,
    ): TextEditPlanner.ReplacementOutcome {
        val before = InputBufferBorder(ic, currentPackageName).snapshot()
        if (currentInputConnection !== ic || before == null ||
            before.offset != plan.undoRecord.baseOffset || before.text != plan.undoRecord.textBefore
        ) {
            invalidateLocalTypingState()
            showTransientNotice("Edit skipped · field changed")
            return TextEditPlanner.ReplacementOutcome.MISMATCH
        }
        val committed = commitPlannedReplacement(ic, plan.undoRecord.baseOffset, plan)
        val after = InputBufferBorder(ic, currentPackageName).snapshot()
        val outcome = TextEditPlanner.classifyPlannedReadback(
            committedOk = committed,
            plan = plan,
            readText = after?.text,
            readOffset = after?.offset ?: 0,
        )
        if (outcome != TextEditPlanner.ReplacementOutcome.APPLIED) {
            Log.w(TAG, "PLANNED_REPLACEMENT_NOT_VERIFIED outcome=${outcome.name}")
        } else if (plan.replacement.isNotEmpty()) {
            typing.becomes(plan.undoRecord.wordsTakenOut, plan.undoRecord.wordsPutIn)
        }
        if (outcome == TextEditPlanner.ReplacementOutcome.MISMATCH) onUnexpectedText()
        if (outcome.leftTheText) {
            // The app may have taken the selection only, and the next key would replace what it marks.
            val (start, end) = plan.selectionBefore
            if (ic.setSelection(start, end)) expectOwnSelection(start, end)
        }
        learnTextAfterEdit()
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

    /** Says so where [text], which the field shows from [offset] on, is not what the letters changed while typing should have left. */
    private fun checkChangedLetters(text: String, offset: Int) {
        val (word, caret) = changedLetters?.takeIf { fieldEdits.unchangedSince(it.mark) } ?: return
        changedLetters = null
        val start = caret - offset - word.length
        if (start < 0 || start + word.length > text.length || text.regionMatches(start, word, 0, word.length, ignoreCase = true)) return
        leavesLetters = true
        onUnexpectedText()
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
        forgetLastWord()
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
            composingWord.resetLocalOnly()
            applied = InputBufferBorder(ic, currentPackageName).replace(
                baseOffset + plan.selectStart, baseOffset + plan.selectEnd, plan.replacement,
            )
            if (applied) {
                restored = ic.setSelection(baseOffset + plan.newCaretStart, baseOffset + plan.newCaretEnd)
            }
        } finally {
            ic.endBatchEdit()
        }
        if (applied) {
            if (plan.replacement.isNotEmpty()) typing.rewritten(plan.undoRecord.wordsPutIn)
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
                slideTypingEnabled = prefsStore.slideTypingEnabled,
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
        val wordRow = typing.row
        val matchingPhrases = if (curWord != null && savedPhrases.isNotEmpty()) {
            val low = curWord.lowercase(Locale.US)
            savedPhrases.filter { it.shortcut.isNotEmpty() && it.shortcut == low }
        } else {
            emptyList()
        }
        val allowPrivateSnippets = currentFieldPolicy.allowPrivateSnippets && !currentFieldSawSensitivePaste
        // A shorthand that Space writes out stands among the words already.
        val matchingSnippets = if (curWord != null) {
            latestPersonalKnowledge.matchSnippets(
                curWord,
                allowPrivate = allowPrivateSnippets,
                limit = 2,
                profile = currentProfile,
            ).filterNot { snippet -> wordRow != null && snippet.expansion in wordRow.words }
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
            showSpellButton = !currentFieldIsPassword && activeTrainerSpec == null && (chosenLayoutHasMergedKeys || literalQwertySession.isBoardActive),
            spellModeActive = literalQwertySession.isBoardActive,
            transientNotice = noticeLine.shown,
            voiceSession = shownVoiceSession(),
            hasLastDictation = voiceSession.isActive && voiceDraftStore.past.isNotEmpty(),
            swipeAlternatives = lastSwipeState?.alternatives.orEmpty(),
            activeWord = curWord,
            wordRow = wordRow,
            suggestionGeneration = activeSuggestionBinding?.generation ?: inputGeneration,
            nextWordPredictions = nextWordPredictions,
            originalWord = lastAutoCorrectState?.takeIf { it.offersOriginal }?.originalWord,
            // Drills measure the layout and store what they typed, so they offer no personal shortcuts.
            matchingPhrases = if (activeTrainerSpec == null) matchingPhrases else emptyList(),
            matchingSnippets = if (activeTrainerSpec == null) matchingSnippets else emptyList(),
            crossSpaceMerge = activeCrossSpaceMerge,
            selectedWordForSynonyms = selectedSynWord,
            pendingWriterDraftWords = pendingDraftWords,
            revertedAutoCorrect = lastRevertedAutoCorrect?.let { it.word to it.correction },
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
    private fun wordBeforeCaret(ic: InputConnection, formIndex: PersonalFormIndex): String? =
        wordAtCaret(ic, formIndex)?.takeUnless { it.isMidWord }?.word

    private fun wordAtCaret(ic: InputConnection, formIndex: PersonalFormIndex): ActiveWordSlice? {
        val snap = readSurrounding(ic, 64, 16)
        return if (snap.hasSelection) null else TapWordSuggester.extractActiveWord(snap.before, snap.after, formIndex)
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
        // The row follows each letter at once. What the next letter overtakes is dropped.
        private const val LOCAL_SUGGEST_DEBOUNCE_MS = 0L
        /** From here on Android counts a screen as wider than that of a phone held upright. */
        private const val WIDE_SCREEN_DP = 600
        private const val REFRESH_DEBOUNCE_MS = 60L
        private const val DELETE_REFRESH_DEBOUNCE_MS = 55L
        private const val TRANSIENT_NOTICE_MS = 2500L
        private const val WRITER_RETURN_SETTLE_MS = 350L
        private const val WRITER_WHOLE_FIELD_UNREADABLE = "Could not read the whole field for McPhee Writer"
        private const val WRITER_DRAFT_KEPT = "Writer draft kept: not in the field yet"
        private const val SWIPE_SELECTION_GRACE_MS = 600L
        private const val AUTO_SPACE_SELECTION_GRACE_MS = 1200L
        private const val TOUCH_CALIBRATION_REFRESH_MS = 60_000L
        // Physical phone width reaches ~15 words on the Backspace ruler; 512 UTF-16 units covers ~80+ words over Binder.
        private const val RETROSPECTIVE_COLLISION_MARGIN_BITS = 1.5f
        private val SENTENCE_END_CHARS = charArrayOf('.', '!', '?', '\n')
        private val SENTENCE_PUNCT = charArrayOf('.', '!', '?')
        private val AUTO_CORRECT_PUNCTUATION = hashSetOf('.', ',', '!', '?', ';', ':')
    }
}
