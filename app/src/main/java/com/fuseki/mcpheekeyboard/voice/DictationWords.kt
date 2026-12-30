package com.fuseki.mcpheekeyboard.voice

/** How many words of a list for the recognizer came from where. A word with several sources counts for the first. */
data class WordSources(
    /** The dictation so far and the text in the field. */
    val text: Int = 0,
    /** Put in by the user for words that the recognizer missed. */
    val mended: Int = 0,
    val saved: Int = 0,
    /** Learned from the user's typing. */
    val learned: Int = 0,
)

/** The user's words for the recognizer, each once and as the user writes it. */
data class DictationWords(val list: List<String> = emptyList(), val sources: WordSources = WordSources())
