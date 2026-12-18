package ru.mailchat.ut.work

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.core.UtDispatchScheduler
import java.util.concurrent.TimeUnit

/** WorkManager-backed, per-transfer unique scheduling. No periodic polling is used. */
class WorkManagerUtDispatchScheduler(context: Context) : UtDispatchScheduler {
    private val workManager = WorkManager.getInstance(context.applicationContext)

    override fun enqueue(transferId: TransferId, delayMs: Long, replaceExisting: Boolean) {
        val request = OneTimeWorkRequestBuilder<UtDispatchWorker>()
            .setInputData(workDataOf(UtDispatchWorker.KEY_TRANSFER_ID to transferId.value))
            .addTag(DISPATCH_TAG)
            .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .build()
        val policy = if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        workManager.enqueueUniqueWork(workName(transferId), policy, request)
    }

    override fun cancel(transferId: TransferId) {
        workManager.cancelUniqueWork(workName(transferId))
    }

    companion object {
        internal const val DISPATCH_TAG = "ut-dispatch"
        internal fun workName(transferId: TransferId) = "ut-dispatch-${transferId.value}"

        fun cancelPending(context: Context) {
            val workManager = WorkManager.getInstance(context.applicationContext)
            workManager.cancelAllWorkByTag(DISPATCH_TAG)
            workManager.cancelUniqueWork("ut-outbox-recovery")
        }

        fun enqueueRecovery(context: Context) {
            val request = OneTimeWorkRequestBuilder<UtRecoveryWorker>()
                .addTag("ut-recovery")
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "ut-outbox-recovery",
                ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
