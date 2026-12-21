package ru.mailchat.ut.adapters.audio

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64

/** Strict, bounded wire format for the post-training identity and channel-validation exchange. */
internal object AcousticIdentityExchangeCodec {
    enum class Type(val wire: Int) {
        KEY_OFFER(1),
        KEY_ACK(2),
        KEY_CONFIRM(3),
        KEY_CONFIRM_ACK(4),
        CHANNEL_PROBE(5),
        CHANNEL_ACK(6),
        CHANNEL_FINAL(7),
        CHANNEL_FINAL_ACK(8),
        RETRAIN_REQUEST(9),
        RETRAIN_ACCEPT(10),
        CHANNEL_READY(11),
        CHANNEL_READY_ACK(12);

        companion object {
            fun fromWire(value: Int): Type? = entries.firstOrNull { it.wire == value }
        }
    }

    data class Message(
        val type: Type,
        val sessionId: String,
        val senderNodeId: String,
        val recipientNodeId: String,
        val senderEmail: String = "",
        val ed25519PublicKey: String = "",
        val x25519PublicKey: String = "",
        val senderNonce: String = "",
        val peerNonce: String = "",
        val proof: String = "",
        val signature: String
    )

    private const val MAGIC = 0x4D434932 // MCI2
    private const val VERSION = 1
    const val MAX_ENCODED_BYTES = 768
    private const val SIGNATURE_BYTES = 64
    private val ed25519Prefix = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    )
    private val x25519Prefix = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0x00
    )

    fun canonicalBytes(message: Message): ByteArray {
        validate(message)
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { data ->
            data.writeInt(MAGIC)
            data.writeByte(VERSION)
            data.writeByte(message.type.wire)
            data.writeUTF(message.sessionId)
            data.writeUTF(message.senderNodeId)
            data.writeUTF(message.recipientNodeId)
            data.writeUTF(message.senderEmail)
            data.writeUTF(message.ed25519PublicKey)
            data.writeUTF(message.x25519PublicKey)
            data.writeUTF(message.senderNonce)
            data.writeUTF(message.peerNonce)
            data.writeUTF(message.proof)
        }
        return output.toByteArray()
    }

    fun encode(message: Message): ByteArray {
        val canonical = canonicalBytes(message)
        val signature = decodeBase64(message.signature, SIGNATURE_BYTES) ?: error("Invalid Ed25519 signature")
        val output = ByteArrayOutputStream(canonical.size + 1 + signature.size)
        output.write(canonical)
        DataOutputStream(output).use { it.writeByte(signature.size); it.write(signature) }
        return output.toByteArray().also { require(it.size <= MAX_ENCODED_BYTES) }
    }

    fun decode(bytes: ByteArray): Message? {
        if (bytes.size !in 1..MAX_ENCODED_BYTES) return null
        return runCatching {
            DataInputStream(ByteArrayInputStream(bytes)).use { data ->
                if (data.readInt() != MAGIC || data.readUnsignedByte() != VERSION) return null
                val type = Type.fromWire(data.readUnsignedByte()) ?: return null
                val sessionId = data.readUTF()
                val senderNodeId = data.readUTF()
                val recipientNodeId = data.readUTF()
                val senderEmail = data.readUTF()
                val ed25519PublicKey = data.readUTF()
                val x25519PublicKey = data.readUTF()
                val senderNonce = data.readUTF()
                val peerNonce = data.readUTF()
                val proof = data.readUTF()
                val signatureLength = data.readUnsignedByte()
                if (signatureLength != SIGNATURE_BYTES || data.available() != signatureLength) return null
                val signature = ByteArray(signatureLength).also(data::readFully)
                val message = Message(
                    type, sessionId, senderNodeId, recipientNodeId, senderEmail,
                    ed25519PublicKey, x25519PublicKey, senderNonce, peerNonce, proof,
                    Base64.getEncoder().encodeToString(signature)
                )
                validate(message)
                message
            }
        }.getOrNull()
    }

    private fun validate(message: Message) {
        require(message.sessionId.matches(Regex("[0-9a-f]{32}")) && message.sessionId.any { it != '0' })
        require(message.senderNodeId.matches(Regex("ed25519:[0-9a-f]{64}")))
        require(message.recipientNodeId.matches(Regex("ed25519:[0-9a-f]{64}")))
        require(message.senderNodeId != message.recipientNodeId)
        require(message.signature.isNotBlank())
        require(decodeBase64(message.signature, SIGNATURE_BYTES) != null)

        when (message.type) {
            Type.KEY_OFFER -> {
                validateIdentity(message)
                require(validNonce(message.senderNonce))
                require(message.peerNonce.isEmpty() && message.proof.isEmpty())
            }
            Type.KEY_ACK -> {
                validateIdentity(message)
                require(validNonce(message.senderNonce) && validNonce(message.peerNonce))
                require(validMacProof(message.proof))
            }
            Type.KEY_CONFIRM -> {
                require(message.senderEmail.isEmpty() && message.ed25519PublicKey.isEmpty() &&
                    message.x25519PublicKey.isEmpty())
                require(validNonce(message.senderNonce) && validNonce(message.peerNonce))
                require(validMacProof(message.proof))
            }
            Type.KEY_CONFIRM_ACK -> {
                require(message.senderEmail.isEmpty() && message.ed25519PublicKey.isEmpty() &&
                    message.x25519PublicKey.isEmpty() && message.senderNonce.isEmpty() &&
                    message.peerNonce.isEmpty())
                require(validMacProof(message.proof))
            }
            Type.CHANNEL_PROBE,
            Type.CHANNEL_ACK,
            Type.CHANNEL_FINAL,
            Type.CHANNEL_FINAL_ACK,
            Type.RETRAIN_REQUEST,
            Type.RETRAIN_ACCEPT,
            Type.CHANNEL_READY,
            Type.CHANNEL_READY_ACK -> {
                require(message.senderEmail.isEmpty() && message.ed25519PublicKey.isEmpty() &&
                    message.x25519PublicKey.isEmpty() && message.senderNonce.isEmpty() &&
                    message.peerNonce.isEmpty())
                require(validEncryptedProof(message.proof))
            }
        }
    }

    private fun validateIdentity(message: Message) {
        require(message.senderEmail == message.senderEmail.trim().lowercase())
        require(message.senderEmail.length in 3..254 && message.senderEmail.count { it == '@' } == 1)
        val ed = decodeBase64(message.ed25519PublicKey, 44) ?: error("Invalid Ed25519 public key")
        require(ed.copyOfRange(0, ed25519Prefix.size).contentEquals(ed25519Prefix))
        require(AcousticCallsignCodec.nodeId(message.ed25519PublicKey) == message.senderNodeId)
        val x = decodeBase64(message.x25519PublicKey, 44) ?: error("Invalid X25519 public key")
        require(x.copyOfRange(0, x25519Prefix.size).contentEquals(x25519Prefix))
    }

    private fun validNonce(value: String): Boolean =
        value.matches(Regex("[0-9a-f]{32}")) && value.any { it != '0' }

    private fun validMacProof(value: String): Boolean = decodeBase64(value, 32) != null

    private fun validEncryptedProof(value: String): Boolean {
        val decoded = runCatching { Base64.getDecoder().decode(value) }.getOrNull() ?: return false
        return decoded.size in 40..512
    }

    private fun decodeBase64(value: String, expectedBytes: Int): ByteArray? =
        runCatching { Base64.getDecoder().decode(value) }
            .getOrNull()
            ?.takeIf { it.size == expectedBytes }
}
