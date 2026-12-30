package com.fuseki.mcpheekeyboard.mcphee

/**
 * Reversible word-by-word deletion session for a horizontal Backspace scrub.
 *
 * Step `0` keeps the original caret or selection untouched (cancel). Each step `1..maxStep` marks
 * one additional [Deletion.lastWord] stop backward from [anchorEnd]. When text was already
 * selected before scrubbing began, step `1` marks that existing selection and steps `2..maxStep`
 * extend leftward word-by-word before it.
 */
internal class BackspaceScrubSession private constructor(
    val origStart: Int,
    val origEnd: Int,
    val anchorEnd: Int,
    val canPreviewSelection: Boolean,
    private val stops: IntArray,
) {
    var previewedStep: Int = 0
        private set

    val maxStep: Int get() = stops.lastIndex

    /** UTF-16 characters before [anchorEnd] deleted if released at [step] (`0` when cancelled). */
    fun deleteCharsAt(step: Int): Int = stops[step.coerceIn(0, maxStep)]

    /** Editor selection `(start, end)` to preview for [step], or null when the editor gives no offsets. */
    fun previewSelectionFor(step: Int): Pair<Int, Int>? {
        if (!canPreviewSelection) return null
        val clamped = step.coerceIn(0, maxStep)
        if (clamped == 0) return origStart to origEnd
        val chars = stops[clamped]
        return (anchorEnd - chars).coerceAtLeast(0) to anchorEnd
    }

    fun markPreviewed(step: Int) {
        previewedStep = step.coerceIn(0, maxStep)
    }

    fun matches(original: EditorWindow, live: EditorWindow?): Boolean {
        val selection = previewSelectionFor(previewedStep) ?: return false
        return live != null && live.valid && live.offset == original.offset && live.text == original.text &&
            live.offset + live.start == selection.first && live.offset + live.end == selection.second
    }

    companion object {
        fun at(w: EditorWindow): BackspaceScrubSession {
            require(w.valid)
            return create(w.text.substring(0, w.low), w.high - w.low,
                w.offset + w.start, w.offset + w.end, w.offset + w.high)
        }

        fun create(
            beforeSelection: String,
            selectedChars: Int = 0,
            origStart: Int = -1,
            origEnd: Int = -1,
            anchorEnd: Int = -1,
        ): BackspaceScrubSession {
            val prefixStops = Deletion.wordStopsBefore(beforeSelection)
            val stops = if (selectedChars > 0) {
                IntArray(prefixStops.size + 1) { i ->
                    if (i == 0) 0 else selectedChars + prefixStops[i - 1]
                }
            } else {
                prefixStops
            }
            val canPreview = origStart >= 0 && origEnd >= 0 && anchorEnd >= 0
            return BackspaceScrubSession(
                origStart = origStart,
                origEnd = origEnd,
                anchorEnd = anchorEnd,
                canPreviewSelection = canPreview,
                stops = stops,
            )
        }
    }
}
