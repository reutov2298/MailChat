package ru.mailchat.ut.adapters.audio

/** A signed KEEPALIVE_ACK replaces the generic receipt for its KEEPALIVE request, not for itself. */
internal object AcousticKeepaliveReceiptPolicy {
    fun shouldSendGenericReceipt(type: AcousticKeepaliveMessage.Type): Boolean =
        type == AcousticKeepaliveMessage.Type.KEEPALIVE_ACK
}
