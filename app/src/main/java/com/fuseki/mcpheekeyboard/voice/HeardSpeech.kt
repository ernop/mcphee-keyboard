package com.fuseki.mcpheekeyboard.voice

import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.speech.AlternativeSpans
import android.speech.RecognitionPart
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.annotation.RequiresApi
import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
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
     * For each stretch that could also be read another way, how many other ways. Null when the recognizer does not say:
     * Google's leaves this out both when there are none and when it does not look for them.
     */
    val otherReadings: List<Int>?,
)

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

/** Everything a final or segment result says. Before Android 14 that is its text. */
internal fun heardIn(results: Bundle?): HeardSpeech? {
    val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
    if (results == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return heardSpeech(texts, emptyList(), null)
    val parts = results.getParcelableArrayList(SpeechRecognizer.RECOGNITION_PARTS, RecognitionPart::class.java).orEmpty()
    return heardSpeech(texts, parts.map { HeardPart(it.formattedText ?: it.rawText, it.confidenceLevel, it.timestampMillis) }, stretchesIn(results))
}

/** Android documents [AlternativeSpans]. Google's recognizer on the phone sends a Bundle in place of each. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun stretchesIn(results: Bundle): List<List<HeardStretch>>? {
    val ofEachText = results.getParcelableArrayList(SpeechRecognizer.RESULTS_ALTERNATIVES, Parcelable::class.java) ?: return null
    return ofEachText.map { stretches ->
        when (stretches) {
            is AlternativeSpans -> stretches.spans.map { HeardStretch(it.startPosition, it.endPosition, it.alternatives) }
            is Bundle -> stretches.getParcelableArrayList("alternative_spans", Bundle::class.java).orEmpty().map {
                HeardStretch(it.getInt("start"), it.getInt("end"), it.getStringArrayList("alternatives").orEmpty())
            }
            else -> {
                Log.e("VoiceDictation", "VOICE_ALTERNATIVES_UNKNOWN type=${stretches.javaClass.name}")
                return null
            }
        }
    }
}
