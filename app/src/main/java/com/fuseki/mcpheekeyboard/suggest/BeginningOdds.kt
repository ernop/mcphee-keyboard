package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.ListedWords
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import kotlin.math.exp

/**
 * How likely a word is to begin with some letters, and to be just them, after the word before it: the estimates and the
 * mixture of [WordOdds], each summed over all words with that beginning. How word-like the letters are counts for the
 * beginning only, since it does not say where the word ends. An apostrophe that was typed divides the word, as there.
 */
internal class BeginningOdds(
    private val general: GeneralWords,
    private val listedWords: ListedWords,
    private val mixture: MeantWordRule.Mixture,
) {
    private val odds = WordOdds(general, listedWords, mixture)
    private val endings = odds.endings
    private val bigrams = listedWords.pairs
    private val words = WordsByBeginning.of(general.texts, general.order) { mixture.generalWord.toDouble() * general.share(it) }
    private val known = WordsByBeginning.of(general.known, general.knownOrder) { mixture.knownWord.toDouble() * general.knownShare }

    /** By the id of a word, the places of those that follow it in general English, in the order of their letters. */
    private val following: Map<Int, IntArray>

    init {
        val before = HashMap<Int, ArrayList<Int>>()
        bigrams.forEachPair { first, second, _ -> before.getOrPut(second) { ArrayList() }.add(first) }
        val found = HashMap<Int, ArrayList<Int>>()
        for (word in general.order) before[general.pairId(word)]?.forEach { first -> found.getOrPut(first) { ArrayList() }.add(word) }
        following = found.mapValues { it.value.toIntArray() }
    }

    /** The words of the user: those [written], of [PersonalTypingModel.words], and those [listed] that the dictionary lacks. */
    inner class OwnWords(internal val personal: PersonalTypingModel, written: List<String>, listed: List<String>) {
        internal val written = WordsByBeginning.of(written) { mixture.ownWord.toDouble() * personal.wordShare(written[it]) }
        internal val listed = WordsByBeginning.of(listed, letterOrderOf(listed)) { mixture.knownWord.toDouble() * general.knownShare }
    }

    /** The odds after the word [previous] ([PersonalTypingModel.contextOf]). */
    inner class After(previous: String, own: OwnWords) {
        /** The words that may follow, a list for each estimate. */
        private val lists: List<WordsByBeginning>

        init {
            val id = general.pairId(previous)
            val pairs = following[id]?.let { next ->
                WordsByBeginning.of(general.texts, next) { mixture.generalPair.toDouble() * SwipeBigramTable.shareOf(bigrams.lookupHalfBits(id, general.pairId(it))) }
            }
            val ownPairs = own.personal.wordsAfter[previous]?.let { next ->
                WordsByBeginning.of(next) { mixture.ownPair.toDouble() * own.personal.pairShare(previous, next[it]) }
            }
            // The other lists hold each word by its own counts.
            val after = odds.After(previous, own.personal, isTyped = false) { false }
            val rest = WordsByBeginning.of(general.unlikeTheirCounts) { after.aboveCounts(general.unlikeTheirCounts[it]) }
            lists = listOfNotNull(words, known, own.written, own.listed, pairs, ownPairs, rest)
        }

        /** No letters yet. */
        val start: Beginning = Undivided("", 0f, IntArray(lists.size), IntArray(lists.size) { lists[it].size })

        /** The first [letters] of a word. */
        abstract inner class Beginning(
            val letters: String,
            /** The log of their odds by the spelling alone. */
            protected val spelling: Float,
        ) {
            /** The odds that the word begins with them. */
            abstract val begins: Double

            /** The odds that it has no others. */
            abstract val whole: Double

            /** The same with what the spelling says of them as a word. */
            abstract fun alone(): Double

            /** With one more behind them ([letterIndex]). */
            fun with(letter: Int): Beginning {
                val spelling = spelling + general.nextLetter(letters, letter)
                return if (letter == APOSTROPHE) Divided(this, spelling, "", spelling) else with('a' + letter, spelling)
            }

            protected abstract fun with(letter: Char, spelling: Float): Beginning
        }

        /** What the spelling of a word says of it, by the log of its odds. */
        private fun spelled(spelling: Float): Double = mixture.spelling * exp(spelling.toDouble())

        private inner class Undivided(
            letters: String,
            spelling: Float,
            /** In each of the [lists], the place of the first word that begins with the letters, and the one behind the last. */
            private val from: IntArray,
            private val until: IntArray,
        ) : Beginning(letters, spelling) {
            override val begins: Double
            override val whole: Double

            init {
                var begins = spelled(spelling)
                var whole = 0.0
                for (i in lists.indices) if (from[i] < until[i]) {
                    begins += lists[i].share(from[i], until[i])
                    whole += lists[i].share(from[i], lists[i].first(from[i], until[i], letters.length, 'a'))
                }
                this.begins = begins
                this.whole = whole
            }

            override fun with(letter: Char, spelling: Float): Beginning {
                val from = IntArray(lists.size) { lists[it].first(from[it], until[it], letters.length, letter) }
                val until = IntArray(lists.size) { lists[it].first(from[it], until[it], letters.length, letter + 1) }
                return Undivided(letters + letter, spelling, from, until)
            }

            override fun alone(): Double = whole + spelled(general.spelling(letters))
        }

        /** [front], an apostrophe that was typed, and [behind] it the first letters of an ending. */
        private inner class Divided(private val front: Beginning, private val spellingToMark: Float, private val behind: String, spelling: Float) :
            Beginning("${front.letters}'$behind", spelling) {
            private val ofFront: Double = front.alone()

            override val begins: Double = spelled(spelling) + ofListed { it.startsWith(letters) } + ofFront * when {
                // Nothing has to stand behind the mark: it may be a quote mark.
                behind.isEmpty() -> 1.0
                else -> endings.entries.sumOf { if (it.key.startsWith(behind)) it.value.toDouble() else 0.0 } + spelled(spelling - spellingToMark)
            }

            override val whole: Double = ofListed { it == letters } + ofFront * (endings[behind] ?: 0f)

            override fun alone(): Double =
                whole + ofFront * spelled(general.spellingFrom(letters, front.letters.length + 1)) + spelled(general.spelling(letters))

            /** The odds of the listed words with an apostrophe that [count]. */
            private inline fun ofListed(count: (String) -> Boolean): Double =
                lists.sumOf { list -> list.withApostrophe.entries.sumOf { if (count(it.key)) it.value else 0.0 } }

            override fun with(letter: Char, spelling: Float): Beginning = Divided(front, spellingToMark, behind + letter, spelling)
        }
    }
}
