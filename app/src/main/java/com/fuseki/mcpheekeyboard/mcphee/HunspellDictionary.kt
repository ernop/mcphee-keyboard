package com.fuseki.mcpheekeyboard.mcphee

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thin Kotlin handle over an immutable Rust `mcphee_core::hunspell::HunspellDict` stored inside
 * `libmcphee_jni.so`. Shared across [SharedHunspellCache], [McPheeEngine], `SwipeEngineHolder`,
 * `TapWordSuggester`, `SwipeDecoder`, and `VoiceDictationController` with zero duplicate JVM heap
 * tables or affix-expansion code.
 */
internal class HunspellDictionary private constructor(
    internal val nativeHandle: Long,
) : AutoCloseable {

    data class BatchClassification(
        val flags: ByteArray,
        val capitalizedDisplays: HashMap<Int, String>,
    )

    private val closed = AtomicBoolean(false)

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

    /**
     * Classifies a batch of lowercase words in a single JNI round-trip, returning bitflags per word
     * (`1=suggestable, 2=hasCap, 4=noSuggest, 8=hasLower`) and capitalized display forms.
     */
    fun classifyBatch(words: List<String>): BatchClassification {
        if (words.isEmpty()) return BatchClassification(ByteArray(0), HashMap())
        val joined = words.joinToString("\n")
        val blob = McpheeNativeBridge.hunspellClassifyBatch(nativeHandle, joined)
        val n = blob.length
        val flagsEnd = blob.indexOf('\n').let { if (it < 0) n else it }
        check(flagsEnd == words.size) {
            "MCPHEE_HUNSPELL_BATCH_SIZE_MISMATCH: expected=${words.size} got=$flagsEnd"
        }
        val flags = ByteArray(words.size)
        for (i in 0 until flagsEnd) {
            flags[i] = (blob[i].code - '0'.code).toByte()
        }
        val caps = HashMap<Int, String>()
        var pos = flagsEnd + 1
        while (pos < n) {
            val nl = blob.indexOf('\n', pos).let { if (it < 0) n else it }
            val tab = blob.indexOf('\t', pos)
            if (tab in pos until nl) {
                val idx = blob.substring(pos, tab).toInt()
                caps[idx] = blob.substring(tab + 1, nl)
            }
            pos = nl + 1
        }
        return BatchClassification(flags, caps)
    }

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

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            McpheeNativeBridge.destroyHunspell(nativeHandle)
        }
    }

    companion object {
        const val MAX_INDEX_LEN = 24
        const val FLAG_SUGGESTABLE = 1
        const val FLAG_HAS_CAP = 2
        const val FLAG_NO_SUGGEST = 4
        const val FLAG_HAS_LOWER = 8

        fun parseBytes(id: String, affBytes: ByteArray, dicBytes: ByteArray): HunspellDictionary =
            HunspellDictionary(McpheeNativeBridge.createHunspell(id, affBytes, dicBytes))
    }
}
