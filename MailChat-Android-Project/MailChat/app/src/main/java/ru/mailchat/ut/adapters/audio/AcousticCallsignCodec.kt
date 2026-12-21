package ru.mailchat.ut.adapters.audio

import java.security.MessageDigest
import java.util.Base64

/**
 * Compact identity beacon for UT Acoustic v2.
 *
 * The call sign carries the complete X.509-encoded Ed25519 public key (44 bytes),
 * not an email address, random alias, or trusted assertion. The DMT frame CRC
 * protects the over-the-air payload; callers must still validate the key and
 * later require a signature proving possession of the private key.
 */
internal object AcousticCallsignCodec {
    private const val MAGIC = 0x4D434351 // "MCCQ"
    private const val VERSION = 1
    private const val ED25519_X509_BYTES = 44
    private const val HEADER_BYTES = 5
    private val ED25519_X509_PREFIX = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    )

    data class Callsign(
        val publicKey: String,
        val nodeId: String
    )

    fun encode(ed25519PublicKeyBase64: String): ByteArray {
        val key = decodeAndValidateKey(ed25519PublicKeyBase64)
        return ByteArray(HEADER_BYTES + key.size).also { payload ->
            payload[0] = (MAGIC ushr 24).toByte()
            payload[1] = (MAGIC ushr 16).toByte()
            payload[2] = (MAGIC ushr 8).toByte()
            payload[3] = MAGIC.toByte()
            payload[4] = VERSION.toByte()
            key.copyInto(payload, HEADER_BYTES)
        }
    }

    fun decode(payload: ByteArray): Callsign? {
        if (payload.size != HEADER_BYTES + ED25519_X509_BYTES) return null
        val magic = ((payload[0].toInt() and 0xff) shl 24) or
            ((payload[1].toInt() and 0xff) shl 16) or
            ((payload[2].toInt() and 0xff) shl 8) or
            (payload[3].toInt() and 0xff)
        if (magic != MAGIC || (payload[4].toInt() and 0xff) != VERSION) return null
        val key = payload.copyOfRange(HEADER_BYTES, payload.size)
        if (!key.copyOfRange(0, ED25519_X509_PREFIX.size).contentEquals(ED25519_X509_PREFIX)) return null
        val encoded = Base64.getEncoder().encodeToString(key)
        return Callsign(encoded, nodeId(key))
    }

    fun nodeId(ed25519PublicKeyBase64: String): String =
        nodeId(decodeAndValidateKey(ed25519PublicKeyBase64))

    private fun nodeId(encodedKey: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(encodedKey)
        return "ed25519:" + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun decodeAndValidateKey(value: String): ByteArray {
        val key = Base64.getDecoder().decode(value)
        require(key.size == ED25519_X509_BYTES) { "Ed25519 public key must use the 44-byte X.509 encoding" }
        require(key.copyOfRange(0, ED25519_X509_PREFIX.size).contentEquals(ED25519_X509_PREFIX)) {
            "Invalid Ed25519 X.509 public-key prefix"
        }
        return key
    }
}
