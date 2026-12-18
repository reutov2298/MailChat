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
        McUtRuntimeComposition.install(applicationContext)
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) return
        val activeRuntime = getOrCreateUtRuntime() ?: return
        applicationScope.launch {
            activeRuntime.start(AdapterContext(applicationContext))
        }
        WorkManagerUtDispatchScheduler.enqueueRecovery(applicationContext)
    }

    override fun getOrCreateUtRuntime(): UtRuntime? = synchronized(this) {
        runtime ?: UtRuntimeFactoryRegistry.create(applicationContext)?.also { runtime = it }
    }

    fun gmailUtAdapter(): ru.mailchat.ut.adapters.gmail.GmailAdapter? =
        getOrCreateUtRuntime()?.adapter(ru.mailchat.ut.adapters.gmail.GmailAdapter.ADAPTER_ID)
            as? ru.mailchat.ut.adapters.gmail.GmailAdapter
}
