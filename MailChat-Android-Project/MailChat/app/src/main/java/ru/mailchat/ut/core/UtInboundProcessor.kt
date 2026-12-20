package ru.mailchat.ut.core

import ru.mailchat.ut.api.IncomingTransfer
import ru.mailchat.ut.api.UtFrame

sealed interface InboundResult {
    data object Incomplete : InboundResult
    data object DuplicateWithoutInboxRecord : InboundResult
    data class Persisted(val transfer: IncomingTransfer, val duplicate: Boolean = false) : InboundResult
}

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
    fun accept(
        frame: UtFrame,
        adapterId: String,
        acceptedRecipientNodeIds: Set<String> = emptySet()
    ): InboundResult {
        val acceptedFrame = if (frame.recipientNodeId == localNodeId) {
            frame
        } else {
            require(frame.recipientNodeId in acceptedRecipientNodeIds) {
                "UT frame addressed to another node"
            }
            frame.copy(recipientNodeId = localNodeId)
        }
        val now = clock()
        if (dedup.contains(frame.senderNodeId, frame.transferId, now)) {
            val existing = inbox.get(frame.senderNodeId, frame.transferId)
                ?: return InboundResult.DuplicateWithoutInboxRecord
            return InboundResult.Persisted(existing, duplicate = true)
        }
        val complete = reassembler.accept(acceptedFrame, adapterId, now) ?: return InboundResult.Incomplete
        val stored = inbox.persist(complete)
        dedup.record(complete.senderNodeId, complete.transferId, now + dedupRetentionMs)
        return InboundResult.Persisted(complete, duplicate = stored == InboxPersistResult.ALREADY_EXISTS)
    }
}
