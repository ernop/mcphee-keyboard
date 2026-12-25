package com.fuseki.mcpheekeyboard.suggest

/** The words that people write with one letter in messages, as `u` for `you`. What the file is for stands at its top. */
class OneLetterWords private constructor(
    /** The word by its letter. */
    val words: Map<Char, String>,
    /** The letters that nobody means as themselves in a sentence. */
    val never: Set<Char>,
) {
    companion object {
        const val ASSET = "one-letter-words.txt"

        fun parse(text: String): OneLetterWords {
            val lines = text.lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split(' ') }
            for (line in lines) require(line.size in 2..3 && line[0].singleOrNull() in 'a'..'z' && line.getOrElse(2) { "never" } == "never") { "ONE_LETTER_WORDS_LINE $line" }
            return OneLetterWords(lines.associate { it[0].single() to it[1] }, lines.filter { it.size == 3 }.mapTo(HashSet()) { it[0].single() })
        }
    }
}
