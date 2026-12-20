package ru.mailchat.app

import android.content.Context
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.core.UtInboundAuthenticator
import ru.mailchat.ut.adapters.gmail.GmailPeerIdentityResolver
import ru.mailchat.ut.adapters.audio.AcousticMorseAudioAdapter

/** Binds transport-reported sender addresses to the owning profile's pinned Ed25519 peer keys. */
class McUtInboundAuthenticator(
    context: Context,
    profileContext: ProfileContext? = null
) : UtInboundAuthenticator, GmailPeerIdentityResolver {
    private val identity = mcIdentityForProfile(context.applicationContext, profileContext)
    private val repository = McRepository(context.applicationContext, profileContext)

    private fun isKnownPeerNodeId(nodeId: String): Boolean =
        repository.chats().any { chat ->
            val publicKey = identity.trustedPeerPublicKey(chat.email)
                ?: identity.peerKeyCandidate(chat.email)
            !publicKey.isNullOrBlank() &&
                runCatching { McUtNodeIdentity.fromPublicKey(publicKey) == nodeId }.getOrDefault(false)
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
            return endpoint.endpointId == frame.senderNodeId &&
                endpoint.opaqueAddress == frame.senderNodeId &&
                isKnownPeerNodeId(frame.senderNodeId)
        }
        return nodeIdForAddress(endpoint.opaqueAddress) == frame.senderNodeId
    }
}
