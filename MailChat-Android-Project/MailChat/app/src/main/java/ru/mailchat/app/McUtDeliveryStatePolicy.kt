package ru.mailchat.app

import ru.mailchat.ut.api.TransferState

/** Maps UT receipts to precise user-visible MC delivery states. */
object McUtDeliveryStatePolicy {
    const val GMAIL_ADAPTER_ID = "gmail"
    const val P2P_ADAPTER_ID = "p2p.ip"

    fun toDeliveryState(state: TransferState, adapterId: String?): DeliveryState? =
        when (state) {
            TransferState.COMPLETED -> when (adapterId) {
                GMAIL_ADAPTER_ID -> DeliveryState.SENT_TO_GMAIL
                P2P_ADAPTER_ID -> DeliveryState.PEER_UT_RECEIVED
                else -> null
            }
            TransferState.FAILED, TransferState.EXPIRED -> DeliveryState.FAILED
            else -> null
        }
}
