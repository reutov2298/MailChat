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
        if (!updates.automaticEnabled()) return Result.success()
        val logger = McLogger(applicationContext)
        return try {
            val result = updates.checkAndDownload()
            if (result != null) {
                logger.info("MC_UPDATE_READY version=${result.latestVersionName} build=${result.latestVersionCode} skippedVersions=${result.history.size}")
                updates.showUpdateNotification(result)
            } else {
                logger.info("MC_UPDATE_CHECK_COMPLETE no_update=true")
            }
            Result.success()
        } catch (e: Exception) {
            logger.error("MC_UPDATE_CHECK_FAILED type=${e.javaClass.simpleName} reason=${(e.message ?: "unknown").take(240)}")
            val message = e.message.orEmpty()
            if (message.contains("не имеет доступа", true) ||
                message.contains("переподключите GitHub", true) ||
                message.contains("Сначала подключите GitHub", true)) {
                Result.success()
            } else if (e is IOException) {
                Result.retry()
            } else {
                Result.failure()
            }
        }
    }
}
