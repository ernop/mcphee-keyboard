package com.fuseki.mcpheekeyboard.clipboard

import java.util.Locale

data class ClipItem(
    val id: Long = 0L,
    val content: String,
    val timestamp: Long = System.currentTimeMillis(),
    val category: String = detectCategory(content),
    val isPinned: Boolean = false,
    val sourceApp: String? = null,
) {
    fun preview(maxLength: Int = 36): String = formatPreview(content, category, maxLength)

    fun urlHost(): String? = if (category == CATEGORY_URL) extractUrlHost(content) else null

    fun metadataSummary(): String = when (category) {
        CATEGORY_URL -> urlHost()?.let { "URL \u00b7 $it" } ?: "URL \u00b7 ${content.length} chars"
        CATEGORY_OTP -> "OTP \u00b7 ${content.trim().length} digits"
        CATEGORY_CODE -> "CODE \u00b7 ${content.length} chars"
        else -> {
            val words = content.trim().split(WHITESPACE_RUN_RE).count { it.isNotEmpty() }
            if (words >= 4) "TEXT \u00b7 ${words}w" else "TEXT \u00b7 ${content.length} chars"
        }
    }

    sealed class ClipDisplayEntry {
        data class Single(val clip: ClipItem) : ClipDisplayEntry()
        data class DomainGroup(val host: String, val clips: List<ClipItem>) : ClipDisplayEntry()
    }

    companion object {
        const val CATEGORY_TEXT = "text"
        const val CATEGORY_URL = "url"
        const val CATEGORY_CODE = "code"
        const val CATEGORY_OTP = "otp"

        private val INVISIBLE_CHARS_RE = Regex("[\u200B\u200C\u200D\uFEFF]")
        private val WHITESPACE_RUN_RE = Regex("[\\s\u00A0]+")
        private val OTP_RE = Regex("^\\d{4,8}$")
        private val TRACKING_QUERY_KEYS = setOf(
            "si", "fbclid", "gclid", "dclid", "msclkid", "ref_src", "ref_url",
            "feature", "s", "t", "igshid", "igsh", "mc_cid", "mc_eid", "spm",
        )

        fun detectCategory(content: String): String {
            val trimmed = content.trim()
            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("www.", ignoreCase = true)
            ) {
                return CATEGORY_URL
            }
            if (OTP_RE.matches(trimmed)) {
                return CATEGORY_OTP
            }
            if ((trimmed.contains("{") && trimmed.contains("}")) ||
                trimmed.contains("fun ") ||
                trimmed.contains("function ") ||
                trimmed.contains("import ") ||
                trimmed.contains("=>")
            ) {
                return CATEGORY_CODE
            }
            return CATEGORY_TEXT
        }

        /**
         * Produces a compact, readable clipboard chip/drawer preview:
         * - Strips invisible Unicode junk (ZWSP/BOM) and normalizes NBSP/newlines.
         * - For URLs: strips `https://`/`http://`/`www.`/`m.`, strips tracking query params,
         *   and middle-truncates long paths to keep host + meaningful tail.
         */
        fun formatPreview(content: String, category: String = detectCategory(content), maxLength: Int = 36): String {
            val cleaned = content
                .replace(INVISIBLE_CHARS_RE, "")
                .replace(WHITESPACE_RUN_RE, " ")
                .trim()
            if (cleaned.isEmpty()) return ""

            if (category == CATEGORY_URL) {
                return shortenUrlPreview(cleaned, maxLength)
            }
            if (cleaned.length <= maxLength) return cleaned
            return cleaned.take((maxLength - 1).coerceAtLeast(1)).trimEnd() + "\u2026"
        }

        private fun shortenUrlPreview(raw: String, maxLength: Int): String {
            var s = raw
            when {
                s.startsWith("https://", ignoreCase = true) -> s = s.substring(8)
                s.startsWith("http://", ignoreCase = true) -> s = s.substring(7)
            }
            when {
                s.startsWith("www.", ignoreCase = true) -> s = s.substring(4)
                s.startsWith("m.", ignoreCase = true) -> s = s.substring(2)
            }

            // Strip tracking query parameters while keeping meaningful query args (e.g. ?v=...).
            val qIdx = s.indexOf('?')
            if (qIdx >= 0) {
                val hashIdx = s.indexOf('#', qIdx)
                val base = s.substring(0, qIdx)
                val query = if (hashIdx >= 0) s.substring(qIdx + 1, hashIdx) else s.substring(qIdx + 1)
                val kept = query.split('&').filter { part ->
                    if (part.isBlank()) return@filter false
                    val key = part.substringBefore('=').lowercase(Locale.US)
                    !key.startsWith("utm_") && key !in TRACKING_QUERY_KEYS
                }
                s = if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
            }
            s = s.trimEnd('/')
            if (s.length <= maxLength) return s

            val slashIdx = s.indexOf('/')
            if (slashIdx in 1 until s.length - 1) {
                val host = s.substring(0, slashIdx)
                val path = s.substring(slashIdx + 1)
                val lastSeg = path.substringAfterLast('/')
                if (host.length + 3 < maxLength && lastSeg.isNotEmpty() && lastSeg != path) {
                    val tailBudget = (maxLength - host.length - 3).coerceAtLeast(4)
                    val tail = if (lastSeg.length <= tailBudget) {
                        lastSeg
                    } else {
                        lastSeg.takeLast(tailBudget)
                    }
                    val candidate = "$host/\u2026/$tail"
                    if (candidate.length <= maxLength) return candidate
                }
                val headLen = (maxLength * 0.55f).toInt().coerceAtLeast(host.length.coerceAtMost(maxLength - 5))
                val tailLen = (maxLength - headLen - 1).coerceAtLeast(3)
                if (headLen + tailLen + 1 <= maxLength && headLen < s.length - tailLen) {
                    return s.take(headLen) + "\u2026" + s.takeLast(tailLen)
                }
            }
            return s.take((maxLength - 1).coerceAtLeast(1)) + "\u2026"
        }

        fun extractUrlHost(raw: String): String? {
            var s = raw.trim()
            when {
                s.startsWith("https://", ignoreCase = true) -> s = s.substring(8)
                s.startsWith("http://", ignoreCase = true) -> s = s.substring(7)
                s.startsWith("www.", ignoreCase = true) -> Unit
                else -> return null
            }
            when {
                s.startsWith("www.", ignoreCase = true) -> s = s.substring(4)
                s.startsWith("m.", ignoreCase = true) -> s = s.substring(2)
            }
            val end = s.indexOfAny(charArrayOf('/', '?', '#', ':'))
            val host = (if (end >= 0) s.substring(0, end) else s).lowercase(Locale.US)
            return if (host.contains('.') && host.length in 3..80) host else null
        }

        /**
         * Groups consecutive or scattered unpinned URL clips sharing the same host into expandable
         * [ClipDisplayEntry.DomainGroup] entries while keeping pinned clips and non-grouped clips
         * as immediate 1-tap [ClipDisplayEntry.Single] cards in original recency order.
         */
        fun groupForDrawer(clips: List<ClipItem>): List<ClipDisplayEntry> {
            if (clips.isEmpty()) return emptyList()
            val unpinnedByHost = LinkedHashMap<String, MutableList<ClipItem>>()
            for (clip in clips) {
                if (clip.isPinned) continue
                val host = clip.urlHost() ?: continue
                unpinnedByHost.getOrPut(host) { ArrayList() }.add(clip)
            }

            val emittedHosts = HashSet<String>()
            val out = ArrayList<ClipDisplayEntry>(clips.size)
            for (clip in clips) {
                if (clip.isPinned) {
                    out.add(ClipDisplayEntry.Single(clip))
                    continue
                }
                val host = clip.urlHost()
                val bucket = if (host != null) unpinnedByHost[host] else null
                if (host != null && bucket != null && bucket.size >= 2) {
                    if (emittedHosts.add(host)) {
                        out.add(ClipDisplayEntry.DomainGroup(host, bucket))
                    }
                } else {
                    out.add(ClipDisplayEntry.Single(clip))
                }
            }
            return out
        }
    }
}
