package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticHandshakeMessageCodecTest {
    private fun sample() = AcousticHandshakeMessage(
        type = AcousticHandshakeMessage.Type.HELLO,
        sessionId = "session-123456",
        senderNodeId = "ed25519:sender",
        recipientNodeId = "ed25519:recipient",
        sequence = 1,
        frequencyHz = 1_300,
        dotDurationMs = 80,
        interPulseGapUnits = 1,
        interByteGapUnits = 3,
        endOfFrameGapUnits = 8
    )

    @Test
    fun handshakeMessageRoundTripsAllNegotiatedTimingFields() {
        val original = sample()
        val encoded = AcousticHandshakeMessageCodec.encode(original)
        assertTrue(AcousticHandshakeMessageCodec.isMessage(encoded))
        assertEquals(original, AcousticHandshakeMessageCodec.decode(encoded))
    }

    @Test
    fun malformedAndTruncatedMessagesAreRejected() {
        val encoded = AcousticHandshakeMessageCodec.encode(sample())
        assertNull(AcousticHandshakeMessageCodec.decode(encoded.copyOf(encoded.size - 1)))
        assertNull(AcousticHandshakeMessageCodec.decode(byteArrayOf(1, 2, 3, 4)))
    }
}
