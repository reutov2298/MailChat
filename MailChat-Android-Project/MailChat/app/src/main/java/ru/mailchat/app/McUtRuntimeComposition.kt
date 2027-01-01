package ru.mailchat.app

import android.content.Context
import ru.mailchat.ut.adapters.gmail.GmailAdapter
import ru.mailchat.ut.adapters.gmail.GmailMessageLifecycle
import ru.mailchat.ut.adapters.gmail.GmailTransportUtGateway
import ru.mailchat.ut.adapters.gmail.GmailUtEnvelopeSigner
import ru.mailchat.ut.adapters.gmail.McAuthGmailAccessTokenProvider
import ru.mailchat.ut.adapters.p2p.IpP2pAdapter
import ru.mailchat.ut.adapters.audio.DmtOfdmAudioAdapter
import ru.mailchat.ut.adapters.audio.AcousticCallsignCodec
import ru.mailchat.ut.adapters.audio.AcousticLocalIdentity
import ru.mailchat.ut.adapters.audio.AudioAdapterSettingsStore
import ru.mailchat.ut.adapters.p2p.McP2pDiagnosticsBridge
import ru.mailchat.ut.core.UtRuntime
import ru.mailchat.ut.work.DefaultUtRuntimeFactory
import ru.mailchat.ut.work.EncryptedUtEndpointDirectory
import ru.mailchat.ut.work.UtRuntimeFactory
import ru.mailchat.ut.work.UtRuntimeFactoryRegistry
import ru.mailchat.ut.work.UtTransportAdapterFactory
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.KeyAgreement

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
        val logger = McLogger(app)
        val authenticator = McUtInboundAuthenticator(app, profile) { reason ->
            logger.warn("UT_INBOUND_AUTH_REJECTED reason=$reason")
        }
        val identity = mcIdentityForProfile(app, profile)
        val repository = McRepository(app, profile)
        val acousticIdentityProvider: () -> AcousticLocalIdentity = {
            AcousticLocalIdentity(
                email = repository.myEmail().trim().lowercase(java.util.Locale.ROOT),
                nodeId = localNodeId,
                ed25519PublicKey = identity.publicKey(),
                x25519PublicKey = identity.encryptionPublicKey(),
                sign = { payload -> McCrypto.sign(identity.keyPair(), payload) },
                verify = { encodedKey, payload, signature ->
                    runCatching {
                        val publicKey = KeyFactory.getInstance("Ed25519", McCrypto.provider)
                            .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(encodedKey)))
                        McCrypto.verify(publicKey, payload, signature)
                    }.getOrDefault(false)
                },
                deriveSharedSecret = { encodedKey ->
                    val peerKey = KeyFactory.getInstance("X25519", McCrypto.provider)
                        .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(encodedKey)))
                    KeyAgreement.getInstance("X25519", McCrypto.provider).run {
                        init(identity.encryptionKeyPair().private)
                        doPhase(peerKey, true)
                        generateSecret()
                    }
                },
                validateX25519PublicKey = { encodedKey ->
                    runCatching {
                        val encoded = Base64.getDecoder().decode(encodedKey)
                        val key = KeyFactory.getInstance("X25519", McCrypto.provider)
                            .generatePublic(X509EncodedKeySpec(encoded))
                        encoded.size == 44 && key.encoded.contentEquals(encoded)
                    }.getOrDefault(false)
                },
                trustedPeerEd25519PublicKey = identity::trustedPeerPublicKey,
                trustedPeerX25519PublicKey = identity::trustedPeerEncryptionPublicKey,
                trustedPeerIdentityForNodeId = { nodeId ->
                    identity.trustedPeerIdentityForNodeId(nodeId)?.let { it.email to it.ed25519PublicKey }
                },
                pinPeerKeysAfterConfirmation = identity::pinPeerKeysAfterAcousticConfirmation,
                ensurePeerChat = repository::ensureChat
            )
        }
        logger.info(
            "UT_RUNTIME_CRYPTO_IDENTITY profileId=${profile.profileId.value} " +
                "localNodeId=$localNodeId ed25519Fingerprint=${McPeerTrustPolicy.fingerprint(identity.publicKey())}"
        )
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
                gmailMessageIds.forEach(repository::markProcessed)
                repository.removePendingHistoryIds(gmailMessageIds)
                repository.removeDeferredUtTransportMessages(gmailMessageIds)
            }
            override suspend fun onTransferPersisted(
                senderNodeId: String,
                transferId: String,
                gmailMessageIds: List<String>,
                mcLabelId: String
            ) {
                repository.markGmailUtTransferPersisted(senderNodeId, transferId, gmailMessageIds, mcLabelId)
            }
            override suspend fun isTransferPersisted(senderNodeId: String, transferId: String): Boolean =
                repository.isGmailUtTransferPersisted(senderNodeId, transferId)

            override suspend fun onTransferPending(
                senderNodeId: String,
                transferId: String,
                gmailMessageIds: List<String>
            ) {
                repository.savePendingGmailUtTransfer(senderNodeId, transferId, gmailMessageIds)
            }

            override suspend fun pendingMessageIds(senderNodeId: String, transferId: String): List<String> =
                repository.pendingGmailUtTransferMessageIds(senderNodeId, transferId)

            override suspend fun onSent(gmailMessageId: String) {
                repository.markProcessed(gmailMessageId)
                repository.markSelfSentImported(gmailMessageId)
                repository.removePendingHistoryIds(listOf(gmailMessageId))
                repository.removeDeferredUtTransportMessages(listOf(gmailMessageId))
            }
        }
        val audioSettingsStore = AudioAdapterSettingsStore(app, profile)
        val selection = UtAdapterSelectionStore(app, profile).load()
        val audioEnabled = audioSettingsStore.load().enabled
        val factories = buildList {
            if (selection.gmailEnabled) add(UtTransportAdapterFactory { _ ->
                GmailAdapter(
                    localNodeId = localNodeId,
                    tokenProvider = McAuthGmailAccessTokenProvider(app, profile),
                    gateway = GmailTransportUtGateway(gmailTransport, gmailSigner),
                    peerIdentityResolver = authenticator,
                    messageLifecycle = gmailLifecycle
                )
            })
            if (selection.p2pEnabled) add(UtTransportAdapterFactory { _ ->
                val diagnostics = McP2PRuntime.diagnostics(profile) { logger.info(it) }
                IpP2pAdapter(localNodeId, McP2pDiagnosticsBridge(diagnostics))
            })
            if (audioEnabled) add(UtTransportAdapterFactory { _ ->
                // v2 discovery is an identity callsign, not a broadcast KEY_OFFER.
                // The full Ed25519 public key is announced independently of email.
                val beaconProvider: (() -> ByteArray)? = {
                    AcousticCallsignCodec.encode(identity.publicKey())
                }
                DmtOfdmAudioAdapter(
                    localNodeId = localNodeId,
                    settingsProvider = { audioSettingsStore.load() },
                    discoveryBeaconProvider = beaconProvider,
                    localIdentityProvider = acousticIdentityProvider
                )
            })
        }
        val runtime = DefaultUtRuntimeFactory(
            localNodeId = localNodeId,
            authenticator = authenticator,
            adapterFactories = factories,
            endpointDirectoryFactory = { EncryptedUtEndpointDirectory(it, profile) }
        ).create(app, profile)
        (runtime.adapter(DmtOfdmAudioAdapter.ADAPTER_ID) as? DmtOfdmAudioAdapter)
            ?.configureKeepaliveSubmitter { transfer -> runtime.submit(transfer) }
        return runtime
    }
}
