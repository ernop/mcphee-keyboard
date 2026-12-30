package com.fuseki.mcpheekeyboard.mcphee

/** Local projection of an editing run, in the window's UTF-16 offsets. No IPC on a letter. */
internal class ExpectedField(text: String, private val offset: Int, start: Int, end: Int) {
    private val buffer = StringBuilder(text)
    private var lo = minOf(start, end)
    private var hi = maxOf(start, end)
    private var composingStart: Int? = null
    private var composingEnd: Int? = null

    fun finishComposition() {
        composingStart = null
        composingEnd = null
    }

    fun composingRegion(start: Int, end: Int) {
        if (start == end) return finishComposition()
        composingStart = minOf(start, end) - offset
        composingEnd = maxOf(start, end) - offset
    }

    fun inheritComposition(prior: ExpectedField) {
        composingStart = prior.composingStart
        composingEnd = prior.composingEnd
    }
    private var valid = true

    fun matches(text: String, base: Int) = valid && base == offset && text.contentEquals(buffer)
    fun caretAt(a: Int, b: Int) = lo == minOf(a, b) && hi == maxOf(a, b)

    fun select(start: Int, end: Int) {
        lo = minOf(start, end) - offset
        hi = maxOf(start, end) - offset
    }

    fun write(text: CharSequence?, cursor: Int, composing: Boolean) {
        val from = composingStart ?: lo
        val to = composingEnd ?: hi
        if (!valid || text == null || from < 0 || to !in from..buffer.length || cursor != 1) {
            valid = false
            return
        }
        buffer.replace(from, to, text.toString())
        composingStart = from.takeIf { composing && text.isNotEmpty() }
        lo = from + text.length
        hi = lo
        composingEnd = composingStart?.let { lo }
    }

    fun delete(before: Int, after: Int) {
        if (!valid || composingStart != null || lo < 0 || hi !in lo..buffer.length || before < 0 || after < 0) {
            valid = false
            return
        }
        buffer.delete(hi, hi + minOf(after, buffer.length - hi))
        val n = minOf(before, lo)
        buffer.delete(lo - n, lo)
        lo -= n
        hi -= n
    }
}
