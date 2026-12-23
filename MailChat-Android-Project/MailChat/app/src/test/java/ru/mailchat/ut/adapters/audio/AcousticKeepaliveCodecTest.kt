package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class AcousticKeepaliveCodecTest {
    private val sender = "ed25519:" + "11".repeat(32)
    private val recipient = "ed25519:" + "22".repeat(32)

    private fun sample() = AcousticKeepaliveMessage(
        type = AcousticKeepaliveMessage.Type.KEEPALIVE,
        sessionId = "123e4567-e89b-12d3-a456-426614174000",
        senderNodeId = sender,
        recipientNodeId = recipient,
        transferId = "keepalive-transfer-17",
        sequence = 17L,
        receiveLevelDbfsX10 = -425,
        senderPublicKey = Base64.getEncoder().encodeToString(ByteArray(44) { 1 }),
        signature = Base64.getEncoder().encodeToString(ByteArray(64) { 2 })
    )

    @Test
    fun keepaliveMessageRoundTripsSignedFields() {
        val original = sample()
        val encoded = AcousticKeepaliveCodec.encode(original)
        assertTrue(AcousticKeepaliveCodec.isMessage(encoded))
        assertEquals(original, AcousticKeepaliveCodec.decode(encoded, sender, recipient))
        assertTrue(encoded.size < 200)
    }

    @Test
    fun signatureDoesNotChangeCanonicalBytesAndSurvivesWireEncoding() {
        val unsigned = sample().copy(signature = Base64.getEncoder().encodeToString(ByteArray(64)))
        val signed = unsigned.copy(signature = Base64.getEncoder().encodeToString(ByteArray(64) { 7 }))
        assertArrayEquals(
            AcousticKeepaliveCodec.canonicalBytes(unsigned),
            AcousticKeepaliveCodec.canonicalBytes(signed)
        )
        assertEquals(signed, AcousticKeepaliveCodec.decode(
            AcousticKeepaliveCodec.encode(signed), sender, recipient
        ))
    }


    @Test
    fun keepaliveControlFramesRoundTripWithSequence() {
        listOf(
            AcousticKeepaliveMessage.Type.KEEPALIVE,
            AcousticKeepaliveMessage.Type.KEEPALIVE_ACK
        ).forEach { type ->
            val original = sample().copy(
                type = type,
                sequence = 17L,
                acknowledgedTransferId = if (type == AcousticKeepaliveMessage.Type.KEEPALIVE_ACK) {
                    "keepalive-transfer-ack-17"
                } else null
            )
            val decoded = AcousticKeepaliveCodec.decode(
                AcousticKeepaliveCodec.encode(original), sender, recipient
            )
            assertEquals(original, decoded)
        }
    }

    @Test
    fun sequenceUsesSignedPositiveLongRange() {
        val original = sample().copy(sequence = Long.MAX_VALUE)
        val decoded = AcousticKeepaliveCodec.decode(
            AcousticKeepaliveCodec.encode(original), sender, recipient
        )
        assertEquals(Long.MAX_VALUE, decoded?.sequence)
    }

    @Test
    fun signatureCanonicalBytesBindBothOwnAndAcknowledgedTransferIds() {
        val original = sample()
        assertFalse(AcousticKeepaliveCodec.canonicalBytes(original).contentEquals(
            AcousticKeepaliveCodec.canonicalBytes(original.copy(transferId = "different-transfer-17"))
        ))
        val ack = original.copy(
            type = AcousticKeepaliveMessage.Type.KEEPALIVE_ACK,
            transferId = "keepalive-ack-transfer-17",
            acknowledgedTransferId = "keepalive-transfer-17"
        )
        assertFalse(AcousticKeepaliveCodec.canonicalBytes(ack).contentEquals(
            AcousticKeepaliveCodec.canonicalBytes(ack.copy(acknowledgedTransferId = "different-transfer-17"))
        ))
    }

    @Test
    fun malformedAndTruncatedMessagesAreRejected() {
        val encoded = AcousticKeepaliveCodec.encode(sample())
        assertNull(AcousticKeepaliveCodec.decode(encoded.copyOf(encoded.size - 1), sender, recipient))
        assertNull(AcousticKeepaliveCodec.decode(byteArrayOf(1, 2, 3, 4), sender, recipient))
    }
}
