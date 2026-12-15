package com.fuseki.mcpheekeyboard.mcphee

/**
 * Pure-Kotlin full-block spacing hygiene pass for McPhee Mode's 1-tap `Fix spaces` button.
 *
 * Cleans:
 * - Invisible pasted Unicode junk (ZWSP/BOM, preserving ZWJ/ZWNJ for emoji and scripts) and NBSP/tabs -> standard space
 * - Repeated spaces (`"  "` -> `" "`) while preserving paragraph newlines
 * - Stray spaces before closing punctuation (`"hello , world ."` -> `"hello, world."`)
 *   and right after opening brackets (`"( hello )"` -> `"(hello)"`)
 * - Missing space after clause/sentence punctuation (`"one,two"` -> `"one, two"`,
 *   `"done.Next"` -> `"done. Next"`) without breaking URLs, emails, decimals, or filenames
 * - Leading/trailing stray spaces on lines
 */
object SpaceCleaner {

    data class CleanResult(
        val text: String,
        val changeCount: Int,
    )

    // Keep U+200C (ZWNJ) and U+200D (ZWJ) intact so compound emoji (e.g. 👩‍💻) and script joiners are never corrupted.
    private val INVISIBLE_RE = Regex("[\u200B\uFEFF]")
    private val NBSP_TAB_RE = Regex("[\u00A0\t]+")
    private val MULTI_SPACE_RE = Regex(" {2,}")
    private val URL_OR_EMAIL_RE = Regex("""(?:https?://|www\.)\S+|\S+@\S+\.\S+""")
    // Stray space before single punctuation (does not collapse intentional "word ..." ellipsis spacing).
    private val SPACE_BEFORE_PUNCT_RE = Regex(""" +([,!?;:\)\]]|\.(?!\.))""")
    private val SPACE_AFTER_OPEN_RE = Regex("""([\(\[]) +""")
    // Missing space after comma/semicolon/exclamation/question followed by letter, or period followed by Uppercase.
    private val MISSING_SPACE_AFTER_CLAUSE_RE = Regex("""([,!?;])([A-Za-z])""")
    private val MISSING_SPACE_AFTER_PERIOD_RE = Regex("""([a-z]{2,}|[\)\]"'\u201d])\.([A-Z][a-z])""")

    fun clean(input: String): CleanResult {
        if (input.isEmpty()) return CleanResult(input, 0)
        var changes = 0

        // Preserve URLs and emails verbatim via temporary tokens so punctuation rules never touch them.
        val protected = ArrayList<String>()
        var working = URL_OR_EMAIL_RE.replace(input) { m ->
            val idx = protected.size
            protected.add(m.value)
            "\uE000$idx\uE001"
        }

        val noInv = working.replace(INVISIBLE_RE) { changes++; "" }
        working = noInv

        val noNbsp = working.replace(NBSP_TAB_RE) { changes++; " " }
        working = noNbsp

        val lines = working.split('\n')
        val cleanedLines = lines.map { rawLine ->
            var line = rawLine
            val trimmedEnd = line.trimEnd(' ')
            if (trimmedEnd.length != line.length) {
                changes++
                line = trimmedEnd
            }
            val trimmedStart = line.trimStart(' ')
            if (trimmedStart.length != line.length) {
                changes++
                line = trimmedStart
            }
            line = MULTI_SPACE_RE.replace(line) { changes++; " " }
            line = SPACE_BEFORE_PUNCT_RE.replace(line) { m ->
                changes++
                m.groupValues[1]
            }
            line = SPACE_AFTER_OPEN_RE.replace(line) { m ->
                changes++
                m.groupValues[1]
            }
            line = MISSING_SPACE_AFTER_CLAUSE_RE.replace(line) { m ->
                changes++
                "${m.groupValues[1]} ${m.groupValues[2]}"
            }
            line = MISSING_SPACE_AFTER_PERIOD_RE.replace(line) { m ->
                changes++
                "${m.groupValues[1]}. ${m.groupValues[2]}"
            }
            line
        }
        var out = cleanedLines.joinToString("\n")
        for (i in protected.indices) {
            out = out.replace("\uE000$i\uE001", protected[i])
        }
        return CleanResult(text = out, changeCount = if (out == input) 0 else changes.coerceAtLeast(1))
    }
}
