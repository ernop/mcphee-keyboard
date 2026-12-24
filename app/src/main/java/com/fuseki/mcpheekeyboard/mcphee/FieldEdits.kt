package com.fuseki.mcpheekeyboard.mcphee

import java.util.concurrent.atomic.AtomicLong

/**
 * Counts the keyboard's edits sent to the editor ([MeteredInputConnection]). A field read
 * reflects the edits sent before it, since the editor answers it after them, but an edit sent while
 * it runs may or may not show, so a read is applied only if the count did not change while it ran.
 * Selection changes the keyboard did not make advance inputGeneration instead; dropping what the
 * keyboard knew of the field is not an edit and does not count. The count may be read on any thread.
 */
internal class FieldEditClock {
    private val count = AtomicLong()

    fun edited() {
        count.incrementAndGet()
    }

    fun mark(): Long = count.get()

    fun unchangedSince(mark: Long): Boolean = count.get() == mark
}
