package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticKeepaliveSequencePolicyTest {
    @Test fun acceptsIncreasingRequestsAndOnlyReacksExactTransferDuplicates() {
        assertEquals(AcousticKeepaliveSequencePolicy.InboundRequest.NEW,
            AcousticKeepaliveSequencePolicy.classifyInbound(0L, null, 1L, "keepalive-transfer-1"))
        assertEquals(AcousticKeepaliveSequencePolicy.InboundRequest.NEW,
            AcousticKeepaliveSequencePolicy.classifyInbound(41L, "keepalive-transfer-41", 42L, "keepalive-transfer-42"))
        assertEquals(AcousticKeepaliveSequencePolicy.InboundRequest.DUPLICATE,
            AcousticKeepaliveSequencePolicy.classifyInbound(42L, "keepalive-transfer-42", 42L, "keepalive-transfer-42"))
        assertEquals(AcousticKeepaliveSequencePolicy.InboundRequest.STALE,
            AcousticKeepaliveSequencePolicy.classifyInbound(42L, "keepalive-transfer-42", 42L, "different-transfer-42"))
        assertEquals(AcousticKeepaliveSequencePolicy.InboundRequest.STALE,
            AcousticKeepaliveSequencePolicy.classifyInbound(42L, "keepalive-transfer-42", 41L, "keepalive-transfer-41"))
        assertEquals(AcousticKeepaliveSequencePolicy.InboundRequest.STALE,
            AcousticKeepaliveSequencePolicy.classifyInbound(42L, "keepalive-transfer-42", 0L, "keepalive-transfer-0"))
    }

    @Test fun ackMustMatchBothOutstandingSequenceAndTransferId() {
        val outstanding = mapOf(12L to "keepalive-transfer-12")
        assertTrue(AcousticKeepaliveSequencePolicy.matchesOutstandingAck(
            outstanding, 12L, "keepalive-transfer-12"
        ))
        assertFalse(AcousticKeepaliveSequencePolicy.matchesOutstandingAck(
            emptyMap(), 12L, "keepalive-transfer-12"
        ))
        assertFalse(AcousticKeepaliveSequencePolicy.matchesOutstandingAck(
            outstanding, 13L, "keepalive-transfer-12"
        ))
        assertFalse(AcousticKeepaliveSequencePolicy.matchesOutstandingAck(
            outstanding, 12L, "different-transfer-12"
        ))
        assertFalse(AcousticKeepaliveSequencePolicy.matchesOutstandingAck(
            outstanding, 0L, "keepalive-transfer-12"
        ))
    }
}
