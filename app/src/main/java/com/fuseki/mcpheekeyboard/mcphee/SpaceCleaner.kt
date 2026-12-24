package com.fuseki.mcpheekeyboard.mcphee

/**
 * Pure-Kotlin full-block spacing hygiene pass for McPhee Mode's 1-tap `Fix spaces` button.
 *
 * Cleans:
 * - Invisible pasted Unicode junk (ZWSP/BOM, preserving ZWJ/ZWNJ for emoji and scripts) and NBSP/tabs -> standard space
 * - Repeated spaces (`"  "` -> `" "`) while preserving paragraph newlines
 * - Stray spaces before punctuation that closes a word (`"hello , world ."` -> `"hello, world."`)
 *   and right after opening brackets (`"( hello )"` -> `"(hello)"`). Punctuation that begins
 *   something new keeps its space (`"ok :)"`, `"the .env file"`, `"a .50 bolt"`, `"- [ ] task"`)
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
    private const val SENTENCE_ENDS = ".!?\u2026"
    private const val TRAILING_CLOSERS = "\"'\u2019\u201d)]"
    // Protected spans share McPheeSpec's canonical core exclusions (URLs, www., emails, backtick code).
    private val protectedSpanRegex: Regex
        get() = McPheeSpec.get().coreExclusionRegex
    // A mark belongs to the side it touches. After a space it closes the word before it only if nothing
    // is attached to its right; otherwise it begins something new (`:)`, `.env`, `.50`, `!important`).
    // After an opening bracket or a separator there is no word to close (`[ ]`, `yes / ? / no`).
    private const val AFTER_WORD = """(?<=[^\s(\[\{/|=\u2013\u2014-])"""
    // Nothing is attached: white space or the line's end follows, or an emoji, which is a word of its own.
    private const val UNATTACHED = """(?:\s|$|\p{So})"""
    private val SPACE_BEFORE_PUNCT_RE = Regex(
        AFTER_WORD + " +(" +
            // These never begin anything, apart from the face `):`.
            """,|[)\]](?!-?:)""" +
            // One dot, or a run of `!` and `?`: only closing marks may be attached. Behind `,` `;` or `:`
            // it closes no word, it stands for one (`Time: ?`).
            """|(?<![,;:] )(?!\.\.)[.!?]+(?=[)\]\}"'\u2019\u201d*_,;:]*""" + UNATTACHED + ")" +
            // A bracket behind these makes a face, so only a quote may be attached.
            """|[;:](?=["'\u2019\u201d]*""" + UNATTACHED + ")" +
            ")",
    )
    // With a bracket opened before it, `):` is no face but the end of that bracket (`( nice ): yes`).
    private val SPACE_BEFORE_CLOSE_RE = Regex("""([(\[][^()\[\]]*)""" + AFTER_WORD + """ +(?=[)\]])""")
    // A sentence end typed behind the space instead of before it (`done .Next`).
    private val SENTENCE_END_AFTER_SPACE_RE = Regex(AFTER_WORD + """ +([.!?])(?=[A-Z][a-z]|I\b)""")
    // The first group is the eyes of a face (`:( so`); like an empty box (`[ ]`) it keeps its space.
    private val SPACE_AFTER_OPEN_RE = Regex("""([:;=][-']?[(\[]*)?([(\[]) +(?![)\]])""")
    // Missing space after comma/semicolon/exclamation/question followed by letter, or period followed by Uppercase.
    // The marks have to close a word: at the start of a token they begin something (`!important`, `;P`).
    private val MISSING_SPACE_AFTER_CLAUSE_RE =
        Regex("""(?<=[^\s(\[\{"'\u2018\u201c,!?;]|[^\s(\[\{]["'])([,!?;]+)([A-Za-z])""")
    private val MISSING_SPACE_AFTER_PERIOD_RE = Regex("""([a-z]{2,}|[\)\]"'\u201d])\.([A-Z][a-z])""")

    private const val ESC_CHAR = '\uE000'
    private const val SPAN_MARKER = '\uE001'
    private const val LITERAL_ESC_MARKER = '\uE002'
    private const val SPAN_END = '\uE003'
    private const val NIBBLE_BASE = 0xE010

    private fun encodeSpanToken(index: Int, out: StringBuilder) {
        out.append(ESC_CHAR).append(SPAN_MARKER)
        // Encode index using PUA nibbles so no spacing/punctuation regex can interact with it.
        var v = index
        val start = out.length
        do {
            out.append((NIBBLE_BASE + (v and 0xF)).toChar())
            v = v ushr 4
        } while (v != 0)
        // Order does not affect round-trip as long as decode matches; keep little-endian for simplicity.
        if (out.length == start) out.append(NIBBLE_BASE.toChar())
        out.append(SPAN_END)
    }

    private fun appendEscapedSegment(segment: String, out: StringBuilder) {
        var i = 0
        while (i < segment.length) {
            val ch = segment[i]
            if (ch == ESC_CHAR) {
                out.append(ESC_CHAR).append(LITERAL_ESC_MARKER)
            } else {
                out.append(ch)
            }
            i++
        }
    }

    private fun restoreProtectedSpans(encoded: String, protected: List<String>): String {
        val out = StringBuilder(encoded.length)
        var i = 0
        while (i < encoded.length) {
            val ch = encoded[i]
            if (ch == ESC_CHAR && i + 1 < encoded.length) {
                when (encoded[i + 1]) {
                    LITERAL_ESC_MARKER -> {
                        out.append(ESC_CHAR)
                        i += 2
                        continue
                    }
                    SPAN_MARKER -> {
                        var j = i + 2
                        var idx = 0
                        var shift = 0
                        while (j < encoded.length && encoded[j] != SPAN_END) {
                            idx = idx or ((encoded[j].code - NIBBLE_BASE) shl shift)
                            shift += 4
                            j++
                        }
                        if (j < encoded.length && encoded[j] == SPAN_END && idx in protected.indices) {
                            out.append(protected[idx])
                            i = j + 1
                            continue
                        }
                    }
                }
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    fun clean(input: String): CleanResult {
        if (input.isEmpty()) return CleanResult(input, 0)
        var changes = 0

        // Preserve URLs, emails, and inline backtick code verbatim via collision-free escaped PUA tokens.
        val protected = ArrayList<String>()
        val encoded = StringBuilder(input.length + 16)
        var cursor = 0
        for (match in protectedSpanRegex.findAll(input)) {
            if (match.range.first > cursor) {
                appendEscapedSegment(input.substring(cursor, match.range.first), encoded)
            }
            val idx = protected.size
            protected.add(match.value)
            encodeSpanToken(idx, encoded)
            cursor = match.range.last + 1
        }
        if (cursor < input.length) {
            appendEscapedSegment(input.substring(cursor), encoded)
        }
        var working = encoded.toString()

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
            // Match McPheeEngine.classifySpaceRun: preserve deliberate exact two-space sentence gaps,
            // collapse 3+ sentence spaces to two, and collapse mid-sentence runs to one.
            line = MULTI_SPACE_RE.replace(line) { m ->
                val runStart = m.range.first
                var idx = runStart - 1
                while (idx >= 0 && line[idx] in TRAILING_CLOSERS) idx--
                val afterSentence = idx >= 0 && line[idx] in SENTENCE_ENDS
                if (afterSentence && m.value.length == 2) {
                    m.value
                } else {
                    changes++
                    if (afterSentence) "  " else " "
                }
            }
            line = SPACE_BEFORE_PUNCT_RE.replace(line) { m ->
                changes++
                m.groupValues[1]
            }
            line = SPACE_BEFORE_CLOSE_RE.replace(line) { m ->
                changes++
                m.groupValues[1]
            }
            line = SENTENCE_END_AFTER_SPACE_RE.replace(line) { m ->
                changes++
                "${m.groupValues[1]} "
            }
            line = SPACE_AFTER_OPEN_RE.replace(line) { m ->
                if (m.groupValues[1].isNotEmpty()) return@replace m.value
                changes++
                m.groupValues[2]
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
        val out = restoreProtectedSpans(cleanedLines.joinToString("\n"), protected)
        return CleanResult(text = out, changeCount = if (out == input) 0 else changes.coerceAtLeast(1))
    }
}
