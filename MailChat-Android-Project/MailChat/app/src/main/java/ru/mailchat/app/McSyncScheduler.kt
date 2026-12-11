package ru.mailchat.app

import android.content.Context
import android.os.PowerManager
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object McSyncScheduler {
    private const val LEGACY_PERIODIC_WORK_NAME = "mc_background_mail_sync"
    private const val WORK_NAME = "mc_background_mail_sync_adaptive"

    /** Replaces the old 15-minute full-sync schedule with one adaptive lightweight chain. */
    fun schedule(context: Context, @Suppress("UNUSED_PARAMETER") closedIntervalSeconds: Int) {
        val workManager = WorkManager.getInstance(context)
        workManager.cancelUniqueWork(LEGACY_PERIODIC_WORK_NAME)
        scheduleNext(context, replace = true)
    }

    fun cancelBackground(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    fun scheduleNext(context: Context, replace: Boolean = false) {
        val repository = McRepository(context)
        if (repository.isAppForeground()) {
            cancelBackground(context)
            return
        }

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val fastInterval = repository.fastPollIntervalSeconds()
        if (fastInterval == null && repository.finishFastPollingIfExpired()) {
            McLogger(context).info("FAST_POLL_FINISHED source=BACKGROUND_SCHEDULER")
        }
        if (fastInterval != null && repository.recordFastPollInterval(fastInterval)) {
            McLogger(context).info("FAST_POLL_INTERVAL_CHANGED intervalSeconds=$fastInterval source=BACKGROUND")
        }
        val delaySeconds = fastInterval?.toLong() ?: McSyncIntervalPolicy.backgroundDelaySeconds(
            screenInteractive = powerManager.isInteractive,
            minimizedSeconds = repository.minimizedIntervalSeconds(),
            closedSeconds = repository.closedIntervalSeconds()
        )
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<McSyncWorker>()
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setConstraints(constraints)
            .build()
        val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        McLogger(context).info("WORK_ENQUEUED worker=McSyncWorker id=${request.id} delaySeconds=$delaySeconds networkConstraint=CONNECTED policy=$policy")
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request)
    }
}


/** Selects the configured lightweight Gmail probe interval for the current display state. */
internal object McSyncIntervalPolicy {
    fun backgroundDelaySeconds(screenInteractive: Boolean, minimizedSeconds: Int, closedSeconds: Int): Long =
        if (screenInteractive) minimizedSeconds.coerceIn(5, 86400).toLong()
        else closedSeconds.coerceIn(60, 604800).toLong()
}
