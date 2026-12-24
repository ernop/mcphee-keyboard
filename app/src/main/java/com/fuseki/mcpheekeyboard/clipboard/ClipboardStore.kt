package com.fuseki.mcpheekeyboard.clipboard

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.fuseki.mcpheekeyboard.telemetry.DamagedDatabaseKeeper

/** Persistent SQLite store for clipboard history (no Room/KSP annotation processor needed). */
class ClipboardStore private constructor(context: Context, private val damaged: DamagedDatabaseKeeper) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION, damaged) {

    constructor(context: Context) : this(context, DamagedDatabaseKeeper(System::currentTimeMillis))

    /** Whether the file was found damaged and set aside, so that clips and phrases begin anew. */
    val replaced: Boolean get() = damaged.generation > 0

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_CLIPS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                content TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                category TEXT NOT NULL,
                is_pinned INTEGER NOT NULL DEFAULT 0,
                source_app TEXT,
                image_path TEXT,
                mime_type TEXT,
                image_width INTEGER NOT NULL DEFAULT 0,
                image_height INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_clips_pin_ts ON $TABLE_CLIPS(is_pinned DESC, timestamp DESC)")
        db.execSQL("CREATE INDEX idx_clips_content ON $TABLE_CLIPS(content)")
        db.execSQL("CREATE INDEX idx_clips_image_path ON $TABLE_CLIPS(image_path)")
        createPhrasesTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createPhrasesTable(db)
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE $TABLE_CLIPS ADD COLUMN image_path TEXT")
            db.execSQL("ALTER TABLE $TABLE_CLIPS ADD COLUMN mime_type TEXT")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_clips_image_path ON $TABLE_CLIPS(image_path)")
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE $TABLE_CLIPS ADD COLUMN image_width INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE $TABLE_CLIPS ADD COLUMN image_height INTEGER NOT NULL DEFAULT 0")
            // Purge ephemeral browser blob: URLs once at the store border so UI views never filter them.
            db.delete(TABLE_CLIPS, "lower(trim(content)) LIKE 'blob:%'", null)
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
                val inserted = db.insertOrThrow(TABLE_CLIPS, null, values)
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
    fun saveOrBumpImage(
        imagePath: String,
        mimeType: String,
        imageWidth: Int,
        imageHeight: Int,
        sourceApp: String?,
        maxUnpinnedImages: Int = 30,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<ClipItem, List<String>> {
        val db = writableDatabase
        val evictedPaths = ArrayList<String>()
        db.beginTransaction()
        try {
            val existingId = db.query(
                TABLE_CLIPS,
                arrayOf("id"),
                "image_path = ?",
                arrayOf(imagePath),
                null,
                null,
                null,
                "1",
            ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

            val id = if (existingId != null) {
                val values = ContentValues().apply {
                    put("content", "")
                    put("timestamp", nowMs)
                    put("mime_type", mimeType)
                    put("image_width", imageWidth)
                    put("image_height", imageHeight)
                    if (sourceApp != null) put("source_app", sourceApp)
                }
                db.update(TABLE_CLIPS, values, "id = ?", arrayOf(existingId.toString()))
                existingId
            } else {
                val values = ContentValues().apply {
                    put("content", "")
                    put("timestamp", nowMs)
                    put("category", ClipItem.CATEGORY_IMAGE)
                    put("is_pinned", 0)
                    put("source_app", sourceApp)
                    put("image_path", imagePath)
                    put("mime_type", mimeType)
                    put("image_width", imageWidth)
                    put("image_height", imageHeight)
                }
                val inserted = db.insertOrThrow(TABLE_CLIPS, null, values)
                if (maxUnpinnedImages > 0) {
                    evictedPaths.addAll(pruneUnpinnedImages(db, maxUnpinnedImages))
                }
                inserted
            }
            val saved = db.query(
                TABLE_CLIPS,
                COLUMNS,
                "id = ?",
                arrayOf(id.toString()),
                null,
                null,
                null,
                "1",
            ).use { c ->
                if (c.moveToFirst()) readRow(c) else ClipItem(
                    id = id,
                    content = "",
                    timestamp = nowMs,
                    category = ClipItem.CATEGORY_IMAGE,
                    isPinned = false,
                    sourceApp = sourceApp,
                    imagePath = imagePath,
                    mimeType = mimeType,
                    kind = ClipKind.IMAGE,
                    imageWidth = imageWidth,
                    imageHeight = imageHeight,
                )
            }
            db.setTransactionSuccessful()
            return saved to evictedPaths
        } finally {
            db.endTransaction()
        }
    }

    private fun pruneUnpinnedImages(db: SQLiteDatabase, maxUnpinnedImages: Int): List<String> {
        val keep = maxUnpinnedImages.coerceAtLeast(1)
        val toDelete = ArrayList<Pair<Long, String>>()
        db.rawQuery(
            """
            SELECT id, image_path FROM $TABLE_CLIPS
            WHERE category = ? AND is_pinned = 0 AND id NOT IN (
                SELECT id FROM $TABLE_CLIPS
                WHERE category = ? AND is_pinned = 0
                ORDER BY timestamp DESC
                LIMIT ?
            )
            """.trimIndent(),
            arrayOf(ClipItem.CATEGORY_IMAGE, ClipItem.CATEGORY_IMAGE, keep.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val path = if (c.isNull(1)) "" else c.getString(1)
                toDelete.add(c.getLong(0) to path)
            }
        }
        val evicted = ArrayList<String>()
        for ((id, path) in toDelete) {
            db.delete(TABLE_CLIPS, "id = ?", arrayOf(id.toString()))
            if (path.isNotBlank()) evicted.add(path)
        }
        return evicted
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
    fun deleteById(id: Long): String? {
        val db = writableDatabase
        val imagePath = db.query(
            TABLE_CLIPS,
            arrayOf("image_path"),
            "id = ?",
            arrayOf(id.toString()),
            null,
            null,
            null,
            "1",
        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
        db.delete(TABLE_CLIPS, "id = ?", arrayOf(id.toString()))
        return imagePath
    }

    @Synchronized
    fun clearUnpinned(): List<String> {
        val db = writableDatabase
        val imagePaths = ArrayList<String>()
        db.query(
            TABLE_CLIPS,
            arrayOf("image_path"),
            "is_pinned = 0 AND image_path IS NOT NULL",
            null,
            null,
            null,
            null,
        ).use { c ->
            while (c.moveToNext()) {
                if (!c.isNull(0)) imagePaths.add(c.getString(0))
            }
        }
        db.delete(TABLE_CLIPS, "is_pinned = 0", null)
        return imagePaths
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
        val cat = cursor.getString(3)
        val imgPath = if (cursor.isNull(6)) null else cursor.getString(6)
        return ClipItem(
            id = cursor.getLong(0),
            content = cursor.getString(1),
            timestamp = cursor.getLong(2),
            category = cat,
            isPinned = cursor.getInt(4) != 0,
            sourceApp = if (cursor.isNull(5)) null else cursor.getString(5),
            imagePath = imgPath,
            mimeType = if (cursor.isNull(7)) null else cursor.getString(7),
            kind = if (cat == ClipItem.CATEGORY_IMAGE && !imgPath.isNullOrBlank()) ClipKind.IMAGE else ClipKind.TEXT,
            imageWidth = if (cursor.isNull(8)) 0 else cursor.getInt(8),
            imageHeight = if (cursor.isNull(9)) 0 else cursor.getInt(9),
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
            db.insertOrThrow(TABLE_PHRASES, null, values)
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
        const val DB_NAME = "mcphee_keyboard_clips.db"
        private const val DB_VERSION = 4
        private const val TABLE_CLIPS = "clip_items"
        private const val TABLE_PHRASES = "personal_phrases"
        private val COLUMNS = arrayOf(
            "id", "content", "timestamp", "category", "is_pinned",
            "source_app", "image_path", "mime_type", "image_width", "image_height",
        )
        private val PHRASE_COLUMNS = arrayOf("id", "shortcut", "body", "is_pinned", "updated_at")
    }
}
