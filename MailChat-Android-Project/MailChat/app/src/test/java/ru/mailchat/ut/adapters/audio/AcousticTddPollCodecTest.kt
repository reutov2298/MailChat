package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AcousticTddPollCodecTest {
    @Test fun encodesAddressedPollAndSequence() {
        val wrapped = AcousticTddPollCodec.encode("node-master", "node-slave", 42L)
        val marker = AcousticTurnMarkerCodec.unwrap(wrapped)!!
        assertEquals(AcousticTddPollCodec.PACKET_TYPE, marker.type)
        val poll = AcousticTddPollCodec.decodePayload(marker.payload)!!
        assertEquals("node-master", poll.senderNodeId)
        assertEquals("node-slave", poll.recipientNodeId)
        assertEquals(42L, poll.sequence)
    }

    @Test fun encodesAcknowledgementForTheCurrentPollTurn() {
        val wrapped = AcousticTddPollCodec.encodeAck("node-slave", "node-master", 9L)
        val marker = AcousticTurnMarkerCodec.unwrap(wrapped)!!
        assertEquals(AcousticTddPollCodec.ACK_PACKET_TYPE, marker.type)
        val ack = AcousticTddPollCodec.decodeAckPayload(marker.payload)!!
        assertEquals("node-slave", ack.senderNodeId)
        assertEquals("node-master", ack.recipientNodeId)
        assertEquals(9L, ack.sequence)
    }

    @Test fun rejectsMalformedPollPayloads() {
        assertNull(AcousticTddPollCodec.decodePayload(byteArrayOf(1, 2, 3)))
        assertNull(AcousticTddPollCodec.decodePayload(byteArrayOf()))
    }

    @Test fun rejectsInvalidPollAddressesAndSequence() {
        try {
            AcousticTddPollCodec.encode("same", "same", 1L)
            throw AssertionError("same-node poll must be rejected")
        } catch (_: IllegalArgumentException) { }
        try {
            AcousticTddPollCodec.encode("master", "slave", 0L)
            throw AssertionError("zero sequence must be rejected")
        } catch (_: IllegalArgumentException) { }
    }
}
