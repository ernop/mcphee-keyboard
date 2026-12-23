package com.fuseki.mcpheekeyboard.knowledge

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

@Serializable
data class PersonalCustomWordRule(
    val id: String,
    val form: String,
    val updatedAtMs: Long = 0L,
    val deletedAtMs: Long? = null,
)

@Serializable
data class PersonalTypoRule(
    val id: String,
    val wrong: String,
    val right: String,
    val updatedAtMs: Long = 0L,
    val deletedAtMs: Long? = null,
)

@Serializable
data class PersonalShorthandRule(
    val id: String,
    val trigger: String,
    val expansion: String,
    val activation: String = ACTIVATION_CHIP,
    val profiles: List<String> = ALL_PROFILES,
    val label: String = "",
    val isPrivate: Boolean = false,
    val pinned: Boolean = false,
    val updatedAtMs: Long = 0L,
    val deletedAtMs: Long? = null,
) {
    fun toSnippet(): PersonalSnippet = PersonalSnippet(
        trigger = PersonalKnowledgeNormalizer.spellingKey(trigger),
        expansion = expansion,
        label = label,
        isPrivate = isPrivate,
        pinned = pinned,
        createdAtMs = updatedAtMs,
        updatedAtMs = updatedAtMs,
    )

    companion object {
        const val ACTIVATION_CHIP = "chip"
        const val ACTIVATION_AUTO = "auto"
        val ALL_PROFILES = listOf("casual", "standard", "strict")
    }
}

@Serializable
data class PreferredFormRule(
    val id: String,
    val from: String,
    val to: String,
    val profiles: List<String> = listOf("standard", "strict"),
    val mode: String = MODE_SUGGEST,
    val contextDependent: Boolean = false,
    val updatedAtMs: Long = 0L,
    val deletedAtMs: Long? = null,
) {
    companion object {
        const val MODE_SUGGEST = "suggest"
        const val MODE_ENFORCE = "enforce"
    }
}

@Serializable
data class ConsistencyRule(
    val id: String,
    val name: String,
    val forms: List<String>,
    val preferredForm: String? = null,
    val mode: String = MODE_WARN_MIXED,
    val profiles: List<String> = listOf("standard", "strict"),
    val updatedAtMs: Long = 0L,
    val deletedAtMs: Long? = null,
) {
    companion object {
        const val MODE_OFF = "off"
        const val MODE_WARN_MIXED = "warn_mixed"
        const val MODE_REQUIRE_PREFERRED = "require_preferred"
    }
}

@Serializable
data class PersonalStyleBundle(
    val schemaVersion: Int = 1,
    val exportedAtMs: Long = 0L,
    val customWords: List<PersonalCustomWordRule> = emptyList(),
    val personalTypos: List<PersonalTypoRule> = emptyList(),
    val shorthands: List<PersonalShorthandRule> = emptyList(),
    val preferredForms: List<PreferredFormRule> = emptyList(),
    val consistencyRules: List<ConsistencyRule> = emptyList(),
) {
    fun toJsonString(): String = STYLE_JSON.encodeToString(this)

    companion object {
        private val STYLE_JSON = Json {
            ignoreUnknownKeys = true
            prettyPrint = true
            encodeDefaults = true
        }

        fun fromJsonString(raw: String): PersonalStyleBundle = STYLE_JSON.decodeFromString(raw)
    }
}

data class StyleValidationError(
    val code: String,
    val message: String,
    val id: String? = null,
)

data class StyleValidationResult(
    val valid: Boolean,
    val errors: List<StyleValidationError>,
)

data class ProtectedFormSpan(
    val start: Int,
    val end: Int,
    val text: String,
    val canonicalForm: String,
)

data class PersonalStyleIssue(
    val kind: String,
    val value: String,
    val start: Int,
    val end: Int,
    val expected: String,
    val automatic: Boolean,
    val ruleId: String,
    val message: String,
)

