package ru.mailchat.ut.adapters.audio

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID

/**
 * Bounded, signed control envelope for acoustic first-contact key exchange.
 * The codec validates structure only; callers must verify signatures,
 * addresses, session freshness and the transcript before asking for trust.
 */
internal object AcousticFirstContactMessageCodec {
    private const val MAGIC = 0x4D43464B // MCFK
    private const val VERSION = 1
    private const val MAX_BYTES = 1_024
    private const val MAX_FIELD_BYTES = 256
    private const val SIGNATURE_BYTES = 64
    const val BROADCAST_NODE_ID = "mail:0000000000000000000000000000000000000000000000000000000000000000"

    enum class Type { KEY_OFFER, KEY_ACK, KEY_CONFIRM }

    data class Message(
        val type: Type,
        val sessionId: String,
        val senderEmail: String,
        val recipientEmail: String,
        val senderNodeId: String,
        val recipientNodeId: String,
        val ed25519PublicKey: String,
        val x25519PublicKey: String,
        val senderNonce: String,
        val peerNonce: String = "",
        val verificationCode: String = "",
        val signature: String = ""
    )

    fun canonicalBytes(message: Message): ByteArray {
        validateFields(message, requireSignature = false)
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { data ->
            data.writeInt(MAGIC)
            data.writeByte(VERSION)
            data.writeByte(message.type.ordinal)
            data.writeUTF(message.sessionId)
            data.writeUTF(AcousticFirstContactProtocol.normalizeEmail(message.senderEmail))
            data.writeUTF(if (message.recipientEmail == "*") "*" else AcousticFirstContactProtocol.normalizeEmail(message.recipientEmail))
            data.writeUTF(message.senderNodeId)
            data.writeUTF(message.recipientNodeId)
            data.writeUTF(message.ed25519PublicKey)
            data.writeUTF(message.x25519PublicKey)
            data.writeUTF(message.senderNonce)
            data.writeUTF(message.peerNonce)
            data.writeUTF(message.verificationCode)
        }
        return output.toByteArray().also { require(it.size <= MAX_BYTES - SIGNATURE_BYTES) }
    }

    fun encode(message: Message): ByteArray {
        validateFields(message, requireSignature = true)
        val signature = Base64.getDecoder().decode(message.signature)
        require(signature.size == SIGNATURE_BYTES)
        val session = UUID.fromString(message.sessionId)
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { data ->
            data.writeInt(MAGIC)
            data.writeByte(VERSION)
            data.writeByte(message.type.ordinal)
            data.writeLong(session.mostSignificantBits)
            data.writeLong(session.leastSignificantBits)
            data.writeUTF(message.senderEmail)
            data.writeUTF(message.recipientEmail)
            data.writeUTF(message.senderNodeId)
            data.writeUTF(message.recipientNodeId)
            data.writeUTF(message.ed25519PublicKey)
            data.writeUTF(message.x25519PublicKey)
            data.writeUTF(message.senderNonce)
            data.writeUTF(message.peerNonce)
            data.writeUTF(message.verificationCode)
            data.write(signature)
        }
        return output.toByteArray().also { require(it.size <= MAX_BYTES) }
    }

    fun isMessage(payload: ByteArray): Boolean =
        payload.size >= 4 && ByteBuffer.wrap(payload, 0, 4).int == MAGIC

    fun decode(payload: ByteArray): Message? {
        if (payload.size !in (4 + 2 + SIGNATURE_BYTES)..MAX_BYTES || !isMessage(payload)) return null
        return runCatching {
            DataInputStream(ByteArrayInputStream(payload)).use { data ->
                require(data.readInt() == MAGIC)
                require(data.readUnsignedByte() == VERSION)
                val type = Type.values().getOrNull(data.readUnsignedByte()) ?: return null
                val message = Message(
                    type = type,
                    sessionId = UUID(data.readLong(), data.readLong()).toString(),
                    senderEmail = data.readUTF(),
                    recipientEmail = data.readUTF(),
                    senderNodeId = data.readUTF(),
                    recipientNodeId = data.readUTF(),
                    ed25519PublicKey = data.readUTF(),
                    x25519PublicKey = data.readUTF(),
                    senderNonce = data.readUTF(),
                    peerNonce = data.readUTF(),
                    verificationCode = data.readUTF(),
                    signature = Base64.getEncoder().encodeToString(ByteArray(SIGNATURE_BYTES).also(data::readFully))
                )
                require(data.available() == 0)
                validateFields(message, requireSignature = true)
                message
            }
        }.getOrNull()
    }

    private fun validateFields(message: Message, requireSignature: Boolean) {
        require(runCatching { UUID.fromString(message.sessionId) }.isSuccess)
        require(message.senderEmail == AcousticFirstContactProtocol.normalizeEmail(message.senderEmail))
        if (message.recipientEmail == "*") {
            require(message.type == Type.KEY_OFFER && message.recipientNodeId == BROADCAST_NODE_ID)
        } else {
            require(message.recipientEmail == AcousticFirstContactProtocol.normalizeEmail(message.recipientEmail))
        }
        require(message.senderNodeId.isNotBlank() && message.senderNodeId.length <= MAX_FIELD_BYTES)
        require(message.recipientNodeId.isNotBlank() && message.recipientNodeId.length <= MAX_FIELD_BYTES)
        require(message.ed25519PublicKey.length in 1..MAX_FIELD_BYTES)
        require(message.x25519PublicKey.length in 1..MAX_FIELD_BYTES)
        require(message.senderNonce.length in 16..128)
        require(message.peerNonce.length <= 128)
        require(message.verificationCode.length <= 6)
        if (message.type == Type.KEY_OFFER) {
            require(message.peerNonce.isEmpty() && message.verificationCode.isEmpty())
        } else {
            require(message.peerNonce.length >= 16)
        }
        if (message.type == Type.KEY_CONFIRM) require(message.verificationCode.matches(Regex("[0-9]{6}")))
        if (requireSignature) {
            val signature = Base64.getDecoder().decode(message.signature)
            require(signature.size == SIGNATURE_BYTES)
        }
    }
}
