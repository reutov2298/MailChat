package ru.mailchat.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Uploads one bounded snapshot of the durable queue without re-uploading its own status logs. */
class McDiagnosticsUploadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        // Both periodic and immediate WorkManager requests share this process-wide lock.
        private val uploadMutex = Mutex()

        /** Test seam; production always falls back to the real encrypted-preferences client. */
        @Volatile
        internal var diagnosticsFactory: ((Context) -> McDiagnostics)? = null
    }

    override suspend fun doWork(): Result {
        if (!uploadMutex.tryLock()) {
            McLogger(applicationContext).warn(
                "DIAGNOSTICS_WORK_SKIPPED reason=UPLOAD_ALREADY_ACTIVE workerId=$id"
            )
            return Result.retry()
        }
        try {
            return uploadQueue()
        } finally {
            uploadMutex.unlock()
        }
    }

    private suspend fun uploadQueue(): Result {
        val diagnostics = diagnosticsFactory?.invoke(applicationContext) ?: McDiagnostics(applicationContext)
        val logger = McLogger(applicationContext)
        val startedAt = System.currentTimeMillis()
        val uploadConnected = diagnostics.isConnected()
        if (!uploadConnected) {
            logger.info("DIAGNOSTICS_WORK_SKIPPED reason=DIAGNOSTICS_DISABLED_OR_UNCONFIGURED mode=${diagnostics.mode()} queuePreserved=true")
            return Result.success()
        }
        logger.info("DIAGNOSTICS_WORK_STATE state=RUNNING worker=McDiagnosticsUploadWorker attempt=$runAttemptCount id=$id networkConstraint=CONNECTED githubTokenConfigured=$uploadConnected")
        logger.info("UPLOAD_WORK_STARTED worker=McDiagnosticsUploadWorker attempt=$runAttemptCount id=$id networkConstraint=CONNECTED")

        return try {
            // Rotate exactly once. Status events generated below remain in the active log.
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

            // When credentials are absent, prioritize every already-acknowledged file
            // for local cleanup; unacknowledged payloads remain untouched.
            val eligibleFiles = pendingSnapshot.filter {
                uploadConnected || logger.isPendingUploadAcknowledged(it)
            }
            val batch = DiagnosticsUploadPolicy.batch(eligibleFiles.map { it.name }).toSet()
            val filesToProcess = eligibleFiles.filter { it.name in batch }
            if (!uploadConnected && filesToProcess.isEmpty()) {
                logger.warn("DIAGNOSTICS_UPLOAD_SKIPPED reason=GITHUB_TOKEN_NOT_CONFIGURED pendingFiles=${pendingSnapshot.size}")
                return Result.success()
            }
            var completedFiles = 0
            var failedDeletions = 0

            for (file in filesToProcess) {
                if (isStopped) {
                    logger.warn("DIAGNOSTICS_UPLOAD_RETRY reason=WORK_STOPPED pendingFilesRetained=true")
                    return Result.retry()
                }
                if (!file.isFile) continue

                val bytes = file.length()
                val acknowledged = logger.isPendingUploadAcknowledged(file)
                if (acknowledged) {
                    logger.info("DIAGNOSTICS_FILE_RECOVERED file=${file.name} state=DELETE_PENDING bytes=$bytes")
                } else {
                    val content = file.readText(Charsets.UTF_8)
                    logger.info(
                        "DIAGNOSTICS_UPLOAD_ATTEMPT file=${file.name} bytes=$bytes " +
                            "attempt=$runAttemptCount queueFiles=${pendingSnapshot.size}"
                    )

                    if (content.isBlank()) {
                        // Empty logs contain no diagnostic payload; persist the same durable
                        // acknowledgement before removing them, just like uploaded files.
                        if (!logger.markPendingUploadAcknowledged(file, content)) {
                            throw IllegalStateException("Could not persist empty-file acknowledgement: ${file.name}")
                        }
                    } else {
                        val result = diagnostics.upload(
                            content,
                            BuildConfig.VERSION_NAME,
                            BuildConfig.VERSION_CODE,
                            file.name
                        )
                        // Persist a content-bound receipt before local deletion. If the process
                        // dies after this point, the next run performs deletion only.
                        if (!logger.markPendingUploadAcknowledged(file, content)) {
                            throw IllegalStateException("GitHub accepted ${file.name}, but local acknowledgement could not be persisted")
                        }
                        diagnostics.recordSuccessfulUpload()
                        logger.info(
                            "DIAGNOSTICS_UPLOAD_SUCCESS file=${file.name} bytes=$bytes " +
                                "result=${result.take(180)}"
                        )
                        logger.info("DIAGNOSTICS_FILE_ACKNOWLEDGED file=${file.name} bytes=$bytes")
                    }
                }

                val queueFilesBeforeDelete = logger.pendingUploadFiles().size
                val queueBytesBeforeDelete = logger.pendingUploadBytes()
                val fileWasAlreadyAbsent = !file.exists()
                logger.info("DIAGNOSTICS_FILE_DELETE_ATTEMPT file=${file.name}")
                val deletionCompleted = logger.deletePendingUpload(file)
                if (deletionCompleted) {
                    if (fileWasAlreadyAbsent) {
                        logger.info("DIAGNOSTICS_FILE_ALREADY_ABSENT file=${file.name}")
                    } else {
                        logger.info("DIAGNOSTICS_FILE_DELETE_SUCCESS file=${file.name}")
                    }
                    completedFiles++
                } else {
                    failedDeletions++
                    val exists = file.exists()
                    logger.warn(
                        "DIAGNOSTICS_FILE_DELETE_FAILED file=${file.name} exists=$exists " +
                            "acknowledged=${logger.isPendingUploadAcknowledged(file)} " +
                            "fileWritable=${file.canWrite()} parentWritable=${file.parentFile?.canWrite()} " +
                            "parent=${file.parentFile?.absolutePath.orEmpty()}"
                    )
                }

                val remainingCount = logger.pendingUploadFiles().size
                val remainingSize = logger.pendingUploadBytes()
                val progressAge = diagnostics.recordQueueObservation(remainingCount, remainingSize)
                val queueActuallyChanged = remainingCount < queueFilesBeforeDelete ||
                    remainingSize < queueBytesBeforeDelete
                if (queueActuallyChanged) {
                    logger.info(
                        "DIAGNOSTICS_QUEUE_PROGRESS completedFiles=$completedFiles pendingFiles=$remainingCount " +
                            "pendingBytes=$remainingSize stalledAgeMs=$progressAge"
                    )
                } else {
                    logger.info(
                        "DIAGNOSTICS_FILE_DELETE_PENDING file=${file.name} pendingFiles=$remainingCount " +
                            "pendingBytes=$remainingSize stalledAgeMs=$progressAge"
                    )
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
                "UPLOAD_WORK_COMPLETED processedFiles=$completedFiles durationMs=${System.currentTimeMillis() - startedAt} " +
                    "remainingFiles=$remainingFiles"
            )

            if (remainingFiles > 0 && !uploadConnected &&
                logger.pendingUploadFiles().none { logger.isPendingUploadAcknowledged(it) }) {
                logger.warn("DIAGNOSTICS_UPLOAD_SKIPPED reason=GITHUB_TOKEN_NOT_CONFIGURED pendingFiles=$remainingFiles")
                Result.success()
            } else if (DiagnosticsUploadPolicy.shouldContinueBatch(remainingFiles, failedDeletions)) {
                logger.info(
                    "DIAGNOSTICS_QUEUE_CONTINUATION_SCHEDULED remainingFiles=$remainingFiles " +
                        "nextBatchDelaySeconds=${McDiagnosticsScheduler.CONTINUATION_DELAY_SECONDS}"
                )
                McDiagnosticsScheduler.scheduleContinuation(applicationContext)
                Result.success()
            } else if (remainingFiles > 0) {
                logger.warn(
                    "DIAGNOSTICS_UPLOAD_RETRY reason=LOCAL_DELETE_FAILED " +
                        "failedDeletions=$failedDeletions remainingFiles=$remainingFiles"
                )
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
            val failure = DiagnosticsUploadFailurePolicy.classify(e.message.orEmpty())
            val safeReason = e.message.orEmpty().replace(Regex("\\s+"), " ").take(180)
            logger.error(
                "DIAGNOSTICS_UPLOAD_FAILED httpCode=${failure.httpCode ?: "none"} " +
                    "category=${failure.category} exception=${e.javaClass.simpleName} reason=$safeReason"
            )
            logger.error("UPLOAD_FAILED class=${e.javaClass.simpleName} reason=$safeReason")
            logger.warn("DIAGNOSTICS_UPLOAD_RETRY nextAttempt=${runAttemptCount + 1}; pending files retained")
            Result.retry()
        }
    }
}
