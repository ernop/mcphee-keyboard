package com.fuseki.mcpheekeyboard.telemetry

import android.content.Context
import com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeLogger
import com.fuseki.mcpheekeyboard.suggest.PersonalTypingModel
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Single-writer async facade around [TelemetryStore] preserving strict per-session event ordering
 * without blocking IME key dispatch threads.
 */
class TelemetryRepository private constructor(context: Context) {

    private val store = TelemetryStore(context.applicationContext)
    private val logger = AndroidMcPheeLogger()
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mcphee-telemetry").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    // Owned strictly on [executor] so session open -> event -> close order is race-free.
    private var activeSessionId: Long = -1L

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
    ) {
        executor.execute {
            runCatching {
                if (activeSessionId > 0L) {
                    store.endSession(activeSessionId, startedAtMs, null, null)
                    activeSessionId = -1L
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
                )
            }.onFailure { err ->
                logger.error("TELEMETRY_SESSION_START_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun finishSession(
        endedAtMs: Long,
        finalText: String?,
        finalIssueCount: Int?,
    ) {
        executor.execute {
            runCatching {
                val sid = activeSessionId
                if (sid > 0L) {
                    store.endSession(sid, endedAtMs, finalText, finalIssueCount)
                    activeSessionId = -1L
                }
            }.onFailure { err ->
                logger.error("TELEMETRY_SESSION_END_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun recordKeyEvent(
        tsMs: Long,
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
    ) {
        val suggSnap = if (suggestions.isEmpty()) emptyList() else ArrayList(suggestions)
        val swipeSnap = if (swipePoints.isNullOrEmpty()) null else ArrayList(swipePoints)
        executor.execute {
            runCatching {
                val sid = activeSessionId
                if (sid <= 0L) {
                    logger.error("TELEMETRY_DROPPED_NO_SESSION type=$eventType")
                    return@runCatching
                }
                val suggJson = encodeStringArrayOrNull(suggSnap)
                val swipeJson = encodeSwipePointsOrNull(swipeSnap)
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
                )
            }.onFailure { err ->
                logger.error("TELEMETRY_KEY_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun markWordTapOutcome(wordSeq: Int, survived: Boolean) {
        if (wordSeq <= 0) return
        executor.execute {
            runCatching {
                val sid = activeSessionId
                if (sid > 0L) {
                    store.markWordKeyEventsOutcome(sid, wordSeq, survived)
                }
            }.onFailure { err ->
                logger.error("TELEMETRY_WORD_OUTCOME_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun recordCorrectionEvent(
        tsMs: Long,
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
        val offeredSnap = if (offered.isEmpty()) emptyList() else ArrayList(offered)
        val trimmedBefore = contextBefore?.takeLast(MAX_CONTEXT_CHARS)
        val trimmedAfter = contextAfter?.take(MAX_CONTEXT_CHARS)
        executor.execute {
            runCatching {
                val sid = activeSessionId
                if (sid <= 0L) {
                    logger.error("TELEMETRY_DROPPED_NO_SESSION kind=$kind")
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
                )
            }.onFailure { err ->
                logger.error("TELEMETRY_CORR_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun recordUiEvent(
        tsMs: Long,
        controlId: String,
        action: String,
        drawerMode: String? = null,
        shownSummary: String? = null,
        issueCount: Int? = null,
        activeWord: String? = null,
        outcome: String = "applied",
        errorCode: String? = null,
        operationId: String? = null,
        targetOperationId: String? = null,
        qwertyDesign: String? = null,
    ) {
        val safeSummary = shownSummary?.take(MAX_SHOWN_SUMMARY_CHARS)
        val safeActive = activeWord?.take(MAX_ACTIVE_WORD_CHARS)
        executor.execute {
            runCatching {
                val sid = activeSessionId.takeIf { it > 0L }
                store.insertUiEvent(
                    sessionId = sid,
                    tsMs = tsMs,
                    controlId = controlId,
                    action = action,
                    drawerMode = drawerMode,
                    shownSummary = safeSummary,
                    issueCount = issueCount,
                    activeWord = safeActive,
                    outcome = outcome,
                    errorCode = errorCode,
                    operationId = operationId,
                    targetOperationId = targetOperationId,
                    qwertyDesign = qwertyDesign,
                )
            }.onFailure { err ->
                logger.error("TELEMETRY_UI_EVENT_FAILED err=${err.javaClass.simpleName}", err)
            }
        }
    }

    fun recordDraftCommit(
        tsMs: Long,
        appPackage: String?,
        trigger: String,
        text: String,
        issueCount: Int? = null,
    ) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val wordCount = trimmed.split(WHITESPACE_RE).count { it.isNotEmpty() }
        executor.execute {
            runCatching {
                val sid = activeSessionId
                if (sid <= 0L) {
                    logger.error("TELEMETRY_DROPPED_NO_SESSION trigger=$trigger")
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
                )
            }.onFailure { err ->
                logger.error("TELEMETRY_DRAFT_COMMIT_FAILED err=${err.javaClass.simpleName}", err)
            }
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
        qwertyDesign: String? = null,
        heightPreset: String? = null,
        geometry: KeyGeometry = SwipeGeometry.DEFAULT_GEOMETRY,
    ): TouchCalibration.Profile = withContext(Dispatchers.IO) {
        try {
            store.computeTouchCalibration(
                qwertyDesign = qwertyDesign,
                heightPreset = heightPreset,
                geometry = geometry,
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
    ): PersonalTypingModel = withContext(Dispatchers.IO) {
        try {
            store.computePersonalTypingModel(isVerifiedWord = isVerifiedWord)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            logger.error("TELEMETRY_PERSONAL_MODEL_FAILED err=${err.javaClass.simpleName}", err)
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

    private fun encodeSwipePointsOrNull(points: List<SwipePoint>?): String? {
        if (points.isNullOrEmpty()) return null
        val sampled = downsamplePoints(points, MAX_STORED_SWIPE_POINTS)
        return buildJsonArray {
            for (pt in sampled) {
                add(
                    JsonArray(
                        listOf(
                            JsonPrimitive((pt.x * 1000f).roundToInt() / 1000.0),
                            JsonPrimitive((pt.y * 1000f).roundToInt() / 1000.0),
                        ),
                    ),
                )
            }
        }.toString()
    }

    private fun downsamplePoints(points: List<SwipePoint>, limit: Int): List<SwipePoint> {
        if (points.size <= limit) return points
        val out = ArrayList<SwipePoint>(limit)
        val last = points.size - 1
        for (i in 0 until limit) {
            val idx = (i.toLong() * last / (limit - 1)).toInt()
            out.add(points[idx])
        }
        return out
    }

    companion object {
        private const val MAX_CONTEXT_CHARS = 128
        private const val MAX_STORED_SWIPE_POINTS = 32
        private const val MAX_SHOWN_SUMMARY_CHARS = 160
        private const val MAX_ACTIVE_WORD_CHARS = 64
        private const val MAX_DRAFT_COMMIT_CHARS = 8_192
        private val WHITESPACE_RE = Regex("\\s+")

        @Volatile
        private var instance: TelemetryRepository? = null

        fun getInstance(context: Context): TelemetryRepository {
            return instance ?: synchronized(this) {
                instance ?: TelemetryRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