/**
 * Derived immutable personal-form and writing-style index swapped atomically whenever
 * [PersonalKnowledgeStore] mutates. Executes the exact canonical specification shared with
 * upstream `mcphee/spec/personal-style.schema.json` and `spec/style-conformance-tests.json`.
 */
class PersonalFormIndex private constructor(
    val customWords: List<PersonalCustomWordRule>,
    val shorthands: List<PersonalShorthandRule>,
    val preferredForms: List<PreferredFormRule>,
    val consistencyRules: List<ConsistencyRule>,
    private val protectedEntries: List<IndexedForm>,
    private val exactProtectedByNorm: Map<String, String>,
    private val punctuatedByLetterSkeleton: Map<String, List<String>>,
    private val punctuatedFormsList: List<IndexedForm>,
) {
    private data class IndexedForm(
        val norm: String,
        val form: String,
        val to: String = form,
        val automatic: Boolean = false,
        val ruleId: String = "",
    )

    private data class MatchedSpan(
        val start: Int,
        val end: Int,
        val text: String,
        val entry: IndexedForm,
    )

    val isEmpty: Boolean
        get() = protectedEntries.isEmpty() && preferredForms.isEmpty() && consistencyRules.isEmpty() && shorthands.isEmpty()

    /** Exact canonical form if [rawWord] matches a registered protected personal form (handles `'`/`’`). */
    fun exactProtectedDisplay(rawWord: String): String? {
        val norm = styleNorm(rawWord)
        return if (norm.isEmpty()) null else exactProtectedByNorm[norm]
    }

    /** Returns punctuated personal forms (e.g. `w/o`, `to'`) matching a pure-letter skeleton (`wo`, `to`). */
    fun punctuatedFormsForSkeleton(letterSkeletonLower: String): List<String> =
        punctuatedByLetterSkeleton[letterSkeletonLower].orEmpty()

    /** All punctuated protected forms (e.g. `to'`, `w/`, `w/o`) for merged-key & prefix decoding. */
    fun punctuatedProtectedForms(): List<String> = punctuatedFormsList.map { it.form }

    /**
     * Returns shorthands matching [prefix] in [profile] (excluding private shorthands when
     * [allowPrivate] is false).
     */
    fun matchShorthands(
        prefix: String,
        profile: String,
        allowPrivate: Boolean,
        limit: Int = 3,
    ): List<PersonalShorthandRule> {
        val key = styleNorm(prefix)
        val prof = profile.lowercase(Locale.US)
        if (key.length < 2 || limit <= 0 || shorthands.isEmpty()) return emptyList()
        return shorthands.asSequence()
            .filter { sh ->
                (allowPrivate || !sh.isPrivate) &&
                    normalizeProfiles(sh.profiles).contains(prof) &&
                    styleNorm(sh.trigger).startsWith(key)
            }
            .sortedWith(
                compareByDescending<PersonalShorthandRule> { styleNorm(it.trigger) == key }
                    .thenByDescending { it.pinned }
                    .thenBy { it.trigger.length }
                    .thenBy { styleNorm(it.trigger) },
            )
            .take(limit)
            .toList()
    }

    /** Exact opt-in `activation == "auto"` shorthand expansion for [rawWord] in [profile], or null. */
    fun autoShorthandForExact(
        rawWord: String,
        profile: String,
        allowPrivate: Boolean,
    ): PersonalShorthandRule? {
        val key = styleNorm(rawWord)
        val prof = profile.lowercase(Locale.US)
        if (key.length < 2 || shorthands.isEmpty()) return null
        return shorthands.firstOrNull { sh ->
            sh.activation == PersonalShorthandRule.ACTIVATION_AUTO &&
                (allowPrivate || !sh.isPrivate) &&
                styleNorm(sh.trigger) == key &&
                normalizeProfiles(sh.profiles).contains(prof)
        }
    }

    /**
     * Finds longest-first boundary-aware protected personal forms in [text], skipping [excludedRanges]
     * and respecting the opening single-quote guard for trailing-apostrophe forms (e.g. `'to'`).
     */
    fun findProtectedSpans(
        text: String,
        excludedRanges: List<Pair<Int, Int>> = emptyList(),
    ): List<ProtectedFormSpan> {
        if (text.isEmpty() || protectedEntries.isEmpty()) return emptyList()
        val lookup = toLookupString(text)
        return matchFormsBoundaryAware(text, lookup, protectedEntries, excludedRanges).map { m ->
            ProtectedFormSpan(
                start = m.start,
                end = m.end,
                text = m.text,
                canonicalForm = m.entry.form,
            )
        }
    }

    /**
     * Emits profile-scoped `style_preference` and `style_consistency` diagnostics for [text],
     * skipping non-prose [excludedRanges] and double-quoted speech spans.
     */
    fun findStyleIssues(
        text: String,
        profile: String = "standard",
        excludedRanges: List<Pair<Int, Int>> = emptyList(),
    ): List<PersonalStyleIssue> {
        if (text.isEmpty()) return emptyList()
        val prof = profile.lowercase(Locale.US)
        val lookup = toLookupString(text)
        val skip = ArrayList<Pair<Int, Int>>(excludedRanges.size + 8).apply {
            addAll(excludedRanges)
            addAll(findQuotedSpans(text))
        }
        val issues = ArrayList<PersonalStyleIssue>()
        val claimed = ArrayList<Pair<Int, Int>>()

        // 1. Profile-scoped preferred forms
        val activePrefs = ArrayList<IndexedForm>()
        for ((idx, pf) in preferredForms.withIndex()) {
            if (prof in normalizeProfiles(pf.profiles)) {
                val fromNorm = styleNorm(pf.from)
                if (fromNorm.isNotEmpty()) {
                    activePrefs.add(
                        IndexedForm(
                            norm = fromNorm,
                            form = pf.from.trim(),
                            to = pf.to.trim(),
                            automatic = pf.mode == PreferredFormRule.MODE_ENFORCE && !pf.contextDependent,
                            ruleId = pf.id.ifBlank { "pf_$idx" },
                        ),
                    )
                }
            }
        }
        if (activePrefs.isNotEmpty()) {
            val prefMatches = matchFormsBoundaryAware(text, lookup, activePrefs, skip)
            for (m in prefMatches) {
                val target = preserveStyleCase(m.text, m.entry.to)
                if (target == m.text) continue
                claimed.add(m.start to m.end)
                issues.add(
                    PersonalStyleIssue(
                        kind = KIND_STYLE_PREFERENCE,
                        value = m.text,
                        start = m.start,
                        end = m.end,
                        expected = target,
                        automatic = m.entry.automatic,
                        ruleId = m.entry.ruleId,
                        message = "Preferred style form: '$target' instead of '${m.text}'",
                    ),
                )
            }
        }

        // 2. Document-level consistency checks
        val skipConsistency = ArrayList<Pair<Int, Int>>(skip.size + claimed.size).apply {
            addAll(skip)
            addAll(claimed)
        }
        for ((idx, cr) in consistencyRules.withIndex()) {
            if (cr.mode == ConsistencyRule.MODE_OFF) continue
            if (prof !in normalizeProfiles(cr.profiles)) continue
            val variants = cr.forms.mapNotNull { f ->
                val trimmed = f.trim()
                val norm = styleNorm(trimmed)
                if (norm.isEmpty()) null else IndexedForm(norm = norm, form = trimmed)
            }
            if (variants.size < 2) continue
            val hits = matchFormsBoundaryAware(text, lookup, variants, skipConsistency)
            if (hits.isEmpty()) continue

            var preferredNorm: String? = null
            var preferredForm: String? = null
            when (cr.mode) {
                ConsistencyRule.MODE_REQUIRE_PREFERRED -> {
                    val pref = cr.preferredForm?.trim()
                    if (!pref.isNullOrEmpty()) {
                        preferredNorm = styleNorm(pref)
                        preferredForm = pref
                    }
                }
                ConsistencyRule.MODE_WARN_MIXED -> {
                    val counts = LinkedHashMap<String, Int>()
                    val firstPos = HashMap<String, Int>()
                    val formByNorm = HashMap<String, String>()
                    for (h in hits) {
                        val hn = h.entry.norm
                        counts[hn] = (counts[hn] ?: 0) + 1
                        if (hn !in firstPos) {
                            firstPos[hn] = h.start
                            formByNorm[hn] = h.entry.form
                        }
                    }
                    if (counts.size >= 2) {
                        val winner = counts.keys.sortedWith(
                            compareByDescending<String> { counts[it] ?: 0 }
                                .thenBy { firstPos[it] ?: Int.MAX_VALUE },
                        ).first()
                        preferredNorm = winner
                        preferredForm = formByNorm[winner]
                    }
                }
            }
            if (preferredNorm == null || preferredForm == null) continue
            for (h in hits) {
                if (h.entry.norm == preferredNorm) continue
                val fixTo = preserveStyleCase(h.text, preferredForm)
                if (fixTo == h.text) continue
                issues.add(
                    PersonalStyleIssue(
                        kind = KIND_STYLE_CONSISTENCY,
                        value = h.text,
                        start = h.start,
                        end = h.end,
                        expected = fixTo,
                        automatic = false,
                        ruleId = cr.id.ifBlank { "cr_$idx" },
                        message = "Mixed style variants (${cr.name}): use '$fixTo' consistently",
                    ),
                )
            }
        }

        issues.sortWith(compareBy<PersonalStyleIssue> { it.start }.thenBy { it.end })
        return issues
    }

    companion object {
        const val KIND_STYLE_PREFERENCE = "style_preference"
        const val KIND_STYLE_CONSISTENCY = "style_consistency"
        val VALID_PROFILES = listOf("casual", "standard", "strict")
        private val PLAIN_TOKEN_RE = Regex("""^[A-Za-z0-9_]+(?:['\u2019][A-Za-z0-9_]+)*$""")

        val EMPTY: PersonalFormIndex = fromBundle(PersonalStyleBundle())

        fun isPlainStandardToken(text: String): Boolean = PLAIN_TOKEN_RE.matches(text)

        fun styleNorm(raw: String?): String =
            if (raw.isNullOrBlank()) "" else PersonalKnowledgeNormalizer.spellingKey(raw)

        fun normalizeProfiles(profiles: Collection<String>): List<String> {
            val out = ArrayList<String>(3)
            val seen = HashSet<String>(4)
            for (raw in profiles) {
                val p = raw.trim().lowercase(Locale.US)
                if (p in VALID_PROFILES && seen.add(p)) out.add(p)
            }
            return out
        }

        fun validate(bundle: PersonalStyleBundle): StyleValidationResult {
            val errors = ArrayList<StyleValidationError>()
            if (bundle.schemaVersion != 1) {
                errors.add(StyleValidationError("UNSUPPORTED_SCHEMA", "Unsupported schemaVersion: ${bundle.schemaVersion}"))
            }

            val activeShorthands = bundle.shorthands.filter { it.deletedAtMs == null }
            val shorthandByProfile = HashMap<String, String>()
            for (sh in activeShorthands) {
                val trigNorm = styleNorm(sh.trigger)
                val exp = sh.expansion.trim()
                val profs = normalizeProfiles(sh.profiles)
                if (trigNorm.length < 2 || exp.isEmpty()) {
                    errors.add(StyleValidationError("INVALID_SHORTHAND", "Shorthand requires trigger length >= 2 and non-empty expansion.", sh.id))
                    continue
                }
                if (sh.activation != PersonalShorthandRule.ACTIVATION_CHIP && sh.activation != PersonalShorthandRule.ACTIVATION_AUTO) {
                    errors.add(StyleValidationError("INVALID_ACTIVATION", "Shorthand activation must be 'chip' or 'auto'.", sh.id))
                }
                if (profs.isEmpty()) {
                    errors.add(StyleValidationError("INVALID_PROFILES", "Shorthand must specify at least one valid profile.", sh.id))
                    continue
                }
                for (prof in profs) {
                    val key = "$prof:$trigNorm"
                    if (key in shorthandByProfile) {
                        errors.add(StyleValidationError("DUPLICATE_SHORTHAND", "Duplicate shorthand trigger '${sh.trigger}' in profile '$prof'.", sh.id))
                    } else {
                        shorthandByProfile[key] = sh.id
                    }
                }
            }

            val activePrefs = bundle.preferredForms.filter { it.deletedAtMs == null }
            val edgesByProfile = VALID_PROFILES.associateWith { HashMap<String, String>() }
            for (pf in activePrefs) {
                val fromNorm = styleNorm(pf.from)
                val toNorm = styleNorm(pf.to)
                val profs = normalizeProfiles(pf.profiles)
                if (fromNorm.isEmpty() || toNorm.isEmpty()) {
                    errors.add(StyleValidationError("INVALID_PREFERRED_RULE", "Preferred form rule requires non-empty from and to.", pf.id))
                    continue
                }
                if (fromNorm == toNorm) {
                    errors.add(StyleValidationError("SELF_MAPPING", "Preferred form cannot map '${pf.from}' to itself.", pf.id))
                    continue
                }
                if (pf.mode != PreferredFormRule.MODE_SUGGEST && pf.mode != PreferredFormRule.MODE_ENFORCE) {
                    errors.add(StyleValidationError("INVALID_MODE", "Preferred form mode must be 'suggest' or 'enforce'.", pf.id))
                }
                if (pf.contextDependent && pf.mode == PreferredFormRule.MODE_ENFORCE) {
                    errors.add(
                        StyleValidationError(
                            "CONTEXT_DEPENDENT_ENFORCE",
                            "Context-dependent preferred form '${pf.from}' -> '${pf.to}' may only use mode='suggest'.",
                            pf.id,
                        ),
                    )
                }
                if (profs.isEmpty()) {
                    errors.add(StyleValidationError("INVALID_PROFILES", "Preferred form rule must specify at least one valid profile.", pf.id))
                    continue
                }
                for (prof in profs) {
                    val graph = edgesByProfile.getValue(prof)
                    if (fromNorm in graph) {
                        errors.add(StyleValidationError("DUPLICATE_FROM", "Conflicting preferred form for '${pf.from}' in profile '$prof'.", pf.id))
                    } else {
                        graph[fromNorm] = toNorm
                    }
                }
            }

            // Cycle detection per profile on preferredForms directed graph.
            for (prof in VALID_PROFILES) {
                val g = edgesByProfile.getValue(prof)
                val state = HashMap<String, Int>()
                var foundCycle = false
                for (startNode in g.keys) {
                    if (foundCycle) break
                    if (state[startNode] != null) continue
                    val pathSet = HashSet<String>()
                    var cur: String? = startNode
                    while (cur != null && cur in g) {
                        if (cur in pathSet) {
                            errors.add(StyleValidationError("CYCLE", "Preferred form rules form a cycle involving '$cur' in profile '$prof'."))
                            foundCycle = true
                            break
                        }
                        if (state[cur] == 2) break
                        pathSet.add(cur)
                        state[cur] = 1
                        cur = g[cur]
                    }
                    for (k in pathSet) state[k] = 2
                }
            }

            val activeConsistency = bundle.consistencyRules.filter { it.deletedAtMs == null }
            for (cr in activeConsistency) {
                val formSet = LinkedHashSet<String>()
                for (f in cr.forms) {
                    val fn = styleNorm(f)
                    if (fn.isNotEmpty()) formSet.add(fn)
                }
                if (formSet.size < 2) {
                    errors.add(StyleValidationError("INVALID_CONSISTENCY_FORMS", "Consistency rule requires at least two distinct forms.", cr.id))
                }
                if (cr.mode != ConsistencyRule.MODE_OFF &&
                    cr.mode != ConsistencyRule.MODE_WARN_MIXED &&
                    cr.mode != ConsistencyRule.MODE_REQUIRE_PREFERRED
                ) {
                    errors.add(StyleValidationError("INVALID_MODE", "Consistency rule mode must be 'off', 'warn_mixed', or 'require_preferred'.", cr.id))
                }
                if (cr.mode == ConsistencyRule.MODE_REQUIRE_PREFERRED) {
                    val prefNorm = styleNorm(cr.preferredForm)
                    if (prefNorm.isEmpty() || prefNorm !in formSet) {
                        errors.add(
                            StyleValidationError(
                                "INVALID_PREFERRED_FORM",
                                "Consistency rule with mode='require_preferred' must specify preferredForm listed in forms.",
                                cr.id,
                            ),
                        )
                    }
                }
            }

            return StyleValidationResult(valid = errors.isEmpty(), errors = errors)
        }

        fun fromBundle(bundle: PersonalStyleBundle): PersonalFormIndex {
            val activeCustom = bundle.customWords.filter { it.deletedAtMs == null }
            val activeShorthands = bundle.shorthands.filter { it.deletedAtMs == null }
            val activePrefs = bundle.preferredForms.filter { it.deletedAtMs == null }
            val activeConsistency = bundle.consistencyRules.filter { it.deletedAtMs == null }

            val protMap = LinkedHashMap<String, IndexedForm>()
            fun addProtected(raw: String) {
                val trimmed = raw.trim()
                val norm = styleNorm(trimmed)
                if (norm.isNotEmpty() && norm !in protMap) {
                    protMap[norm] = IndexedForm(norm = norm, form = trimmed)
                }
            }
            for (cw in activeCustom) addProtected(cw.form)
            for (pf in activePrefs) addProtected(pf.to)
            for (sh in activeShorthands) {
                if (sh.trigger.any { !it.isLetterOrDigit() }) addProtected(sh.trigger)
            }

            val protectedList = protMap.values.toList()
            val exactMap = protMap.mapValues { it.value.form }
            val punctuated = protectedList.filter { !isPlainStandardToken(it.form) }
            val bySkeleton = LinkedHashMap<String, MutableList<String>>()
            for (entry in punctuated) {
                val skel = entry.norm.filter { it in 'a'..'z' }
                if (skel.length >= 2) {
                    bySkeleton.getOrPut(skel) { ArrayList(2) }.add(entry.form)
                }
            }

            return PersonalFormIndex(
                customWords = activeCustom,
                shorthands = activeShorthands,
                preferredForms = activePrefs,
                consistencyRules = activeConsistency,
                protectedEntries = protectedList,
                exactProtectedByNorm = exactMap,
                punctuatedByLetterSkeleton = bySkeleton,
                punctuatedFormsList = punctuated,
            )
        }

        fun fromSnapshot(snap: PersonalKnowledgeSnapshot): PersonalFormIndex {
            val customList = snap.customWords.entries.map { (k, disp) ->
                PersonalCustomWordRule(id = "cw:$k", form = disp)
            }
            val mergedShorthands = buildList {
                val seen = HashSet<String>()
                for (sh in snap.shorthands) {
                    if (sh.deletedAtMs == null) {
                        add(sh)
                        seen.add(styleNorm(sh.trigger))
                    }
                }
                for (sn in snap.snippets.values) {
                    val norm = styleNorm(sn.trigger)
                    if (norm !in seen) {
                        add(
                            PersonalShorthandRule(
                                id = "sn:$norm",
                                trigger = sn.trigger,
                                expansion = sn.expansion,
                                activation = PersonalShorthandRule.ACTIVATION_CHIP,
                                profiles = PersonalShorthandRule.ALL_PROFILES,
                                label = sn.label,
                                isPrivate = sn.isPrivate,
                                pinned = sn.pinned,
                                updatedAtMs = sn.updatedAtMs,
                            ),
                        )
                    }
                }
            }
            return fromBundle(
                PersonalStyleBundle(
                    schemaVersion = 1,
                    customWords = customList,
                    shorthands = mergedShorthands,
                    preferredForms = snap.preferredForms,
                    consistencyRules = snap.consistencyRules,
                ),
            )
        }

        private fun toLookupString(text: String): String {
            val sb = StringBuilder(text.length)
            for (i in text.indices) {
                val c = text[i]
                sb.append(
                    when {
                        c in 'A'..'Z' -> (c.code + 32).toChar()
                        c == '\u2019' -> '\''
                        else -> c
                    },
                )
            }
            return sb.toString()
        }

        private fun isAsciiWordChar(ch: Char): Boolean =
            (ch in '0'..'9') || (ch in 'A'..'Z') || (ch in 'a'..'z') || ch == '_'

        private fun rangesOverlap(list: List<Pair<Int, Int>>, start: Int, end: Int): Boolean {
            for ((s, e) in list) {
                if (s < end && e > start) return true
            }
            return false
        }

        private fun findQuotedSpans(text: String): List<Pair<Int, Int>> {
            val spans = ArrayList<Pair<Int, Int>>()
            var i = 0
            val n = text.length
            while (i < n) {
                val ch = text[i]
                if (ch == '"' || ch == '\u201c') {
                    val close = if (ch == '\u201c') '\u201d' else '"'
                    var j = i + 1
                    while (j < n && text[j] != close && text[j] != '\n' && text[j] != '\r') j++
                    if (j < n && text[j] == close) {
                        spans.add(i to (j + 1))
                        i = j + 1
                        continue
                    }
                }
                i++
            }
            return spans
        }

        fun preserveStyleCase(observed: String, replacement: String): String {
            if (observed.isEmpty() || replacement.isEmpty()) return replacement
            val repHasUpper = replacement.any { it in 'A'..'Z' }
            val repHasLower = replacement.any { it in 'a'..'z' }
            if (repHasUpper && repHasLower) return replacement

            val obsLetters = observed.filter { it in 'A'..'Z' || it in 'a'..'z' }
            if (obsLetters.length >= 2 && obsLetters.all { it in 'A'..'Z' } && !repHasUpper) {
                return replacement.uppercase(Locale.US)
            }
            if (observed[0] in 'A'..'Z' && !repHasUpper) {
                return replacement[0].uppercaseChar() + replacement.substring(1)
            }
            return replacement
        }

        private fun matchFormsBoundaryAware(
            text: String,
            lookupText: String,
            forms: List<IndexedForm>,
            skipRanges: List<Pair<Int, Int>>,
        ): List<MatchedSpan> {
            val sorted = forms.sortedWith(compareByDescending<IndexedForm> { it.norm.length }.thenBy { it.norm })
            val occupied = ArrayList<Pair<Int, Int>>()
            val matches = ArrayList<MatchedSpan>()
            val n = text.length

            for (entry in sorted) {
                val needle = entry.norm
                val len = needle.length
                if (len == 0) continue
                var pos = 0
                while (pos <= n - len) {
                    val idx = lookupText.indexOf(needle, pos)
                    if (idx == -1) break
                    pos = idx + 1
                    val end = idx + len
                    if (rangesOverlap(skipRanges, idx, end) || rangesOverlap(occupied, idx, end)) continue

                    if (idx > 0) {
                        val prev = text[idx - 1]
                        if (isAsciiWordChar(prev)) continue
                        if (needle[0] != '/' && prev == '/') continue
                        if (needle[len - 1] == '\'' && (prev == '\'' || prev == '\u2018')) continue
                    }
                    if (end < n) {
                        val next = text[end]
                        if (isAsciiWordChar(next)) continue
                        if (needle[len - 1] == '/' && next == '/') continue
                        if (needle[len - 1] != '\'' && (next == '\'' || next == '\u2019') &&
                            end + 1 < n && isAsciiWordChar(text[end + 1])
                        ) {
                            continue
                        }
                    }

                    occupied.add(idx to end)
                    matches.add(MatchedSpan(start = idx, end = end, text = text.substring(idx, end), entry = entry))
                }
            }

            matches.sortWith(compareBy<MatchedSpan> { it.start }.thenBy { it.end })
            return matches
        }
    }
}
