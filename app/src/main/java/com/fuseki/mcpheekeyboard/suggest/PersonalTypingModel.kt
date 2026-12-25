package com.fuseki.mcpheekeyboard.suggest

import android.text.InputType
import com.fuseki.mcpheekeyboard.knowledge.TypedCounts
import com.fuseki.mcpheekeyboard.mcphee.McPheeSpec
import com.fuseki.mcpheekeyboard.swipe.LexiconConstants
import com.fuseki.mcpheekeyboard.writing.WritingArchiveHelper
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

/**
 * Pure-Kotlin on-device personal language, proper-noun, collision-preference, and error model
 * trained strictly from the user's own organic typing: the words the keyboard wrote in this phone's
 * fields ([Builder.addKeyEvent]), never a reopened or pasted text around them nor a dictated word
 * that is in doubt ([Builder.addDictation]), plus counts of the words the user wrote in sent mail
 * ([Builder.addTypedElsewhere]).
 *
 * Verified words train unigrams and bigrams. Unknown words (including mixed-case proper nouns like
 * `SpaceX` and hyphenated/alphanumeric terms like `GPT-6`) need three independent sessions, plus
 * varied contexts or an applied undo, before promoting into [learnedWords] while preserving their
 * majority observed casing ([displayForLearnedWord]). Pairwise collision preferences (`B` chosen over
 * higher-ranked `A`, or `A` reverted in favor of `B`) accumulate with recency decay so preferences
 * reorder merged-key collisions automatically and reverse smoothly if usage changes.
 */
