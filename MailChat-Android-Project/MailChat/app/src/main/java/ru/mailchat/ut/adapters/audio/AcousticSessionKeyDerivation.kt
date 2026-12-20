package ru.mailchat.ut.adapters.audio

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** HKDF-SHA256 session key and direction-specific proofs for the authenticated acoustic link. */
internal object AcousticSessionKeyDerivation {
    private val domain = "MC-UT-ACOUSTIC-SESSION-v2".toByteArray(StandardCharsets.US_ASCII)
    private val secureRandom = SecureRandom()
    private const val GCM_NONCE_BYTES = 12
    private const val GCM_TAG_BYTES = 16

    fun derive(sharedSecret: ByteArray, transcript: ByteArray): ByteArray {
        require(sharedSecret.size == 32 && sharedSecret.any { it != 0.toByte() }) {
            "X25519 shared secret must be 32 non-zero bytes"
        }
        require(transcript.isNotEmpty() && transcript.size <= 4_096)
        val salt = MessageDigest.getInstance("SHA-256").digest(domain + transcript)
        val pseudorandomKey = hmac(salt, sharedSecret)
        return try {
            hmac(pseudorandomKey, domain + transcript + byteArrayOf(0x01)).copyOf(32)
        } finally {
            pseudorandomKey.fill(0)
        }
    }

    fun proof(sessionKey: ByteArray, label: String, transcript: ByteArray): String {
        require(sessionKey.size == 32)
        require(label.matches(Regex("[A-Z0-9_]{1,48}")))
        require(transcript.isNotEmpty() && transcript.size <= 4_096)
        val message = domain + byteArrayOf(0) +
            label.toByteArray(StandardCharsets.US_ASCII) + byteArrayOf(0) + transcript
        return Base64.getEncoder().encodeToString(hmac(sessionKey, message))
    }

    fun verify(sessionKey: ByteArray, label: String, transcript: ByteArray, encodedProof: String): Boolean {
        if (sessionKey.size != 32 || encodedProof.length !in 40..48) return false
        val supplied = runCatching { Base64.getDecoder().decode(encodedProof) }.getOrNull() ?: return false
        if (supplied.size != 32) return false
        val expected = runCatching { Base64.getDecoder().decode(proof(sessionKey, label, transcript)) }
            .getOrNull() ?: return false
        return MessageDigest.isEqual(expected, supplied)
    }

    fun encrypt(sessionKey: ByteArray, label: String, transcript: ByteArray, plaintext: ByteArray): String {
        require(sessionKey.size == 32)
        require(label.matches(Regex("[A-Z0-9_]{1,48}")))
        require(transcript.isNotEmpty() && transcript.size <= 4_096)
        require(plaintext.isNotEmpty() && plaintext.size <= 256)
        val nonce = ByteArray(GCM_NONCE_BYTES).also(secureRandom::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(sessionKey, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad(label, transcript))
        val encrypted = cipher.doFinal(plaintext)
        return Base64.getEncoder().encodeToString(nonce + encrypted)
    }

    fun decrypt(sessionKey: ByteArray, label: String, transcript: ByteArray, encoded: String): ByteArray? {
        if (sessionKey.size != 32 || !label.matches(Regex("[A-Z0-9_]{1,48}")) ||
            transcript.isEmpty() || transcript.size > 4_096 || encoded.length !in 52..700
        ) return null
        val combined = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull() ?: return null
        if (combined.size !in (GCM_NONCE_BYTES + GCM_TAG_BYTES + 1)..512) return null
        return runCatching {
            val nonce = combined.copyOfRange(0, GCM_NONCE_BYTES)
            val ciphertext = combined.copyOfRange(GCM_NONCE_BYTES, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(sessionKey, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(aad(label, transcript))
            cipher.doFinal(ciphertext)
        }.getOrNull()
    }

    private fun aad(label: String, transcript: ByteArray): ByteArray =
        domain + byteArrayOf(0) + label.toByteArray(StandardCharsets.US_ASCII) + byteArrayOf(0) + transcript

    fun fingerprint(sessionKey: ByteArray): String {
        require(sessionKey.size == 32)
        return MessageDigest.getInstance("SHA-256").digest(sessionKey)
            .take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun hmac(key: ByteArray, message: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(message)
    }
}
