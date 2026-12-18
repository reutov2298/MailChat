package ru.mailchat.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class McP2PFrameCodecTest {
    private val pair = McCrypto.generate()
    private val publicKey = McCrypto.publicKey(pair)

    private fun sample() = McP2PFrameCodec.Frame(
        kind = "message",
        sessionId = "session-123456789",
        messageId = "message-123",
        chatId = "peer@example.com",
        sender = "me@example.com",
        recipient = "peer@example.com",
        sequence = 42L,
        timestampMs = 1_800_000_000_000L,
        payload = "Привет, P2P".toByteArray(Charsets.UTF_8)
    )

    @Test
    fun signedFrameRoundTripsAndBindsPeerAndSession() {
        val original = sample()
        val encoded = McP2PFrameCodec.encode(original, pair)
        val verified = McP2PFrameCodec.verify(
            encoded, original.sessionId, original.sender, original.recipient, publicKey
        )
        assertEquals(original.kind, verified.frame.kind)
        assertEquals(original.messageId, verified.frame.messageId)
        assertEquals(original.sequence, verified.frame.sequence)
        assertArrayEquals(original.payload, verified.frame.payload)
    }

    @Test
    fun signedHandshakeOfferFrameRoundTripsBeforeChannelAuthentication() {
        val original = sample().copy(
            kind = "handshake_offer",
            payload = """{"sessionId":"session-123456789","offer":"signed-offer"}""".toByteArray(Charsets.UTF_8)
        )
        val encoded = McP2PFrameCodec.encode(original, pair)
        val verified = McP2PFrameCodec.verify(
            encoded, original.sessionId, original.sender, original.recipient, publicKey
        )
        assertEquals("handshake_offer", verified.frame.kind)
        assertArrayEquals(original.payload, verified.frame.payload)
    }

    @Test
    fun signedHandshakeResponseFrameRoundTripsBeforeChannelAuthentication() {
        val original = sample().copy(
            kind = "handshake_response",
            payload = """{"sessionId":"session-123456789","response":"signed-response"}""".toByteArray(Charsets.UTF_8)
        )
        val encoded = McP2PFrameCodec.encode(original, pair)
        val verified = McP2PFrameCodec.verify(
            encoded, original.sessionId, original.sender, original.recipient, publicKey
        )
        assertEquals("handshake_response", verified.frame.kind)
        assertArrayEquals(original.payload, verified.frame.payload)
    }

    @Test
    fun signedHeartbeatFrameRoundTripsOnAuthenticatedChannel() {
        val original = sample().copy(
            kind = "heartbeat",
            messageId = "hb-12345678",
            payload = """{"sessionId":"session-123456789","sentAtMs":1800000000000}""".toByteArray(Charsets.UTF_8)
        )
        val encoded = McP2PFrameCodec.encode(original, pair)
        val verified = McP2PFrameCodec.verify(
            encoded, original.sessionId, original.sender, original.recipient, publicKey
        )
        assertEquals("heartbeat", verified.frame.kind)
        assertEquals(original.sessionId, verified.frame.sessionId)
        assertEquals(original.messageId, verified.frame.messageId)
        assertArrayEquals(original.payload, verified.frame.payload)
    }

    @Test
    fun rejectsWrongSession() {
        val frame = sample()
        val encoded = McP2PFrameCodec.encode(frame, pair)
        assertThrows(IllegalArgumentException::class.java) {
            McP2PFrameCodec.verify(encoded, "another-session-123", frame.sender, frame.recipient, publicKey)
        }
    }

    @Test
    fun rejectsWrongPinnedPublicKey() {
        val frame = sample()
        val encoded = McP2PFrameCodec.encode(frame, pair)
        val otherKey = McCrypto.publicKey(McCrypto.generate())
        assertThrows(IllegalArgumentException::class.java) {
            McP2PFrameCodec.verify(encoded, frame.sessionId, frame.sender, frame.recipient, otherKey)
        }
    }

    @Test
    fun rejectsTamperedPayload() {
        val frame = sample()
        val encoded = McP2PFrameCodec.encode(frame, pair)
        val tampered = String(encoded, Charsets.UTF_8)
            .replace("message-123", "message-124")
            .toByteArray(Charsets.UTF_8)
        assertThrows(Exception::class.java) {
            McP2PFrameCodec.verify(tampered, frame.sessionId, frame.sender, frame.recipient, publicKey)
        }
    }
}
