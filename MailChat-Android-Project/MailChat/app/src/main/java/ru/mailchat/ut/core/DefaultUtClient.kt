package ru.mailchat.ut.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import ru.mailchat.ut.api.DeliveryPolicy
import ru.mailchat.ut.api.IncomingTransfer
import ru.mailchat.ut.api.OutboundTransfer
import ru.mailchat.ut.api.StoredTransfer
import ru.mailchat.ut.api.TransferEvent
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.TransferState
import ru.mailchat.ut.api.UtLimits
import ru.mailchat.ut.api.UtClient
import ru.mailchat.ut.api.isTerminal

/**
 * First UT client implementation.
 *
 * This increment owns durable submission/cancellation and exposes event streams.
 * It deliberately does not dispatch through Gmail or P2P yet; those legacy paths
 * remain authoritative until their adapters and regression tests are ready.
 */
class DefaultUtClient(
    private val outbox: UtOutboxStore,
    private val nowMs: () -> Long = System::currentTimeMillis
) : UtClient {

    companion object {
        private const val MAX_RECIPIENT_NODE_ID_LENGTH = 256
    }

    private val incoming = MutableSharedFlow<IncomingTransfer>(extraBufferCapacity = 64)
    private val events = MutableSharedFlow<TransferEvent>(replay = 32, extraBufferCapacity = 64)

    override suspend fun submit(transfer: OutboundTransfer): TransferId {
        validate(transfer)
        val now = nowMs()
        val snapshot = transfer.copy(payload = transfer.payload.copyOf())
        val record = StoredTransfer(
            request = snapshot,
            state = TransferState.QUEUED,
            updatedAtMs = now
        )

        when (withContext(Dispatchers.IO) { outbox.enqueue(record) }) {
            EnqueueResult.INSERTED -> {
                events.emit(
                    TransferEvent.StateChanged(
                        transferId = transfer.transferId,
                        state = TransferState.QUEUED,
                        timestampMs = now
                    )
                )
            }
            EnqueueResult.ALREADY_EXISTS -> {
                val existing = withContext(Dispatchers.IO) {
                    outbox.get(transfer.transferId)
                } ?: error("UT Outbox reported an existing record but it was not found")
                check(sameRequest(existing.request, transfer)) {
                    "UT transfer ID is already used by another request"
                }
            }
        }
        return transfer.transferId
    }

    override fun incomingTransfers(): Flow<IncomingTransfer> = incoming

    override fun transferEvents(): Flow<TransferEvent> = events

    override suspend fun cancel(transferId: TransferId): Boolean {
        val current = withContext(Dispatchers.IO) {
            outbox.get(transferId)
        } ?: return false
        if (current.state.isTerminal()) return false

        val now = nowMs()
        val cancelled = current.copy(
            state = TransferState.CANCELLED,
            updatedAtMs = now
        )
        if (!withContext(Dispatchers.IO) { outbox.update(cancelled) }) return false

        events.emit(
            TransferEvent.StateChanged(
                transferId = transferId,
                state = TransferState.CANCELLED,
                timestampMs = now
            )
        )
        return true
    }

    /**
     * Internal entry point for the future UT Inbox/Reassembler pipeline.
     * It is not exposed to MC; adapters submit frames to UT Core instead.
     */
    internal suspend fun publishIncoming(transfer: IncomingTransfer) {
        require(transfer.senderNodeId.isNotBlank())
        require(transfer.adapterId.isNotBlank())
        require(transfer.payload.isNotEmpty())
        incoming.emit(transfer.copy(payload = transfer.payload.copyOf()))
    }

    suspend fun pendingTransfers(limit: Int = 100): List<StoredTransfer> =
        withContext(Dispatchers.IO) { outbox.listPending(limit) }

    private fun validate(transfer: OutboundTransfer) {
        require(transfer.recipientNodeId.isNotBlank()) { "UT recipientNodeId is required" }
        require(transfer.recipientNodeId.length <= MAX_RECIPIENT_NODE_ID_LENGTH) {
            "UT recipientNodeId is too long"
        }
        require(transfer.payload.isNotEmpty()) { "UT payload cannot be empty" }
        require(transfer.payload.size <= UtLimits.MAX_OUTBOUND_PAYLOAD_BYTES) {
            "UT payload exceeds the first Outbox limit"
        }
        require(transfer.createdAtMs > 0L && transfer.expiresAtMs > transfer.createdAtMs) {
            "Invalid UT transfer timestamps"
        }
        require(transfer.expiresAtMs > nowMs()) { "UT transfer is already expired" }
        if (transfer.policy == DeliveryPolicy.SINGLE) {
            require(!transfer.preferredAdapterId.isNullOrBlank()) {
                "SINGLE delivery policy requires preferredAdapterId"
            }
        }
    }

    private fun sameRequest(first: OutboundTransfer, second: OutboundTransfer): Boolean =
        first.transferId == second.transferId &&
            first.recipientNodeId == second.recipientNodeId &&
            first.payload.contentEquals(second.payload) &&
            first.createdAtMs == second.createdAtMs &&
            first.expiresAtMs == second.expiresAtMs &&
            first.priority == second.priority &&
            first.policy == second.policy &&
            first.preferredAdapterId == second.preferredAdapterId
}
