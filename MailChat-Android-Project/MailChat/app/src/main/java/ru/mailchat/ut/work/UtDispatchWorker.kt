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
        val rawProfileId = inputData.getString(KEY_PROFILE_ID)
        if (rawProfileId != null && !isCanonicalProfileId(rawProfileId)) return Result.failure()
        val provider = applicationContext as? UtRuntimeProvider ?: return Result.failure()
        val runtime = provider.getOrCreateUtRuntime(rawProfileId) ?: return Result.failure()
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
        const val KEY_PROFILE_ID = "mc_profile_id"
    }
}

class UtRecoveryWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val rawProfileId = inputData.getString(KEY_PROFILE_ID)
        if (rawProfileId != null && !isCanonicalProfileId(rawProfileId)) return Result.failure()
        val provider = applicationContext as? UtRuntimeProvider ?: return Result.failure()
        val runtime = provider.getOrCreateUtRuntime(rawProfileId) ?: return Result.failure()
        return try {
            runtime.start(AdapterContext(applicationContext))
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val KEY_PROFILE_ID = "mc_profile_id"
    }
}

private fun isCanonicalProfileId(value: String): Boolean =
    runCatching { java.util.UUID.fromString(value).toString() == value.lowercase() }.getOrDefault(false)
