package ru.mailchat.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class McP2PSessionCryptoTest {
    @Test
    fun bothPeersDeriveSameSessionKeyAndExchangeAuthenticatedCiphertext() {
        val alice = McP2PSessionCrypto.generateEphemeralKeyPair()
        val bob = McP2PSessionCrypto.generateEphemeralKeyPair()
        val aliceKey = McP2PSessionCrypto.deriveSessionKey(
            alice.private, McP2PSessionCrypto.encodePublicKey(bob),
            "session-123456789", "alice@example.com", "bob@example.com"
        )
        val bobKey = McP2PSessionCrypto.deriveSessionKey(
            bob.private, McP2PSessionCrypto.encodePublicKey(alice),
            "session-123456789", "bob@example.com", "alice@example.com"
        )
        assertArrayEquals(aliceKey, bobKey)
        val aad = "message-123|session-123456789".toByteArray()
        val plaintext = "Секретное сообщение MC".toByteArray(Charsets.UTF_8)
        val sealed = McP2PSessionCrypto.encrypt(aliceKey, plaintext, aad)
        assertArrayEquals(plaintext, McP2PSessionCrypto.decrypt(bobKey, sealed, aad))
    }

    @Test
    fun sessionKeyIsBoundToSessionAndParticipants() {
        val alice = McP2PSessionCrypto.generateEphemeralKeyPair()
        val bob = McP2PSessionCrypto.generateEphemeralKeyPair()
        val bobPublic = McP2PSessionCrypto.encodePublicKey(bob)
        val first = McP2PSessionCrypto.deriveSessionKey(
            alice.private, bobPublic, "session-123456789", "alice@example.com", "bob@example.com"
        )
        val otherSession = McP2PSessionCrypto.deriveSessionKey(
            alice.private, bobPublic, "session-987654321", "alice@example.com", "bob@example.com"
        )
        assertNotEquals(first.toList(), otherSession.toList())
    }

    @Test
    fun rejectsCiphertextTamperingAndWrongAssociatedData() {
        val alice = McP2PSessionCrypto.generateEphemeralKeyPair()
        val bob = McP2PSessionCrypto.generateEphemeralKeyPair()
        val key = McP2PSessionCrypto.deriveSessionKey(
            alice.private, McP2PSessionCrypto.encodePublicKey(bob),
            "session-123456789", "alice@example.com", "bob@example.com"
        )
        val sealed = McP2PSessionCrypto.encrypt(key, byteArrayOf(1, 2, 3), "aad".toByteArray())
        val changed = sealed.copy(ciphertext = sealed.ciphertext.clone().also { it[0] = (it[0].toInt() xor 1).toByte() })
        assertThrows(Exception::class.java) {
            McP2PSessionCrypto.decrypt(key, changed, "aad".toByteArray())
        }
        assertThrows(Exception::class.java) {
            McP2PSessionCrypto.decrypt(key, sealed, "wrong-aad".toByteArray())
        }
    }
}
