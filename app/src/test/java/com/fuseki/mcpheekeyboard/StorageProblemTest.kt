package com.fuseki.mcpheekeyboard

import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/** The keyboard runs in the app's one process: a write that the storage refuses must end neither. */
class StorageProblemTest {

    private val told = mutableListOf<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + toldWhenNotStored { told += it })

    @Test
    fun aRefusedWriteIsToldAndTheScopeGoesOn() {
        scope.launch { throw SQLiteFullException() }
        scope.launch { throw IOException("write failed") }
        var next = false
        scope.launch { next = true }
        assertEquals(listOf("storage is full", "IOException"), told)
        assertTrue(next)
    }

    @Test
    fun anyOtherFailureEndsTheProcessAsBefore() {
        val thread = Thread.currentThread()
        val before = thread.uncaughtExceptionHandler
        val uncaught = mutableListOf<Throwable>()
        thread.setUncaughtExceptionHandler { _, failure -> uncaught += failure }
        val mistake = IllegalStateException("a mistake in the code")
        try {
            scope.launch { throw mistake }
        } finally {
            thread.uncaughtExceptionHandler = before
        }
        assertEquals(listOf<Throwable>(mistake), uncaught)
        assertEquals(emptyList<String>(), told)
    }

    @Test
    fun aFailureIsNamedByWhatTheStorageDid() {
        assertEquals("storage is full", storageProblem(SQLiteFullException()))
        assertEquals("the database is damaged", storageProblem(SQLiteDatabaseCorruptException()))
        assertEquals("SQLiteException", storageProblem(SQLiteException()))
        assertNull(storageProblem(IllegalArgumentException("not about storage")))
    }

    private val sources = ServiceSource.main.walk().filter { it.extension == "kt" }.associateWith { it.readText() }

    private fun filesWith(call: Regex): Set<String> = sources.filterValues { call.containsMatchIn(it) }.keys.map(File::getName).toSet()

    /** Work in any other scope of a screen would take the keyboard down with it. */
    @Test
    fun everyScreenAndTheServiceStoreInAScopeThatTells() {
        assertEquals(setOf("StorageProblem.kt"), filesWith(Regex("""\blifecycleScope\b""")))
        val service = ServiceSource.main.resolve("KeyboardService.kt").readText()
        val declared = service.substringAfter("private val serviceScope =").substringBefore("\n\n")
        assertTrue(declared, "toldWhenNotStored" in declared)
    }

    /** `insert` answers -1 instead of failing, and Android then writes all values, the text included, to its log. */
    @Test
    fun noRowIsAddedWithoutAnAnswerAboutFailure() {
        assertEquals(emptySet<String>(), filesWith(Regex("""\b(db|writableDatabase)\.(insert|replace)\(""")))
    }

    /** Without a handler of its own, Android deletes a database it finds damaged. */
    @Test
    fun aDamagedDatabaseIsSetAsideInEveryStore() {
        val stores = sources.mapNotNull { (file, text) ->
            Regex("""SQLiteOpenHelper\((?!\))([^)]*)\)""").find(text)?.let { file.name to it.groupValues[1] }
        }.toMap()
        assertEquals(4, stores.size)
        assertEquals(emptySet<String>(), stores.filterValues { "damaged" !in it }.keys)
    }

    /** A tap that saves a word or a choice runs in the main thread: outside a coroutine nothing would catch it. */
    @Test
    fun whatATapSavesIsSavedInAScopeThatTells() {
        val changes = Regex("""\.(addCustomWord|removeCustomWord|ignoreWord|unignoreWord|unignoreAll|markNotRare|unmarkNotRare|upsertPreferredForm)\(""")
        val functions = ServiceSource.functions.filterValues { changes.containsMatchIn(it) }
        assertTrue("${functions.keys}", functions.size > 8)
        assertEquals(emptySet<String>(), functions.filterValues { "changeSavedWords({" !in it }.keys)
        assertTrue("serviceScope.launch {" in ServiceSource.function("changeSavedWords"))

        val saves = Regex("""onfigStore\??\.(save|replaceUnreadable)\(""")
        for ((file, text) in sources) {
            for (save in saves.findAll(text)) {
                val function = text.substring(text.lastIndexOf("\n    private fun ", save.range.first), save.range.first)
                assertTrue("${file.name}: $function", "cope.launch {" in function)
            }
        }
        assertEquals(
            setOf("KeyboardService.kt", "SettingsActivity.kt", "HandwritingOutputActivity.kt"),
            filesWith(saves),
        )
    }
}
