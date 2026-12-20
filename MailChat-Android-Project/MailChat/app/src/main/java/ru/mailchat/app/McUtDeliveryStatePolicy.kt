package ru.mailchat.app

import ru.mailchat.ut.api.TransferState

/** Maps UT receipts to precise user-visible MC delivery states. */
object McUtDeliveryStatePolicy {
    const val GMAIL_ADAPTER_ID = "gmail"
    const val P2P_ADAPTER_ID = "p2p.ip"
    const val AUDIO_ADAPTER_ID = "audio.acoustic.morse.single"

    fun toDeliveryState(state: TransferState, adapterId: String?): DeliveryState? =
        when (state) {
            TransferState.COMPLETED -> when (adapterId) {
                GMAIL_ADAPTER_ID -> DeliveryState.SENT_TO_GMAIL
                P2P_ADAPTER_ID, AUDIO_ADAPTER_ID -> DeliveryState.PEER_UT_RECEIVED
                else -> null
            }
            TransferState.FAILED, TransferState.EXPIRED -> DeliveryState.FAILED
            else -> null
        }

    /** Preserve a status already committed by UT or a legacy P2P application ACK. */
    fun shouldPreserveSubmitCallback(
        state: DeliveryState,
        transport: String,
        statusUpdatedAtMs: Long,
        sendSucceeded: Boolean
    ): Boolean =
        state in setOf(DeliveryState.SENT_TO_GMAIL, DeliveryState.PEER_UT_RECEIVED, DeliveryState.DELIVERED) ||
            (statusUpdatedAtMs > 0L && state != DeliveryState.QUEUED) ||
            (sendSucceeded && transport == "ut")

    /** Reject stale/semantically impossible status changes before persisting them. */
    fun allowsTransition(
        current: DeliveryState,
        next: DeliveryState,
        source: String
    ): Boolean {
        if (current == next || current == DeliveryState.DELIVERED) return false
        if (next == DeliveryState.DELIVERED) {
            return source == "MC_RECEIPT" ||
                (source == "LEGACY_P2P_ACK" && current == DeliveryState.QUEUED)
        }
        return when (next) {
            DeliveryState.SENT_TO_GMAIL ->
                current == DeliveryState.QUEUED || current == DeliveryState.FAILED
            DeliveryState.PEER_UT_RECEIVED ->
                current == DeliveryState.QUEUED || current == DeliveryState.FAILED
            DeliveryState.FAILED -> current == DeliveryState.QUEUED
            DeliveryState.QUEUED, DeliveryState.DELIVERED -> false
        }
    }
}
