package com.fuseki.mcpheekeyboard.mcphee

import java.util.Locale

/**
 * Fast native Kotlin Hunspell `.aff` / `.dic` parser and O(1) lookup + bitmask-indexed
 * OSA<=2 / REP suggestion index. Replaces QuickJS + `typo.min.js` with zero JS overhead.
 */
internal class HunspellDictionary private constructor(
    private val exactWords: HashSet<String>,
    private val lowerWords: HashSet<String>,
    private val capitalized: Map<String, String>,
    private val noSuggestLower: HashSet<String>,
    val repRules: List<Pair<String, String>>,
    private val bucketWords: Array<Array<String>>,
    private val bucketMasks: Array<IntArray>,
) {
    fun contains(word: String): Boolean {
        if (word.isEmpty()) return false
        val plain = if ('\u2019' in word) word.replace('\u2019', '\'') else word
        if (exactWords.contains(plain)) return true

        val first = plain[0]
        if (first in 'A'..'Z') {
            var allUpper = plain.length >= 2
            var restLower = true
            for (i in 1 until plain.length) {
                val c = plain[i]
                if (c in 'a'..'z') {
                    allUpper = false
                } else if (c in 'A'..'Z') {
                    restLower = false
                }
            }
            val lower = plain.lowercase(Locale.US)
            if (restLower && lowerWords.contains(lower)) return true
            if (allUpper) {
                if (lowerWords.contains(lower)) return true
                val title = first + lower.substring(1)
                if (exactWords.contains(title)) return true
            }
        }
        return isValidOrdinal(plain)
    }

    fun isSuggestable(lower: String): Boolean =
        lowerWords.contains(lower) && !noSuggestLower.contains(lower)

    fun hasLowercaseWord(lower: String): Boolean = lowerWords.contains(lower)

    fun hasCapitalizedForm(lower: String): Boolean = lower in capitalized

    fun capitalizedDisplay(lower: String): String? = capitalized[lower]

    fun forEachCapitalizedWord(action: (String, String) -> Unit) {
        for ((key, display) in capitalized) {
            if (key !in lowerWords && key !in noSuggestLower) action(key, display)
        }
    }

    fun isNoSuggestLower(lower: String): Boolean = noSuggestLower.contains(lower)

    /**
     * Iterates every expanded, suggestable ASCII lowercase word in this Hunspell dictionary
     * within `[minLen, maxLen]`, reusing the prebuilt length buckets with zero extra allocations.
     */
    fun forEachSuggestableWord(minLen: Int = 2, maxLen: Int = MAX_INDEX_LEN, action: (String) -> Unit) {
        val lo = minLen.coerceAtLeast(2)
        val hi = maxLen.coerceAtMost(MAX_INDEX_LEN)
        for (len in lo..hi) {
            for (w in bucketWords[len]) {
                action(w)
            }
        }
    }

    /**
     * Scans this dictionary's length buckets (`m-2..m+2`) using a primitive bitmask prefilter
     * and banded OSA<=2 distance. Runs in ~0.2–0.5ms over the full expanded Hunspell lexicon.
     */
    fun collectOsaMax2(
        lower: String,
        r0: IntArray,
        r1: IntArray,
        r2: IntArray,
        sink: (word: String, dist: Int) -> Unit,
    ) {
        val m = lower.length
        if (m < 2 || m > MAX_INDEX_LEN) return
        val mMask = letterBitmask(lower)
        val minLen = (m - 2).coerceAtLeast(2)
        val maxLen = (m + 2).coerceAtMost(MAX_INDEX_LEN)
        for (targetLen in minLen..maxLen) {
            val words = bucketWords[targetLen]
            val masks = bucketMasks[targetLen]
            if (words.isEmpty()) continue
            val maxAOnly = when (targetLen - m) {
                2 -> 0
                1 -> 1
                else -> 2
            }
            val maxBOnly = when (m - targetLen) {
                2 -> 0
                1 -> 1
                else -> 2
            }
            for (i in words.indices) {
                val wMask = masks[i]
                if (Integer.bitCount(mMask and wMask.inv()) > maxAOnly) continue
                if (Integer.bitCount(wMask and mMask.inv()) > maxBOnly) continue
                val w = words[i]
                val dist = osaDistanceMax2(lower, w, r0, r1, r2)
                if (dist in 1..2) {
                    sink(w, dist)
                }
            }
        }
    }

    private class AffixRule(
        val strip: String,
        val add: String,
        val cond: AffixCond,
        val isPrefix: Boolean,
    ) {
        fun apply(stem: String): String? {
            if (!cond.matches(stem, isPrefix)) return null
            return if (isPrefix) {
                if (strip.isNotEmpty() && !stem.startsWith(strip)) return null
                add + stem.substring(strip.length)
            } else {
                if (strip.isNotEmpty() && !stem.endsWith(strip)) return null
                stem.substring(0, stem.length - strip.length) + add
            }
        }
    }

    private class AffixGroup(
        val flag: Char,
        val isPrefix: Boolean,
        val crossProduct: Boolean,
        val rules: ArrayList<AffixRule> = ArrayList(),
    )

    /** Zero-regex compiled Hunspell condition matcher for PFX/SFX patterns like `.`, `[^aeiou]y`, `[sxzh]`. */
    private class AffixCond(private val steps: Array<CondStep>) {
        fun matches(word: String, fromStart: Boolean): Boolean {
            if (steps.isEmpty()) return true
            if (word.length < steps.size) return false
            val offset = if (fromStart) 0 else word.length - steps.size
            for (i in steps.indices) {
                if (!steps[i].matches(word[offset + i])) return false
            }
            return true
        }

        class CondStep(
            val any: Boolean,
            val negated: Boolean,
            val chars: String,
        ) {
            fun matches(c: Char): Boolean {
                if (any) return true
                val hit = chars.indexOf(c) >= 0
                return if (negated) !hit else hit
            }
        }

        companion object {
            val ANY = AffixCond(emptyArray())

            fun compile(raw: String): AffixCond {
                val pattern = raw.trim()
                if (pattern.isEmpty() || pattern == ".") return ANY
                val out = ArrayList<CondStep>(4)
                var i = 0
                while (i < pattern.length) {
                    val ch = pattern[i]
                    if (ch == '.') {
                        out.add(CondStep(any = true, negated = false, chars = ""))
                        i++
                    } else if (ch == '[') {
                        val close = pattern.indexOf(']', i + 1)
                        if (close < 0) {
                            out.add(CondStep(any = false, negated = false, chars = ch.toString()))
                            i++
                        } else {
                            val negated = i + 1 < close && pattern[i + 1] == '^'
                            val start = if (negated) i + 2 else i + 1
                            out.add(CondStep(any = false, negated = negated, chars = pattern.substring(start, close)))
                            i = close + 1
                        }
                    } else {
                        out.add(CondStep(any = false, negated = false, chars = ch.toString()))
                        i++
                    }
                }
                return AffixCond(out.toTypedArray())
            }
        }
    }

    companion object {
        const val MAX_INDEX_LEN = 24

        /**
         * Reads the declarative `SET <encoding>` header from raw `.aff` bytes so `.aff` and `.dic`
         * files are decoded honestly from their own metadata rather than filename sniffing.
         */
        fun detectCharsetFromAff(affBytes: ByteArray): java.nio.charset.Charset {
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
                        else -> java.nio.charset.Charset.forName(parts[1])
                    }
                }
            }
            return Charsets.UTF_8
        }

        private fun applyIconv(text: String, iconvRules: List<Pair<String, String>>): String {
            var cur = text
            for ((from, to) in iconvRules) {
                if (from in cur) cur = cur.replace(from, to)
            }
            return cur
        }

        fun parse(affText: String, dicText: String): HunspellDictionary {
            val pfxGroups = HashMap<Char, AffixGroup>(16)
            val sfxGroups = HashMap<Char, AffixGroup>(32)
            val repRules = ArrayList<Pair<String, String>>(96)
            val iconvRules = ArrayList<Pair<String, String>>(4)
            var noSuggestFlag: Char? = null
            var onlyInCompoundFlag: Char? = null

            affText.lineSequence().forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                val parts = line.split(WHITESPACE_RE)
                if (parts.size < 2) return@forEach
                when (parts[0]) {
                    "NOSUGGEST" -> noSuggestFlag = parts[1].firstOrNull()
                    "ONLYINCOMPOUND" -> onlyInCompoundFlag = parts[1].firstOrNull()
                    "ICONV" -> {
                        if (parts.size >= 3 && parts[1].toIntOrNull() == null) {
                            iconvRules.add(parts[1] to parts[2])
                        }
                    }
                    "REP" -> {
                        if (parts.size >= 3 && parts[1].toIntOrNull() == null) {
                            repRules.add(parts[1].replace('_', ' ') to parts[2].replace('_', ' '))
                        }
                    }
                    "PFX", "SFX" -> {
                        val isPrefix = parts[0] == "PFX"
                        val flag = parts[1].firstOrNull() ?: return@forEach
                        val map = if (isPrefix) pfxGroups else sfxGroups
                        if (parts.size == 4 && (parts[2] == "Y" || parts[2] == "N")) {
                            map[flag] = AffixGroup(flag, isPrefix, parts[2] == "Y")
                        } else if (parts.size >= 5) {
                            val group = map[flag] ?: return@forEach
                            val strip = if (parts[2] == "0") "" else parts[2]
                            val rawAdd = if (parts[3] == "0") "" else parts[3]
                            val add = applyIconv(rawAdd.substringBefore('/'), iconvRules).replace('\u2019', '\'')
                            val cond = AffixCond.compile(parts[4])
                            group.rules.add(AffixRule(strip, add, cond, isPrefix))
                        }
                    }
                }
            }

            val exactWords = HashSet<String>(131_072)
            val lowerWords = HashSet<String>(131_072)
            val capitalized = HashMap<String, String>(32_768)
            val suggestableLower = HashSet<String>(131_072)
            val noSuggestLower = HashSet<String>(2_048)

            fun addWord(word: String, noSuggest: Boolean) {
                if (word.isEmpty()) return
                exactWords.add(word)
                var isAllLower = true
                for (i in word.indices) {
                    val c = word[i]
                    if (c in 'A'..'Z') {
                        isAllLower = false
                        break
                    }
                }
                if (isAllLower) {
                    lowerWords.add(word)
                    if (noSuggest) {
                        if (!suggestableLower.contains(word)) {
                            noSuggestLower.add(word)
                        }
                    } else {
                        suggestableLower.add(word)
                        noSuggestLower.remove(word)
                    }
                } else {
                    val key = word.lowercase(Locale.US)
                    if (!noSuggest) {
                        capitalized.putIfAbsent(key, word)
                    } else if (key !in suggestableLower) {
                        noSuggestLower.add(key)
                    }
                }
            }

            val prefixOut = ArrayList<String>(8)
            var firstLine = true
            dicText.lineSequence().forEach { rawLine ->
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) return@forEach
                if (firstLine) {
                    firstLine = false
                    if (trimmed.all { it in '0'..'9' }) return@forEach
                }
                val tabIdx = trimmed.indexOf('\t')
                val entryPart = if (tabIdx >= 0) trimmed.substring(0, tabIdx) else trimmed
                val slashIdx = entryPart.indexOf('/')
                val rawStem = if (slashIdx >= 0) entryPart.substring(0, slashIdx) else entryPart
                val flags = if (slashIdx >= 0) entryPart.substring(slashIdx + 1) else ""
                if (rawStem.isEmpty()) return@forEach

                val stem = if ('\u2019' in rawStem) rawStem.replace('\u2019', '\'') else rawStem
                val onlyCompound = onlyInCompoundFlag != null && flags.indexOf(onlyInCompoundFlag) >= 0
                if (onlyCompound) return@forEach
                val noSuggest = noSuggestFlag != null && flags.indexOf(noSuggestFlag) >= 0

                addWord(stem, noSuggest)
                if (flags.isEmpty()) return@forEach

                prefixOut.clear()
                var hasCrossPfx = false
                for (fi in flags.indices) {
                    val fg = pfxGroups[flags[fi]] ?: continue
                    for (rule in fg.rules) {
                        val derived = rule.apply(stem) ?: continue
                        addWord(derived, noSuggest)
                        if (fg.crossProduct) {
                            prefixOut.add(derived)
                            hasCrossPfx = true
                        }
                    }
                }
                for (fi in flags.indices) {
                    val fg = sfxGroups[flags[fi]] ?: continue
                    for (rule in fg.rules) {
                        val derived = rule.apply(stem)
                        if (derived != null) {
                            addWord(derived, noSuggest)
                        }
                        if (hasCrossPfx && fg.crossProduct) {
                            for (p in prefixOut) {
                                val crossed = rule.apply(p)
                                if (crossed != null) addWord(crossed, noSuggest)
                            }
                        }
                    }
                }
            }

            // Build length-bucketed lowercase suggestion arrays + 26-bit letter masks
            val tempBuckets = Array(MAX_INDEX_LEN + 1) { ArrayList<String>() }
            for (w in lowerWords) {
                val len = w.length
                if (len !in 2..MAX_INDEX_LEN) continue
                if (noSuggestLower.contains(w)) continue
                var asciiOnly = true
                for (i in 0 until len) {
                    val c = w[i]
                    if (c !in 'a'..'z' && c != '\'') {
                        asciiOnly = false
                        break
                    }
                }
                if (asciiOnly) {
                    tempBuckets[len].add(w)
                }
            }
            val bucketWords = Array(MAX_INDEX_LEN + 1) { len -> tempBuckets[len].toTypedArray() }
            val bucketMasks = Array(MAX_INDEX_LEN + 1) { len ->
                val arr = bucketWords[len]
                IntArray(arr.size) { idx -> letterBitmask(arr[idx]) }
            }

            return HunspellDictionary(
                exactWords = exactWords,
                lowerWords = lowerWords,
                capitalized = capitalized,
                noSuggestLower = noSuggestLower,
                repRules = repRules,
                bucketWords = bucketWords,
                bucketMasks = bucketMasks,
            )
        }

        private val WHITESPACE_RE = Regex("\\s+")

        internal fun letterBitmask(s: String): Int {
            var mask = 0
            for (i in s.indices) {
                val c = s[i]
                if (c in 'a'..'z') {
                    mask = mask or (1 shl (c - 'a'))
                }
            }
            return mask
        }

        /** Banded Optimal String Alignment distance capped at 3 (returns 0, 1, 2, or 3). */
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

        private fun isValidOrdinal(word: String): Boolean {
            if (word.length < 3) return false
            val suffix = word.substring(word.length - 2)
            if (suffix != "st" && suffix != "nd" && suffix != "rd" && suffix != "th") return false
            val numEnd = word.length - 2
            for (i in 0 until numEnd) {
                if (word[i] !in '0'..'9') return false
            }
            val lastDigit = word[numEnd - 1]
            val prevDigit = if (numEnd >= 2) word[numEnd - 2] else '0'
            if (prevDigit == '1') return suffix == "th"
            return when (lastDigit) {
                '1' -> suffix == "st"
                '2' -> suffix == "nd"
                '3' -> suffix == "rd"
                else -> suffix == "th"
            }
        }
    }
}
