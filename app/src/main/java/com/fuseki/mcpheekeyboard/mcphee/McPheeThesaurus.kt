package com.fuseki.mcpheekeyboard.mcphee

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

@Serializable
data class McPheeWordAncestry(
    val code: String = "",
    val label: String = "",
    val group: String = "",
    val germanic: Boolean = false,
    val deepCode: String = "",
    val deepLabel: String = "",
    val ancestry: String = "",
)

@Serializable
data class McPheeSynonymItem(
    val text: String,
    val lemma: String,
    val code: String,
    val label: String,
    val deepCode: String = "",
    val ancestry: String = "",
)

@Serializable
data class McPheeSynonymGroup(
    val id: String,
    val label: String,
    val items: List<McPheeSynonymItem>,
)

@Serializable
data class McPheeSynonymSense(
    val pos: String,
    val posLabel: String,
    val gloss: String,
    val slot: String,
    val groups: List<McPheeSynonymGroup>,
)

@Serializable
data class McPheeSynonymLookup(
    val word: String,
    val lemma: String,
    val slot: String,
    val slotLabel: String,
    val origin: McPheeWordAncestry? = null,
    val senses: List<McPheeSynonymSense> = emptyList(),
)

data class TargetWordSpan(
    val word: String,
    val start: Int,
    val end: Int,
    val prevWord: String,
    val sentence: String,
)

/**
 * Lazy-loaded bidirectional etymology-grouped thesaurus and inflection engine.
 * Shares exact format and matching semantics with Web McPhee (`src/09b-thesaurus.js`)
 * and reads `vendor/etymology/en-thesaurus.txt`.
 */
