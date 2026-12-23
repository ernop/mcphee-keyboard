package com.fuseki.mcpheekeyboard.knowledge

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.fuseki.mcpheekeyboard.mcphee.McPheeEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A user-defined personal expansion snippet (such as an email address, mailing address,
 * or standard sign-off). Private snippets (`isPrivate = true`) are NEVER suggested in
 * password/incognito/no-personalized-learning fields, NEVER written to telemetry or logs,
 * and ONLY inserted on explicit 1-tap user confirmation.
 */
data class PersonalSnippet(
    val trigger: String,
    val expansion: String,
    val label: String = "",
    val isPrivate: Boolean = false,
    val pinned: Boolean = false,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
) {
    /** Display text safe for UI chips (masks private expansion if an explicit label is present). */
    fun chipDisplayLabel(): String = when {
        label.isNotBlank() -> label
        isPrivate -> maskPrivateExpansion(expansion)
        expansion.length <= 28 -> expansion
        else -> expansion.take(25) + "\u2026"
    }

    companion object {
        fun maskPrivateExpansion(raw: String): String {
            val trimmed = raw.trim()
            val atIdx = trimmed.indexOf('@')
            if (atIdx > 1 && atIdx < trimmed.length - 1) {
                val local = trimmed.substring(0, atIdx)
                val domain = trimmed.substring(atIdx + 1)
                val head = local.take(2)
                return "$head\u2026@$domain"
            }
            return if (trimmed.length <= 4) "\u2022\u2022\u2022\u2022" else trimmed.take(2) + "\u2026" + trimmed.takeLast(2)
        }
    }
}

/**
 * Immutable snapshot of durable Layer-B personal knowledge shared across McPheeEngine,
 * SwipeDecoder, TapWordSuggester, UnifiedToolAreaView, and SettingsActivity.
 */
data class PersonalKnowledgeSnapshot(
    val customWords: Map<String, String> = emptyMap(), // word_lower -> canonical display
    val contactNames: Map<String, String> = emptyMap(), // name_lower -> canonical display (person-name tier)
    val ignoredWords: Set<String> = emptySet(),
    val notRareWords: Set<String> = emptySet(),
    val repeatExemptWords: Set<String> = emptySet(),
    val personalTypos: Map<String, String> = emptyMap(), // wrong_lower -> right
    val snippets: Map<String, PersonalSnippet> = emptyMap(), // trigger_lower -> snippet (legacy mirror)
    val shorthands: List<PersonalShorthandRule> = emptyList(),
    val preferredForms: List<PreferredFormRule> = emptyList(),
    val consistencyRules: List<ConsistencyRule> = emptyList(),
) {
    val customWordKeys: Set<String> get() = customWords.keys
    val contactNameKeys: Set<String> get() = contactNames.keys

    /** Derived immutable form & writing-style index swapped atomically with every snapshot. */
    val formIndex: PersonalFormIndex by lazy { PersonalFormIndex.fromSnapshot(this) }

    fun toStyleBundle(exportedAtMs: Long = System.currentTimeMillis()): PersonalStyleBundle = PersonalStyleBundle(
        schemaVersion = 1,
        exportedAtMs = exportedAtMs,
        customWords = customWords.entries.map { (k, v) -> PersonalCustomWordRule(id = "cw:$k", form = v) },
        personalTypos = personalTypos.entries.map { (w, r) -> PersonalTypoRule(id = "pt:$w", wrong = w, right = r) },
        shorthands = formIndex.shorthands,
        preferredForms = preferredForms.filter { it.deletedAtMs == null },
        consistencyRules = consistencyRules.filter { it.deletedAtMs == null },
    )

    /**
     * Returns explicit shorthand/snippet matches whose trigger starts with [prefix] (case-insensitive,
     * minimum length 2). Private entries are excluded whenever [allowPrivate] is false.
     */
    fun matchSnippets(
        prefix: String,
        allowPrivate: Boolean,
        limit: Int = 3,
        profile: String = "standard",
    ): List<PersonalSnippet> {
        val shHits = formIndex.matchShorthands(prefix, profile, allowPrivate, limit)
        if (shHits.isNotEmpty()) {
            return shHits.map { it.toSnippet() }
        }
        val key = PersonalKnowledgeNormalizer.spellingKey(prefix)
        if (key.length < 2 || limit <= 0 || snippets.isEmpty()) return emptyList()
        return snippets.values
            .asSequence()
            .filter { sn ->
                (allowPrivate || !sn.isPrivate) &&
                    sn.trigger.startsWith(key)
            }
            .sortedWith(
                compareByDescending<PersonalSnippet> { it.trigger == key }
                    .thenByDescending { it.pinned }
                    .thenBy { it.trigger.length }
                    .thenBy { it.trigger },
            )
            .take(limit)
            .toList()
    }
}

/** Pure-Kotlin canonical key normalizers matching McPheeEngine's spelling/plural normalization. */
object PersonalKnowledgeNormalizer {
    fun normalizePlain(s: String): String {
        var res = if (!Normalizer.isNormalized(s, Normalizer.Form.NFC)) {
            Normalizer.normalize(s, Normalizer.Form.NFC)
        } else {
            s
        }
        if ('\u2019' in res) res = res.replace('\u2019', '\'')
        return res.trim()
    }

    fun spellingKey(s: String): String = normalizePlain(s).lowercase(Locale.US)

    fun pluralKey(word: String): String {
        val lower = spellingKey(word)
        val base = if (lower.endsWith("'s")) lower.dropLast(2) else lower
        return if (base.length > 4 && base.endsWith("s") && !base.endsWith("ss")) {
            base.dropLast(1)
        } else {
            base
        }
    }
}

/**
 * Pure-Kotlin in-memory model for [PersonalKnowledgeStore] enabling direct JVM unit tests
 * without Android SQLite stubs.
 */
class InMemoryPersonalKnowledge {
    private val customWords = LinkedHashMap<String, String>()
    private val contactNames = LinkedHashMap<String, String>()
    private val ignoredWords = LinkedHashSet<String>()
    private val notRareWords = LinkedHashSet<String>()
    private val repeatExemptWords = LinkedHashSet<String>()
    private val personalTypos = LinkedHashMap<String, String>()
    private val snippets = LinkedHashMap<String, PersonalSnippet>()
    private val shorthands = LinkedHashMap<String, PersonalShorthandRule>()
    private val preferredForms = LinkedHashMap<String, PreferredFormRule>()
    private val consistencyRules = LinkedHashMap<String, ConsistencyRule>()

