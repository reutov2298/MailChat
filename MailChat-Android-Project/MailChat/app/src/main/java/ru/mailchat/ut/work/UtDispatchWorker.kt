package ru.mailchat.ut.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import ru.mailchat.ut.api.AdapterContext
import ru.mailchat.ut.api.TransferId
import kotlinx.coroutines.CancellationException

class UtDispatchWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val rawId = inputData.getString(KEY_TRANSFER_ID) ?: return Result.failure()
        val transferId = runCatching { TransferId(rawId) }.getOrElse { return Result.failure() }
        val provider = applicationContext as? UtRuntimeProvider ?: return Result.failure()
        val runtime = provider.getOrCreateUtRuntime() ?: return Result.retry()
        return try {
            runtime.start(AdapterContext(applicationContext), schedulePendingWork = false)
            runtime.dispatchFromWorker(transferId)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val KEY_TRANSFER_ID = "ut_transfer_id"
    }
}

class UtRecoveryWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val provider = applicationContext as? UtRuntimeProvider ?: return Result.failure()
        val runtime = provider.getOrCreateUtRuntime() ?: return Result.retry()
        return try {
            runtime.start(AdapterContext(applicationContext))
            runtime.schedulePendingTransfers()
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
