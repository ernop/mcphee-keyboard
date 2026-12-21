package com.fuseki.mcpheekeyboard.knowledge

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.fuseki.mcpheekeyboard.mcphee.McPheeEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.text.Normalizer
import java.util.Locale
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
    val snippets: Map<String, PersonalSnippet> = emptyMap(), // trigger_lower -> snippet
) {
    val customWordKeys: Set<String> get() = customWords.keys
    val contactNameKeys: Set<String> get() = contactNames.keys

    /**
     * Returns explicit snippet matches whose trigger starts with [prefix] (case-insensitive,
     * minimum length 2). Private snippets are excluded whenever [allowPrivate] is false.
     */
    fun matchSnippets(
        prefix: String,
        allowPrivate: Boolean,
        limit: Int = 3,
    ): List<PersonalSnippet> {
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

    fun snapshot(): PersonalKnowledgeSnapshot = PersonalKnowledgeSnapshot(
        customWords = LinkedHashMap(customWords),
        contactNames = LinkedHashMap(contactNames),
        ignoredWords = LinkedHashSet(ignoredWords),
        notRareWords = LinkedHashSet(notRareWords),
        repeatExemptWords = LinkedHashSet(repeatExemptWords),
        personalTypos = LinkedHashMap(personalTypos),
        snippets = LinkedHashMap(snippets),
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

    fun removeSnippet(trigger: String): Boolean =
        snippets.remove(PersonalKnowledgeNormalizer.spellingKey(trigger)) != null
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
        true
    }

    fun removeSnippet(trigger: String): PersonalKnowledgeSnapshot = mutateLocked { db, _ ->
        val key = PersonalKnowledgeNormalizer.spellingKey(trigger)
        key.isNotEmpty() && db.delete(TABLE_SNIPPETS, "trigger_lower = ?", arrayOf(key)) > 0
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
        return PersonalKnowledgeSnapshot(
            customWords = custom,
            contactNames = contacts,
            ignoredWords = ignored,
            notRareWords = notRare,
            repeatExemptWords = repeatExempt,
            personalTypos = typos,
            snippets = snippets,
        )
    }

    companion object {
        const val DB_NAME = "mcphee_personal_knowledge.db"
        private const val DB_VERSION = 2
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

        @Volatile
        private var instance: PersonalKnowledgeStore? = null

        fun getInstance(context: Context): PersonalKnowledgeStore {
            return instance ?: synchronized(this) {
                instance ?: PersonalKnowledgeStore(context.applicationContext).also { instance = it }
            }
        }
    }
}
