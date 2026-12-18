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
 * Application composition host for UT. The factory is installed by the adapter
 * composition layer; until then legacy MC transport startup remains unchanged.
 */
class McApplication : Application(), UtRuntimeProvider {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var runtime: UtRuntime? = null

    override fun onCreate() {
        super.onCreate()
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) return
        applicationScope.launch {
            if (ensureUtRuntimeStarted() != null) {
                WorkManagerUtDispatchScheduler.enqueueRecovery(applicationContext)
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
}
