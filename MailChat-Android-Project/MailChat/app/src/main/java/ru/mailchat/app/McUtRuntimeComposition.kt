package ru.mailchat.app

import android.content.Context
import ru.mailchat.ut.adapters.gmail.GmailAdapter
import ru.mailchat.ut.adapters.gmail.McAuthGmailAccessTokenProvider
import ru.mailchat.ut.adapters.p2p.IpP2pAdapter
import ru.mailchat.ut.adapters.p2p.McP2pDiagnosticsBridge
import ru.mailchat.ut.work.DefaultUtRuntimeFactory
import ru.mailchat.ut.work.EncryptedUtEndpointDirectory
import ru.mailchat.ut.work.UtRuntimeFactoryRegistry
import ru.mailchat.ut.work.UtTransportAdapterFactory

/** Production composition for the two existing, non-relay transport paths. */
object McUtRuntimeComposition {
    fun install(context: Context) {
        val app = context.applicationContext
        val localNodeId = McUtNodeIdentity.local(app)
        val authenticator = McUtInboundAuthenticator(app)
        val logger = McLogger(app)
        val factories = listOf(
            UtTransportAdapterFactory { appContext ->
                GmailAdapter(
                    localNodeId = localNodeId,
                    tokenProvider = McAuthGmailAccessTokenProvider(appContext),
                    peerIdentityResolver = authenticator
                )
            },
            UtTransportAdapterFactory { _ ->
                val diagnostics = McP2PRuntime.diagnostics { logger.info(it) }
                IpP2pAdapter(localNodeId, McP2pDiagnosticsBridge(diagnostics))
            }
        )
        UtRuntimeFactoryRegistry.install(
            DefaultUtRuntimeFactory(
                localNodeId = localNodeId,
                authenticator = authenticator,
                adapterFactories = factories,
                endpointDirectoryFactory = { EncryptedUtEndpointDirectory(it) }
            )
        )
    }
}
