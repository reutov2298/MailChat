package ru.mailchat.app

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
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
    private val gson = Gson()

    fun senderIdentity(payload: ByteArray): Pair<String, String> {
        require(payload.isNotEmpty() && payload.size <= 2_100_000)
        val json = JsonParser.parseString(String(payload, Charsets.UTF_8)).asJsonObject
        require(json.get("schema")?.asString == SCHEMA)
        return json.get("sender").asString.trim().lowercase(Locale.ROOT) to json.get("publicKey").asString
    }

    fun transferIdFor(message: McMessage, messageTypeOverride: String? = null): ru.mailchat.ut.api.TransferId {
        val type = messageTypeOverride ?: messageTypeFor(message)
        val stable = message.protocolMessageId + ":" + message.version + ":" + type
        val uuid = java.util.UUID.nameUUIDFromBytes(stable.toByteArray(Charsets.UTF_8))
        return ru.mailchat.ut.api.TransferId(uuid.toString())
    }

    fun receiptMessageIdFor(messageId: String, messageVersion: Long): String {
        require(messageId.isNotBlank() && messageVersion > 0L)
        return java.util.UUID.nameUUIDFromBytes(
            "mc-import-receipt:$messageId:$messageVersion".toByteArray(Charsets.UTF_8)
        ).toString()
    }

    fun encode(
        message: McMessage,
        sender: String,
        recipient: String,
        senderPublicKey: String,
        senderId: String,
        senderName: String,
        senderAvatarUrl: String,
        messageTypeOverride: String? = null,
        senderEncryptionPublicKey: String? = null,
        sign: (ByteArray) -> String
    ): ByteArray {
        require(message.protocolMessageId.isNotBlank())
        require(sender.isNotBlank() && recipient.isNotBlank())
        require(message.text.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_BYTES)
        require(message.sequence > 0L && message.version > 0L)
        val type = messageTypeOverride ?: messageTypeFor(message)
        require(messageTypeAllowed(type))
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
        val encryptionPublicKey = senderEncryptionPublicKey?.trim().orEmpty()
        if (encryptionPublicKey.isNotBlank()) {
            KeyFactory.getInstance("X25519", McCrypto.provider).generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(encryptionPublicKey))
            )
        }
        val canonicalText = McProtocol.canonical(input)
        val signature = sign(canonicalText.toByteArray(Charsets.UTF_8))
        val encryptionPublicKeySignature = if (encryptionPublicKey.isBlank()) ""
            else sign(("MC-X25519:" + encryptionPublicKey).toByteArray(Charsets.UTF_8))
        val json = JsonObject().apply {
            addProperty("schema", SCHEMA)
            if (encryptionPublicKey.isNotBlank()) {
                addProperty("encryptionPublicKey", encryptionPublicKey)
                addProperty("encryptionPublicKeySignature", encryptionPublicKeySignature)
            }
            addProperty("messageId", input.messageId)
            addProperty("chatId", input.chatId)
            addProperty("senderId", input.senderId)
            addProperty("sender", input.sender)
            addProperty("recipient", input.recipient)
            addProperty("version", input.version)
            addProperty("messageType", input.messageType)
            addProperty("timestamp", input.timestamp)
            addProperty("sequence", input.sequence)
            addProperty("keyId", input.keyId)
            addProperty("publicKey", input.publicKey)
            addProperty("textBase64", Base64.getUrlEncoder().withoutPadding().encodeToString(input.text.toByteArray(Charsets.UTF_8)))
            addProperty("messageVersion", input.messageVersion)
            addProperty("protocol", input.protocol)
            addProperty("senderName", input.senderName)
            addProperty("senderAvatarUrl", input.senderAvatarUrl)
            addProperty("signatureAlgorithm", "Ed25519")
            addProperty("signature", signature)
        }
        return gson.toJson(json).toByteArray(Charsets.UTF_8)
    }

    fun decode(
        payload: ByteArray,
        ownEmail: String,
        pinnedPublicKey: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000L
    ): McProtocol.Parsed {
        require(payload.isNotEmpty() && payload.size <= 2_100_000) { "UT MC envelope size is invalid" }
        val json = JsonParser.parseString(String(payload, Charsets.UTF_8)).asJsonObject
        fun required(name: String): String = json.get(name)?.takeUnless { it.isJsonNull }?.asString
            ?: throw IllegalArgumentException("MC UT envelope field missing: $name")
        require(required("schema") == SCHEMA) { "Unsupported MC UT envelope schema" }
        require(required("protocol") == PROTOCOL) { "Unsupported MC UT protocol" }
        val senderEncryptionPublicKey = json.get("encryptionPublicKey")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
        val encryptionPublicKeySignature = json.get("encryptionPublicKeySignature")
            ?.takeUnless { it.isJsonNull }?.asString.orEmpty()
        require(senderEncryptionPublicKey.isBlank() == encryptionPublicKeySignature.isBlank()) {
            "MC UT encryption identity signature is incomplete"
        }
        if (senderEncryptionPublicKey.isNotBlank()) {
            KeyFactory.getInstance("X25519", McCrypto.provider).generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(senderEncryptionPublicKey))
            )
        }
        require(required("signatureAlgorithm") == "Ed25519") { "Unsupported MC signature algorithm" }

        val messageId = required("messageId")
        val chatId = required("chatId")
        val senderId = required("senderId")
        val sender = required("sender").trim().lowercase(Locale.ROOT)
        val recipient = required("recipient").trim().lowercase(Locale.ROOT)
        val version = required("version")
        val type = required("messageType")
        val timestamp = required("timestamp").toLong()
        val sequence = required("sequence").toLong()
        val keyId = required("keyId")
        val publicKey = required("publicKey")
        val encodedText = required("textBase64")
        require(encodedText.length <= 2_100_000) { "MC UT text field is too large" }
        val textBytes = Base64.getUrlDecoder().decode(encodedText)
        require(textBytes.size <= MAX_TEXT_BYTES) { "MC UT text field is too large" }
        val decodedText = String(textBytes, Charsets.UTF_8)
        require(decodedText.toByteArray(Charsets.UTF_8).contentEquals(textBytes)) { "MC UT text is not valid UTF-8" }
        val text = McProtocol.normalizeText(decodedText)
        val messageVersion = required("messageVersion").toLong()
        val senderName = json.get("senderName")?.takeUnless { it.isJsonNull }?.asString.orEmpty().take(200)
        val senderAvatar = json.get("senderAvatarUrl")?.takeUnless { it.isJsonNull }?.asString.orEmpty().take(700)
        val signature = required("signature")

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
        val canonicalText = McProtocol.canonical(input)
        val valid = McCrypto.verify(
            key,
            canonicalText.toByteArray(Charsets.UTF_8),
            signature
        )
        require(valid) { "MC UT Ed25519 signature verification failed" }
        if (senderEncryptionPublicKey.isNotBlank()) {
            require(McCrypto.verify(
                key,
                ("MC-X25519:" + senderEncryptionPublicKey).toByteArray(Charsets.UTF_8),
                encryptionPublicKeySignature
            )) { "MC UT X25519 identity signature verification failed" }
        }

        return McProtocol.Parsed(
            messageId, chatId, sender, recipient, text, timestamp, sequence,
            messageVersion, type, senderName, senderAvatar, publicKey, senderEncryptionPublicKey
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

    private fun messageTypeAllowed(type: String): Boolean = type in setOf("text", "edit", "delete", "receipt")
}
