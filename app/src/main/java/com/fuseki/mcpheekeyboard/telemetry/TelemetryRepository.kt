package com.fuseki.mcpheekeyboard.telemetry

import android.content.Context
import android.os.Looper
import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.knowledge.TypedCounts
import com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeLogger
import com.fuseki.mcpheekeyboard.mcphee.ContentWithheld
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.suggest.RuleVerdict
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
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

    /** A session's row and what its later rows refer to. Owned by the queue's thread. */
    private class SessionRows(val sessionId: Long) {
        var openImpressionId: Long = -1L
        var openImpressionRenderedMonoMs: Long = 0L
        val revisions = RevisionChain()
    }

    private val queue = RecordingQueue<SessionRows>(
        executor = executor,
        databaseGeneration = { store.databaseGeneration },
        nowMs = System::currentTimeMillis,
        log = logger::error,
        recordGap = { gap ->
            store.insertUiEvent(
                sessionId = null,
                tsMs = System.currentTimeMillis(),
                controlId = "recording",
                action = "gap",
                drawerMode = null,
                shownSummary = "lost=${gap.lost} since_ms=${gap.sinceMs}",
                issueCount = null,
                activeWord = null,
                outcome = "lost",
                errorCode = gap.reason,
                operationId = null,
                targetOperationId = null,
            )
        },
    )

    /** The message that the last dictation went into. Owned by the queue's thread. */
    private var dictatedMessageId: String? = null
    private val dictatedTextsRecorded = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Each time a text that was dictated into is recorded: what the user mended in it can be read from now on. */
    val dictatedTexts: SharedFlow<Unit> = dictatedTextsRecorded.asSharedFlow()

    /** Why nothing is recorded right now; null while recording works. */
    val problem: StateFlow<RecordingProblem?> get() = queue.problem

    /** Each time recording stops working. */
    val problems: SharedFlow<RecordingProblem> get() = queue.problems

    /** Databases that were found damaged and set aside, oldest first. */
    fun damagedDatabases(): List<File> = store.damagedDatabases()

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
        contentWithheld: ContentWithheld? = null,
    ): Long {
        // Looked up now: by the time the row is written, another file may have come in the place of this one.
        val board = PrefsStore.QwertyDesign.findByIdOrNull(qwertyDesign)?.board
        return queue.open(
            withheld = contentWithheld != null,
            supersede = { old -> store.endSession(old.sessionId, startedAtMs, null, null, entry = null, closeReason = "superseded") },
        ) {
            if (board != null && contentWithheld == null) store.keepBoard(board, startedAtMs)
            val sessionId = store.startSession(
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
                contentWithheld = contentWithheld?.code,
            )
            SessionRows(sessionId)
        }
    }

    fun finishSession(
        sessionToken: Long,
        endedAtMs: Long,
        finalText: String?,
        finalIssueCount: Int?,
        entry: SessionEntry?,
        closeReason: String? = null,
        endMonoMs: Long? = null,
    ) {
        queue.close(sessionToken) { rows ->
            if (endMonoMs != null) resolveOpenImpression(rows, endMonoMs, outcome = "dismissed")
            store.endSession(rows.sessionId, endedAtMs, finalText, finalIssueCount, entry, closeReason = closeReason)
        }
    }

    private fun resolveOpenImpression(rows: SessionRows, atMonoMs: Long, outcome: String) {
        if (rows.openImpressionId <= 0L) return
        store.updateFeedbackImpressionOutcome(
            impressionId = rows.openImpressionId,
            dwellMs = (atMonoMs - rows.openImpressionRenderedMonoMs).coerceAtLeast(0L),
            outcome = outcome,
        )
        rows.openImpressionId = -1L
    }

    /** Aim points learned from so many [presses] came into use after the session had begun. */
    fun recordAimPoints(sessionToken: Long, presses: Int) {
        queue.inSession(sessionToken, "aim_points") { rows -> store.updateSessionAimPoints(rows.sessionId, presses) }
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
        verdict: RuleVerdict?,
    ) {
        val suggSnap = if (suggestions.isEmpty()) emptyList() else ArrayList(suggestions)
        val swipeSnap = if (swipePoints.isNullOrEmpty()) null else ArrayList(swipePoints)
        val swipeTimesSnap = if (swipePointTimesMs.isNullOrEmpty()) null else ArrayList(swipePointTimesMs)
        queue.inSession(sessionToken, "key") { rows ->
            store.insertKeyEvent(
                sessionId = rows.sessionId,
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
                suggestionsJson = encodeStringArrayOrNull(suggSnap),
                swipePointsJson = encodeSwipePointsOrNull(swipeSnap, swipeTimesSnap),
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
                ruleJson = verdict?.let { Json.encodeToString(it) },
            )
        }
    }

    fun markTapTokensOutcome(sessionToken: Long, tapTokens: List<Int>, survived: Boolean) {
        if (tapTokens.isEmpty()) return
        val snap = ArrayList(tapTokens)
        queue.inSession(sessionToken, "tap_outcome") { rows ->
            store.markTapTokensOutcome(rows.sessionId, snap, survived)
        }
    }

    fun markMeantLetters(sessionToken: Long, letters: Map<Int, Char?>) {
        queue.inSession(sessionToken, "meant_letters") { rows -> store.markMeantLetters(rows.sessionId, letters) }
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
        verdict: RuleVerdict?,
        wordsInDoubt: List<Int>?,
    ) {
        val offeredSnap = if (offered.isEmpty()) emptyList() else ArrayList(offered)
        val trimmedBefore = contextBefore?.takeLast(MAX_CONTEXT_CHARS)
        val trimmedAfter = contextAfter?.take(MAX_CONTEXT_CHARS)
        queue.inSession(sessionToken, "correction") { rows ->
            store.insertCorrectionEvent(
                sessionId = rows.sessionId,
                tsMs = tsMs,
                kind = kind,
                beforeWord = beforeWord,
                afterWord = afterWord,
                contextBefore = trimmedBefore,
                contextAfter = trimmedAfter,
                offeredJson = encodeStringArrayOrNull(offeredSnap),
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
                ruleJson = verdict?.let { Json.encodeToString(it) },
                wordsInDoubt = wordsInDoubt?.let { Json.encodeToString(it) },
            )
            if (kind == PersonalTypingModel.DICTATED_KIND) dictatedMessageId = messageId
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
        fun insert(sessionId: Long?) {
            val fields = fenceUiEventFields(sessionId, messageId, proseSummary, settingSummary, activeWord)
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
        }
        if (sessionToken == null) {
            queue.write("ui_event") { insert(sessionId = null) }
        } else {
            queue.inSession(sessionToken, "ui_event") { rows -> insert(rows.sessionId) }
        }
    }

    /** Holds no field content, so a dictation that ends with no session open is kept without one. */
    fun recordVoiceDictation(sessionToken: Long?, dictation: VoiceDictationRecord) {
        if (sessionToken == null) {
            queue.write("voice_dictation") { store.insertVoiceDictation(sessionId = null, dictation) }
        } else {
            queue.inSession(sessionToken, "voice_dictation") { rows -> store.insertVoiceDictation(rows.sessionId, dictation) }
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
        if (text.isBlank()) return
        queue.inSession(sessionToken, "draft") { rows ->
            val trimmed = text.trim()
            store.insertDraftCommit(
                sessionId = rows.sessionId,
                tsMs = tsMs,
                appPackage = appPackage,
                trigger = trigger,
                text = trimmed,
                wordCount = trimmed.split(WHITESPACE_RE).count { it.isNotEmpty() },
                issueCount = issueCount,
                messageId = messageId,
                outcome = outcome,
            )
            if (messageId == dictatedMessageId) dictatedTextsRecorded.tryEmit(Unit)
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
        queue.inSession(sessionToken, "impression") { rows ->
            resolveOpenImpression(rows, renderedMonoMs, outcome = "superseded")
            rows.openImpressionId = store.insertFeedbackImpression(
                sessionId = rows.sessionId,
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
            rows.openImpressionRenderedMonoMs = renderedMonoMs
        }
    }

    fun resolveCurrentFeedbackImpression(
        sessionToken: Long,
        actionMonoMs: Long,
        outcome: String,
    ) {
        queue.inSession(sessionToken, "impression_outcome") { rows ->
            resolveOpenImpression(rows, actionMonoMs, outcome)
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
        if (messageId.isBlank()) return
        queue.inSession(sessionToken, "revision") { rows ->
            rows.revisions.store(messageId, text) { stored ->
                store.insertMessageRevision(
                    sessionId = rows.sessionId,
                    messageId = messageId,
                    tsMs = tsMs,
                    eventMonoMs = eventMonoMs,
                    reason = reason,
                    caretStart = caretStart,
                    caretEnd = caretEnd,
                    stored = stored,
                    issueCount = issueCount,
                    shadowDiverged = shadowDiverged,
                    qwertyDesign = qwertyDesign,
                )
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

    /** Waits until everything recorded before is written, so that what is read then knows the field that has just closed. */
    private suspend fun written() = suspendCoroutine { done -> executor.execute { done.resume(Unit) } }

    suspend fun loadTouchCalibration(
        qwertyDesign: PrefsStore.QwertyDesign,
        heightPreset: String,
    ): TouchCalibration.Profile = withContext(Dispatchers.IO) {
        try {
            written()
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
            written()
            store.computePersonalTypingModel(isVerifiedWord, typedElsewhere)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            logger.error("TELEMETRY_PERSONAL_MODEL_FAILED err=${err.javaClass.simpleName}", err)
            throw err
        }
    }

    fun recordTrainingRun(run: TrainingRunRecord) {
        queue.write("training_run") { store.upsertTrainingRun(run) }
    }

    fun recordTrainingResult(result: TrainingResultRecord) {
        queue.write("training_result") { store.insertTrainingResult(result) }
    }

    fun recordTrainingKeyStats(runId: String, stats: List<TrainingKeyStatRecord>) {
        queue.write("training_key_stats") { store.replaceTrainingKeyStats(runId, stats) }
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
        private val WHITESPACE_RE = Regex("\\s+")

        /**
         * UI events outside a session are metadata only: control, action, outcome, and setting ids are
         * kept, but nothing from the field (prose summaries, active word, message id) is stored
         * without an open session to attribute it to.
         */
        internal fun fenceUiEventFields(
            sessionId: Long?,
            messageId: String?,
            proseSummary: String?,
            settingSummary: String?,
            activeWord: String?,
        ): FencedUiEventFields = if (sessionId == null) {
            FencedUiEventFields(sessionId = null, messageId = null, summary = settingSummary, activeWord = null)
        } else {
            FencedUiEventFields(sessionId, messageId, summary = proseSummary ?: settingSummary, activeWord = activeWord)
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
