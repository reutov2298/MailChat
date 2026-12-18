package ru.mailchat.app

import java.security.KeyFactory
import java.security.KeyPair
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import java.security.SecureRandom

/**
 * Signed ephemeral-key handshake. Every identity key is checked against an independently
 * pinned Ed25519 key supplied by the caller. No key learned from the handshake is trusted.
 */
internal object McP2PHandshake {
    private const val MAX_CLOCK_SKEW_MS = 120_000L
    private const val NONCE_BYTES = 32
    private val random = SecureRandom()

    data class Offer(
        val sessionId: String,
        val initiator: String,
        val responder: String,
        val createdAtMs: Long,
        val nonce: String,
        val ephemeralPublicKey: String,
        val identityPublicKey: String,
        val signature: String
    )

    data class Response(
        val sessionId: String,
        val initiator: String,
        val responder: String,
        val offerHash: String,
        val createdAtMs: Long,
        val nonce: String,
        val ephemeralPublicKey: String,
        val identityPublicKey: String,
        val signature: String
    )

    data class InitiatorState internal constructor(
        val offer: Offer,
        internal val ephemeralKeyPair: KeyPair
    )

    data class ResponderState(
        val response: Response,
        val sessionKey: ByteArray
    )

    fun createOffer(
        identity: KeyPair,
        sessionId: String,
        initiator: String,
        responder: String
    ): InitiatorState {
        val from = address(initiator)
        val to = address(responder)
        require(from != to)
        require(sessionId.length in 16..64)
        val ephemeral = McP2PSessionCrypto.generateEphemeralKeyPair()
        val unsigned = Offer(
            sessionId, from, to, System.currentTimeMillis(), nonce(),
            McP2PSessionCrypto.encodePublicKey(ephemeral),
            McCrypto.publicKey(identity), ""
        )
        val signed = unsigned.copy(signature = sign(identity, canonical(unsigned)))
        return InitiatorState(signed, ephemeral)
    }

    fun acceptOffer(
        offer: Offer,
        expectedInitiatorIdentityKey: String,
        responderIdentity: KeyPair,
        nowMs: Long = System.currentTimeMillis()
    ): ResponderState {
        validateOffer(offer, expectedInitiatorIdentityKey, nowMs)
        val responder = address(offer.responder)
        require(McCrypto.publicKey(responderIdentity).isNotBlank())
        val ephemeral = McP2PSessionCrypto.generateEphemeralKeyPair()
        val unsigned = Response(
            offer.sessionId, address(offer.initiator), responder, hash(canonical(offer) + "\n" + offer.signature),
            nowMs, nonce(), McP2PSessionCrypto.encodePublicKey(ephemeral),
            McCrypto.publicKey(responderIdentity), ""
        )
        val response = unsigned.copy(signature = sign(responderIdentity, canonical(unsigned)))
        val transcript = transcriptHash(offer, response)
        val key = McP2PSessionCrypto.deriveSessionKey(
            ephemeral.private, offer.ephemeralPublicKey, offer.sessionId,
            responder, offer.initiator, transcript
        )
        return ResponderState(response, key)
    }

    fun finishInitiator(
        state: InitiatorState,
        response: Response,
        expectedResponderIdentityKey: String,
        nowMs: Long = System.currentTimeMillis()
    ): ByteArray {
        val offer = state.offer
        require(response.sessionId == offer.sessionId)
        require(address(response.initiator) == address(offer.initiator))
        require(address(response.responder) == address(offer.responder))
        require(response.offerHash == hash(canonical(offer) + "\n" + offer.signature)) {
            "P2P handshake offer transcript mismatch"
        }
        require(kotlin.math.abs(nowMs - response.createdAtMs) <= MAX_CLOCK_SKEW_MS) {
            "P2P handshake response expired"
        }
        require(response.identityPublicKey == expectedResponderIdentityKey) {
            "P2P responder identity key is not pinned"
        }
        require(Base64.getDecoder().decode(response.nonce).size == NONCE_BYTES) {
            "Invalid P2P handshake response nonce"
        }
        verifyX25519(response.ephemeralPublicKey)
        verifySignature(expectedResponderIdentityKey, canonical(response), response.signature)
        val transcript = transcriptHash(offer, response)
        return McP2PSessionCrypto.deriveSessionKey(
            state.ephemeralKeyPair.private, response.ephemeralPublicKey, offer.sessionId,
            offer.initiator, offer.responder, transcript
        )
    }

    private fun validateOffer(offer: Offer, expectedIdentityKey: String, nowMs: Long) {
        require(offer.sessionId.length in 16..64)
        require(address(offer.initiator) != address(offer.responder))
        require(kotlin.math.abs(nowMs - offer.createdAtMs) <= MAX_CLOCK_SKEW_MS) {
            "P2P handshake offer expired"
        }
        require(offer.identityPublicKey == expectedIdentityKey) {
            "P2P initiator identity key is not pinned"
        }
        require(Base64.getDecoder().decode(offer.nonce).size == NONCE_BYTES)
        verifyX25519(offer.ephemeralPublicKey)
        verifySignature(expectedIdentityKey, canonical(offer), offer.signature)
    }

    private fun transcriptHash(offer: Offer, response: Response): String =
        hash(canonical(offer) + "\n" + offer.signature + "\n" +
            canonical(response) + "\n" + response.signature)

    private fun canonical(offer: Offer): String = listOf(
        "MC-P2P-HANDSHAKE-OFFER-v1", offer.sessionId, address(offer.initiator),
        address(offer.responder), offer.createdAtMs.toString(), offer.nonce,
        offer.ephemeralPublicKey, offer.identityPublicKey
    ).joinToString("\n")

    private fun canonical(response: Response): String = listOf(
        "MC-P2P-HANDSHAKE-RESPONSE-v1", response.sessionId, address(response.initiator),
        address(response.responder), response.offerHash, response.createdAtMs.toString(),
        response.nonce, response.ephemeralPublicKey, response.identityPublicKey
    ).joinToString("\n")

    private fun sign(identity: KeyPair, value: String): String =
        McCrypto.sign(identity, value.toByteArray(Charsets.UTF_8))

    private fun verifySignature(publicKey: String, value: String, signature: String) {
        val decoded = Base64.getDecoder().decode(publicKey)
        val key = KeyFactory.getInstance("Ed25519", McCrypto.provider)
            .generatePublic(X509EncodedKeySpec(decoded))
        require(McCrypto.verify(key, value.toByteArray(Charsets.UTF_8), signature)) {
            "P2P handshake signature invalid"
        }
    }

    private fun verifyX25519(publicKey: String) {
        val encoded = Base64.getDecoder().decode(publicKey)
        KeyFactory.getInstance("X25519", McCrypto.provider)
            .generatePublic(X509EncodedKeySpec(encoded))
    }

    private fun nonce(): String = Base64.getEncoder().encodeToString(ByteArray(NONCE_BYTES).also(random::nextBytes))
    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun address(value: String): String = value.trim().lowercase(Locale.ROOT).also {
        require(it.length in 3..254 && '@' in it)
    }
}
