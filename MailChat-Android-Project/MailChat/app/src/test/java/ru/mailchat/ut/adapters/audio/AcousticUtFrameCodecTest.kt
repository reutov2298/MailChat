package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.mailchat.ut.adapters.UtFrameWireCodec
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtFrame

class AcousticUtFrameCodecTest {
    private fun frame(payload: ByteArray) = UtFrame(
        protocolVersion = 1,
        transferId = TransferId("12345678-1234-1234-1234-123456789abc"),
        frameId = "12345678-1234-1234-1234-123456789abc-0000",
        senderNodeId = "ed25519:" + "11".repeat(32),
        recipientNodeId = "ed25519:" + "22".repeat(32),
        createdAtMs = 1_700_000_000_000L,
        expiresAtMs = 1_700_086_400_000L,
        chunkIndex = 0,
        chunkCount = 1,
        payload = payload
    )

    @Test
    fun compactFrameRoundTripsAllUtFieldsAndPayload() {
        val original = frame(ByteArray(1_024) { index -> (index * 37).toByte() })
        val decoded = AcousticUtFrameCodec.decode(AcousticUtFrameCodec.encode(original))

        assertEquals(original.protocolVersion, decoded.protocolVersion)
        assertEquals(original.transferId, decoded.transferId)
        assertEquals(original.frameId, decoded.frameId)
        assertEquals(original.senderNodeId, decoded.senderNodeId)
        assertEquals(original.recipientNodeId, decoded.recipientNodeId)
        assertEquals(original.createdAtMs, decoded.createdAtMs)
        assertEquals(original.expiresAtMs, decoded.expiresAtMs)
        assertEquals(original.chunkIndex, decoded.chunkIndex)
        assertEquals(original.chunkCount, decoded.chunkCount)
        assertArrayEquals(original.payload, decoded.payload)
    }

    @Test
    fun addressRoutedFirstContactRecipientRoundTrips() {
        val original = frame(byteArrayOf(7, 8, 9)).copy(
            recipientNodeId = "mail:" + "33".repeat(32)
        )
        val decoded = AcousticUtFrameCodec.decode(AcousticUtFrameCodec.encode(original))
        assertEquals(original.senderNodeId, decoded.senderNodeId)
        assertEquals(original.recipientNodeId, decoded.recipientNodeId)
    }

    @Test
    fun compactEnvelopeIsSmallerThanGenericJsonBase64Envelope() {
        val original = frame(ByteArray(1_024) { index -> (index * 37).toByte() })
        val compactSize = AcousticUtFrameCodec.encode(original).size
        val genericSize = UtFrameWireCodec.encode(original).size

        assertTrue("compact=$compactSize generic=$genericSize", compactSize < genericSize)
    }

    @Test(expected = IllegalArgumentException::class)
    fun trailingBytesAreRejected() {
        val encoded = AcousticUtFrameCodec.encode(frame(byteArrayOf(1, 2, 3))) + byteArrayOf(0)
        AcousticUtFrameCodec.decode(encoded)
    }

    @Test(expected = IllegalArgumentException::class)
    fun truncatedPayloadIsRejected() {
        val encoded = AcousticUtFrameCodec.encode(frame(byteArrayOf(1, 2, 3))).dropLast(1).toByteArray()
        AcousticUtFrameCodec.decode(encoded)
    }
}
