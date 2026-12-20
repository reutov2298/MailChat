package ru.mailchat.app

import android.content.Context
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.api.IncomingTransfer
import ru.mailchat.ut.core.UtInboundAuthenticator
import ru.mailchat.ut.adapters.gmail.GmailPeerIdentityResolver
import ru.mailchat.ut.adapters.audio.AcousticMorseAudioAdapter
import ru.mailchat.ut.adapters.audio.AcousticHandshakeMessageCodec
import ru.mailchat.ut.adapters.audio.AcousticFirstContactMessageCodec
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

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
                val message = AcousticFirstContactMessageCodec.decode(transfer.payload) ?: return reject("first_contact_malformed")
                val localEmail = repository.myEmail().trim().lowercase(java.util.Locale.ROOT)
                val now = System.currentTimeMillis()
                val broadcastOffer = message.type == AcousticFirstContactMessageCodec.Type.KEY_OFFER &&
                    message.recipientEmail == "*" &&
                    message.recipientNodeId == AcousticFirstContactMessageCodec.BROADCAST_NODE_ID
                if (message.senderNodeId != frame.senderNodeId) return reject("first_contact_sender_node_mismatch")
                if (message.recipientEmail != localEmail && !broadcastOffer) return reject("first_contact_recipient_email_mismatch")
                if (!isAcousticFirstContactRecipientValid(message, frame.recipientNodeId, localEmail, localNodeId)) {
                    return reject("first_contact_recipient_node_mismatch")
                }
                if (frame.createdAtMs > now + 60_000L) return reject("first_contact_created_in_future")
                if (frame.expiresAtMs < now) return reject("first_contact_expired")
                if (now - frame.createdAtMs > 5 * 60_000L) return reject("first_contact_too_old")
                val pinned = identity.trustedPeerPublicKey(message.senderEmail)
                if (pinned != null && pinned != message.ed25519PublicKey) return reject("first_contact_pinned_key_changed")
                val signatureValid = runCatching {
                    val publicKey = KeyFactory.getInstance("Ed25519", McCrypto.provider).generatePublic(
                        X509EncodedKeySpec(Base64.getDecoder().decode(message.ed25519PublicKey))
                    )
                    McUtNodeIdentity.fromPublicKey(message.ed25519PublicKey) == frame.senderNodeId &&
                        McCrypto.verify(publicKey, AcousticFirstContactMessageCodec.canonicalBytes(message), message.signature)
                }.getOrDefault(false)
                return if (signatureValid) true else reject("first_contact_signature_invalid")
            }
            if (!AcousticHandshakeMessageCodec.isMessage(transfer.payload)) {
                return reject("acoustic_payload_unrecognized_bytes_${transfer.payload.size}")
            }
            val knownPublicKey = publicKeyForNodeId(frame.senderNodeId)
                ?: return reject("handshake_peer_key_not_pinned_node_${frame.senderNodeId.takeLast(16)}")
            val handshake = AcousticHandshakeMessageCodec.decode(transfer.payload, frame.senderNodeId, frame.recipientNodeId)
                ?: return reject("handshake_malformed_or_address_invalid")
            if (handshake.senderNodeId != frame.senderNodeId ||
                handshake.recipientNodeId != localNodeId ||
                handshake.senderPublicKey != knownPublicKey
            ) return reject("handshake_identity_or_pinned_key_mismatch")
            val signatureValid = runCatching {
                val publicKey = KeyFactory.getInstance("Ed25519", McCrypto.provider).generatePublic(
                    X509EncodedKeySpec(Base64.getDecoder().decode(knownPublicKey))
                )
                McCrypto.verify(publicKey, AcousticHandshakeMessageCodec.canonicalBytes(handshake), handshake.signature)
            }.getOrDefault(false)
            return if (signatureValid) true else reject("handshake_signature_invalid")
        }
        return if (nodeIdForAddress(endpoint.opaqueAddress) == frame.senderNodeId) true else reject("sender_address_not_pinned")
    }
}


/**
 * UT normalizes an adapter-approved broadcast recipient alias to the local node ID
 * before authentication. The signed KEY_OFFER still carries the reserved broadcast
 * node ID; accept that one narrowly-scoped mapping without weakening directed packets.
 */
internal fun isAcousticFirstContactRecipientValid(
    message: AcousticFirstContactMessageCodec.Message,
    frameRecipientNodeId: String,
    localEmail: String,
    localNodeId: String
): Boolean {
    val broadcastOffer = message.type == AcousticFirstContactMessageCodec.Type.KEY_OFFER &&
        message.recipientEmail == "*" &&
        message.recipientNodeId == AcousticFirstContactMessageCodec.BROADCAST_NODE_ID
    val directedOffer = message.type == AcousticFirstContactMessageCodec.Type.KEY_OFFER &&
        message.recipientEmail == localEmail &&
        message.recipientNodeId == McUtNodeIdentity.forGmailAddress(localEmail)

    // UT maps adapter-approved bootstrap aliases to localNodeId before this check.
    // Validate the signed envelope independently, then require the normalized frame target.
    val validSignedRecipient = when (message.type) {
        AcousticFirstContactMessageCodec.Type.KEY_OFFER -> broadcastOffer || directedOffer
        AcousticFirstContactMessageCodec.Type.KEY_ACK,
        AcousticFirstContactMessageCodec.Type.KEY_CONFIRM ->
            message.recipientEmail == localEmail && message.recipientNodeId == localNodeId
    }
    return validSignedRecipient && frameRecipientNodeId == localNodeId
}
