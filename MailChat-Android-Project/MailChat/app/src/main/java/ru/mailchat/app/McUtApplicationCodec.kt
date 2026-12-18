package ru.mailchat.app

import org.json.JSONObject
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale

/**
 * MC-owned signed application envelope carried opaquely by UT.
 * This preserves the current MC Ed25519 integrity/authenticity contract.
 * It does NOT provide payload confidentiality; UT never interprets this envelope.
 */
object McUtApplicationCodec {
    private const val SCHEMA = "mc-ut-message-v1"
    private const val MAX_TEXT_BYTES = 1_500_000
    private const val PROTOCOL = "3"
    private const val VERSION = "1.0.0-prototype"

    fun senderIdentity(payload: ByteArray): Pair<String, String> {
        require(payload.isNotEmpty() && payload.size <= 2_100_000)
        val json = JSONObject(String(payload, Charsets.UTF_8))
        require(json.getString("schema") == SCHEMA)
        return json.getString("sender").trim().lowercase(Locale.ROOT) to json.getString("publicKey")
    }

    fun transferIdFor(message: McMessage): ru.mailchat.ut.api.TransferId {
        val type = messageTypeFor(message)
        val stable = message.protocolMessageId + ":" + message.version + ":" + type
        val uuid = java.util.UUID.nameUUIDFromBytes(stable.toByteArray(Charsets.UTF_8))
        return ru.mailchat.ut.api.TransferId(uuid.toString())
    }

    fun encode(
        message: McMessage,
        sender: String,
        recipient: String,
        senderPublicKey: String,
        senderId: String,
        senderName: String,
        senderAvatarUrl: String,
        sign: (ByteArray) -> String
    ): ByteArray {
        require(message.protocolMessageId.isNotBlank())
        require(sender.isNotBlank() && recipient.isNotBlank())
        require(message.text.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_BYTES)
        require(message.sequence > 0L && message.version > 0L)
        require(messageTypeAllowed(messageTypeFor(message)))
        val type = messageTypeFor(message)
        val input = McProtocol.CanonicalInput(
            message.protocolMessageId,
            message.chatId,
            senderId,
            sender,
            recipient,
            VERSION,
            type,
            message.timestamp.toString(),
            message.sequence.toString(),
            sender,
            senderPublicKey,
            McProtocol.normalizeText(message.text),
            message.version.toString(),
            extended = true,
            protocol = PROTOCOL,
            senderName = senderName.take(200),
            senderAvatarUrl = senderAvatarUrl.take(700)
        )
        val canonical = McProtocol.canonical(input).toByteArray(Charsets.UTF_8)
        val signature = sign(canonical)
        return JSONObject()
            .put("schema", SCHEMA)
            .put("messageId", input.messageId)
            .put("chatId", input.chatId)
            .put("senderId", input.senderId)
            .put("sender", input.sender)
            .put("recipient", input.recipient)
            .put("version", input.version)
            .put("messageType", input.messageType)
            .put("timestamp", input.timestamp)
            .put("sequence", input.sequence)
            .put("keyId", input.keyId)
            .put("publicKey", input.publicKey)
            .put("textBase64", Base64.getUrlEncoder().withoutPadding().encodeToString(input.text.toByteArray(Charsets.UTF_8)))
            .put("messageVersion", input.messageVersion)
            .put("protocol", input.protocol)
            .put("senderName", input.senderName)
            .put("senderAvatarUrl", input.senderAvatarUrl)
            .put("signatureAlgorithm", "Ed25519")
            .put("signature", signature)
            .toString()
            .toByteArray(Charsets.UTF_8)
    }

