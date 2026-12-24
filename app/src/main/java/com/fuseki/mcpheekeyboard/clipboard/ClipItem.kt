package com.fuseki.mcpheekeyboard.clipboard

import java.util.Locale

enum class ClipKind {
    TEXT,
    IMAGE,
}

data class ClipItem(
    val id: Long = 0L,
    val content: String,
    val timestamp: Long = System.currentTimeMillis(),
    val category: String = detectCategory(content),
    val isPinned: Boolean = false,
    val sourceApp: String? = null,
    val imagePath: String? = null,
    val mimeType: String? = null,
    val kind: ClipKind = if (category == CATEGORY_IMAGE && !imagePath.isNullOrBlank()) ClipKind.IMAGE else ClipKind.TEXT,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
) {
    val isImage: Boolean
        get() = kind == ClipKind.IMAGE && !imagePath.isNullOrBlank()

    fun preview(maxLength: Int = 36): String {
        if (isImage || category == CATEGORY_IMAGE) {
            if (imageWidth > 0 && imageHeight > 0) {
                return formatImageLabel(imageWidth, imageHeight, mimeType)
            }
            return content.ifBlank { formatImageLabel(0, 0, mimeType) }
        }
        return formatPreview(content, category, maxLength)
    }

    /** The clip's line in the history; an image has no text of its own, so its size stands there. */
    fun historyText(): String = if (isImage) preview() else content

    /** Whether the history's search for [query] shows this clip: its line there contains the text. */
    fun isFoundBy(query: String): Boolean = historyText().contains(query.trim(), ignoreCase = true)

    fun missingPictureText(fileExists: Boolean): String =
        "${preview()} \u00b7 ${if (fileExists) "no preview" else "file no longer available"}"

    /** Relative path preview (omitting host) for URLs nested under a [ClipDisplayEntry.DomainGroup]. */
    fun pathPreview(maxLength: Int = 32): String {
        if (category != CATEGORY_URL) return preview(maxLength)
        val full = shortenUrlPreview(content.trim(), maxLength + 40)
        val slash = full.indexOf('/')
        val rel = if (slash >= 0) full.substring(slash) else "/"
        if (rel.length <= maxLength) return rel
        return rel.take((maxLength - 1).coerceAtLeast(1)) + "\u2026"
    }

    fun urlHost(): String? = if (category == CATEGORY_URL) extractUrlHost(content) else null

    fun metadataSummary(): String = when {
        isImage || category == CATEGORY_IMAGE -> {
            if (imageWidth > 0 && imageHeight > 0) {
                formatImageLabel(imageWidth, imageHeight, mimeType)
            } else if (content.startsWith("Image")) {
                content
            } else {
                val ext = imageExtensionForMime(mimeType).uppercase(Locale.US)
                "IMG \u00b7 $ext"
            }
        }
        category == CATEGORY_URL -> urlHost()?.let { "URL \u00b7 $it" } ?: "URL \u00b7 ${content.length} chars"
        category == CATEGORY_OTP -> "OTP \u00b7 ${content.trim().length} digits"
        category == CATEGORY_CODE -> "CODE \u00b7 ${content.length} chars"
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
        const val CATEGORY_IMAGE = "image"

        fun imageExtensionForMime(mimeType: String?): String = when (mimeType?.lowercase(Locale.US)?.substringBefore(';')?.trim()) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/bmp" -> "bmp"
            else -> "png"
        }

        fun formatImageLabel(width: Int, height: Int, mimeType: String?): String {
            val ext = imageExtensionForMime(mimeType).uppercase(Locale.US)
            return if (width > 0 && height > 0) "Image \u00b7 ${width}\u00d7${height} $ext" else "Image \u00b7 $ext"
        }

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

        private val UUID_RE = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE)
        private val LONG_HEX_RE = Regex("^[0-9a-f]{10,}$", RegexOption.IGNORE_CASE)
        private val LONG_DIGITS_RE = Regex("^\\d{6,}$")
        private val GENERIC_TAIL_SEGMENTS = setOf(
            "edit", "view", "preview", "index", "index.html", "home", "status", "posts", "post", "watch",
        )

        private fun isOpaqueIdSegment(seg: String): Boolean {
            if (seg.isEmpty()) return false
            if (LONG_DIGITS_RE.matches(seg) || UUID_RE.matches(seg) || LONG_HEX_RE.matches(seg)) return true
            if (seg.length >= 10 && !seg.contains('.')) {
                val hasDigit = seg.any { it.isDigit() }
                val hasUpper = seg.any { it.isUpperCase() }
                val hasLower = seg.any { it.isLowerCase() }
                val hasWordDash = seg.contains('-') && seg.split('-').count { it.length >= 3 && it.all { c -> c.isLetter() } } >= 2
                if (!hasWordDash && ((hasDigit && (hasUpper || hasLower)) || (hasUpper && hasLower && seg.length >= 11))) {
                    return true
                }
            }
            return false
        }

        private fun compressSegment(seg: String): String =
            if (isOpaqueIdSegment(seg)) seg.take(4) + "\u2026" else seg

        private fun shortenUrlPreview(raw: String, maxLength: Int): String {
            var s = raw
            when {
                s.startsWith("https://", ignoreCase = true) -> s = s.substring(8)
                s.startsWith("http://", ignoreCase = true) -> s = s.substring(7)
            }
            when {
                s.startsWith("www.", ignoreCase = true) -> s = s.substring(4)
                s.startsWith("mobile.", ignoreCase = true) -> s = s.substring(7)
                s.startsWith("m.", ignoreCase = true) -> s = s.substring(2)
                s.startsWith("amp.", ignoreCase = true) -> s = s.substring(4)
            }

            // Strip fragment and tracking query parameters while keeping meaningful query args (e.g. ?v=...).
            val hashOnlyIdx = s.indexOf('#')
            val qIdx = s.indexOf('?')
            var keptQuery = ""
            if (qIdx >= 0) {
                val hashIdx = s.indexOf('#', qIdx)
                val base = s.substring(0, qIdx)
                val query = if (hashIdx >= 0) s.substring(qIdx + 1, hashIdx) else s.substring(qIdx + 1)
                val kept = query.split('&').filter { part ->
                    if (part.isBlank()) return@filter false
                    val key = part.substringBefore('=').lowercase(Locale.US)
                    !key.startsWith("utm_") && key !in TRACKING_QUERY_KEYS
                }
                s = base
                if (kept.isNotEmpty()) {
                    keptQuery = kept.joinToString("&") { part ->
                        val eq = part.indexOf('=')
                        if (eq > 0) {
                            val k = part.substring(0, eq)
                            val v = part.substring(eq + 1)
                            "$k=${compressSegment(v)}"
                        } else {
                            compressSegment(part)
                        }
                    }
                }
            } else if (hashOnlyIdx >= 0) {
                s = s.substring(0, hashOnlyIdx)
            }
            s = s.trimEnd('/')

            val slashIdx = s.indexOf('/')
            val compact = if (slashIdx in 1 until s.length - 1) {
                val host = s.substring(0, slashIdx)
                val segs = s.substring(slashIdx + 1).split('/').filter { it.isNotEmpty() }
                val compressedSegs = segs.map { compressSegment(it) }
                val builtPath = when {
                    segs.isEmpty() -> ""
                    segs.size >= 3 -> {
                        val lastRaw = segs.last()
                        val lastLow = lastRaw.lowercase(Locale.US)
                        val firstReadable = segs.firstOrNull { seg ->
                            !isOpaqueIdSegment(seg) && seg.lowercase(Locale.US) !in GENERIC_TAIL_SEGMENTS && seg.length >= 2
                        }
                        when {
                            !isOpaqueIdSegment(lastRaw) && lastLow !in GENERIC_TAIL_SEGMENTS ->
                                "/\u2026/$lastRaw"
                            firstReadable != null ->
                                "/$firstReadable/\u2026"
                            else ->
                                "/\u2026/${compressedSegs.last()}"
                        }
                    }
                    else -> "/" + compressedSegs.joinToString("/")
                }
                val withQuery = if (keptQuery.isNotEmpty()) "$host$builtPath?$keptQuery" else "$host$builtPath"
                if (withQuery.length <= maxLength) {
                    withQuery
                } else {
                    val baseCompact = "$host$builtPath"
                    if (baseCompact.length <= maxLength) {
                        baseCompact
                    } else if (host.length + 3 < maxLength && segs.isNotEmpty()) {
                        val lastSeg = compressedSegs.last()
                        val tailBudget = (maxLength - host.length - 3).coerceAtLeast(4)
                        val tail = if (lastSeg.length <= tailBudget) lastSeg else lastSeg.takeLast(tailBudget)
                        "$host/\u2026/$tail"
                    } else {
                        baseCompact.take((maxLength - 1).coerceAtLeast(1)) + "\u2026"
                    }
                }
            } else {
                val withQuery = if (keptQuery.isNotEmpty()) "$s?$keptQuery" else s
                if (withQuery.length <= maxLength) withQuery else withQuery.take((maxLength - 1).coerceAtLeast(1)) + "\u2026"
            }

            return if (compact.length <= maxLength) {
                compact
            } else {
                compact.take((maxLength - 1).coerceAtLeast(1)) + "\u2026"
            }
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
