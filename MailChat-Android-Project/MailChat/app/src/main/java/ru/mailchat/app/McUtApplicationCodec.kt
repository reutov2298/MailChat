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
 * MC-owned application envelope carried opaquely by UT.
 * Ed25519 authenticates the envelope; the explicit e2e-v1 mode adds
 * X25519/HKDF/AES-GCM confidentiality. UT never interprets this envelope.
 */
object McUtApplicationCodec {
    private const val SCHEMA = "mc-ut-message-v1"
    private const val MAX_TEXT_BYTES = 1_500_000
    private const val MAX_TRANSPORT_METADATA_BYTES = 16 * 1024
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
        encryptContent: Boolean = false,
        recipientEncryptionPublicKey: String? = null,
        transportMetadataJson: String? = null,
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
        val encrypt = encryptContent
        val recipientEncryptionKey = recipientEncryptionPublicKey?.trim().orEmpty()
        if (encrypt) {
            require(encryptionPublicKey.isNotBlank()) { "MC sender encryption identity is missing" }
            require(recipientEncryptionKey.isNotBlank()) { "MC recipient encryption key is not trusted" }
            KeyFactory.getInstance("X25519", McCrypto.provider).generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(recipientEncryptionKey))
            )
        } else {
            require(recipientEncryptionKey.isBlank()) { "Unexpected recipient encryption key for plaintext envelope" }
        }
        val encryptedContent = if (encrypt) McE2ECrypto.encrypt(
            input.text.toByteArray(Charsets.UTF_8),
            recipientEncryptionKey,
            encryptionAad(input.copy(text = ""), recipientEncryptionKey)
        ) else null
        val canonicalText = McProtocol.canonical(input)
        val metadataText = transportMetadataJson?.trim().orEmpty()
        val metadataEncoded = if (metadataText.isBlank()) "" else {
            require(metadataText.toByteArray(Charsets.UTF_8).size <= MAX_TRANSPORT_METADATA_BYTES) { "UT transport metadata is too large" }
            require(runCatching { JsonParser.parseString(metadataText).asJsonObject }.isSuccess) { "UT transport metadata must be a JSON object" }
            Base64.getUrlEncoder().withoutPadding().encodeToString(metadataText.toByteArray(Charsets.UTF_8))
        }
        var signatureText = if (encrypt) canonicalText + "\nMC-E2E-RECIPIENT-X25519:" + recipientEncryptionKey else canonicalText
        if (metadataEncoded.isNotBlank()) signatureText += "\nMC-UT-TRANSPORT-METADATA:" + metadataEncoded
        val signature = sign(signatureText.toByteArray(Charsets.UTF_8))
        val encryptionPublicKeySignature = if (encryptionPublicKey.isBlank()) ""
            else sign(("MC-X25519:" + encryptionPublicKey).toByteArray(Charsets.UTF_8))
        val json = JsonObject().apply {
            addProperty("schema", SCHEMA)
            addProperty("contentMode", if (encrypt) "e2e-v1" else "plaintext")
            if (encryptionPublicKey.isNotBlank()) {
                addProperty("encryptionPublicKey", encryptionPublicKey)
                addProperty("encryptionPublicKeySignature", encryptionPublicKeySignature)
            }
            if (encrypt) {
                addProperty("recipientEncryptionPublicKey", recipientEncryptionKey)
                add("encryptedContent", gson.toJsonTree(encryptedContent))
            } else {
                addProperty("textBase64", Base64.getUrlEncoder().withoutPadding().encodeToString(input.text.toByteArray(Charsets.UTF_8)))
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
            addProperty("messageVersion", input.messageVersion)
            addProperty("protocol", input.protocol)
            addProperty("senderName", input.senderName)
            addProperty("senderAvatarUrl", input.senderAvatarUrl)
            if (metadataEncoded.isNotBlank()) addProperty("transportMetadataBase64", metadataEncoded)
            addProperty("signatureAlgorithm", "Ed25519")
            addProperty("signature", signature)
        }
        return gson.toJson(json).toByteArray(Charsets.UTF_8)
    }

    fun decode(
        payload: ByteArray,
        ownEmail: String,
        pinnedPublicKey: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
        recipientEncryptionPrivateKey: java.security.PrivateKey? = null,
        ownEncryptionPublicKey: String? = null
    ): McProtocol.Parsed {
        require(payload.isNotEmpty() && payload.size <= 2_100_000) { "UT MC envelope size is invalid" }
        val json = JsonParser.parseString(String(payload, Charsets.UTF_8)).asJsonObject
        fun required(name: String): String = json.get(name)?.takeUnless { it.isJsonNull }?.asString
            ?: throw IllegalArgumentException("MC UT envelope field missing: $name")
        require(required("schema") == SCHEMA) { "Unsupported MC UT envelope schema" }
        require(required("protocol") == PROTOCOL) { "Unsupported MC UT protocol" }
        require(required("signatureAlgorithm") == "Ed25519") { "Unsupported MC signature algorithm" }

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
        val messageVersion = required("messageVersion").toLong()
        val senderName = json.get("senderName")?.takeUnless { it.isJsonNull }?.asString.orEmpty().take(200)
        val senderAvatar = json.get("senderAvatarUrl")?.takeUnless { it.isJsonNull }?.asString.orEmpty().take(700)
        val contentMode = json.get("contentMode")?.takeUnless { it.isJsonNull }?.asString ?: "plaintext"
        val metadataEncoded = json.get("transportMetadataBase64")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
        val transportMetadataJson = if (metadataEncoded.isBlank()) "" else {
            require(metadataEncoded.length <= MAX_TRANSPORT_METADATA_BYTES * 2) { "UT transport metadata is too large" }
            val bytes = Base64.getUrlDecoder().decode(metadataEncoded)
            require(bytes.size <= MAX_TRANSPORT_METADATA_BYTES) { "UT transport metadata is too large" }
            val decoded = String(bytes, Charsets.UTF_8)
            require(decoded.toByteArray(Charsets.UTF_8).contentEquals(bytes)) { "UT transport metadata is not valid UTF-8" }
            JsonParser.parseString(decoded).asJsonObject
            decoded
        }

        val metadataInput = McProtocol.CanonicalInput(
            messageId, chatId, senderId, sender, recipient, version, type,
            timestamp.toString(), sequence.toString(), keyId, publicKey, "",
            messageVersion.toString(), extended = true, protocol = PROTOCOL,
            senderName = senderName, senderAvatarUrl = senderAvatar
        )
        val textBytes: ByteArray
        val encrypted: Boolean
        val recipientEncryptionPublicKey: String
        when (contentMode) {
            "plaintext" -> {
                require(json.get("encryptedContent") == null && json.get("recipientEncryptionPublicKey") == null) {
                    "Unexpected encrypted content in plaintext envelope"
                }
                val encodedText = required("textBase64")
                require(encodedText.length <= 2_100_000) { "MC UT text field is too large" }
                textBytes = Base64.getUrlDecoder().decode(encodedText)
                encrypted = false
                recipientEncryptionPublicKey = ""
            }
            "e2e-v1" -> {
                require(json.get("textBase64") == null) { "Encrypted MC envelope must not contain plaintext text" }
                require(senderEncryptionPublicKey.isNotBlank()) { "MC sender encryption identity is missing" }
                recipientEncryptionPublicKey = required("recipientEncryptionPublicKey")
                require(!ownEncryptionPublicKey.isNullOrBlank() &&
                    recipientEncryptionPublicKey == ownEncryptionPublicKey
                ) { "MC encrypted envelope targets a different encryption key" }
                val privateKey = recipientEncryptionPrivateKey
                    ?: throw SecurityException("MC recipient encryption private key is unavailable")
                val encryptedJson = json.getAsJsonObject("encryptedContent")
                    ?: throw IllegalArgumentException("MC encrypted content is missing")
                val encryptedPayload = gson.fromJson(encryptedJson, McE2ECrypto.EncryptedPayload::class.java)
                    ?: throw IllegalArgumentException("MC encrypted content is invalid")
                textBytes = McE2ECrypto.decrypt(
                    encryptedPayload,
                    privateKey,
                    encryptionAad(metadataInput, recipientEncryptionPublicKey)
                )
                encrypted = true
            }
            else -> throw IllegalArgumentException("Unsupported MC content protection mode")
        }
        require(textBytes.size <= MAX_TEXT_BYTES) { "MC UT text field is too large" }
        val decodedText = String(textBytes, Charsets.UTF_8)
        require(decodedText.toByteArray(Charsets.UTF_8).contentEquals(textBytes)) { "MC UT text is not valid UTF-8" }
        val text = McProtocol.normalizeText(decodedText)
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_BYTES)

        require(messageId.isNotBlank() && chatId.isNotBlank() && senderId.isNotBlank())
        require(sender.isNotBlank() && sender == keyId.lowercase(Locale.ROOT))
        require(recipient.equals(ownEmail.trim(), true)) { "MC UT recipient mismatch" }
        require(publicKey == pinnedPublicKey) { "MC UT sender key is not pinned" }
        require(messageTypeAllowed(type)) { "Unsupported MC UT message type" }
        require(sequence > 0L && messageVersion > 0L)
        require(type == "text" && messageVersion == 1L || type != "text" && messageVersion >= 2L)
        val maxAge = if (type == "text") 30L * 24 * 60 * 60 else 3650L * 24 * 60 * 60
        require(kotlin.math.abs(nowSeconds - timestamp) <= maxAge) { "MC UT message timestamp outside allowed range" }
        require(senderAvatar.isBlank() || senderAvatar.startsWith("https://")) { "Invalid MC avatar URL" }

        val input = metadataInput.copy(text = text)
        val key = decodePublicKey(publicKey)
        val canonicalText = McProtocol.canonical(input)
        var signedCanonical = if (encrypted) {
            canonicalText + "\nMC-E2E-RECIPIENT-X25519:" + recipientEncryptionPublicKey
        } else canonicalText
        if (metadataEncoded.isNotBlank()) signedCanonical += "\nMC-UT-TRANSPORT-METADATA:" + metadataEncoded
        val valid = McCrypto.verify(key, signedCanonical.toByteArray(Charsets.UTF_8), required("signature"))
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
            messageVersion, type, senderName, senderAvatar, publicKey, senderEncryptionPublicKey, encrypted, transportMetadataJson
        )
    }

    private fun encryptionAad(
        input: McProtocol.CanonicalInput,
        recipientEncryptionPublicKey: String
    ): ByteArray = listOf(
        "MC-E2E-v1", input.protocol, input.messageId, input.chatId, input.senderId,
        input.sender, input.recipient, input.version, input.messageType, input.timestamp,
        input.sequence, input.keyId, input.publicKey, input.messageVersion,
        input.senderName, input.senderAvatarUrl, recipientEncryptionPublicKey
    ).joinToString("\n").toByteArray(Charsets.UTF_8)

    private fun decodePublicKey(encoded: String): PublicKey =
        KeyFactory.getInstance("Ed25519", McCrypto.provider).generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(encoded))
        )

    private fun messageTypeFor(message: McMessage): String = when {
        message.deleted -> "delete"
        message.version > 1L -> "edit"
        else -> "text"
    }

    private val P2P_CONTROL_TYPES = setOf(
        "p2p_report_request",
        "p2p_report_response",
        "p2p_disconnect",
        "p2p_handshake_offer",
        "p2p_handshake_response"
    )

    /** P2P signalling is a signed MC application control envelope carried by UT/Gmail. */
    fun isP2pControlType(type: String): Boolean = type in P2P_CONTROL_TYPES

    private fun messageTypeAllowed(type: String): Boolean =
        type in setOf("text", "edit", "delete", "receipt") || isP2pControlType(type)
}
