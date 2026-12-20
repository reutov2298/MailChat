package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class AcousticFirstContactMessageCodecTest {
    private fun message() = AcousticFirstContactMessageCodec.Message(
        type = AcousticFirstContactMessageCodec.Type.KEY_OFFER,
        sessionId = "11111111-2222-3333-4444-555555555555",
        senderEmail = "alice@example.com",
        recipientEmail = "bob@example.com",
        senderNodeId = "ed25519:" + "a".repeat(64),
        recipientNodeId = "mail:" + "b".repeat(64),
        ed25519PublicKey = Base64.getEncoder().encodeToString(ByteArray(44) { 1 }),
        x25519PublicKey = Base64.getEncoder().encodeToString(ByteArray(44) { 2 }),
        senderNonce = "0123456789abcdef0123456789abcdef",
        signature = Base64.getEncoder().encodeToString(ByteArray(64) { 3 })
    )

    @Test fun signedOfferRoundTripsWithoutLosingFields() {
        val original = message()
        val decoded = AcousticFirstContactMessageCodec.decode(AcousticFirstContactMessageCodec.encode(original))
        assertNotNull(decoded)
        assertEquals(original, decoded)
    }

    @Test fun signedBroadcastOfferRoundTrips() {
        val original = message().copy(
            recipientEmail = "*",
            recipientNodeId = AcousticFirstContactMessageCodec.BROADCAST_NODE_ID
        )
        val decoded = AcousticFirstContactMessageCodec.decode(AcousticFirstContactMessageCodec.encode(original))
        assertEquals(original, decoded)
    }

    @Test fun broadcastDestinationIsOnlyAllowedForKeyOffer() {
        val invalid = message().copy(
            type = AcousticFirstContactMessageCodec.Type.KEY_ACK,
            recipientEmail = "*",
            recipientNodeId = AcousticFirstContactMessageCodec.BROADCAST_NODE_ID,
            peerNonce = "0123456789abcdef"
        )
        org.junit.Assert.assertTrue(runCatching {
            AcousticFirstContactMessageCodec.encode(invalid)
        }.isFailure)
    }

    @Test fun rejectsOfferWithUnexpectedAckFields() {
        val invalid = message().copy(peerNonce = "0123456789abcdef")
        val encoded = runCatching { AcousticFirstContactMessageCodec.encode(invalid) }
        org.junit.Assert.assertTrue(encoded.isFailure)
    }

    @Test fun rejectsTruncatedAndUnrelatedPayloads() {
        assertNull(AcousticFirstContactMessageCodec.decode(byteArrayOf(1, 2, 3)))
        assertNull(AcousticFirstContactMessageCodec.decode(ByteArray(64)))
    }
}
