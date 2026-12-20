package ru.mailchat.ut.adapters.audio

import java.util.Locale

/** Keeps passive discovery separate from the directed first-contact TDD session. */
internal object AcousticFirstContactTddPolicy {
    fun shouldMasterPollAfterFrame(coordinated: Boolean, slave: Boolean, explicitPoll: Boolean): Boolean =
        coordinated && !slave && !explicitPoll

    fun shouldBindPeerForOutbound(
        message: AcousticFirstContactMessageCodec.Message?,
        frameRecipientNodeId: String,
        broadcastNodeId: String
    ): Boolean {
        if (frameRecipientNodeId == broadcastNodeId) return false
        if (!isConfirmedEd25519NodeId(frameRecipientNodeId)) return false
        // A directed first KEY_OFFER is addressed to an email-derived bootstrap alias.
        // The sender must wait for KEY_ACK to learn the peer's real Ed25519 node ID.
        if (message?.type == AcousticFirstContactMessageCodec.Type.KEY_OFFER &&
            message.recipientEmail != "*"
        ) return false
        return true
    }

    fun isConfirmedEd25519NodeId(nodeId: String): Boolean =
        nodeId.matches(Regex("ed25519:[0-9a-f]{64}"))

    fun shouldInitiateDiscovery(
        localEmail: String,
        peerEmail: String,
        localNodeId: String,
        peerNodeId: String
    ): Boolean {
        val local = localEmail.trim().lowercase(Locale.ROOT)
        val peer = peerEmail.trim().lowercase(Locale.ROOT)
        return if (local != peer) local < peer else localNodeId < peerNodeId
    }

    fun isBroadcastDiscoveryOffer(
        message: AcousticFirstContactMessageCodec.Message,
        frameRecipientNodeId: String,
        broadcastNodeId: String
    ): Boolean =
        message.type == AcousticFirstContactMessageCodec.Type.KEY_OFFER &&
            message.recipientEmail == "*" &&
            message.recipientNodeId == broadcastNodeId &&
            frameRecipientNodeId == broadcastNodeId

    fun shouldGrantBootstrapReply(
        message: AcousticFirstContactMessageCodec.Message,
        frameRecipientNodeId: String,
        broadcastNodeId: String,
        localNodeId: String,
        peerNodeId: String,
        localDirectedOfferSentAtMs: Long,
        nowMs: Long,
        simultaneousOfferWindowMs: Long
    ): Boolean {
        if (message.type != AcousticFirstContactMessageCodec.Type.KEY_OFFER) return false
        if (isBroadcastDiscoveryOffer(message, frameRecipientNodeId, broadcastNodeId)) return false
        if (localNodeId <= peerNodeId) return false // MASTER polls; only SLAVE needs a bootstrap grant.
        val simultaneousOffer = localDirectedOfferSentAtMs > 0L &&
            nowMs - localDirectedOfferSentAtMs < simultaneousOfferWindowMs
        return !simultaneousOffer
    }
}
