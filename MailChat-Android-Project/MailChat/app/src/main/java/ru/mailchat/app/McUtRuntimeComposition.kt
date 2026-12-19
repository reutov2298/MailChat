package ru.mailchat.app

import android.content.Context
import ru.mailchat.ut.adapters.p2p.IpP2pAdapter
import ru.mailchat.ut.adapters.audio.AcousticMorseAudioAdapter
import ru.mailchat.ut.adapters.audio.AudioAdapterSettingsStore
import ru.mailchat.ut.adapters.p2p.McP2pDiagnosticsBridge
import ru.mailchat.ut.core.UtRuntime
import ru.mailchat.ut.work.DefaultUtRuntimeFactory
import ru.mailchat.ut.work.EncryptedUtEndpointDirectory
import ru.mailchat.ut.work.UtRuntimeFactory
import ru.mailchat.ut.work.UtRuntimeFactoryRegistry
import ru.mailchat.ut.work.UtTransportAdapterFactory

/** Production UT composition. Provider-specific adapters are registered here and remain isolated from MC. */
object McUtRuntimeComposition {
    /** Installs a stateless builder; every call receives the immutable profile owner. */
    fun install(context: Context) {
        val app = context.applicationContext
        UtRuntimeFactoryRegistry.install(UtRuntimeFactory { _, profile ->
            createRuntime(app, profile)
        })
    }

    private fun createRuntime(app: Context, profile: ProfileContext): UtRuntime {
        val localNodeId = McUtNodeIdentity.local(app, profile)
        val authenticator = McUtInboundAuthenticator(app, profile)
        val logger = McLogger(app)
        val audioSettingsStore = AudioAdapterSettingsStore(app, profile)
        val factories = listOf(
            UtTransportAdapterFactory { _ ->
                val diagnostics = McP2PRuntime.diagnostics(profile) { logger.info(it) }
                IpP2pAdapter(localNodeId, McP2pDiagnosticsBridge(diagnostics))
            },
            UtTransportAdapterFactory { _ ->
                AcousticMorseAudioAdapter(localNodeId) { audioSettingsStore.load() }
            }
        )
        return DefaultUtRuntimeFactory(
            localNodeId = localNodeId,
            authenticator = authenticator,
            adapterFactories = factories,
            endpointDirectoryFactory = { EncryptedUtEndpointDirectory(it, profile) }
        ).create(app, profile)
    }
}
