package com.fuseki.mcpheekeyboard.writing

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.fuseki.mcpheekeyboard.telemetry.DamagedDatabaseKeeper
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A single archived piece of Ernest's writing stored locally when opt-in archiving is enabled. */
data class WritingArchiveEntry(
    val id: Long,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val source: String, // "writer" | "ime"
    val appPackage: String?,
    val title: String,
    val body: String,
    val wordCount: Int,
    val charCount: Int,
    val contentSha256: String,
    val isPinned: Boolean = false,
)

/** Pure-Kotlin deterministic helpers for title extraction, deduplication, filtering, and Markdown export. */
object WritingArchiveHelper {

    private val WHITESPACE_RE = Regex("\\s+")

    fun countWords(text: String): Int {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0
        return trimmed.split(WHITESPACE_RE).count { it.isNotEmpty() }
    }

    fun deriveTitle(text: String, maxChars: Int = 56): String {
        val firstNonBlank = text.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        if (firstNonBlank.isEmpty()) return "Untitled"
        return if (firstNonBlank.length <= maxChars) {
            firstNonBlank
        } else {
            firstNonBlank.take(maxChars - 1).trimEnd() + "\u2026"
        }
    }

    fun contentSha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(text.trim().toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(HEX_CHARS[(b.toInt() ushr 4) and 0xF])
            sb.append(HEX_CHARS[b.toInt() and 0xF])
        }
        return sb.toString()
    }

    /**
     * Filters out one-word search queries or accidental taps when auto-archiving from normal IME
     * sessions (full-screen Writer explicit saves bypass this minimum).
     */
    fun shouldArchiveImeText(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        return countWords(trimmed) >= 2 || trimmed.length >= 12
    }

    /** What the archive holds: [entries] is null when it cannot be read, [shown] how many of them a list has. */
    fun statusText(autoArchive: Boolean, entries: Long?, shown: Int? = null): String = listOfNotNull(
        if (autoArchive) "Auto-archive ON" else "Auto-archive OFF",
        when (entries) {
            null -> "saved entries cannot be read"
            1L -> "1 saved entry"
            else -> "$entries saved entries"
        },
        shown?.takeIf { it.toLong() != entries }?.let { "$it shown" },
    ).joinToString(" \u00b7 ")

    /** Formats archived entries into clean, portable Markdown suitable for local digital storage. */
    fun exportMarkdown(entries: List<WritingArchiveEntry>): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val sb = StringBuilder(entries.size * 256 + 128)
        sb.append("# McPhee Writing Archive\n\n")
        sb.append("Entries: ").append(entries.size).append("\n\n")
        for (e in entries) {
            val stamp = fmt.format(Date(e.updatedAtMs))
            val pinMark = if (e.isPinned) " [pinned]" else ""
            val appPart = e.appPackage?.substringAfterLast('.')?.takeIf { it.isNotBlank() }
                ?.let { " · $it" }.orEmpty()
            sb.append("---\n\n")
            sb.append("## ").append(e.title).append(pinMark).append("\n")
            sb.append("_").append(stamp).append(" · ").append(e.source)
                .append(appPart).append(" · ").append(e.wordCount).append(" words_\n\n")
            sb.append(e.body.trim()).append("\n\n")
        }
        return sb.toString()
    }

    private const val HEX_CHARS = "0123456789abcdef"
}

/**
 * Durable Layer-B local SQLite store (`mcphee_writing_archive.db`) for Ernest's opt-in personal
 * writing archive. Strictly decoupled from diagnostic telemetry (`mcphee_telemetry.db`) so clearing
 * telemetry never deletes archived writing, and never populated unless `PrefsStore.writingArchiveEnabled`
 * is explicitly turned ON (or Ernest taps Save in the Writer).
 */
