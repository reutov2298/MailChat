package ru.mailchat.app

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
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
}
