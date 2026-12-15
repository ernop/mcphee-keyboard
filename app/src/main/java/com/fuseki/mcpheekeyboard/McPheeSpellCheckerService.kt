package com.fuseki.mcpheekeyboard

import android.os.Build
import android.service.textservice.SpellCheckerService
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeLogger
import com.fuseki.mcpheekeyboard.mcphee.MappedSpellSpan
import com.fuseki.mcpheekeyboard.mcphee.McPheeEngine
import com.fuseki.mcpheekeyboard.mcphee.McPheeRuntimeHolder
import com.fuseki.mcpheekeyboard.mcphee.SpellCheckExecutor
import com.fuseki.mcpheekeyboard.mcphee.SpellCheckSentenceOutcome
import com.fuseki.mcpheekeyboard.mcphee.SpellCheckWordOutcome
import com.fuseki.mcpheekeyboard.mcphee.SpellSpanKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android system [SpellCheckerService] backed by the shared process-wide [McPheeRuntimeHolder].
 *
 * Provides red typo underlines and blue grammar/style underlines across native Android text views
 * (including Signal and Gmail) without duplicating engine memory or personal dictionaries.
 */
class McPheeSpellCheckerService : SpellCheckerService() {

    private val logger = AndroidMcPheeLogger()

    override fun createSession(): Session = McPheeSession()

    private inner class McPheeSession : Session() {

        private lateinit var prefsStore: PrefsStore

        override fun onCreate() {
            prefsStore = PrefsStore(this@McPheeSpellCheckerService)
            McPheeRuntimeHolder.ensureStarted(this@McPheeSpellCheckerService, prefsStore.defaultProfile)
        }

        override fun onGetSentenceSuggestionsMultiple(
            textInfos: Array<out TextInfo>?,
            suggestionsLimit: Int,
        ): Array<SentenceSuggestionsInfo> {
            if (textInfos.isNullOrEmpty()) return emptyArray()
            val engine = resolveEngine()
            if (engine == null) {
                SpellCheckExecutor.recordSkipped("SPELLCHECK_ENGINE_UNAVAILABLE")
                return Array(textInfos.size) { uncheckedSentenceResult() }
            }
            val profile = prefsStore.defaultProfile
            val grammarSupported = supportsGrammar()
            val texts = List(textInfos.size) { i -> textInfos[i].text.orEmpty() }

            val outcomes = runBlocking {
                SpellCheckExecutor.checkSentenceBatch(
                    texts = texts,
                    suggestionsLimit = suggestionsLimit,
                ) { sentence ->
                    engine.analyze(sentence, profile = profile, caret = null, includeFixes = true, includeCaps = false)
                }
            }

            return Array(textInfos.size) { index ->
                val textInfo = textInfos[index]
                val cookie = textInfo.cookie
                val sequence = textInfo.sequence
                when (val outcome = outcomes[index]) {
                    is SpellCheckSentenceOutcome.Mapped -> {
                        val mapped = outcome.spans
                        val infos = Array(mapped.size) { i ->
                            toSuggestionsInfo(mapped[i], cookie, sequence, grammarSupported)
                        }
                        val offsets = IntArray(mapped.size) { i -> mapped[i].offset }
                        val lengths = IntArray(mapped.size) { i -> mapped[i].length }
                        SentenceSuggestionsInfo(infos, offsets, lengths)
                    }
                    is SpellCheckSentenceOutcome.Skipped -> {
                        if (outcome.reasonCode != "SPELLCHECK_EMPTY_INPUT") {
                            SpellCheckExecutor.recordSkipped(outcome.reasonCode)
                            logger.error("${outcome.reasonCode} idx=$index batch=${textInfos.size} len=${texts[index].length}")
                        }
                        uncheckedSentenceResult()
                    }
                    is SpellCheckSentenceOutcome.Failed -> {
                        SpellCheckExecutor.recordFailed(outcome.errorCode)
                        logger.error("${outcome.errorCode} err=${outcome.errorType} len=${texts[index].length}")
                        uncheckedSentenceResult()
                    }
                }
            }
        }

        override fun onGetSuggestions(textInfo: TextInfo?, suggestionsLimit: Int): SuggestionsInfo {
            val word = textInfo?.text.orEmpty()
            val cookie = textInfo?.cookie ?: 0
            val sequence = textInfo?.sequence ?: 0
            if (word.isEmpty()) {
                return uncheckedWordResult(cookie, sequence)
            }
            val engine = resolveEngine()
            if (engine == null) {
                SpellCheckExecutor.recordSkipped("SPELLCHECK_ENGINE_UNAVAILABLE")
                return uncheckedWordResult(cookie, sequence)
            }
            val profile = prefsStore.defaultProfile
            val outcome = runBlocking {
                SpellCheckExecutor.checkSingleWord(
                    word = word,
                    suggestionsLimit = suggestionsLimit,
                ) { input ->
                    engine.analyze(input, profile = profile, caret = null, includeFixes = true, includeCaps = false)
                }
            }
            return when (outcome) {
                is SpellCheckWordOutcome.Mapped -> toSuggestionsInfo(outcome.span, cookie, sequence, supportsGrammar())
                is SpellCheckWordOutcome.Skipped -> {
                    if (outcome.reasonCode != "SPELLCHECK_EMPTY_INPUT") {
                        SpellCheckExecutor.recordSkipped(outcome.reasonCode)
                        logger.error("${outcome.reasonCode} len=${word.length}")
                    }
                    uncheckedWordResult(cookie, sequence)
                }
                is SpellCheckWordOutcome.Failed -> {
                    SpellCheckExecutor.recordFailed(outcome.errorCode)
                    logger.error("${outcome.errorCode} err=${outcome.errorType} len=${word.length}")
                    uncheckedWordResult(cookie, sequence)
                }
            }
        }

        private fun resolveEngine(): McPheeEngine? {
            McPheeRuntimeHolder.engineOrNull()?.let { return it }
            val current = McPheeRuntimeHolder.state.value
            if (current.status == McPheeRuntimeHolder.Status.IDLE) {
                McPheeRuntimeHolder.ensureStarted(this@McPheeSpellCheckerService, prefsStore.defaultProfile)
            }
            if (current.status == McPheeRuntimeHolder.Status.IDLE ||
                current.status == McPheeRuntimeHolder.Status.LOADING
            ) {
                runBlocking {
                    withTimeoutOrNull(INIT_WAIT_MS) {
                        McPheeRuntimeHolder.state.first {
                            it.status == McPheeRuntimeHolder.Status.READY ||
                                it.status == McPheeRuntimeHolder.Status.ERROR
                        }
                    }
                }
                McPheeRuntimeHolder.engineOrNull()?.let { return it }
            }
            val finalState = McPheeRuntimeHolder.state.value
            logger.error(
                "SPELLCHECK_ENGINE_UNAVAILABLE status=${finalState.status} code=${finalState.errorCode ?: "none"}",
            )
            return null
        }

        private fun supportsGrammar(): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
            return (supportedAttributes and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_GRAMMAR_ERROR) != 0
        }

