package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.knowledge.PersonalFormIndex
import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import com.fuseki.mcpheekeyboard.mcphee.NativeHandleReaper
import com.fuseki.mcpheekeyboard.mcphee.SharedHunspellCache
import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.LexiconFilter
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipePoint
import com.fuseki.mcpheekeyboard.ui.TouchCalibration
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class TapSuggestion(
    val word: String,
    val autoCommit: Boolean,
    val kind: Kind,
    val label: String = word,
) {
    @Serializable
    enum class Kind {
        CONTRACTION,
        CORRECTION,
        SPLIT,
        COMPLETION,
        LITERAL,
    }
}

@Serializable
data class ActiveWordSlice(
    val word: String,
    val charsBeforeCursor: Int = word.length,
    val charsAfterCursor: Int = 0,
) {
    val isMidWord: Boolean get() = charsAfterCursor > 0
}

/**
 * Thin Kotlin shell over the canonical Rust `mcphee_typing::tap_suggester::TapWordSuggester`
 * inside `libmcphee_jni.so`.
 *
 * All candidate scoring, OSA spatial edit recovery, merged-key decoding, contraction & split
 * recovery, next-word prediction, live reading (`LiveReading`), and meant-word Bayesian scoring
 * (`MeantWord`) execute inside Rust.
 */
