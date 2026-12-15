package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

sealed class SpellCheckSentenceOutcome {
    data class Mapped(val spans: List<MappedSpellSpan>) : SpellCheckSentenceOutcome()
    data class Skipped(val reasonCode: String) : SpellCheckSentenceOutcome()
    data class Failed(val errorCode: String, val errorType: String) : SpellCheckSentenceOutcome()
}

sealed class SpellCheckWordOutcome {
    data class Mapped(val span: MappedSpellSpan) : SpellCheckWordOutcome()
    data class Skipped(val reasonCode: String) : SpellCheckWordOutcome()
    data class Failed(val errorCode: String, val errorType: String) : SpellCheckWordOutcome()
}

data class SpellCheckDiagnosticsSnapshot(
    val skippedCount: Int,
    val failedCount: Int,
    val lastCode: String?,
)

/**
 * Pure-Kotlin bounded spell-check runner shared by [com.fuseki.mcpheekeyboard.McPheeSpellCheckerService]
 * and JVM unit tests. Enforces batch-size, text-length, per-item timeout, and shared batch
 * deadlines with cooperative cancellation covering both analysis and span mapping.
 */
object SpellCheckExecutor {

    const val DEFAULT_MAX_BATCH_SIZE = 16
    const val DEFAULT_MAX_SENTENCE_CHARS = 2_000
    const val DEFAULT_MAX_WORD_CHARS = 64
    const val DEFAULT_PER_SENTENCE_TIMEOUT_MS = 400L
    const val DEFAULT_PER_WORD_TIMEOUT_MS = 300L
    const val DEFAULT_BATCH_BUDGET_MS = 1_200L

    private val skippedCounter = AtomicInteger(0)
    private val failedCounter = AtomicInteger(0)
    private val lastIssueCode = AtomicReference<String?>(null)

    fun diagnosticsSnapshot(): SpellCheckDiagnosticsSnapshot = SpellCheckDiagnosticsSnapshot(
        skippedCount = skippedCounter.get(),
        failedCount = failedCounter.get(),
        lastCode = lastIssueCode.get(),
    )

    fun recordSkipped(code: String) {
        skippedCounter.incrementAndGet()
        lastIssueCode.set(code)
    }

    fun recordFailed(code: String) {
        failedCounter.incrementAndGet()
        lastIssueCode.set(code)
    }

    suspend fun checkSentenceBatch(
        texts: List<String>,
        suggestionsLimit: Int,
        maxBatchSize: Int = DEFAULT_MAX_BATCH_SIZE,
        maxSentenceChars: Int = DEFAULT_MAX_SENTENCE_CHARS,
        perSentenceTimeoutMs: Long = DEFAULT_PER_SENTENCE_TIMEOUT_MS,
        batchBudgetMs: Long = DEFAULT_BATCH_BUDGET_MS,
        clockMs: () -> Long = System::currentTimeMillis,
        analyze: suspend (String) -> McPheeAnalysis,
    ): List<SpellCheckSentenceOutcome> = withContext(Dispatchers.Default) {
        val deadlineMs = clockMs() + batchBudgetMs
        val outcomes = ArrayList<SpellCheckSentenceOutcome>(texts.size)

        for (index in texts.indices) {
            coroutineContext.ensureActive()
            val text = texts[index]
            if (text.isEmpty()) {
                outcomes.add(SpellCheckSentenceOutcome.Skipped("SPELLCHECK_EMPTY_INPUT"))
                continue
            }
            if (index >= maxBatchSize) {
                outcomes.add(SpellCheckSentenceOutcome.Skipped("SPELLCHECK_BATCH_CAPPED"))
                continue
            }
            if (text.length > maxSentenceChars) {
                outcomes.add(SpellCheckSentenceOutcome.Skipped("SPELLCHECK_TEXT_TOO_LONG"))
                continue
            }
            val remainingMs = deadlineMs - clockMs()
            if (remainingMs <= 0L) {
                outcomes.add(SpellCheckSentenceOutcome.Skipped("SPELLCHECK_BATCH_BUDGET_EXCEEDED"))
                continue
            }
            val timeoutMs = minOf(perSentenceTimeoutMs, remainingMs)
            val outcome = try {
                val spans = withTimeout(timeoutMs) {
                    val ctx = coroutineContext
                    val checkCancelled: () -> Unit = { ctx.ensureActive() }
                    checkCancelled()
                    val analysis = analyze(text)
                    checkCancelled()
                    SpellCheckerMapper.mapSentence(text, analysis, suggestionsLimit, checkCancelled = checkCancelled)
                }
                SpellCheckSentenceOutcome.Mapped(spans)
            } catch (_: TimeoutCancellationException) {
                SpellCheckSentenceOutcome.Failed("SPELLCHECK_TIMEOUT", "TimeoutCancellationException")
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                SpellCheckSentenceOutcome.Failed("SPELLCHECK_ANALYZE_FAILED", err.javaClass.simpleName)
            }
            outcomes.add(outcome)
        }
        outcomes
    }

    suspend fun checkSingleWord(
        word: String,
        suggestionsLimit: Int,
        maxWordChars: Int = DEFAULT_MAX_WORD_CHARS,
        timeoutMs: Long = DEFAULT_PER_WORD_TIMEOUT_MS,
        analyze: suspend (String) -> McPheeAnalysis,
    ): SpellCheckWordOutcome = withContext(Dispatchers.Default) {
        coroutineContext.ensureActive()
        if (word.isEmpty()) {
            return@withContext SpellCheckWordOutcome.Skipped("SPELLCHECK_EMPTY_INPUT")
        }
        if (word.length > maxWordChars) {
            return@withContext SpellCheckWordOutcome.Skipped("SPELLCHECK_WORD_TOO_LONG")
        }
        try {
            val span = withTimeout(timeoutMs) {
                val ctx = coroutineContext
                val checkCancelled: () -> Unit = { ctx.ensureActive() }
                checkCancelled()
                val analysis = analyze(word)
                checkCancelled()
                SpellCheckerMapper.mapSingleWord(word, analysis, suggestionsLimit, checkCancelled = checkCancelled)
            }
            SpellCheckWordOutcome.Mapped(span)
        } catch (_: TimeoutCancellationException) {
            SpellCheckWordOutcome.Failed("SPELLCHECK_WORD_TIMEOUT", "TimeoutCancellationException")
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            SpellCheckWordOutcome.Failed("SPELLCHECK_WORD_FAILED", err.javaClass.simpleName)
        }
    }
}
