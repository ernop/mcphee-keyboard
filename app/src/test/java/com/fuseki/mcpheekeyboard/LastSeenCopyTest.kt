package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.clipboard.LastSeenCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LastSeenCopyTest {

    /** "abc" copied at 1000, taken into the history, deleted there and copied again at 5000. */
    @Test
    fun theSameTextCopiedAgainIsANewCopy() {
        val lastCopy = LastSeenCopy()
        assertTrue(lastCopy.markSeen(1000L, "abc"))
        assertTrue(lastCopy.markSeen(5000L, "abc"))
    }

    /** Every field start reads the clipboard: a deleted clip still on it must not come back by itself. */
    @Test
    fun theSameCopyReadAgainIsNotNew() {
        val lastCopy = LastSeenCopy()
        assertTrue(lastCopy.markSeen(1000L, "abc"))
        assertFalse(lastCopy.markSeen(1000L, "abc"))
        assertFalse(lastCopy.markSeen(1000L, "abc"))
    }

    @Test
    fun anotherTextIsANewCopy() {
        val lastCopy = LastSeenCopy()
        assertTrue(lastCopy.markSeen(1000L, "abc"))
        assertTrue(lastCopy.markSeen(2000L, "def"))
        assertTrue(lastCopy.markSeen(3000L, "abc"))
    }

    /**
     * "abc", copied in an ordinary field, still lies on the clipboard while a password field is open. Taken
     * for private there, it would be skipped when it is copied again. A copy made in that field is private.
     */
    @Test
    fun aCopySeenBeforeAPrivateFieldIsNotPrivate() {
        val lastCopy = LastSeenCopy()
        lastCopy.markSeen(1000L, "abc")
        assertTrue(lastCopy.isLastSeen(1000L, "abc"))
        assertFalse(lastCopy.isLastSeen(5000L, "abc"))
        assertFalse(lastCopy.isLastSeen(1000L, "def"))
        assertFalse(LastSeenCopy().isLastSeen(null, null))

        val suppress = body("fun markCurrentClipboardSuppressed(")
        val check = suppress.indexOf("if (lastCopy.isLastSeen(descTimestamp, fingerprintText)) return")
        assertTrue(check in 0 until suppress.indexOf("suppressionTracker.suppressClip("))
    }

    /** The time comes from the clip on the system clipboard; a clip not yet placed there has none. */
    @Test
    fun theHistoryAlwaysPassesTheTimeOfTheClipOnTheSystemClipboard() {
        fun marks(signature: String) =
            Regex("""lastCopy\.markSeen\(([^()]+)\)""").findAll(body(signature)).map { it.groupValues[1] }.toList()
        assertEquals(
            listOf("clip.description.timestamp, uriKey", "clip.description.timestamp, text"),
            marks("fun captureCurrentClipboard("),
        )
        assertEquals(listOf("clip.description.timestamp, uriKey"), marks("suspend fun capturePrimaryImageNow("))
        assertEquals(listOf("live.description.timestamp, content"), marks("fun copyToSystemClipboard("))
        // An image used from the history has to be taken as a new copy: only the newest ones are kept.
        assertFalse("markSeen" in body("fun copyImageToSystemClipboard("))
    }

    /** The source of one function of the repository, which needs Android to run. */
    private fun body(signature: String): String {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val repository = File(src, "com/fuseki/mcpheekeyboard/clipboard/ClipboardRepository.kt").readText()
        val start = repository.indexOf(signature)
        check(start >= 0) { signature }
        return repository.substring(start, repository.indexOf("\n    }\n", start))
    }
}
