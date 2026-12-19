package ru.mailchat.app

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import ru.mailchat.ut.api.AdapterContext
import ru.mailchat.ut.core.UtRuntime
import ru.mailchat.ut.work.UtRuntimeFactoryRegistry
import ru.mailchat.ut.work.UtRuntimeProvider
import ru.mailchat.ut.work.WorkManagerUtDispatchScheduler

/**
 * Application composition host for UT. The adapter factory is installed lazily
 * only after explicit opt-in; default-off leaves legacy MC startup untouched.
 */
class McApplication : Application(), UtRuntimeProvider {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var runtime: UtRuntime? = null

    override fun onCreate() {
        super.onCreate()
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) {
            WorkManagerUtDispatchScheduler.cancelPending(applicationContext)
            return
        }
        applicationScope.launch {
            try {
                if (ensureUtRuntimeStarted() != null) {
                    WorkManagerUtDispatchScheduler.enqueueRecovery(applicationContext)
                }
            } catch (error: Exception) {
                // A failed opt-in must never create a startup crash loop.
                McUtFeatureFlags.setRuntimeEnabled(applicationContext, false)
                WorkManagerUtDispatchScheduler.cancelPending(applicationContext)
                val previous = synchronized(this@McApplication) {
                    runtime.also { runtime = null }
                }
                try { previous?.stop() } catch (_: Exception) { }
                android.util.Log.e("MC_UT", "UT startup failed; runtime was automatically disabled", error)
            }
        }
    }

    override fun getOrCreateUtRuntime(): UtRuntime? {
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) return null
        return synchronized(this) {
            runtime ?: run {
                McUtRuntimeComposition.install(applicationContext)
                UtRuntimeFactoryRegistry.create(applicationContext)?.also { runtime = it }
            }
        }
    }

    suspend fun ensureUtRuntimeStarted(): UtRuntime? {
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) return null
        val activeRuntime = getOrCreateUtRuntime() ?: return null
        activeRuntime.start(AdapterContext(applicationContext))
        return activeRuntime
    }

    /** Runtime kill switch. Outbox files remain durable and are recovered on re-enable. */
    suspend fun setUtRuntimeEnabled(enabled: Boolean): Boolean {
        if (!McUtFeatureFlags.setRuntimeEnabled(applicationContext, enabled)) return false
        if (enabled) {
            try {
                val activeRuntime = ensureUtRuntimeStarted()
                    ?: throw IllegalStateException("UT Runtime factory returned null")
                WorkManagerUtDispatchScheduler.enqueueRecovery(applicationContext)
                return true
            } catch (error: Exception) {
                // Roll back the persisted flag before returning to the UI.
                McUtFeatureFlags.setRuntimeEnabled(applicationContext, false)
                WorkManagerUtDispatchScheduler.cancelPending(applicationContext)
                val previous = synchronized(this) {
                    runtime.also { runtime = null }
                }
                try { previous?.stop() } catch (_: Exception) { }
                android.util.Log.e("MC_UT", "UT enable failed; setting rolled back", error)
                return false
            }
        }
        WorkManagerUtDispatchScheduler.cancelPending(applicationContext)
        val previous = synchronized(this) {
            runtime.also { runtime = null }
        }
        previous?.stop()
        return true
    }
}