class TapWordSuggester private constructor(
    internal val nativeHandle: Long,
) : AutoCloseable {

    /**
     * Recognizable verified-word predicate passed to [PersonalTypingModel.Builder] so model
     * builds run 100% inside Rust with zero per-word JNI callbacks.
     */
    internal class VerifiedWordCheck(
        internal val suggesterHandle: Long,
        internal val customWords: List<String>,
        internal val ignoredWords: List<String>,
        internal val contactNames: List<String>,
    ) : (String) -> Boolean {
        override fun invoke(word: String): Boolean {
            val args = buildJsonObject {
                put("word", JsonPrimitive(word))
                put("customWords", JsonArray(customWords.map(::JsonPrimitive)))
                put("ignoredWords", JsonArray(ignoredWords.map(::JsonPrimitive)))
                put("contactNames", JsonArray(contactNames.map(::JsonPrimitive)))
            }
            return McpheeNativeBridge.tapCommand(suggesterHandle, "isVerifiedWordWithOverlay", args)?.jsonPrimitive?.boolean ?: error("MCPHEE_TAP_BOOLEAN_NULL")
        }
    }

    @Serializable
    private data class WordReadingDto(
        val word: String,
        val evidence: List<Float>,
        val lead: Float? = null,
    ) {
        fun toReading(): WordReading = WordReading(
            word = word,
            evidence = evidence.toFloatArray(),
            lead = lead ?: Float.POSITIVE_INFINITY,
        )
    }

    @Serializable
    private data class WordDecisionDto(
        val candidates: List<TapSuggestion>,
        val verdict: RuleVerdict? = null,
        val row: List<TapSuggestion>? = null,
        val readings: List<WordReadingDto>? = null,
        val continuation: ContinuationAdvice? = null,
    )

    @Serializable
    internal data class GeneralKnownStats(
        val count: Int = 0,
        val unverified: List<String> = emptyList(),
    )

    private val cleanup = NativeHandleReaper.register(this, nativeHandle, McpheeNativeBridge::destroyTapSuggester)
    private val stateLock = Any()

    @Volatile
    private var currentTouchProfile: TouchCalibration.Profile = TouchCalibration.EMPTY

    @Volatile
    private var currentLayoutGeometry: KeyGeometry = SwipeGeometry.DEFAULT_GEOMETRY

    @Volatile
    private var currentPersonalModel: PersonalTypingModel = PersonalTypingModel.EMPTY

    private var lastSyncedForms: PersonalFormIndex? = null

    // Loading forms and asking the question must be atomic across the UI and suggestion worker.
    private fun ask(question: WordQuestion, command: String, args: JsonObject) = synchronized(stateLock) {
        if (lastSyncedForms !== question.forms) {
            McpheeNativeBridge.tapCommand(
                nativeHandle,
                "updatePersonalFormIndex",
                buildJsonObject {
                    put("bundle", McpheeNativeBridge.json.encodeToJsonElement(question.forms.toBundle()))
                },
            )
            lastSyncedForms = question.forms
        }
        McpheeNativeBridge.tapCommand(nativeHandle, command, args)
    }

    fun updateTouchCalibration(profile: TouchCalibration.Profile) {
        synchronized(stateLock) {
            McpheeNativeBridge.tapCommand(
                nativeHandle,
                "updateTouchCalibration",
                buildJsonObject { put("profile", profileToJson(profile)) },
            )
            currentTouchProfile = profile
        }
    }

    fun updateLayoutGeometry(
        geometry: KeyGeometry,
        touchProfile: TouchCalibration.Profile? = null,
    ) {
        synchronized(stateLock) {
            val nextProfile = when {
                touchProfile != null -> touchProfile
                geometry != currentLayoutGeometry -> TouchCalibration.EMPTY
                else -> currentTouchProfile
            }
            McpheeNativeBridge.tapCommand(
                nativeHandle,
                "updateLayoutGeometry",
                buildJsonObject {
                    put("geomSpec", geometry.toGeometrySpecJson())
                    if (touchProfile != null) {
                        put("touchProfile", profileToJson(touchProfile))
                    }
                },
            )
            currentLayoutGeometry = geometry
            currentTouchProfile = nextProfile
        }
    }

    internal fun activeTouchCalibrationForTest(): TouchCalibration.Profile = currentTouchProfile

    internal fun calibratedKeyCenterForTest(ch: Char): SwipePoint {
        val raw = McpheeNativeBridge.tapCommand(
            nativeHandle,
            "calibratedKeyCenter",
            buildJsonObject { put("ch", JsonPrimitive(ch.lowercaseChar().toString())) },
        ) ?: throw IllegalStateException("MCPHEE_TAP_CENTER_NULL")
        val obj = raw.jsonObject
        return SwipePoint(obj["x"]!!.jsonPrimitive.float, obj["y"]!!.jsonPrimitive.float)
    }

    internal fun activeLayoutGeometryForTest(): KeyGeometry = currentLayoutGeometry

    fun updatePersonalModel(model: PersonalTypingModel) = synchronized(stateLock) {
        if (model === currentPersonalModel) return@synchronized
        McpheeNativeBridge.tapCommand(
            nativeHandle,
            "updatePersonalModel",
            buildJsonObject { put("modelHandle", JsonPrimitive(model.nativeHandle)) },
        )
        currentPersonalModel = model
    }

    fun updateUserLists(
        customWords: Collection<String>,
        ignoredWords: Collection<String>,
        contactNames: Collection<String> = emptyList(),
    ) = synchronized(stateLock) {
        McpheeNativeBridge.tapCommand(
            nativeHandle,
            "updateUserLists",
            buildJsonObject {
                put("customWords", JsonArray(customWords.map(::JsonPrimitive)))
                put("ignoredWords", JsonArray(ignoredWords.map(::JsonPrimitive)))
                put("contactNames", JsonArray(contactNames.map(::JsonPrimitive)))
            },
        )
        Unit
    }

    fun verifiedWordCheck(
        customWords: Collection<String>,
        ignoredWords: Collection<String>,
        contactNames: Collection<String>,
    ): (String) -> Boolean = VerifiedWordCheck(
        suggesterHandle = nativeHandle,
        customWords = customWords.toList(),
        ignoredWords = ignoredWords.toList(),
        contactNames = contactNames.toList(),
    )

    internal fun isVerifiedWord(rawWord: String): Boolean =
        McpheeNativeBridge.tapCommand(
            nativeHandle,
            "isVerifiedWord",
            buildJsonObject { put("word", JsonPrimitive(rawWord)) },
        )?.jsonPrimitive?.boolean ?: error("MCPHEE_TAP_BOOLEAN_NULL")

    fun isKnownWord(rawWord: String): Boolean =
        McpheeNativeBridge.tapCommand(
            nativeHandle,
            "isKnownWord",
            buildJsonObject { put("word", JsonPrimitive(rawWord)) },
        )?.jsonPrimitive?.boolean ?: error("MCPHEE_TAP_BOOLEAN_NULL")

    fun isCommonWord(lower: String): Boolean =
        McpheeNativeBridge.tapCommand(
            nativeHandle,
            "isCommonWord",
            buildJsonObject { put("lower", JsonPrimitive(lower)) },
        )?.jsonPrimitive?.boolean ?: error("MCPHEE_TAP_BOOLEAN_NULL")

    fun dictionaryFormOf(lower: String): String? {
        val res = McpheeNativeBridge.tapCommand(
            nativeHandle,
            "dictionaryFormOf",
            buildJsonObject { put("lower", JsonPrimitive(lower)) },
        )
        return if (res == null || res is JsonNull) null else res.jsonPrimitive.content
    }

    fun suggestCrossSpaceMerge(previousWord: String?, currentWord: String?): String? {
        if (previousWord.isNullOrEmpty() || currentWord.isNullOrEmpty()) return null
        val res = McpheeNativeBridge.tapCommand(
            nativeHandle,
            "suggestCrossSpaceMerge",
            buildJsonObject {
                put("previousWord", JsonPrimitive(previousWord))
                put("currentWord", JsonPrimitive(currentWord))
            },
        )
        return if (res == null || res is JsonNull) null else res.jsonPrimitive.content
    }

    fun predictNextWords(previousWord: String?, maxResults: Int = 3): List<String> {
        if (previousWord.isNullOrBlank() || maxResults <= 0) return emptyList()
        val res = McpheeNativeBridge.tapCommand(
            nativeHandle,
            "predictNextWords",
            buildJsonObject {
                put("previousWord", JsonPrimitive(previousWord))
                put("maxResults", JsonPrimitive(maxResults))
            },
        ) ?: error("MCPHEE_TAP_PREDICTIONS_NULL")
        return McpheeNativeBridge.json.decodeFromJsonElement(res)
    }

    fun isUndecidedWord(
        rawWord: String,
        presses: List<TapStreamBuffer.Entry>,
        lettersFollow: Boolean,
        offered: List<String> = emptyList(),
    ): Boolean {
        val args = buildJsonObject {
            put("rawWord", JsonPrimitive(rawWord))
            put("presses", pressesToJson(presses))
            put("lettersFollow", JsonPrimitive(lettersFollow))
            put("offered", JsonArray(offered.map(::JsonPrimitive)))
        }
        return McpheeNativeBridge.tapCommand(nativeHandle, "isUndecidedWord", args)?.jsonPrimitive?.boolean ?: error("MCPHEE_TAP_BOOLEAN_NULL")
    }

    fun isInitial(question: WordQuestion): Boolean {
        if (question.word.length != 1) return false
        val args = buildJsonObject {
            put("question", questionToJson(question))
        }
        return ask(question, "isInitial", args)?.jsonPrimitive?.boolean ?: error("MCPHEE_TAP_BOOLEAN_NULL")
    }

    internal fun goesOnFromWord(word: String, question: WordQuestion): Boolean {
        val args = buildJsonObject {
            put("word", JsonPrimitive(word))
            put("question", questionToJson(question))
        }
        return ask(question, "goesOnFromWord", args)?.jsonPrimitive?.boolean ?: error("MCPHEE_TAP_BOOLEAN_NULL")
    }

    internal fun oddsEstimates(word: String, textBefore: String): FloatArray {
        val res = McpheeNativeBridge.tapCommand(
            nativeHandle,
            "oddsEstimates",
            buildJsonObject {
                put("word", JsonPrimitive(word))
                put("textBefore", JsonPrimitive(textBefore))
            },
        ) ?: error("MCPHEE_TAP_ODDS_NULL")
        return McpheeNativeBridge.json.decodeFromJsonElement<List<Float>>(res).toFloatArray()
    }

    internal fun generalKnownStatsForTest(): GeneralKnownStats {
        val res = McpheeNativeBridge.tapCommand(nativeHandle, "generalKnownStats")
            ?: error("MCPHEE_TAP_STATS_NULL")
        return McpheeNativeBridge.json.decodeFromJsonElement(res)
    }

    fun read(question: WordQuestion, kept: KeptWords, mayChangeEarlier: Boolean = true): String? {
        if (!question.mayChange || question.presses.isEmpty()) return null
        val args = buildJsonObject {
            put("question", questionToJson(question))
            put("keptWords", JsonArray(kept.words.map(::JsonPrimitive)))
            put("mayChangeEarlier", JsonPrimitive(mayChangeEarlier))
        }
        val res = ask(question, "read", args)
        return if (res == null || res is JsonNull) null else res.jsonPrimitive.content
    }

    fun decide(
        question: WordQuestion,
        seenWords: Set<String>,
        maxResults: Int = ROW_WORDS,
        readings: MutableList<WordReading>? = null,
        includeRow: Boolean = false,
    ): WordDecision {
        val seenList = seenWords.toList()
        val args = buildJsonObject {
            put("question", questionToJson(question))
            put("seenWords", JsonArray(seenList.map(::JsonPrimitive)))
            put("maxResults", JsonPrimitive(maxResults))
            put("wantReadings", JsonPrimitive(readings != null))
            put("includeRow", JsonPrimitive(includeRow))
        }
        val raw = ask(question, "decide", args)
            ?: throw IllegalStateException("MCPHEE_TAP_DECIDE_NULL")
        val dto = McpheeNativeBridge.json.decodeFromJsonElement<WordDecisionDto>(raw)
        if (readings != null && dto.readings != null) {
            for (r in dto.readings) readings.add(r.toReading())
        }
        val eagerRow = if (includeRow) {
            dto.row ?: throw IllegalStateException("MCPHEE_TAP_ROW_NULL")
        } else {
            null
        }
        return WordDecision(
            question = question,
            candidates = dto.candidates,
            verdict = dto.verdict,
            continuation = dto.continuation,
        ) {
            eagerRow ?: run {
                val rowArgs = buildJsonObject {
                    put("question", questionToJson(question))
                    put("seenWords", JsonArray(seenList.map(::JsonPrimitive)))
                    put("maxResults", JsonPrimitive(maxResults))
                    put("wantReadings", JsonPrimitive(false))
                    put("includeRow", JsonPrimitive(true))
                }
                val rowRaw = ask(question, "decide", rowArgs)
                    ?: throw IllegalStateException("MCPHEE_TAP_ROW_NULL")
                val rowDto = McpheeNativeBridge.json.decodeFromJsonElement<WordDecisionDto>(rowRaw)
                rowDto.row ?: throw IllegalStateException("MCPHEE_TAP_ROW_NULL")
            }
        }
    }

    override fun close() {
        cleanup.freeOnce()
    }

    companion object {
        const val ROW_WORDS = 4
        private val characters by lazy { checkNotNull(McpheeNativeBridge.typingUtil("wordCharacters")).jsonObject }
        private val wordChars by lazy { characters.getValue("letters").jsonPrimitive.content.toSet() }
        private val joiningChars by lazy { characters.getValue("joins").jsonPrimitive.content.toSet() }
        val MAX_ACTIVE_WORD_CHARS: Int get() = characters.getValue("maxActive").jsonPrimitive.int

        internal fun isWordChar(ch: Char): Boolean = ch in wordChars

        fun wordRunStart(text: CharSequence): Int {
            var start = text.length
            while (start > 0 && isWordChar(text[start - 1])) start--
            return start
        }

        fun joinsRunToToken(ch: Char): Boolean =
            ch in joiningChars

        fun continuesWord(ch: Char): Boolean = isWordChar(ch) || joinsRunToToken(ch)

        fun extractActiveWord(
            textBeforeCursor: String,
            textAfterCursor: String,
            formIndex: PersonalFormIndex = PersonalFormIndex.EMPTY,
        ): ActiveWordSlice? {
            // Bound JNI copy to a safe window around the cursor (O(1) even in huge documents).
            val maxPunct = if (formIndex.isEmpty) 0 else formIndex.punctuatedProtectedForms().maxOfOrNull { it.length } ?: 0
            val beforeWindow = maxOf(MAX_ACTIVE_WORD_CHARS + 4, maxPunct + 4)
            val afterWindow = MAX_ACTIVE_WORD_CHARS + 4
            var bStart = (textBeforeCursor.length - beforeWindow).coerceAtLeast(0)
            if (bStart > 0 && Character.isLowSurrogate(textBeforeCursor[bStart])) bStart--
            var aEnd = textAfterCursor.length.coerceAtMost(afterWindow)
            if (aEnd < textAfterCursor.length && aEnd > 0 && Character.isHighSurrogate(textAfterCursor[aEnd - 1])) aEnd++

            val beforeSlice = if (bStart == 0) textBeforeCursor else textBeforeCursor.substring(bStart)
            val afterSlice = if (aEnd == textAfterCursor.length) textAfterCursor else textAfterCursor.substring(0, aEnd)

            val args = buildJsonObject {
                put("before", JsonPrimitive(beforeSlice))
                put("after", JsonPrimitive(afterSlice))
                if (!formIndex.isEmpty) {
                    put("bundle", McpheeNativeBridge.json.encodeToJsonElement(formIndex.toBundle()))
                }
            }
            val res = McpheeNativeBridge.typingUtil("extractActiveWord", args)
            return if (res == null || res is JsonNull) null else McpheeNativeBridge.json.decodeFromJsonElement(res)
        }

        fun extractContextWords(textBeforeActiveWord: String): Set<String> {
            if (textBeforeActiveWord.isEmpty()) return emptySet()
            val res = McpheeNativeBridge.typingUtil(
                "extractContextWords",
                buildJsonObject { put("text", JsonPrimitive(textBeforeActiveWord)) },
            ) ?: error("MCPHEE_TAP_CONTEXT_NULL")
            return McpheeNativeBridge.json.decodeFromJsonElement<List<String>>(res).toCollection(LinkedHashSet())
        }

        internal fun osaDistanceMax2(a: String, b: String): Int {
            val res = McpheeNativeBridge.typingUtil(
                "osaDistanceMax2",
                buildJsonObject {
                    put("a", JsonPrimitive(a))
                    put("b", JsonPrimitive(b))
                },
            ) ?: error("MCPHEE_TAP_DISTANCE_NULL")
            return res.jsonPrimitive.int
        }

        internal fun fromShared(
            shared: SharedHunspellCache.LoadedDict,
            ruleText: String,
            webListText: String,
            oneLetterWordsText: String,
        ): TapWordSuggester {
            val geom = SwipeGeometry.DEFAULT_GEOMETRY
            val handle = McpheeNativeBridge.createTapSuggesterFromShared(
                sharedHandle = shared.sharedAssetsHandle,
                ruleJson = ruleText,
                webListText = webListText,
                oneLetterText = oneLetterWordsText,
                geomSpecJson = geom.toGeometrySpecJson().toString(),
            )
            return TapWordSuggester(handle)
        }

        fun fromAssets(
            en30kText: String,
            bigramsText: String,
            lexiconFilter: LexiconFilter,
            rule: MeantWordRule,
            commonNamesText: String = "",
            webListText: String = "",
            oneLetterWordsText: String = "",
        ): TapWordSuggester {
            val geom = SwipeGeometry.DEFAULT_GEOMETRY
            val handle = McpheeNativeBridge.createTapSuggesterFromAssets(
                en30kText = en30kText,
                bigramsText = bigramsText,
                hunspellHandle = lexiconFilter.hunspellHandle,
                ruleJson = rule.rawText,
                commonNamesText = commonNamesText,
                webListText = webListText,
                oneLetterText = oneLetterWordsText,
                geomSpecJson = geom.toGeometrySpecJson().toString(),
            )
            return TapWordSuggester(handle)
        }

        internal fun pressesToJson(presses: List<TapStreamBuffer.Entry>): JsonArray = JsonArray(
            presses.map { p ->
                buildJsonObject {
                    put("ch", JsonPrimitive(p.ch.toString()))
                    if (p.point != null) {
                        put(
                            "point",
                            buildJsonObject {
                                put("x", JsonPrimitive(p.point.x))
                                put("y", JsonPrimitive(p.point.y))
                            },
                        )
                    }
                    put("isSpace", JsonPrimitive(p.isSpace))
                    put("key", JsonPrimitive(p.key.toString()))
                    put("wasRead", JsonPrimitive(p.wasRead))
                    put("chosen", JsonPrimitive(p.chosen))
                    put("whole", JsonPrimitive(p.whole))
                    put("again", JsonPrimitive(p.again))
                    put("isOnlyLetter", JsonPrimitive(p.isOnlyLetter))
                    put("typed", JsonPrimitive(p.typed))
                }
            },
        )

        private fun questionToJson(question: WordQuestion): JsonObject = buildJsonObject {
            put("word", JsonPrimitive(question.word))
            put("previous", JsonPrimitive(question.previous))
            put("isLetterHere", JsonPrimitive(question.isLetterHere))
            put("presses", pressesToJson(question.presses))
            put("mayChange", JsonPrimitive(question.mayChange))
            put("lettersFollow", JsonPrimitive(question.lettersFollow))
            put("kept", JsonPrimitive(question.kept))
            put("automaticCapitals", JsonPrimitive(question.automaticCapitals))
            put("expandsShorthands", JsonPrimitive(question.expandsShorthands))
            put("literal", JsonPrimitive(question.literal))
            put("profile", JsonPrimitive(question.profile))
        }

        private fun profileToJson(profile: TouchCalibration.Profile): JsonObject = buildJsonObject {
            put(
                "aims",
                JsonArray(
                    profile.aims.map { a ->
                        buildJsonObject {
                            put("shiftX", JsonPrimitive(a.shiftX))
                            put("shiftY", JsonPrimitive(a.shiftY))
                            put("spreadX", JsonPrimitive(a.spreadX))
                            put("spreadY", JsonPrimitive(a.spreadY))
                        }
                    },
                ),
            )
            put("presses", JsonPrimitive(profile.presses))
            put("geometryKey", JsonPrimitive(profile.geometryKey))
            put(
                "spaceReach",
                buildJsonObject {
                    put("count", JsonPrimitive(profile.spaceReach.count))
                    put("meanX", JsonPrimitive(profile.spaceReach.meanX))
                    put("stdX", JsonPrimitive(profile.spaceReach.stdX))
                },
            )
        }
    }
}