    fun snapshot(): PersonalKnowledgeSnapshot = PersonalKnowledgeSnapshot(
        customWords = LinkedHashMap(customWords),
        contactNames = LinkedHashMap(contactNames),
        ignoredWords = LinkedHashSet(ignoredWords),
        notRareWords = LinkedHashSet(notRareWords),
        repeatExemptWords = LinkedHashSet(repeatExemptWords),
        personalTypos = LinkedHashMap(personalTypos),
        snippets = LinkedHashMap(snippets),
        shorthands = shorthands.values.toList(),
        preferredForms = preferredForms.values.toList(),
        consistencyRules = consistencyRules.values.toList(),
    )

    fun addCustomWord(word: String): Boolean {
        val display = PersonalKnowledgeNormalizer.normalizePlain(word)
        val key = display.lowercase(Locale.US)
        if (key.isEmpty()) return false
        val prev = customWords.put(key, display)
        return prev != display
    }

    fun removeCustomWord(word: String): Boolean =
        customWords.remove(PersonalKnowledgeNormalizer.spellingKey(word)) != null

    fun addContactName(name: String): Boolean {
        val display = PersonalKnowledgeNormalizer.normalizePlain(name)
        val key = display.lowercase(Locale.US)
        if (key.length < 2) return false
        val prev = contactNames.put(key, display)
        return prev != display
    }

    fun replaceContactNames(names: Collection<String>): Boolean {
        val next = LinkedHashMap<String, String>(names.size)
        for (raw in names) {
            val display = PersonalKnowledgeNormalizer.normalizePlain(raw)
            val key = display.lowercase(Locale.US)
            if (key.length >= 2) next.putIfAbsent(key, display)
        }
        if (next == contactNames) return false
        contactNames.clear()
        contactNames.putAll(next)
        return true
    }

    fun ignoreWord(word: String): Boolean {
        val key = PersonalKnowledgeNormalizer.spellingKey(word)
        return key.isNotEmpty() && ignoredWords.add(key)
    }

    fun unignoreWord(word: String): Boolean =
        ignoredWords.remove(PersonalKnowledgeNormalizer.spellingKey(word))

    fun unignoreAll(): Boolean {
        if (ignoredWords.isEmpty()) return false
        ignoredWords.clear()
        return true
    }

    fun markNotRare(word: String): Boolean {
        val key = PersonalKnowledgeNormalizer.pluralKey(word)
        return key.isNotEmpty() && notRareWords.add(key)
    }

    fun unmarkNotRare(word: String): Boolean =
        notRareWords.remove(PersonalKnowledgeNormalizer.pluralKey(word))

    fun markRepeatExempt(word: String): Boolean {
        val key = PersonalKnowledgeNormalizer.pluralKey(word)
        return key.isNotEmpty() && repeatExemptWords.add(key)
    }

    fun unmarkRepeatExempt(word: String): Boolean =
        repeatExemptWords.remove(PersonalKnowledgeNormalizer.pluralKey(word))

    fun setPersonalTypo(wrong: String, right: String): Boolean {
        val key = PersonalKnowledgeNormalizer.spellingKey(wrong)
        val valRight = PersonalKnowledgeNormalizer.normalizePlain(right)
        if (key.isEmpty() || valRight.isEmpty() || key == valRight.lowercase(Locale.US)) return false
        personalTypos[key] = valRight
        return true
    }

    fun removePersonalTypo(wrong: String): Boolean =
        personalTypos.remove(PersonalKnowledgeNormalizer.spellingKey(wrong)) != null

    fun upsertSnippet(
        trigger: String,
        expansion: String,
        label: String = "",
        isPrivate: Boolean = false,
        pinned: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val key = PersonalKnowledgeNormalizer.spellingKey(trigger)
        val body = expansion.trim()
        if (key.length < 2 || body.isEmpty()) return false
        val created = snippets[key]?.createdAtMs ?: nowMs
        snippets[key] = PersonalSnippet(
            trigger = key,
            expansion = body,
            label = label.trim(),
            isPrivate = isPrivate,
            pinned = pinned,
            createdAtMs = created,
            updatedAtMs = nowMs,
        )
        return true
    }

    fun removeSnippet(trigger: String): Boolean {
        val key = PersonalKnowledgeNormalizer.spellingKey(trigger)
        shorthands.values.removeAll { PersonalFormIndex.styleNorm(it.trigger) == key }
        return snippets.remove(key) != null
    }

    fun upsertShorthand(rule: PersonalShorthandRule): StyleValidationResult {
        val candidateList = shorthands.values.filter { it.id != rule.id } + rule
        val validation = PersonalFormIndex.validate(
            PersonalStyleBundle(
                shorthands = candidateList,
                preferredForms = preferredForms.values.toList(),
                consistencyRules = consistencyRules.values.toList(),
            ),
        )
        if (!validation.valid) return validation
        shorthands[rule.id] = rule
        return validation
    }

    fun removeShorthand(id: String): Boolean = shorthands.remove(id) != null

    fun upsertPreferredForm(rule: PreferredFormRule): StyleValidationResult {
        val candidateList = preferredForms.values.filter { it.id != rule.id } + rule
        val validation = PersonalFormIndex.validate(
            PersonalStyleBundle(
                shorthands = shorthands.values.toList(),
                preferredForms = candidateList,
                consistencyRules = consistencyRules.values.toList(),
            ),
        )
        if (!validation.valid) return validation
        preferredForms[rule.id] = rule
        return validation
    }

    fun removePreferredForm(id: String): Boolean = preferredForms.remove(id) != null

    fun upsertConsistencyRule(rule: ConsistencyRule): StyleValidationResult {
        val candidateList = consistencyRules.values.filter { it.id != rule.id } + rule
        val validation = PersonalFormIndex.validate(
            PersonalStyleBundle(
                shorthands = shorthands.values.toList(),
                preferredForms = preferredForms.values.toList(),
                consistencyRules = candidateList,
            ),
        )
        if (!validation.valid) return validation
        consistencyRules[rule.id] = rule
        return validation
    }

