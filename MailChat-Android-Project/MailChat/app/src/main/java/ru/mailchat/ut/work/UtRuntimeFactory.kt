package ru.mailchat.ut.work

import android.content.Context
import ru.mailchat.ut.core.UtRuntime

/** Builds the application-scoped runtime with its registered production adapters. */
fun interface UtRuntimeFactory {
    fun create(applicationContext: Context): UtRuntime
}

/** Installed by the app composition root once real adapters are available. */
object UtRuntimeFactoryRegistry {
    @Volatile
    private var installedFactory: UtRuntimeFactory? = null

    fun install(factory: UtRuntimeFactory) {
        installedFactory = factory
    }

    fun create(applicationContext: Context): UtRuntime? =
        installedFactory?.create(applicationContext.applicationContext)
}

/** Implemented by the Application so workers share the same runtime instance. */
interface UtRuntimeProvider {
    fun getOrCreateUtRuntime(): UtRuntime?
}
