package com.fuseki.mcpheekeyboard.telemetry

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.UserManager
import com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeLogger
import java.io.IOException
import java.io.OutputStream

/**
 * Single DUMP-permission-gated entry point for atomic telemetry pulls (`scripts/pull-telemetry.sh`).
 *
 * `adb exec-out content read --uri content://<authority>/snapshot/<request_id>` opens a pipe whose
 * stream is one ASCII status line (`SNAPSHOT_OK ...` or `SNAPSHOT_ERROR ...`) followed, on
 * success, by exactly `bytes=` snapshot bytes. The export runs on a stream thread (no binder or
 * broadcast deadline), and the snapshot has no file name by the time its first byte is sent, so
 * no other pull or cleanup can remove it mid-transfer and an interrupted pull leaves nothing
 * behind.
 *
 * Registered with `android:directBootAware="false"` and `android:permission="android.permission.DUMP"`;
 * [openFile] re-checks both.
 */
class TelemetrySnapshotProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: error("TelemetrySnapshotProvider has no context")
        ctx.enforceCallingPermission(Manifest.permission.DUMP, "Telemetry snapshot export requires DUMP")
        val segments = uri.pathSegments
        val requestId = segments.getOrNull(1)
        val refusal = when {
            mode != "r" -> "SNAPSHOT_ERROR unsupported_mode"
            segments.size != 2 || segments[0] != PATH_SNAPSHOT -> "SNAPSHOT_ERROR unknown_path"
            !TelemetryStore.isValidSnapshotRequestId(requestId) -> "SNAPSHOT_ERROR invalid_request_id"
            ctx.getSystemService(UserManager::class.java)?.isUserUnlocked != true -> "SNAPSHOT_ERROR locked"
            else -> null
        }
        val (readSide, writeSide) = ParcelFileDescriptor.createPipe()
        val appContext = ctx.applicationContext
        Thread({ streamSnapshot(appContext, requestId, refusal, writeSide) }, "telemetry-snapshot-stream").start()
        return readSide
    }

    private fun streamSnapshot(ctx: Context, requestId: String?, refusal: String?, sink: ParcelFileDescriptor) {
        val log = AndroidMcPheeLogger()
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(sink).use { out ->
                if (refusal != null) {
                    out.writeStatusLine(refusal)
                    return
                }
                val transfer = try {
                    TelemetryRepository.getInstance(ctx).openSnapshotForTransfer(requestId!!)
                } catch (t: Throwable) {
                    log.error("TELEMETRY_SNAPSHOT_EXPORT_FAILED err=${t.javaClass.simpleName}", t)
                    out.writeStatusLine("SNAPSHOT_ERROR ${t.javaClass.simpleName}")
                    return
                }
                transfer.use {
                    out.writeStatusLine(TelemetryStore.formatSnapshotOkLine(it.result))
                    it.bytes.copyTo(out)
                }
            }
        } catch (e: IOException) {
            // Stream thread boundary: the reader went away (pull cancelled or ADB dropped). The
            // unnamed snapshot was freed when its stream closed; the pull side reports the failure.
            log.error("TELEMETRY_SNAPSHOT_STREAM_FAILED err=${e.javaClass.simpleName}", e)
        }
    }

    private fun OutputStream.writeStatusLine(line: String) = write("$line\n".toByteArray(Charsets.US_ASCII))

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = throw UnsupportedOperationException("Telemetry snapshots are exported only via openFile()")

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri =
        throw UnsupportedOperationException("Telemetry snapshots are exported only via openFile()")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Telemetry snapshots are exported only via openFile()")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException("Telemetry snapshots are exported only via openFile()")

    companion object {
        const val PATH_SNAPSHOT = "snapshot"
    }
}
