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
    private const val LEGACY_WORK_TAG = "mc_background_mail_sync_profiled"

    fun schedule(
        context: Context,
        @Suppress("UNUSED_PARAMETER") closedIntervalSeconds: Int,
        profileContext: ProfileContext? = activeProfile(context)
    ) {
        // Retire pre-profile periodic work only when scheduling the legacy owner.
        if (profileContext == null || profileContext.usesLegacyIdentityStorage) {
            WorkManager.getInstance(context).cancelUniqueWork(LEGACY_PERIODIC_WORK_NAME)
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            WorkManager.getInstance(context).cancelAllWorkByTag(LEGACY_WORK_TAG)
        }
        scheduleNext(context, profileContext = profileContext, replace = true)
    }

    /** Cancel only the selected profile's queue. No profile can cancel another profile's work. */
    fun cancelBackground(context: Context, profileContext: ProfileContext? = activeProfile(context)) {
        if (profileContext == null) {
            cancelLegacyWork(context)
            return
        }
        cancelProfileWork(context, profileContext, removeNotifications = false)
    }

    /** Profile deletion also removes already-posted notifications and its private channel. */
    fun cancelProfile(context: Context, profileContext: ProfileContext) {
        cancelProfileWork(context, profileContext, removeNotifications = true)
    }

    private fun cancelProfileWork(
        context: Context,
        profileContext: ProfileContext,
        removeNotifications: Boolean
    ) {
        val app = context.applicationContext
        val workManager = WorkManager.getInstance(app)
        workManager.cancelUniqueWork(McProfileWorkPolicy.syncWorkName(profileContext.profileId.value))
        workManager.cancelAllWorkByTag(McProfileWorkPolicy.syncWorkTag(profileContext.profileId.value))
        if (profileContext.usesLegacyIdentityStorage) cancelLegacyWork(app)
        if (removeNotifications) {
            val notifications = app.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            notifications.cancel(McProfileWorkPolicy.incomingNotificationId(profileContext.profileId.value, profileContext.usesLegacyIdentityStorage))
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                notifications.deleteNotificationChannel(
                    McProfileWorkPolicy.incomingNotificationChannelId(profileContext.profileId.value, profileContext.usesLegacyIdentityStorage)
                )
            }
        }
        McLogger(app).info("WORK_PROFILE_CANCELLED profileId=${profileContext.profileId.value} notificationsRemoved=$removeNotifications")
    }

    private fun cancelLegacyWork(context: Context) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        workManager.cancelUniqueWork(WORK_NAME)
        workManager.cancelUniqueWork(LEGACY_PERIODIC_WORK_NAME)
        workManager.cancelAllWorkByTag(LEGACY_WORK_TAG)
    }

    /** Existing callers capture the active profile at enqueue time. */
    fun scheduleNext(context: Context, replace: Boolean = false) {
        scheduleNext(context, profileContext = activeProfile(context), replace = replace)
    }

    /** The supplied immutable context is serialized into WorkManager input. */
    fun scheduleNext(context: Context, profileContext: ProfileContext?, replace: Boolean = false) {
        if (profileContext != null) {
            val current = ProfileManager(SharedPreferencesProfileStore(context)).profileById(profileContext.profileId)
            if (current == null) {
                cancelProfile(context, profileContext)
                McLogger(context).warn("WORK_NOT_ENQUEUED reason=PROFILE_DELETED profileId=${profileContext.profileId.value}")
                return
            }
        }

        val repository = McRepository(context, profileContext)
        if (repository.isAppForeground()) {
            cancelBackground(context, profileContext)
            return
        }

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val fastInterval = repository.fastPollIntervalSeconds()
        if (fastInterval == null && repository.finishFastPollingIfExpired()) {
            McLogger(context).info("FAST_POLL_FINISHED source=BACKGROUND_SCHEDULER profileId=${profileContext?.profileId?.value ?: "legacy"}")
        }
        if (fastInterval != null && repository.recordFastPollInterval(fastInterval)) {
            McLogger(context).info("FAST_POLL_INTERVAL_CHANGED intervalSeconds=${fastInterval} source=BACKGROUND profileId=${profileContext?.profileId?.value ?: "legacy"}")
        }
        val delaySeconds = fastInterval?.toLong() ?: McSyncIntervalPolicy.backgroundDelaySeconds(
            screenInteractive = powerManager.isInteractive,
            minimizedSeconds = repository.minimizedIntervalSeconds(),
            closedSeconds = repository.closedIntervalSeconds()
        )
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val profileId = profileContext?.profileId?.value
        val requestBuilder = OneTimeWorkRequestBuilder<McSyncWorker>()
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setConstraints(constraints)
            .addTag(McProfileWorkPolicy.syncWorkTag(profileId))
        if (profileId != null) {
            requestBuilder.setInputData(workDataOf(McSyncWorker.KEY_PROFILE_ID to profileId))
        }
        val request = requestBuilder.build()
        val workName = McProfileWorkPolicy.syncWorkName(profileId)
        val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        McLogger(context).info(
            "WORK_ENQUEUED worker=McSyncWorker id=${request.id} profileId=${profileId ?: "legacy"} delaySeconds=$delaySeconds networkConstraint=CONNECTED policy=$policy"
        )
        WorkManager.getInstance(context).enqueueUniqueWork(workName, policy, request)
    }

    private fun activeProfile(context: Context): ProfileContext? =
        ProfileManager(SharedPreferencesProfileStore(context)).activeProfile()
}

internal object McProfileWorkPolicy {
    fun syncWorkName(profileId: String?): String =
        if (profileId == null) "mc_background_mail_sync_adaptive"
        else "mc_background_mail_sync_adaptive_profile_$profileId"

    fun syncWorkTag(profileId: String?): String =
        if (profileId == null) "mc_background_mail_sync_profiled"
        else "mc_background_mail_sync_profile_$profileId"

    fun incomingNotificationId(profileId: String?, legacyOwner: Boolean = false): Int =
        if (profileId == null || legacyOwner) 1001 else 1001 + (profileId.hashCode() and 0x3fffffff)

    fun incomingNotificationChannelId(profileId: String?, legacyOwner: Boolean = false): String =
        if (profileId == null || legacyOwner) "mc_incoming" else "mc_incoming_$profileId"
}

internal object McSyncIntervalPolicy {
    fun backgroundDelaySeconds(screenInteractive: Boolean, minimizedSeconds: Int, closedSeconds: Int): Long =
        if (screenInteractive) minimizedSeconds.coerceIn(5, 86400).toLong()
        else closedSeconds.coerceIn(60, 604800).toLong()
}
