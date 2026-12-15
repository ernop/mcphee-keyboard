package com.fuseki.mcpheekeyboard.telemetry

import android.content.Context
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
                )
            }.onFailure { err ->
                logger.error("TELEMETRY_KEY_FAILED err=${err.javaClass.simpleName}", err)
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
                )
            }.onFailure { err ->
                logger.error("TELEMETRY_CORR_FAILED err=${err.javaClass.simpleName}", err)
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

    suspend fun loadTouchCalibration(): TouchCalibration.Profile = withContext(Dispatchers.IO) {
        try {
            store.computeTouchCalibration()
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

        @Volatile
        private var instance: TelemetryRepository? = null

        fun getInstance(context: Context): TelemetryRepository {
            return instance ?: synchronized(this) {
                instance ?: TelemetryRepository(context.applicationContext).also { instance = it }
            }
        }
    }
}