    fun removeConsistencyRule(id: String): Boolean = consistencyRules.remove(id) != null

    fun exportStyleBundle(nowMs: Long = System.currentTimeMillis()): PersonalStyleBundle =
        snapshot().toStyleBundle(nowMs)

    fun importStyleBundle(bundle: PersonalStyleBundle): StyleValidationResult {
        val validation = PersonalFormIndex.validate(bundle)
        if (!validation.valid) return validation
        for (cw in bundle.customWords) {
            if (cw.deletedAtMs != null) removeCustomWord(cw.form) else addCustomWord(cw.form)
        }
        for (pt in bundle.personalTypos) {
            if (pt.deletedAtMs != null) removePersonalTypo(pt.wrong) else setPersonalTypo(pt.wrong, pt.right)
        }
        for (sh in bundle.shorthands) {
            if (sh.deletedAtMs != null) shorthands.remove(sh.id) else shorthands[sh.id] = sh
        }
        for (pf in bundle.preferredForms) {
            if (pf.deletedAtMs != null) preferredForms.remove(pf.id) else preferredForms[pf.id] = pf
        }
        for (cr in bundle.consistencyRules) {
            if (cr.deletedAtMs != null) consistencyRules.remove(cr.id) else consistencyRules[cr.id] = cr
        }
        return validation
    }
}

/**
 * Authoritative on-device Layer-B personal knowledge store (`mcphee_personal_knowledge.db`).
 *
 * Strictly decoupled from Layer-A raw diagnostic telemetry (`mcphee_telemetry.db`) so clearing
 * or rotating diagnostic logs never destroys user vocabulary, personal typo fixes, or snippets.
 * All engines (`McPheeEngine`, `SwipeDecoder`, `TapWordSuggester`) subscribe to this single store.
 */
