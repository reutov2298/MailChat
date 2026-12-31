package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticTddPollCodecTest {
    private val master = "ed25519:" + "11".repeat(32)
    private val slave = "ed25519:" + "22".repeat(32)
    private val session = "ab".repeat(16)
    private val otherSession = "cd".repeat(16)
    private val key = ByteArray(32) { (it + 1).toByte() }
    private val wrongKey = ByteArray(32) { (it + 2).toByte() }

    @Test fun encodesAuthenticatedPollBoundToPeerSessionAndSequence() {
        val wrapped = AcousticTddPollCodec.encode(master, slave, session, 42L, key)
        val marker = AcousticTurnMarkerCodec.unwrap(wrapped)!!
        assertEquals(AcousticTddPollCodec.PACKET_TYPE, marker.type)
        val poll = AcousticTddPollCodec.decodePayload(marker.payload, session, key)!!
        assertEquals(master, poll.senderNodeId)
        assertEquals(slave, poll.recipientNodeId)
        assertEquals(42L, poll.sequence)
        assertEquals(session, poll.sessionId)
    }

    @Test fun encodesAuthenticatedAcknowledgementForTheCurrentPollTurn() {
        val wrapped = AcousticTddPollCodec.encodeAck(slave, master, session, 9L, key)
        val marker = AcousticTurnMarkerCodec.unwrap(wrapped)!!
        assertEquals(AcousticTddPollCodec.ACK_PACKET_TYPE, marker.type)
        val ack = AcousticTddPollCodec.decodeAckPayload(marker.payload, session, key)!!
        assertEquals(slave, ack.senderNodeId)
        assertEquals(master, ack.recipientNodeId)
        assertEquals(9L, ack.sequence)
        assertEquals(session, ack.sessionId)
    }

    @Test fun rejectsTamperedPayloadWrongKeyAndCrossSessionReplay() {
        val wrapped = AcousticTddPollCodec.encode(master, slave, session, 12L, key)
        val payload = AcousticTurnMarkerCodec.unwrap(wrapped)!!.payload
        val tampered = payload.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertNull(AcousticTddPollCodec.decodePayload(tampered, session, key))
        assertNull(AcousticTddPollCodec.decodePayload(payload, session, wrongKey))
        assertNull(AcousticTddPollCodec.decodePayload(payload, otherSession, key))
    }

    @Test fun rejectsMalformedPayloadsAndInvalidInputs() {
        assertNull(AcousticTddPollCodec.decodePayload(byteArrayOf(1, 2, 3), session, key))
        assertNull(AcousticTddPollCodec.decodePayload(byteArrayOf(), session, key))
        assertTrue(runCatching {
            AcousticTddPollCodec.encode("same", "same", session, 1L, key)
        }.isFailure)
        assertTrue(runCatching {
            AcousticTddPollCodec.encode(master, slave, session, 0L, key)
        }.isFailure)
        assertTrue(runCatching {
            AcousticTddPollCodec.encode(master, slave, session, 1L, ByteArray(31))
        }.isFailure)
        assertTrue(runCatching {
            AcousticTddPollCodec.encode("ed25519:bad", slave, session, 1L, key)
        }.isFailure)
    }
}
