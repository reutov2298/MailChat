package ru.mailchat.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.charset.StandardCharsets

class McP2PFrameCryptoTest {
    @Test
    fun messagePayloadIsPlaintextButEd25519SignatureAuthenticatesIt() {
        val alice=McCrypto.generate()
        val text="hello over direct P2P"
        val frame=McP2PFrameCodec.Frame("message","session-123456789","message-001",
            "alice@example.com","alice@example.com","bob@example.com",1L,
            1_800_000_000_000L,text.toByteArray(StandardCharsets.UTF_8))
        val encoded=McP2PFrameCodec.encode(frame,alice)
        assertTrue(String(encoded,StandardCharsets.UTF_8).contains(text))
        val verified=McP2PFrameCodec.verify(encoded,"session-123456789","alice@example.com",
            "bob@example.com",McCrypto.publicKey(alice))
        assertArrayEquals(text.toByteArray(StandardCharsets.UTF_8),verified.frame.payload)
    }

    @Test
    fun plaintextTamperingInvalidatesSignature() {
        val alice=McCrypto.generate()
        val frame=McP2PFrameCodec.Frame("message","session-123456789","message-002",
            "alice@example.com","alice@example.com","bob@example.com",2L,
            1_800_000_000_000L,"original".toByteArray())
        val encoded=String(McP2PFrameCodec.encode(frame,alice),StandardCharsets.UTF_8)
            .replace("original","tampered")
        assertThrows(IllegalArgumentException::class.java) {
            McP2PFrameCodec.verify(encoded.toByteArray(),"session-123456789",
                "alice@example.com","bob@example.com",McCrypto.publicKey(alice))
        }
    }
}
