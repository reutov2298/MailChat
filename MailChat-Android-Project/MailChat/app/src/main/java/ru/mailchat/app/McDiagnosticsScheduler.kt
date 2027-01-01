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
    internal const val PERIODIC_WORK = "mc_diagnostics_periodic"
    internal const val IMMEDIATE_WORK = "mc_diagnostics_immediate"
    internal const val CONTINUATION_DELAY_SECONDS = 1L

    private fun networkConstraints() = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    /** Called from Application.onCreate, before any optional subsystem can return early. */
    fun ensureOnApplicationStart(context: Context) {
        val appContext = context.applicationContext
        val diagnostics = McDiagnostics(appContext)
        if (!diagnostics.isConnected()) {
            disable(appContext)
            McLogger(appContext).info("DIAGNOSTICS_SCHEDULER_DISABLED mode=${diagnostics.mode()}")
            return
        }
        val logger = McLogger(appContext)
        schedule(appContext)
        val pending = logger.pendingUploadFiles()
        logger.info(
            "DIAGNOSTICS_QUEUE_STATUS source=APPLICATION_START pendingFiles=${pending.size} " +
                "pendingBytes=${logger.pendingUploadBytes()} oldestPendingAgeMs=${logger.oldestPendingAgeMs()}"
        )
        logger.info(
            "DIAGNOSTICS_SCHEDULER_ENSURED source=APPLICATION_START periodicWork=$PERIODIC_WORK " +
                "intervalMinutes=15 policy=KEEP"
        )
        if (pending.isNotEmpty()) {
            logger.info("DIAGNOSTICS_IMMEDIATE_RECOVERY_ENQUEUED source=APPLICATION_START pendingFiles=${pending.size}")
            scheduleImmediate(appContext)
        } else {
            logger.info("DIAGNOSTICS_IMMEDIATE_RECOVERY_SKIPPED source=APPLICATION_START reason=EMPTY_QUEUE")
        }
    }

    fun enable(context: Context) {
        if (!McDiagnostics(context.applicationContext).isConnected()) return
        schedule(context)
    }

    fun disable(context: Context) {
        val wm = WorkManager.getInstance(context.applicationContext)
        wm.cancelUniqueWork(IMMEDIATE_WORK)
        wm.cancelUniqueWork(PERIODIC_WORK)
    }

    fun schedule(context: Context) {
        if (!McDiagnostics(context.applicationContext).isConnected()) return
        val request = PeriodicWorkRequestBuilder<McDiagnosticsUploadWorker>(
            15, TimeUnit.MINUTES
        )
            .setConstraints(networkConstraints())
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            PERIODIC_WORK,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
        McLogger(context).info(
            "UPLOAD_WORK_ENSURED type=PERIODIC id=${request.id} intervalMinutes=15 " +
                "networkConstraint=CONNECTED policy=KEEP"
        )
    }

    fun scheduleImmediate(context: Context, delaySeconds: Long = 0L) {
        if (!McDiagnostics(context.applicationContext).isConnected()) return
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


    /**
     * Appends the next bounded queue batch behind the currently running immediate worker.
     * This avoids using WorkManager retry backoff for ordinary batch continuation.
     */
    fun scheduleContinuation(context: Context) {
        if (!McDiagnostics(context.applicationContext).isConnected()) return
        val request = OneTimeWorkRequestBuilder<McDiagnosticsUploadWorker>()
            .setConstraints(networkConstraints())
            .setInitialDelay(CONTINUATION_DELAY_SECONDS, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        McLogger(context).info(
            "UPLOAD_WORK_ENQUEUED type=CONTINUATION id=${request.id} " +
                "delaySeconds=$CONTINUATION_DELAY_SECONDS networkConstraint=CONNECTED policy=APPEND_OR_REPLACE"
        )
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            IMMEDIATE_WORK,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }
}
