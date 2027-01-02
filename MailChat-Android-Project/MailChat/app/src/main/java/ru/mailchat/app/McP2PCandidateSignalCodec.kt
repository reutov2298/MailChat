package ru.mailchat.app

import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPair
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID

/**
 * Small, identity-signed UDP envelope for exchanging P2P candidates after the
 * initial MC/Gmail invitation. It contains connection candidates only, never
 * diagnostic reports or user message content.
 */
internal object McP2PCandidateSignalCodec {
    private const val PREFIX = "MC-P2P-CANDIDATES|"
    private const val VERSION = 1
    private const val MAX_WIRE_BYTES = 1200
    private const val MAX_AGE_MS = 300_000L
    private const val MAX_FUTURE_SKEW_MS = 30_000L

    data class Signal(
        val sessionId: String,
        val sender: String,
        val recipient: String,
        val createdAtMs: Long,
        val nonce: String,
        val candidates: McP2PDiagnostics.Candidates
    )

    fun encode(
        sessionId: String,
        sender: String,
        recipient: String,
        candidates: McP2PDiagnostics.Candidates,
        createdAtMs: Long,
        keyPair: KeyPair
    ): String {
        require(runCatching { UUID.fromString(sessionId) }.isSuccess) { "Invalid P2P session ID" }
        val normalizedSender = sender.trim().lowercase()
        val normalizedRecipient = recipient.trim().lowercase()
        require(normalizedSender.isNotBlank() && normalizedRecipient.isNotBlank() &&
            normalizedSender != normalizedized(normalizedRecipient)) { "Invalid P2P signal peers" }
        val nonce = UUID.randomUUID().toString()
        val canonical = canonical(sessionId, normalizedSender, normalizedRecipient, createdAtMs, nonce, candidates)
        val signature = McCrypto.sign(keyPair, canonical.toByteArray(Charsets.UTF_8))
        val envelope = JSONObject()
            .put("v", VERSION)
            .put("sessionId", sessionId)
            .put("sender", normalizedSender)
            .put("recipient", normalizedRecipient)
            .put("createdAtMs", createdAtMs)
            .put("nonce", nonce)
            .put("candidates", candidates.toJson())
            .put("signature", signature)
        val wire = PREFIX + Base64.getEncoder().encodeToString(envelope.toString().toByteArray(Charsets.UTF_8))
        require(wire.toByteArray(Charsets.UTF_8).size <= MAX_WIRE_BYTES) { "P2P candidate signal exceeds UDP limit" }
        return wire
    }

    fun verify(
        wire: String,
        expectedSessionId: String,
        expectedSender: String,
        expectedRecipient: String,
        pinnedPublicKey: String,
        nowMs: Long = System.currentTimeMillis()
    ): Signal {
        require(wire.startsWith(PREFIX)) { "Invalid P2P candidate signal prefix" }
        require(wire.toByteArray(Charsets.UTF_8).size <= MAX_WIRE_BYTES) { "P2P candidate signal too large" }
        val encoded = wire.removePrefix(PREFIX)
        val json = JSONObject(String(Base64.getDecoder().decode(encoded), Charsets.UTF_8))
        require(json.optInt("v", -1) == VERSION) { "Unsupported P2P candidate signal version" }
        val sessionId = json.getString("sessionId")
        val sender = json.getString("sender").trim().lowercase()
        val recipient = json.getString("recipient").trim().lowercase()
        val createdAtMs = json.getLong("createdAtMs")
        val nonce = json.getString("nonce")
        require(sessionId == expectedSessionId) { "P2P candidate signal session mismatch" }
        require(sender == expectedSender.trim().lowercase()) { "P2P candidate signal sender mismatch" }
        require(recipient == expectedRecipient.trim().lowercase()) { "P2P candidate signal recipient mismatch" }
        require(nowMs - createdAtMs in -MAX_FUTURE_SKEW_MS..MAX_AGE_MS) { "P2P candidate signal expired" }
        require(runCatching { UUID.fromString(nonce) }.isSuccess) { "Invalid P2P candidate signal nonce" }
        val candidates = McP2PDiagnostics.Candidates.fromJson(json.getJSONObject("candidates"))
        val publicKey: PublicKey = KeyFactory.getInstance("Ed25519", McCrypto.provider)
            .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(pinnedPublicKey)))
        val canonical = canonical(sessionId, sender, recipient, createdAtMs, nonce, candidates)
        require(McCrypto.verify(publicKey, canonical.toByteArray(Charsets.UTF_8), json.getString("signature"))) {
            "P2P candidate signal signature invalid"
        }
        return Signal(sessionId, sender, recipient, createdAtMs, nonce, candidates)
    }

    private fun canonical(
        sessionId: String,
        sender: String,
        recipient: String,
        createdAtMs: Long,
        nonce: String,
        candidates: McP2PDiagnostics.Candidates
    ): String = listOf(
        VERSION.toString(), sessionId, sender, recipient, createdAtMs.toString(), nonce,
        candidates.ipv4, candidates.ipv6, candidates.tcp4.toString(), candidates.udp4.toString(),
        candidates.tcp6.toString(), candidates.udp6.toString()
    ).joinToString("\n")

    private fun normalized(value: String): String = value.trim().lowercase()
    private fun normalizedized(value: String): String = normalized(value)
}
