package ru.mailchat.app

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.UUID

class McUtApplicationCodecTest {
    private val sender = "sender@example.com"
    private val recipient = "receiver@example.com"
    private val pair = KeyPairGenerator.getInstance("Ed25519", McCrypto.provider).generateKeyPair()
    private val publicKey = Base64.getEncoder().encodeToString(pair.public.encoded)

    private fun message(text: String = "hello") = McMessage(
        id = "local-${UUID.randomUUID()}",
        chatId = recipient,
        sender = sender,
        recipient = recipient,
        text = text,
        timestamp = System.currentTimeMillis() / 1000L,
        incoming = false,
        sequence = 1L,
        version = 1L,
        protocolMessageId = UUID.randomUUID().toString()
    )

    private fun encode(message: McMessage): ByteArray = McUtApplicationCodec.encode(
        message = message,
        sender = sender,
        recipient = recipient,
        senderPublicKey = publicKey,
        senderId = "android-test",
        senderName = "Sender",
        senderAvatarUrl = "https://example.com/avatar.png"
    ) { bytes -> McCrypto.sign(pair, bytes) }

    @Test
    fun acousticEnvelopeIdentityMustMatchTrustedNodeIdEmailAndPinnedKey() {
        val payload = encode(message("acoustic identity binding"))
        val nodeId = McUtNodeIdentity.fromPublicKey(publicKey)
        assertTrue(McUtAcousticEnvelopeIdentityPolicy.matches(payload, nodeId, sender, publicKey))
        assertFalse(McUtAcousticEnvelopeIdentityPolicy.matches(payload, nodeId, "other@example.com", publicKey))
        val other = KeyPairGenerator.getInstance("Ed25519", McCrypto.provider).generateKeyPair()
        val otherPublicKey = Base64.getEncoder().encodeToString(other.public.encoded)
        assertFalse(McUtAcousticEnvelopeIdentityPolicy.matches(payload, nodeId, sender, otherPublicKey))
        assertFalse(McUtAcousticEnvelopeIdentityPolicy.matches(
            payload, McUtNodeIdentity.fromPublicKey(otherPublicKey), sender, publicKey
        ))
        assertFalse(McUtAcousticEnvelopeIdentityPolicy.matches(byteArrayOf(1, 2, 3), nodeId, sender, publicKey))
        assertTrue(McUtAcousticEnvelopeIdentityPolicy.encryptionKeyMatches("", null))
        assertTrue(McUtAcousticEnvelopeIdentityPolicy.encryptionKeyMatches("x25519-pinned", "x25519-pinned"))
        assertFalse(McUtAcousticEnvelopeIdentityPolicy.encryptionKeyMatches("x25519-new", "x25519-pinned"))
        assertFalse(McUtAcousticEnvelopeIdentityPolicy.encryptionKeyMatches("x25519-new", null))
    }

    @Test
    fun signedEnvelopeRoundTripsWithoutChangingApplicationFields() {
        val source = message("hello UT")
        val decoded = McUtApplicationCodec.decode(encode(source), recipient, publicKey)
        assertEquals(source.protocolMessageId, decoded.messageId)
        assertEquals(source.chatId, decoded.chatId)
        assertEquals(sender, decoded.sender)
        assertEquals(recipient, decoded.recipient)
        assertEquals(source.text, decoded.text)
        assertEquals(source.sequence, decoded.sequence)
        assertEquals(source.version, decoded.messageVersion)
        assertEquals("text", decoded.messageType)
        assertEquals(publicKey, decoded.senderPublicKey)
    }

    @Test
    fun signedMcImportReceiptRoundTripsAsItsOwnControlType() {
        val originalId = UUID.randomUUID().toString()
        val receiptId = McUtApplicationCodec.receiptMessageIdFor(originalId, 1L)
        val receipt = message("""{"messageId":"$originalId","messageVersion":1}""").copy(
            id = receiptId,
            version = 2L,
            protocolMessageId = receiptId
        )
        val payload = McUtApplicationCodec.encode(
            message = receipt,
            sender = sender,
            recipient = recipient,
            senderPublicKey = publicKey,
            senderId = "android-test",
            senderName = "Sender",
            senderAvatarUrl = "https://example.com/avatar.png",
            messageTypeOverride = "receipt"
        ) { bytes -> McCrypto.sign(pair, bytes) }
        val decoded = McUtApplicationCodec.decode(payload, recipient, publicKey)
        assertEquals("receipt", decoded.messageType)
        assertEquals(receiptId, decoded.messageId)
        assertEquals("""{"messageId":"$originalId","messageVersion":1}""", decoded.text)
    }

