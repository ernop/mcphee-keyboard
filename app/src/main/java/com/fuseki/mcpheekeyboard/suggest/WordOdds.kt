package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * How likely a word is after the word before it, as one mixture of six estimates: how often the user wrote this
 * pair of words and this word, how common the pair and the word are in general English, that it is one of the
 * many words nobody counted, and how word-like the spelling is. The last one gives every string some odds, so
 * that no word is impossible.
 */
internal class WordOdds(
    private val general: GeneralWords,
    private val bigrams: SwipeBigramTable,
    private val mixture: MeantWordRule.Mixture,
) {
    /**
     * What any word may have behind an apostrophe, and the share that has it of all listed words with an apostrophe. The other
     * endings belong to the words that are listed with them: `don't`, `I'm`.
     */
    val endings: Map<String, Float> = run {
        val marked = (0 until general.size).filter { '\'' in general.textAt(it) }
        val all = marked.sumOf { general.share(it).toDouble() }
        listOf("s", "d", "ll", "re", "ve").associateWith { ending ->
            marked.sumOf { if (general.textAt(it).endsWith("'$ending")) general.share(it) / all else 0.0 }.toFloat()
        }
    }

    /**
     * What is known of the words that follow [previous] ([PersonalTypingModel.contextOf]). [isListed] tells whether
     * the dictionary or a list of the user has a word. Where an apostrophe [isTyped], it divides the word: any may stand in
     * front of it, and behind it one of the [endings] or any other, as likely as the spelling goes on like that.
     */
    inner class After(
        private val previous: String,
        private val personal: PersonalTypingModel,
        private val isTyped: Boolean,
        private val isListed: (String) -> Boolean,
    ) {
        private val id = general.pairId(previous)

        /** The log of the odds of [word]; of two words, one after the other. */
        fun logOf(word: String): Float {
            val space = word.indexOf(' ')
            if (space < 0) return max(LEAST, ln(odds(word)))
            val first = word.substring(0, space)
            return max(LEAST, max(LEAST, ln(odds(first))) + After(first, personal, isTyped, isListed).logOf(word.substring(space + 1)))
        }

        private fun odds(word: String): Float {
            val place = general.placeOf(word)
            val listed = mixture.ownPair * ownPair(word) + mixture.ownWord * ownWord(word) +
                mixture.generalPair * generalPair(place) + mixture.generalWord * general.share(place) +
                mixture.rareWord * rareWord(word, place) + mixture.spelling * exp(general.spelling(word, place))
            val mark = if (isTyped) word.lastIndexOf('\'') else -1
            if (mark < 0) return listed
            val ending = endings[word.substring(mark + 1)] ?: 0f
            return listed + odds(word.substring(0, mark)) * (ending + mixture.spelling * exp(general.spellingFrom(word, mark + 1)))
        }

        private fun ownPair(word: String): Float = personal.pairShare(previous, word)

        private fun ownWord(word: String): Float = personal.wordShare(word)

        private fun generalPair(place: Int): Float {
            val halfBits = if (id < 0 || place < 0) 0 else bigrams.lookupHalfBits(id, general.pairId(place))
            return if (halfBits > 0) HALF_BITS[halfBits] else 0f
        }

        /** A word that is listed, but not how frequent it is. */
        private fun rareWord(word: String, place: Int): Float = if (place < 0 && isListed(word)) general.rareShare else 0f

        /** The [ESTIMATES] for [word]; of two words, those of the first. */
        fun estimates(word: String): FloatArray {
            val first = word.substringBefore(' ')
            val place = general.placeOf(first)
            return floatArrayOf(
                ownPair(first), ownWord(first), generalPair(place), general.share(place), rareWord(first, place),
                exp(general.spelling(first, place)),
            )
        }
    }

    companion object {
        /** The estimates by the names they have in the rule's file ([MeantWordRule.Mixture]). */
        val ESTIMATES: List<String> = MeantWordRule.Mixture.serializer().descriptor.let { file -> List(file.elementsCount, file::getElementName) }

        /** The log of 1e-30: below any word, and still a number. */
        private const val LEAST = -69f

        /** `en-bigrams.txt` gives -2 log2 of the odds of the second word after the first. */
        private val HALF_BITS = FloatArray(256) { exp(-0.5 * ln(2.0) * it).toFloat() }
    }
}
