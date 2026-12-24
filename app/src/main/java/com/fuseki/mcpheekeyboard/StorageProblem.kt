package com.fuseki.mcpheekeyboard

import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.plus
import java.io.IOException

internal const val STORAGE_FULL = "storage is full"
internal const val DATABASE_DAMAGED = "the database is damaged"

/** Why the phone's storage could not be read or written, in words for a notice. Null: [failure] is about something else. */
internal fun storageProblem(failure: Throwable): String? = when {
    failure is SQLiteFullException || generateSequence(failure) { it.cause }.any(::isNoSpaceLeft) -> STORAGE_FULL
    failure is SQLiteDatabaseCorruptException -> DATABASE_DAMAGED
    failure is SQLiteException || failure is IOException -> failure.javaClass.simpleName
    else -> null
}

private fun isNoSpaceLeft(failure: Throwable) = failure is ErrnoException && failure.errno == OsConstants.ENOSPC

/**
 * For a scope whose work stores things. The keyboard runs in the app's one process, so when the storage refuses
 * a write, that work alone ends, and [tell] gets the reason. Any other failure ends the process, as without this.
 */
internal fun toldWhenNotStored(tell: (String) -> Unit) = CoroutineExceptionHandler { _, failure ->
    val problem = storageProblem(failure) ?: throw failure
    Log.e("McPheeStorage", "NOT_STORED err=${failure.javaClass.simpleName}")
    tell(problem)
}

/** The scope for a screen's work. */
internal fun ComponentActivity.storingScope(): CoroutineScope = lifecycleScope + toldWhenNotStored { problem ->
    Toast.makeText(this, "Not done: $problem", Toast.LENGTH_LONG).show()
}
