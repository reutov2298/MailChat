package ru.mailchat.ut.adapters.audio

/** Replay and acknowledgement-correlation rules for one authenticated Acoustic v2 session. */
internal object AcousticKeepaliveSequencePolicy {
    enum class InboundRequest { NEW, DUPLICATE, STALE }

    fun classifyInbound(
        lastAccepted: Long,
        lastAcceptedTransferId: String?,
        received: Long,
        receivedTransferId: String
    ): InboundRequest = when {
        received <= 0L || receivedTransferId.isBlank() -> InboundRequest.STALE
        received > lastAccepted -> InboundRequest.NEW
        received == lastAccepted && receivedTransferId == lastAcceptedTransferId -> InboundRequest.DUPLICATE
        else -> InboundRequest.STALE
    }

    fun matchesOutstandingAck(
        outstandingTransfers: Map<Long, String>,
        receivedSequence: Long,
        acknowledgedTransferId: String?
    ): Boolean = receivedSequence > 0L && !acknowledgedTransferId.isNullOrBlank() &&
        outstandingTransfers[receivedSequence] == acknowledgedTransferId
}
