package com.fuseki.mcpheekeyboard.voice

import com.fuseki.mcpheekeyboard.writing.WritingArchiveHelper

/**
 * What the recognizer says about one word: how sure it is, from 1 (least) to 5, and when the word began. Null is not
 * known, which is neither sure nor unsure.
 */
data class HeardWord(val certainty: Int? = null, val startMs: Long? = null) {

    /** This word and [next], written together as one: only as sure as both are known to be. */
    fun joinedWith(next: HeardWord) =
        HeardWord(if (certainty == null || next.certainty == null) null else minOf(certainty, next.certainty), startMs)

    companion object {
        /** One for each word of [text], with nothing known. */
        fun unknown(text: String): List<HeardWord> = List(WritingArchiveHelper.countWords(text)) { HeardWord() }
    }
}

/** One finished piece of speech, with everything the recognizer says about it. */
internal data class HeardSpeech(
    val text: String,
    /** One for each word of [text]. The times count from when the microphone opened. */
    val words: List<HeardWord>,
    /**
     * For each stretch that could also be read another way, how many other ways. Null when the recognizer does not say.
     */
    val otherReadings: List<Int>?,
)
