package ru.mailchat.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Base64

class McP2PFrameCryptoTest {
    private fun frame(
        kind: String = "message",
        messageId: String = "message-001",
        sequence: Long = 1L,
        payload: ByteArray = "secret message".toByteArray()
    ) = McP2PFrameCodec.Frame(
        kind, "session-123456789", messageId, "alice@example.com",
        "alice@example.com", "bob@example.com", sequence,
        1_800_000_000_000L, payload
    )

    @Test
    fun signedEnvelopeContainsCiphertextAndDecryptsOnlyWithSessionKey() {
        val alice = McCrypto.generate()
        val bob = McCrypto.generate()
        val key = ByteArray(32) { it.toByte() }
        val sealedFrame = McP2PFrameCrypto.seal(frame(), key)
        assertFalse(String(sealedFrame.payload, Charsets.ISO_8859_1).contains("secret message"))
        val encoded = McP2PFrameCodec.encode(sealedFrame, alice)
        val verified = McP2PFrameCodec.verify(
            encoded, "session-123456789", "alice@example.com",
            "bob@example.com", McCrypto.publicKey(alice)
        )
        val opened = McP2PFrameCrypto.open(verified, key)
        assertArrayEquals("secret message".toByteArray(), opened.frame.payload)
        assertThrows(Exception::class.java) {
            McP2PFrameCrypto.open(verified, ByteArray(32) { (it + 1).toByte() })
        }
    }

    @Test
    fun associatedDataPreventsFrameHeaderSubstitution() {
        val key = ByteArray(32) { (it * 3).toByte() }
        val sealed = McP2PFrameCrypto.seal(frame(), key)
        val moved = McP2PFrameCodec.VerifiedFrame(
            sealed.copy(messageId = "message-002"), Base64.getEncoder().encodeToString(ByteArray(0)), "key"
        )
        assertThrows(Exception::class.java) { McP2PFrameCrypto.open(moved, key) }
        val changedSequence = McP2PFrameCodec.VerifiedFrame(
            sealed.copy(sequence = 2L), "identity", "key"
        )
        assertThrows(Exception::class.java) { McP2PFrameCrypto.open(changedSequence, key) }
    }

    @Test
    fun everyFrameKindAndSequenceUsesIndependentAad() {
        val key = ByteArray(32) { 7 }
        val message = McP2PFrameCrypto.seal(frame("message", "id-1", 1), key)
        val ack = McP2PFrameCrypto.seal(frame("ack", "id-1", 2, "id-1".toByteArray()), key)
        assertNotEquals(message.payload.toList(), ack.payload.toList())
        val verifiedAck = McP2PFrameCodec.VerifiedFrame(ack, "identity", "key")
        assertArrayEquals("id-1".toByteArray(), McP2PFrameCrypto.open(verifiedAck, key).frame.payload)
    }
}
