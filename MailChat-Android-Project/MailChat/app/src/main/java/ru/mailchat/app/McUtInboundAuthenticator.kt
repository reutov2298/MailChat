package ru.mailchat.app

import android.content.Context
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.core.UtInboundAuthenticator
import ru.mailchat.ut.adapters.gmail.GmailPeerIdentityResolver
import ru.mailchat.ut.adapters.audio.AcousticMorseAudioAdapter
import ru.mailchat.ut.adapters.audio.AcousticHandshakeMessageCodec
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** Binds transport-reported sender addresses to the owning profile's pinned Ed25519 peer keys. */
class McUtInboundAuthenticator(
    context: Context,
    profileContext: ProfileContext? = null
) : UtInboundAuthenticator, GmailPeerIdentityResolver {
    private val identity = mcIdentityForProfile(context.applicationContext, profileContext)
    private val repository = McRepository(context.applicationContext, profileContext)
    private val localNodeId = McUtNodeIdentity.local(context.applicationContext, profileContext)

    private fun publicKeyForNodeId(nodeId: String): String? =
        repository.chats().firstNotNullOfOrNull { chat ->
            val publicKey = identity.trustedPeerPublicKey(chat.email)
                ?: identity.peerKeyCandidate(chat.email)
            if (!publicKey.isNullOrBlank() &&
                runCatching { McUtNodeIdentity.fromPublicKey(publicKey) == nodeId }.getOrDefault(false)
            ) publicKey else null
        }

    override fun nodeIdForAddress(emailAddress: String): String? {
        val pinned = identity.trustedPeerPublicKey(emailAddress)
            ?: identity.peerKeyCandidate(emailAddress)
            ?: return null
        return runCatching { McUtNodeIdentity.fromPublicKey(pinned) }.getOrNull()
    }

    override suspend fun authenticate(
        adapterId: String,
        endpoint: AdapterEndpoint,
        frame: UtFrame
    ): Boolean {
        if (endpoint.adapterId != adapterId || endpoint.opaqueAddress.isBlank()) return false
        if (adapterId == AcousticMorseAudioAdapter.ADAPTER_ID) {
            if (endpoint.endpointId != frame.senderNodeId ||
                endpoint.opaqueAddress != frame.senderNodeId
            ) return false
            val knownPublicKey = publicKeyForNodeId(frame.senderNodeId) ?: return false
            if (!AcousticHandshakeMessageCodec.isMessage(frame.payload)) return true
            val handshake = AcousticHandshakeMessageCodec.decode(frame.payload, frame.senderNodeId, frame.recipientNodeId) ?: return false
            if (handshake.senderNodeId != frame.senderNodeId ||
                handshake.recipientNodeId != localNodeId ||
                handshake.senderPublicKey != knownPublicKey
            ) return false
            return runCatching {
                val publicKey = KeyFactory.getInstance("Ed25519", McCrypto.provider).generatePublic(
                    X509EncodedKeySpec(Base64.getDecoder().decode(knownPublicKey))
                )
                McCrypto.verify(publicKey, AcousticHandshakeMessageCodec.canonicalBytes(handshake), handshake.signature)
            }.getOrDefault(false)
        }
        return nodeIdForAddress(endpoint.opaqueAddress) == frame.senderNodeId
    }
}
