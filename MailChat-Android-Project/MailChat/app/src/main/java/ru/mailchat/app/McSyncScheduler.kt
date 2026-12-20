package ru.mailchat.app

import android.content.Context
import android.os.PowerManager
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

object McSyncScheduler {
    private const val LEGACY_PERIODIC_WORK_NAME = "mc_background_mail_sync"

    /** Replaces the old periodic schedule while preserving the legacy owner's chain name. */
    fun schedule(context: Context, @Suppress("UNUSED_PARAMETER") closedIntervalSeconds: Int, profile: ProfileContext) {
        WorkManager.getInstance(context).cancelUniqueWork(LEGACY_PERIODIC_WORK_NAME)
        scheduleNext(context, profile, replace = true)
    }

    fun cancelBackground(context: Context, profile: ProfileContext) {
        WorkManager.getInstance(context).cancelUniqueWork(McProfileWorkPolicy.syncWorkName(profile))
    }

    /** Cancels only the selected profile's chain and notification. Called before catalog deletion. */
    fun cancelProfile(context: Context, profile: ProfileContext) {
        WorkManager.getInstance(context.applicationContext)
            .cancelUniqueWork(McProfileWorkPolicy.syncWorkName(profile))
            .result.get(30, TimeUnit.SECONDS)
        McProfileNotifications.cancel(context, profile)
        McLogger(context).info("MC_PROFILE_BACKGROUND_CANCELLED profileId=${profile.profileId.value}")
    }

    fun scheduleNext(context: Context, profile: ProfileContext, replace: Boolean = false) {
        val repository = McRepository(context, profile)
        val workName = McProfileWorkPolicy.syncWorkName(profile)
        if (repository.isAppForeground()) {
            WorkManager.getInstance(context).cancelUniqueWork(workName)
            return
        }

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val fastInterval = repository.fastPollIntervalSeconds()
        if (fastInterval == null && repository.finishFastPollingIfExpired()) McLogger(context).info("FAST_POLL_FINISHED source=BACKGROUND_SCHEDULER profileId=${profile.profileId.value}")
        if (fastInterval != null && repository.recordFastPollInterval(fastInterval)) {
            McLogger(context).info("FAST_POLL_INTERVAL_CHANGED intervalSeconds=${fastInterval} source=BACKGROUND profileId=${profile.profileId.value}")
        }
        val quotaWaitMs = GmailTransport.quotaCooldownRemainingMs()
        val delaySeconds = if (quotaWaitMs > 0L) {
            McLogger(context).warn("GMAIL_QUOTA_BACKGROUND_POLL_PAUSED remainingSeconds=${(quotaWaitMs + 999L) / 1000L}; fast polling suspended")
            ((quotaWaitMs + 999L) / 1000L).coerceAtLeast(1L)
        } else fastInterval?.toLong() ?: McSyncIntervalPolicy.backgroundDelaySeconds(
            screenInteractive = powerManager.isInteractive,
            minimizedSeconds = repository.minimizedIntervalSeconds(),
            closedSeconds = repository.closedIntervalSeconds()
        )
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<McSyncWorker>()
            .setInputData(workDataOf(McProfileWorkPolicy.INPUT_PROFILE_ID to profile.profileId.value))
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setConstraints(constraints)
            .build()
        val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        McLogger(context).info("WORK_ENQUEUED worker=McSyncWorker id=${request.id} profileId=${profile.profileId.value} workName=${workName} delaySeconds=$delaySeconds networkConstraint=CONNECTED policy=$policy")
        WorkManager.getInstance(context).enqueueUniqueWork(workName, policy, request)
    }
}

/** Selects the configured lightweight Gmail probe interval for the current display state. */
internal object McSyncIntervalPolicy {
    fun backgroundDelaySeconds(screenInteractive: Boolean, minimizedSeconds: Int, closedSeconds: Int): Long =
        if (screenInteractive) minimizedSeconds.coerceIn(5, 86400).toLong()
        else closedSeconds.coerceIn(60, 604800).toLong()
}
