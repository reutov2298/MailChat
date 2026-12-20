package ru.mailchat.ut.adapters.audio

/** Strict role/address/sequence checks shared by the acoustic TDD receive path and its tests. */
internal object AcousticTddPollValidator {
    fun pollRejectionReason(
        poll: AcousticTddPollCodec.Poll?,
        expectedPeerNodeId: String?,
        localNodeId: String,
        lastReceivedSequence: Long
    ): String? {
        if (poll == null) return "malformed"
        if (expectedPeerNodeId.isNullOrBlank()) return "peer_not_bound"
        if (poll.senderNodeId != expectedPeerNodeId) return "sender_mismatch"
        if (poll.recipientNodeId != localNodeId) return "recipient_mismatch"
        if (localNodeId <= poll.senderNodeId) return "wrong_role"
        if (poll.sequence <= lastReceivedSequence) return "stale_sequence"
        return null
    }

    fun ackRejectionReason(
        ack: AcousticTddPollCodec.Poll?,
        expectedPeerNodeId: String?,
        localNodeId: String,
        activeSequence: Long?
    ): String? {
        if (ack == null) return "malformed"
        if (expectedPeerNodeId.isNullOrBlank()) return "peer_not_bound"
        if (ack.senderNodeId != expectedPeerNodeId) return "sender_mismatch"
        if (ack.recipientNodeId != localNodeId) return "recipient_mismatch"
        if (localNodeId >= ack.senderNodeId) return "wrong_role"
        if (activeSequence == null) return "no_active_poll"
        if (ack.sequence != activeSequence) return "unexpected_sequence"
        return null
    }
}
