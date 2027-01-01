package ru.mailchat.app

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.KeyFactory
import java.security.KeyPair
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.net.InetSocketAddress
import java.util.Base64
import java.util.Locale

/**
 * Versioned, signed envelope for the direct MC data channel.
 *
 * This codec deliberately does not perform socket I/O or persistence. A caller must
 * bind verification to the peer identity learned through the existing MC identity
 * exchange, then pass the verified frame to the common message pipeline.
 */
internal object McP2PFrameCodec {
    const val VERSION = 1
    const val MAX_FRAME_BYTES = 1_048_576
    const val MAX_PAYLOAD_BYTES = 524_288

    private val allowedKinds = setOf("message", "ack", "event", "disconnect", "handshake_offer", "handshake_response", "heartbeat", "ut_frame", "ut_receipt")

    data class Frame(
        val kind: String,
        val sessionId: String,
        val messageId: String,
        val chatId: String,
        val sender: String,
        val recipient: String,
        val sequence: Long,
        val timestampMs: Long,
        val payload: ByteArray
    )

    data class VerifiedFrame(
        val frame: Frame,
        val senderPublicKey: String,
        val keyId: String,
        val sourceEndpoint: InetSocketAddress? = null
    )

    private data class Envelope(
        val frame: Frame,
        val publicKey: String,
        val keyId: String,
        val signature: String
    )

    fun encode(frame: Frame, keyPair: KeyPair): ByteArray {
        validateFrame(frame)
        val publicKey = Base64.getEncoder().encodeToString(keyPair.public.encoded)
        val keyId = keyId(publicKey)
        val payload = String(frame.payload, Charsets.UTF_8)
        val canonical = canonical(frame, publicKey, keyId, payload)
        val signature = McCrypto.sign(keyPair, canonical.toByteArray(Charsets.UTF_8))
        val json = JsonObject().apply {
            addProperty("v", VERSION)
            addProperty("kind", frame.kind)
            addProperty("sessionId", frame.sessionId)
            addProperty("messageId", frame.messageId)
            addProperty("chatId", frame.chatId)
            addProperty("sender", normalizeAddress(frame.sender))
            addProperty("recipient", normalizeAddress(frame.recipient))
            addProperty("sequence", frame.sequence)
            addProperty("timestampMs", frame.timestampMs)
            addProperty("payload", payload)
            addProperty("publicKey", publicKey)
            addProperty("keyId", keyId)
            addProperty("signature", signature)
        }
        return json.toString().toByteArray(Charsets.UTF_8).also {
            require(it.size <= MAX_FRAME_BYTES) { "P2P frame exceeds maximum size" }
        }
    }

    fun verify(
        bytes: ByteArray,
        expectedSessionId: String,
        expectedSender: String,
        expectedRecipient: String,
        expectedPublicKey: String
    ): VerifiedFrame {
        require(bytes.isNotEmpty() && bytes.size <= MAX_FRAME_BYTES) { "Invalid P2P frame size" }
        val json = JsonParser.parseString(String(bytes, Charsets.UTF_8)).asJsonObject
        require(json.get("v").asInt == VERSION) { "Unsupported P2P frame version" }
        val publicKey = json.get("publicKey").asString
        require(publicKey == expectedPublicKey) { "P2P peer key mismatch" }
        val frame = Frame(
            kind = json.get("kind").asString,
            sessionId = json.get("sessionId").asString,
            messageId = json.get("messageId").asString,
            chatId = json.get("chatId").asString,
            sender = normalizeAddress(json.get("sender").asString),
            recipient = normalizeAddress(json.get("recipient").asString),
            sequence = json.get("sequence").asLong,
            timestampMs = json.get("timestampMs").asLong,
            payload = json.get("payload").asString.toByteArray(Charsets.UTF_8)
        )
        validateFrame(frame)
        require(frame.sessionId == expectedSessionId) { "P2P session mismatch" }
        require(frame.sender == normalizeAddress(expectedSender)) { "P2P sender mismatch" }
        require(frame.recipient == normalizeAddress(expectedRecipient)) { "P2P recipient mismatch" }
        require(keyId(publicKey) == json.get("keyId").asString) { "P2P key id mismatch" }

        val canonical = canonical(frame, publicKey, json.get("keyId").asString, json.get("payload").asString)
        val key = KeyFactory.getInstance("Ed25519", McCrypto.provider)
            .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKey)))
        require(McCrypto.verify(key, canonical.toByteArray(Charsets.UTF_8), json.get("signature").asString)) {
            "P2P frame signature invalid"
        }
        return VerifiedFrame(frame, publicKey, json.get("keyId").asString)
    }

    private fun canonical(frame: Frame, publicKey: String, keyId: String, payload: String): String =
        listOf(
            VERSION.toString(), frame.kind, frame.sessionId, frame.messageId, frame.chatId,
            normalizeAddress(frame.sender), normalizeAddress(frame.recipient),
            frame.sequence.toString(), frame.timestampMs.toString(), payload, keyId, publicKey
        ).joinToString("\n")

    private fun keyId(publicKey: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(Base64.getDecoder().decode(publicKey))
            .take(12)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun normalizeAddress(value: String): String =
        value.trim().lowercase(Locale.ROOT).also {
            require(it.length in 3..254 && '@' in it) { "Invalid MC address" }
        }

    private fun validateFrame(frame: Frame) {
        require(frame.kind in allowedKinds) { "Unsupported P2P frame kind" }
        require(frame.sessionId.length in 16..64) { "Invalid P2P session id" }
        require(frame.messageId.length in 1..128) { "Invalid P2P message id" }
        require(frame.chatId.length in 3..254 && '@' in frame.chatId) { "Invalid P2P chat id" }
        normalizeAddress(frame.sender)
        normalizeAddress(frame.recipient)
        require(frame.sequence > 0L) { "Invalid P2P sequence" }
        require(frame.timestampMs > 0L) { "Invalid P2P timestamp" }
        require(frame.payload.size <= MAX_PAYLOAD_BYTES) { "P2P payload exceeds maximum size" }
    }
}

