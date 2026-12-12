package com.fuseki.mcpheekeyboard.clipboard

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Persistent SQLite store for clipboard history (no Room/KSP annotation processor needed). */
class ClipboardStore(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_CLIPS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                content TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                category TEXT NOT NULL,
                is_pinned INTEGER NOT NULL DEFAULT 0,
                source_app TEXT
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_clips_pin_ts ON $TABLE_CLIPS(is_pinned DESC, timestamp DESC)")
        db.execSQL("CREATE INDEX idx_clips_content ON $TABLE_CLIPS(content)")
        createPhrasesTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createPhrasesTable(db)
        }
    }

    private fun createPhrasesTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PHRASES (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                shortcut TEXT NOT NULL DEFAULT '',
                body TEXT NOT NULL,
                is_pinned INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_phrases_pin_ts ON $TABLE_PHRASES(is_pinned DESC, updated_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_phrases_shortcut ON $TABLE_PHRASES(shortcut)")
    }

    @Synchronized
    fun saveOrBump(
        content: String,
        sourceApp: String?,
        maxUnpinned: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val existingId = findIdByContent(db, content)
            val id = if (existingId != null) {
                val values = ContentValues().apply {
                    put("timestamp", nowMs)
                    if (sourceApp != null) put("source_app", sourceApp)
                }
                db.update(TABLE_CLIPS, values, "id = ?", arrayOf(existingId.toString()))
                existingId
            } else {
                val values = ContentValues().apply {
                    put("content", content)
                    put("timestamp", nowMs)
                    put("category", ClipItem.detectCategory(content))
                    put("is_pinned", 0)
                    put("source_app", sourceApp)
                }
                val inserted = db.insert(TABLE_CLIPS, null, values)
                if (maxUnpinned > 0) {
                    pruneUnpinned(db, maxUnpinned)
                }
                inserted
            }
            db.setTransactionSuccessful()
            return id
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun getRecent(limit: Int): List<ClipItem> {
        val db = readableDatabase
        return db.query(
            TABLE_CLIPS,
            COLUMNS,
            null,
            null,
            null,
            null,
            "is_pinned DESC, timestamp DESC",
            limit.coerceAtLeast(1).toString(),
        ).use(::readAll)
    }

    @Synchronized
    fun getAll(): List<ClipItem> {
        val db = readableDatabase
        return db.query(
            TABLE_CLIPS,
            COLUMNS,
            null,
            null,
            null,
            null,
            "is_pinned DESC, timestamp DESC",
        ).use(::readAll)
    }

    @Synchronized
    fun search(query: String): List<ClipItem> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return getAll()
        val db = readableDatabase
        val escaped = trimmed.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return db.query(
            TABLE_CLIPS,
            COLUMNS,
            "content LIKE ? ESCAPE '\\'",
            arrayOf("%$escaped%"),
            null,
            null,
            "is_pinned DESC, timestamp DESC",
        ).use(::readAll)
    }

    @Synchronized
    fun getLastClip(): ClipItem? {
        val db = readableDatabase
        return db.query(
            TABLE_CLIPS,
            COLUMNS,
            null,
            null,
            null,
            null,
            "timestamp DESC",
            "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) readRow(cursor) else null
        }
    }

    @Synchronized
    fun togglePin(id: Long): Boolean {
        val db = writableDatabase
        val current = db.query(
            TABLE_CLIPS,
            arrayOf("is_pinned"),
            "id = ?",
            arrayOf(id.toString()),
            null,
            null,
            null,
        ).use { c -> if (c.moveToFirst()) c.getInt(0) != 0 else null } ?: return false

        val next = !current
        val values = ContentValues().apply {
            put("is_pinned", if (next) 1 else 0)
        }
        db.update(TABLE_CLIPS, values, "id = ?", arrayOf(id.toString()))
        return next
    }

    @Synchronized
    fun deleteById(id: Long) {
        writableDatabase.delete(TABLE_CLIPS, "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun clearUnpinned(): Int {
        return writableDatabase.delete(TABLE_CLIPS, "is_pinned = 0", null)
    }

    private fun findIdByContent(db: SQLiteDatabase, content: String): Long? {
        return db.query(
            TABLE_CLIPS,
            arrayOf("id"),
            "content = ?",
            arrayOf(content),
            null,
            null,
            null,
            "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else null
        }
    }

    private fun pruneUnpinned(db: SQLiteDatabase, maxUnpinned: Int) {
        val keep = maxUnpinned.coerceAtLeast(1)
        db.execSQL(
            """
            DELETE FROM $TABLE_CLIPS
            WHERE is_pinned = 0 AND id NOT IN (
                SELECT id FROM $TABLE_CLIPS
                WHERE is_pinned = 0
                ORDER BY timestamp DESC
                LIMIT ?
            )
            """.trimIndent(),
            arrayOf(keep),
        )
    }

    private fun readAll(cursor: Cursor): List<ClipItem> {
        val result = ArrayList<ClipItem>(cursor.count)
        while (cursor.moveToNext()) {
            result.add(readRow(cursor))
        }
        return result
    }

    private fun readRow(cursor: Cursor): ClipItem {
        return ClipItem(
            id = cursor.getLong(0),
            content = cursor.getString(1),
            timestamp = cursor.getLong(2),
            category = cursor.getString(3),
            isPinned = cursor.getInt(4) != 0,
            sourceApp = if (cursor.isNull(5)) null else cursor.getString(5),
        )
    }

    @Synchronized
    fun savePhrase(
        shortcut: String,
        body: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val normShortcut = shortcut.trim().lowercase()
        val trimmedBody = body.trim()
        if (trimmedBody.isEmpty()) return -1L
        val db = writableDatabase
        val existingId = db.query(
            TABLE_PHRASES,
            arrayOf("id"),
            if (normShortcut.isNotEmpty()) "shortcut = ? OR body = ?" else "body = ?",
            if (normShortcut.isNotEmpty()) arrayOf(normShortcut, trimmedBody) else arrayOf(trimmedBody),
            null,
            null,
            null,
            "1",
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

        val values = ContentValues().apply {
            put("shortcut", normShortcut)
            put("body", trimmedBody)
            put("updated_at", nowMs)
        }
        return if (existingId != null) {
            db.update(TABLE_PHRASES, values, "id = ?", arrayOf(existingId.toString()))
            existingId
        } else {
            values.put("is_pinned", 0)
            db.insert(TABLE_PHRASES, null, values)
        }
    }

    @Synchronized
    fun getAllPhrases(): List<PhraseItem> {
        val db = readableDatabase
        return db.query(
            TABLE_PHRASES,
            PHRASE_COLUMNS,
            null,
            null,
            null,
            null,
            "is_pinned DESC, updated_at DESC",
        ).use { cursor ->
            val out = ArrayList<PhraseItem>(cursor.count)
            while (cursor.moveToNext()) {
                out.add(
                    PhraseItem(
                        id = cursor.getLong(0),
                        shortcut = cursor.getString(1).orEmpty(),
                        body = cursor.getString(2),
                        isPinned = cursor.getInt(3) != 0,
                        updatedAtMs = cursor.getLong(4),
                    ),
                )
            }
            out
        }
    }

    @Synchronized
    fun togglePhrasePin(id: Long): Boolean {
        val db = writableDatabase
        val current = db.query(
            TABLE_PHRASES,
            arrayOf("is_pinned"),
            "id = ?",
            arrayOf(id.toString()),
            null,
            null,
            null,
        ).use { c -> if (c.moveToFirst()) c.getInt(0) != 0 else null } ?: return false
        val next = !current
        db.update(
            TABLE_PHRASES,
            ContentValues().apply { put("is_pinned", if (next) 1 else 0) },
            "id = ?",
            arrayOf(id.toString()),
        )
        return next
    }

    @Synchronized
    fun deletePhrase(id: Long) {
        writableDatabase.delete(TABLE_PHRASES, "id = ?", arrayOf(id.toString()))
    }

    companion object {
        private const val DB_NAME = "mcphee_keyboard_clips.db"
        private const val DB_VERSION = 2
        private const val TABLE_CLIPS = "clip_items"
        private const val TABLE_PHRASES = "personal_phrases"
        private val COLUMNS = arrayOf("id", "content", "timestamp", "category", "is_pinned", "source_app")
        private val PHRASE_COLUMNS = arrayOf("id", "shortcut", "body", "is_pinned", "updated_at")
    }
}
