package com.fuseki.mcpheekeyboard.suggest

import com.fuseki.mcpheekeyboard.swipe.ListedWords
import com.fuseki.mcpheekeyboard.swipe.SwipeBigramTable
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * How likely a word is after the word before it, as one mixture of seven estimates: how often the user wrote this
 * pair of words and this word, how common the pair and the word are in general English, that it is one of the many
 * words the keyboard knows without a count, that it stands in the web list, and how word-like the spelling is. The
 * last one gives every string some odds, so that no word is impossible.
 */
internal class WordOdds(
    private val general: GeneralWords,
    private val listedWords: ListedWords,
    private val mixture: MeantWordRule.Mixture,
) {
    /**
     * What any word may have behind an apostrophe, and the share that has it of all listed words with an apostrophe. The other
     * endings belong to the words that are listed with them: `don't`, `I'm`.
     */
    val endings: Map<String, Float> = run {
        val marked = general.texts.indices.filter { '\'' in general.texts[it] }
        val all = marked.sumOf { general.share(it).toDouble() }
        listOf("s", "d", "ll", "re", "ve").associateWith { ending ->
            marked.sumOf { if (general.texts[it].endsWith("'$ending")) general.share(it) / all else 0.0 }.toFloat()
        }
    }

    /**
     * How many times oftener a clause begins behind [previous] than behind any word: by the subjects that follow it in general English and
     * in the user's texts, where many a sentence begins without a mark before it. Behind `my` or `the` hardly any does. For each of
     * [LexiconConstants.SUBJECTS], and at the end for all others.
     */
    private fun clausesAfter(previous: String, personal: PersonalTypingModel): FloatArray {
        val public = listedWords.subjectsAfter(general.pairId(previous))
        val anywhere = listedWords.subjects
        val words = public.words * PUBLIC_PART * anywhere.sum()
        val seen = 1 + general.subjects.sumOf { personal.bigramCount(previous, it) }
        val usual = 1 + personal.usesAfter(previous) * general.subjects.sumOf { personal.wordShare(it).toDouble() }
        fun oftener(here: Double, anywhere: Double) = ((seen + if (anywhere > 0) words * here / anywhere else 0.0) / (usual + words)).toFloat()
        return FloatArray(anywhere.size + 1) { i -> if (i < anywhere.size) oftener(public.shares[i], anywhere[i]) else oftener(public.shares.sum(), anywhere.sum()) }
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
        private val clauses by lazy(LazyThreadSafetyMode.NONE) { clausesAfter(previous, personal) }

        /** The log of the odds of [word]; of two words, one after the other. */
        fun logOf(word: String): Float {
            val space = word.indexOf(' ')
            if (space < 0) return max(LEAST, ln(odds(word)))
            val first = word.substring(0, space)
            return max(LEAST, ln(odds(first)) + After(first, personal, isTyped, isListed).logOf(word.substring(space + 1)))
        }

        /** The same for the letters typed. For them alone the web list counts: it speaks for leaving a string, not for writing one. */
        fun logOfTyped(word: String): Float = max(LEAST, ln(odds(word, webWord = mixture.webWord)))

        private fun odds(word: String, webWord: Float = 0f): Float {
            val place = general.placeOf(word)
            val listed = mixture.ownPair * ownPair(word) + mixture.ownWord * ownWord(word) +
                mixture.generalPair * generalPair(place) + mixture.generalWord * generalWord(word, place) +
                mixture.knownWord * knownWord(word, place) + webWord * general.webShare(word) + mixture.spelling * exp(general.spelling(word, place))
            val mark = if (isTyped) word.lastIndexOf('\'') else -1
            if (mark < 0) return listed
            val ending = endings[word.substring(mark + 1)] ?: 0f
            return listed + odds(word.substring(0, mark), webWord) * (ending + mixture.spelling * exp(general.spellingFrom(word, mark + 1)))
        }

        private fun ownPair(word: String): Float = own(word) { personal.pairShare(previous, it) }

        private fun ownWord(word: String): Float = here(word) * own(word) { personal.wordShare(it) }

        /**
         * What the user's texts say of [word]. People leave the apostrophe out, so `its` there may have been meant for `it's`:
         * it counts for both, for each by its part of the two in general English after the word before.
         */
        private inline fun own(word: String, uses: (String) -> Float): Float {
            val other = general.withSameLetters(word) ?: return uses(word)
            val isPlain = '\'' !in word
            val certain = if (isPlain) 0f else uses(word)
            val divided = uses(if (isPlain) word else other)
            if (divided == 0f) return certain
            val odds = general(word)
            return certain + divided * odds / (odds + general(other))
        }

        /** The odds of a listed word without what is known of the user. */
        private fun general(word: String): Float {
            val place = general.placeOf(word)
            return mixture.generalPair * generalPair(place) + mixture.generalWord * generalWord(word, place)
        }

        private fun generalPair(place: Int): Float {
            return if (place < 0) 0f else SwipeBigramTable.shareOf(listedWords.pairs.lookupHalfBits(id, general.pairId(place)))
        }

        private fun generalWord(word: String, place: Int): Float = here(word) * general.share(place)

        private val goesOn = listedWords.clauseGoesOnAfter(id)

        /** How many times likelier [word] is here than anywhere, before its pair with [previous] is looked at. */
        private fun here(word: String): Float {
            val subject = general.subjectOf(word)
            return if (subject < 0) 1f else if (goesOn && '\'' in word) BEGINS_ANYWAY else clauses[subject]
        }

        /** What the odds of [word] are above those that its own counts alone would give it ([GeneralWords.unlikeTheirCounts]). */
        fun aboveCounts(word: String): Double {
            val place = general.placeOf(word)
            return mixture.generalWord.toDouble() * (generalWord(word, place) - general.share(place)) +
                mixture.ownWord * (ownWord(word) - personal.wordShare(word)) + mixture.ownPair * (ownPair(word) - personal.pairShare(previous, word))
        }

        /** A word that is listed, but not how frequent it is. */
        private fun knownWord(word: String, place: Int): Float = if (place < 0 && isListed(word)) general.knownShare else 0f

        /** The [ESTIMATES] for [word]; of two words, those of the first. */
        fun estimates(word: String): FloatArray {
            val first = word.substringBefore(' ')
            val place = general.placeOf(first)
            return floatArrayOf(
                ownPair(first), ownWord(first), generalPair(place), generalWord(first, place), knownWord(first, place), general.webShare(first),
                exp(general.spelling(first, place)),
            )
        }
    }

    companion object {
        /** The estimates by the names they have in the rule's file ([MeantWordRule.Mixture]). */
        val ESTIMATES: List<String> = MeantWordRule.Mixture.serializer().descriptor.let { file -> List(file.elementsCount, file::getElementName) }

        /**
         * The public pairs of a word say as much of its subjects as this part of the words in which the rarest of them shows once. Between a
         * tenth and all of them the choice hardly changes.
         */
        private const val PUBLIC_PART = 0.3

        /**
         * How often a contraction begins a clause where another still goes on ("the trouble is it's shut"), as a part of how often it does
         * anywhere: in the recorded texts and, by the subjects that do not fit the verb ("is we"), in the public pairs hardly ever.
         */
        private const val BEGINS_ANYWAY = 0.02f

        /** The log of 1e-30: below any word, and still a number. */
        private const val LEAST = -69f
    }
}
