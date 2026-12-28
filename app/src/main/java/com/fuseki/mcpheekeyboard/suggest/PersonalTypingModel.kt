package com.fuseki.mcpheekeyboard.suggest

import android.text.InputType
import com.fuseki.mcpheekeyboard.knowledge.TypedCounts
import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import com.fuseki.mcpheekeyboard.mcphee.NativeHandleReaper
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/**
 * Thin Kotlin handle over the canonical Rust `mcphee_typing::personal_model::PersonalTypingModel`
 * inside `libmcphee_jni.so`.
 *
 * All token verification, session/message deduplication, dictation alignment, unigram/bigram
 * counting, proper-noun learning, confusion tracking, and recency-weighted collision preferences
 * execute inside Rust.
 */
class PersonalTypingModel private constructor(
    internal val nativeHandle: Long,
    summary: SummaryDto,
    registerCleanup: Boolean = true,
) : AutoCloseable {

    @Serializable
    private data class SummaryDto(
        val isReady: Boolean = false,
        val hasCollisionPreferences: Boolean = false,
        val sessionCount: Int = 0,
        val totalTokens: Int = 0,
        val learnedWords: List<String> = emptyList(),
        val mendedWords: List<String> = emptyList(),
        val wordsOfSeveralTexts: List<String> = emptyList(),
    )

    private val cleanup: NativeHandleReaper.Cleanup? = if (registerCleanup) {
        NativeHandleReaper.register(this, nativeHandle, McpheeNativeBridge::destroyPersonalModel)
    } else {
        null
    }

    val isReady: Boolean = summary.isReady
    val hasCollisionPreferences: Boolean = summary.hasCollisionPreferences
    val sessionCount: Int = summary.sessionCount
    val totalTokens: Int = summary.totalTokens
    val learnedWords: Set<String> = summary.learnedWords.toHashSet()
    val mendedWords: List<String> = summary.mendedWords
    val wordsOfSeveralTexts: List<String> = summary.wordsOfSeveralTexts

    internal val words: List<String>
        get() {
            val res = McpheeNativeBridge.personalModelQuery(nativeHandle, "words") ?: return emptyList()
            return McpheeNativeBridge.json.decodeFromJsonElement(res)
        }

    fun uses(wordLower: String): Int =
        McpheeNativeBridge.personalModelQuery(
            nativeHandle,
            "uses",
            buildJsonObject { put("word", JsonPrimitive(wordLower)) },
        )?.jsonPrimitive?.int ?: 0

    fun wordShare(wordLower: String): Float =
        McpheeNativeBridge.personalModelQuery(
            nativeHandle,
            "wordShare",
            buildJsonObject { put("word", JsonPrimitive(wordLower)) },
        )?.jsonPrimitive?.float ?: 0f

    fun usesAfter(previous: String): Int =
        McpheeNativeBridge.personalModelQuery(
            nativeHandle,
            "usesAfter",
            buildJsonObject { put("previous", JsonPrimitive(previous)) },
        )?.jsonPrimitive?.int ?: 0

    fun pairShare(previous: String, wordLower: String): Float =
        McpheeNativeBridge.personalModelQuery(
            nativeHandle,
            "pairShare",
            buildJsonObject {
                put("previous", JsonPrimitive(previous))
                put("word", JsonPrimitive(wordLower))
            },
        )?.jsonPrimitive?.float ?: 0f

    fun displayForLearnedWord(wordLower: String): String? {
        if (wordLower !in learnedWords) return null
        val res = McpheeNativeBridge.personalModelQuery(
            nativeHandle,
            "displayForLearnedWord",
            buildJsonObject { put("word", JsonPrimitive(wordLower)) },
        )
        return if (res == null || res is JsonNull) null else res.jsonPrimitive.content
    }

    fun without(removed: Set<String>): PersonalTypingModel {
        if (removed.isEmpty()) return this
        val removedJson = McpheeNativeBridge.json.encodeToString(removed.toList())
        val nextHandle = McpheeNativeBridge.personalModelWithout(nativeHandle, removedJson)
        if (nextHandle <= 0L) return this
        return fromNativeHandle(nextHandle)
    }

    fun usageBits(wordLower: String, rank: Int, leastUses: Int = 0): Float =
        McpheeNativeBridge.personalModelQuery(
            nativeHandle,
            "usageBits",
            buildJsonObject {
                put("word", JsonPrimitive(wordLower))
                put("rank", JsonPrimitive(rank))
                put("leastUses", JsonPrimitive(leastUses))
            },
        )?.jsonPrimitive?.float ?: 0f

    internal fun bigramCount(prevLower: String, wordLower: String): Int =
        McpheeNativeBridge.personalModelQuery(
            nativeHandle,
            "bigramCount",
            buildJsonObject {
                put("previous", JsonPrimitive(prevLower))
                put("word", JsonPrimitive(wordLower))
            },
        )?.jsonPrimitive?.int ?: 0

    fun unigramBoostBits(wordLower: String): Float =
        McpheeNativeBridge.personalModelQuery(
            nativeHandle,
            "unigramBoostBits",
            buildJsonObject { put("word", JsonPrimitive(wordLower)) },
        )?.jsonPrimitive?.float ?: 0f

    fun bigramBoostBits(prevLower: String?, wordLower: String): Float {
        if (prevLower.isNullOrEmpty()) return 0f
        return McpheeNativeBridge.personalModelQuery(
            nativeHandle,
            "bigramBoostBits",
            buildJsonObject {
                put("previous", JsonPrimitive(prevLower))
                put("word", JsonPrimitive(wordLower))
            },
        )?.jsonPrimitive?.float ?: 0f
    }

    fun signedPairwisePreferenceBits(candLower: String, otherLower: String): Float {
        if (candLower == otherLower || !hasCollisionPreferences) return 0f
        return McpheeNativeBridge.personalModelQuery(
            nativeHandle,
            "signedPairwisePreferenceBits",
            buildJsonObject {
                put("cand", JsonPrimitive(candLower))
                put("other", JsonPrimitive(otherLower))
            },
        )?.jsonPrimitive?.float ?: 0f
    }

    fun topNextWords(prevLower: String?, limit: Int = 3): List<String> {
        if (prevLower.isNullOrEmpty() || limit <= 0) return emptyList()
        val res = McpheeNativeBridge.personalModelQuery(
            nativeHandle,
            "topNextWords",
            buildJsonObject {
                put("previous", JsonPrimitive(prevLower))
                put("limit", JsonPrimitive(limit))
            },
        ) ?: return emptyList()
        return McpheeNativeBridge.json.decodeFromJsonElement(res)
    }

    fun substitutionCostDiscount(typedChar: Char, targetChar: Char): Float {
        val t = typedChar.lowercaseChar()
        val g = targetChar.lowercaseChar()
        if (t !in 'a'..'z' || g !in 'a'..'z' || t == g) return 0f
        return McpheeNativeBridge.personalModelQuery(
            nativeHandle,
            "substitutionCostDiscount",
            buildJsonObject {
                put("typed", JsonPrimitive(t.toString()))
                put("target", JsonPrimitive(g.toString()))
            },
        )?.jsonPrimitive?.float ?: 0f
    }

    fun verifiedCorrection(rawLower: String): VerifiedCorrection? {
        val res = McpheeNativeBridge.personalModelQuery(
            nativeHandle,
            "verifiedCorrection",
            buildJsonObject { put("word", JsonPrimitive(rawLower)) },
        )
        return if (res == null || res is JsonNull) null else McpheeNativeBridge.json.decodeFromJsonElement(res)
    }

    override fun close() {
        cleanup?.freeOnce()
    }

    @Serializable
    data class VerifiedCorrection(val target: String, val display: String?, val count: Int)

    @Serializable
    data class CorrectionSample(
        val kind: String,
        val beforeWord: String?,
        val afterWord: String?,
        val operationId: String? = null,
        val targetOperationId: String? = null,
        val outcome: String = "applied",
        val offeredJson: String? = null,
        val chosenRank: Int? = null,
        val tsMs: Long = 0L,
        val sessionId: Long? = null,
    )

    @Serializable
    enum class TextSource {
        DRAFT_COMMIT,
        LEGACY_SESSION_CLOSE_DRAFT,
        SESSION_FINAL_TEXT,
    }

    @Serializable
    enum class FieldCaps {
        SENTENCES,
        WORDS,
        CHARACTERS,
        UNKNOWN,
        ;

        fun union(other: FieldCaps): FieldCaps = when {
            this == other -> this
            this == SENTENCES -> other
            other == SENTENCES -> this
            else -> UNKNOWN
        }

        companion object {
            fun of(inputType: Int?, autoCapEnabled: Boolean?): FieldCaps = when {
                inputType == null -> UNKNOWN
                autoCapEnabled == false -> SENTENCES
                inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT -> SENTENCES
                inputType and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0 -> CHARACTERS
                inputType and InputType.TYPE_TEXT_FLAG_CAP_WORDS != 0 -> WORDS
                else -> SENTENCES
            }
        }
    }

    class TappedLetters(private val typed: Set<Char>, private val onMergedKeys: Set<Char>) {
        internal fun toDto(): TappedLettersDto = TappedLettersDto(
            typed = typed.sorted().joinToString(""),
            onMergedKeys = onMergedKeys.sorted().joinToString(""),
        )

        fun mayBeOnlyKeys(word: String): Boolean {
            val letters = word.filter { it in 'a'..'z' }
            return letters.all { it in typed } && letters.any { it in onMergedKeys }
        }
    }

    @Serializable
    internal data class TappedLettersDto(
        val typed: String,
        val onMergedKeys: String,
    )

    @Serializable
    private data class KeyEventInputDto(
        val sessionId: Long,
        val eventType: String,
        val label: String? = null,
        val activeWordBefore: String? = null,
    )

    @Serializable
    private data class WriteInputDto(
        val sessionId: Long,
        val afterWord: String? = null,
    )

    @Serializable
    private data class DictationInputDto(
        val sessionId: Long,
        val text: String,
        val inDoubt: List<Int> = emptyList(),
        val before: String? = null,
        val after: String? = null,
    )

    @Serializable
    private data class SessionTextInputDto(
        val finalText: String? = null,
        val sessionId: Long? = null,
        val source: TextSource = TextSource.DRAFT_COMMIT,
        val messageId: String? = null,
        val fieldCaps: FieldCaps = FieldCaps.SENTENCES,
        val board: TappedLettersDto? = null,
    )

    @Serializable
    private data class TypedCountsDto(
        val words: Map<String, Int> = emptyMap(),
        val pairs: Map<String, Map<String, Int>> = emptyMap(),
    )

    @Serializable
    private data class BuildBatchDto(
        val keyEvents: List<KeyEventInputDto>,
        val writes: List<WriteInputDto>,
        val dictations: List<DictationInputDto>,
        val sessionTexts: List<SessionTextInputDto>,
        val typedElsewhere: List<TypedCountsDto>,
        val corrections: List<CorrectionSample>,
    )

    class Builder(
        private val isVerifiedWord: (String) -> Boolean,
    ) {
        private val keyEvents = ArrayList<KeyEventInputDto>()
        private val writes = ArrayList<WriteInputDto>()
        private val dictations = ArrayList<DictationInputDto>()
        private val sessionTexts = ArrayList<SessionTextInputDto>()
        private val typedElsewhere = ArrayList<TypedCountsDto>()
        private val corrections = ArrayList<CorrectionSample>()

        fun addKeyEvent(sessionId: Long, eventType: String, label: String?, activeWordBefore: String?) {
            keyEvents.add(KeyEventInputDto(sessionId, eventType, label, activeWordBefore))
        }

        fun addWrite(sessionId: Long, afterWord: String?) {
            writes.add(WriteInputDto(sessionId, afterWord))
        }

        fun addDictation(sessionId: Long, text: String, inDoubt: List<Int>, before: String?, after: String?) {
            dictations.add(DictationInputDto(sessionId, text, inDoubt, before, after))
        }

        fun addSessionText(
            finalText: String?,
            sessionId: Long? = null,
            source: TextSource = TextSource.DRAFT_COMMIT,
            messageId: String? = null,
            fieldCaps: FieldCaps = FieldCaps.SENTENCES,
            board: TappedLetters? = null,
        ) {
            if (finalText.isNullOrBlank()) return
            sessionTexts.add(
                SessionTextInputDto(
                    finalText = finalText,
                    sessionId = sessionId,
                    source = source,
                    messageId = messageId,
                    fieldCaps = fieldCaps,
                    board = board?.toDto(),
                ),
            )
        }

        fun addTypedElsewhere(counts: TypedCounts) {
            if (counts.words.isEmpty() && counts.pairs.isEmpty()) return
            typedElsewhere.add(TypedCountsDto(words = counts.words, pairs = counts.pairs))
        }

        fun addCorrection(sample: CorrectionSample) {
            corrections.add(sample)
        }

        fun build(): PersonalTypingModel {
            val batchJson = McpheeNativeBridge.json.encodeToString(
                BuildBatchDto(
                    keyEvents = keyEvents,
                    writes = writes,
                    dictations = dictations,
                    sessionTexts = sessionTexts,
                    typedElsewhere = typedElsewhere,
                    corrections = corrections,
                ),
            )
            val handle = when (val checker = isVerifiedWord) {
                is TapWordSuggester.VerifiedWordCheck -> {
                    McpheeNativeBridge.buildPersonalModel(
                        batchJson = batchJson,
                        suggesterHandle = checker.suggesterHandle,
                        customJson = checker.customWords?.let { McpheeNativeBridge.json.encodeToString(it) },
                        ignoredJson = checker.ignoredWords?.let { McpheeNativeBridge.json.encodeToString(it) },
                        contactsJson = checker.contactNames?.let { McpheeNativeBridge.json.encodeToString(it) },
                    )
                }
                else -> {
                    val candidates = McpheeNativeBridge.personalModelCollectCandidates(batchJson)
                    val verified = candidates.filter(checker)
                    McpheeNativeBridge.buildPersonalModel(
                        batchJson = batchJson,
                        verifiedWordsJson = McpheeNativeBridge.json.encodeToString(verified),
                    )
                }
            }
            return fromNativeHandle(handle)
        }
    }

    @Serializable
    internal data class SurfaceToken(
        val lower: String,
        val surface: String,
        val sentenceStart: Boolean,
        val previous: String,
        val whole: Boolean,
    )

    companion object {
        val EMPTY: PersonalTypingModel by lazy {
            val h = McpheeNativeBridge.createEmptyPersonalModel()
            val summary = McpheeNativeBridge.json.decodeFromString<SummaryDto>(
                McpheeNativeBridge.personalModelSummary(h),
            )
            PersonalTypingModel(h, summary, registerCleanup = false)
        }

        private fun fromNativeHandle(handle: Long): PersonalTypingModel {
            val summary = McpheeNativeBridge.json.decodeFromString<SummaryDto>(
                McpheeNativeBridge.personalModelSummary(handle),
            )
            return PersonalTypingModel(handle, summary, registerCleanup = true)
        }

        val WRITTEN_KINDS = listOf(
            "auto_correct", "auto_correct_reverted", "tap_suggestion_accepted", "swipe_commit", "swipe_reverted",
            "swipe_alt_accepted", "backward_fix_accepted", "backward_alt_accepted", "suggestion_reverted",
            "next_word_accepted", "issue_chip_accepted", "panel_fix_accepted", "word_capitalized",
            "capitalize_reverted", "cross_space_merge", "synonym_chosen", "synonym_ai_chosen", "voice_commit",
        )

        const val DICTATED_KIND = "voice_commit"

        val PRESS_EVENTS = listOf("tap", "long_press", "boundary", "enter", "backspace")
        val EDIT_EVENTS = listOf(
            "swipe", "nav", "trackpad", "forward_delete", "backspace_swipe", "image_paste", "image_paste_menu",
            "png_commit", "png_paste_menu", "clip_paste",
        )
        val DOUBT_EVENTS = listOf(
            "unexpected_selection", "selection_at_known_caret", "unsynced_selection", "own_move_selection", "input_restart",
        )

        const val SENTENCE_START = ""
        const val CLAUSE_START = ","

        internal fun isAutomaticCapitals(surface: String, sentenceStart: Boolean, fieldCaps: FieldCaps): Boolean {
            if (surface.none { it.isUpperCase() }) return false
            val firstOnly = surface[0].isUpperCase() && surface.drop(1).none { it.isUpperCase() }
            val allCaps = surface.none { it.isLowerCase() }
            if (firstOnly && sentenceStart) return true
            return when (fieldCaps) {
                FieldCaps.SENTENCES -> false
                FieldCaps.WORDS -> firstOnly
                FieldCaps.CHARACTERS -> allCaps
                FieldCaps.UNKNOWN -> firstOnly || allCaps
            }
        }

        fun contextOf(text: CharSequence, at: Int = text.length): String {
            val s = text.toString()
            val res = McpheeNativeBridge.typingUtil(
                "contextOf",
                buildJsonObject {
                    put("text", JsonPrimitive(s))
                    put("at", JsonPrimitive(at))
                },
            ) ?: return SENTENCE_START
            return res.jsonPrimitive.content
        }

        internal fun startsSentence(text: String, start: Int): Boolean {
            val res = McpheeNativeBridge.typingUtil(
                "startsSentence",
                buildJsonObject {
                    put("text", JsonPrimitive(text))
                    put("start", JsonPrimitive(start))
                },
            ) ?: return false
            return res.jsonPrimitive.content == "true"
        }

        internal fun extractCleanTokensWithSurface(original: String): List<SurfaceToken> {
            val res = McpheeNativeBridge.typingUtil(
                "extractCleanTokensWithSurface",
                buildJsonObject { put("text", JsonPrimitive(original)) },
            ) ?: return emptyList()
            return McpheeNativeBridge.json.decodeFromJsonElement(res)
        }
    }
}
