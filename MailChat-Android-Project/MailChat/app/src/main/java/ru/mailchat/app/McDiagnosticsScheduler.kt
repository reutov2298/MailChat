package ru.mailchat.app

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/** Schedules reliable, network-aware diagnostics uploads. */
object McDiagnosticsScheduler {
    private const val PERIODIC_WORK = "mc_diagnostics_periodic"
    private const val IMMEDIATE_WORK = "mc_diagnostics_immediate"

    private fun networkConstraints() = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<McDiagnosticsUploadWorker>(
            15, TimeUnit.MINUTES
        )
            .setConstraints(networkConstraints())
            .build()

        McLogger(context).info("UPLOAD_WORK_ENQUEUED type=PERIODIC id=${request.id} intervalMinutes=15 networkConstraint=CONNECTED")
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            PERIODIC_WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun scheduleImmediate(context: Context, delaySeconds: Long = 0L) {
        val request = OneTimeWorkRequestBuilder<McDiagnosticsUploadWorker>()
            .setConstraints(networkConstraints())
            .setInitialDelay(delaySeconds.coerceAtLeast(0L), TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        McLogger(context).info("UPLOAD_WORK_ENQUEUED type=IMMEDIATE id=${request.id} delaySeconds=${delaySeconds.coerceAtLeast(0L)} networkConstraint=CONNECTED policy=KEEP")
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            IMMEDIATE_WORK,
            ExistingWorkPolicy.KEEP,
            request
        )
    }
}
