package ru.mailchat.app

import android.content.Context
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.core.UtInboundAuthenticator

/** Binds transport-reported sender addresses to the user's already-pinned Ed25519 peer keys. */
class McUtInboundAuthenticator(context: Context) : UtInboundAuthenticator {
    private val identity = McIdentity(context.applicationContext)

    override suspend fun authenticate(
        adapterId: String,
        endpoint: AdapterEndpoint,
        frame: UtFrame
    ): Boolean {
        if (endpoint.adapterId != adapterId || endpoint.opaqueAddress.isBlank()) return false
        val pinned = identity.trustedPeerPublicKey(endpoint.opaqueAddress) ?: return false
        val expectedNodeId = runCatching { McUtNodeIdentity.fromPublicKey(pinned) }.getOrNull()
            ?: return false
        return expectedNodeId == frame.senderNodeId
    }
}
