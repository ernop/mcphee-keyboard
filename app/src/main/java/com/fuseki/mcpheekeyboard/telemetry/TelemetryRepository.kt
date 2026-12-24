package com.fuseki.mcpheekeyboard.telemetry

import android.content.Context
import android.os.Looper
import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.knowledge.TypedCounts
import com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeLogger
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/** A finished snapshot export: its status, and the only open stream to its (already unnamed) bytes. */
class SnapshotTransfer(val result: SnapshotExportResult, val bytes: FileInputStream) : java.io.Closeable {
    override fun close() = bytes.close()
}

/**
 * Single-writer async facade around [TelemetryStore] preserving strict per-session event ordering
 * via monotonic session tokens without blocking IME key dispatch threads.
 */
class TelemetryRepository private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val store = TelemetryStore(appContext)
    private val logger = AndroidMcPheeLogger()
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mcphee-telemetry").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    private val sessionTokenSeq = AtomicLong(0L)

    // Owned strictly on [executor] so session open -> event -> close order is race-free.
    private var activeSessionId: Long = -1L
    private var activeSessionToken: Long = 0L
    private var lastOpenImpressionId: Long = -1L
    private var lastOpenImpressionRenderedMonoMs: Long = 0L

    fun beginSession(
        startedAtMs: Long,
        appPackage: String?,
        fieldId: Int,
        inputType: Int,
        profile: String,
        versionCode: Int,
        gitRef: String,
        heightPreset: String,
        qwertyDesign: String? = null,
        touchAdaptMode: String? = null,
        numberRow: Boolean? = null,
        slideEnabled: Boolean? = null,
        autoCorrectEnabled: Boolean? = null,
        autoCapEnabled: Boolean? = null,
        kbWidthPx: Int? = null,
        kbHeightPx: Int? = null,
        orientation: String? = null,
        messageId: String? = null,
        hapticsEnabled: Boolean? = null,
        calibrationReady: Boolean? = null,
        calibrationSamples: Int? = null,
        pitchDeg: Float? = null,
        rollDeg: Float? = null,
        rotationDeg: Int? = null,
        openReason: String? = null,
        sessionOrigin: String = TelemetryStore.SESSION_ORIGIN_ORGANIC,
        trainingRunId: String? = null,
    ): Long {
        val token = sessionTokenSeq.incrementAndGet()
        executor.execute {
            runCatching {
                if (activeSessionId > 0L) {
                    store.endSession(activeSessionId, startedAtMs, null, null, closeReason = "superseded")
                    activeSessionId = -1L
                    activeSessionToken = 0L
                    lastOpenImpressionId = -1L
                }
                activeSessionId = store.startSession(
                    startedAtMs = startedAtMs,
                    appPackage = appPackage,
                    fieldId = fieldId,
                    inputType = inputType,
                    profile = profile,
                    versionCode = versionCode,
                    gitRef = gitRef,
                    heightPreset = heightPreset,
                    qwertyDesign = qwertyDesign,
                    touchAdaptMode = touchAdaptMode,
                    numberRow = numberRow,
                    slideEnabled = slideEnabled,
                    autoCorrectEnabled = autoCorrectEnabled,
                    autoCapEnabled = autoCapEnabled,
                    kbWidthPx = kbWidthPx,
                    kbHeightPx = kbHeightPx,
                    orientation = orientation,
                    messageId = messageId,
                    hapticsEnabled = hapticsEnabled,
                    calibrationReady = calibrationReady,
                    calibrationSamples = calibrationSamples,
                    pitchDeg = pitchDeg,
                    rollDeg = rollDeg,
                    rotationDeg = rotationDeg,
                    openReason = openReason,
                    sessionOrigin = sessionOrigin,
                    trainingRunId = trainingRunId,
                )
                activeSessionToken = token
            }.onFailure { err ->
                logger.error("TELEMETRY_SESSION_START_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
        return token
    }

    fun finishSession(
        sessionToken: Long,
        endedAtMs: Long,
        finalText: String?,
        finalIssueCount: Int?,
        closeReason: String? = null,
        endMonoMs: Long? = null,
    ) {
        if (sessionToken <= 0L) return
        executor.execute {
            runCatching {
                if (sessionToken != activeSessionToken || activeSessionId <= 0L) return@runCatching
                if (lastOpenImpressionId > 0L && endMonoMs != null) {
                    store.updateFeedbackImpressionOutcome(
                        impressionId = lastOpenImpressionId,
                        dwellMs = (endMonoMs - lastOpenImpressionRenderedMonoMs).coerceAtLeast(0L),
                        outcome = "dismissed",
                    )
                    lastOpenImpressionId = -1L
                }
                store.endSession(activeSessionId, endedAtMs, finalText, finalIssueCount, closeReason = closeReason)
                activeSessionId = -1L
                activeSessionToken = 0L
            }.onFailure { err ->
                logger.error("TELEMETRY_SESSION_END_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun recordKeyEvent(
        sessionToken: Long,
        tsMs: Long,
        eventMonoMs: Long,
        eventType: String,
        keyCode: Int,
        keyLabel: String?,
        canonicalTap: SwipePoint? = null,
        shiftMode: String? = null,
        layout: String? = null,
        activeWordBefore: String? = null,
        prevWord: String? = null,
        suggestions: List<String> = emptyList(),
        swipePoints: List<SwipePoint>? = null,
        swipePointTimesMs: List<Long>? = null,
        downTsMs: Long? = null,
        upTsMs: Long? = null,
        durationMs: Long? = null,
        downX: Float? = null,
        downY: Float? = null,
        upX: Float? = null,
        upY: Float? = null,
        qwertyDesign: String? = null,
        heightPreset: String? = null,
        touchAdaptMode: String? = null,
        numberRow: Boolean? = null,
        keyRow: Int? = null,
        keyCol: Int? = null,
        keyCenterX: Float? = null,
        keyCenterY: Float? = null,
        keyWidthPx: Float? = null,
        keyHeightPx: Float? = null,
        mergedChars: String? = null,
        kbWidthPx: Int? = null,
        kbHeightPx: Int? = null,
        wordSeq: Int? = null,
        operationId: String? = null,
        survived: Int? = null,
        gestureId: String? = null,
        pointerId: Int? = null,
        repeatIndex: Int? = null,
        rolloverRelease: Boolean? = null,
        touchAngleRad: Float? = null,
        touchMajorPx: Float? = null,
        touchMinorPx: Float? = null,
        touchPressure: Float? = null,
        pitchDeg: Float? = null,
        rollDeg: Float? = null,
        rotationDeg: Int? = null,
        adaptedActive: Boolean? = null,
        layerBefore: String? = null,
        tapToken: Int? = null,
        cancelReason: String? = null,
        cancelTargetCode: Int? = null,
        geometryId: String?,
        keyChanged: Boolean?,
    ) {
        if (sessionToken <= 0L) return
        val suggSnap = if (suggestions.isEmpty()) emptyList() else ArrayList(suggestions)
        val swipeSnap = if (swipePoints.isNullOrEmpty()) null else ArrayList(swipePoints)
        val swipeTimesSnap = if (swipePointTimesMs.isNullOrEmpty()) null else ArrayList(swipePointTimesMs)
        executor.execute {
            runCatching {
                val sid = activeSessionId
                if (sid <= 0L || sessionToken != activeSessionToken) {
                    logger.error("TELEMETRY_DROPPED_SESSION_MISMATCH type=$eventType")
                    return@runCatching
                }
                val suggJson = encodeStringArrayOrNull(suggSnap)
                val swipeJson = encodeSwipePointsOrNull(swipeSnap, swipeTimesSnap)
                store.insertKeyEvent(
                    sessionId = sid,
                    tsMs = tsMs,
                    eventType = eventType,
                    keyCode = keyCode,
                    keyLabel = keyLabel,
                    canonicalX = canonicalTap?.x,
                    canonicalY = canonicalTap?.y,
                    shiftMode = shiftMode,
                    layout = layout,
                    activeWordBefore = activeWordBefore,
                    prevWord = prevWord,
                    suggestionsJson = suggJson,
                    swipePointsJson = swipeJson,
                    downTsMs = downTsMs,
                    upTsMs = upTsMs,
                    durationMs = durationMs,
                    downX = downX,
                    downY = downY,
                    upX = upX,
                    upY = upY,
                    qwertyDesign = qwertyDesign,
                    heightPreset = heightPreset,
                    touchAdaptMode = touchAdaptMode,
                    numberRow = numberRow,
                    keyRow = keyRow,
                    keyCol = keyCol,
                    keyCenterX = keyCenterX,
                    keyCenterY = keyCenterY,
                    keyWidthPx = keyWidthPx,
                    keyHeightPx = keyHeightPx,
                    mergedChars = mergedChars,
                    kbWidthPx = kbWidthPx,
                    kbHeightPx = kbHeightPx,
                    wordSeq = wordSeq,
                    operationId = operationId,
                    survived = survived,
                    eventMonoMs = eventMonoMs,
                    gestureId = gestureId,
                    pointerId = pointerId,
                    repeatIndex = repeatIndex,
                    rolloverRelease = rolloverRelease,
                    touchAngleRad = touchAngleRad,
                    touchMajorPx = touchMajorPx,
                    touchMinorPx = touchMinorPx,
                    touchPressure = touchPressure,
                    pitchDeg = pitchDeg,
                    rollDeg = rollDeg,
                    rotationDeg = rotationDeg,
                    adaptedActive = adaptedActive,
                    layerBefore = layerBefore,
                    tapToken = tapToken,
                    cancelReason = cancelReason,
                    cancelTargetCode = cancelTargetCode,
                    geometryId = geometryId,
                    keyChanged = keyChanged,
                )
            }.onFailure { err ->
                logger.error("TELEMETRY_KEY_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun markTapTokensOutcome(sessionToken: Long, tapTokens: List<Int>, survived: Boolean) {
        if (sessionToken <= 0L || tapTokens.isEmpty()) return
        val snap = ArrayList(tapTokens)
        executor.execute {
            runCatching {
                val sid = activeSessionId
                if (sid > 0L && sessionToken == activeSessionToken) {
                    store.markTapTokensOutcome(sid, snap, survived)
                }
            }.onFailure { err ->
                logger.error("TELEMETRY_TAP_OUTCOME_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun recordCorrectionEvent(
        sessionToken: Long,
        tsMs: Long,
        eventMonoMs: Long,
        messageId: String?,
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
        modality: String = "android_ime",
        outcome: String = "applied",
        errorCode: String? = null,
        qwertyDesign: String? = null,
        heightPreset: String? = null,
        touchAdaptMode: String? = null,
        numberRow: Boolean? = null,
    ) {
        if (sessionToken <= 0L) return
        val offeredSnap = if (offered.isEmpty()) emptyList() else ArrayList(offered)
        val trimmedBefore = contextBefore?.takeLast(MAX_CONTEXT_CHARS)
        val trimmedAfter = contextAfter?.take(MAX_CONTEXT_CHARS)
        executor.execute {
            runCatching {
                val sid = activeSessionId
                if (sid <= 0L || sessionToken != activeSessionToken) {
                    logger.error("TELEMETRY_DROPPED_SESSION_MISMATCH kind=$kind")
                    return@runCatching
                }
                val offeredJson = encodeStringArrayOrNull(offeredSnap)
                store.insertCorrectionEvent(
                    sessionId = sid,
                    tsMs = tsMs,
                    kind = kind,
                    beforeWord = beforeWord,
                    afterWord = afterWord,
                    contextBefore = trimmedBefore,
                    contextAfter = trimmedAfter,
                    offeredJson = offeredJson,
                    chosenRank = chosenRank,
                    latencyMs = latencyMs,
                    operationId = operationId,
                    targetOperationId = targetOperationId,
                    modality = modality,
                    outcome = outcome,
                    errorCode = errorCode,
                    qwertyDesign = qwertyDesign,
                    heightPreset = heightPreset,
                    touchAdaptMode = touchAdaptMode,
                    numberRow = numberRow,
                    eventMonoMs = eventMonoMs,
                    messageId = messageId,
                )
            }.onFailure { err ->
                logger.error("TELEMETRY_CORR_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun recordUiEvent(
        sessionToken: Long?,
        tsMs: Long,
        eventMonoMs: Long,
        messageId: String?,
        controlId: String,
        action: String,
        drawerMode: String? = null,
        proseSummary: String? = null,
        settingSummary: String? = null,
        issueCount: Int? = null,
        activeWord: String? = null,
        outcome: String = "applied",
        errorCode: String? = null,
        operationId: String? = null,
        targetOperationId: String? = null,
        qwertyDesign: String? = null,
    ) {
        require(proseSummary == null || settingSummary == null) { "UI event takes one summary kind" }
        executor.execute {
            runCatching {
                val res = resolveUiEventSession(sessionToken, activeSessionToken, activeSessionId)
                if (res == UiEventSessionResolution.RejectedStale) {
                    logger.error("TELEMETRY_DROPPED_STALE_UI_EVENT control=$controlId action=$action")
                    return@runCatching
                }
                val fields = fenceUiEventFields(
                    resolution = res,
                    messageId = messageId,
                    proseSummary = proseSummary,
                    settingSummary = settingSummary,
                    activeWord = activeWord,
                )
                store.insertUiEvent(
                    sessionId = fields.sessionId,
                    tsMs = tsMs,
                    controlId = controlId,
                    action = action,
                    drawerMode = drawerMode,
                    shownSummary = fields.summary?.take(MAX_SHOWN_SUMMARY_CHARS),
                    issueCount = issueCount,
                    activeWord = fields.activeWord?.take(MAX_ACTIVE_WORD_CHARS),
                    outcome = outcome,
                    errorCode = errorCode,
                    operationId = operationId,
                    targetOperationId = targetOperationId,
                    qwertyDesign = qwertyDesign,
                    eventMonoMs = eventMonoMs,
                    messageId = fields.messageId,
                )
            }.onFailure { err ->
                logger.error("TELEMETRY_UI_EVENT_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    /** Holds no field content, so a dictation that ends with no session open is kept without one. */
    fun recordVoiceDictation(sessionToken: Long?, dictation: VoiceDictationRecord) {
        executor.execute {
            runCatching {
                val session = resolveUiEventSession(sessionToken, activeSessionToken, activeSessionId)
                store.insertVoiceDictation((session as? UiEventSessionResolution.Active)?.sessionId, dictation)
            }.onFailure { err ->
                logger.error("TELEMETRY_VOICE_DICTATION_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun recordDraftCommit(
        sessionToken: Long,
        tsMs: Long,
        appPackage: String?,
        trigger: String,
        text: String,
        issueCount: Int?,
        messageId: String,
        outcome: String?,
    ) {
        if (sessionToken <= 0L) return
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val wordCount = trimmed.split(WHITESPACE_RE).count { it.isNotEmpty() }
        executor.execute {
            runCatching {
                val sid = activeSessionId
                if (sid <= 0L || sessionToken != activeSessionToken) {
                    logger.error("TELEMETRY_DROPPED_SESSION_MISMATCH trigger=$trigger")
                    return@runCatching
                }
                store.insertDraftCommit(
                    sessionId = sid,
                    tsMs = tsMs,
                    appPackage = appPackage,
                    trigger = trigger,
                    text = trimmed.take(MAX_DRAFT_COMMIT_CHARS),
                    wordCount = wordCount,
                    issueCount = issueCount,
                    messageId = messageId,
                    outcome = outcome,
                )
            }.onFailure { err ->
                logger.error("TELEMETRY_DRAFT_COMMIT_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun recordFeedbackImpression(
        sessionToken: Long,
        messageId: String?,
        tsMs: Long,
        inputGeneration: Long,
        triggerMonoMs: Long?,
        computedMonoMs: Long?,
        renderedMonoMs: Long,
        qwertyDesign: String?,
        activeWord: String?,
        visibleLowerChips: List<String>,
        allLowerChips: List<String>,
        visibleUpperChips: List<String>,
        issueCount: Int,
        lowerViewportPx: Int,
    ) {
        if (sessionToken <= 0L) return
        val visLowSnap = ArrayList(visibleLowerChips)
        val allLowSnap = ArrayList(allLowerChips)
        val visUpSnap = ArrayList(visibleUpperChips)
        val computeMs = if (triggerMonoMs != null && computedMonoMs != null && computedMonoMs >= triggerMonoMs) {
            computedMonoMs - triggerMonoMs
        } else {
            null
        }
        val renderLatencyMs = if (triggerMonoMs != null && renderedMonoMs >= triggerMonoMs) {
            renderedMonoMs - triggerMonoMs
        } else {
            null
        }
        executor.execute {
            runCatching {
                val sid = activeSessionId
                if (sid <= 0L || sessionToken != activeSessionToken) return@runCatching
                if (lastOpenImpressionId > 0L) {
                    store.updateFeedbackImpressionOutcome(
                        impressionId = lastOpenImpressionId,
                        dwellMs = (renderedMonoMs - lastOpenImpressionRenderedMonoMs).coerceAtLeast(0L),
                        outcome = "superseded",
                    )
                }
                lastOpenImpressionId = store.insertFeedbackImpression(
                    sessionId = sid,
                    messageId = messageId,
                    tsMs = tsMs,
                    inputGeneration = inputGeneration,
                    triggerMonoMs = triggerMonoMs,
                    computedMonoMs = computedMonoMs,
                    renderedMonoMs = renderedMonoMs,
                    computeMs = computeMs,
                    renderLatencyMs = renderLatencyMs,
                    qwertyDesign = qwertyDesign,
                    activeWord = activeWord?.take(MAX_ACTIVE_WORD_CHARS),
                    visibleLowerJson = encodeStringArrayOrNull(visLowSnap),
                    allLowerJson = encodeStringArrayOrNull(allLowSnap),
                    visibleUpperJson = encodeStringArrayOrNull(visUpSnap),
                    issueCount = issueCount,
                    lowerViewportPx = lowerViewportPx,
                )
                lastOpenImpressionRenderedMonoMs = renderedMonoMs
            }.onFailure { err ->
                logger.error("TELEMETRY_IMPRESSION_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun resolveCurrentFeedbackImpression(
        sessionToken: Long,
        actionMonoMs: Long,
        outcome: String,
    ) {
        if (sessionToken <= 0L) return
        executor.execute {
            runCatching {
                if (sessionToken != activeSessionToken || lastOpenImpressionId <= 0L) return@runCatching
                store.updateFeedbackImpressionOutcome(
                    impressionId = lastOpenImpressionId,
                    dwellMs = (actionMonoMs - lastOpenImpressionRenderedMonoMs).coerceAtLeast(0L),
                    outcome = outcome,
                )
                lastOpenImpressionId = -1L
            }.onFailure { err ->
                logger.error("TELEMETRY_IMPRESSION_RESOLVE_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun recordMessageRevision(
        sessionToken: Long,
        messageId: String,
        tsMs: Long,
        eventMonoMs: Long,
        reason: String,
        caretStart: Int?,
        caretEnd: Int?,
        text: String,
        issueCount: Int?,
        shadowDiverged: Boolean?,
        qwertyDesign: String?,
    ) {
        if (sessionToken <= 0L || messageId.isBlank()) return
        val safeText = text.take(MAX_DRAFT_COMMIT_CHARS)
        executor.execute {
            runCatching {
                val sid = activeSessionId
                if (sid <= 0L || sessionToken != activeSessionToken) return@runCatching
                store.insertMessageRevision(
                    sessionId = sid,
                    messageId = messageId,
                    tsMs = tsMs,
                    eventMonoMs = eventMonoMs,
                    reason = reason,
                    caretStart = caretStart,
                    caretEnd = caretEnd,
                    text = safeText,
                    issueCount = issueCount,
                    shadowDiverged = shadowDiverged,
                    qwertyDesign = qwertyDesign,
                )
            }.onFailure { err ->
                logger.error("TELEMETRY_REVISION_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    /**
     * Drains all queued telemetry writes on the single-writer executor, writes a verified,
     * WAL-free snapshot for [requestId], opens it, and removes its name before returning: the
     * returned stream is the only way to its bytes, and closing it frees them.
     *
     * Snapshot files therefore have names only inside one executor task, so any file found in
     * `files/telemetry_snapshots/` when a task starts was left by a process that died mid-export
     * and is removed (and counted). No pull can still need it.
     *
     * Blocks the calling thread until the export finishes, with no deadline: the ADB caller owns
     * the wait and can cancel it.
     */
    fun openSnapshotForTransfer(requestId: String): SnapshotTransfer = runOnExecutorAndWait {
        val snapDir = File(appContext.filesDir, TelemetryStore.SNAPSHOT_DIR_NAME)
        val stale = snapDir.listFiles()?.sortedBy { it.name }.orEmpty()
        for (f in stale) {
            if (!f.delete()) error("Failed to remove stale telemetry snapshot file (${f.name})")
        }
        if (!snapDir.isDirectory && !snapDir.mkdirs()) error("Failed to create telemetry snapshot directory")
        val file = File(snapDir, TelemetryStore.snapshotFileNameForRequest(requestId))
        val (result, bytes) = try {
            store.exportConsistentSnapshot(file, requestId).let { it to FileInputStream(file) }
        } finally {
            // An open stream keeps the bytes readable once the name is gone. A file that cannot
            // be removed after a failed export is removed by the next export.
            file.delete()
        }
        if (file.exists()) {
            bytes.close()
            error("Failed to remove the telemetry snapshot name after opening it")
        }
        SnapshotTransfer(result.copy(staleFilesRemoved = stale.size), bytes)
    }

    private fun <T> runOnExecutorAndWait(block: () -> T): T {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Telemetry snapshot work must not run on the main thread" }
        val future = executor.submit(Callable { block() })
        try {
            return future.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    suspend fun getStats(): TelemetryStats = withContext(Dispatchers.IO) {
        try {
            store.getStats()
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            logger.error("TELEMETRY_STATS_FAILED err=${err.javaClass.simpleName}", err)
            throw err
        }
    }

    suspend fun loadLayoutTelemetryStats(): Map<String, LayoutTelemetryStats> = withContext(Dispatchers.IO) {
        try {
            store.queryLayoutTelemetryStats()
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            logger.error("TELEMETRY_LAYOUT_STATS_FAILED err=${err.javaClass.simpleName}", err)
            throw err
        }
    }

    suspend fun loadTouchCalibration(
        qwertyDesign: PrefsStore.QwertyDesign,
        heightPreset: String,
    ): TouchCalibration.Profile = withContext(Dispatchers.IO) {
        try {
            store.computeTouchCalibration(
                qwertyDesign = qwertyDesign,
                heightPreset = heightPreset,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            logger.error("TELEMETRY_CALIBRATION_FAILED err=${err.javaClass.simpleName}", err)
            throw err
        }
    }

    suspend fun loadPersonalTypingModel(
        isVerifiedWord: (String) -> Boolean,
        typedElsewhere: TypedCounts,
    ): PersonalTypingModel = withContext(Dispatchers.IO) {
        try {
            store.computePersonalTypingModel(isVerifiedWord, typedElsewhere)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            logger.error("TELEMETRY_PERSONAL_MODEL_FAILED err=${err.javaClass.simpleName}", err)
            throw err
        }
    }

    fun recordTrainingRun(run: TrainingRunRecord) {
        executor.execute {
            runCatching { store.upsertTrainingRun(run) }
                .onFailure { err -> logger.error("TELEMETRY_TRAINING_RUN_FAILED err=${err.javaClass.simpleName}", err) }
        }
    }

    fun recordTrainingResult(result: TrainingResultRecord) {
        executor.execute {
            runCatching { store.insertTrainingResult(result) }
                .onFailure { err -> logger.error("TELEMETRY_TRAINING_RESULT_FAILED err=${err.javaClass.simpleName}", err) }
        }
    }

    fun recordTrainingKeyStats(runId: String, stats: List<TrainingKeyStatRecord>) {
        executor.execute {
            runCatching { store.replaceTrainingKeyStats(runId, stats) }
                .onFailure { err -> logger.error("TELEMETRY_TRAINING_KEY_STATS_FAILED err=${err.javaClass.simpleName}", err) }
        }
    }

    suspend fun loadRecentTrainingRuns(geometryId: String? = null, limit: Int = 25): List<TrainingRunRecord> =
        withContext(Dispatchers.IO) {
            try {
                store.queryRecentTrainingRuns(geometryId = geometryId, limit = limit)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                logger.error("TELEMETRY_TRAINING_HISTORY_FAILED err=${err.javaClass.simpleName}", err)
                throw err
            }
        }

    private fun encodeStringArrayOrNull(items: List<String>): String? {
        if (items.isEmpty()) return null
        return buildJsonArray {
            for (item in items) {
                add(JsonPrimitive(item))
            }
        }.toString()
    }

    /**
     * Encodes the full swipe trajectory without artificial point truncation.
     * When per-sample monotonic offsets (`dt_ms` from gesture down) are available, emits
     * `[x, y, dt_ms]` tuples (backward-compatible with `[x, y]` readers checking `len >= 2`).
     */
    private fun encodeSwipePointsOrNull(
        points: List<SwipePoint>?,
        pointTimesMs: List<Long>?,
    ): String? {
        if (points.isNullOrEmpty()) return null
        val hasTimes = pointTimesMs != null && pointTimesMs.size == points.size
        return buildJsonArray {
            for (i in points.indices) {
                val pt = points[i]
                val elems = if (hasTimes) {
                    listOf(
                        JsonPrimitive((pt.x * 1000f).roundToInt() / 1000.0),
                        JsonPrimitive((pt.y * 1000f).roundToInt() / 1000.0),
                        JsonPrimitive(pointTimesMs[i].coerceAtLeast(0L)),
                    )
                } else {
                    listOf(
                        JsonPrimitive((pt.x * 1000f).roundToInt() / 1000.0),
                        JsonPrimitive((pt.y * 1000f).roundToInt() / 1000.0),
                    )
                }
                add(JsonArray(elems))
            }
        }.toString()
    }

    sealed interface UiEventSessionResolution {
        data class Active(val sessionId: Long) : UiEventSessionResolution
        data object Sessionless : UiEventSessionResolution
        data object RejectedStale : UiEventSessionResolution
    }

    /** The UI-event columns actually stored after session fencing. */
    data class FencedUiEventFields(
        val sessionId: Long?,
        val messageId: String?,
        val summary: String?,
        val activeWord: String?,
    )

    companion object {
        private const val MAX_CONTEXT_CHARS = 128
        private const val MAX_SHOWN_SUMMARY_CHARS = 160
        private const val MAX_ACTIVE_WORD_CHARS = 64
        private const val MAX_DRAFT_COMMIT_CHARS = 8_192
        private val WHITESPACE_RE = Regex("\\s+")

        /**
         * Enforces strict session-token fencing for UI events:
         * - `sessionToken == null`: intentionally sessionless UI interaction (`session_id = NULL`).
         * - `sessionToken != null`: must match the currently open `activeSessionToken` (> 0) with
         *   a valid `activeSessionId` (> 0); otherwise the event is stale and MUST be rejected so
         *   summaries or active words from a closed/paused/private session are never persisted.
         */
        /**
         * Sessionless UI events are metadata-only: control, action, outcome, and setting ids are
         * kept, but nothing from the field (prose summaries, active word, message id) is stored
         * without an open session to attribute it to.
         */
        internal fun fenceUiEventFields(
            resolution: UiEventSessionResolution,
            messageId: String?,
            proseSummary: String?,
            settingSummary: String?,
            activeWord: String?,
        ): FencedUiEventFields = when (resolution) {
            is UiEventSessionResolution.Active -> FencedUiEventFields(
                sessionId = resolution.sessionId,
                messageId = messageId,
                summary = proseSummary ?: settingSummary,
                activeWord = activeWord,
            )
            UiEventSessionResolution.Sessionless -> FencedUiEventFields(
                sessionId = null,
                messageId = null,
                summary = settingSummary,
                activeWord = null,
            )
            UiEventSessionResolution.RejectedStale -> error("Stale UI events are dropped, not stored")
        }

        internal fun resolveUiEventSession(
            sessionToken: Long?,
            activeSessionToken: Long,
            activeSessionId: Long,
        ): UiEventSessionResolution {
            if (sessionToken == null) return UiEventSessionResolution.Sessionless
            if (sessionToken <= 0L || sessionToken != activeSessionToken || activeSessionId <= 0L) {
                return UiEventSessionResolution.RejectedStale
            }
            return UiEventSessionResolution.Active(activeSessionId)
        }

        @Volatile
        private var instance: TelemetryRepository? = null

        fun getInstance(context: Context): TelemetryRepository {
            return instance ?: synchronized(this) {
                instance ?: TelemetryRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
