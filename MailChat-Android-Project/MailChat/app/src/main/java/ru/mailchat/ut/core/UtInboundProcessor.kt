package ru.mailchat.ut.core

import ru.mailchat.ut.api.IncomingTransfer
import ru.mailchat.ut.api.UtFrame

sealed interface InboundResult {
    data object Incomplete : InboundResult
    data object Duplicate : InboundResult
    data class Persisted(val transfer: IncomingTransfer) : InboundResult
}

/**
 * Authenticated inbound pipeline. The adapter/security boundary must authenticate senderNodeId
 * before calling this class. ACK eligibility is returned only after Inbox commit.
 */
class UtInboundProcessor(
    private val localNodeId: String,
    private val reassembler: FrameReassembler,
    private val inbox: UtInboxStore,
    private val dedup: DeduplicationStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val dedupRetentionMs: Long = 7L * 24 * 60 * 60 * 1000
) {
    init {
        require(localNodeId.isNotBlank() && localNodeId.length <= 256)
        require(dedupRetentionMs > 0)
    }

    @Synchronized
    fun accept(frame: UtFrame, adapterId: String): InboundResult {
        require(frame.recipientNodeId == localNodeId) { "UT frame addressed to another node" }
        val now = clock()
        if (dedup.contains(frame.senderNodeId, frame.transferId, now)) return InboundResult.Duplicate
        val complete = reassembler.accept(frame, adapterId, now) ?: return InboundResult.Incomplete
        val stored = inbox.persist(complete)
        // Inbox first: a crash before recording dedup is safe because persist is idempotent.
        dedup.record(complete.senderNodeId, complete.transferId, now + dedupRetentionMs)
        return if (stored == InboxPersistResult.INSERTED) InboundResult.Persisted(complete)
        else InboundResult.Duplicate
    }
}
