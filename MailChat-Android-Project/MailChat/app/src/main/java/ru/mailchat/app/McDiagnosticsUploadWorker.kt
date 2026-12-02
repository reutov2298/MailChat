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
        val logger = McLogger(applicationContext)
        val startedAt = System.currentTimeMillis()
        logger.info("UPLOAD_WORK_STARTED worker=McDiagnosticsUploadWorker attempt=$runAttemptCount id=$id networkConstraint=CONNECTED")
        if (!diagnostics.isConnected()) {
            logger.warn("UPLOAD_WORK_SKIPPED reason=GITHUB_TOKEN_NOT_CONFIGURED")
            return Result.success()
        }

        return try {
            var uploaded = 0
            logger.info("UPLOAD_STARTED pendingFiles=${logger.pendingUploadFiles().size}")
            while (!isStopped && uploaded < 20) {
                logger.rotateForUpload()
                val pending: List<File> = logger.pendingUploadFiles()
                if (pending.isEmpty()) break

                for (file in pending) {
                    if (isStopped) {
                        logger.warn("UPLOAD_WORK_STOPPED pendingFilesRetained=true")
                        return Result.retry()
                    }
                    if (!file.isFile) continue

                    val content = file.readText(Charsets.UTF_8)
                    if (content.isNotBlank()) {
                        val result = diagnostics.upload(
                            content,
                            BuildConfig.VERSION_NAME,
                            BuildConfig.VERSION_CODE
                        )
                        logger.info("UPLOAD_SUCCESS file=${file.name} bytes=${file.length()} result=${result.take(180)}")
                    } else {
                        logger.warn("UPLOAD_EMPTY_FILE file=${file.name}; удаляется пустой snapshot")
                    }
                    // Delete only after the GitHub Contents API returned a successful response.
                    logger.deletePendingUpload(file)
                    uploaded++
                    if (uploaded >= 20) break
                }
            }
            logger.info("UPLOAD_WORK_COMPLETED uploadedFiles=$uploaded durationMs=${System.currentTimeMillis() - startedAt}")
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            logger.info("UPLOAD_WORK_CANCELLED durationMs=${System.currentTimeMillis() - startedAt}; pending files retained")
            throw e
        } catch (e: Exception) {
            // Keep the pending file. WorkManager retries with exponential backoff.
            logger.error("UPLOAD_FAILED class=${e.javaClass.simpleName} reason=${e.message.orEmpty().take(220)}")
            logger.warn("UPLOAD_WORK_RETRY nextAttempt=${runAttemptCount + 1}; pending files retained")
            Result.retry()
        }
    }
}
