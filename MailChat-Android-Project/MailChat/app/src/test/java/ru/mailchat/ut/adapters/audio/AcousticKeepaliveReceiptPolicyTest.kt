package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticKeepaliveReceiptPolicyTest {
    @Test fun signedKeepaliveAckReplacesReceiptOnlyWhenItWasActuallySubmitted() {
        assertFalse(AcousticKeepaliveReceiptPolicy.shouldSendGenericReceipt(
            AcousticKeepaliveMessage.Type.KEEPALIVE, signedAckSubmitted = true
        ))
        assertTrue(AcousticKeepaliveReceiptPolicy.shouldSendGenericReceipt(
            AcousticKeepaliveMessage.Type.KEEPALIVE, signedAckSubmitted = false
        ))
    }

    @Test fun receivedKeepaliveAckStillGetsReceiptForItsOwnOutboxTransfer() {
        assertTrue(AcousticKeepaliveReceiptPolicy.shouldSendGenericReceipt(
            AcousticKeepaliveMessage.Type.KEEPALIVE_ACK, signedAckSubmitted = true
        ))
    }
}