class McPheeThesaurus private constructor(
    private val roots: HashMap<String, RootRecord>,
    private val verbs: HashMap<String, VerbInfl>,
    private val nouns: HashMap<String, String>,
    private val adjs: HashMap<String, AdjInfl>,
    private val surfaceToSlots: HashMap<String, ArrayList<SurfaceSlot>>,
    private val byWord: HashMap<String, ArrayList<SenseRecord>>,
) {
    private data class RootRecord(
        val code: String,
        val deep: String,
        val ancestry: String,
    )

    private data class VerbInfl(
        val past: String,
        val part: String,
        val pres3: String,
        val gerund: String,
    )

    private data class AdjInfl(
        val comp: String,
        val sup: String,
    )

    private data class SurfaceSlot(
        val lemma: String,
        val pos: String,
        val slot: String,
    )

    private data class SenseRecord(
        val kind: Char, // 'S' symmetric or 'D' directed
        val pos: String,
        val gloss: String,
        val members: List<String>,
    )

    val rootCount: Int get() = roots.size
    val verbCount: Int get() = verbs.size

    fun wordAncestry(
        word: String,
        fallbackOrigin: (String) -> McPheeOriginInfo?,
        metaByCode: Map<String, McPheeOriginInfo>,
    ): McPheeWordAncestry? {
        val lower = normalizeKey(word)
        if (lower.isEmpty()) return null
        var root = roots[lower]
        if (root == null) {
            val slots = surfaceToSlots[lower]
            if (slots != null) {
                for (s in slots) {
                    root = roots[s.lemma]
                    if (root != null) break
                }
            }
        }
        val baseInfo = fallbackOrigin(word)
        val code = root?.code?.takeIf { it.isNotEmpty() } ?: baseInfo?.code.orEmpty()
        val meta = if (code.isNotEmpty()) metaByCode[code] else null
        if (meta == null && root == null) return null
        val deepCode = root?.deep?.takeIf { it.isNotEmpty() } ?: code
        val deepMeta = if (deepCode.isNotEmpty()) metaByCode[deepCode] else null
        return McPheeWordAncestry(
            code = code,
            label = meta?.label ?: code,
            group = meta?.group ?: "ot",
            germanic = meta?.germanic ?: false,
            deepCode = deepCode,
            deepLabel = deepMeta?.label ?: deepCode,
            ancestry = root?.ancestry.orEmpty(),
        )
    }

    fun lookup(
        word: String,
        prevWord: String = "",
        rankOf: (String) -> Int?,
        fallbackOrigin: (String) -> McPheeOriginInfo?,
        metaByCode: Map<String, McPheeOriginInfo>,
    ): McPheeSynonymLookup? {
        val lower = normalizeKey(word)
        if (lower.isEmpty()) return null
        val prevLower = prevWord.trim().lowercase(Locale.US)
        val preferPart = prevLower in AUX_PARTICIPLE
        val preferNoun = prevLower in NOUN_DETERMINERS
        val candidates = resolveSurfaceCandidates(lower, preferPart)

        var primary = candidates.first()
        var bestPrimaryScore = -1
        for (c in candidates) {
            val cSenses = byWord[c.lemma].orEmpty()
            var matchCount = 0
            for (sr in cSenses) {
                if (c.pos == "*" || sr.pos == c.pos) matchCount++
            }
            if (matchCount == 0) continue
            var score = matchCount * 10
            if (preferPart && c.pos == "v" && c.slot == "part") score += 100
            if (preferNoun && c.pos == "n") score += 50
            if (!preferPart && c.lemma == lower && c.slot == "base") score += 15
            if (score > bestPrimaryScore) {
                bestPrimaryScore = score
                primary = c
            }
        }

        data class RawSense(
            val pos: String,
            val gloss: String,
            val slot: String,
            val members: List<String>,
        )

        val rawSenses = ArrayList<RawSense>()
        for (cand in candidates) {
            val list = byWord[cand.lemma] ?: continue
            for (sRec in list) {
                if (cand.pos != "*" && sRec.pos != cand.pos) continue
                val alts = sRec.members.filter { it != cand.lemma && it != lower }
                if (alts.isEmpty()) continue
                rawSenses.add(RawSense(sRec.pos, sRec.gloss, cand.slot, alts))
            }
        }

        data class MergedSense(
            val pos: String,
            var gloss: String,
            val slot: String,
            val members: ArrayList<String>,
            val memberSet: HashSet<String>,
        )

        val merged = ArrayList<MergedSense>()
        for (cur in rawSenses) {
            val curSet = cur.members.toHashSet()
            var target: MergedSense? = null
            for (ex in merged) {
                if (ex.pos != cur.pos || ex.slot != cur.slot) continue
                var overlap = 0
                for (w in curSet) if (ex.memberSet.contains(w)) overlap++
                val minSize = minOf(curSet.size, ex.memberSet.size)
                if (minSize > 0 && (overlap.toDouble() / minSize >= 0.45 || cur.gloss == ex.gloss)) {
                    target = ex
                    break
                }
            }
            if (target != null) {
                for (w in cur.members) {
                    if (target.memberSet.add(w)) target.members.add(w)
                }
                if ((target.gloss.isEmpty() || target.gloss == "plain-English Germanic alternative") && cur.gloss.isNotEmpty()) {
                    target.gloss = cur.gloss
                }
            } else {
                merged.add(MergedSense(cur.pos, cur.gloss, cur.slot, ArrayList(cur.members), curSet))
            }
        }

        fun rankScore(w: String): Int = rankOf(w) ?: 999_999

        val outSenses = ArrayList<McPheeSynonymSense>()
        for (ms in merged) {
            val buckets = linkedMapOf(
                "germanic" to ArrayList<McPheeSynonymItem>(),
                "romance" to ArrayList<McPheeSynonymItem>(),
                "greek" to ArrayList<McPheeSynonymItem>(),
                "other" to ArrayList<McPheeSynonymItem>(),
            )
            val seenSurface = hashSetOf(lower)
            val sortedMems = ms.members.sortedWith(compareBy<String>({ rankScore(it) }, { it }))
            for (lem in sortedMems) {
                val inflected = inflectLemma(lem, ms.pos, ms.slot)
                if (inflected.isEmpty() || !seenSurface.add(inflected)) continue
                val styled = matchWordCase(word, inflected)
                val anc = wordAncestry(lem, fallbackOrigin, metaByCode)
                val code = anc?.code?.takeIf { it.isNotEmpty() } ?: "ot"
                val stratum = stratumForOriginCode(code)
                buckets[stratum]?.add(
                    McPheeSynonymItem(
                        text = styled,
                        lemma = lem,
                        code = code,
                        label = anc?.label ?: "Other",
                        deepCode = anc?.deepCode ?: code,
                        ancestry = anc?.ancestry.orEmpty(),
                    ),
                )
            }
            val groups = STRATA_ORDER.mapNotNull { (id, label) ->
                val list = buckets[id].orEmpty()
                if (list.isNotEmpty()) McPheeSynonymGroup(id, label, list) else null
            }
            if (groups.isNotEmpty()) {
                outSenses.add(
                    McPheeSynonymSense(
                        pos = ms.pos,
                        posLabel = POS_LABELS[ms.pos] ?: ms.pos,
                        gloss = ms.gloss,
                        slot = ms.slot,
                        groups = groups,
                    ),
                )
            }
        }

        outSenses.sortWith(
            compareByDescending<McPheeSynonymSense> { it.groups.size }
                .thenByDescending { s -> s.groups.sumOf { it.items.size } },
        )

        val origin = wordAncestry(primary.lemma, fallbackOrigin, metaByCode)
            ?: wordAncestry(word, fallbackOrigin, metaByCode)
        return McPheeSynonymLookup(
            word = word,
            lemma = primary.lemma,
            slot = primary.slot,
            slotLabel = SLOT_LABELS[primary.slot].orEmpty(),
            origin = origin,
            senses = outSenses,
        )
    }

    /**
     * Parses raw contextual LLM output (JSON object or fenced JSON block) and re-classifies
     * every returned word against our verified Wiktionary origin data so model origin guesses
     * never mislabel chips.
     */
    fun normalizeContextualSynonyms(
        targetWord: String,
        rawLlmText: String,
        fallbackOrigin: (String) -> McPheeOriginInfo?,
        metaByCode: Map<String, McPheeOriginInfo>,
    ): List<McPheeSynonymGroup>? {
        val obj = parseJsonObjectFromLlmText(rawLlmText) ?: return null
        val rawWords = ArrayList<String>()
        for (key in listOf("germanic", "romance", "latin", "french", "greek", "other", "synonyms")) {
            val arr = obj[key] as? JsonArray ?: continue
            for (el in arr) {
                val str = (el as? JsonPrimitive)?.contentOrNull?.trim()
                if (!str.isNullOrEmpty()) rawWords.add(str)
            }
        }
        val lowerTarget = normalizeKey(targetWord)
        val buckets = linkedMapOf(
            "germanic" to ArrayList<McPheeSynonymItem>(),
            "romance" to ArrayList<McPheeSynonymItem>(),
            "greek" to ArrayList<McPheeSynonymItem>(),
            "other" to ArrayList<McPheeSynonymItem>(),
        )
        val seen = hashSetOf(lowerTarget)
        for (raw in rawWords) {
            if (!CANDIDATE_TEXT_RE.matches(raw)) continue
            val key = raw.lowercase(Locale.US)
            if (!seen.add(key)) continue
            val firstWord = key.split(' ', '-').first()
            val anc = wordAncestry(firstWord, fallbackOrigin, metaByCode)
            val code = anc?.code?.takeIf { it.isNotEmpty() } ?: "ot"
            val stratum = stratumForOriginCode(code)
            buckets[stratum]?.add(
                McPheeSynonymItem(
                    text = matchWordCase(targetWord, raw),
                    lemma = firstWord,
                    code = code,
                    label = anc?.label ?: "Unknown",
                    deepCode = anc?.deepCode ?: code,
                    ancestry = anc?.ancestry.orEmpty(),
                ),
            )
        }
        return STRATA_ORDER.mapNotNull { (id, label) ->
            val items = buckets[id].orEmpty()
            if (items.isNotEmpty()) McPheeSynonymGroup(id, label, items) else null
        }
    }

    private fun resolveSurfaceCandidates(lower: String, preferPart: Boolean): List<SurfaceSlot> {
        val raw = surfaceToSlots[lower].orEmpty()
        val byLemmaPos = LinkedHashMap<String, SurfaceSlot>()
        for (item in raw) {
            val key = "${item.lemma}|${item.pos}"
            val existing = byLemmaPos[key]
            if (existing == null) {
                byLemmaPos[key] = item
            } else if (item.pos == "v" && ((existing.slot == "past" && item.slot == "part") ||
                    (existing.slot == "part" && item.slot == "past"))
            ) {
                byLemmaPos[key] = SurfaceSlot(item.lemma, "v", if (preferPart) "part" else "past")
            }
        }
        val out = ArrayList(byLemmaPos.values)

        if (byWord.containsKey(lower)) {
            val hasBase = out.any { it.lemma == lower && it.slot == "base" }
            if (!hasBase) {
                val hasPart = preferPart && out.any { it.pos == "v" && it.slot == "part" }
                if (hasPart) out.add(SurfaceSlot(lower, "*", "base"))
                else out.add(0, SurfaceSlot(lower, "*", "base"))
            }
        }

        if (out.isEmpty()) {
            val fallbacks = ArrayList<SurfaceSlot>()
            val edSlot = if (preferPart) "part" else "past"
            if (lower.endsWith("ied") && lower.length > 4) {
                fallbacks.add(SurfaceSlot(lower.dropLast(3) + "y", "v", edSlot))
            }
            if (lower.endsWith("ed") && lower.length > 4) {
                fallbacks.add(SurfaceSlot(lower.dropLast(2), "v", edSlot))
                fallbacks.add(SurfaceSlot(lower.dropLast(1), "v", edSlot))
            }
            if (lower.endsWith("ing") && lower.length > 5) {
                fallbacks.add(SurfaceSlot(lower.dropLast(3), "v", "gerund"))
                fallbacks.add(SurfaceSlot(lower.dropLast(3) + "e", "v", "gerund"))
            }
            if (lower.endsWith("ies") && lower.length > 4) {
                val stem = lower.dropLast(3) + "y"
                fallbacks.add(SurfaceSlot(stem, "n", "plural"))
                fallbacks.add(SurfaceSlot(stem, "v", "pres3"))
            }
            if (lower.endsWith("es") && lower.length > 4) {
                val stem = lower.dropLast(2)
                fallbacks.add(SurfaceSlot(stem, "n", "plural"))
                fallbacks.add(SurfaceSlot(stem, "v", "pres3"))
            }
            if (lower.endsWith("s") && lower.length > 3 && !lower.endsWith("ss")) {
                val stem = lower.dropLast(1)
                fallbacks.add(SurfaceSlot(stem, "n", "plural"))
                fallbacks.add(SurfaceSlot(stem, "v", "pres3"))
            }
            for (fb in fallbacks) {
                if (byWord.containsKey(fb.lemma) || roots.containsKey(fb.lemma)) {
                    out.add(fb)
                    break
                }
            }
        }

        if (out.isEmpty()) {
            out.add(SurfaceSlot(lower, "*", "base"))
        }
        return out
    }

    private fun inflectLemma(lemma: String, pos: String, slot: String): String {
        if (lemma.isEmpty() || slot == "base") return lemma
        when (pos) {
            "v" -> {
                val v = verbs[lemma]
                if (v != null) {
                    val found = when (slot) {
                        "past" -> v.past
                        "part" -> v.part
                        "pres3" -> v.pres3
                        "gerund" -> v.gerund
                        else -> ""
                    }
                    if (found.isNotEmpty()) return found
                }
            }
            "n" -> {
                if (slot == "plural") {
                    nouns[lemma]?.takeIf { it.isNotEmpty() }?.let { return it }
                }
            }
            "a" -> {
                val a = adjs[lemma]
                if (a != null) {
                    val found = when (slot) {
                        "comp" -> a.comp
                        "sup" -> a.sup
                        else -> ""
                    }
                    return found.ifEmpty { lemma }
                }
            }
        }
        return regularInflect(lemma, pos, slot)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val ALPHA_WORD_RE = Regex("^[A-Za-z]+(?:['\u2019][A-Za-z]+)*$")
        private val CANDIDATE_TEXT_RE = Regex("^[A-Za-z]+(?:[ -][A-Za-z]+)?$")
        private val ALL_CAPS_RE = Regex("^[A-Z]{2,}(?:['\u2019][A-Z]+)*$")
        private val TITLE_CASE_RE = Regex("^[A-Z][a-z'\u2019]+$")
        private val PREV_WORD_RE = Regex("([A-Za-z]+)$")
        private val SIBILANT_VERB_RE = Regex("(?:s|sh|ch|x|z|o)$")
        private val SIBILANT_NOUN_RE = Regex("(?:s|sh|ch|x|z)$")

        private val AUX_PARTICIPLE = hashSetOf(
            "be", "am", "is", "are", "was", "were", "been", "being",
            "have", "has", "had", "having", "get", "gets", "got", "gotten",
        )

        private val NOUN_DETERMINERS = hashSetOf(
            "the", "a", "an", "this", "that", "these", "those",
            "my", "your", "his", "her", "its", "our", "their",
            "some", "many", "few", "several", "all", "both", "no",
        )

        private val STRATA_ORDER = listOf(
            "germanic" to "Germanic",
            "romance" to "Latin / French",
            "greek" to "Greek",
            "other" to "Other",
        )

        private val POS_LABELS = mapOf(
            "n" to "noun",
            "v" to "verb",
            "a" to "adj",
            "r" to "adv",
        )

        private val SLOT_LABELS = mapOf(
            "base" to "",
            "past" to "past tense",
            "part" to "past participle",
            "pres3" to "3rd person",
            "gerund" to "present participle",
            "plural" to "plural",
            "comp" to "comparative",
            "sup" to "superlative",
        )

        fun stratumForOriginCode(code: String): String = when (code) {
            "oe", "on", "gm" -> "germanic"
            "fr", "la" -> "romance"
            "gr" -> "greek"
            else -> "other"
        }

        fun normalizeKey(word: String): String =
            word.trim().lowercase(Locale.US).replace('\u2019', '\'')

        fun matchWordCase(original: String, replacement: String): String {
            var out = when {
                ALL_CAPS_RE.matches(original) -> replacement.uppercase(Locale.US)
                TITLE_CASE_RE.matches(original) && replacement.isNotEmpty() ->
                    replacement.substring(0, 1).uppercase(Locale.US) + replacement.substring(1)
                else -> replacement
            }
            if (original.contains('\u2019')) out = out.replace('\'', '\u2019')
            return out
        }

        fun extractTargetWordSpan(text: String, selStart: Int, selEnd: Int): TargetWordSpan? {
            if (text.isEmpty() || selStart < 0 || selEnd < 0) return null
            val lo = minOf(selStart, selEnd).coerceIn(0, text.length)
            val hi = maxOf(selStart, selEnd).coerceIn(0, text.length)
            val start: Int
            val end: Int
            if (lo != hi) {
                var s = lo
                var e = hi
                while (s < e && text[s].isWhitespace()) s++
                while (e > s && text[e - 1].isWhitespace()) e--
                if (s >= e) return null
                start = s
                end = e
            } else {
                var s = lo
                var e = lo
                while (s > 0 && isWordChar(text[s - 1])) s--
                while (e < text.length && isWordChar(text[e])) e++
                if (s >= e) return null
                start = s
                end = e
            }
            val word = text.substring(start, end)
            if (!ALPHA_WORD_RE.matches(word)) return null
            val leftChunk = text.substring((start - 32).coerceAtLeast(0), start).trimEnd()
            val prevWord = PREV_WORD_RE.find(leftChunk)?.groupValues?.getOrNull(1)?.lowercase(Locale.US).orEmpty()
            var sLo = start
            while (sLo > 0 && text[sLo - 1] !in ".!?\n") sLo--
            var sHi = end
            while (sHi < text.length && text[sHi] !in ".!?\n") sHi++
            if (sHi < text.length && text[sHi] in ".!?") sHi++
            val sentence = text.substring(sLo, sHi).trim()
            return TargetWordSpan(word, start, end, prevWord, sentence)
        }

        fun buildContextualSynonymsPrompt(word: String, sentence: String, slotLabel: String): String {
            return buildString {
                appendLine("""Return ONLY valid JSON with keys "germanic", "romance", "greek", and "other".""")
                appendLine("Each key maps to an array of up to 8 single-word English synonyms that fit the exact sense, tense, number, and part of speech of the target word in the given sentence.")
                appendLine("Do not include the target word itself. Do not add markdown or explanations.")
                appendLine("Target word: $word")
                if (slotLabel.isNotBlank()) appendLine("Grammatical form: $slotLabel")
                append("Sentence: $sentence")
            }
        }

        private fun isWordChar(ch: Char): Boolean = ch.isLetter() || ch == '\'' || ch == '\u2019'

        private fun isVowel(ch: Char): Boolean = ch == 'a' || ch == 'e' || ch == 'i' || ch == 'o' || ch == 'u'

        private fun regularInflect(lemma: String, pos: String, slot: String): String {
            if (lemma.isEmpty() || slot == "base") return lemma
            val last = lemma.last()
            val prev = if (lemma.length >= 2) lemma[lemma.length - 2] else '\u0000'
            return when (pos) {
                "v" -> when (slot) {
                    "past", "part" -> when {
                        last == 'e' -> "${lemma}d"
                        last == 'y' && prev != '\u0000' && !isVowel(prev) -> lemma.dropLast(1) + "ied"
                        else -> "${lemma}ed"
                    }
                    "pres3" -> when {
                        SIBILANT_VERB_RE.containsMatchIn(lemma) -> "${lemma}es"
                        last == 'y' && prev != '\u0000' && !isVowel(prev) -> lemma.dropLast(1) + "ies"
                        else -> "${lemma}s"
                    }
                    "gerund" -> when {
                        lemma.endsWith("ie") -> lemma.dropLast(2) + "ying"
                        last == 'e' && prev != 'e' && prev != 'y' && prev != 'o' -> lemma.dropLast(1) + "ing"
                        else -> "${lemma}ing"
                    }
                    else -> lemma
                }
                "n" -> if (slot == "plural") {
                    when {
                        SIBILANT_NOUN_RE.containsMatchIn(lemma) -> "${lemma}es"
                        last == 'y' && prev != '\u0000' && !isVowel(prev) -> lemma.dropLast(1) + "ies"
                        else -> "${lemma}s"
                    }
                } else lemma
                "a" -> when (slot) {
                    "comp" -> when {
                        last == 'e' -> "${lemma}r"
                        last == 'y' && prev != '\u0000' && !isVowel(prev) -> lemma.dropLast(1) + "ier"
                        else -> "${lemma}er"
                    }
                    "sup" -> when {
                        last == 'e' -> "${lemma}st"
                        last == 'y' && prev != '\u0000' && !isVowel(prev) -> lemma.dropLast(1) + "iest"
                        else -> "${lemma}est"
                    }
                    else -> lemma
                }
                else -> lemma
            }
        }

        private fun parseJsonObjectFromLlmText(raw: String): JsonObject? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val fenced = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE).find(trimmed)
            var candidate = fenced?.groupValues?.getOrNull(1)?.trim() ?: trimmed
            val first = candidate.indexOf('{')
            val last = candidate.lastIndexOf('}')
            if (first >= 0 && last > first) {
                candidate = candidate.substring(first, last + 1)
            }
            return runCatching { json.parseToJsonElement(candidate) as? JsonObject }.getOrNull()
        }

        fun parse(text: String): McPheeThesaurus {
            val roots = HashMap<String, RootRecord>(32_768)
            val verbs = HashMap<String, VerbInfl>(8_192)
            val nouns = HashMap<String, String>(16_384)
            val adjs = HashMap<String, AdjInfl>(2_048)
            val surfaceToSlots = HashMap<String, ArrayList<SurfaceSlot>>(65_536)
            val byWord = HashMap<String, ArrayList<SenseRecord>>(32_768)

            fun addSurface(surface: String, entry: SurfaceSlot) {
                if (surface.isEmpty()) return
                val list = surfaceToSlots.getOrPut(surface) { ArrayList(2) }
                for (e in list) {
                    if (e == entry) return
                }
                list.add(entry)
            }

            fun addSenseRef(word: String, rec: SenseRecord) {
                byWord.getOrPut(word) { ArrayList(4) }.add(rec)
            }

            var section = ""
            text.lineSequence().forEach { raw ->
                if (raw.isEmpty() || raw[0] == '#') return@forEach
                when (raw) {
                    "[roots]" -> { section = "roots"; return@forEach }
                    "[infl]" -> { section = "infl"; return@forEach }
                    "[senses]" -> { section = "senses"; return@forEach }
                }
                val parts = raw.split('\t')
                when (section) {
                    "roots" -> {
                        if (parts.size < 3 || parts[0].isEmpty()) return@forEach
                        val code = parts[1]
                        val deep = parts[2].ifEmpty { code }
                        val anc = if (parts.size >= 4) parts[3] else ""
                        roots[parts[0]] = RootRecord(code, deep, anc)
                    }
                    "infl" -> {
                        if (parts.size < 3 || parts[1].isEmpty()) return@forEach
                        val lem = parts[1]
                        when (parts[0]) {
                            "v" -> {
                                val past = parts.getOrNull(2).orEmpty()
                                val part = parts.getOrNull(3).orEmpty()
                                val pres3 = parts.getOrNull(4).orEmpty()
                                val gerund = parts.getOrNull(5).orEmpty()
                                verbs[lem] = VerbInfl(past, part, pres3, gerund)
                                addSurface(lem, SurfaceSlot(lem, "v", "base"))
                                if (past.isNotEmpty()) addSurface(past, SurfaceSlot(lem, "v", "past"))
                                if (part.isNotEmpty()) addSurface(part, SurfaceSlot(lem, "v", "part"))
                                if (pres3.isNotEmpty()) addSurface(pres3, SurfaceSlot(lem, "v", "pres3"))
                                if (gerund.isNotEmpty()) addSurface(gerund, SurfaceSlot(lem, "v", "gerund"))
                            }
                            "n" -> {
                                val pl = parts.getOrNull(2).orEmpty()
                                if (pl.isNotEmpty()) {
                                    nouns[lem] = pl
                                    addSurface(lem, SurfaceSlot(lem, "n", "base"))
                                    addSurface(pl, SurfaceSlot(lem, "n", "plural"))
                                }
                            }
                            "a" -> {
                                val comp = parts.getOrNull(2).orEmpty()
                                val sup = parts.getOrNull(3).orEmpty()
                                adjs[lem] = AdjInfl(comp, sup)
                                addSurface(lem, SurfaceSlot(lem, "a", "base"))
                                if (comp.isNotEmpty()) addSurface(comp, SurfaceSlot(lem, "a", "comp"))
                                if (sup.isNotEmpty()) addSurface(sup, SurfaceSlot(lem, "a", "sup"))
                            }
                        }
                    }
                    "senses" -> {
                        if (parts[0] == "S" && parts.size >= 4) {
                            val mems = parts[3].split(',').filter { it.isNotEmpty() }
                            if (mems.size < 2) return@forEach
                            val rec = SenseRecord('S', parts[1], parts[2], mems)
                            for (m in mems) addSenseRef(m, rec)
                        } else if (parts[0] == "D" && parts.size >= 5) {
                            val head = parts[1]
                            val alts = parts[4].split(',').filter { it.isNotEmpty() }
                            if (head.isEmpty() || alts.isEmpty()) return@forEach
                            val rec = SenseRecord('D', parts[2], parts[3], alts)
                            addSenseRef(head, rec)
                        }
                    }
                }
            }
            return McPheeThesaurus(roots, verbs, nouns, adjs, surfaceToSlots, byWord)
        }
    }
}
