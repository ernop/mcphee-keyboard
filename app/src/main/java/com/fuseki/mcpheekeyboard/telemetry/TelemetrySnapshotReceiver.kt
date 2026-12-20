package com.fuseki.mcpheekeyboard.telemetry

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import com.fuseki.mcpheekeyboard.mcphee.AndroidMcPheeLogger

/**
 * Single coordinated, DUMP-permission-gated broadcast entry point for atomic telemetry pulls.
 *
 * Registered statically in `AndroidManifest.xml` (`android:directBootAware="false"`,
 * `android:permission="android.permission.DUMP"`) so `scripts/pull-telemetry.sh` uses ONE race-free
 * protocol whether or not the app process is already running, with request-specific snapshot files.
 */
class TelemetrySnapshotReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != TelemetryRepository.ACTION_EXPORT_TELEMETRY_SNAPSHOT) return
        val requestId = intent.getStringExtra(TelemetryRepository.EXTRA_REQUEST_ID)?.trim().orEmpty()
        if (!TelemetryStore.isValidSnapshotRequestId(requestId)) {
            resultCode = Activity.RESULT_CANCELED
            resultData = "SNAPSHOT_ERROR invalid_request_id"
            return
        }
        val appContext = context.applicationContext
        val unlocked = appContext.getSystemService(UserManager::class.java)?.isUserUnlocked ?: false
        if (!unlocked) {
            resultCode = Activity.RESULT_CANCELED
            resultData = "SNAPSHOT_ERROR locked"
            return
        }
        val pending = goAsync()
        val logger = AndroidMcPheeLogger()
        val repo = TelemetryRepository.getInstance(appContext)
        repo.exportConsistentSnapshotAsync(
            requestId = requestId,
            onSuccess = { res ->
                try {
                    pending.setResultCode(Activity.RESULT_OK)
                    pending.setResultData(
                        "SNAPSHOT_OK request_id=$requestId file=${res.relativePath} " +
                            "v=${res.userVersion} sessions=${res.stats.sessionCount} " +
                            "keys=${res.stats.keyEventCount} bytes=${res.sizeBytes} sha256=${res.sha256Hex}",
                    )
                } finally {
                    pending.finish()
                }
            },
            onError = { err ->
                try {
                    logger.error("TELEMETRY_SNAPSHOT_EXPORT_FAILED err=${err.javaClass.simpleName}", err)
                    pending.setResultCode(Activity.RESULT_CANCELED)
                    pending.setResultData("SNAPSHOT_ERROR ${err.javaClass.simpleName}")
                } finally {
                    pending.finish()
                }
            },
        )
    }
}
