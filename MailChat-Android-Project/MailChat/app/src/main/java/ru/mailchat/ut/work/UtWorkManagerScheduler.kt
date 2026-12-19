package ru.mailchat.ut.work

import android.content.Context
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import ru.mailchat.app.ProfileContext
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.core.UtDispatchScheduler
import java.util.concurrent.TimeUnit

/** Selects both the active profile and the legacy owner for startup outbox recovery. */
internal object UtRecoveryProfilePolicy {
    fun profilesToRecover(active: ProfileContext, legacyOwner: ProfileContext?): List<ProfileContext> =
        buildList {
            add(active)
            if (legacyOwner != null && legacyOwner.profileId != active.profileId) add(legacyOwner)
        }
}

/** WorkManager-backed dispatch queue. Each transfer belongs to one profile namespace. */
class WorkManagerUtDispatchScheduler(
    context: Context,
    private val profileContext: ProfileContext? = null
) : UtDispatchScheduler {
    private val appContext = context.applicationContext
    private val workManager = WorkManager.getInstance(appContext)

    override fun enqueue(transferId: TransferId, delayMs: Long, replaceExisting: Boolean) {
        val request = OneTimeWorkRequestBuilder<UtDispatchWorker>()
            .setInputData(dispatchInputData(transferId, profileContext))
            .addTag(DISPATCH_TAG)
            .apply { profileContext?.let { addTag(profileTag(it)) } }
            .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .build()
        val policy = if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        workManager.enqueueUniqueWork(workName(transferId, profileContext), policy, request)
    }

    override fun cancel(transferId: TransferId) {
        workManager.cancelUniqueWork(workName(transferId, profileContext))
    }

    companion object {
        internal const val DISPATCH_TAG = "ut-dispatch"
        internal const val RECOVERY_TAG = "ut-recovery"

        internal fun workName(transferId: TransferId): String =
            dispatchWorkName(transferId, null)

        internal fun workName(transferId: TransferId, profileContext: ProfileContext?): String =
            dispatchWorkName(transferId, profileContext)

        internal fun dispatchWorkName(transferId: TransferId, profileContext: ProfileContext?): String {
            val profile = profileContext?.takeUnless { it.usesLegacyIdentityStorage }
                ?.let { "${it.profileId.value}-" }.orEmpty()
            return "ut-dispatch-$profile${transferId.value}"
        }

        internal fun recoveryWorkName(profileContext: ProfileContext?): String {
            val profile = profileContext?.takeUnless { it.usesLegacyIdentityStorage }
                ?.let { "-${it.profileId.value}" }.orEmpty()
            return "ut-outbox-recovery$profile"
        }

        internal fun profileTag(profileContext: ProfileContext): String =
            "ut-profile-${profileContext.profileId.value}"

        private fun dispatchInputData(
            transferId: TransferId,
            profileContext: ProfileContext?
        ): Data = Data.Builder()
            .putString(UtDispatchWorker.KEY_TRANSFER_ID, transferId.value)
            .apply { profileContext?.let { putString(UtDispatchWorker.KEY_PROFILE_ID, it.profileId.value) } }
            .build()

        fun cancelProfile(context: Context, profileContext: ProfileContext) {
            val workManager = WorkManager.getInstance(context.applicationContext)
            workManager.cancelAllWorkByTag(profileTag(profileContext))
                .result.get(30, TimeUnit.SECONDS)
            workManager.cancelUniqueWork(recoveryWorkName(profileContext))
                .result.get(30, TimeUnit.SECONDS)
        }

        /** Global kill switch: cancels both current profile-scoped and pre-migration UT jobs. */
        fun cancelPending(context: Context) {
            val workManager = WorkManager.getInstance(context.applicationContext)
            workManager.cancelAllWorkByTag(DISPATCH_TAG)
            workManager.cancelAllWorkByTag(RECOVERY_TAG)
            workManager.cancelUniqueWork("ut-outbox-recovery")
        }

        fun enqueueRecovery(context: Context, profileContext: ProfileContext?) {
            val request = OneTimeWorkRequestBuilder<UtRecoveryWorker>()
                .setInputData(
                    Data.Builder().apply {
                        profileContext?.let { putString(UtRecoveryWorker.KEY_PROFILE_ID, it.profileId.value) }
                    }.build()
                )
                .addTag(RECOVERY_TAG)
                .apply { profileContext?.let { addTag(profileTag(it)) } }
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                recoveryWorkName(profileContext),
                ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
