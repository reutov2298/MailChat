package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class AcousticHandshakeMessageCodecTest {
    private val sender = "ed25519:" + "11".repeat(32)
    private val recipient = "ed25519:" + "22".repeat(32)

    private fun sample() = AcousticHandshakeMessage(
        type = AcousticHandshakeMessage.Type.KEEPALIVE,
        sessionId = "123e4567-e89b-12d3-a456-426614174000",
        senderNodeId = sender,
        recipientNodeId = recipient,
        sequence = 17,
        automaticTuning = true,
        text = "Контроль акустического канала",
        frequencyHz = 1_300,
        dotDurationMs = 80,
        interPulseGapUnits = 1,
        interByteGapUnits = 3,
        endOfFrameGapUnits = 8,
        receiveLevelDbfsX10 = -425,
        senderPublicKey = Base64.getEncoder().encodeToString(ByteArray(44) { 1 }),
        signature = Base64.getEncoder().encodeToString(ByteArray(64) { 2 })
    )

    @Test
    fun keepaliveMessageRoundTripsSignedFields() {
        val original = sample()
        val encoded = AcousticHandshakeMessageCodec.encode(original)
        assertTrue(AcousticHandshakeMessageCodec.isMessage(encoded))
        assertEquals(original, AcousticHandshakeMessageCodec.decode(encoded, sender, recipient))
        assertTrue(encoded.size < 200)
    }

    @Test
    fun signatureDoesNotChangeCanonicalBytesAndSurvivesWireEncoding() {
        val unsigned = sample().copy(signature = Base64.getEncoder().encodeToString(ByteArray(64)))
        val signed = unsigned.copy(signature = Base64.getEncoder().encodeToString(ByteArray(64) { 7 }))
        assertArrayEquals(
            AcousticHandshakeMessageCodec.canonicalBytes(unsigned),
            AcousticHandshakeMessageCodec.canonicalBytes(signed)
        )
        assertEquals(signed, AcousticHandshakeMessageCodec.decode(
            AcousticHandshakeMessageCodec.encode(signed), sender, recipient
        ))
    }


    @Test
    fun keepaliveControlFramesRoundTripWithSequence() {
        listOf(
            AcousticHandshakeMessage.Type.KEEPALIVE,
            AcousticHandshakeMessage.Type.KEEPALIVE_ACK
        ).forEach { type ->
            val original = sample().copy(
                type = type,
                sequence = 17,
                text = if (type == AcousticHandshakeMessage.Type.KEEPALIVE) {
                    "Контроль акустического канала"
                } else {
                    "Акустический канал активен"
                }
            )
            val decoded = AcousticHandshakeMessageCodec.decode(
                AcousticHandshakeMessageCodec.encode(original), sender, recipient
            )
            assertEquals(original, decoded)
        }
    }

    @Test
    fun malformedAndTruncatedMessagesAreRejected() {
        val encoded = AcousticHandshakeMessageCodec.encode(sample())
        assertNull(AcousticHandshakeMessageCodec.decode(encoded.copyOf(encoded.size - 1), sender, recipient))
        assertNull(AcousticHandshakeMessageCodec.decode(byteArrayOf(1, 2, 3, 4), sender, recipient))
    }
}
