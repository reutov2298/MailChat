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
        val delayMinutes = if (powerManager.isInteractive) 5L else 10L
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<McSyncWorker>()
            .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        McLogger(context).info("WORK_ENQUEUED worker=McSyncWorker id=${request.id} delayMinutes=$delayMinutes networkConstraint=CONNECTED policy=$policy")
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request)
    }
}
