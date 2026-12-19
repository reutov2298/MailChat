package ru.mailchat.app

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * MC end-to-end encryption primitive.
 *
 * Uses a fresh ephemeral X25519 key per message, HKDF-SHA256 and AES-256-GCM.
 * The caller must bind the recipient encryption key to the already trusted
 * Ed25519 MC identity and must authenticate the envelope metadata separately.
 */
internal object McE2ECrypto {
    private const val NONCE_BYTES = 12
    private const val SALT_BYTES = 32
    private const val AES_KEY_BYTES = 32
    private const val MAX_PLAINTEXT_BYTES = 1_500_000
    private val random = SecureRandom()

    data class EncryptedPayload(
        val ephemeralPublicKey: String,
        val salt: String,
        val nonce: String,
        val ciphertext: String
    )

    fun generateKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("X25519", McCrypto.provider).generateKeyPair()

    fun publicKey(keyPair: KeyPair): String =
        Base64.getEncoder().encodeToString(keyPair.public.encoded)

    fun encrypt(
        plaintext: ByteArray,
        recipientPublicKey: String,
        associatedData: ByteArray
    ): EncryptedPayload {
        require(plaintext.isNotEmpty() && plaintext.size <= MAX_PLAINTEXT_BYTES)
        require(associatedData.size <= 16_384)
        val recipient = decodePublicKey(recipientPublicKey)
        val ephemeral = generateKeyPair()
        val sharedSecret = agree(ephemeral, recipient)
        var key: ByteArray? = null
        try {
            val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
            val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
            val derivedKey = hkdfSha256(sharedSecret, salt, "MC-E2E-v1".toByteArray(Charsets.UTF_8), AES_KEY_BYTES)
            key = derivedKey
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(derivedKey, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(associatedData)
            val ciphertext = cipher.doFinal(plaintext)
            return EncryptedPayload(
                Base64.getEncoder().encodeToString(ephemeral.public.encoded),
                Base64.getEncoder().encodeToString(salt),
                Base64.getEncoder().encodeToString(nonce),
                Base64.getEncoder().encodeToString(ciphertext)
            )
        } finally {
            sharedSecret.fill(0)
            key?.fill(0)
        }
    }

    fun decrypt(
        payload: EncryptedPayload,
        recipientPrivateKey: java.security.PrivateKey,
        associatedData: ByteArray
    ): ByteArray {
        require(associatedData.size <= 16_384)
        val ephemeralPublic = decodePublicKey(payload.ephemeralPublicKey)
        val salt = Base64.getDecoder().decode(payload.salt)
        val nonce = Base64.getDecoder().decode(payload.nonce)
        val ciphertext = Base64.getDecoder().decode(payload.ciphertext)
        require(salt.size == SALT_BYTES && nonce.size == NONCE_BYTES)
        require(ciphertext.size in 17..(MAX_PLAINTEXT_BYTES + 16))
        val sharedSecret = agree(recipientPrivateKey, ephemeralPublic)
        var key: ByteArray? = null
        try {
            val derivedKey = hkdfSha256(sharedSecret, salt, "MC-E2E-v1".toByteArray(Charsets.UTF_8), AES_KEY_BYTES)
            key = derivedKey
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(derivedKey, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(associatedData)
            val plaintext = cipher.doFinal(ciphertext)
            require(plaintext.size <= MAX_PLAINTEXT_BYTES)
            return plaintext
        } finally {
            sharedSecret.fill(0)
            key?.fill(0)
        }
    }

    private fun agree(local: KeyPair, remote: PublicKey): ByteArray = agree(local.private, remote)

    private fun agree(localPrivate: java.security.PrivateKey, remotePublic: PublicKey): ByteArray {
        val agreement = KeyAgreement.getInstance("X25519", McCrypto.provider)
        agreement.init(localPrivate)
        agreement.doPhase(remotePublic, true)
        return agreement.generateSecret()
    }

    private fun decodePublicKey(encoded: String): PublicKey =
        KeyFactory.getInstance("X25519", McCrypto.provider).generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(encoded))
        )

    /** RFC 5869 HKDF-SHA256, one 32-byte output block for AES-256. */
    private fun hkdfSha256(
        inputKeyMaterial: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        outputBytes: Int
    ): ByteArray {
        val extract = Mac.getInstance("HmacSHA256")
        extract.init(SecretKeySpec(salt, "HmacSHA256"))
        val pseudorandomKey = extract.doFinal(inputKeyMaterial)
        val expand = Mac.getInstance("HmacSHA256")
        expand.init(SecretKeySpec(pseudorandomKey, "HmacSHA256"))
        val block = expand.doFinal(info + byteArrayOf(1))
        return try {
            block.copyOf(outputBytes)
        } finally {
            pseudorandomKey.fill(0)
            block.fill(0)
        }
    }
}
