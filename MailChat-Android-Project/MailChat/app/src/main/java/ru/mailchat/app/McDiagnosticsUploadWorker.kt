package ru.mailchat.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.io.File

/** Uploads durable log snapshots without blocking the UI or message transport. */
class McDiagnosticsUploadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val diagnostics = McDiagnostics(applicationContext)
        if (!diagnostics.isConnected()) return Result.success()

        val logger = McLogger(applicationContext)
        return try {
            var uploaded = 0
            while (!isStopped && uploaded < 20) {
                logger.rotateForUpload()
                val pending: List<File> = logger.pendingUploadFiles()
                if (pending.isEmpty()) break

                for (file in pending) {
                    if (isStopped) return Result.retry()
                    if (!file.isFile) continue

                    val content = file.readText(Charsets.UTF_8)
                    if (content.isNotBlank()) {
                        diagnostics.upload(
                            content,
                            BuildConfig.VERSION_NAME,
                            BuildConfig.VERSION_CODE
                        )
                    }
                    logger.deletePendingUpload(file)
                    uploaded++
                    if (uploaded >= 20) break
                }
            }
            Result.success()
        } catch (_: Exception) {
            // Keep the pending file. WorkManager retries with exponential backoff.
            Result.retry()
        }
    }
}
