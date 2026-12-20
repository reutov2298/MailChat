package ru.mailchat.app

import android.content.Context
import ru.mailchat.ut.adapters.gmail.GmailAdapter
import ru.mailchat.ut.adapters.gmail.GmailMessageLifecycle
import ru.mailchat.ut.adapters.gmail.GmailTransportUtGateway
import ru.mailchat.ut.adapters.gmail.GmailUtEnvelopeSigner
import ru.mailchat.ut.adapters.gmail.McAuthGmailAccessTokenProvider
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

/** Production UT composition. Gmail, P2P, and Audio are registered inside UT. */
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
        val identity = mcIdentityForProfile(app, profile)
        val repository = McRepository(app, profile)
        val gmailTransport = GmailTransport(app)
        val gmailSigner = object : GmailUtEnvelopeSigner {
            override fun senderEmail(): String = repository.myEmail()
            override fun publicKey(): String = identity.publicKey()
            override fun sign(canonicalPayload: ByteArray): String =
                McCrypto.sign(identity.keyPair(), canonicalPayload)
            override fun showTechnicalInfo(): Boolean = repository.showTechnicalInfoEnabled()
        }
        val gmailLifecycle = object : GmailMessageLifecycle {
            override suspend fun onPersisted(gmailMessageIds: List<String>, mcLabelId: String) {
                repository.setMcLabelId(mcLabelId)
                // Label/archive the exact Gmail messages only after UT has durably committed
                // the complete transfer. Removing INBOX preserves SPAM classification.
                val labelId = repository.mcLabelId().ifBlank {
                    gmailTransport.ensureMcLabel(accessToken).also(repository::setMcLabelId)
                }
                gmailMessageIds.forEach { gmailId ->
                    try {
                        val actualLabelId = gmailTransport.labelIncoming(accessToken, gmailId, labelId)
                        if (actualLabelId != labelId) repository.setMcLabelId(actualLabelId)
                    } catch (error: GmailTransport.GmailApiException) {
                        if (!GmailHistorySyncPolicy.isConfirmedDeletionStatus(error.statusCode)) throw error
                    }
                    repository.markProcessed(gmailId)
                }
                repository.removePendingHistoryIds(gmailMessageIds)
                repository.removeDeferredUtTransportMessages(gmailMessageIds)
            }
            override suspend fun onSent(gmailMessageId: String) {
                repository.markProcessed(gmailMessageId)
                repository.markSelfSentImported(gmailMessageId)
                repository.removePendingHistoryIds(listOf(gmailMessageId))
                repository.removeDeferredUtTransportMessages(listOf(gmailMessageId))
            }
        }
        val audioSettingsStore = AudioAdapterSettingsStore(app, profile)
        val factories = listOf(
            UtTransportAdapterFactory { _ ->
                GmailAdapter(
                    localNodeId = localNodeId,
                    tokenProvider = McAuthGmailAccessTokenProvider(app, profile),
                    gateway = GmailTransportUtGateway(gmailTransport, gmailSigner),
                    peerIdentityResolver = authenticator,
                    messageLifecycle = gmailLifecycle
                )
            },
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
