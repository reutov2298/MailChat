package ru.mailchat.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.io.IOException

class McUpdateWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val updates = McUpdateManager(applicationContext)
        val logger = McLogger(applicationContext)
        val startedAt = System.currentTimeMillis()
        logger.info("MC_UPDATE_WORKER_START workId=" + id + " runAttempt=" + runAttemptCount + " intervalMinutes=" + updates.autoUpdateIntervalMinutes() + " automaticEnabled=" + updates.automaticEnabled())
        if (!updates.automaticEnabled()) {
            logger.info("MC_UPDATE_WORKER_FINISH result=skipped_disabled elapsedMs=" + (System.currentTimeMillis() - startedAt))
            return Result.success()
        }
        return try {
            val result = updates.checkAndDownload(source = "background")
            if (result != null) {
                logger.info("MC_UPDATE_READY version=" + result.latestVersionName + " build=" + result.latestVersionCode + " historyCount=" + result.history.size)
                updates.showUpdateNotificationOnce(result)
            } else {
                logger.info("MC_UPDATE_CHECK_COMPLETE no_update=true")
            }
            logger.info("MC_UPDATE_WORKER_FINISH result=success elapsedMs=" + (System.currentTimeMillis() - startedAt))
            Result.success()
        } catch (e: Exception) {
            logger.error("MC_UPDATE_WORKER_ERROR workId=" + id + " attempt=" + runAttemptCount + " type=" + e.javaClass.simpleName + " reason=" + (e.message ?: "unknown").take(320))
            val message = e.message.orEmpty()
            if (message.contains("не имеет доступа", true) ||
                message.contains("переподключите GitHub", true) ||
                message.contains("Сначала подключите GitHub", true)) {
                logger.warn("MC_UPDATE_WORKER_FINISH result=blocked_configuration elapsedMs=" + (System.currentTimeMillis() - startedAt))
                Result.success()
            } else if (e is IOException) {
                logger.warn("MC_UPDATE_WORKER_RETRY reason=io_backoff nextAttempt=" + (runAttemptCount + 1))
                Result.retry()
            } else {
                logger.error("MC_UPDATE_WORKER_FINISH result=failure elapsedMs=" + (System.currentTimeMillis() - startedAt))
                Result.failure()
            }
        }
    }
}
