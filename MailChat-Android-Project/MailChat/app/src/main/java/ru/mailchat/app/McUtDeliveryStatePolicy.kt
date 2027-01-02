package ru.mailchat.app

import ru.mailchat.ut.api.TransferState

/** Maps transport events and authenticated MC receipts to the five user-visible states. */
object McUtDeliveryStatePolicy {
    const val GMAIL_ADAPTER_ID = "gmail"
    const val P2P_ADAPTER_ID = "p2p.ip"
    const val AUDIO_ADAPTER_ID = "audio.acoustic.dmt.ofdm"

    fun toDeliveryState(state: TransferState, adapterId: String?): DeliveryState? =
        when (state) {
            // Adapter completion means the selected transport accepted the complete transfer.
            // MC application delivery is reported separately after Inbox import and persistence.
            TransferState.COMPLETED -> when (adapterId) {
                GMAIL_ADAPTER_ID, P2P_ADAPTER_ID, AUDIO_ADAPTER_ID -> DeliveryState.SENT
                else -> null
            }
            TransferState.FAILED, TransferState.EXPIRED -> DeliveryState.FAILED
            else -> null
        }

    fun shouldPreserveSubmitCallback(
        state: DeliveryState,
        transport: String,
        statusUpdatedAtMs: Long,
        sendSucceeded: Boolean
    ): Boolean =
        state in setOf(
            DeliveryState.SENT, DeliveryState.SENT_TO_GMAIL, DeliveryState.PEER_UT_RECEIVED,
            DeliveryState.DELIVERED, DeliveryState.READ
        ) ||
            (statusUpdatedAtMs > 0L && state !in setOf(DeliveryState.QUEUED, DeliveryState.SENDING)) ||
            (sendSucceeded && transport == "ut")

    /** Reject stale events and prevent status regression across transport changes. */
    fun allowsTransition(current: DeliveryState, next: DeliveryState, source: String): Boolean {
        if (current == next || current == DeliveryState.READ) return false
        if (next == DeliveryState.READ) {
            return source == "MC_READ_RECEIPT" &&
                current in setOf(
                    DeliveryState.QUEUED, DeliveryState.SENDING, DeliveryState.SENT,
                    DeliveryState.SENT_TO_GMAIL, DeliveryState.PEER_UT_RECEIVED,
                    DeliveryState.DELIVERED, DeliveryState.FAILED
                )
        }
        if (next == DeliveryState.DELIVERED) {
            return source == "MC_RECEIPT" &&
                current != DeliveryState.READ
        }
        return when (next) {
            DeliveryState.SENT, DeliveryState.SENT_TO_GMAIL, DeliveryState.PEER_UT_RECEIVED ->
                current in setOf(
                    DeliveryState.QUEUED, DeliveryState.SENDING, DeliveryState.FAILED,
                    DeliveryState.SENT_TO_GMAIL, DeliveryState.PEER_UT_RECEIVED
                )
            DeliveryState.FAILED ->
                current in setOf(DeliveryState.QUEUED, DeliveryState.SENDING)
            DeliveryState.QUEUED, DeliveryState.SENDING, DeliveryState.DELIVERED, DeliveryState.READ -> false
        }
    }
}
