package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.ListedWords
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min

/**
 * A word that could be meant with its evidence, by [Evidence.ordinal]. Its number must be above that of the letters on the screen
 * by more than [lead] for it to be written in their place. For letters that never stay it is endless.
 */
class WordReading(val word: String, val evidence: FloatArray, val lead: Float) {
    operator fun get(kind: Evidence): Float = evidence[kind.ordinal]
}

/**
 * Chooses the word that was meant among all that could be. Every one gets one number, the sum of weight x
 * evidence ([Evidence]) by the weights of the [rule], and the highest wins; another one than the letters on the
 * screen only with a lead. The words are those the scorer offers ([TapWordSuggester]), the ones nearest to
 * the presses, pairs of words for a missed Space, the letters touched and those on the screen. Behind an apostrophe
 * that was typed any word may have one of the [endings], so there they are also those that fit in front of it.
 */
internal class MeantWord(
    private val general: GeneralWords,
    listedWords: ListedWords,
    private val rule: MeantWordRule,
) {
    private val odds = WordOdds(general, listedWords, rule.odds)

    /** What any word may have behind an apostrophe that was typed. */
    val endings: Set<String> get() = odds.endings.keys

    /** [word], or the one with the same letters where that is likelier after [previous]. */
    fun likelierSpelling(word: String, previous: String, personal: PersonalTypingModel): String {
        val other = general.withSameLetters(word) ?: return word
        val after = odds.After(previous, personal, isTyped = false) { false }
        return if (after.logOf(other) > after.logOf(word)) other else word
    }

    private val generalLetters = WordsByLetters(general.texts, general.offeredOrder())
    private val knownLetters = WordsByLetters(general.known, general.knownOfferedOrder())

    /** The words of the user that general English lacks. */
    class OwnWords(val words: List<String>) {
        internal val letters = WordsByLetters(words)
    }

    /** A word the scorer found. Its [place] is null when it was not ranked, as names the name rules leave out. */
    class Scored(val word: String, val score: Float, val place: Int?)

    class Question(
        /** The letters touched, in lowercase, with straight apostrophes. */
        val typed: String,
        /** What stands on the screen for them: the same, unless the keyboard read some otherwise ([LiveReading]). */
        val onScreen: String,
        /** One for each character of [typed], or none when nothing is known of them. */
        val presses: List<TapStreamBuffer.Entry>,
        val touches: TouchChances,
        val keys: MeantWordRule.Keys,
        /** The word before it ([PersonalTypingModel.contextOf]). */
        val previous: String,
        /** The letters typed spell a word the keyboard knows. */
        val isKnown: Boolean,
        /** Whether the keys pressed type these letters, one press for each. */
        val areTyped: (String) -> Boolean,
        val scored: List<Scored>,
        /** Where an apostrophe was typed, what was weighed for the letters in front of it, those letters first, and for all letters without it. */
        val fronts: List<WordReading>,
        val joined: List<WordReading>,
        /** The words that a letter typed alone is commonly written for, each with that letter. */
        val shortFor: Map<String, String>,
        /** What nobody means: a letter typed alone that never stays ([OneLetterWords.never]). */
        val never: Set<String>,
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
        /** The word that was meant; [Question.onScreen] when the letters stay. */
        val word: String,
        /** The likeliest word other than the letters on the screen; null when no other could be meant. */
        val other: String?,
        /** How far the number of [other] is above that of these letters, less the lead they have over it; null without one. Letters that never stay go even when it is not. */
        val margin: Float?,
        /** The share of [word] in the odds of all words weighed: the weights are fitted to make this the chance that it is right. */
        val chance: Float,
    )

    /** [readings], for the fit of the rule and for tests, takes every word that was weighed, the letters touched first. */
    fun choose(question: Question, readings: MutableList<WordReading>? = null): Chosen = Choice(question, readings).run()

    /** What the odds of [word] after [previous] are made of ([WordOdds.ESTIMATES]), to fit their mixture. */
    fun estimates(word: String, previous: String, personal: PersonalTypingModel, isListed: (String) -> Boolean): FloatArray =
        odds.After(previous, personal, isTyped = false, isListed).estimates(word)

    private inner class Choice(private val q: Question, private val readings: MutableList<WordReading>?) {
        private val reading = PressReading(q.typed, q.presses, q.touches)
        private val nearest = NearestWords(reading)

        /** An apostrophe is typed on purpose. */
        private val hasApostrophe = '\'' in q.typed
        private val after = odds.After(q.previous, q.personal, isTyped = hasApostrophe, q.isListed)
        private val weights = rule.weights(q.keys)
        private val evidence = FloatArray(Evidence.entries.size)
        private val seen = HashSet<String>()

        /** No list has the letters on the screen, neither as they are nor with an apostrophe. */
        private val isUnknown = !(if (q.onScreen == q.typed) q.isKnown else q.isListed(q.onScreen)) && general.withSameLetters(q.onScreen) == null
        private var onScreenNumber = 0f
        private var other: String? = null
        private var otherRank = Float.NEGATIVE_INFINITY
        private var otherNumber = 0f
        private var otherLead = 0f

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

        fun run(): Chosen {
            weighTyped()
            // The scorer knows no apostrophes. A word that is listed with one gets what it says of its letters, and another what it says of those in front.
            for (reading in q.joined) lettersOf(reading.word).let { word -> if ('\'' in word && q.isListed(word)) weigh(word) { scoredAs(reading) } }
            val behind = q.typed.substringAfterLast('\'')
            val endings = endings.filter { it.length == behind.length }
            for (front in q.fronts) for (ending in endings) weigh("${lettersOf(front.word)}'$ending") { scoredAs(front) }
            for (word in q.shortFor.keys) weigh(word)
            val top = q.scored.minOfOrNull { it.score } ?: 0f
            for (word in q.scored) {
                weigh(word.word) { scored(word, top) }
                // What the scorer says of the letters holds for both words that have them.
                general.withSameLetters(word.word)?.takeIf(general::offers)?.let { weigh(it) { scored(word, top) } }
            }
            // In the recorded words the one that was meant never stood further down than about the middle of these.
            val near = NearestWords.Found(sameNumber = 30, swapped = 8, onePressTooMany = 15, oneLetterMissed = 15)
            nearest.search(generalLetters, near)
            nearest.search(q.own.letters, near, offset = general.texts.size)
            near.forEach { place -> weigh(if (place < general.texts.size) general.texts[place] else q.own.words[place - general.texts.size]) }
            // The words without a count are many. In a list of their own they push no common one out.
            val known = NearestWords.Found(sameNumber = 12, swapped = 8, onePressTooMany = 6, oneLetterMissed = 6)
            nearest.search(knownLetters, known)
            known.forEach { place -> weigh(general.known[place]) }
            // For two words the scorer takes the letters that name the keys. What it says of them holds for all that are on the same keys.
            val scoredPairs = q.scored.filter { missOnlySpace(it.word) }
            for (pair in pairs()) weigh(pair) {
                scoredPairs.firstOrNull { it.word.indexOf(' ') == pair.indexOf(' ') && missOnlySpace(pair) }?.let { scored(it, top) }
            }
            weigh(q.onScreen)
            check(q.onScreen in seen) { "LETTERS_ON_SCREEN_DO_NOT_FIT_THE_PRESSES" }
            val margin = if (other == null) null else otherNumber - otherLead - onScreenNumber
            val changes = margin != null && (margin > 0f || q.onScreen in q.never)
            return Chosen(
                word = if (changes) other!! else q.onScreen,
                other = other,
                margin = margin,
                chance = (exp(((if (changes) otherNumber else onScreenNumber) - most).toDouble()) / allOdds).toFloat(),
            )
        }

        private fun weighTyped() {
            val word = q.typed
            val spelled = reading.align(word)
            check(spelled) { "TYPED_LETTERS_DO_NOT_FIT_THEMSELVES" }
            touched()
            set(Evidence.ODDS, after.logOfTyped(word))
            set(Evidence.TYPED, 1f)
            if (!q.isKnown) {
                set(Evidence.TYPED_UNKNOWN, 1f)
                set(Evidence.TYPED_UNKNOWN_LETTERS, word.length.toFloat())
                set(Evidence.TYPED_UNKNOWN_SPELLING, general.spelling(word) / (word.length + 1))
            }
            if (q.isPersonName(word)) set(Evidence.PERSON, 1f)
            q.scored.firstOrNull { it.word == word || (q.isKnown && spells(word, it.word)) }?.let { scored(it, q.scored.minOf { other -> other.score }) }
            // An ending that any word may have says nothing about the one in front of it.
            if (word.substringAfterLast('\'') in endings) q.fronts.firstOrNull()?.let { front -> for (kind in SCORED + UNKNOWN) set(kind, front[kind]) }
            done(word)
        }

        private inline fun weigh(word: String, scored: () -> Unit = {}) {
            val letter = q.shortFor[word]
            if (word in seen || !(word == q.onScreen || mayBe(word)) || !reading.align(letter ?: word)) return
            touched()
            set(Evidence.ODDS, after.logOf(word))
            if (spells(q.typed, word)) set(Evidence.TYPED, 1f)
            if (' ' in word) set(Evidence.TWO_WORDS, 1f)
            if (q.isPersonName(word)) set(Evidence.PERSON, 1f)
            scored()
            done(word)
        }

        /**
         * Whether [letters] are all of [word]. The apostrophe has no key among the letters, so nothing follows from its not being typed: `its` is typed for
         * `it's` as much as for `its`.
         */
        private fun spells(letters: String, word: String) = word == letters || ('\'' !in letters && lettersOnly(word) == letters)

        /** Whether [words] are two whose letters were all typed, and only the Space between them was missed. */
        private fun missOnlySpace(words: String) = ' ' in words && q.areTyped(words.replace(" ", ""))

        /** Where a key has several letters and none was read otherwise, the screen only shows which were pressed, and [word] is on the same ones. */
        private fun isOnTheSameKeys(word: String) = q.onScreen == q.typed && ' ' !in word && q.areTyped(lettersOnly(word))

        private fun leadOver(word: String): Float = when {
            word in q.never -> Float.POSITIVE_INFINITY
            spells(q.onScreen, word) || isOnTheSameKeys(word) -> 0f
            // Letters that no list has and that are all there of two words are rather these than one: here the letters need the lead.
            isUnknown && missOnlySpace(word) -> -rule.lead
            else -> rule.lead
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

        /** [word] has all its evidence. */
        private fun done(word: String) {
            val number = number()
            val lead = leadOver(word)
            if (word == q.onScreen) {
                onScreenNumber = number
            } else if (lead.isFinite()) {
                // The lead that two words have over the letters is none over other words.
                val rank = if (lead == 0f) number else number - rule.lead
                if (rank > otherRank) {
                    other = word
                    otherRank = rank
                    otherNumber = number
                    otherLead = lead
                }
            }
            if (number > most) {
                allOdds *= exp((most - number).toDouble())
                most = number
            }
            allOdds += exp((number - most).toDouble())
            seen += word
            readings?.add(WordReading(word, evidence.copyOf(), lead))
            evidence.fill(0f)
        }

        /** Two words each, nearest to the presses with the Space between them missed or on a letter above it. */
        private fun pairs(): List<String> {
            val n = reading.size
            val left = arrayOfNulls<NearestWords.Best>(n + 1)
            val right = arrayOfNulls<NearestWords.Best>(n + 1)
            for (k in 1 until n) {
                left[k] = half(from = 0, count = k)
                right[k] = half(from = k, count = n - k)
            }
            val pairs = NearestWords.Best(PAIRS)
            for (k in 1 until n) for (low in 0..1) {
                if (low == 1 && (k + 1 >= n || !reading.aboveSpace[k])) continue
                val a = left[k]!!
                val b = right[k + low]!!
                for (i in 0 until a.size) for (j in 0 until b.size) {
                    pairs.offer(((k * 2 + low) * HALVES + i) * HALVES + j, a.fitAt(i) + b.fitAt(j))
                }
            }
            return List(pairs.size) { p ->
                val code = pairs.places[p]
                val low = code / (HALVES * HALVES) % 2
                val k = code / (HALVES * HALVES * 2)
                val a = left[k]!!.places[code / HALVES % HALVES]
                val b = right[k + low]!!.places[code % HALVES]
                general.texts[a] + " " + general.texts[b]
            }
        }

        /** The words nearest to [count] presses from one on, by how well they fit and how frequent they are. */
        private fun half(from: Int, count: Int) = NearestWords.Best(HALVES).also { nearest.searchPart(generalLetters, from, count, it, ::frequency) }

        private fun frequency(place: Int): Float = -RANK_WEIGHT * ln(general.rankAt(place) + 3f)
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