class WritingArchiveStore private constructor(
    context: Context,
    damaged: DamagedDatabaseKeeper,
) : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION, damaged) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_ENTRIES (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL,
                source TEXT NOT NULL,
                app_package TEXT,
                title TEXT NOT NULL,
                body TEXT NOT NULL,
                word_count INTEGER NOT NULL,
                char_count INTEGER NOT NULL,
                content_sha256 TEXT NOT NULL,
                is_pinned INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_writing_pin_updated ON $TABLE_ENTRIES(is_pinned DESC, updated_at_ms DESC)")
        db.execSQL("CREATE INDEX idx_writing_sha ON $TABLE_ENTRIES(content_sha256)")
        addDraftKey(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) addDraftKey(db)
    }

    /** v2: the Writer draft a row was saved for, so a recreated Writer finds its draft's row. */
    private fun addDraftKey(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE $TABLE_ENTRIES ADD COLUMN draft_key TEXT")
        db.execSQL("CREATE UNIQUE INDEX idx_writing_draft_key ON $TABLE_ENTRIES(draft_key)")
    }

    /**
     * Creates or updates the entry of the Writer draft [draftKey], returning its row ID. The row is
     * [existingId] while it exists, else the row this draft saved before (a save that finished
     * after Writer was recreated without its id), else a new row.
     */
    @Synchronized
    fun saveOrUpdateDraft(
        existingId: Long?,
        draftKey: String,
        body: String,
        source: String = "writer",
        appPackage: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return existingId ?: -1L
        val sha = WritingArchiveHelper.contentSha256(trimmed)
        val title = WritingArchiveHelper.deriveTitle(trimmed)
        val words = WritingArchiveHelper.countWords(trimmed)
        val db = writableDatabase
        val update = ContentValues().apply {
            put("updated_at_ms", nowMs)
            put("title", title)
            put("body", trimmed)
            put("word_count", words)
            put("char_count", trimmed.length)
            put("content_sha256", sha)
        }
        val updatedId = existingId?.takeIf { it > 0L && updateRow(db, it, update) }
            ?: rowOfDraft(db, draftKey)?.takeIf { updateRow(db, it, update) }
        if (updatedId != null) return updatedId

        return insertEntry(db, trimmed, source, appPackage, nowMs, draftKey)
    }

    /** A new row; [draftKey] is null for text that is not a Writer draft. */
    private fun insertEntry(
        db: SQLiteDatabase,
        trimmed: String,
        source: String,
        appPackage: String?,
        nowMs: Long,
        draftKey: String?,
    ): Long {
        val values = ContentValues().apply {
            put("created_at_ms", nowMs)
            put("updated_at_ms", nowMs)
            put("source", source)
            if (appPackage != null) put("app_package", appPackage)
            put("title", WritingArchiveHelper.deriveTitle(trimmed))
            put("body", trimmed)
            put("word_count", WritingArchiveHelper.countWords(trimmed))
            put("char_count", trimmed.length)
            put("content_sha256", WritingArchiveHelper.contentSha256(trimmed))
            put("is_pinned", 0)
            if (draftKey != null) put("draft_key", draftKey)
        }
        return db.insertOrThrow(TABLE_ENTRIES, null, values)
    }

    private fun updateRow(db: SQLiteDatabase, id: Long, values: ContentValues): Boolean =
        db.update(TABLE_ENTRIES, values, "id = ?", arrayOf(id.toString())) > 0

    private fun rowOfDraft(db: SQLiteDatabase, draftKey: String): Long? =
        db.rawQuery("SELECT id FROM $TABLE_ENTRIES WHERE draft_key = ?", arrayOf(draftKey)).use { c ->
            if (c.moveToFirst()) c.getLong(0) else null
        }

    /**
     * Archives completed IME prose when opt-in archiving is enabled, deduplicating against the most
     * recent matching SHA-256 entry so switching focus never spams duplicates.
     */
    @Synchronized
    fun archiveImeTextIfNew(
        text: String,
        appPackage: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): Long? {
        val trimmed = text.trim()
        if (!WritingArchiveHelper.shouldArchiveImeText(trimmed)) return null
        val sha = WritingArchiveHelper.contentSha256(trimmed)
        val db = writableDatabase
        db.rawQuery(
            "SELECT id FROM $TABLE_ENTRIES WHERE content_sha256 = ? ORDER BY updated_at_ms DESC LIMIT 1",
            arrayOf(sha),
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val id = cursor.getLong(0)
                val touch = ContentValues().apply { put("updated_at_ms", nowMs) }
                db.update(TABLE_ENTRIES, touch, "id = ?", arrayOf(id.toString()))
                return id
            }
        }
        return insertEntry(db, trimmed, source = "ime", appPackage = appPackage, nowMs = nowMs, draftKey = null)
    }

    @Synchronized
    fun listEntries(query: String = "", limit: Int = 200): List<WritingArchiveEntry> {
        val db = readableDatabase
        val q = query.trim()
        val cursor = if (q.isEmpty()) {
            db.rawQuery(
                """
                SELECT id, created_at_ms, updated_at_ms, source, app_package, title, body,
                       word_count, char_count, content_sha256, is_pinned
                FROM $TABLE_ENTRIES
                ORDER BY is_pinned DESC, updated_at_ms DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(limit.toString()),
            )
        } else {
            val like = "%$q%"
            db.rawQuery(
                """
                SELECT id, created_at_ms, updated_at_ms, source, app_package, title, body,
                       word_count, char_count, content_sha256, is_pinned
                FROM $TABLE_ENTRIES
                WHERE title LIKE ? OR body LIKE ? OR COALESCE(app_package, '') LIKE ?
                ORDER BY is_pinned DESC, updated_at_ms DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(like, like, like, limit.toString()),
            )
        }
        val out = ArrayList<WritingArchiveEntry>()
        cursor.use { c ->
            while (c.moveToNext()) {
                out.add(
                    WritingArchiveEntry(
                        id = c.getLong(0),
                        createdAtMs = c.getLong(1),
                        updatedAtMs = c.getLong(2),
                        source = c.getString(3) ?: "writer",
                        appPackage = c.getString(4),
                        title = c.getString(5) ?: "Untitled",
                        body = c.getString(6) ?: "",
                        wordCount = c.getInt(7),
                        charCount = c.getInt(8),
                        contentSha256 = c.getString(9) ?: "",
                        isPinned = c.getInt(10) != 0,
                    ),
                )
            }
        }
        return out
    }

    @Synchronized
    fun togglePinned(id: Long): Boolean {
        val db = writableDatabase
        var nextPin = false
        db.rawQuery("SELECT is_pinned FROM $TABLE_ENTRIES WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) {
                nextPin = c.getInt(0) == 0
            } else {
                return false
            }
        }
        val v = ContentValues().apply { put("is_pinned", if (nextPin) 1 else 0) }
        db.update(TABLE_ENTRIES, v, "id = ?", arrayOf(id.toString()))
        return nextPin
    }

    @Synchronized
    fun deleteEntry(id: Long) {
        writableDatabase.delete(TABLE_ENTRIES, "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun countEntries(): Long = DatabaseUtils.queryNumEntries(readableDatabase, TABLE_ENTRIES)

    companion object {
        const val DB_NAME = "mcphee_writing_archive.db"
        const val DB_VERSION = 2
        private const val TABLE_ENTRIES = "writing_entries"

        @Volatile
        private var instance: WritingArchiveStore? = null

        fun getInstance(context: Context): WritingArchiveStore =
            instance ?: synchronized(this) {
                instance ?: WritingArchiveStore(
                    context.applicationContext,
                    DamagedDatabaseKeeper(System::currentTimeMillis),
                ).also { instance = it }
            }
    }
}
