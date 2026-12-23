package ru.mailchat.ut.adapters.audio

import org.junit.Assert.*
import org.junit.Test

class AcousticRendezvousCodecTest {
    private val a = "ed25519:" + "11".repeat(32)
    private val b = "ed25519:" + "22".repeat(32)

    @Test fun requestAcceptConfirmRoundTripAndShareSession() {
        val session = AcousticRendezvousCodec.newSessionId()
        assertEquals(32, session.length)
        for (type in AcousticRendezvousCodec.Type.entries) {
            val encoded = AcousticRendezvousCodec.encode(
                AcousticRendezvousCodec.Message(type, a, b, session)
            )
            assertEquals(AcousticRendezvousCodec.ENCODED_BYTES, encoded.size)
            assertEquals(
                AcousticRendezvousCodec.Message(type, a, b, session),
                AcousticRendezvousCodec.decode(encoded)
            )
        }
    }

    @Test fun confirmAckHasItsOwnWireTypeAndRoundTrips() {
        val session = "cd".repeat(16)
        val message = AcousticRendezvousCodec.Message(
            AcousticRendezvousCodec.Type.CONNECT_CONFIRM_ACK, a, b, session
        )
        val encoded = AcousticRendezvousCodec.encode(message)
        assertEquals(4, encoded[5].toInt() and 0xff)
        assertEquals(message, AcousticRendezvousCodec.decode(encoded))
    }

    @Test fun rejectsMalformedAddressVersionTypeLengthAndEmptySession() {
        val valid = AcousticRendezvousCodec.encode(
            AcousticRendezvousCodec.Message(
                AcousticRendezvousCodec.Type.CONNECT_REQUEST, a, b, "01".repeat(16)
            )
        )
        assertNull(AcousticRendezvousCodec.decode(valid.copyOf(valid.size - 1)))
        assertNull(AcousticRendezvousCodec.decode(valid.copyOf().also { it[0] = 0 }))
        assertNull(AcousticRendezvousCodec.decode(valid.copyOf().also { it[4] = 2 }))
        assertNull(AcousticRendezvousCodec.decode(valid.copyOf().also { it[5] = 99 }))
        assertNull(AcousticRendezvousCodec.decode(valid.copyOf().also {
            for (i in it.size - 16 until it.size) it[i] = 0
        }))
    }

    @Test fun refusesSelfAddressAndInvalidNodeIds() {
        val session = "ab".repeat(16)
        assertFalse(runCatching {
            AcousticRendezvousCodec.encode(
                AcousticRendezvousCodec.Message(AcousticRendezvousCodec.Type.CONNECT_REQUEST, a, a, session)
            )
        }.isSuccess)
        assertFalse(runCatching {
            AcousticRendezvousCodec.encode(
                AcousticRendezvousCodec.Message(AcousticRendezvousCodec.Type.CONNECT_REQUEST, "mail:x", b, session)
            )
        }.isSuccess)
    }

    @Test fun freshSessionIdsAreIndependentAndBounded() {
        val first = AcousticRendezvousCodec.newSessionId()
        val second = AcousticRendezvousCodec.newSessionId()
        assertNotEquals(first, second)
        assertTrue(first.matches(Regex("[0-9a-f]{32}")))
    }
}
