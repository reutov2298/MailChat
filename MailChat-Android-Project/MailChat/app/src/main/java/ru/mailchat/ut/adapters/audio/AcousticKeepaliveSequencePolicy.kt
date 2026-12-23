package ru.mailchat.ut.adapters.audio

/** Replay and acknowledgement-correlation rules for one authenticated Acoustic v2 session. */
internal object AcousticKeepaliveSequencePolicy {
    enum class InboundRequest { NEW, DUPLICATE, STALE }

    fun classifyInbound(lastAccepted: Long, received: Long): InboundRequest = when {
        received <= 0L -> InboundRequest.STALE
        received > lastAccepted -> InboundRequest.NEW
        received == lastAccepted -> InboundRequest.DUPLICATE
        else -> InboundRequest.STALE
    }

    fun matchesOutstandingAck(
        outstandingTransfers: Map<Long, String>,
        receivedSequence: Long,
        acknowledgedTransferId: String?
    ): Boolean = receivedSequence > 0L && !acknowledgedTransferId.isNullOrBlank() &&
        outstandingTransfers[receivedSequence] == acknowledgedTransferId
}
