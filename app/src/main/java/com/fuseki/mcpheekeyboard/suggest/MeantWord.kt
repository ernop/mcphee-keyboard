package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min

/** A word that could be meant with its evidence, by [Evidence.ordinal]. */
class WordReading(val word: String, val evidence: FloatArray) {
    operator fun get(kind: Evidence): Float = evidence[kind.ordinal]
}

/**
 * Chooses the word that was meant among all that could be. Every one gets one number, the sum of weight x
 * evidence ([Evidence]) by the weights of the [rule], and the highest wins; another word than the letters typed
 * only with the rule's lead. The words are those the scorer offers ([TapWordSuggester]), the ones nearest to the
 * presses, and pairs of words for a missed Space. Behind an apostrophe that was typed any word may have one of the
 * [endings], so there they are also those that fit in front of it.
 */
internal class MeantWord(
    private val general: GeneralWords,
    bigrams: SwipeBigramTable,
    private val rule: MeantWordRule,
) {
    private val odds = WordOdds(general, bigrams, rule.odds)

    /** What any word may have behind an apostrophe that was typed. */
    val endings: Set<String> get() = odds.endings.keys

    private val generalLetters = WordsByLetters(general.offered.map { general.textAt(it) })

    /** The words of the user that general English lacks. */
    class OwnWords(val words: List<String>) {
        internal val letters = WordsByLetters(words)
    }

    /** A word the scorer found. Its [place] is null when it was not ranked, as names the name rules leave out. */
    class Scored(val word: String, val score: Float, val place: Int?)

    class Question(
        /** The letters before the caret in lowercase, with straight apostrophes. */
        val typed: String,
        /** One for each character of [typed], or none when nothing is known of them. */
        val presses: List<TapStreamBuffer.Entry>,
        val touches: TouchChances,
        val keys: MeantWordRule.Keys,
        /** The word before it ([PersonalTypingModel.contextOf]). */
        val previous: String,
        /** The letters typed spell a word the keyboard knows. */
        val isKnown: Boolean,
        val scored: List<Scored>,
        /** Where an apostrophe was typed, what was weighed for the letters in front of it, those letters first, and for all letters without it. */
        val fronts: List<WordReading>,
        val joined: List<WordReading>,
        val personal: PersonalTypingModel,
        val own: OwnWords,
        /** The dictionary or a list of the user has the word. */
        val isListed: (String) -> Boolean,
        val isPersonName: (String) -> Boolean,
        /** False for a word that is never offered, or that the letters picked or the capitals rule out. */
        val mayBeMeant: (String) -> Boolean,
    )

    /** Words are in lowercase. */
    class Chosen(
        /** The word that was meant; [Question.typed] when the letters stay. */
        val word: String,
        /** The likeliest word other than the letters typed; null when no other could be meant. */
        val other: String?,
        /** How far the number of [other] is above that of the letters with the lead it needs; null without one. */
        val margin: Float?,
        /** The share of [word] in the odds of all words weighed: the weights are fitted to make this the chance that it is right. */
        val chance: Float,
    )

    /** [readings], for the fit of the rule and for tests, takes every word that was weighed, the letters typed first. */
    fun choose(question: Question, readings: MutableList<WordReading>? = null): Chosen = Choice(question, readings).run()

    /** What the odds of [word] after [previous] are made of ([WordOdds.ESTIMATES]), to fit their mixture. */
    fun estimates(word: String, previous: String, personal: PersonalTypingModel, isListed: (String) -> Boolean): FloatArray =
        odds.After(previous, personal, isTyped = false, isListed).estimates(word)

    private inner class Choice(private val q: Question, private val readings: MutableList<WordReading>?) {
        private val reading = PressReading(q.typed, q.presses, q.touches)

        /** An apostrophe is typed on purpose. */
        private val hasApostrophe = '\'' in q.typed
        private val after = odds.After(q.previous, q.personal, isTyped = hasApostrophe, q.isListed)
        private val weights = rule.weights(q.keys)
        private val evidence = FloatArray(Evidence.entries.size)
        private val seen = HashSet<String>()
        private var typedNumber = 0f
        private var other: String? = null
        private var otherNumber = Float.NEGATIVE_INFINITY

        /** The odds of all words weighed, added up, as a multiple of those of a word with the number [most]. */
        private var allOdds = 0.0
        private var most = Float.NEGATIVE_INFINITY

        private fun set(kind: Evidence, value: Float) {
            evidence[kind.ordinal] = value
        }

        private fun number(): Float {
            var sum = 0f
            for (i in evidence.indices) sum += weights[i] * evidence[i]
            return sum
        }

        private fun count(number: Float) {
            if (number > most) {
                allOdds *= exp((most - number).toDouble())
                most = number
            }
            allOdds += exp((number - most).toDouble())
        }

        fun run(): Chosen {
            weighTyped()
            // The scorer knows no apostrophes. A word that is listed with one gets what it says of its letters, and another what it says of those in front.
            for (reading in q.joined) lettersOf(reading.word).let { word -> if ('\'' in word && q.isListed(word)) weigh(word) { scoredAs(reading) } }
            val behind = q.typed.substringAfterLast('\'')
            val endings = endings.filter { it.length == behind.length }
            for (front in q.fronts) for (ending in endings) weigh("${lettersOf(front.word)}'$ending") { scoredAs(front) }
            val scores = q.scored
            if (scores.isNotEmpty()) {
                val top = scores.minOf { it.score }
                for (word in scores) weigh(word.word) { scored(word, top) }
            }
            val nearest = NearestWords(reading)
            nearest.search(generalLetters, offset = 0)
            nearest.search(q.own.letters, offset = general.offered.size)
            for (found in listOf(nearest.sameNumber, nearest.swapped, nearest.onePressTooMany, nearest.oneLetterMissed)) {
                for (i in 0 until found.size) {
                    val place = found.places[i]
                    weigh(if (place < general.offered.size) general.textAt(general.offered[place]) else q.own.words[place - general.offered.size])
                }
            }
            for (pair in pairs()) weigh(pair)
            val margin = if (other == null) null else otherNumber - rule.lead - typedNumber
            val changes = margin != null && margin > 0f
            return Chosen(
                word = if (changes) other!! else q.typed,
                other = other,
                margin = margin,
                chance = (exp(((if (changes) otherNumber else typedNumber) - most).toDouble()) / allOdds).toFloat(),
            )
        }

        private fun weighTyped() {
            val word = q.typed
            val spelled = reading.align(word)
            check(spelled) { "TYPED_LETTERS_DO_NOT_FIT_THEMSELVES" }
            touched()
            set(Evidence.ODDS, after.logOf(word))
            set(Evidence.TYPED, 1f)
            if (!q.isKnown) {
                set(Evidence.TYPED_UNKNOWN, 1f)
                set(Evidence.TYPED_UNKNOWN_LETTERS, word.length.toFloat())
                set(Evidence.TYPED_UNKNOWN_SPELLING, general.spelling(word) / (word.length + 1))
            }
            if (q.isPersonName(word)) set(Evidence.PERSON, 1f)
            q.scored.firstOrNull { it.word == word }?.let { scored(it, q.scored.minOf { other -> other.score }) }
            // An ending that any word may have says nothing about the one in front of it.
            if (word.substringAfterLast('\'') in endings) q.fronts.firstOrNull()?.let { front -> for (kind in SCORED + UNKNOWN) set(kind, front[kind]) }
            typedNumber = number()
            count(typedNumber)
            done(word)
        }

        private inline fun weigh(word: String, scored: () -> Unit = {}) {
            if (word in seen || !mayBe(word) || !reading.align(word)) return
            touched()
            set(Evidence.ODDS, after.logOf(word))
            if (' ' in word) set(Evidence.TWO_WORDS, 1f)
            if (q.isPersonName(word)) set(Evidence.PERSON, 1f)
            scored()
            val number = number()
            if (number > otherNumber) {
                other = word
                otherNumber = number
            }
            count(number)
            done(word)
        }

        private fun mayBe(word: String) = (!hasApostrophe || '\'' in word) && q.mayBeMeant(word)

        private fun touched() {
            set(Evidence.TOUCH, reading.touch)
            set(Evidence.SWAPPED, reading.swapped.toFloat())
            set(Evidence.EXTRA, reading.extra.toFloat())
            set(Evidence.MISSED, reading.missed.toFloat())
            set(Evidence.SLIPS_PER_LETTER, (reading.swapped + reading.extra + reading.missed).toFloat() / q.typed.length)
            set(Evidence.SPACE_ON_LETTER, reading.onSpace.toFloat())
        }

        private fun scored(word: Scored, top: Float) {
            set(Evidence.SCORED_BEHIND, min(MOST_BEHIND, word.score - top))
            when (word.place) {
                null -> return
                0 -> set(Evidence.SCORED_FIRST, 1f)
                1 -> set(Evidence.SCORED_SECOND, 1f)
                else -> set(Evidence.SCORED_LATER, 1f)
            }
        }

        private fun scoredAs(other: WordReading) {
            for (kind in SCORED) set(kind, other[kind])
        }

        private fun done(word: String) {
            seen += word
            readings?.add(WordReading(word, evidence.copyOf()))
            evidence.fill(0f)
        }

        /** Two words each, nearest to the presses with the Space between them missed or on a letter above it. */
        private fun pairs(): List<String> {
            val n = reading.size
            val left = arrayOfNulls<Half>(n + 1)
            val right = arrayOfNulls<Half>(n + 1)
            for (k in 1 until n) {
                left[k] = Half(from = 0, count = k)
                right[k] = Half(from = k, count = n - k)
            }
            val pairs = NearestWords.Best(PAIRS)
            for (k in 1 until n) for (low in 0..1) {
                if (low == 1 && (k + 1 >= n || !reading.aboveSpace[k])) continue
                val a = left[k]!!.words
                val b = right[k + low]!!.words
                for (i in 0 until a.size) for (j in 0 until b.size) {
                    pairs.offer(((k * 2 + low) * HALVES + i) * HALVES + j, a.fitAt(i) + b.fitAt(j))
                }
            }
            return List(pairs.size) { p ->
                val code = pairs.places[p]
                val low = code / (HALVES * HALVES) % 2
                val k = code / (HALVES * HALVES * 2)
                val a = left[k]!!.words.places[code / HALVES % HALVES]
                val b = right[k + low]!!.words.places[code % HALVES]
                general.textAt(a) + " " + general.textAt(b)
            }
        }

        /** The words nearest to [count] presses from one on, by how well they fit and how frequent they are. */
        private inner class Half(private val from: Int, private val count: Int) {
            val words = NearestWords.Best(HALVES)

            init {
                val places = generalLetters.placesOf(count)
                val letters = if (places.isEmpty()) ByteArray(0) else generalLetters.lettersOf(count)
                var most = 0f
                for (i in from until from + count) most += reading.best[i]
                for (w in places.indices) {
                    val place = general.offered[places[w]]
                    val frequent = -RANK_WEIGHT * ln(general.rankAt(place) + 3f)
                    // The words after it are rarer still.
                    if (most + frequent <= words.bar) break
                    var sum = frequent
                    var rest = most
                    var i = 0
                    while (i < count) {
                        sum += reading.fit[(from + i) * 26 + letters[w * count + i]]
                        rest -= reading.best[from + i]
                        i++
                        if (sum + rest <= words.bar) break
                    }
                    if (i == count) words.offer(place, sum)
                }
            }
        }
    }

    private companion object {
        val SCORED = listOf(Evidence.SCORED_BEHIND, Evidence.SCORED_FIRST, Evidence.SCORED_SECOND, Evidence.SCORED_LATER)
        val UNKNOWN = listOf(Evidence.TYPED_UNKNOWN, Evidence.TYPED_UNKNOWN_LETTERS, Evidence.TYPED_UNKNOWN_SPELLING)

        /** A score further behind the best says no more than this. */
        const val MOST_BEHIND = 12f

        /** Which pairs of words are weighed for a missed Space: the nearest, of a few halves for each split. */
        const val RANK_WEIGHT = 0.7f
        const val HALVES = 5
        const val PAIRS = 12
    }
}
