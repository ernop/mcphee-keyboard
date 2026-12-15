package com.fuseki.mcpheekeyboard.clipboard

import java.security.MessageDigest

/**
 * Tracks private/incognito clipboard items by OS timestamp and non-reversible SHA-256 digest
 * (never retaining private plaintext) so clips created in incognito or password fields stay
 * excluded from SQLite history even after focus moves to a normal field.
 */
class ClipboardSuppressionTracker(
    private val maxTimestamps: Int = 32,
) {
    private val suppressedTimestamps = LinkedHashSet<Long>()
    private var activeSuppressedDigest: String? = null

    @Synchronized
    fun suppressClip(timestampMs: Long?, text: String?) {
        if (timestampMs != null && timestampMs > 0L) {
            recordTimestamp(timestampMs)
        }
        if (!text.isNullOrBlank()) {
            activeSuppressedDigest = sha256Hex(text)
        }
    }

    @Synchronized
    fun shouldSuppress(timestampMs: Long?, text: String?): Boolean {
        if (timestampMs != null && timestampMs > 0L && timestampMs in suppressedTimestamps) {
            return true
        }
        val activeDigest = activeSuppressedDigest ?: return false
        if (text.isNullOrBlank()) return false
        return sha256Hex(text) == activeDigest
    }

    @Synchronized
    fun onNormalClipObserved(timestampMs: Long?, text: String?) {
        if (shouldSuppress(timestampMs, text)) return
        // A genuinely different non-suppressed clip replaced the private primary clip.
        activeSuppressedDigest = null
    }

    private fun recordTimestamp(timestampMs: Long) {
        suppressedTimestamps.remove(timestampMs)
        suppressedTimestamps.add(timestampMs)
        while (suppressedTimestamps.size > maxTimestamps) {
            val oldest = suppressedTimestamps.iterator().next()
            suppressedTimestamps.remove(oldest)
        }
    }

    companion object {
        internal fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(text.toByteArray(Charsets.UTF_8))
            val out = CharArray(digest.size * 2)
            val hex = "0123456789abcdef"
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                out[i * 2] = hex[v ushr 4]
                out[i * 2 + 1] = hex[v and 0x0F]
            }
            return String(out)
        }
    }
}
