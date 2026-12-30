package com.fuseki.mcpheekeyboard.voice

import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import com.fuseki.mcpheekeyboard.writing.WritingArchiveHelper

// Synthetic word metadata for archived dictation tests.
/** A word of a result, or several. Any [certainty] but 1 to 5 and a time of 0 or less mean that none was given. */
internal data class HeardPart(val text: String, val certainty: Int, val startMs: Long)

/** The characters [start] until [end] of a result's text, and what else they may have been. */
internal data class HeardStretch(val start: Int, val end: Int, val readings: List<String>)

/**
 * The first text of a result, with what [parts] say about its words, and the stretches of it: [stretches] has an entry for
 * each text. Null when no text has a word.
 *
 * The parts can be fewer than the words, and formatted otherwise. A word that none of them clearly belongs to stays unknown.
 */
internal fun heardSpeech(texts: List<String>, parts: List<HeardPart>, stretches: List<List<HeardStretch>>?): HeardSpeech? {
    val index = texts.indexOfFirst { it.isNotBlank() }
    if (index < 0) return null
    val text = texts[index]
    val given = parts.flatMap { part ->
        val certainty = part.certainty.takeIf { it in 1..5 }
        // The time is that of the part's first word.
        WritingArchiveHelper.wordsOf(part.text).mapIndexed { i, word ->
            bareWord(word) to HeardWord(certainty, part.startMs.takeIf { i == 0 && it > 0 })
        }
    }
    val words = WritingArchiveHelper.wordsOf(text).map(::bareWord)
    val fromTheStart = McpheeNativeBridge.placesIn(words, given.map { it.first })
    val fromTheEnd = McpheeNativeBridge.placesIn(words.asReversed(), given.map { it.first }.asReversed())
    return HeardSpeech(
        text = text.trim(),
        words = words.indices.map { i ->
            // Of the same word said twice, the one that a single part belongs to is known only if both ways to look for it agree.
            val place = fromTheStart[i]
            if (place >= 0 && place == given.lastIndex - fromTheEnd[words.lastIndex - i]) given[place].second else HeardWord()
        },
        otherReadings = stretches?.getOrNull(index)
            ?.map { stretch -> stretch.readings.count { !it.standsAt(stretch, text) } }
            ?.filter { it > 0 },
    )
}

private fun bareWord(word: String): String = word.filter(Char::isLetterOrDigit).lowercase().ifEmpty { word }

/** Whether this reading is the one that [text] already has. */
private fun String.standsAt(stretch: HeardStretch, text: String): Boolean =
    length == stretch.end - stretch.start && text.startsWith(this, stretch.start)
