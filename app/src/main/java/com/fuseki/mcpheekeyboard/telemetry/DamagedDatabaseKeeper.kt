package com.fuseki.mcpheekeyboard.telemetry

import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Android's own handler deletes a database file that SQLite finds damaged. This one renames it, so
 * what was recorded is kept and recording goes on in a new file.
 */
internal class DamagedDatabaseKeeper(private val nowMs: () -> Long) : DatabaseErrorHandler {

    /** How many files were set aside: ids of rows written before the last one mean nothing in the new file. */
    @Volatile
    var generation: Int = 0
        private set

    override fun onCorruption(dbObj: SQLiteDatabase) {
        val file = File(dbObj.path)
        if (dbObj.isOpen) dbObj.close()
        setAside(file)
    }

    fun setAside(file: File) {
        val kept = File(file.parentFile, "${file.nameWithoutExtension}$MARK${nowMs()}.${file.extension}")
        // The write-ahead log holds the newest rows and is found by its name.
        for (suffix in listOf("", "-wal", "-shm")) {
            val part = File(file.path + suffix)
            if (part.exists() && !part.renameTo(File(kept.path + suffix))) {
                error("Could not set aside damaged database file ${part.name}")
            }
        }
        generation++
    }

    companion object {
        private const val MARK = ".damaged-"

        /** Databases set aside for [file], oldest first. */
        fun kept(file: File): List<File> = file.parentFile?.listFiles().orEmpty()
            .filter { it.name.startsWith("${file.nameWithoutExtension}$MARK") && it.extension == file.extension }
            .sortedBy { it.name }

        /** Settings' lines about the files set aside for a database, [what] for short. */
        fun lines(kept: List<File>, what: String): List<String> =
            kept.map { "Damaged $what kept: ${it.name} (${it.length() / 1024} KB)" }
    }
}
