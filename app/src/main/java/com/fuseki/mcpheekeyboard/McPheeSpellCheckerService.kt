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
import com.fuseki.mcpheekeyboard.mcphee.SpellCheckerMapper
import com.fuseki.mcpheekeyboard.mcphee.SpellSpanKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
            val profile = prefsStore.defaultProfile
            val grammarSupported = supportsGrammar()

            return Array(textInfos.size) { index ->
                val textInfo = textInfos[index]
                val text = textInfo.text.orEmpty()
                val cookie = textInfo.cookie
                val sequence = textInfo.sequence

                if (text.isEmpty() || engine == null) {
                    return@Array neutralSentenceResult(text, cookie, sequence)
                }

                val analysis = runCatching {
                    runBlocking {
                        withTimeout(ANALYZE_TIMEOUT_MS) {
                            engine.analyze(text, profile = profile, caret = null, includeFixes = true, includeCaps = false)
                        }
                    }
                }.getOrElse { err ->
                    logger.error("SPELLCHECK_ANALYZE_FAILED err=${err.javaClass.simpleName} len=${text.length}")
                    return@Array neutralSentenceResult(text, cookie, sequence)
                }

                val mapped = SpellCheckerMapper.mapSentence(text, analysis, suggestionsLimit)
                val infos = Array(mapped.size) { i ->
                    toSuggestionsInfo(mapped[i], cookie, sequence, grammarSupported)
                }
                val offsets = IntArray(mapped.size) { i -> mapped[i].offset }
                val lengths = IntArray(mapped.size) { i -> mapped[i].length }
                SentenceSuggestionsInfo(infos, offsets, lengths)
            }
        }

        override fun onGetSuggestions(textInfo: TextInfo?, suggestionsLimit: Int): SuggestionsInfo {
            val word = textInfo?.text.orEmpty()
            val cookie = textInfo?.cookie ?: 0
            val sequence = textInfo?.sequence ?: 0
            if (word.isEmpty()) {
                return SuggestionsInfo(SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY, emptyArray(), cookie, sequence)
            }
            val engine = resolveEngine() ?: return SuggestionsInfo(
                SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY,
                emptyArray(),
                cookie,
                sequence,
            )
            val profile = prefsStore.defaultProfile
            val analysis = runCatching {
                runBlocking {
                    withTimeout(ANALYZE_TIMEOUT_MS) {
                        engine.analyze(word, profile = profile, caret = null, includeFixes = true, includeCaps = false)
                    }
                }
            }.getOrElse { err ->
                logger.error("SPELLCHECK_WORD_FAILED err=${err.javaClass.simpleName} len=${word.length}")
                return SuggestionsInfo(SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY, emptyArray(), cookie, sequence)
            }
            val span = SpellCheckerMapper.mapSingleWord(word, analysis, suggestionsLimit)
            return toSuggestionsInfo(span, cookie, sequence, supportsGrammar())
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

        private fun neutralSentenceResult(
            text: String,
            cookie: Int,
            sequence: Int,
        ): SentenceSuggestionsInfo {
            if (text.isEmpty()) {
                return SentenceSuggestionsInfo(emptyArray(), IntArray(0), IntArray(0))
            }
            val info = SuggestionsInfo(
                SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY,
                emptyArray(),
                cookie,
                sequence,
            )
            return SentenceSuggestionsInfo(arrayOf(info), intArrayOf(0), intArrayOf(text.length))
        }
    }

    companion object {
        private const val INIT_WAIT_MS = 2500L
        private const val ANALYZE_TIMEOUT_MS = 3000L
    }
}
