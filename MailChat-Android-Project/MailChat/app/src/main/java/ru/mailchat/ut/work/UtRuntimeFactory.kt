package ru.mailchat.ut.work

import android.content.Context
import ru.mailchat.app.ProfileContext
import ru.mailchat.ut.core.UtRuntime

/** Builds a runtime for one immutable profile context. */
fun interface UtRuntimeFactory {
    fun create(applicationContext: Context, profileContext: ProfileContext): UtRuntime
}

/** Stateless factory installed by the app composition root. */
object UtRuntimeFactoryRegistry {
    @Volatile
    private var installedFactory: UtRuntimeFactory? = null

    fun install(factory: UtRuntimeFactory) {
        installedFactory = factory
    }

    fun create(applicationContext: Context, profileContext: ProfileContext): UtRuntime? =
        installedFactory?.create(applicationContext.applicationContext, profileContext)
}

/** Implemented by the Application so workers resolve only the requested profile. */
interface UtRuntimeProvider {
    /** A null ID is reserved for legacy jobs created before profile scoping. */
    fun getOrCreateUtRuntime(profileId: String?): UtRuntime?
}
