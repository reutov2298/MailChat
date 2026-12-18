package ru.mailchat.app

import android.content.Context
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.core.UtInboundAuthenticator
import ru.mailchat.ut.adapters.gmail.GmailPeerIdentityResolver

/** Binds transport-reported sender addresses to the user's already-pinned Ed25519 peer keys. */
class McUtInboundAuthenticator(context: Context) : UtInboundAuthenticator, GmailPeerIdentityResolver {
    private val identity = McIdentity(context.applicationContext)

    override fun nodeIdForAddress(emailAddress: String): String? {
        val pinned = identity.trustedPeerPublicKey(emailAddress) ?: return null
        return runCatching { McUtNodeIdentity.fromPublicKey(pinned) }.getOrNull()
    }

    override suspend fun authenticate(
        adapterId: String,
        endpoint: AdapterEndpoint,
        frame: UtFrame
    ): Boolean {
        if (endpoint.adapterId != adapterId || endpoint.opaqueAddress.isBlank()) return false
        return nodeIdForAddress(endpoint.opaqueAddress) == frame.senderNodeId
    }
}