class PersonalTypingModel private constructor(
    private val unigramCounts: Map<String, Int>,
    /** By the word before ([contextOf]), what followed it in the same sentence and how often. */
    private val bigramCounts: Map<String, Map<String, Int>>,
    private val charConfusions: IntArray, // 26 * 26: [typed * 26 + target]
    private val verifiedCorrections: Map<String, VerifiedCorrection>,
    /** Recomputed from telemetry, never copied to the persistent user dictionary. */
    val learnedWords: Set<String>,
    /** The usual form of each learned word that is not written in lowercase (`"spacex" -> "SpaceX"`). */
    private val learnedWordDisplay: Map<String, String>,
    /** The words counted that no list has: the learned ones, and those seen in one context only. No pair has one. */
    private val unlistedWords: Set<String>,
    /** The words counted, by their letters ([letterOrderOf]), and those that followed each word before them. */
    internal val words: List<String>,
    internal val wordsAfter: Map<String, List<String>>,
    /** Ordered pair `(lowA, lowB)` (`lowA < lowB`) -> `(weightedWinsA, weightedWinsB)`. */
    private val pairwiseCollisionStats: Map<Pair<String, String>, Pair<Double, Double>>,
    /** The words the user put in place of dictated ones, as typed, the newest first. */
    val mendedWords: List<String>,
    /** The words the user typed in at least [TEXTS_TO_LEARN] texts, and [learnedWords], in lowercase, the most used first. */
    val wordsOfSeveralTexts: List<String>,
    val sessionCount: Int,
    val totalTokens: Int,
) {
    val isReady: Boolean
        get() = totalTokens > 0 || verifiedCorrections.isNotEmpty() || charConfusionTotal > 0 || pairwiseCollisionStats.isNotEmpty()

    val hasCollisionPreferences: Boolean get() = pairwiseCollisionStats.isNotEmpty()

    private val charConfusionTotal: Int = charConfusions.sum()

    /** How often any word followed each of the words of [bigramCounts]. */
    private val followed: Map<String, Int> = bigramCounts.mapValues { (_, next) -> next.values.sum() }

    /** How often the user wrote [wordLower]. */
    fun uses(wordLower: String): Int = unigramCounts[wordLower] ?: 0

    /** The share of the user's words that are [wordLower]. */
    fun wordShare(wordLower: String): Float = if (totalTokens == 0) 0f else uses(wordLower).toFloat() / totalTokens

    /** How many words the user wrote after [previous] ([contextOf]). */
    fun usesAfter(previous: String): Int = followed[previous] ?: 0

    /** The share of the words after [previous] ([contextOf]) that are [wordLower]. */
    fun pairShare(previous: String, wordLower: String): Float {
        val times = bigramCounts[previous]?.get(wordLower) ?: return 0f
        return times.toFloat() / followed.getValue(previous)
    }

    /** How the user usually writes a learned word, null for any other word. */
    fun displayForLearnedWord(wordLower: String): String? =
        if (wordLower in learnedWords) learnedWordDisplay[wordLower] ?: wordLower else null

    /** This model without the words among [removed] that it took from the user's text: the text still contains them. */
    fun without(removed: Set<String>): PersonalTypingModel {
        val gone = unlistedWords.filterTo(HashSet()) { it in removed }
        val mended = mendedWords.filterNot { it.lowercase(Locale.US) in removed }
        val ofSeveralTexts = wordsOfSeveralTexts.filterNot { it in removed }
        if (gone.isEmpty() && mended == mendedWords && ofSeveralTexts == wordsOfSeveralTexts) return this
        return PersonalTypingModel(
            unigramCounts - gone, bigramCounts, charConfusions, verifiedCorrections, learnedWords - gone, learnedWordDisplay - gone,
            unlistedWords - gone, words.filter { it !in gone }, wordsAfter, pairwiseCollisionStats, mended, ofSeveralTexts, sessionCount,
            totalTokens = totalTokens - gone.sumOf(::uses),
        )
    }

    /**
     * How many bits likelier than in general English, where it has [rank], the user's own uses make
     * [wordLower]. The uses and the general share of the word (about 1 / 8(rank + 10) of all words)
     * are one estimate, in which general English counts as [GENERAL_ENGLISH_WORDS] words the user typed.
     */
    fun usageBits(wordLower: String, rank: Int, leastUses: Int = 0): Float {
        val uses = maxOf(unigramCounts[wordLower] ?: 0, leastUses)
        if (uses == 0) return 0f
        return (ln(1.0 + uses * 8.0 * (rank + 10) / GENERAL_ENGLISH_WORDS) / ln(2.0)).toFloat()
    }

    internal fun bigramCount(prevLower: String, wordLower: String): Int = bigramCounts[prevLower]?.get(wordLower) ?: 0

    /** Bayesian log-boost (in score bits to subtract) for words the user actually writes, as swipes score them. */
    fun unigramBoostBits(wordLower: String): Float {
        val c = unigramCounts[wordLower] ?: return 0f
        if (c <= 0) return 0f
        return (ln(1.0 + c.toDouble()).toFloat() * 0.52f).coerceAtMost(MAX_UNIGRAM_BOOST)
    }

    /** Bayesian log-boost (in score bits to subtract) for `(prevLower, wordLower)` pairs the user writes. */
    fun bigramBoostBits(prevLower: String?, wordLower: String): Float {
        if (prevLower.isNullOrEmpty()) return 0f
        val nextMap = bigramCounts[prevLower] ?: return 0f
        val c = nextMap[wordLower] ?: return 0f
        if (c <= 0) return 0f
        return (ln(1.0 + c.toDouble()).toFloat() * 0.85f).coerceAtMost(MAX_BIGRAM_BOOST)
    }

    /**
     * Signed recency-weighted Bayesian preference (in bits) of [candLower] over [otherLower].
     * Positive means the user has consistently chosen [candLower] over [otherLower]; negative
     * means the reverse. Strictly antisymmetric (`f(u, v) == -f(v, u)`).
     */
    fun signedPairwisePreferenceBits(candLower: String, otherLower: String): Float {
        if (candLower == otherLower || pairwiseCollisionStats.isEmpty()) return 0f
        val (key, candIsFirst) = if (candLower < otherLower) {
            (candLower to otherLower) to true
        } else {
            (otherLower to candLower) to false
        }
        val stats = pairwiseCollisionStats[key] ?: return 0f
        val winsCand = if (candIsFirst) stats.first else stats.second
        val winsOther = if (candIsFirst) stats.second else stats.first
        val total = winsCand + winsOther
        if (total < MIN_COLLISION_WEIGHT) return 0f
        val net = winsCand - winsOther
        if (abs(net) < 0.75) return 0f
        val raw = ln((winsCand + 1.0) / (winsOther + 1.0)).toFloat() * COLLISION_PREF_SCALE
        return raw.coerceIn(-MAX_COLLISION_PREF_BITS, MAX_COLLISION_PREF_BITS)
    }

    /** Top next-word predictions learned from the user's own phrasing. */
    fun topNextWords(prevLower: String?, limit: Int = 3): List<String> {
        if (prevLower.isNullOrEmpty() || limit <= 0) return emptyList()
        val nextMap = bigramCounts[prevLower] ?: return emptyList()
        if (nextMap.isEmpty()) return emptyList()
        return nextMap.entries
            .asSequence()
            .filter { it.value >= 2 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { it.key }
            .toList()
    }

    /**
     * Smooth substitution-cost discount (in score bits) when the user frequently mistypes
     * [typedChar] instead of [targetChar]. Generalizes across every word in the dictionary.
     */
    fun substitutionCostDiscount(typedChar: Char, targetChar: Char): Float {
        val t = typedChar.lowercaseChar()
        val g = targetChar.lowercaseChar()
        if (t !in 'a'..'z' || g !in 'a'..'z' || t == g) return 0f
        val count = charConfusions[(t - 'a') * 26 + (g - 'a')]
        if (count <= 0) return 0f
        return ((count.toFloat() / (count + 3f)) * 0.65f).coerceAtMost(MAX_CONFUSION_DISCOUNT)
    }

    /** Verified personal typo -> target pair (with acceptance count), or null if unseen/reverted. */
    fun verifiedCorrection(rawLower: String): VerifiedCorrection? = verifiedCorrections[rawLower]

    /**
     * A typo's learned correction: [target] in lowercase, [display] the casing most of its accepts
     * show (null when unknown: no accept shows one, for example only capitals copied from the typed
     * word, or none has a majority), and [count] accepts.
     */
    data class VerifiedCorrection(val target: String, val display: String?, val count: Int)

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

    enum class TextSource {
        DRAFT_COMMIT,
        LEGACY_SESSION_CLOSE_DRAFT,
        SESSION_FINAL_TEXT,
    }

    /** What the text's field capitalized by itself, so that those capitals say nothing about a word's casing. */
    enum class FieldCaps {
        /** Only where a sentence starts, as in every field: typed there or not, it is the convention. */
        SENTENCES,
        /** Every word's first letter (names, titles). */
        WORDS,
        /** Every letter. */
        CHARACTERS,
        /** The field's type is not known, so no capital of a whole word or its first letter is evidence. */
        UNKNOWN,
        ;

        /**
         * The rule whose automatic capitals are those of either rule, for a text typed under both (one
         * message across sessions whose fields capitalized differently): a capital counts as chosen
         * only if neither rule could have put it there ([isAutomaticCapitals]).
         */
        fun union(other: FieldCaps): FieldCaps = when {
            this == other -> this
            this == SENTENCES -> other
            other == SENTENCES -> this
            else -> UNKNOWN
        }

        companion object {
            /**
             * The capitals a session's field put there by itself: [inputType] is its editor's type
             * (null when the session row is missing), [autoCapEnabled] the keyboard's automatic
             * capitals setting then (null when not recorded, so it may have been on).
             */
            fun of(inputType: Int?, autoCapEnabled: Boolean?): FieldCaps = when {
                inputType == null -> UNKNOWN
                autoCapEnabled == false -> SENTENCES
                // The capitalization flags share bits with other classes' flags (a signed number).
                inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT -> SENTENCES
                inputType and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0 -> CHARACTERS
                inputType and InputType.TYPE_TEXT_FLAG_CAP_WORDS != 0 -> WORDS
                else -> SENTENCES
            }
        }
    }

    /** The letters taps typed on a board, and those of them on keys that carry several letters. */
    class TappedLetters(private val typed: Set<Char>, private val onMergedKeys: Set<Char>) {
        /** True when taps alone may have typed [word]: then it can be only the keys pressed, and no word. */
        fun mayBeOnlyKeys(word: String): Boolean {
            val letters = word.filter { it in 'a'..'z' }
            return letters.all { it in typed } && letters.any { it in onMergedKeys }
        }
    }

    /**
     * The tokens one session's presses typed that the editor never contradicted, each passed to
     * [count] when it ends.
     *
     * The presses' text is kept from the session's start or the last edit event ([EDIT_EVENTS]). The
     * editor's word recorded with a press proves nothing when empty. Otherwise it must be the word that
     * text ended with at this press or, because the keyboard updates the word it knows only after
     * scoring, at an earlier press of the same word, no earlier than the press the last recorded word
     * matched: the word the keyboard knows only moves forward. If it is neither, but the text ends with
     * it from inside letters the presses typed, something they did not type (an accepted suggestion, a
     * correction) changed the text before it, and the letters before it are dropped. Any other word
     * means the editor holds text the presses did not type, so the token being typed is not counted.
     * Nor is one whose last recorded word was an earlier press's: a paste no key event shows can bring
     * back an earlier word, and only a word that is the text now shows the token whole. Backspace erases
     * a character of the token being typed; with none, it may undo a correction or a swipe, so the
     * presses' text starts over.
     * `scripts/backfill-personal-dict.py` (`TypedTokens`) uses the same rule.
     */
    internal class TypedTokens(private val count: (String) -> Unit) {
        /** What the presses typed. */
        private val text = StringBuilder()

        /** The characters of [text] whose token was contradicted. */
        private val contradicted = java.util.BitSet()

        /** The token being typed was contradicted. */
        private var bad = false

        /** Where [text] stood when the word being typed began. */
        private var start = 0

        /** The part of [text] after [start] at each press since then; the last is the text now. */
        private val since = arrayListOf("")

        /** The first of [since] a recorded word may still be. */
        private var seen = 0

        /** The last recorded word was the text now; null while none was recorded. */
        private var fresh: Boolean? = null

        fun clear() {
            text.setLength(0)
            contradicted.clear()
            bad = false
            start = 0
            since.clear()
            since.add("")
            seen = 0
            fresh = null
        }

        private fun tokenStart(): Int {
            var i = text.length
            while (i > 0 && text[i - 1] in TOKEN_CHARS) i--
            return i
        }

        /**
         * Whether the text before [start], followed by [part], ends with [word]: null if not, else
         * whether [word] starts a word there (no letter or apostrophe before it).
         */
        private fun ends(part: String, word: String): Boolean? {
            val k = word.length - part.length
            val before: Char?
            if (k <= 0) {
                if (!part.endsWith(word)) return null
                before = if (k < 0) part[part.length - word.length - 1] else if (start > 0) text[start - 1] else null
            } else {
                if (k > start || !word.endsWith(part) || (0 until k).any { text[start - k + it] != word[it] }) return null
                before = if (start > k) text[start - k - 1] else null
            }
            return before == null || before !in WORD_CHARS
        }

        private fun restart() {
            start = text.length
            since.clear()
            since.add("")
            seen = 0
        }

        /**
         * The field may have changed without a press, so the token being typed, or the next one if none
         * is, may hold text the presses did not type: it does not count. A later recorded word that fits
         * does not show the token whole, since the change may have put the same letters there.
         */
        fun doubt() {
            contradicted.set(tokenStart(), text.length)
            bad = true
        }

        fun endToken() {
            val i = tokenStart()
            val firstContradicted = contradicted.nextSetBit(i)
            if (i < text.length && (firstContradicted == -1 || firstContradicted >= text.length) && fresh != false) {
                count(text.substring(i))
            }
            bad = false
            fresh = null
        }

        /** One press of [PRESS_EVENTS], with the editor's word before the caret as `key_events` records it. */
        fun press(eventType: String, label: String?, word: String?) {
            require(eventType in PRESS_EVENTS) { "NOT_A_PRESS $eventType" }
            if (!word.isNullOrEmpty()) {
                val found = since.subList(seen, since.size).map { ends(it, word) }
                when {
                    true in found -> {
                        seen += found.indexOf(true)
                        fresh = found.last() == true
                    }
                    found.last() == false -> {
                        val p = text.length - word.length
                        val kept = contradicted.get(p, maxOf(p, contradicted.length()))
                        text.delete(0, p)
                        contradicted.clear()
                        contradicted.or(kept)
                        restart()
                        fresh = true
                    }
                    false in found -> {
                        seen += found.indexOf(false)
                        fresh = false
                    }
                    else -> {
                        contradicted.set(tokenStart(), text.length)
                        bad = true
                    }
                }
            }
            when {
                eventType == "backspace" -> {
                    if (tokenStart() == text.length) {
                        clear()
                        return
                    }
                    text.setLength(text.length - 1)
                    contradicted.clear(text.length)
                    if (text.length < start) restart() else since.add(text.substring(start))
                }
                (eventType == "tap" || eventType == "long_press") && label != null && label.length == 1 && label[0] in TOKEN_CHARS -> {
                    val continues = text.isNotEmpty() && text[text.length - 1] in TOKEN_CHARS
                    if (bad || (continues && contradicted.get(text.length - 1))) contradicted.set(text.length)
                    text.append(label)
                    since.add(text.substring(start))
                }
                else -> {
                    endToken()
                    text.append(if (eventType == "enter") "\n" else checkNotNull(label) { "KEY_EVENT_WITHOUT_LABEL $eventType" })
                    restart()
                }
            }
        }
    }

    class Builder(
        private val isVerifiedWord: (String) -> Boolean,
    ) {
        private data class PendingCorrection(
            val kind: String,
            val beforeLow: String,
            /** The word as typed, whose capitals the correction copied. */
            val beforeRaw: String,
            val afterDisplay: String,
            val afterLow: String,
            val operationId: String?,
            val sessionId: Long?,
            val offeredLower: List<String>,
            val chosenRank: Int?,
        )

        private data class PairEvent(
            val winnerIsFirst: Boolean,
            val weight: Double,
        )

        private val sessionUnigramCounts = HashMap<String, Int>(1024)

        private class Evidence {
            val sessions = HashSet<Long>()
            val contexts = HashSet<Pair<String?, String?>>()
            val surfaceCounts = HashMap<String, Int>(2)
        }

        private val unknown = HashMap<String, Evidence>()
        private val lastDraftBySession = HashMap<Long, String>()

        /** A text to count at [build]: [sessions] are those whose written words it may use. */
        private class PendingText(
            val sidKey: Long,
            val sessions: Set<Long>,
            val text: String,
            val fieldCaps: FieldCaps,
            val boards: Set<TappedLetters>,
        )

        /**
         * Texts to count at [build], in the order first added: each message's latest draft (keyed by
         * its id) and each text of no message (keyed by itself). The order decides which text a
         * written word vouches for.
         */
        private val pendingTexts = LinkedHashMap<Any, PendingText>()
        private val sessionsByMessage = HashMap<String, HashSet<Long>>()
        /** The capitals rule of each message, joined over its sessions' fields ([FieldCaps.union]). */
        private val capsByMessage = HashMap<String, FieldCaps>()

        /** Who wrote a word: the user with taps, keys and picks ([addKeyEvent]), or a recognizer, which may have left it in doubt. */
        private enum class Writer { USER, RECOGNIZER, RECOGNIZER_IN_DOUBT }

        /** How many times each of them wrote each word (lowercase), by session. */
        private val written = Writer.entries.associateWith { HashMap<Long, HashMap<String, Int>>() }

        /** The words of a dictation, and whether nothing stood before and after them when it was inserted. */
        private class Dictation(val words: List<String>, val beganText: Boolean, val endedText: Boolean)

        /** Per session, its dictations in their order. */
        private val dictations = HashMap<Long, ArrayList<Dictation>>()

        /** What replaced dictated words, by the word in lowercase, the newest last. */
        private val mended = LinkedHashMap<String, String>()

        /**
         * In how many texts the user typed each verified word. Dictated ones are left out: these words go to the recognizer,
         * which would write a misheard one all the more.
         */
        private val textsWith = HashMap<String, Int>(1024)

        /** Per session, the tokens its presses typed. */
        private val typedTokens = HashMap<Long, TypedTokens>()
        private val distinctSessions = HashSet<Long>()
        private val bigramCounts = HashMap<String, HashMap<String, Int>>(1024)
        private val pendingAccepts = ArrayList<PendingCorrection>()
        /** The corrections that were taken back, by their operation, each with the word that was given back (lowercase), where the row says it. */
        private val takenBack = HashMap<String, String?>()
        private val legacyRevertPairCounts = HashMap<Pair<String, String>, Int>()
        private var syntheticSessionSeq = 0L
        private var sessionTotalTokens = 0

        /**
         * One key event of session [sessionId] of [PRESS_EVENTS], [EDIT_EVENTS] or [DOUBT_EVENTS], in
         * the order recorded, with `key_events.active_word_before`: the tokens its presses typed are
         * written ([TypedTokens]). `scripts/backfill-personal-dict.py` (`written_words`) uses the same rule.
         */
        fun addKeyEvent(sessionId: Long, eventType: String, label: String?, activeWordBefore: String?) {
            val tokens = typedTokens.getOrPut(sessionId) { TypedTokens { count(sessionId, Writer.USER, wordsOf(it)) } }
            if (eventType in EDIT_EVENTS) {
                tokens.endToken()
                tokens.clear()
            } else if (eventType in DOUBT_EVENTS) {
                tokens.doubt()
            } else {
                tokens.press(eventType, label, activeWordBefore)
            }
        }

        /** Text an applied correction of a [WRITTEN_KINDS] kind wrote in session [sessionId]. */
        fun addWrite(sessionId: Long, afterWord: String?) = count(sessionId, Writer.USER, wordsOf(afterWord))

        /**
         * Text an applied dictation wrote in session [sessionId] between [before] and [after], null where that is not known.
         * Its words count like typed ones, except those at the places [inDoubt], counted from 0 over what spaces separate:
         * the recognizer showed these and never finished them, so they may be misheard, and teach nothing.
         */
        fun addDictation(sessionId: Long, text: String, inDoubt: List<Int>, before: String?, after: String?) {
            val (unfinished, finished) = WritingArchiveHelper.wordsOf(text).withIndex().partition { it.index in inDoubt }
            count(sessionId, Writer.RECOGNIZER, wordsOf(finished.joinToString(" ") { it.value }))
            count(sessionId, Writer.RECOGNIZER_IN_DOUBT, wordsOf(unfinished.joinToString(" ") { it.value }))
            dictations.getOrPut(sessionId) { ArrayList() }.add(Dictation(wordsOf(text), before?.isBlank() == true, after?.isBlank() == true))
        }

        private fun wordsOf(fragment: String?): List<String> =
            extractCleanTokensWithSurface(fragment.orEmpty(), McPheeSpec.get().coreExclusionRegex).map { it.lower }

        private fun count(sessionId: Long, writer: Writer, words: List<String>) {
            val counts = written.getValue(writer).getOrPut(sessionId) { HashMap() }
            for (word in words) counts[word] = (counts[word] ?: 0) + 1
        }

        /**
         * Who wrote each of [tokens], null where the keyboard did not: each word written vouches for one use, in the first
         * text that has it, taken from the earliest of the [sessions]. A word in doubt does so only where no other can.
         */
        private fun writersOf(tokens: List<SurfaceToken>, sessions: List<Long>): List<Writer?> {
            fun take(sessionId: Long, writer: Writer, word: String): Writer? {
                val counts = written.getValue(writer)[sessionId] ?: return null
                val left = counts[word] ?: 0
                if (left == 0) return null
                counts[word] = left - 1
                return writer
            }
            return tokens.map { token ->
                sessions.firstNotNullOfOrNull { take(it, Writer.USER, token.lower) ?: take(it, Writer.RECOGNIZER, token.lower) }
                    ?: sessions.firstNotNullOfOrNull { take(it, Writer.RECOGNIZER_IN_DOUBT, token.lower) }
            }
        }

        /**
         * A field's text. The phone records the field's whole content, which can hold a reopened
         * document or a paste, so only the words the keyboard wrote in the text's sessions
         * ([addKeyEvent], [addWrite], [addDictation]) are counted, each as often as it was written; the
         * others break the text there. Texts are counted at [build].
         */
        fun addSessionText(
            finalText: String?,
            sessionId: Long? = null,
            source: TextSource = TextSource.DRAFT_COMMIT,
            messageId: String? = null,
            fieldCaps: FieldCaps = FieldCaps.SENTENCES,
            board: TappedLetters? = null,
        ) {
            if (finalText.isNullOrBlank()) return
            val trimmed = finalText.trim()
            if (trimmed.isEmpty()) return
            val realSid = sessionId != null && sessionId > 0L
            val sidKey = if (realSid) {
                sessionId
            } else {
                --syntheticSessionSeq
            }
            val previous = if (realSid) lastDraftBySession.put(sidKey, trimmed) else null
            val fromClose = source != TextSource.DRAFT_COMMIT
            if (fromClose && previous == trimmed) return
            val msgKey = messageId?.trim()?.takeIf { it.isNotEmpty() && !(fromClose && previous != null) }
            if (msgKey != null) {
                val sessions = sessionsByMessage.getOrPut(msgKey) { HashSet() }.apply { add(sidKey) }
                val messageCaps = capsByMessage.merge(msgKey, fieldCaps, FieldCaps::union) ?: fieldCaps
                // A message can go on in another session, on another board.
                val boards = pendingTexts[msgKey]?.boards.orEmpty() + setOfNotNull(board)
                pendingTexts[msgKey] = PendingText(sidKey, sessions, trimmed, messageCaps, boards)
                return
            }
            val alone = PendingText(sidKey, setOf(sidKey), trimmed, fieldCaps, setOfNotNull(board))
            pendingTexts[alone] = alone
        }

        private fun countText(pending: PendingText) {
            val tokens = extractCleanTokensWithSurface(pending.text, McPheeSpec.get().coreExclusionRegex)
            val sessions = pending.sessions.sorted()
            val writers = writersOf(tokens, sessions)
            noteMendedWords(tokens, writers, sessions)
            val kept = BooleanArray(tokens.size) { writers[it] == Writer.USER || writers[it] == Writer.RECOGNIZER }
            if (kept.none { it }) return
            val sidKey = pending.sidKey
            val fieldCaps = pending.fieldCaps
            val boards = pending.boards
            val seen = HashSet<String>()
            distinctSessions.add(sidKey)
            for ((i, token) in tokens.withIndex()) {
                if (!kept[i]) continue
                val tok = token.lower
                val surface = token.surface
                val verified = isVerifiedWord(tok)
                if (verified) {
                    sessionUnigramCounts[tok] = (sessionUnigramCounts[tok] ?: 0) + 1
                    sessionTotalTokens++
                    if (writers[i] == Writer.USER && seen.add(tok)) textsWith[tok] = (textsWith[tok] ?: 0) + 1
                    val previous = token.previous
                    if (previous == SENTENCE_START || previous == CLAUSE_START || (i > 0 && kept[i - 1] && isVerifiedWord(previous))) {
                        val nextMap = bigramCounts.getOrPut(previous) { HashMap() }
                        nextMap[tok] = (nextMap[tok] ?: 0) + 1
                    }
                } else {
                    if (isEligibleUnknownToken(tok) && boards.none { it.mayBeOnlyKeys(tok) }) {
                        val evidence = unknown.getOrPut(tok) { Evidence() }
                        evidence.sessions.add(sidKey)
                        val before = if (i > 0 && kept[i - 1]) tokens[i - 1].lower else null
                        val after = if (i + 1 < tokens.size && kept[i + 1]) tokens[i + 1].lower else null
                        evidence.contexts.add(before to after)
                        if (!isAutomaticCapitals(surface, token.sentenceStart, fieldCaps)) {
                            // Ignore plain pure-letter ALL-CAPS shouting (> 4 letters) when recording canonical casing,
                            // while preserving acronyms (NASA, HTTP) and alphanumeric/hyphenated codes (GPT-6, USB-C, C16A).
                            val isAllCapsShouting = surface.length > 4 && surface.all { it in 'A'..'Z' }
                            val recordForm = if (isAllCapsShouting) tok else surface
                            evidence.surfaceCounts[recordForm] = (evidence.surfaceCounts[recordForm] ?: 0) + 1
                        }
                    }
                }
            }
        }

        /**
         * Finds what the user put where dictated words are gone: between the dictated words around them, or, at the ends of
         * the dictation, as many words as are gone there. A word there was typed or picked, or it is a dictated one whose
         * letters were changed. The second is known only where nothing else can have stood, and of no more words than are
         * gone, which leaves out a pasted passage. A text that holds less than half of a dictation is another one, or was
         * written anew.
         */
        private fun noteMendedWords(tokens: List<SurfaceToken>, writers: List<Writer?>, sessions: List<Long>) {
            val words = tokens.map { it.lower }
            for (dictation in sessions.flatMap { dictations[it].orEmpty() }) {
                val places = placesIn(dictation.words, words)
                if (places.count { it >= 0 } * 2 < places.size) continue
                var i = 0
                while (i < places.size) {
                    val first = i
                    while (i < places.size && places[i] < 0) i++
                    val gone = i - first
                    val before = places.getOrNull(first - 1)
                    val after = places.getOrNull(i)
                    if (gone > 0 && (before != null || after != null)) {
                        val from = if (before != null) before + 1 else maxOf(0, after!! - gone)
                        val until = after ?: minOf(tokens.size, from + gone)
                        val nothingElseStoodHere = (before != null || dictation.beganText) && (after != null || dictation.endedText)
                        for (at in from until until) {
                            val changed = nothingElseStoodHere && until - from <= gone && writers[at] == null
                            if (tokens[at].whole && (writers[at] == Writer.USER || changed)) {
                                mended.remove(words[at])
                                mended[words[at]] = tokens[at].surface
                            }
                        }
                    }
                    i++
                }
            }
        }

        /**
         * Counts of verified words typed elsewhere join the phone's own as equal uses. They teach
         * frequency and order only: learning a new word still needs the phone's own evidence.
         */
        fun addTypedElsewhere(counts: TypedCounts) {
            for ((word, uses) in counts.words) {
                if (!isVerifiedWord(word)) continue
                sessionUnigramCounts[word] = (sessionUnigramCounts[word] ?: 0) + uses
                sessionTotalTokens += uses
            }
            for ((previous, nexts) in counts.pairs) {
                if (!isVerifiedWord(previous)) continue
                val nextMap = bigramCounts.getOrPut(previous) { HashMap() }
                for ((word, uses) in nexts) if (isVerifiedWord(word)) nextMap[word] = (nextMap[word] ?: 0) + uses
            }
        }

        fun addCorrection(sample: CorrectionSample) {
            if (sample.outcome != "applied") return
            val opId = sample.operationId?.trim()?.takeIf { it.isNotEmpty() }
            val targetOpId = sample.targetOperationId?.trim()?.takeIf { it.isNotEmpty() }

            if (sample.kind in REVERT_KINDS) {
                val before = sample.beforeWord?.trim()?.replace('\u2019', '\'')?.lowercase(Locale.US)
                val afterLow = sample.afterWord?.trim()?.replace('\u2019', '\'')?.lowercase(Locale.US)
                if (targetOpId != null) {
                    takenBack[targetOpId] = afterLow
                    return
                }
                if (!before.isNullOrEmpty() && !afterLow.isNullOrEmpty()) {
                    val unordered = canonicalUnorderedPair(before, afterLow)
                    legacyRevertPairCounts[unordered] = (legacyRevertPairCounts[unordered] ?: 0) + 1
                }
                return
            }

            val beforeRaw = sample.beforeWord?.trim()?.replace('\u2019', '\'')
            val before = beforeRaw?.lowercase(Locale.US)
            val after = sample.afterWord?.trim()?.replace('\u2019', '\'')
            val afterLow = after?.lowercase(Locale.US)
            if (before.isNullOrEmpty() || after.isNullOrEmpty() || afterLow.isNullOrEmpty()) return

            val offeredLower = parseOfferedLower(sample.offeredJson)
            when (sample.kind) {
                "tap_suggestion_accepted",
                "backward_fix_accepted",
                "backward_alt_accepted",
                "issue_chip_accepted",
                "panel_fix_accepted",
                "auto_correct",
                "erased_retype",
                -> {
                    // Only revert a prior auto-correction when causally linked by targetOperationId, never by session-wide word coincidence.
                    if (sample.kind == "tap_suggestion_accepted" && before == afterLow && targetOpId != null) {
                        takenBack.putIfAbsent(targetOpId, before)
                    }
                    if (before == afterLow && (sample.chosenRank == null || offeredLower.size < 2)) return
                    pendingAccepts.add(
                        PendingCorrection(
                            kind = sample.kind,
                            beforeLow = before,
                            beforeRaw = beforeRaw,
                            afterDisplay = after,
                            afterLow = afterLow,
                            operationId = opId,
                            sessionId = sample.sessionId,
                            offeredLower = offeredLower,
                            chosenRank = sample.chosenRank,
                        ),
                    )
                }
            }
        }

        private fun canonicalUnorderedPair(a: String, b: String): Pair<String, String> =
            if (a <= b) a to b else b to a

        private fun recordPairPreference(
            events: MutableMap<Pair<String, String>, MutableList<PairEvent>>,
            winner: String,
            loser: String,
            weight: Double,
        ) {
            if (winner.isEmpty() || loser.isEmpty() || winner == loser) return
            val (key, winnerIsFirst) = if (winner < loser) {
                (winner to loser) to true
            } else {
                (loser to winner) to false
            }
            events.getOrPut(key) { ArrayList(4) }.add(PairEvent(winnerIsFirst = winnerIsFirst, weight = weight))
        }

        private fun recordCharConfusion(charConfusions: IntArray, typed: Char, target: Char) {
            if (typed in 'a'..'z' && target in 'a'..'z' && typed != target) {
                charConfusions[(typed - 'a') * 26 + (target - 'a')]++
            }
        }

        fun build(): PersonalTypingModel {
            for (tokens in typedTokens.values) tokens.endToken()
            typedTokens.clear()
            for (pending in pendingTexts.values) countText(pending)
            pendingTexts.clear()
            val unigramCounts = HashMap<String, Int>(sessionUnigramCounts.size + 64)
            unigramCounts.putAll(sessionUnigramCounts)
            var totalTokens = sessionTotalTokens
            val charConfusions = IntArray(26 * 26)
            // Typo -> corrected word (lowercase) -> accepts; the casing each pair was accepted in is kept apart.
            val pairAccepts = HashMap<String, HashMap<String, Int>>()
            val pairCasing = HashMap<Pair<String, String>, HashMap<String, Int>>()
            val remainingLegacyReverts = HashMap(legacyRevertPairCounts)
            val restored = HashSet<String>()
            val manuallyCorrected = HashSet<String>()
            val keptAutoCorrections = HashMap<String, Int>()
            val pairEvents = HashMap<Pair<String, String>, MutableList<PairEvent>>()

            for (entry in pendingAccepts) {
                if (entry.operationId != null) {
                    if (entry.operationId in takenBack) {
                        if (entry.kind == "auto_correct") {
                            // What stood on the screen before it, which can be other letters than those touched.
                            val back = takenBack[entry.operationId] ?: entry.beforeLow
                            restored.add(back)
                            if (isVerifiedWord(back) && isVerifiedWord(entry.afterLow)) {
                                // User explicitly undid auto-correct A back to valid word B -> B preferred over A.
                                recordPairPreference(pairEvents, winner = back, loser = entry.afterLow, weight = 1.15)
                            }
                        }
                        continue
                    }
                } else {
                    val key = canonicalUnorderedPair(entry.beforeLow, entry.afterLow)
                    val rem = remainingLegacyReverts[key] ?: 0
                    if (rem > 0) {
                        if (rem == 1) remainingLegacyReverts.remove(key) else remainingLegacyReverts[key] = rem - 1
                        continue
                    }
                }

                // Pairwise collision learning from ranked suggestion choices (`offered_json` + `chosen_rank`).
                if (entry.kind == "tap_suggestion_accepted" && entry.offeredLower.size >= 2) {
                    val rank = entry.chosenRank ?: entry.offeredLower.indexOf(entry.afterLow).takeIf { it >= 0 }
                    if (rank != null && rank > 0 && isVerifiedWord(entry.afterLow)) {
                        for (higherIdx in 0 until rank.coerceAtMost(entry.offeredLower.size)) {
                            val skipped = entry.offeredLower[higherIdx]
                            if (skipped != entry.afterLow && isVerifiedWord(skipped)) {
                                recordPairPreference(pairEvents, winner = entry.afterLow, loser = skipped, weight = 1.0)
                            }
                        }
                    } else if (rank == 0 && isVerifiedWord(entry.afterLow)) {
                        val runnerUp = entry.offeredLower.getOrNull(1)
                        if (runnerUp != null && runnerUp != entry.afterLow && isVerifiedWord(runnerUp)) {
                            // Mild confirmation allows preference to flip back smoothly if user later chooses rank 0 again.
                            recordPairPreference(pairEvents, winner = entry.afterLow, loser = runnerUp, weight = 0.65)
                        }
                    }
                } else if (
                    (entry.kind == "backward_fix_accepted" || entry.kind == "backward_alt_accepted") &&
                    entry.beforeLow != entry.afterLow &&
                    isVerifiedWord(entry.beforeLow) &&
                    isVerifiedWord(entry.afterLow)
                ) {
                    recordPairPreference(pairEvents, winner = entry.afterLow, loser = entry.beforeLow, weight = 0.85)
                }

                if (entry.beforeLow == entry.afterLow) continue

                val before = entry.beforeLow
                val afterLow = entry.afterLow
                if (before.length == afterLow.length && before.length in 2..20) {
                    var diffs = 0
                    var p1 = -1
                    var p2 = -1
                    for (i in before.indices) {
                        if (before[i] != afterLow[i]) {
                            diffs++
                            if (diffs == 1) p1 = i
                            else if (diffs == 2) p2 = i
                            else break
                        }
                    }
                    if (diffs == 1) {
                        recordCharConfusion(charConfusions, before[p1], afterLow[p1])
                    } else if (diffs == 2 && !(p2 == p1 + 1 && before[p1] == afterLow[p2] && before[p2] == afterLow[p1])) {
                        recordCharConfusion(charConfusions, before[p1], afterLow[p1])
                        recordCharConfusion(charConfusions, before[p2], afterLow[p2])
                    }
                }

                if (!isVerifiedWord(before) && isVerifiedWord(afterLow)) {
                    if (entry.kind == "auto_correct") {
                        keptAutoCorrections[before] = (keptAutoCorrections[before] ?: 0) + 1
                    } else {
                        manuallyCorrected.add(before)
                    }
                    val targets = pairAccepts.getOrPut(before) { HashMap() }
                    targets[afterLow] = (targets[afterLow] ?: 0) + 1
                    // A correction takes the typed word's capitals (a sentence start, Shift), which say
                    // nothing about the corrected word's own casing.
                    if (!capitalsCopiedFromTyped(entry.beforeRaw, entry.afterDisplay)) {
                        val forms = pairCasing.getOrPut(before to afterLow) { HashMap() }
                        forms[entry.afterDisplay] = (forms[entry.afterDisplay] ?: 0) + 1
                    }
                }
            }

            val unlisted = HashSet<String>()
            val learned = HashSet<String>()
            val learnedDisplay = HashMap<String, String>()
            for ((tok, evidence) in unknown) {
                val count = evidence.sessions.size
                if (count < TEXTS_TO_LEARN || tok in manuallyCorrected || count <= (keptAutoCorrections[tok] ?: 0)) continue
                unlisted.add(tok)
                unigramCounts[tok] = count
                totalTokens += count
                if (evidence.contexts.size > 1 || tok in restored) {
                    learned.add(tok)
                    pairAccepts.remove(tok)
                    val bestForm = selectCanonicalSurface(tok, evidence.surfaceCounts)
                    if (bestForm != tok) {
                        learnedDisplay[tok] = bestForm
                    }
                }
            }

            val verifiedPairs = HashMap<String, VerifiedCorrection>(pairAccepts.size)
            for ((beforeLow, targetCounts) in pairAccepts) {
                var bestTarget: String? = null
                var bestCount = 0
                for ((target, count) in targetCounts) {
                    if (count > bestCount) {
                        bestCount = count
                        bestTarget = target
                    }
                }
                if (bestTarget != null && bestCount > 0) {
                    val display = pairCasing[beforeLow to bestTarget]?.let { majorityForm(it) }
                    verifiedPairs[beforeLow] = VerifiedCorrection(bestTarget, display, bestCount)
                }
            }

            // Compute recency-weighted exponential decay sums per colliding pair.
            val pairwiseStats = HashMap<Pair<String, String>, Pair<Double, Double>>(pairEvents.size)
            for ((pairKey, evList) in pairEvents) {
                var wFirst = 0.0
                var wSecond = 0.0
                var decay = 1.0
                for (i in evList.lastIndex downTo 0) {
                    val ev = evList[i]
                    if (ev.winnerIsFirst) {
                        wFirst += ev.weight * decay
                    } else {
                        wSecond += ev.weight * decay
                    }
                    decay *= COLLISION_RECENCY_DECAY
                }
                if (wFirst + wSecond > 0.0) {
                    pairwiseStats[pairKey] = wFirst to wSecond
                }
            }

            fun byLetters(words: Collection<String>): List<String> = words.toList().let { list -> letterOrderOf(list).map(list::get) }
            return PersonalTypingModel(
                unigramCounts = unigramCounts,
                bigramCounts = bigramCounts.mapValues { HashMap(it.value) },
                charConfusions = charConfusions,
                verifiedCorrections = verifiedPairs,
                learnedWords = learned,
                learnedWordDisplay = learnedDisplay,
                unlistedWords = unlisted,
                words = byLetters(unigramCounts.keys),
                wordsAfter = bigramCounts.mapValues { byLetters(it.value.keys) },
                pairwiseCollisionStats = pairwiseStats,
                mendedWords = mended.values.toList().asReversed(),
                wordsOfSeveralTexts = (textsWith.filterValues { it >= TEXTS_TO_LEARN }.keys + learned)
                    .sortedWith(compareByDescending<String> { unigramCounts[it] ?: 0 }.thenBy { it }),
                sessionCount = distinctSessions.size,
                totalTokens = totalTokens,
            )
        }
    }

    companion object {
        val EMPTY = PersonalTypingModel(
            unigramCounts = emptyMap(),
            bigramCounts = emptyMap(),
            charConfusions = IntArray(26 * 26),
            verifiedCorrections = emptyMap(),
            learnedWords = emptySet(),
            learnedWordDisplay = emptyMap(),
            unlistedWords = emptySet(),
            words = emptyList(),
            wordsAfter = emptyMap(),
            pairwiseCollisionStats = emptyMap(),
            mendedWords = emptyList(),
            wordsOfSeveralTexts = emptyList(),
            sessionCount = 0,
            totalTokens = 0,
        )

        /** In so many texts of his own a word has to stand before the keyboard takes it for one of the user's. */
        private const val TEXTS_TO_LEARN = 3

        private val MASH = Regex("""(.)\1\1""")
        private val json = Json { ignoreUnknownKeys = true }
        // Any value from 3,000 to 30,000 predicts the user's later words within 0.1 bit of the best one, and
        // 20,000 and 40,000 decode the same number of them right on Classic and Astra (replay of 2026-12-23).
        private const val GENERAL_ENGLISH_WORDS = 20_000.0
        private const val MAX_UNIGRAM_BOOST = 2.4f
        private const val MAX_BIGRAM_BOOST = 2.6f
        private const val MAX_CONFUSION_DISCOUNT = 0.65f
        private const val COLLISION_RECENCY_DECAY = 0.88
        private const val COLLISION_PREF_SCALE = 1.45f
        private const val MAX_COLLISION_PREF_BITS = 3.2f
        private const val MIN_COLLISION_WEIGHT = 1.5
        /**
         * Corrections whose `after_word` is text the keyboard wrote into the field. A whole-field fix
         * records only the start of the field, and an undo no text, so neither is one.
         * `scripts/backfill-personal-dict.py` reads the same list.
         */
        val WRITTEN_KINDS = listOf(
            "auto_correct", "auto_correct_reverted", "tap_suggestion_accepted", "swipe_commit", "swipe_reverted",
            "swipe_alt_accepted", "backward_fix_accepted", "backward_alt_accepted", "suggestion_reverted",
            "next_word_accepted", "issue_chip_accepted", "panel_fix_accepted", "word_capitalized",
            "capitalize_reverted", "cross_space_merge", "synonym_chosen", "synonym_ai_chosen", "voice_commit",
        )

        /** The one of them whose words a recognizer chose, not the user ([Builder.addDictation]). */
        const val DICTATED_KIND = "voice_commit"

        /**
         * Key events that type or erase one character before the caret, each with the editor's word
         * before the caret as the keyboard last knew it, and key events that change the field or move
         * the caret without typing before it. `scripts/backfill-personal-dict.py` reads the same lists.
         */
        val PRESS_EVENTS = listOf("tap", "long_press", "boundary", "enter", "backspace")
        val EDIT_EVENTS = listOf(
            "swipe", "nav", "trackpad", "forward_delete", "backspace_swipe", "image_paste", "image_paste_menu",
            "png_commit", "png_paste_menu", "clip_paste",
        )

        /** Key events where the field may have changed without the keyboard. */
        val DOUBT_EVENTS = listOf(
            "unexpected_selection", "selection_at_known_caret", "unsynced_selection", "own_move_selection", "input_restart",
        )

        /** Characters of the word the editor shows as being typed. */
        private val WORD_CHARS = ('a'..'z').toSet() + ('A'..'Z').toSet() + setOf('\'', '\u2019')

        /** Characters of a typed token: digits and hyphens stay in it but end the word being typed. */
        private val TOKEN_CHARS = WORD_CHARS + ('0'..'9') + '-'

        private val REVERT_KINDS = setOf(
            "auto_correct_reverted",
            "suggestion_reverted",
            "capitalize_reverted",
            "edit_undone",
            "swipe_reverted",
        )

        private fun parseOfferedLower(rawJson: String?): List<String> {
            if (rawJson.isNullOrBlank()) return emptyList()
            val arr = runCatching { json.parseToJsonElement(rawJson) as? JsonArray }.getOrNull() ?: return emptyList()
            val out = ArrayList<String>(arr.size)
            for (elem in arr) {
                val s = runCatching { elem.jsonPrimitive.content }.getOrNull()
                    ?.trim()
                    ?.replace('\u2019', '\'')
                    ?.lowercase(Locale.US)
                if (!s.isNullOrEmpty()) out.add(s)
            }
            return out
        }

        private fun isEligibleUnknownToken(tok: String): Boolean {
            if (tok.length < 3 || tok.length > 24) return false
            if (!tok.any { it in 'a'..'z' }) return false
            if (tok in LexiconConstants.WEB_TYPO_TOKENS || MASH.containsMatchIn(tok)) return false
            return tok.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '\'' }
        }

        /** The form more than half of [counts] show, or null when none does (the casing is unresolved). */
        private fun majorityForm(counts: Map<String, Int>): String? {
            val total = counts.values.sum()
            return counts.entries.firstOrNull { it.value * 2 > total }?.key
        }

        private fun selectCanonicalSurface(lower: String, counts: Map<String, Int>): String {
            if (counts.isEmpty()) return lower
            var bestForm = lower
            var bestCount = -1
            var total = 0
            for ((form, c) in counts) {
                total += c
                // Prefer CamelCase/proper form if it strictly dominates or ties lowercase.
                val preferForm = c > bestCount || (c == bestCount && form.any { it.isUpperCase() } && !bestForm.any { it.isUpperCase() })
                if (preferForm) {
                    bestCount = c
                    bestForm = form
                }
            }
            return if (bestCount * 2 >= total) bestForm else lower
        }

        /**
         * True when [surface]'s capitals may be the ones a sentence start or the field put there
         * (typed or by automatic Shift), which say nothing about the word's own casing. Capitals
         * inside a word (McPhee) always count.
         */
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

        /**
         * True when [after]'s casing may be partly copied from [typed]: the typed word's first capital
         * (or all capitals) is put on the correction, so its first letter's own case is unknown. Inner
         * capitals then come with the lexicon's or the user's spelling, which the suggester uses.
         */
        internal fun capitalsCopiedFromTyped(typed: String, after: String): Boolean {
            if (after.none { it.isUpperCase() } || typed.isEmpty()) return false
            val typedAllCaps = typed.count { it.isLetter() } >= 2 && typed.none { it.isLowerCase() }
            if (typedAllCaps && after.none { it.isLowerCase() }) return true
            return typed[0].isUpperCase() && after[0].isUpperCase()
        }

        /**
         * A word of committed text: its lowercase key, its form as written, whether a sentence starts with it, the word
         * before it ([contextOf]), and whether it is [whole], not a piece between letters that are no tokens (`ller` in
         * `Müller`).
         */
        internal data class SurfaceToken(
            val lower: String,
            val surface: String,
            val sentenceStart: Boolean,
            val previous: String,
            val whole: Boolean,
        )

        /** What [contextOf] gives where no word stands before in the sentence. */
        const val SENTENCE_START = ""

        /** What [contextOf] gives behind a comma or a dash between words. */
        const val CLAUSE_START = ","

        /**
         * What the word that begins at [at] in [text] follows: the word before it in lowercase, which is the last run of letters
         * in the same sentence, past digits, brackets and the like, or [SENTENCE_START]. A colon, a semicolon and a line break
         * also end a sentence here. Behind a comma a clause often begins, whatever word stands in front of it: [CLAUSE_START].
         */
        fun contextOf(text: CharSequence, at: Int = text.length): String {
            var end = at
            while (end > 0) {
                val ch = text[end - 1]
                if (ch in CONTEXT_ENDS) return SENTENCE_START
                if (ch == ',' || ch in DASHES && end > 1 && text[end - 2] == ' ') return CLAUSE_START
                if (ch in 'a'..'z' || ch in 'A'..'Z') break
                end--
            }
            var start = end
            while (start > 0 && text[start - 1] in WORD_CHARS) start--
            return text.substring(start, end).replace('\u2019', '\'').trimStart('\'').lowercase(Locale.US)
        }

        private const val CONTEXT_ENDS = ".!?;:\n"
        private const val DASHES = "-\u2013\u2014"

        /** The words of [original] outside [exclusions]; sentence position is read from [original] itself. */
        internal fun extractCleanTokensWithSurface(original: String, exclusions: Regex): List<SurfaceToken> {
            // Excluded spans keep their length, so a word after a link is not taken for a sentence start.
            val text = exclusions.replace(original) { m -> EXCLUDED_CHAR.toString().repeat(m.value.length) }
            val out = ArrayList<SurfaceToken>(16)
            var i = 0
            val n = text.length
            while (i < n) {
                while (i < n && !isTokenChar(text[i])) i++
                val start = i
                while (i < n && isTokenChar(text[i])) i++
                if (i > start) {
                    val surface = text.substring(start, i)
                        .replace('\u2019', '\'')
                        .trim('\'', '-')
                    val lower = surface.lowercase(Locale.US)
                    if (lower.isNotEmpty() && lower.any { it in 'a'..'z' }) {
                        val whole = text.getOrNull(start - 1)?.isLetter() != true && text.getOrNull(i)?.isLetter() != true
                        out.add(SurfaceToken(lower, surface, startsSentence(original, start), contextOf(text, start), whole))
                    }
                }
            }
            return out
        }

        /**
         * True when the text before [start] is empty or ends a sentence (`.`, `!`, `?` or a line
         * break), past spaces, quotes and brackets: where the keyboard shifts automatically.
         */
        internal fun startsSentence(text: String, start: Int): Boolean {
            var i = start - 1
            while (i >= 0 && (text[i] == ' ' || text[i] == '\t' || text[i] in SENTENCE_QUOTES)) i--
            return i < 0 || text[i] in SENTENCE_ENDS
        }

        private const val SENTENCE_ENDS = ".!?\n"
        private const val EXCLUDED_CHAR = '\u0000'
        private const val SENTENCE_QUOTES = "\"'()[]\u201C\u201D\u2018\u2019"

        private fun isTokenChar(ch: Char): Boolean =
            (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '\'' || ch == '\u2019' || ch == '-'
    }
}
