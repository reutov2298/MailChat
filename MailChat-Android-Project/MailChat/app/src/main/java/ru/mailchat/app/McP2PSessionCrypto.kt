package ru.mailchat.app

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic building blocks for an authenticated P2P session.
 *
 * The caller must authenticate the exchanged ephemeral X25519 public keys by
 * signing/binding them to the already pinned Ed25519 peer identity. This class
 * does not perform that handshake, persistence, replay protection, or transport.
 */
internal object McP2PSessionCrypto {
    private const val KEY_BYTES = 32
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val MAX_PLAINTEXT_BYTES = 524_288
    private val random = SecureRandom()

    data class SealedPayload(val nonce: ByteArray, val ciphertext: ByteArray) {
        fun encode(): ByteArray = nonce + ciphertext
    }

    fun generateEphemeralKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("X25519", McCrypto.provider).generateKeyPair()

    fun encodePublicKey(pair: KeyPair): String =
        Base64.getEncoder().encodeToString(pair.public.encoded)

    fun deriveSessionKey(
        localPrivateKey: java.security.PrivateKey,
        remotePublicKey: String,
        sessionId: String,
        localAddress: String,
        remoteAddress: String,
        transcriptHash: String = ""
    ): ByteArray {
        require(sessionId.length in 16..64) { "Invalid P2P session id" }
        val local = normalizeAddress(localAddress)
        val remote = normalizeAddress(remoteAddress)
        require(local != remote) { "P2P participants must be different" }
        val remoteKeyBytes = Base64.getDecoder().decode(remotePublicKey)
        val remoteKey = KeyFactory.getInstance("X25519", McCrypto.provider)
            .generatePublic(X509EncodedKeySpec(remoteKeyBytes))
        val agreement = KeyAgreement.getInstance("X25519", McCrypto.provider)
        agreement.init(localPrivateKey)
        agreement.doPhase(remoteKey, true)
        val sharedSecret = agreement.generateSecret()
        try {
            val participants = listOf(local, remote).sorted()
            require(transcriptHash.isEmpty() || transcriptHash.matches(Regex("^[0-9a-f]{64}$"))) {
                "Invalid P2P handshake transcript hash"
            }
            val context = ("MC-P2P-X25519-v1\n" + sessionId + "\n" +
                participants[0] + "\n" + participants[1] + "\n" + transcriptHash).toByteArray(Charsets.UTF_8)
            val salt = MessageDigest.getInstance("SHA-256").digest(context)
            return hkdfSha256(sharedSecret, salt, context, KEY_BYTES)
        } finally {
            sharedSecret.fill(0)
        }
    }

    fun encrypt(key: ByteArray, plaintext: ByteArray, associatedData: ByteArray): SealedPayload {
        require(key.size == KEY_BYTES) { "Invalid P2P session key" }
        require(plaintext.size <= MAX_PLAINTEXT_BYTES) { "P2P plaintext exceeds maximum size" }
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(associatedData)
        return SealedPayload(nonce, cipher.doFinal(plaintext))
    }

    fun decrypt(key: ByteArray, sealed: SealedPayload, associatedData: ByteArray): ByteArray {
        require(key.size == KEY_BYTES) { "Invalid P2P session key" }
        require(sealed.nonce.size == NONCE_BYTES) { "Invalid P2P nonce" }
        require(sealed.ciphertext.size in 16..(MAX_PLAINTEXT_BYTES + 16)) { "Invalid P2P ciphertext size" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, sealed.nonce))
        cipher.updateAAD(associatedData)
        return cipher.doFinal(sealed.ciphertext)
    }

    fun decode(encoded: ByteArray): SealedPayload {
        require(encoded.size in (NONCE_BYTES + 16)..(NONCE_BYTES + MAX_PLAINTEXT_BYTES + 16)) {
            "Invalid sealed P2P payload size"
        }
        return SealedPayload(encoded.copyOfRange(0, NONCE_BYTES), encoded.copyOfRange(NONCE_BYTES, encoded.size))
    }

    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val extract = Mac.getInstance("HmacSHA256")
        extract.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = extract.doFinal(ikm)
        try {
            val expand = Mac.getInstance("HmacSHA256")
            val output = ByteArray(length)
            var previous = ByteArray(0)
            var offset = 0
            var counter = 1
            while (offset < length) {
                expand.init(SecretKeySpec(prk, "HmacSHA256"))
                expand.update(previous)
                expand.update(info)
                expand.update(counter.toByte())
                previous = expand.doFinal()
                val count = minOf(previous.size, length - offset)
                previous.copyInto(output, offset, 0, count)
                offset += count
                counter++
            }
            previous.fill(0)
            return output
        } finally {
            prk.fill(0)
        }
    }

    private fun normalizeAddress(value: String): String =
        value.trim().lowercase(java.util.Locale.ROOT).also {
            require(it.length in 3..254 && '@' in it) { "Invalid MC address" }
        }
}
