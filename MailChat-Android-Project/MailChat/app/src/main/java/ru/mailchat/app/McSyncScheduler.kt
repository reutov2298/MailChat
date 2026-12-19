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
    private const val WORK_NAME = "mc_background_mail_sync_adaptive"
    private const val WORK_TAG = "mc_background_mail_sync_profiled"

    fun schedule(
        context: Context,
        @Suppress("UNUSED_PARAMETER") closedIntervalSeconds: Int,
        profileContext: ProfileContext? = activeProfile(context)
    ) {
        val workManager = WorkManager.getInstance(context)
        workManager.cancelUniqueWork(LEGACY_PERIODIC_WORK_NAME)
        scheduleNext(context, profileContext = profileContext, replace = true)
    }

    fun cancelBackground(context: Context) {
        val workManager = WorkManager.getInstance(context)
        workManager.cancelUniqueWork(WORK_NAME)
        workManager.cancelUniqueWork(LEGACY_PERIODIC_WORK_NAME)
        workManager.cancelAllWorkByTag(WORK_TAG)
    }

    /** Existing callers capture the active profile at enqueue time. */
    fun scheduleNext(context: Context, replace: Boolean = false) {
        scheduleNext(context, profileContext = activeProfile(context), replace = replace)
    }

    /**
     * The supplied immutable context is serialized into WorkManager input. A worker chain
     * is unique per profile, so switching profiles cannot retarget already-enqueued work.
     */
    fun scheduleNext(context: Context, profileContext: ProfileContext?, replace: Boolean = false) {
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
            McLogger(context).info("FAST_POLL_INTERVAL_CHANGED intervalSeconds=${fastInterval} source=BACKGROUND")
        }
        val delaySeconds = fastInterval?.toLong() ?: McSyncIntervalPolicy.backgroundDelaySeconds(
            screenInteractive = powerManager.isInteractive,
            minimizedSeconds = repository.minimizedIntervalSeconds(),
            closedSeconds = repository.closedIntervalSeconds()
        )
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val requestBuilder = OneTimeWorkRequestBuilder<McSyncWorker>()
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setConstraints(constraints)
            .addTag(WORK_TAG)
        if (profileContext != null) {
            requestBuilder.setInputData(workDataOf(McSyncWorker.KEY_PROFILE_ID to profileContext.profileId.value))
        }
        val request = requestBuilder.build()
        val workName = profileContext?.let { WORK_NAME + "_profile_" + it.profileId.value } ?: WORK_NAME
        val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        McLogger(context).info(
            "WORK_ENQUEUED worker=McSyncWorker id=${request.id} profileId=${profileContext?.profileId?.value ?: "legacy"} delaySeconds=$delaySeconds networkConstraint=CONNECTED policy=$policy"
        )
        WorkManager.getInstance(context).enqueueUniqueWork(workName, policy, request)
    }

    private fun activeProfile(context: Context): ProfileContext? =
        ProfileManager(SharedPreferencesProfileStore(context)).activeProfile()
}

internal object McSyncIntervalPolicy {
    fun backgroundDelaySeconds(screenInteractive: Boolean, minimizedSeconds: Int, closedSeconds: Int): Long =
        if (screenInteractive) minimizedSeconds.coerceIn(5, 86400).toLong()
        else closedSeconds.coerceIn(60, 604800).toLong()
}
