package com.fuseki.mcpheekeyboard.telemetry

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.UserManager
import com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeLogger

/**
 * Single DUMP-permission-gated entry point for atomic telemetry pulls (`scripts/pull-telemetry.sh`).
 *
 * `adb shell content call` runs [call] on a binder thread and waits for it to return, so the export
 * has no broadcast deadline: a large database or a long telemetry write queue cannot trip a
 * receiver timeout and ANR the keyboard process. The caller stays attached until the snapshot has
 * been written, checked, and hashed, then reads the single `result` status line.
 *
 * Registered with `android:directBootAware="false"` and `android:permission="android.permission.DUMP"`;
 * [call] re-checks both because `call()` itself carries no framework permission enforcement.
 */
class TelemetrySnapshotProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: error("TelemetrySnapshotProvider has no context")
        ctx.enforceCallingPermission(Manifest.permission.DUMP, "Telemetry snapshot export requires DUMP")
        val unlocked = ctx.getSystemService(UserManager::class.java)?.isUserUnlocked == true
        val line = when (method) {
            METHOD_EXPORT_SNAPSHOT -> when {
                !TelemetryStore.isValidSnapshotRequestId(arg?.trim()) -> "SNAPSHOT_ERROR invalid_request_id"
                !unlocked -> "SNAPSHOT_ERROR locked"
                else -> reportingFailure("EXPORT") {
                    TelemetryStore.formatSnapshotOkLine(repo(ctx).exportConsistentSnapshot(arg!!.trim()))
                }
            }
            METHOD_REMOVE_SNAPSHOTS -> when {
                !unlocked -> "SNAPSHOT_ERROR locked"
                else -> reportingFailure("REMOVE") { "SNAPSHOTS_REMOVED count=${repo(ctx).removeAllSnapshots()}" }
            }
            else -> "SNAPSHOT_ERROR unknown_method"
        }
        return Bundle().apply { putString(KEY_RESULT, line) }
    }

    private fun repo(ctx: Context) = TelemetryRepository.getInstance(ctx.applicationContext)

    private fun reportingFailure(op: String, block: () -> String): String =
        try {
            block()
        } catch (t: Throwable) {
            // Protocol boundary: report the failure to the ADB caller instead of an empty binder reply.
            AndroidMcPheeLogger().error("TELEMETRY_SNAPSHOT_${op}_FAILED err=${t.javaClass.simpleName}", t)
            "SNAPSHOT_ERROR ${t.javaClass.simpleName}"
        }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = throw UnsupportedOperationException("Telemetry snapshots are exported only via call()")

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri =
        throw UnsupportedOperationException("Telemetry snapshots are exported only via call()")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Telemetry snapshots are exported only via call()")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException("Telemetry snapshots are exported only via call()")

    companion object {
        const val METHOD_EXPORT_SNAPSHOT = "export_snapshot"
        const val METHOD_REMOVE_SNAPSHOTS = "remove_snapshots"
        const val KEY_RESULT = "result"
    }
}
