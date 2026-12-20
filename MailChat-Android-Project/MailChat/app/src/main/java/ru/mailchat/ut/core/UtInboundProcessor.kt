package ru.mailchat.ut.core

import ru.mailchat.ut.api.IncomingTransfer
import ru.mailchat.ut.api.UtFrame

sealed interface InboundResult {
    data object Incomplete : InboundResult
    data object AuthenticationRejected : InboundResult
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
        acceptedRecipientNodeIds: Set<String> = emptySet(),
        authenticateComplete: (IncomingTransfer, UtFrame) -> Boolean = { _, _ -> true }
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
        // Never authenticate a fragment: the signed application envelope exists only
        // after all bounded, metadata-consistent chunks have been reassembled.
        val complete = reassembler.accept(acceptedFrame, adapterId, now)
            ?: return InboundResult.Incomplete
        val canonicalFrame = acceptedFrame.copy(
            frameId = "${complete.transferId.value}-0000",
            chunkIndex = 0,
            chunkCount = 1,
            payload = complete.payload
        )
        if (!authenticateComplete(complete, canonicalFrame)) {
            return InboundResult.AuthenticationRejected
        }
        if (dedup.contains(complete.senderNodeId, complete.transferId, now)) {
            val existing = inbox.get(complete.senderNodeId, complete.transferId)
                ?: return InboundResult.DuplicateWithoutInboxRecord
            require(existing.payload.contentEquals(complete.payload)) {
                "Authenticated UT transfer ID collides with a different persisted payload"
            }
            return InboundResult.Persisted(existing, duplicate = true)
        }
        val stored = inbox.persist(complete)
        dedup.record(complete.senderNodeId, complete.transferId, now + dedupRetentionMs)
        return InboundResult.Persisted(complete, duplicate = stored == InboxPersistResult.ALREADY_EXISTS)
    }
}
