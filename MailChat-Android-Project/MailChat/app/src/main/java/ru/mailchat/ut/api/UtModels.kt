package ru.mailchat.ut.api

import java.util.UUID

@JvmInline
value class TransferId(val value: String) {
    init {
        require(value.matches(Regex("[A-Za-z0-9._-]{8,128}"))) {
            "Invalid UT transfer ID"
        }
    }

    override fun toString(): String = value
}

enum class TransferPriority {
    LOW,
    NORMAL,
    HIGH,
    URGENT
}

enum class DeliveryPolicy {
    AUTO,
    SINGLE,
    FAILOVER,
    REDUNDANT
}

enum class TransferState {
    QUEUED,
    DISPATCHING,
    WAITING_FOR_ACK,
    RETRY_WAIT,
    COMPLETED,
    FAILED,
    EXPIRED,
    CANCELLED
}

enum class AcknowledgementLevel {
    NONE,
    ADAPTER_ACCEPTED,
    SERVICE_ACCEPTED,
    PEER_UT_RECEIVED,
    MC_ACCEPTED
}

enum class TransportErrorCode {
    TEMPORARY,
    RATE_LIMITED,
    AUTH_REQUIRED,
    PERMISSION_REQUIRED,
    TARGET_UNREACHABLE,
    TOO_LARGE,
    UNSUPPORTED,
    EXPIRED,
    CANCELLED,
    SECURITY_REJECTED,
    AMBIGUOUS,
    INTERNAL
}

/**
 * Transport-neutral envelope metadata handed from a mail adapter to MC.
 * It contains no Gmail API objects or transport operations.
 */
data class UtIncomingEnvelope(
    val id: String,
    val threadId: String?,
    val from: String,
    val to: String,
    val subject: String,
    val body: String,
    val internalDate: Long,
    val spam: Boolean,
    val headers: Map<String, String>,
    val senderName: String = "",
    val mimeTypes: List<String> = emptyList(),
    val trashed: Boolean = false,
    val deliveryStatusText: String = "",
    val embeddedMessageId: String = "",
    val isDeliveryStatusNotification: Boolean = false
)

/** Lightweight, transport-neutral metadata used by background synchronization. */
data class UtMessageMetadata(
    val id: String,
    val threadId: String?,
    val from: String,
    val headers: Map<String, String>,
    val trashed: Boolean
)

/** Mailbox profile and History results exposed without Gmail-specific API types. */
data class UtMailboxProfile(val email: String, val historyId: String)
data class UtOwnProfile(val name: String?, val photoUrl: String?)
data class UtHistoryChanges(
    val historyId: String,
    val messageIds: List<String>,
    val deletedMessageIds: List<String> = emptyList()
)

/**
 * Opaque payload supplied by MC. UT must not interpret or mutate its contents.
 *
 * The payload should already have the required application-level integrity and,
 * where confidentiality is required, encryption applied by MC.
 */
data class OutboundTransfer(
    val transferId: TransferId = TransferId(UUID.randomUUID().toString()),
    val recipientNodeId: String,
    val payload: ByteArray,
    val createdAtMs: Long = System.currentTimeMillis(),
    val expiresAtMs: Long = createdAtMs + DEFAULT_TTL_MS,
    val priority: TransferPriority = TransferPriority.NORMAL,
    val policy: DeliveryPolicy = DeliveryPolicy.AUTO,
    val preferredAdapterId: String? = null,
    /** Optional human-readable mail presentation; never used as UT payload or for encrypted content. */
    val presentationText: String? = null
) {
    companion object {
        const val DEFAULT_TTL_MS: Long = 24 * 60 * 60 * 1000L
    }
}

data class IncomingTransfer(
    val transferId: TransferId,
    val senderNodeId: String,
    val payload: ByteArray,
    val receivedAtMs: Long,
    val adapterId: String
)

data class TransportError(
    val code: TransportErrorCode,
    val message: String,
    val retryAfterMs: Long? = null
)

data class StoredTransfer(
    val request: OutboundTransfer,
    val state: TransferState = TransferState.QUEUED,
    val attemptCount: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val selectedAdapterId: String? = null,
    val lastError: TransportError? = null,
    val nextAttemptAtMs: Long? = null,
    val acceptedAdapterIds: List<String> = emptyList()
)

sealed interface TransferEvent {
    data class StateChanged(
        val transferId: TransferId,
        val state: TransferState,
        val timestampMs: Long,
        val detail: String? = null,
        val adapterId: String? = null
    ) : TransferEvent
}

object UtLimits {
    const val MAX_OUTBOUND_PAYLOAD_BYTES: Int = 8 * 1024 * 1024
}

internal fun TransferState.isTerminal(): Boolean = when (this) {
    TransferState.COMPLETED,
    TransferState.FAILED,
    TransferState.EXPIRED,
    TransferState.CANCELLED -> true
    else -> false
}
