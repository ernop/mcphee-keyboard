package com.fuseki.mcpheekeyboard.writing

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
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
) : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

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
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Initial v1 schema.
    }

    /** Creates or updates a Writer draft entry, returning its persistent row ID. */
    @Synchronized
    fun saveOrUpdateDraft(
        existingId: Long?,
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

        if (existingId != null && existingId > 0L) {
            val values = ContentValues().apply {
                put("updated_at_ms", nowMs)
                put("title", title)
                put("body", trimmed)
                put("word_count", words)
                put("char_count", trimmed.length)
                put("content_sha256", sha)
            }
            val updated = db.update(TABLE_ENTRIES, values, "id = ?", arrayOf(existingId.toString()))
            if (updated > 0) return existingId
        }

        val values = ContentValues().apply {
            put("created_at_ms", nowMs)
            put("updated_at_ms", nowMs)
            put("source", source)
            if (appPackage != null) put("app_package", appPackage)
            put("title", title)
            put("body", trimmed)
            put("word_count", words)
            put("char_count", trimmed.length)
            put("content_sha256", sha)
            put("is_pinned", 0)
        }
        return db.insertOrThrow(TABLE_ENTRIES, null, values)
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
        return saveOrUpdateDraft(
            existingId = null,
            body = trimmed,
            source = "ime",
            appPackage = appPackage,
            nowMs = nowMs,
        )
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
        const val DB_VERSION = 1
        private const val TABLE_ENTRIES = "writing_entries"

        @Volatile
        private var instance: WritingArchiveStore? = null

        fun getInstance(context: Context): WritingArchiveStore =
            instance ?: synchronized(this) {
                instance ?: WritingArchiveStore(context.applicationContext).also { instance = it }
            }
    }
}