    @Test
    fun everyP2pControlEventRoundTripsAsSignedUtControlAndIsNotAChatType() {
        val controlTypes = listOf(
            "p2p_report_request",
            "p2p_report_response",
            "p2p_disconnect",
            "p2p_handshake_offer",
            "p2p_handshake_response"
        )
        controlTypes.forEachIndexed { index, type ->
            assertTrue("$type must be recognized as a P2P control event", McUtApplicationCodec.isP2pControlType(type))
            val source = message("""{"kind":"$type","sessionId":"session-$index"}""").copy(version = 2L)
            val payload = McUtApplicationCodec.encode(
                message = source,
                sender = sender,
                recipient = recipient,
                senderPublicKey = publicKey,
                senderId = "android-test",
                senderName = "Sender",
                senderAvatarUrl = "",
                messageTypeOverride = type
            ) { bytes -> McCrypto.sign(pair, bytes) }

            val decoded = McUtApplicationCodec.decode(payload, recipient, publicKey)
            assertEquals(type, decoded.messageType)
            assertEquals(source.text, decoded.text)
            assertEquals(source.protocolMessageId, decoded.messageId)
            assertEquals(2L, decoded.messageVersion)
        }
        assertFalse(McUtApplicationCodec.isP2pControlType("text"))
        assertFalse(McUtApplicationCodec.isP2pControlType("receipt"))
        assertFalse(McUtApplicationCodec.isP2pControlType("unknown_control"))
    }

    @Test
    fun signedTransportMetadataRoundTripsAndCannotBeModified() {
        val metadata = """{"schema":"mc-p2p-network-v1","requestConnection":true,"sessionId":"session-12345678","candidates":{"ipv4":"203.0.113.10","udp4":41000}}"""
        val source = message("network metadata must not change chat text")
        val payload = McUtApplicationCodec.encode(
            message = source,
            sender = sender,
            recipient = recipient,
            senderPublicKey = publicKey,
            senderId = "android-test",
            senderName = "Sender",
            senderAvatarUrl = "",
            transportMetadataJson = metadata
        ) { bytes -> McCrypto.sign(pair, bytes) }

        val decoded = McUtApplicationCodec.decode(payload, recipient, publicKey)
        assertEquals(source.text, decoded.text)
        assertEquals(metadata, decoded.transportMetadataJson)

        val tampered = JsonParser.parseString(String(payload, Charsets.UTF_8)).asJsonObject
        tampered.addProperty(
            "transportMetadataBase64",
            Base64.getUrlEncoder().withoutPadding().encodeToString(
                metadata.replace("203.0.113.10", "203.0.113.11").toByteArray(Charsets.UTF_8)
            )
        )
        assertThrows(IllegalArgumentException::class.java) {
            McUtApplicationCodec.decode(tampered.toString().toByteArray(Charsets.UTF_8), recipient, publicKey)
        }
    }

    @Test
    fun modifiedPayloadIsRejectedBySignatureVerification() {
        val json = JsonParser.parseString(String(encode(message()), Charsets.UTF_8)).asJsonObject
        json.addProperty("textBase64", Base64.getUrlEncoder().withoutPadding().encodeToString("tampered".toByteArray(Charsets.UTF_8)))
        assertThrows(IllegalArgumentException::class.java) {
            McUtApplicationCodec.decode(json.toString().toByteArray(Charsets.UTF_8), recipient, publicKey)
        }
    }

    @Test
    fun envelopeFromUnpinnedKeyIsRejected() {
        val other = KeyPairGenerator.getInstance("Ed25519", McCrypto.provider).generateKeyPair()
        val otherPublicKey = Base64.getEncoder().encodeToString(other.public.encoded)
        assertThrows(IllegalArgumentException::class.java) {
            McUtApplicationCodec.decode(encode(message()), recipient, otherPublicKey)
        }
    }

    @Test
    fun stableTransferIdentityChangesForMessageVersionButNotRetry() {
        val source = message()
        assertEquals(
            McUtApplicationCodec.transferIdFor(source),
            McUtApplicationCodec.transferIdFor(source.copy(id = "another-local-copy"))
        )
        assertEquals(McUtApplicationCodec.transferIdFor(source), McUtApplicationCodec.transferIdFor(source))
        org.junit.Assert.assertNotEquals(
            McUtApplicationCodec.transferIdFor(source),
            McUtApplicationCodec.transferIdFor(source.copy(version = 2L))
        )
    }

    @Test
    fun signedEncryptionIdentityRoundTripsWithoutChangingLegacyEnvelopeSchema() {
        val x25519 = McE2ECrypto.generateKeyPair()
        val encryptionPublicKey = McE2ECrypto.publicKey(x25519)
        val source = message("signed key exchange")
        val payload = McUtApplicationCodec.encode(
            message = source,
            sender = sender,
            recipient = recipient,
            senderPublicKey = publicKey,
            senderId = "android-test",
            senderName = "Sender",
            senderAvatarUrl = "",
            senderEncryptionPublicKey = encryptionPublicKey
        ) { bytes -> McCrypto.sign(pair, bytes) }

        val json = JsonParser.parseString(String(payload, Charsets.UTF_8)).asJsonObject
        assertEquals("mc-ut-message-v1", json.get("schema").asString)
        val decoded = McUtApplicationCodec.decode(payload, recipient, publicKey)
        assertEquals(encryptionPublicKey, decoded.senderEncryptionPublicKey)
        assertEquals(source.text, decoded.text)
    }

