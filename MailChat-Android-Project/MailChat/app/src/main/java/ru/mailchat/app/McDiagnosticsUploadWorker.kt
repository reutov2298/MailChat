package ru.mailchat.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.io.File

/** Uploads one bounded snapshot of the durable queue without re-uploading its own status logs. */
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
            logger.warn("DIAGNOSTICS_UPLOAD_SKIPPED reason=GITHUB_TOKEN_NOT_CONFIGURED pendingFiles=${logger.pendingUploadFiles().size}")
            return Result.success()
        }

        return try {
            // Rotate exactly once. Status events generated below remain in the active log
            // for the next run and are never recursively uploaded by this same run.
            val rotated = logger.rotateForUpload()
            if (rotated != null) {
                logger.info("DIAGNOSTICS_FILE_ROTATED file=${rotated.name} bytes=${rotated.length()}")
            }

            val pendingSnapshot: List<File> = logger.pendingUploadFiles()
            val pendingBytes = logger.pendingUploadBytes()
            logger.info(
                "DIAGNOSTICS_QUEUE_STATUS pendingFiles=${pendingSnapshot.size} pendingBytes=$pendingBytes " +
                    "oldestPendingAgeMs=${logger.oldestPendingAgeMs()} activeBytes=${logger.sizeBytes()}"
            )
            val initialStalledAge = diagnostics.recordQueueObservation(pendingSnapshot.size, pendingBytes)
            if (initialStalledAge > 2 * 60 * 60 * 1000L) {
                logger.warn("DIAGNOSTICS_QUEUE_STALLED pendingFiles=${pendingSnapshot.size} pendingBytes=$pendingBytes stalledAgeMs=$initialStalledAge")
            }

            if (pendingSnapshot.isEmpty()) {
                logger.info("DIAGNOSTICS_UPLOAD_SKIPPED reason=NO_PENDING_FILES")
                diagnostics.recordQueueObservation(0, 0L)
                val lastSuccess = diagnostics.lastSuccessfulUploadAt()
                if (lastSuccess > 0L && System.currentTimeMillis() - lastSuccess > 2 * 60 * 60 * 1000L) {
                    logger.warn("DIAGNOSTICS_UPLOAD_STALE lastSuccessAt=$lastSuccess ageMs=${System.currentTimeMillis() - lastSuccess}")
                }
                return Result.success()
            }

            val batch = DiagnosticsUploadPolicy.batch(pendingSnapshot.map { it.name }).toSet()
            val filesToUpload = pendingSnapshot.filter { it.name in batch }
            var processed = 0

            for (file in filesToUpload) {
                if (isStopped) {
                    logger.warn("DIAGNOSTICS_UPLOAD_RETRY reason=WORK_STOPPED pendingFilesRetained=true")
                    return Result.retry()
                }
                if (!file.isFile) continue

                val bytes = file.length()
                logger.info(
                    "DIAGNOSTICS_UPLOAD_ATTEMPT file=${file.name} bytes=$bytes " +
                        "attempt=$runAttemptCount queueFiles=${pendingSnapshot.size}"
                )
                val content = file.readText(Charsets.UTF_8)
                if (content.isBlank()) {
                    // Empty files contain no diagnostic information and can be safely discarded.
                    logger.warn("DIAGNOSTICS_UPLOAD_SKIPPED reason=EMPTY_FILE file=${file.name}")
                    logger.deletePendingUpload(file)
                    processed++
                    continue
                }

                try {
                    val result = diagnostics.upload(
                        content,
                        BuildConfig.VERSION_NAME,
                        BuildConfig.VERSION_CODE,
                        file.name
                    )
                    diagnostics.recordSuccessfulUpload()
                    logger.info(
                        "DIAGNOSTICS_UPLOAD_SUCCESS file=${file.name} bytes=$bytes " +
                            "result=${result.take(180)}"
                    )
                    if (!logger.deletePendingUpload(file)) {
                        logger.warn("DIAGNOSTICS_QUEUE_DELETE_FAILED file=${file.name}; will verify idempotently next run")
                    }
                    processed++
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error(
                        "DIAGNOSTICS_UPLOAD_FAILED file=${file.name} bytes=$bytes " +
                            "class=${e.javaClass.simpleName} reason=${e.message.orEmpty().take(220)}"
                    )
                    logger.warn(
                        "DIAGNOSTICS_UPLOAD_RETRY file=${file.name} nextAttempt=${runAttemptCount + 1} " +
                            "pendingFilesRetained=true"
                    )
                    throw e
                }
            }

            val remainingFiles = logger.pendingUploadFiles().size
            val remainingBytes = logger.pendingUploadBytes()
            logger.info(
                "DIAGNOSTICS_QUEUE_STATUS pendingFiles=$remainingFiles pendingBytes=$remainingBytes " +
                    "oldestPendingAgeMs=${logger.oldestPendingAgeMs()} lastSuccessAt=${diagnostics.lastSuccessfulUploadAt()}"
            )
            val stalledAge = diagnostics.recordQueueObservation(remainingFiles, remainingBytes)
            if (stalledAge > 2 * 60 * 60 * 1000L) {
                logger.warn("DIAGNOSTICS_QUEUE_STALLED pendingFiles=$remainingFiles pendingBytes=$remainingBytes stalledAgeMs=$stalledAge")
            }
            logger.info(
                "UPLOAD_WORK_COMPLETED uploadedFiles=$processed durationMs=${System.currentTimeMillis() - startedAt} " +
                    "remainingFiles=$remainingFiles"
            )

            if (remainingFiles > 0) {
                logger.warn("DIAGNOSTICS_UPLOAD_RETRY reason=BATCH_LIMIT remainingFiles=$remainingFiles")
                Result.retry()
            } else {
                val lastSuccess = diagnostics.lastSuccessfulUploadAt()
                if (lastSuccess > 0L && System.currentTimeMillis() - lastSuccess > 2 * 60 * 60 * 1000L) {
                    logger.warn("DIAGNOSTICS_UPLOAD_STALE lastSuccessAt=$lastSuccess ageMs=${System.currentTimeMillis() - lastSuccess}")
                }
                Result.success()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            logger.info("UPLOAD_WORK_CANCELLED durationMs=${System.currentTimeMillis() - startedAt}; pending files retained")
            throw e
        } catch (e: Exception) {
            // Preserve all unconfirmed files; WorkManager applies bounded exponential backoff.
            logger.error("UPLOAD_FAILED class=${e.javaClass.simpleName} reason=${e.message.orEmpty().take(220)}")
            logger.warn("DIAGNOSTICS_UPLOAD_RETRY nextAttempt=${runAttemptCount + 1}; pending files retained")
            Result.retry()
        }
    }
}
