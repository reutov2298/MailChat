package ru.mailchat.app

import android.content.Context
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.adapters.gmail.GmailAdapter
import ru.mailchat.ut.adapters.gmail.McAuthGmailAccessTokenProvider
import ru.mailchat.ut.adapters.p2p.IpP2pAdapter
import ru.mailchat.ut.adapters.p2p.McP2pDiagnosticsBridge
import ru.mailchat.ut.core.UtRuntime
import ru.mailchat.ut.work.DefaultUtRuntimeFactory
import ru.mailchat.ut.work.EncryptedUtEndpointDirectory
import ru.mailchat.ut.work.UtRuntimeFactory
import ru.mailchat.ut.work.UtRuntimeFactoryRegistry
import ru.mailchat.ut.work.UtTransportAdapterFactory

/** Production composition for the two existing, non-relay transport paths. */
object McUtRuntimeComposition {
    /** Called when MC has explicitly pinned a peer key; Gmail address is then bound to that node ID. */
    fun registerGmailPeer(context: Context, peerEmail: String, profileContext: ProfileContext? = null): String? {
        val app = context.applicationContext
        val normalized = peerEmail.trim().lowercase(java.util.Locale.ROOT)
        val publicKey = try {
            mcIdentityForProfile(app, profileContext).trustedPeerPublicKey(normalized)
        } catch (error: IllegalArgumentException) {
            // Old chat records may contain non-address placeholders; they are not UT peers.
            android.util.Log.w("MC_UT", "Skipping saved chat with invalid peer address during route restore")
            null
        } ?: return null
        val nodeId = McUtNodeIdentity.fromPublicKey(publicKey)
        if (McUtFeatureFlags.isRuntimeEnabled(app)) {
            EncryptedUtEndpointDirectory(app, profileContext).put(
                nodeId,
                AdapterEndpoint(GmailAdapter.ADAPTER_ID, nodeId, normalized)
            )
        }
        return nodeId
    }

    fun removeGmailPeer(
        context: Context,
        peerEmail: String,
        previouslyPinnedPublicKey: String? = null,
        profileContext: ProfileContext? = null
    ): Boolean {
        val app = context.applicationContext
        val normalized = peerEmail.trim().lowercase(java.util.Locale.ROOT)
        val publicKey = previouslyPinnedPublicKey
            ?: mcIdentityForProfile(app, profileContext).trustedPeerPublicKey(normalized)
            ?: return false
        val nodeId = McUtNodeIdentity.fromPublicKey(publicKey)
        return EncryptedUtEndpointDirectory(app, profileContext).remove(nodeId, GmailAdapter.ADAPTER_ID, nodeId)
    }

    /** Installs a stateless builder; every call receives the immutable profile owner. */
    fun install(context: Context) {
        val app = context.applicationContext
        UtRuntimeFactoryRegistry.install(UtRuntimeFactory { _, profile ->
            createRuntime(app, profile)
        })
    }

    private fun createRuntime(app: Context, profile: ProfileContext): UtRuntime {
        McRepository(app, profile).chats().forEach { chat -> registerGmailPeer(app, chat.email, profile) }
        val localNodeId = McUtNodeIdentity.local(app, profile)
        val authenticator = McUtInboundAuthenticator(app, profile)
        val gmailTransport = GmailTransport()
        val gmailSigner = McGmailUtEnvelopeSigner(app, profile)
        val gmailLifecycle = McGmailUtMessageLifecycle(app, gmailTransport, profile)
        val logger = McLogger(app)
        val factories = listOf(
            UtTransportAdapterFactory { appContext ->
                GmailAdapter(
                    localNodeId = localNodeId,
                    tokenProvider = McAuthGmailAccessTokenProvider(appContext, profile),
                    gateway = ru.mailchat.ut.adapters.gmail.GmailTransportUtGateway(gmailTransport, gmailSigner),
                    peerIdentityResolver = authenticator,
                    messageLifecycle = gmailLifecycle
                )
            },
            UtTransportAdapterFactory { _ ->
                val diagnostics = McP2PRuntime.diagnostics(profile) { logger.info(it) }
                IpP2pAdapter(localNodeId, McP2pDiagnosticsBridge(diagnostics))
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