    @Test
    fun tamperedEncryptionIdentityIsRejectedEvenWhenMessageBodyIsUntouched() {
        val x25519 = McE2ECrypto.generateKeyPair()
        val payload = McUtApplicationCodec.encode(
            message = message("key binding test"),
            sender = sender,
            recipient = recipient,
            senderPublicKey = publicKey,
            senderId = "android-test",
            senderName = "Sender",
            senderAvatarUrl = "",
            senderEncryptionPublicKey = McE2ECrypto.publicKey(x25519)
        ) { bytes -> McCrypto.sign(pair, bytes) }
        val json = JsonParser.parseString(String(payload, Charsets.UTF_8)).asJsonObject
        val replacement = McE2ECrypto.publicKey(McE2ECrypto.generateKeyPair())
        json.addProperty("encryptionPublicKey", replacement)
        assertThrows(IllegalArgumentException::class.java) {
            McUtApplicationCodec.decode(json.toString().toByteArray(Charsets.UTF_8), recipient, publicKey)
        }
    }

    @Test
    fun e2eEnvelopeContainsNoPlaintextAndDecryptsOnlyForTheIntendedRecipient() {
        val senderEncryption = McE2ECrypto.generateKeyPair()
        val recipientEncryption = McE2ECrypto.generateKeyPair()
        val source = message("Это секретное сообщение MC")
        val payload = McUtApplicationCodec.encode(
            message = source,
            sender = sender,
            recipient = recipient,
            senderPublicKey = publicKey,
            senderId = "android-test",
            senderName = "Sender",
            senderAvatarUrl = "",
            senderEncryptionPublicKey = McE2ECrypto.publicKey(senderEncryption),
            encryptContent = true,
            recipientEncryptionPublicKey = McE2ECrypto.publicKey(recipientEncryption)
        ) { bytes -> McCrypto.sign(pair, bytes) }

        val encoded = String(payload, Charsets.UTF_8)
        val json = JsonParser.parseString(encoded).asJsonObject
        assertEquals("e2e-v1", json.get("contentMode").asString)
        org.junit.Assert.assertTrue(json.get("textBase64") == null)
        org.junit.Assert.assertFalse(encoded.contains(source.text))
        val decoded = McUtApplicationCodec.decode(
            payload,
            recipient,
            publicKey,
            recipientEncryptionPrivateKey = recipientEncryption.private,
            ownEncryptionPublicKey = McE2ECrypto.publicKey(recipientEncryption)
        )
        assertEquals(source.text, decoded.text)
        org.junit.Assert.assertTrue(decoded.isEncrypted)
    }

    @Test
    fun e2eEnvelopeRejectsDifferentRecipientEncryptionKey() {
        val senderEncryption = McE2ECrypto.generateKeyPair()
        val intendedRecipient = McE2ECrypto.generateKeyPair()
        val otherRecipient = McE2ECrypto.generateKeyPair()
        val payload = McUtApplicationCodec.encode(
            message = message("private"),
            sender = sender,
            recipient = recipient,
            senderPublicKey = publicKey,
            senderId = "android-test",
            senderName = "Sender",
            senderAvatarUrl = "",
            senderEncryptionPublicKey = McE2ECrypto.publicKey(senderEncryption),
            encryptContent = true,
            recipientEncryptionPublicKey = McE2ECrypto.publicKey(intendedRecipient)
        ) { bytes -> McCrypto.sign(pair, bytes) }
        assertThrows(IllegalArgumentException::class.java) {
            McUtApplicationCodec.decode(
                payload,
                recipient,
                publicKey,
                recipientEncryptionPrivateKey = otherRecipient.private,
                ownEncryptionPublicKey = McE2ECrypto.publicKey(otherRecipient)
            )
        }
    }

    @Test
    fun encryptedEnvelopeRejectsCiphertextTampering() {
        val senderEncryption = McE2ECrypto.generateKeyPair()
        val recipientEncryption = McE2ECrypto.generateKeyPair()
        val payload = McUtApplicationCodec.encode(
            message = message("tamper test"),
            sender = sender,
            recipient = recipient,
            senderPublicKey = publicKey,
            senderId = "android-test",
            senderName = "Sender",
            senderAvatarUrl = "",
            senderEncryptionPublicKey = McE2ECrypto.publicKey(senderEncryption),
            encryptContent = true,
            recipientEncryptionPublicKey = McE2ECrypto.publicKey(recipientEncryption)
        ) { bytes -> McCrypto.sign(pair, bytes) }
        val json = JsonParser.parseString(String(payload, Charsets.UTF_8)).asJsonObject
        val encrypted = json.getAsJsonObject("encryptedContent")
        val ciphertext = Base64.getDecoder().decode(encrypted.get("ciphertext").asString)
        ciphertext[0] = (ciphertext[0].toInt() xor 1).toByte()
        encrypted.addProperty("ciphertext", Base64.getEncoder().encodeToString(ciphertext))
        assertThrows(javax.crypto.AEADBadTagException::class.java) {
            McUtApplicationCodec.decode(
                json.toString().toByteArray(Charsets.UTF_8),
                recipient,
                publicKey,
                recipientEncryptionPrivateKey = recipientEncryption.private,
                ownEncryptionPublicKey = McE2ECrypto.publicKey(recipientEncryption)
            )
        }
    }
}
