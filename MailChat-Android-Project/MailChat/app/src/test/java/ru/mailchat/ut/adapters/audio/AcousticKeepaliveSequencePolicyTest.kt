package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticKeepaliveSequencePolicyTest {
    @Test fun acceptsOnlyIncreasingRequestsAndAllowsIdempotentDuplicateAck() {
        assertEquals(AcousticKeepaliveSequencePolicy.InboundRequest.NEW,
            AcousticKeepaliveSequencePolicy.classifyInbound(0L, 1L))
        assertEquals(AcousticKeepaliveSequencePolicy.InboundRequest.NEW,
            AcousticKeepaliveSequencePolicy.classifyInbound(41L, 42L))
        assertEquals(AcousticKeepaliveSequencePolicy.InboundRequest.DUPLICATE,
            AcousticKeepaliveSequencePolicy.classifyInbound(42L, 42L))
        assertEquals(AcousticKeepaliveSequencePolicy.InboundRequest.STALE,
            AcousticKeepaliveSequencePolicy.classifyInbound(42L, 41L))
        assertEquals(AcousticKeepaliveSequencePolicy.InboundRequest.STALE,
            AcousticKeepaliveSequencePolicy.classifyInbound(42L, 0L))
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