    fun decode(
        payload: ByteArray,
        ownEmail: String,
        pinnedPublicKey: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000L
    ): McProtocol.Parsed {
        require(payload.isNotEmpty() && payload.size <= 2_100_000) { "UT MC envelope size is invalid" }
        val json = JSONObject(String(payload, Charsets.UTF_8))
        require(json.getString("schema") == SCHEMA) { "Unsupported MC UT envelope schema" }
        require(json.getString("protocol") == PROTOCOL) { "Unsupported MC UT protocol" }
        require(json.getString("signatureAlgorithm") == "Ed25519") { "Unsupported MC signature algorithm" }

        val messageId = json.getString("messageId")
        val chatId = json.getString("chatId")
        val senderId = json.getString("senderId")
        val sender = json.getString("sender").trim().lowercase(Locale.ROOT)
        val recipient = json.getString("recipient").trim().lowercase(Locale.ROOT)
        val version = json.getString("version")
        val type = json.getString("messageType")
        val timestamp = json.getString("timestamp").toLong()
        val sequence = json.getString("sequence").toLong()
        val keyId = json.getString("keyId")
        val publicKey = json.getString("publicKey")
        val encodedText = json.getString("textBase64")
        require(encodedText.length <= 2_100_000) { "MC UT text field is too large" }
        val textBytes = Base64.getUrlDecoder().decode(encodedText)
        require(textBytes.size <= MAX_TEXT_BYTES) { "MC UT text field is too large" }
        val decodedText = String(textBytes, Charsets.UTF_8)
        require(decodedText.toByteArray(Charsets.UTF_8).contentEquals(textBytes)) { "MC UT text is not valid UTF-8" }
        val text = McProtocol.normalizeText(decodedText)
        val messageVersion = json.getString("messageVersion").toLong()
        val senderName = json.optString("senderName").take(200)
        val senderAvatar = json.optString("senderAvatarUrl").take(700)
        val signature = json.getString("signature")

        require(messageId.isNotBlank() && chatId.isNotBlank() && senderId.isNotBlank())
        require(sender.isNotBlank() && sender == keyId.lowercase(Locale.ROOT))
        require(recipient.equals(ownEmail.trim(), true)) { "MC UT recipient mismatch" }
        require(publicKey == pinnedPublicKey) { "MC UT sender key is not pinned" }
        require(messageTypeAllowed(type)) { "Unsupported MC UT message type" }
        require(sequence > 0L && messageVersion > 0L)
        require(type == "text" && messageVersion == 1L || type != "text" && messageVersion >= 2L)
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_BYTES)
        val maxAge = if (type == "text") 30L * 24 * 60 * 60 else 3650L * 24 * 60 * 60
        require(kotlin.math.abs(nowSeconds - timestamp) <= maxAge) { "MC UT message timestamp outside allowed range" }
        require(senderAvatar.isBlank() || senderAvatar.startsWith("https://")) { "Invalid MC avatar URL" }

        val input = McProtocol.CanonicalInput(
            messageId, chatId, senderId, sender, recipient, version, type,
            timestamp.toString(), sequence.toString(), keyId, publicKey, text,
            messageVersion.toString(), extended = true, protocol = PROTOCOL,
            senderName = senderName, senderAvatarUrl = senderAvatar
        )
        val key = decodePublicKey(publicKey)
        val valid = McCrypto.verify(
            key,
            McProtocol.canonical(input).toByteArray(Charsets.UTF_8),
            signature
        )
        require(valid) { "MC UT Ed25519 signature verification failed" }

        return McProtocol.Parsed(
            messageId, chatId, sender, recipient, text, timestamp, sequence,
            messageVersion, type, senderName, senderAvatar, publicKey
        )
    }

    private fun decodePublicKey(encoded: String): PublicKey =
        KeyFactory.getInstance("Ed25519", McCrypto.provider).generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(encoded))
        )

    private fun messageTypeFor(message: McMessage): String = when {
        message.deleted -> "delete"
        message.version > 1L -> "edit"
        else -> "text"
    }

    private fun messageTypeAllowed(type: String): Boolean = type in setOf("text", "edit", "delete")
}
