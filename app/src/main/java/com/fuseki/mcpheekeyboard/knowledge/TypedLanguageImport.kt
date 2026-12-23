package com.fuseki.mcpheekeyboard.knowledge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/** How often the user typed each word, and each pair of words in a row, somewhere other than this phone. */
data class TypedCounts(
    val words: Map<String, Int> = emptyMap(),
    val pairs: Map<String, Map<String, Int>> = emptyMap(),
) {
    companion object {
        val EMPTY = TypedCounts()
    }
}

/**
 * The payload of `scripts/backfill-personal-dict.py --apply`: the words its evidence accepts (as
 * displayed) and [counts] of what was typed on the computer and in sent mail. It holds counts only,
 * never sentences. Each import replaces the previous one whole.
 */
data class TypedLanguageImport(val words: List<String>, val counts: TypedCounts) {
    companion object {
        private const val VERSION = 1

        /** Throws [IllegalArgumentException] when [raw] is not a complete payload of this version. */
        fun parse(raw: String): TypedLanguageImport {
            val root = Json.parseToJsonElement(raw).jsonObject
            require(root["version"]?.jsonPrimitive?.int == VERSION) { "Unsupported typed language version" }
            val words = root.getValue("words").jsonArray.map { it.jsonPrimitive.content.also(::requireWord) }
            val counts = root.getValue("word_counts").jsonObject.entries.associate { (word, n) ->
                requireWord(word)
                word to n.jsonPrimitive.int.also(::requireCount)
            }
            val pairs = HashMap<String, HashMap<String, Int>>()
            for (row in root.getValue("pair_counts").jsonArray) {
                val (first, second, n) = row.jsonArray.also { require(it.size == 3) { "Expected word, word, count" } }
                val previous = first.jsonPrimitive.content.also(::requireWord)
                val next = second.jsonPrimitive.content.also(::requireWord)
                pairs.getOrPut(previous) { HashMap() }[next] = n.jsonPrimitive.int.also(::requireCount)
            }
            return TypedLanguageImport(words, TypedCounts(counts, pairs))
        }

        private fun requireWord(word: String) = require(
            word.isNotEmpty() && word.lowercase(Locale.US).all { it in 'a'..'z' || it == '\'' },
        ) { "Not a single word" }

        private fun requireCount(n: Int) = require(n > 0) { "Not a count" }
    }
}
