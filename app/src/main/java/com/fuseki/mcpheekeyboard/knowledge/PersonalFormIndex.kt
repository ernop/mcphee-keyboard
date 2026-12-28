package com.fuseki.mcpheekeyboard.knowledge

import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonPrimitive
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

@Serializable
data class StyleValidationError(
    val code: String,
    val message: String,
    val id: String? = null,
)

@Serializable
data class StyleValidationResult(
    val valid: Boolean,
    val errors: List<StyleValidationError>,
)

@Serializable
data class ProtectedFormSpan(
    val start: Int,
    val end: Int,
    val text: String,
    @SerialName("form") val canonicalForm: String,
)

@Serializable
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
 * Derived immutable personal-form index swapped atomically whenever [PersonalKnowledgeStore]
 * mutates. Keeps fast O(1) lookup maps for live tap/swipe decoding while delegating all canonical
 * validation, boundary-aware protected-span matching, style diagnostics, and case preservation to
 * Rust `mcphee-core` via [McpheeNativeBridge].
 */
class PersonalFormIndex private constructor(
    val customWords: List<PersonalCustomWordRule>,
    val shorthands: List<PersonalShorthandRule>,
    val preferredForms: List<PreferredFormRule>,
    val consistencyRules: List<ConsistencyRule>,
    private val bundle: PersonalStyleBundle,
    private val exactProtectedByNorm: Map<String, String>,
    private val punctuatedByLetterSkeleton: Map<String, List<String>>,
    private val punctuatedFormsList: List<String>,
) {
    val isEmpty: Boolean
        get() = exactProtectedByNorm.isEmpty() && preferredForms.isEmpty() && consistencyRules.isEmpty() && shorthands.isEmpty()

    fun toBundle(): PersonalStyleBundle = bundle

    /** Exact canonical form if [rawWord] matches a registered protected personal form (handles `'`/`’`). */
    fun exactProtectedDisplay(rawWord: String): String? {
        val norm = styleNorm(rawWord)
        return if (norm.isEmpty()) null else exactProtectedByNorm[norm]
    }

    /** Returns punctuated personal forms (e.g. `w/o`, `to'`) matching a pure-letter skeleton (`wo`, `to`). */
    fun punctuatedFormsForSkeleton(letterSkeletonLower: String): List<String> =
        punctuatedByLetterSkeleton[letterSkeletonLower].orEmpty()

    /** All punctuated protected forms (e.g. `to'`, `w/`, `w/o`) for merged-key & prefix decoding. */
    fun punctuatedProtectedForms(): List<String> = punctuatedFormsList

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
     * Finds longest-first boundary-aware protected personal forms in [text] via Rust `mcphee-core`.
     */
    fun findProtectedSpans(
        text: String,
        excludedRanges: List<Pair<Int, Int>> = emptyList(),
    ): List<ProtectedFormSpan> {
        if (text.isEmpty() || exactProtectedByNorm.isEmpty()) return emptyList()
        val safeText = McpheeNativeBridge.sanitizeUnpairedSurrogatesPreservingOffsets(text)
        val args = buildJsonObject {
            put("bundle", McpheeNativeBridge.json.encodeToJsonElement(bundle))
            put("text", JsonPrimitive(safeText))
            if (excludedRanges.isNotEmpty()) {
                put(
                    "excluded",
                    JsonArray(
                        excludedRanges.map { (s, e) ->
                            JsonArray(listOf(JsonPrimitive(s), JsonPrimitive(e)))
                        },
                    ),
                )
            }
        }
        val res = McpheeNativeBridge.dispatch(0L, "findProtectedSpansForBundle", args) ?: return emptyList()
        return McpheeNativeBridge.json.decodeFromJsonElement(res)
    }

    /**
     * Emits profile-scoped `style_preference` and `style_consistency` diagnostics for [text] via
     * Rust `mcphee-core`.
     */
    fun findStyleIssues(
        text: String,
        profile: String = "standard",
        excludedRanges: List<Pair<Int, Int>> = emptyList(),
    ): List<PersonalStyleIssue> {
        if (text.isEmpty() || (preferredForms.isEmpty() && consistencyRules.isEmpty())) return emptyList()
        val safeText = McpheeNativeBridge.sanitizeUnpairedSurrogatesPreservingOffsets(text)
        val args = buildJsonObject {
            put("bundle", McpheeNativeBridge.json.encodeToJsonElement(bundle))
            put("text", JsonPrimitive(safeText))
            put("profile", JsonPrimitive(profile))
            if (excludedRanges.isNotEmpty()) {
                put(
                    "excluded",
                    JsonArray(
                        excludedRanges.map { (s, e) ->
                            JsonArray(listOf(JsonPrimitive(s), JsonPrimitive(e)))
                        },
                    ),
                )
            }
        }
        val res = McpheeNativeBridge.dispatch(0L, "findStyleIssuesForBundle", args) ?: return emptyList()
        return McpheeNativeBridge.json.decodeFromJsonElement(res)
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
            val args = buildJsonObject {
                put("bundle", McpheeNativeBridge.json.encodeToJsonElement(bundle))
            }
            val res = McpheeNativeBridge.dispatch(0L, "validatePersonalStyle", args)
                ?: throw IllegalStateException("MCPHEE_VALIDATE_STYLE_NULL")
            return McpheeNativeBridge.json.decodeFromJsonElement(res)
        }

        fun preserveStyleCase(observed: String, replacement: String): String {
            val args = buildJsonObject {
                put("observed", JsonPrimitive(observed))
                put("replacement", JsonPrimitive(replacement))
            }
            val res = McpheeNativeBridge.dispatch(0L, "preserveStyleCase", args)
            return res?.jsonPrimitive?.content ?: replacement
        }

        fun fromBundle(bundle: PersonalStyleBundle): PersonalFormIndex {
            val activeCustom = bundle.customWords.filter { it.deletedAtMs == null }
            val activeShorthands = bundle.shorthands.filter { it.deletedAtMs == null }
            val activePrefs = bundle.preferredForms.filter { it.deletedAtMs == null }
            val activeConsistency = bundle.consistencyRules.filter { it.deletedAtMs == null }

            val exactMap = LinkedHashMap<String, String>()
            fun addProtected(raw: String) {
                val trimmed = raw.trim()
                val norm = styleNorm(trimmed)
                if (norm.isNotEmpty() && norm !in exactMap) {
                    exactMap[norm] = trimmed
                }
            }
            for (cw in activeCustom) addProtected(cw.form)
            for (pf in activePrefs) addProtected(pf.to)
            for (sh in activeShorthands) {
                if (sh.trigger.any { !it.isLetterOrDigit() }) addProtected(sh.trigger)
            }

            val punctuated = ArrayList<String>()
            val bySkeleton = LinkedHashMap<String, MutableList<String>>()
            for ((norm, form) in exactMap) {
                if (!isPlainStandardToken(form)) {
                    punctuated.add(form)
                    val skel = norm.filter { it in 'a'..'z' }
                    if (skel.length >= 2) {
                        bySkeleton.getOrPut(skel) { ArrayList(2) }.add(form)
                    }
                }
            }

            val cleanBundle = PersonalStyleBundle(
                schemaVersion = bundle.schemaVersion,
                exportedAtMs = bundle.exportedAtMs,
                customWords = activeCustom,
                personalTypos = bundle.personalTypos.filter { it.deletedAtMs == null },
                shorthands = activeShorthands,
                preferredForms = activePrefs,
                consistencyRules = activeConsistency,
            )

            return PersonalFormIndex(
                customWords = activeCustom,
                shorthands = activeShorthands,
                preferredForms = activePrefs,
                consistencyRules = activeConsistency,
                bundle = cleanBundle,
                exactProtectedByNorm = exactMap,
                punctuatedByLetterSkeleton = bySkeleton,
                punctuatedFormsList = punctuated,
            )
        }

        fun fromSnapshot(snap: PersonalKnowledgeSnapshot): PersonalFormIndex {
            val customList = snap.customWords.entries.map { (k, disp) ->
                PersonalCustomWordRule(id = "cw:$k", form = disp)
            }
            val shorthands = snap.shorthands.filter { it.deletedAtMs == null }
            return fromBundle(
                PersonalStyleBundle(
                    schemaVersion = 1,
                    customWords = customList,
                    shorthands = shorthands,
                    preferredForms = snap.preferredForms,
                    consistencyRules = snap.consistencyRules,
                ),
            )
        }
    }
}