class PersonalKnowledgeStore private constructor(
    private val appContext: Context,
) : SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION) {

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private val listeners = CopyOnWriteArrayList<(PersonalKnowledgeSnapshot) -> Unit>()
    private val _state = MutableStateFlow(PersonalKnowledgeSnapshot())
    val state: StateFlow<PersonalKnowledgeSnapshot> = _state.asStateFlow()

    init {
        synchronized(lock) {
            migrateLegacySharedPrefsIfNeededLocked()
            _state.value = readSnapshotLocked()
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE $TABLE_META (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL(
            """
            CREATE TABLE $TABLE_CUSTOM_WORDS (
                word_lower TEXT PRIMARY KEY,
                display TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_CONTACT_NAMES (
                word_lower TEXT PRIMARY KEY,
                display TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_IGNORED_WORDS (
                word_lower TEXT PRIMARY KEY,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_NOT_RARE_WORDS (
                plural_key TEXT PRIMARY KEY,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_REPEAT_EXEMPT_WORDS (
                plural_key TEXT PRIMARY KEY,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_PERSONAL_TYPOS (
                wrong_lower TEXT PRIMARY KEY,
                right_text TEXT NOT NULL,
                source TEXT NOT NULL DEFAULT 'manual',
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_SNIPPETS (
                trigger_lower TEXT PRIMARY KEY,
                expansion TEXT NOT NULL,
                label TEXT NOT NULL DEFAULT '',
                is_private INTEGER NOT NULL DEFAULT 0,
                pinned INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        createStyleTablesV3(db)
    }

    private fun createStyleTablesV3(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SHORTHANDS (
                id TEXT PRIMARY KEY,
                trigger_text TEXT NOT NULL,
                trigger_norm TEXT NOT NULL,
                expansion TEXT NOT NULL,
                activation TEXT NOT NULL CHECK(activation IN ('chip', 'auto')),
                profiles_csv TEXT NOT NULL,
                label TEXT NOT NULL DEFAULT '',
                is_private INTEGER NOT NULL DEFAULT 0,
                pinned INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL,
                deleted_at_ms INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_STYLE_PREFERENCES (
                id TEXT PRIMARY KEY,
                from_form TEXT NOT NULL,
                from_norm TEXT NOT NULL,
                to_form TEXT NOT NULL,
                to_norm TEXT NOT NULL,
                profiles_csv TEXT NOT NULL,
                mode TEXT NOT NULL CHECK(mode IN ('suggest', 'enforce')),
                context_dependent INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL,
                deleted_at_ms INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_STYLE_CONSISTENCY (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                forms_json TEXT NOT NULL,
                preferred_form TEXT,
                mode TEXT NOT NULL CHECK(mode IN ('off', 'warn_mixed', 'require_preferred')),
                profiles_csv TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL,
                deleted_at_ms INTEGER
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS $TABLE_CONTACT_NAMES (
                    word_lower TEXT PRIMARY KEY,
                    display TEXT NOT NULL,
                    created_at_ms INTEGER NOT NULL
                )
                """.trimIndent(),
            )
        }
        if (oldVersion < 3) {
            createStyleTablesV3(db)
            // Migrate existing snippets into shorthands with activation='chip' across all profiles.
            db.execSQL(
                """
                INSERT OR IGNORE INTO $TABLE_SHORTHANDS (
                    id, trigger_text, trigger_norm, expansion, activation, profiles_csv,
                    label, is_private, pinned, created_at_ms, updated_at_ms, deleted_at_ms
                )
                SELECT
                    'sn:' || trigger_lower, trigger_lower, trigger_lower, expansion, 'chip', 'casual,standard,strict',
                    label, is_private, pinned, created_at_ms, updated_at_ms, NULL
                FROM $TABLE_SNIPPETS
                """.trimIndent(),
            )
        }
    }

    fun snapshot(): PersonalKnowledgeSnapshot = _state.value

    fun addListener(listener: (PersonalKnowledgeSnapshot) -> Unit) {
        listeners.addIfAbsent(listener)
        listener(_state.value)
    }

    fun removeListener(listener: (PersonalKnowledgeSnapshot) -> Unit) {
        listeners.remove(listener)
    }

    fun addCustomWord(word: String): PersonalKnowledgeSnapshot = mutateLocked { db, now ->
        val display = PersonalKnowledgeNormalizer.normalizePlain(word)
        val key = display.lowercase(Locale.US)
        if (key.isEmpty()) return@mutateLocked false
        val cv = ContentValues().apply {
            put("word_lower", key)
            put("display", display)
            put("created_at_ms", now)
        }
        db.insertWithOnConflict(TABLE_CUSTOM_WORDS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        true
    }

    fun removeCustomWord(word: String): PersonalKnowledgeSnapshot = mutateLocked { db, _ ->
        val key = PersonalKnowledgeNormalizer.spellingKey(word)
        key.isNotEmpty() && db.delete(TABLE_CUSTOM_WORDS, "word_lower = ?", arrayOf(key)) > 0
    }

    fun addCustomWords(words: Collection<String>): PersonalKnowledgeSnapshot = mutateLocked { db, now ->
        var inserted = 0
        db.beginTransaction()
        try {
            for (raw in words) {
                val display = PersonalKnowledgeNormalizer.normalizePlain(raw)
                val key = display.lowercase(Locale.US)
                if (key.isEmpty()) continue
                val cv = ContentValues().apply {
                    put("word_lower", key)
                    put("display", display)
                    put("created_at_ms", now)
                }
                db.insertWithOnConflict(TABLE_CUSTOM_WORDS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                inserted++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        inserted > 0
    }

    fun addContactNames(names: Collection<String>): PersonalKnowledgeSnapshot = mutateLocked { db, now ->
        var inserted = 0
        db.beginTransaction()
        try {
            for (raw in names) {
                val display = PersonalKnowledgeNormalizer.normalizePlain(raw)
                val key = display.lowercase(Locale.US)
                if (key.length < 2) continue
                val cv = ContentValues().apply {
                    put("word_lower", key)
                    put("display", display)
                    put("created_at_ms", now)
                }
                db.insertWithOnConflict(TABLE_CONTACT_NAMES, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                inserted++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        inserted > 0
    }

    fun replaceContactNames(names: Collection<String>): PersonalKnowledgeSnapshot = mutateLocked { db, now ->
        db.beginTransaction()
        try {
            db.delete(TABLE_CONTACT_NAMES, null, null)
            for (raw in names) {
                val display = PersonalKnowledgeNormalizer.normalizePlain(raw)
                val key = display.lowercase(Locale.US)
                if (key.length < 2) continue
                val cv = ContentValues().apply {
                    put("word_lower", key)
                    put("display", display)
                    put("created_at_ms", now)
                }
                db.insertWithOnConflict(TABLE_CONTACT_NAMES, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        true
    }

    fun ignoreWord(word: String): PersonalKnowledgeSnapshot = mutateLocked { db, now ->
        val key = PersonalKnowledgeNormalizer.spellingKey(word)
        if (key.isEmpty()) return@mutateLocked false
        val cv = ContentValues().apply {
            put("word_lower", key)
            put("created_at_ms", now)
        }
        db.insertWithOnConflict(TABLE_IGNORED_WORDS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        true
    }

    fun unignoreWord(word: String): PersonalKnowledgeSnapshot = mutateLocked { db, _ ->
        val key = PersonalKnowledgeNormalizer.spellingKey(word)
        key.isNotEmpty() && db.delete(TABLE_IGNORED_WORDS, "word_lower = ?", arrayOf(key)) > 0
    }

    fun unignoreAll(): PersonalKnowledgeSnapshot = mutateLocked { db, _ ->
        db.delete(TABLE_IGNORED_WORDS, null, null) > 0
    }

    fun markNotRare(word: String): PersonalKnowledgeSnapshot = mutateLocked { db, now ->
        val key = PersonalKnowledgeNormalizer.pluralKey(word)
        if (key.isEmpty()) return@mutateLocked false
        val cv = ContentValues().apply {
            put("plural_key", key)
            put("created_at_ms", now)
        }
        db.insertWithOnConflict(TABLE_NOT_RARE_WORDS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        true
    }

    fun unmarkNotRare(word: String): PersonalKnowledgeSnapshot = mutateLocked { db, _ ->
        val key = PersonalKnowledgeNormalizer.pluralKey(word)
        key.isNotEmpty() && db.delete(TABLE_NOT_RARE_WORDS, "plural_key = ?", arrayOf(key)) > 0
    }

    fun markRepeatExempt(word: String): PersonalKnowledgeSnapshot = mutateLocked { db, now ->
        val key = PersonalKnowledgeNormalizer.pluralKey(word)
        if (key.isEmpty()) return@mutateLocked false
        val cv = ContentValues().apply {
            put("plural_key", key)
            put("created_at_ms", now)
        }
        db.insertWithOnConflict(TABLE_REPEAT_EXEMPT_WORDS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        true
    }

    fun unmarkRepeatExempt(word: String): PersonalKnowledgeSnapshot = mutateLocked { db, _ ->
        val key = PersonalKnowledgeNormalizer.pluralKey(word)
        key.isNotEmpty() && db.delete(TABLE_REPEAT_EXEMPT_WORDS, "plural_key = ?", arrayOf(key)) > 0
    }

    fun setPersonalTypo(wrong: String, right: String, source: String = "manual"): PersonalKnowledgeSnapshot =
        mutateLocked { db, now ->
            val key = PersonalKnowledgeNormalizer.spellingKey(wrong)
            val valRight = PersonalKnowledgeNormalizer.normalizePlain(right)
            if (key.isEmpty() || valRight.isEmpty() || key == valRight.lowercase(Locale.US)) {
                return@mutateLocked false
            }
            val cv = ContentValues().apply {
                put("wrong_lower", key)
                put("right_text", valRight)
                put("source", source)
                put("created_at_ms", now)
            }
            db.insertWithOnConflict(TABLE_PERSONAL_TYPOS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            true
        }

    fun removePersonalTypo(wrong: String): PersonalKnowledgeSnapshot = mutateLocked { db, _ ->
        val key = PersonalKnowledgeNormalizer.spellingKey(wrong)
        key.isNotEmpty() && db.delete(TABLE_PERSONAL_TYPOS, "wrong_lower = ?", arrayOf(key)) > 0
    }

    fun upsertSnippet(
        trigger: String,
        expansion: String,
        label: String = "",
        isPrivate: Boolean = false,
        pinned: Boolean = false,
    ): PersonalKnowledgeSnapshot = mutateLocked { db, now ->
        val key = PersonalKnowledgeNormalizer.spellingKey(trigger)
        val body = expansion.trim()
        if (key.length < 2 || body.isEmpty()) return@mutateLocked false
        val existingCreated = _state.value.snippets[key]?.createdAtMs ?: now
        val cv = ContentValues().apply {
            put("trigger_lower", key)
            put("expansion", body)
            put("label", label.trim())
            put("is_private", if (isPrivate) 1 else 0)
            put("pinned", if (pinned) 1 else 0)
            put("created_at_ms", existingCreated)
            put("updated_at_ms", now)
        }
        db.insertWithOnConflict(TABLE_SNIPPETS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        val shCv = ContentValues().apply {
            put("id", "sn:$key")
            put("trigger_text", key)
            put("trigger_norm", key)
            put("expansion", body)
            put("activation", PersonalShorthandRule.ACTIVATION_CHIP)
            put("profiles_csv", "casual,standard,strict")
            put("label", label.trim())
            put("is_private", if (isPrivate) 1 else 0)
            put("pinned", if (pinned) 1 else 0)
            put("created_at_ms", existingCreated)
            put("updated_at_ms", now)
            putNull("deleted_at_ms")
        }
        db.insertWithOnConflict(TABLE_SHORTHANDS, null, shCv, SQLiteDatabase.CONFLICT_REPLACE)
        true
    }

    fun removeSnippet(trigger: String): PersonalKnowledgeSnapshot = mutateLocked { db, _ ->
        val key = PersonalKnowledgeNormalizer.spellingKey(trigger)
        if (key.isEmpty()) return@mutateLocked false
        val d1 = db.delete(TABLE_SNIPPETS, "trigger_lower = ?", arrayOf(key))
        val d2 = db.delete(TABLE_SHORTHANDS, "trigger_norm = ?", arrayOf(key))
        d1 > 0 || d2 > 0
    }

    fun upsertShorthand(rule: PersonalShorthandRule): Pair<StyleValidationResult, PersonalKnowledgeSnapshot> {
        val id = rule.id.ifBlank { "sh_${UUID.randomUUID().toString().take(8)}" }
        val normalized = rule.copy(
            id = id,
            trigger = PersonalKnowledgeNormalizer.normalizePlain(rule.trigger),
            expansion = rule.expansion.trim(),
            profiles = PersonalFormIndex.normalizeProfiles(rule.profiles).ifEmpty { PersonalShorthandRule.ALL_PROFILES },
        )
        var validationResult = StyleValidationResult(valid = true, errors = emptyList())
        val snap = mutateLocked { db, now ->
            val current = _state.value
            val candidate = current.shorthands.filter { it.id != id && it.deletedAtMs == null } + normalized
            validationResult = PersonalFormIndex.validate(
                PersonalStyleBundle(
                    shorthands = candidate,
                    preferredForms = current.preferredForms,
                    consistencyRules = current.consistencyRules,
                ),
            )
            if (!validationResult.valid) return@mutateLocked false
            val norm = PersonalFormIndex.styleNorm(normalized.trigger)
            val cv = ContentValues().apply {
                put("id", id)
                put("trigger_text", normalized.trigger)
                put("trigger_norm", norm)
                put("expansion", normalized.expansion)
                put("activation", normalized.activation)
                put("profiles_csv", normalized.profiles.joinToString(","))
                put("label", normalized.label.trim())
                put("is_private", if (normalized.isPrivate) 1 else 0)
                put("pinned", if (normalized.pinned) 1 else 0)
                put("created_at_ms", normalized.updatedAtMs.takeIf { it > 0L } ?: now)
                put("updated_at_ms", now)
                if (normalized.deletedAtMs != null) put("deleted_at_ms", normalized.deletedAtMs) else putNull("deleted_at_ms")
            }
            db.insertWithOnConflict(TABLE_SHORTHANDS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            true
        }
        return validationResult to snap
    }

    fun removeShorthand(id: String): PersonalKnowledgeSnapshot = mutateLocked { db, _ ->
        id.isNotBlank() && db.delete(TABLE_SHORTHANDS, "id = ?", arrayOf(id)) > 0
    }

    fun upsertPreferredForm(rule: PreferredFormRule): Pair<StyleValidationResult, PersonalKnowledgeSnapshot> {
        val id = rule.id.ifBlank { "pf_${UUID.randomUUID().toString().take(8)}" }
        val normalized = rule.copy(
            id = id,
            from = PersonalKnowledgeNormalizer.normalizePlain(rule.from),
            to = PersonalKnowledgeNormalizer.normalizePlain(rule.to),
            profiles = PersonalFormIndex.normalizeProfiles(rule.profiles).ifEmpty { listOf("standard", "strict") },
        )
        var validationResult = StyleValidationResult(valid = true, errors = emptyList())
        val snap = mutateLocked { db, now ->
            val current = _state.value
            val candidate = current.preferredForms.filter { it.id != id && it.deletedAtMs == null } + normalized
            validationResult = PersonalFormIndex.validate(
                PersonalStyleBundle(
                    shorthands = current.shorthands,
                    preferredForms = candidate,
                    consistencyRules = current.consistencyRules,
                ),
            )
            if (!validationResult.valid) return@mutateLocked false
            val cv = ContentValues().apply {
                put("id", id)
                put("from_form", normalized.from)
                put("from_norm", PersonalFormIndex.styleNorm(normalized.from))
                put("to_form", normalized.to)
                put("to_norm", PersonalFormIndex.styleNorm(normalized.to))
                put("profiles_csv", normalized.profiles.joinToString(","))
                put("mode", normalized.mode)
                put("context_dependent", if (normalized.contextDependent) 1 else 0)
                put("created_at_ms", normalized.updatedAtMs.takeIf { it > 0L } ?: now)
                put("updated_at_ms", now)
                if (normalized.deletedAtMs != null) put("deleted_at_ms", normalized.deletedAtMs) else putNull("deleted_at_ms")
            }
            db.insertWithOnConflict(TABLE_STYLE_PREFERENCES, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            true
        }
        return validationResult to snap
    }

    fun removePreferredForm(id: String): PersonalKnowledgeSnapshot = mutateLocked { db, _ ->
        id.isNotBlank() && db.delete(TABLE_STYLE_PREFERENCES, "id = ?", arrayOf(id)) > 0
    }

    fun upsertConsistencyRule(rule: ConsistencyRule): Pair<StyleValidationResult, PersonalKnowledgeSnapshot> {
        val id = rule.id.ifBlank { "cr_${UUID.randomUUID().toString().take(8)}" }
        val cleanForms = rule.forms.map { PersonalKnowledgeNormalizer.normalizePlain(it) }.filter { it.isNotEmpty() }
        val normalized = rule.copy(
            id = id,
            name = rule.name.trim().ifEmpty { cleanForms.joinToString("/") },
            forms = cleanForms,
            preferredForm = rule.preferredForm?.let { PersonalKnowledgeNormalizer.normalizePlain(it) }?.ifEmpty { null },
            profiles = PersonalFormIndex.normalizeProfiles(rule.profiles).ifEmpty { listOf("standard", "strict") },
        )
        var validationResult = StyleValidationResult(valid = true, errors = emptyList())
        val snap = mutateLocked { db, now ->
            val current = _state.value
            val candidate = current.consistencyRules.filter { it.id != id && it.deletedAtMs == null } + normalized
            validationResult = PersonalFormIndex.validate(
                PersonalStyleBundle(
                    shorthands = current.shorthands,
                    preferredForms = current.preferredForms,
                    consistencyRules = candidate,
                ),
            )
            if (!validationResult.valid) return@mutateLocked false
            val cv = ContentValues().apply {
                put("id", id)
                put("name", normalized.name)
                put("forms_json", json.encodeToString(normalized.forms))
                if (normalized.preferredForm != null) put("preferred_form", normalized.preferredForm) else putNull("preferred_form")
                put("mode", normalized.mode)
                put("profiles_csv", normalized.profiles.joinToString(","))
                put("created_at_ms", normalized.updatedAtMs.takeIf { it > 0L } ?: now)
                put("updated_at_ms", now)
                if (normalized.deletedAtMs != null) put("deleted_at_ms", normalized.deletedAtMs) else putNull("deleted_at_ms")
            }
            db.insertWithOnConflict(TABLE_STYLE_CONSISTENCY, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            true
        }
        return validationResult to snap
    }

    fun removeConsistencyRule(id: String): PersonalKnowledgeSnapshot = mutateLocked { db, _ ->
        id.isNotBlank() && db.delete(TABLE_STYLE_CONSISTENCY, "id = ?", arrayOf(id)) > 0
    }

    fun exportStyleBundleJson(): String = snapshot().toStyleBundle().toJsonString()

    fun importStyleBundleJson(rawJson: String): Pair<StyleValidationResult, PersonalKnowledgeSnapshot> {
        val bundle = try {
            PersonalStyleBundle.fromJsonString(rawJson)
        } catch (t: Throwable) {
            return StyleValidationResult(
                valid = false,
                errors = listOf(StyleValidationError("PARSE_ERROR", t.message ?: "Invalid JSON bundle")),
            ) to snapshot()
        }
        val validation = PersonalFormIndex.validate(bundle)
        if (!validation.valid) return validation to snapshot()
        val snap = mutateLocked { db, now ->
            db.beginTransaction()
            try {
                for (cw in bundle.customWords) {
                    val disp = PersonalKnowledgeNormalizer.normalizePlain(cw.form)
                    val key = disp.lowercase(Locale.US)
                    if (key.isEmpty()) continue
                    if (cw.deletedAtMs != null) {
                        db.delete(TABLE_CUSTOM_WORDS, "word_lower = ?", arrayOf(key))
                    } else {
                        val cv = ContentValues().apply {
                            put("word_lower", key)
                            put("display", disp)
                            put("created_at_ms", cw.updatedAtMs.takeIf { it > 0L } ?: now)
                        }
                        db.insertWithOnConflict(TABLE_CUSTOM_WORDS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    }
                }
                for (pt in bundle.personalTypos) {
                    val wrong = PersonalKnowledgeNormalizer.spellingKey(pt.wrong)
                    val right = PersonalKnowledgeNormalizer.normalizePlain(pt.right)
                    if (wrong.isEmpty() || right.isEmpty()) continue
                    if (pt.deletedAtMs != null) {
                        db.delete(TABLE_PERSONAL_TYPOS, "wrong_lower = ?", arrayOf(wrong))
                    } else {
                        val cv = ContentValues().apply {
                            put("wrong_lower", wrong)
                            put("right_text", right)
                            put("source", "import")
                            put("created_at_ms", pt.updatedAtMs.takeIf { it > 0L } ?: now)
                        }
                        db.insertWithOnConflict(TABLE_PERSONAL_TYPOS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    }
                }
                for (sh in bundle.shorthands) {
                    if (sh.deletedAtMs != null) {
                        db.delete(TABLE_SHORTHANDS, "id = ?", arrayOf(sh.id))
                    } else {
                        val trig = PersonalKnowledgeNormalizer.normalizePlain(sh.trigger)
                        val cv = ContentValues().apply {
                            put("id", sh.id)
                            put("trigger_text", trig)
                            put("trigger_norm", PersonalFormIndex.styleNorm(trig))
                            put("expansion", sh.expansion.trim())
                            put("activation", sh.activation)
                            put("profiles_csv", PersonalFormIndex.normalizeProfiles(sh.profiles).joinToString(","))
                            put("label", sh.label.trim())
                            put("is_private", if (sh.isPrivate) 1 else 0)
                            put("pinned", if (sh.pinned) 1 else 0)
                            put("created_at_ms", sh.updatedAtMs.takeIf { it > 0L } ?: now)
                            put("updated_at_ms", now)
                            putNull("deleted_at_ms")
                        }
                        db.insertWithOnConflict(TABLE_SHORTHANDS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    }
                }
                for (pf in bundle.preferredForms) {
                    if (pf.deletedAtMs != null) {
                        db.delete(TABLE_STYLE_PREFERENCES, "id = ?", arrayOf(pf.id))
                    } else {
                        val f = PersonalKnowledgeNormalizer.normalizePlain(pf.from)
                        val t = PersonalKnowledgeNormalizer.normalizePlain(pf.to)
                        val cv = ContentValues().apply {
                            put("id", pf.id)
                            put("from_form", f)
                            put("from_norm", PersonalFormIndex.styleNorm(f))
                            put("to_form", t)
                            put("to_norm", PersonalFormIndex.styleNorm(t))
                            put("profiles_csv", PersonalFormIndex.normalizeProfiles(pf.profiles).joinToString(","))
                            put("mode", pf.mode)
                            put("context_dependent", if (pf.contextDependent) 1 else 0)
                            put("created_at_ms", pf.updatedAtMs.takeIf { it > 0L } ?: now)
                            put("updated_at_ms", now)
                            putNull("deleted_at_ms")
                        }
                        db.insertWithOnConflict(TABLE_STYLE_PREFERENCES, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    }
                }
                for (cr in bundle.consistencyRules) {
                    if (cr.deletedAtMs != null) {
                        db.delete(TABLE_STYLE_CONSISTENCY, "id = ?", arrayOf(cr.id))
                    } else {
                        val cv = ContentValues().apply {
                            put("id", cr.id)
                            put("name", cr.name.trim())
                            put("forms_json", json.encodeToString(cr.forms))
                            if (cr.preferredForm != null) put("preferred_form", cr.preferredForm) else putNull("preferred_form")
                            put("mode", cr.mode)
                            put("profiles_csv", PersonalFormIndex.normalizeProfiles(cr.profiles).joinToString(","))
                            put("created_at_ms", cr.updatedAtMs.takeIf { it > 0L } ?: now)
                            put("updated_at_ms", now)
                            putNull("deleted_at_ms")
                        }
                        db.insertWithOnConflict(TABLE_STYLE_CONSISTENCY, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            true
        }
        return validation to snap
    }

    private fun mutateLocked(block: (SQLiteDatabase, Long) -> Boolean): PersonalKnowledgeSnapshot {
        val snap: PersonalKnowledgeSnapshot
        val changed: Boolean
        synchronized(lock) {
            val now = System.currentTimeMillis()
            changed = block(writableDatabase, now)
            snap = if (changed) {
                readSnapshotLocked().also { _state.value = it }
            } else {
                _state.value
            }
        }
        if (changed) {
            for (listener in listeners) {
                runCatching { listener(snap) }
            }
        }
        return snap
    }

    private fun migrateLegacySharedPrefsIfNeededLocked() {
        val db = writableDatabase
        val migrated = db.rawQuery(
            "SELECT value FROM $TABLE_META WHERE key = ?",
            arrayOf(META_MIGRATED_PREFS),
        ).use { c -> c.moveToFirst() && c.getString(0) == "1" }
        if (migrated) return

        val prefs = appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        val baseKey = McPheeEngine.DEFAULT_STORAGE_KEY
        val now = System.currentTimeMillis()

        fun readLegacyList(k: String): List<String> {
            val raw = prefs.getString(k, null) ?: return emptyList()
            return runCatching { json.decodeFromString<List<String>>(raw) }.getOrElse { emptyList() }
        }

        fun readLegacyMap(k: String): Map<String, String> {
            val raw = prefs.getString(k, null) ?: return emptyMap()
            return runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrElse { emptyMap() }
        }

        db.beginTransaction()
        try {
            for (w in readLegacyList(baseKey)) {
                val display = PersonalKnowledgeNormalizer.normalizePlain(w)
                val key = display.lowercase(Locale.US)
                if (key.isNotEmpty()) {
                    val cv = ContentValues().apply {
                        put("word_lower", key)
                        put("display", display)
                        put("created_at_ms", now)
                    }
                    db.insertWithOnConflict(TABLE_CUSTOM_WORDS, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            for (w in readLegacyList("$baseKey:ignored")) {
                val key = PersonalKnowledgeNormalizer.spellingKey(w)
                if (key.isNotEmpty()) {
                    val cv = ContentValues().apply {
                        put("word_lower", key)
                        put("created_at_ms", now)
                    }
                    db.insertWithOnConflict(TABLE_IGNORED_WORDS, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            for (w in readLegacyList("$baseKey:notrare")) {
                val key = PersonalKnowledgeNormalizer.pluralKey(w)
                if (key.isNotEmpty()) {
                    val cv = ContentValues().apply {
                        put("plural_key", key)
                        put("created_at_ms", now)
                    }
                    db.insertWithOnConflict(TABLE_NOT_RARE_WORDS, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            for (w in readLegacyList("$baseKey:repeat_exempt")) {
                val key = PersonalKnowledgeNormalizer.pluralKey(w)
                if (key.isNotEmpty()) {
                    val cv = ContentValues().apply {
                        put("plural_key", key)
                        put("created_at_ms", now)
                    }
                    db.insertWithOnConflict(TABLE_REPEAT_EXEMPT_WORDS, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            for ((k, v) in readLegacyMap("$baseKey:personal_typos")) {
                val lk = PersonalKnowledgeNormalizer.spellingKey(k)
                val rv = PersonalKnowledgeNormalizer.normalizePlain(v)
                if (lk.isNotEmpty() && rv.isNotEmpty() && lk != rv.lowercase(Locale.US)) {
                    val cv = ContentValues().apply {
                        put("wrong_lower", lk)
                        put("right_text", rv)
                        put("source", "migrated")
                        put("created_at_ms", now)
                    }
                    db.insertWithOnConflict(TABLE_PERSONAL_TYPOS, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            val metaCv = ContentValues().apply {
                put("key", META_MIGRATED_PREFS)
                put("value", "1")
            }
            db.insertWithOnConflict(TABLE_META, null, metaCv, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun readSnapshotLocked(): PersonalKnowledgeSnapshot {
        val db = readableDatabase
        val custom = LinkedHashMap<String, String>()
        db.rawQuery("SELECT word_lower, display FROM $TABLE_CUSTOM_WORDS ORDER BY word_lower ASC", null).use { c ->
            while (c.moveToNext()) custom[c.getString(0)] = c.getString(1)
        }
        val contacts = LinkedHashMap<String, String>()
        db.rawQuery("SELECT word_lower, display FROM $TABLE_CONTACT_NAMES ORDER BY word_lower ASC", null).use { c ->
            while (c.moveToNext()) contacts[c.getString(0)] = c.getString(1)
        }
        val ignored = LinkedHashSet<String>()
        db.rawQuery("SELECT word_lower FROM $TABLE_IGNORED_WORDS ORDER BY word_lower ASC", null).use { c ->
            while (c.moveToNext()) ignored.add(c.getString(0))
        }
        val notRare = LinkedHashSet<String>()
        db.rawQuery("SELECT plural_key FROM $TABLE_NOT_RARE_WORDS ORDER BY plural_key ASC", null).use { c ->
            while (c.moveToNext()) notRare.add(c.getString(0))
        }
        val repeatExempt = LinkedHashSet<String>()
        db.rawQuery("SELECT plural_key FROM $TABLE_REPEAT_EXEMPT_WORDS ORDER BY plural_key ASC", null).use { c ->
            while (c.moveToNext()) repeatExempt.add(c.getString(0))
        }
        val typos = LinkedHashMap<String, String>()
        db.rawQuery("SELECT wrong_lower, right_text FROM $TABLE_PERSONAL_TYPOS ORDER BY wrong_lower ASC", null).use { c ->
            while (c.moveToNext()) typos[c.getString(0)] = c.getString(1)
        }
        val snippets = LinkedHashMap<String, PersonalSnippet>()
        db.rawQuery(
            "SELECT trigger_lower, expansion, label, is_private, pinned, created_at_ms, updated_at_ms FROM $TABLE_SNIPPETS ORDER BY trigger_lower ASC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val trig = c.getString(0)
                snippets[trig] = PersonalSnippet(
                    trigger = trig,
                    expansion = c.getString(1),
                    label = c.getString(2) ?: "",
                    isPrivate = c.getInt(3) != 0,
                    pinned = c.getInt(4) != 0,
                    createdAtMs = c.getLong(5),
                    updatedAtMs = c.getLong(6),
                )
            }
        }
        val shorthands = ArrayList<PersonalShorthandRule>()
        db.rawQuery(
            "SELECT id, trigger_text, expansion, activation, profiles_csv, label, is_private, pinned, updated_at_ms, deleted_at_ms FROM $TABLE_SHORTHANDS WHERE deleted_at_ms IS NULL ORDER BY trigger_norm ASC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                shorthands.add(
                    PersonalShorthandRule(
                        id = c.getString(0),
                        trigger = c.getString(1),
                        expansion = c.getString(2),
                        activation = c.getString(3),
                        profiles = c.getString(4).split(',').filter { it.isNotBlank() },
                        label = c.getString(5) ?: "",
                        isPrivate = c.getInt(6) != 0,
                        pinned = c.getInt(7) != 0,
                        updatedAtMs = c.getLong(8),
                        deletedAtMs = if (c.isNull(9)) null else c.getLong(9),
                    ),
                )
            }
        }
        val preferredForms = ArrayList<PreferredFormRule>()
        db.rawQuery(
            "SELECT id, from_form, to_form, profiles_csv, mode, context_dependent, updated_at_ms, deleted_at_ms FROM $TABLE_STYLE_PREFERENCES WHERE deleted_at_ms IS NULL ORDER BY from_norm ASC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                preferredForms.add(
                    PreferredFormRule(
                        id = c.getString(0),
                        from = c.getString(1),
                        to = c.getString(2),
                        profiles = c.getString(3).split(',').filter { it.isNotBlank() },
                        mode = c.getString(4),
                        contextDependent = c.getInt(5) != 0,
                        updatedAtMs = c.getLong(6),
                        deletedAtMs = if (c.isNull(7)) null else c.getLong(7),
                    ),
                )
            }
        }
        val consistencyRules = ArrayList<ConsistencyRule>()
        db.rawQuery(
            "SELECT id, name, forms_json, preferred_form, mode, profiles_csv, updated_at_ms, deleted_at_ms FROM $TABLE_STYLE_CONSISTENCY WHERE deleted_at_ms IS NULL ORDER BY name ASC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val forms = runCatching { json.decodeFromString<List<String>>(c.getString(2)) }.getOrDefault(emptyList())
                consistencyRules.add(
                    ConsistencyRule(
                        id = c.getString(0),
                        name = c.getString(1),
                        forms = forms,
                        preferredForm = if (c.isNull(3)) null else c.getString(3),
                        mode = c.getString(4),
                        profiles = c.getString(5).split(',').filter { it.isNotBlank() },
                        updatedAtMs = c.getLong(6),
                        deletedAtMs = if (c.isNull(7)) null else c.getLong(7),
                    ),
                )
            }
        }
        return PersonalKnowledgeSnapshot(
            customWords = custom,
            contactNames = contacts,
            ignoredWords = ignored,
            notRareWords = notRare,
            repeatExemptWords = repeatExempt,
            personalTypos = typos,
            snippets = snippets,
            shorthands = shorthands,
            preferredForms = preferredForms,
            consistencyRules = consistencyRules,
        )
    }

    companion object {
        const val DB_NAME = "mcphee_personal_knowledge.db"
        private const val DB_VERSION = 3
        private const val LEGACY_PREFS_NAME = "mcphee_local_storage"
        private const val META_MIGRATED_PREFS = "migrated_from_prefs"

        private const val TABLE_META = "store_meta"
        private const val TABLE_CUSTOM_WORDS = "custom_words"
        private const val TABLE_CONTACT_NAMES = "contact_names"
        private const val TABLE_IGNORED_WORDS = "ignored_words"
        private const val TABLE_NOT_RARE_WORDS = "not_rare_words"
        private const val TABLE_REPEAT_EXEMPT_WORDS = "repeat_exempt_words"
        private const val TABLE_PERSONAL_TYPOS = "personal_typos"
        private const val TABLE_SNIPPETS = "snippets"
        private const val TABLE_SHORTHANDS = "shorthands"
        private const val TABLE_STYLE_PREFERENCES = "style_preferences"
        private const val TABLE_STYLE_CONSISTENCY = "style_consistency"

        @Volatile
        private var instance: PersonalKnowledgeStore? = null

        fun getInstance(context: Context): PersonalKnowledgeStore {
            return instance ?: synchronized(this) {
                instance ?: PersonalKnowledgeStore(context.applicationContext).also { instance = it }
            }
        }
    }
}
