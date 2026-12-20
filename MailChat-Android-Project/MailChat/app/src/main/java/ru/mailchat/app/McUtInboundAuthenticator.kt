package ru.mailchat.app

import android.content.Context
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.api.IncomingTransfer
import ru.mailchat.ut.core.UtInboundAuthenticator
import ru.mailchat.ut.adapters.gmail.GmailPeerIdentityResolver
import ru.mailchat.ut.adapters.audio.AcousticMorseAudioAdapter
import ru.mailchat.ut.adapters.audio.AcousticHandshakeMessageCodec
import ru.mailchat.ut.adapters.audio.AcousticHandshakeMessage
import ru.mailchat.ut.adapters.audio.AcousticV2SessionRegistry
import ru.mailchat.ut.adapters.audio.AcousticFirstContactMessageCodec
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale

/** Binds transport-reported sender addresses to the owning profile's pinned Ed25519 peer keys. */
class McUtInboundAuthenticator(
    context: Context,
    profileContext: ProfileContext? = null,
    private val onRejected: (String) -> Unit = {}
) : UtInboundAuthenticator, GmailPeerIdentityResolver {
    private fun reject(reason: String): Boolean {
        onRejected(reason)
        return false
    }

    private val identity = mcIdentityForProfile(context.applicationContext, profileContext)
    private val repository = McRepository(context.applicationContext, profileContext)
    private val localNodeId = McUtNodeIdentity.local(context.applicationContext, profileContext)

    private fun publicKeyForNodeId(nodeId: String): String? =
        identity.trustedPeerIdentityForNodeId(nodeId)?.ed25519PublicKey

    override fun nodeIdForAddress(emailAddress: String): String? {
        val pinned = identity.trustedPeerPublicKey(emailAddress)
            ?: identity.peerKeyCandidate(emailAddress)
            ?: return null
        return runCatching { McUtNodeIdentity.fromPublicKey(pinned) }.getOrNull()
    }

    private fun authenticateAcousticApplicationPayload(payload: ByteArray, frame: UtFrame): Boolean {
        if (frame.recipientNodeId != localNodeId) return reject("acoustic_application_recipient_not_local")
        if (AcousticV2SessionRegistry.activeSession(localNodeId, frame.senderNodeId) == null) {
            return reject("acoustic_v2_session_not_connected")
        }
        val trusted = identity.trustedPeerIdentityForNodeId(frame.senderNodeId)
            ?: return reject("acoustic_application_sender_not_pinned")
        if (!McUtAcousticEnvelopeIdentityPolicy.matches(
                payload = payload,
                frameSenderNodeId = frame.senderNodeId,
                trustedEmail = trusted.email,
                trustedPublicKey = trusted.ed25519PublicKey
            )
        ) return reject("acoustic_application_identity_mismatch")
        val parsed = runCatching {
            McUtApplicationCodec.decode(
                payload = payload,
                ownEmail = repository.myEmail().trim().lowercase(Locale.ROOT),
                pinnedPublicKey = trusted.ed25519PublicKey,
                recipientEncryptionPrivateKey = identity.encryptionKeyPair().private,
                ownEncryptionPublicKey = identity.encryptionPublicKey()
            )
        }.getOrElse { error ->
            return reject("acoustic_application_signature_or_content_invalid_${error.javaClass.simpleName}")
        }
        if (parsed.sender != trusted.email || parsed.senderPublicKey != trusted.ed25519PublicKey) {
            return reject("acoustic_application_decoded_identity_mismatch")
        }
        if (!McUtAcousticEnvelopeIdentityPolicy.encryptionKeyMatches(
                parsed.senderEncryptionPublicKey,
                identity.trustedPeerEncryptionPublicKey(trusted.email)
            )
        ) return reject("acoustic_application_x25519_pinned_key_mismatch")
        return true
    }

    override fun authenticate(
        adapterId: String,
        endpoint: AdapterEndpoint,
        transfer: IncomingTransfer,
        frame: UtFrame
    ): Boolean {
        if (endpoint.adapterId != adapterId || endpoint.opaqueAddress.isBlank()) return reject("endpoint_identity_mismatch")
        if (transfer.senderNodeId != frame.senderNodeId || transfer.transferId != frame.transferId ||
            transfer.payload.isEmpty()
        ) return reject("transfer_metadata_mismatch")
        if (adapterId == AcousticMorseAudioAdapter.ADAPTER_ID) {
            if (endpoint.endpointId != frame.senderNodeId ||
                endpoint.opaqueAddress != frame.senderNodeId
            ) return reject("acoustic_endpoint_identity_mismatch")
            if (AcousticFirstContactMessageCodec.isMessage(transfer.payload)) {
                return reject("acoustic_legacy_first_contact_disabled_v2")
            }
            if (AcousticHandshakeMessageCodec.isMessage(transfer.payload)) {
                val knownPublicKey = publicKeyForNodeId(frame.senderNodeId)
                    ?: return reject("handshake_peer_key_not_pinned_node_${frame.senderNodeId.takeLast(16)}")
                val handshake = AcousticHandshakeMessageCodec.decode(
                    transfer.payload, frame.senderNodeId, frame.recipientNodeId
                ) ?: return reject("handshake_malformed_or_address_invalid")
                if (handshake.senderNodeId != frame.senderNodeId ||
                    handshake.recipientNodeId != localNodeId ||
                    handshake.senderPublicKey != knownPublicKey
                ) return reject("handshake_identity_or_pinned_key_mismatch")
                if (handshake.type != AcousticHandshakeMessage.Type.KEEPALIVE &&
                    handshake.type != AcousticHandshakeMessage.Type.KEEPALIVE_ACK
                ) return reject("acoustic_legacy_hello_disabled_v2")
                val activeSession = AcousticV2SessionRegistry.activeSession(localNodeId, frame.senderNodeId)
                    ?: return reject("acoustic_v2_session_not_connected")
                if (handshake.sessionId != activeSession.sessionId) {
                    return reject("acoustic_keepalive_session_mismatch")
                }
                val signatureValid = runCatching {
                    val publicKey = KeyFactory.getInstance("Ed25519", McCrypto.provider).generatePublic(
                        X509EncodedKeySpec(Base64.getDecoder().decode(knownPublicKey))
                    )
                    McCrypto.verify(publicKey, AcousticHandshakeMessageCodec.canonicalBytes(handshake), handshake.signature)
                }.getOrDefault(false)
                return if (signatureValid) true else reject("handshake_signature_invalid")
            }
            return authenticateAcousticApplicationPayload(transfer.payload, frame)
        }
        return if (nodeIdForAddress(endpoint.opaqueAddress) == frame.senderNodeId) true else reject("sender_address_not_pinned")
    }
}