        private fun toSuggestionsInfo(
            span: MappedSpellSpan,
            cookie: Int,
            sequence: Int,
            grammarSupported: Boolean,
        ): SuggestionsInfo {
            // AOSP TextView suppresses underlines if RESULT_ATTR_IN_THE_DICTIONARY is set, so keep it only on VALID spans.
            val baseAttr = when (span.kind) {
                SpellSpanKind.VALID -> SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY
                SpellSpanKind.TYPO -> SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO
                SpellSpanKind.GRAMMAR -> if (grammarSupported && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_GRAMMAR_ERROR
                } else {
                    SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO
                }
            }
            val attrs = if (span.kind != SpellSpanKind.VALID && span.hasRecommended) {
                baseAttr or SuggestionsInfo.RESULT_ATTR_HAS_RECOMMENDED_SUGGESTIONS
            } else {
                baseAttr
            }
            return SuggestionsInfo(attrs, span.suggestions.toTypedArray(), cookie, sequence)
        }

        // Returning empty/attribute-0 results avoids claiming RESULT_ATTR_IN_THE_DICTIONARY when a check was skipped or failed.
        private fun uncheckedSentenceResult(): SentenceSuggestionsInfo =
            SentenceSuggestionsInfo(emptyArray(), IntArray(0), IntArray(0))

        private fun uncheckedWordResult(cookie: Int, sequence: Int): SuggestionsInfo =
            SuggestionsInfo(0, emptyArray(), cookie, sequence)
    }

    companion object {
        private const val INIT_WAIT_MS = 1_000L
    }
}
