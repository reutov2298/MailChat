package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticKeepaliveReceiptPolicyTest {
    @Test fun signedKeepaliveAckReplacesReceiptForKeepaliveRequest() {
        assertFalse(AcousticKeepaliveReceiptPolicy.shouldSendGenericReceipt(
            AcousticKeepaliveMessage.Type.KEEPALIVE
        ))
    }

    @Test fun receivedKeepaliveAckStillGetsReceiptForItsOwnOutboxTransfer() {
        assertTrue(AcousticKeepaliveReceiptPolicy.shouldSendGenericReceipt(
            AcousticKeepaliveMessage.Type.KEEPALIVE_ACK
        ))
    }
}
