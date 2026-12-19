package ru.mailchat.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McE2ECryptoTest {
    @Test
    fun x25519AeadRoundTrip() {
        val recipient = McE2ECrypto.generateKeyPair()
        val plaintext = "Привет! Это тест MC E2E.".toByteArray(Charsets.UTF_8)
        val aad = "message-id|sender|recipient|v1".toByteArray(Charsets.UTF_8)

        val encrypted = McE2ECrypto.encrypt(plaintext, McE2ECrypto.publicKey(recipient), aad)
        val decrypted = McE2ECrypto.decrypt(encrypted, recipient.private, aad)

        assertArrayEquals(plaintext, decrypted)
        assertNotEquals(String(plaintext, Charsets.UTF_8), encrypted.ciphertext)
    }

    @Test
    fun eachEncryptionUsesFreshEphemeralKeyAndNonce() {
        val recipient = McE2ECrypto.generateKeyPair()
        val plaintext = "same content".toByteArray()
        val publicKey = McE2ECrypto.publicKey(recipient)
        val first = McE2ECrypto.encrypt(plaintext, publicKey, byteArrayOf(1))
        val second = McE2ECrypto.encrypt(plaintext, publicKey, byteArrayOf(1))

        assertNotEquals(first.ephemeralPublicKey, second.ephemeralPublicKey)
        assertNotEquals(first.nonce, second.nonce)
        assertNotEquals(first.ciphertext, second.ciphertext)
    }

    @Test(expected = javax.crypto.AEADBadTagException::class)
    fun wrongAssociatedDataIsRejected() {
        val recipient = McE2ECrypto.generateKeyPair()
        val encrypted = McE2ECrypto.encrypt(
            "secret".toByteArray(),
            McE2ECrypto.publicKey(recipient),
            "recipient-A".toByteArray()
        )
        McE2ECrypto.decrypt(encrypted, recipient.private, "recipient-B".toByteArray())
    }

    @Test(expected = javax.crypto.AEADBadTagException::class)
    fun tamperedCiphertextIsRejected() {
        val recipient = McE2ECrypto.generateKeyPair()
        val encrypted = McE2ECrypto.encrypt(
            "secret".toByteArray(),
            McE2ECrypto.publicKey(recipient),
            byteArrayOf(9, 8, 7)
        )
        val bytes = java.util.Base64.getDecoder().decode(encrypted.ciphertext)
        bytes[0] = (bytes[0].toInt() xor 1).toByte()
        val tampered = encrypted.copy(ciphertext = java.util.Base64.getEncoder().encodeToString(bytes))
        McE2ECrypto.decrypt(tampered, recipient.private, byteArrayOf(9, 8, 7))
    }
}
