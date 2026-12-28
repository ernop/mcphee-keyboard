package com.fuseki.mcpheekeyboard.knowledge

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.fuseki.mcpheekeyboard.mcphee.McPheeEngine
import com.fuseki.mcpheekeyboard.telemetry.DamagedDatabaseKeeper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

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
    /** Lowercase words the user removed and has not saved since. */
    val removedWords: Set<String> = emptySet(),
    val contactNames: Map<String, String> = emptyMap(), // name_lower -> canonical display (person-name tier)
    val ignoredWords: Set<String> = emptySet(),
    val notRareWords: Set<String> = emptySet(),
    val repeatExemptWords: Set<String> = emptySet(),
    val personalTypos: Map<String, String> = emptyMap(), // wrong_lower -> right
    val shorthands: List<PersonalShorthandRule> = emptyList(),
    val preferredForms: List<PreferredFormRule> = emptyList(),
    val consistencyRules: List<ConsistencyRule> = emptyList(),
    /** Consistency rules whose stored words cannot be read, id -> name: stored as they are, and not applied. */
    val unreadableRules: Map<String, String> = emptyMap(),
    /** The lists of builds older than this store that could not be read when it took them over. */
    val unreadableOldLists: List<String> = emptyList(),
    /** How many times [typedCounts] were replaced; 0 before the first import. */
    val typedLanguageRevision: Long = 0L,
    /** The counts of the last [PersonalKnowledgeStore.replaceTypedLanguage], of this snapshot's revision. */
    val typedCounts: TypedCounts = TypedCounts.EMPTY,
) {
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
     * minimum length 2). Private entries are excluded whenever [allowPrivate] is false. Shorthands
     * are the only snippet store: a snippet is a shorthand with chip activation.
     */
    fun matchSnippets(
        prefix: String,
        allowPrivate: Boolean,
        limit: Int = 3,
        profile: String = "standard",
    ): List<PersonalSnippet> =
        formIndex.matchShorthands(prefix, profile, allowPrivate, limit).map { it.toSnippet() }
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

    /** True when [s] is one word that can be saved: something other than space, with no space or comma. */
    fun isSingleWord(s: String): Boolean {
        val plain = normalizePlain(s)
        return plain.isNotEmpty() && plain.none { it.isWhitespace() || it == ',' }
    }

    fun pluralKey(word: String): String {
        val lower = spellingKey(word)
        val base = if (lower.endsWith("'s") && lower.length > 2) lower.dropLast(2) else lower
        return if (base.codePointCount(0, base.length) > 4 && base.endsWith("s") && !base.endsWith("ss")) {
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
    private val removedWords = LinkedHashSet<String>()
    private val contactNames = LinkedHashMap<String, String>()
    private val ignoredWords = LinkedHashSet<String>()
    private val notRareWords = LinkedHashSet<String>()
    private val repeatExemptWords = LinkedHashSet<String>()
    private val personalTypos = LinkedHashMap<String, String>()
    private val shorthands = LinkedHashMap<String, PersonalShorthandRule>()
    private val preferredForms = LinkedHashMap<String, PreferredFormRule>()
    private val consistencyRules = LinkedHashMap<String, ConsistencyRule>()

    fun snapshot(): PersonalKnowledgeSnapshot = PersonalKnowledgeSnapshot(
        customWords = LinkedHashMap(customWords),
        removedWords = LinkedHashSet(removedWords),
        contactNames = LinkedHashMap(contactNames),
        ignoredWords = LinkedHashSet(ignoredWords),
        notRareWords = LinkedHashSet(notRareWords),
        repeatExemptWords = LinkedHashSet(repeatExemptWords),
        personalTypos = LinkedHashMap(personalTypos),
        shorthands = shorthands.values.toList(),
        preferredForms = preferredForms.values.toList(),
        consistencyRules = consistencyRules.values.toList(),
    )

    fun addCustomWord(word: String): Boolean {
        val display = PersonalKnowledgeNormalizer.normalizePlain(word)
        val key = display.lowercase(Locale.US)
        if (key.isEmpty()) return false
        val prev = customWords.put(key, display)
        return removedWords.remove(key) || prev != display
    }

    fun removeCustomWord(word: String): Boolean {
        val key = PersonalKnowledgeNormalizer.spellingKey(word)
        if (key.isEmpty()) return false
        val saved = customWords.remove(key) != null
        return removedWords.add(key) || saved
    }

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
        shorthands["sn:$key"] = snippetShorthand(key, body, label, isPrivate, pinned, nowMs)
        return true
    }

    fun removeSnippet(trigger: String): Boolean {
        val key = PersonalKnowledgeNormalizer.spellingKey(trigger)
        return shorthands.values.removeAll { PersonalFormIndex.styleNorm(it.trigger) == key }
    }

    private fun snippetShorthand(
        key: String,
        body: String,
        label: String,
        isPrivate: Boolean,
        pinned: Boolean,
        nowMs: Long,
    ) = PersonalShorthandRule(
        id = "sn:$key",
        trigger = key,
        expansion = body,
        activation = PersonalShorthandRule.ACTIVATION_CHIP,
        profiles = PersonalShorthandRule.ALL_PROFILES,
        label = label.trim(),
        isPrivate = isPrivate,
        pinned = pinned,
        updatedAtMs = nowMs,
    )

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
    private val damaged: DamagedDatabaseKeeper,
) : SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION, damaged) {

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private val listeners = OrderedListeners(::snapshot)
    private val _state = MutableStateFlow(PersonalKnowledgeSnapshot())
    val state: StateFlow<PersonalKnowledgeSnapshot> = _state.asStateFlow()
    /** Whether the keyboard has yet to say what cannot be read in the file in use. */
    private val noticeDue = AtomicBoolean()
    private val database = ReplaceableDatabase(damaged, ::readAllLocked)

    init {
        open()
    }

    /** The keyboard starts also when this fails. It then knows no saved words, and says so. */
    private fun open() {
        synchronized(lock) { database.open() }
        if (database.unopened == null) listeners.tell() else noticeDue.set(true)
    }

    /** For each showing of the keyboard: reads what is saved if the storage has refused it so far. */
    fun openIfRefused() {
        if (database.unopened != null) open()
    }

    private fun readAllLocked() {
        migrateLegacySharedPrefsIfNeededLocked()
        _state.value = readSnapshotLocked()
        noticeDue.set(true)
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
                created_at_ms INTEGER NOT NULL,
                source TEXT NOT NULL DEFAULT '$SOURCE_MANUAL'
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
        createStyleTablesV3(db)
        createTypedLanguageTablesV5(db)
    }

    private fun createTypedLanguageTablesV5(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_REMOVED_WORDS (
                word_lower TEXT PRIMARY KEY,
                removed_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_TYPED_COUNTS (
                previous_word TEXT NOT NULL,
                word TEXT NOT NULL,
                uses INTEGER NOT NULL,
                PRIMARY KEY (previous_word, word)
            ) WITHOUT ROWID
            """.trimIndent(),
        )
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
        if (oldVersion < 4) {
            // v3 kept the old snippets table as a mirror that edits made through shorthands never
            // reached, so a snippet made private, renamed or deleted came back from it.
            db.execSQL("DROP TABLE IF EXISTS $TABLE_SNIPPETS")
        }
        if (oldVersion < 5) {
            // Every word saved before imports were told apart counts as the user's own.
            db.execSQL("ALTER TABLE $TABLE_CUSTOM_WORDS ADD COLUMN source TEXT NOT NULL DEFAULT '$SOURCE_MANUAL'")
            createTypedLanguageTablesV5(db)
        }
        if (oldVersion < 6) {
            // The v5 import learned from text typed on the computer, whose recorder logs passwords,
            // and dated its counts instead of numbering them. Its words and counts go; the next
            // import brings back what phone and mail text still vouch for. Saves and removals stay.
            db.delete(TABLE_CUSTOM_WORDS, "source = ?", arrayOf(SOURCE_TYPED))
            db.delete(TABLE_TYPED_COUNTS, null, null)
            db.delete(TABLE_META, "key = ?", arrayOf(META_TYPED_IMPORTED_AT_V5))
        }
    }

    fun snapshot(): PersonalKnowledgeSnapshot = _state.value

    /** What the keyboard has to say, once, about saved words or rules that cannot be read. */
    fun takeNotice(): String? =
        if (noticeDue.getAndSet(false)) unreadableNotice(database.unopened, damaged.generation > 0, snapshot()) else null

    /** Settings' lines about everything here that cannot be read. */
    fun unreadableLines(): List<String> =
        unreadableStatus(DamagedDatabaseKeeper.kept(appContext.getDatabasePath(DB_NAME)), snapshot())

    fun addListener(listener: (PersonalKnowledgeSnapshot) -> Unit) {
        listeners.add(listener)
    }

    fun addCustomWord(word: String): PersonalKnowledgeSnapshot = mutateLocked { db, now ->
        val display = PersonalKnowledgeNormalizer.normalizePlain(word)
        val key = display.lowercase(Locale.US)
        if (key.isEmpty()) return@mutateLocked false
        saveCustomWord(db, key, display, now)
        true
    }

    fun removeCustomWord(word: String): PersonalKnowledgeSnapshot = mutateLocked { db, now ->
        val key = PersonalKnowledgeNormalizer.spellingKey(word)
        if (key.isEmpty()) return@mutateLocked false
        deleteCustomWord(db, key, now)
        true
    }

    /**
     * The computer's edits of the saved words, applied together or not at all: each removal must
     * name a saved word, and each save must be a single word.
     */
    fun editCustomWords(remove: List<String>, save: List<String>): PersonalKnowledgeSnapshot = mutateLocked { db, now ->
        val notWords = save.filterNot(PersonalKnowledgeNormalizer::isSingleWord)
        require(notWords.isEmpty()) { "Not single words, so not saved: $notWords" }
        val removeKeys = remove.map(PersonalKnowledgeNormalizer::spellingKey)
        // The state is this database's under the lock.
        val absent = removeKeys.filter { it !in _state.value.customWords }
        require(absent.isEmpty()) { "Not saved, so not removed: $absent" }
        db.beginTransaction()
        try {
            for (key in removeKeys) deleteCustomWord(db, key, now)
            for (raw in save) {
                val display = PersonalKnowledgeNormalizer.normalizePlain(raw)
                saveCustomWord(db, display.lowercase(Locale.US), display, now)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        remove.isNotEmpty() || save.isNotEmpty()
    }

    /** The user's own save: it outlives every import and takes back an earlier removal. */
    private fun saveCustomWord(db: SQLiteDatabase, key: String, display: String, createdAtMs: Long) {
        val cv = ContentValues().apply {
            put("word_lower", key)
            put("display", display)
            put("created_at_ms", createdAtMs)
            put("source", SOURCE_MANUAL)
        }
        db.insertWithOnConflict(TABLE_CUSTOM_WORDS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        db.delete(TABLE_REMOVED_WORDS, "word_lower = ?", arrayOf(key))
    }

    /**
     * Removes the word and remembers it, so that neither a later import nor text already sent brings it
     * back. The word need not be saved: a deletion can arrive before the import that would add it.
     */
    private fun deleteCustomWord(db: SQLiteDatabase, key: String, now: Long) {
        db.delete(TABLE_CUSTOM_WORDS, "word_lower = ?", arrayOf(key))
        val cv = ContentValues().apply {
            put("word_lower", key)
            put("removed_at_ms", now)
        }
        db.insertWithOnConflict(TABLE_REMOVED_WORDS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /**
     * Replaces the previous import whole: its words (never the user's own saves, nor a word the user
     * removed) and its counts.
     */
    fun replaceTypedLanguage(import: TypedLanguageImport): PersonalKnowledgeSnapshot = mutateLocked { db, now ->
        db.beginTransaction()
        try {
            db.delete(TABLE_CUSTOM_WORDS, "source = ?", arrayOf(SOURCE_TYPED))
            val addWord = db.compileStatement(
                """
                INSERT OR IGNORE INTO $TABLE_CUSTOM_WORDS (word_lower, display, created_at_ms, source)
                SELECT ?1, ?2, ?3, '$SOURCE_TYPED'
                WHERE NOT EXISTS (SELECT 1 FROM $TABLE_REMOVED_WORDS WHERE word_lower = ?1)
                """.trimIndent(),
            )
            for (raw in import.words) {
                val display = PersonalKnowledgeNormalizer.normalizePlain(raw)
                addWord.bindString(1, display.lowercase(Locale.US))
                addWord.bindString(2, display)
                addWord.bindLong(3, now)
                addWord.executeInsert()
            }
            db.delete(TABLE_TYPED_COUNTS, null, null)
            val addCount = db.compileStatement(
                "INSERT INTO $TABLE_TYPED_COUNTS (previous_word, word, uses) VALUES (?1, ?2, ?3)",
            )
            fun count(previous: String, word: String, uses: Int) {
                addCount.bindString(1, previous)
                addCount.bindString(2, word)
                addCount.bindLong(3, uses.toLong())
                addCount.executeInsert()
            }
            for ((word, uses) in import.counts.words) count("", word, uses)
            for ((previous, nexts) in import.counts.pairs) for ((word, uses) in nexts) count(previous, word, uses)
            val meta = ContentValues().apply {
                put("key", META_TYPED_REVISION)
                put("value", (readTypedRevisionLocked(db) + 1).toString())
            }
            db.insertWithOnConflict(TABLE_META, null, meta, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        true
    }

    private fun readTypedRevisionLocked(db: SQLiteDatabase): Long = db.rawQuery(
        "SELECT value FROM $TABLE_META WHERE key = ?",
        arrayOf(META_TYPED_REVISION),
    ).use { c -> if (c.moveToFirst()) c.getString(0).toLong() else 0L }

    private fun readTypedCountsLocked(db: SQLiteDatabase): TypedCounts {
        val words = HashMap<String, Int>()
        val pairs = HashMap<String, HashMap<String, Int>>()
        db.rawQuery("SELECT previous_word, word, uses FROM $TABLE_TYPED_COUNTS", null).use { c ->
            while (c.moveToNext()) {
                val previous = c.getString(0)
                val target = if (previous.isEmpty()) words else pairs.getOrPut(previous) { HashMap() }
                target[c.getString(1)] = c.getInt(2)
            }
        }
        return TypedCounts(words, pairs)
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
        val existingCreated = db.rawQuery(
            "SELECT created_at_ms FROM $TABLE_SHORTHANDS WHERE id = ?",
            arrayOf("sn:$key"),
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else now }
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
        db.delete(TABLE_SHORTHANDS, "trigger_norm = ?", arrayOf(key)) > 0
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
                        deleteCustomWord(db, key, now)
                    } else {
                        saveCustomWord(db, key, disp, cw.updatedAtMs.takeIf { it > 0L } ?: now)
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
            val file = damaged.generation
            // A new file holds something else than the damaged one, whatever the block did in it.
            changed = database.work {
                block(writableDatabase, now).also { if (it) _state.value = readSnapshotLocked() }
            } || damaged.generation != file
            snap = _state.value
        }
        if (changed) {
            listeners.tell()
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
        // The preferences keep every list as it is.
        val unreadable = ArrayList<String>()

        fun readLegacyList(k: String, name: String): List<String> {
            val raw = prefs.getString(k, null) ?: return emptyList()
            return json.decodeOrNull<List<String>>(raw) ?: emptyList<String>().also { unreadable.add(name) }
        }

        fun readLegacyMap(k: String, name: String): Map<String, String> {
            val raw = prefs.getString(k, null) ?: return emptyMap()
            return json.decodeOrNull<Map<String, String>>(raw) ?: emptyMap<String, String>().also { unreadable.add(name) }
        }

        db.beginTransaction()
        try {
            for (w in readLegacyList(baseKey, "own words")) {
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
            for (w in readLegacyList("$baseKey:ignored", "ignored words")) {
                val key = PersonalKnowledgeNormalizer.spellingKey(w)
                if (key.isNotEmpty()) {
                    val cv = ContentValues().apply {
                        put("word_lower", key)
                        put("created_at_ms", now)
                    }
                    db.insertWithOnConflict(TABLE_IGNORED_WORDS, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            for (w in readLegacyList("$baseKey:notrare", "words marked not rare")) {
                val key = PersonalKnowledgeNormalizer.pluralKey(w)
                if (key.isNotEmpty()) {
                    val cv = ContentValues().apply {
                        put("plural_key", key)
                        put("created_at_ms", now)
                    }
                    db.insertWithOnConflict(TABLE_NOT_RARE_WORDS, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            for (w in readLegacyList("$baseKey:repeat_exempt", "words that may repeat")) {
                val key = PersonalKnowledgeNormalizer.pluralKey(w)
                if (key.isNotEmpty()) {
                    val cv = ContentValues().apply {
                        put("plural_key", key)
                        put("created_at_ms", now)
                    }
                    db.insertWithOnConflict(TABLE_REPEAT_EXEMPT_WORDS, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            for ((k, v) in readLegacyMap("$baseKey:personal_typos", "personal typos")) {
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
            if (unreadable.isNotEmpty()) {
                val unreadableCv = ContentValues().apply {
                    put("key", META_UNREADABLE_OLD_LISTS)
                    put("value", unreadable.joinToString("\n"))
                }
                db.insertWithOnConflict(TABLE_META, null, unreadableCv, SQLiteDatabase.CONFLICT_REPLACE)
            }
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
        val removed = LinkedHashSet<String>()
        db.rawQuery("SELECT word_lower FROM $TABLE_REMOVED_WORDS ORDER BY word_lower ASC", null).use { c ->
            while (c.moveToNext()) removed.add(c.getString(0))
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
        val unreadableRules = LinkedHashMap<String, String>()
        db.rawQuery(
            "SELECT id, name, forms_json, preferred_form, mode, profiles_csv, updated_at_ms, deleted_at_ms FROM $TABLE_STYLE_CONSISTENCY WHERE deleted_at_ms IS NULL ORDER BY name ASC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val forms = json.decodeOrNull<List<String>>(c.getString(2))
                if (forms == null) {
                    unreadableRules[c.getString(0)] = c.getString(1)
                    continue
                }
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
        val unreadableOldLists = db.rawQuery(
            "SELECT value FROM $TABLE_META WHERE key = ?",
            arrayOf(META_UNREADABLE_OLD_LISTS),
        ).use { c -> if (c.moveToFirst()) c.getString(0).split("\n") else emptyList() }
        val typedRevision = readTypedRevisionLocked(db)
        // Only an import changes the counts, and it changes their revision.
        val previous = _state.value
        val typedCounts = if (previous.typedLanguageRevision == typedRevision) {
            previous.typedCounts
        } else {
            readTypedCountsLocked(db)
        }
        return PersonalKnowledgeSnapshot(
            customWords = custom,
            removedWords = removed,
            contactNames = contacts,
            ignoredWords = ignored,
            notRareWords = notRare,
            repeatExemptWords = repeatExempt,
            personalTypos = typos,
            shorthands = shorthands,
            preferredForms = preferredForms,
            consistencyRules = consistencyRules,
            unreadableRules = unreadableRules,
            unreadableOldLists = unreadableOldLists,
            typedLanguageRevision = typedRevision,
            typedCounts = typedCounts,
        )
    }

    companion object {
        const val DB_NAME = "mcphee_personal_knowledge.db"
        private const val DB_VERSION = 6
        private const val LEGACY_PREFS_NAME = "mcphee_local_storage"
        private const val META_MIGRATED_PREFS = "migrated_from_prefs"
        private const val META_UNREADABLE_OLD_LISTS = "unreadable_old_lists"
        private const val META_TYPED_REVISION = "typed_language_revision"
        private const val META_TYPED_IMPORTED_AT_V5 = "typed_language_imported_at_ms"
        private const val SOURCE_MANUAL = "manual"
        private const val SOURCE_TYPED = "typed"

        private const val TABLE_META = "store_meta"
        private const val TABLE_CUSTOM_WORDS = "custom_words"
        private const val TABLE_REMOVED_WORDS = "removed_words"
        private const val TABLE_TYPED_COUNTS = "typed_counts"
        private const val TABLE_CONTACT_NAMES = "contact_names"
        private const val TABLE_IGNORED_WORDS = "ignored_words"
        private const val TABLE_NOT_RARE_WORDS = "not_rare_words"
        private const val TABLE_REPEAT_EXEMPT_WORDS = "repeat_exempt_words"
        private const val TABLE_PERSONAL_TYPOS = "personal_typos"
        /** Dropped in v4; read only by the v3 upgrade that copies it into [TABLE_SHORTHANDS]. */
        private const val TABLE_SNIPPETS = "snippets"
        private const val TABLE_SHORTHANDS = "shorthands"
        private const val TABLE_STYLE_PREFERENCES = "style_preferences"
        private const val TABLE_STYLE_CONSISTENCY = "style_consistency"

        @Volatile
        private var instance: PersonalKnowledgeStore? = null

        fun getInstance(context: Context): PersonalKnowledgeStore {
            return instance ?: synchronized(this) {
                instance ?: PersonalKnowledgeStore(
                    context.applicationContext,
                    DamagedDatabaseKeeper(System::currentTimeMillis),
                ).also { instance = it }
            }
        }
    }
}
