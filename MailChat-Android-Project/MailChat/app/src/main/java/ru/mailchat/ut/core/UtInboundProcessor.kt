package ru.mailchat.ut.core

import ru.mailchat.ut.api.IncomingTransfer
import ru.mailchat.ut.api.UtFrame

sealed interface InboundResult {
    data object Incomplete : InboundResult
    data object Duplicate : InboundResult
    data class Persisted(val transfer: IncomingTransfer) : InboundResult
}

/** ACK eligibility is returned only after the complete payload is committed to Inbox. */
class UtInboundProcessor(
    private val reassembler: FrameReassembler,
    private val inbox: UtInboxStore,
    private val dedup: DeduplicationStore,
    private val clock: () -> Long = System::currentTimeMillis
) {
    @Synchronized
    fun accept(frame: UtFrame, adapterId: String): InboundResult {
        val now = clock()
        if (dedup.contains(frame.senderNodeId, frame.transferId, now)) return InboundResult.Duplicate
        val complete = reassembler.accept(frame, adapterId, now) ?: return InboundResult.Incomplete
        val stored = inbox.persist(complete)
        // Persist inbox first. If the process dies before dedup record, retry is safe:
        // inbox.persist is idempotent and verifies byte identity.
        dedup.record(complete.senderNodeId, complete.transferId, complete.receivedAtMs + 24 * 60 * 60 * 1000L)
        return if (stored == InboxPersistResult.INSERTED) InboundResult.Persisted(complete)
        else InboundResult.Duplicate
    }
}
