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

    @Test fun ackMustMatchTheCurrentlyOutstandingSequence() {
        assertTrue(AcousticKeepaliveSequencePolicy.matchesOutstandingAck(12L, 12L))
        assertFalse(AcousticKeepaliveSequencePolicy.matchesOutstandingAck(null, 12L))
        assertFalse(AcousticKeepaliveSequencePolicy.matchesOutstandingAck(13L, 12L))
        assertFalse(AcousticKeepaliveSequencePolicy.matchesOutstandingAck(12L, 0L))
    }
}
