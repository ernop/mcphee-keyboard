package com.fuseki.mcpheekeyboard.mcphee

import java.nio.charset.Charset
import java.util.Locale

/**
 * Thin Kotlin handle over an immutable Rust `mcphee_core::hunspell::HunspellDict` stored inside
 * `libmcphee_jni.so`. Shared across [SharedHunspellCache], [McPheeEngine], `SwipeEngineHolder`,
 * `TapWordSuggester`, `SwipeDecoder`, and `VoiceDictationController` with zero duplicate JVM heap
 * tables or affix-expansion code.
 */
internal class HunspellDictionary private constructor(
    internal val nativeHandle: Long,
) {
    fun contains(word: String): Boolean =
        McpheeNativeBridge.hunspellContains(nativeHandle, word)

    fun isSuggestable(lower: String): Boolean =
        McpheeNativeBridge.hunspellIsSuggestable(nativeHandle, lower)

    fun hasLowercaseWord(lower: String): Boolean =
        McpheeNativeBridge.hunspellHasLowercase(nativeHandle, lower)

    fun hasCapitalizedForm(lower: String): Boolean =
        McpheeNativeBridge.hunspellHasCapitalized(nativeHandle, lower)

    fun capitalizedDisplay(lower: String): String? =
        McpheeNativeBridge.hunspellCapitalizedDisplay(nativeHandle, lower)

    fun isNoSuggestLower(lower: String): Boolean =
        McpheeNativeBridge.hunspellIsNoSuggestLower(nativeHandle, lower)

    fun forEachCapitalizedWord(action: (String, String) -> Unit) {
        val blob = McpheeNativeBridge.hunspellExportCapitalized(nativeHandle)
        if (blob.isEmpty()) return
        var pos = 0
        val n = blob.length
        while (pos < n) {
            val nl = blob.indexOf('\n', pos).let { if (it < 0) n else it }
            val tab = blob.indexOf('\t', pos)
            if (tab in pos until nl) {
                action(blob.substring(pos, tab), blob.substring(tab + 1, nl))
            }
            pos = nl + 1
        }
    }

    fun forEachSuggestableWord(minLen: Int = 2, maxLen: Int = MAX_INDEX_LEN, action: (String) -> Unit) {
        val blob = McpheeNativeBridge.hunspellExportSuggestable(nativeHandle, minLen, maxLen)
        if (blob.isEmpty()) return
        var pos = 0
        val n = blob.length
        while (pos < n) {
            val nl = blob.indexOf('\n', pos).let { if (it < 0) n else it }
            if (nl > pos) {
                action(blob.substring(pos, nl))
            }
            pos = nl + 1
        }
    }

    companion object {
        const val MAX_INDEX_LEN = 24
        private val WHITESPACE_RE = Regex("\\s+")

        /**
         * Reads the declarative `SET <encoding>` header from raw `.aff` bytes so `.aff` and `.dic`
         * files are decoded honestly from their own metadata rather than filename sniffing.
         */
        fun detectCharsetFromAff(affBytes: ByteArray): Charset {
            val headerLen = minOf(affBytes.size, 4096)
            val asciiHead = String(affBytes, 0, headerLen, Charsets.ISO_8859_1)
            for (rawLine in asciiHead.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split(WHITESPACE_RE)
                if (parts.size >= 2 && parts[0] == "SET") {
                    return when (parts[1].uppercase(Locale.US)) {
                        "UTF-8", "UTF8" -> Charsets.UTF_8
                        "ISO8859-1", "ISO-8859-1", "LATIN1" -> Charsets.ISO_8859_1
                        else -> Charset.forName(parts[1])
                    }
                }
            }
            return Charsets.UTF_8
        }

        fun parseBytes(id: String, affBytes: ByteArray, dicBytes: ByteArray): HunspellDictionary =
            HunspellDictionary(McpheeNativeBridge.createHunspell(id, affBytes, dicBytes))

        fun parse(affText: String, dicText: String, id: String = "en_US"): HunspellDictionary {
            // Text has already been decoded to Unicode; prepend SET UTF-8 if aff declared ISO8859-1
            // so Rust decodes the UTF-8 bytes faithfully without re-applying Latin-1 byte mapping.
            val normalizedAff = affText.replace(Regex("(?m)^SET\\s+ISO[-_]?8859-1\\b"), "SET UTF-8")
            return parseBytes(id, normalizedAff.toByteArray(Charsets.UTF_8), dicText.toByteArray(Charsets.UTF_8))
        }

        internal fun osaDistanceMax2(a: String, b: String, r0: IntArray, r1: IntArray, r2: IntArray): Int {
            val m = a.length
            val n = b.length
            val diff = kotlin.math.abs(m - n)
            if (diff > 2) return 3
            if (m == 0) return n.coerceAtMost(3)
            if (n == 0) return m.coerceAtMost(3)

            var prev2 = r0
            var prev1 = r1
            var curr = r2
            for (j in 0..n) prev1[j] = j

            for (i in 1..m) {
                val jMin = (i - 2).coerceAtLeast(1)
                val jMax = (i + 2).coerceAtMost(n)
                curr[0] = i
                if (jMin > 1) curr[jMin - 1] = 3
                var rowMin = curr[0]
                val ca = a[i - 1]
                for (j in jMin..jMax) {
                    val cb = b[j - 1]
                    val cost = if (ca == cb) 0 else 1
                    var v = prev1[j - 1] + cost
                    val del = prev1[j] + 1
                    if (del < v) v = del
                    val ins = curr[j - 1] + 1
                    if (ins < v) v = ins
                    if (i > 1 && j > 1 && ca == b[j - 2] && a[i - 2] == cb) {
                        val tr = prev2[j - 2] + 1
                        if (tr < v) v = tr
                    }
                    if (v > 3) v = 3
                    curr[j] = v
                    if (v < rowMin) rowMin = v
                }
                if (jMax < n) curr[jMax + 1] = 3
                if (rowMin > 2) return 3
                val tmp = prev2
                prev2 = prev1
                prev1 = curr
                curr = tmp
            }
            return prev1[n]
        }
    }
}
