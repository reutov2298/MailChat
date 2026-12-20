package ru.mailchat.ut.adapters.audio

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

/**
 * Canonical transcript primitives for first-contact acoustic key exchange.
 *
 * This class deliberately does not pin keys or establish trust. Callers verify
 * Ed25519 signatures and apply the approved automatic TOFU policy: first valid
 * identity is pinned, while a changed pinned key is rejected. The six-digit
 * transcript code is diagnostic only and is not a mandatory user-confirmation step.
 */
internal object AcousticFirstContactProtocol {
    private const val DOMAIN = "MC-UT-ACOUSTIC-FIRST-CONTACT-v1"

    data class Identity(
        val email: String,
        val ed25519PublicKey: String,
        val x25519PublicKey: String
    )

    data class Transcript(
        val sessionId: String,
        val initiator: Identity,
        val responder: Identity,
        val initiatorNonce: String,
        val responderNonce: String
    )

    /** Canonical transcript shared by signatures, X25519 key derivation and diagnostics. */
    fun canonicalTranscriptBytes(transcript: Transcript): ByteArray {
        require(transcript.sessionId.isNotBlank() && transcript.sessionId.length <= 128)
        val initiator = normalize(transcript.initiator)
        val responder = normalize(transcript.responder)
        require(initiator.email != responder.email)
        require(transcript.initiatorNonce.isNotBlank() && transcript.initiatorNonce.length <= 128)
        require(transcript.responderNonce.isNotBlank() && transcript.responderNonce.length <= 128)
        return listOf(
            DOMAIN,
            transcript.sessionId,
            initiator.email,
            initiator.ed25519PublicKey,
            initiator.x25519PublicKey,
            responder.email,
            responder.ed25519PublicKey,
            responder.x25519PublicKey,
            transcript.initiatorNonce,
            transcript.responderNonce
        ).joinToString("\u0000").toByteArray(StandardCharsets.UTF_8)
    }

    /** Same result on both devices because roles and field ordering are fixed. */
    fun verificationCode(transcript: Transcript): String {
        val canonical = canonicalTranscriptBytes(transcript)
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical)
        // Optional diagnostic fingerprint only; it is not a security decision.
        val value = ByteBuffer.wrap(digest, 0, 4).int.toLong() and 0xffffffffL
        return (value % 1_000_000L).toString().padStart(6, '0')
    }

    fun validPublicKeyEncoding(value: String, expectedBytes: Int = 44): Boolean =
        runCatching {
            val decoded = Base64.getDecoder().decode(value)
            decoded.isNotEmpty() && decoded.size <= 128 && (expectedBytes <= 0 || decoded.size == expectedBytes)
        }.getOrDefault(false)

    fun normalizeEmail(value: String): String {
        val normalized = value.trim().lowercase(java.util.Locale.ROOT)
        require(normalized.length in 3..254 && '@' in normalized)
        return normalized
    }

    private fun normalize(identity: Identity) = identity.copy(
        email = normalizeEmail(identity.email),
        ed25519PublicKey = identity.ed25519PublicKey.trim(),
        x25519PublicKey = identity.x25519PublicKey.trim()
    )
}
