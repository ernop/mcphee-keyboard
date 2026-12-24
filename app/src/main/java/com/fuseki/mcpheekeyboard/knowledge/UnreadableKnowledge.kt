package com.fuseki.mcpheekeyboard.knowledge

import com.fuseki.mcpheekeyboard.telemetry.DamagedDatabaseKeeper
import kotlinx.serialization.json.Json
import java.io.File

/**
 * A database file that SQLite can find damaged at any access. [keeper] has then set the file aside, and
 * the interrupted task is done again, in the new file. [readAll] runs before the first task in each file,
 * so what is held in memory is always what the file in use holds. Used under its owner's lock.
 */
internal class ReplaceableDatabase(private val keeper: DamagedDatabaseKeeper, private val readAll: () -> Unit) {
    /** The file [readAll] ran on last, as the keeper counts them. */
    private var fileRead: Int? = null

    fun <T> work(task: () -> T): T {
        val file = keeper.generation
        val first = runCatching { inFile(task) }
        // With the file gone the failure is about that file, whatever it says; any other one goes through.
        return if (first.isFailure && keeper.generation != file) inFile(task) else first.getOrThrow()
    }

    private fun <T> inFile(task: () -> T): T {
        if (fileRead != keeper.generation) {
            readAll()
            // Asked afterwards: a file found damaged on opening is replaced without a failure.
            fileRead = keeper.generation
        }
        return task()
    }
}

/** What [raw] holds, or null when it cannot be read, which is not the same as empty. */
internal inline fun <reified T : Any> Json.decodeOrNull(raw: String): T? =
    runCatching { decodeFromString<T>(raw) }.getOrNull()

/** What the keyboard's strip says once about saved words and rules that cannot be read. */
internal fun unreadableNotice(fileReplaced: Boolean, snapshot: PersonalKnowledgeSnapshot): String? =
    if (fileReplaced) "Saved words damaged: old file kept, new one in use" else unreadableEntries(snapshot)

/** Settings' lines about the same, for as long as the data is there. */
internal fun unreadableStatus(damagedFiles: List<File>, snapshot: PersonalKnowledgeSnapshot): List<String> =
    damagedFiles.map { "Damaged word database kept: ${it.name} (${it.length() / 1024} KB)" } +
        listOfNotNull(unreadableEntries(snapshot))

private fun unreadableEntries(snapshot: PersonalKnowledgeSnapshot): String? {
    val names = snapshot.unreadableRules.values.map { "rule \"$it\"" } +
        snapshot.unreadableOldLists.map { "old list of $it" }
    return if (names.isEmpty()) null else "Cannot be read, but kept: ${names.joinToString(", ")}"
}
