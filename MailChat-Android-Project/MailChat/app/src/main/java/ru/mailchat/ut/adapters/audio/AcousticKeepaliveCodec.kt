package ru.mailchat.ut.adapters.audio

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID

/** MC-signed session keepalive carried opaquely by UT; never imported as chat. */
data class AcousticKeepaliveMessage(
    val type: Type,
    val sessionId: String,
    val senderNodeId: String,
    val recipientNodeId: String,
    /** UT Transfer ID of this exact signed control transfer. */
    val transferId: String,
    /** Original KEEPALIVE transfer ID confirmed by KEEPALIVE_ACK; null for requests. */
    val acknowledgedTransferId: String? = null,
    val sequence: Long,
    /** Signed report of the received peer signal, in tenths of dBFS; -1200 means unavailable. */
    val receiveLevelDbfsX10: Int = -1200,
    val senderPublicKey: String = "",
    val signature: String = ""
) {
    enum class Type { KEEPALIVE, KEEPALIVE_ACK }
}

/** Compact signed control envelope for the active Acoustic v2 keepalive exchange. */
object AcousticKeepaliveCodec {
    private const val MAGIC = 0x4D434155 // MCAU
    private const val VERSION = 4
    private const val SIGNATURE_BYTES = 64
    private const val MAX_BYTES = 512

    fun canonicalBytes(message: AcousticKeepaliveMessage): ByteArray {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { data ->
            data.writeInt(MAGIC)
            data.writeByte(VERSION)
            data.writeByte(message.type.ordinal)
            data.writeUTF(message.sessionId)
            data.writeUTF(message.senderNodeId)
            data.writeUTF(message.recipientNodeId)
            data.writeUTF(message.transferId)
            data.writeUTF(message.acknowledgedTransferId.orEmpty())
            data.writeLong(message.sequence)
            data.writeShort(message.receiveLevelDbfsX10)
            data.writeUTF(message.senderPublicKey)
        }
        return output.toByteArray()
    }

    fun encode(message: AcousticKeepaliveMessage): ByteArray {
        require(message.sessionId.matches(Regex("[A-Za-z0-9._-]{8,128}")))
        require(message.senderNodeId.isNotBlank() && message.senderNodeId.length <= 256)
        require(message.recipientNodeId.isNotBlank() && message.recipientNodeId.length <= 256)
        require(message.transferId.matches(Regex("[A-Za-z0-9._-]{8,128}")))
        when (message.type) {
            AcousticKeepaliveMessage.Type.KEEPALIVE -> require(message.acknowledgedTransferId == null)
            AcousticKeepaliveMessage.Type.KEEPALIVE_ACK ->
                require(message.acknowledgedTransferId?.matches(Regex("[A-Za-z0-9._-]{8,128}")) == true)
        }
        require(message.sequence > 0L)
        require(message.receiveLevelDbfsX10 in -1200..0)
        require(message.senderPublicKey.length in 1..1_024)
        val session = UUID.fromString(message.sessionId)
        val signatureBytes = Base64.getDecoder().decode(message.signature)
        require(signatureBytes.size == SIGNATURE_BYTES)
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { data ->
            data.writeInt(MAGIC)
            data.writeByte(VERSION)
            data.writeByte(message.type.ordinal)
            data.writeLong(session.mostSignificantBits)
            data.writeLong(session.leastSignificantBits)
            data.writeUTF(message.transferId)
            data.writeUTF(message.acknowledgedTransferId.orEmpty())
            data.writeLong(message.sequence)
            data.writeShort(message.receiveLevelDbfsX10)
            data.writeUTF(message.senderPublicKey)
            data.write(signatureBytes)
        }
        return output.toByteArray().also { require(it.size <= MAX_BYTES) }
    }

    fun isMessage(payload: ByteArray): Boolean =
        payload.size >= 4 && ByteBuffer.wrap(payload, 0, 4).int == MAGIC

    fun decode(
        payload: ByteArray,
        senderNodeId: String,
        recipientNodeId: String
    ): AcousticKeepaliveMessage? {
        if (payload.size !in 4..MAX_BYTES || !isMessage(payload) ||
            senderNodeId.isBlank() || recipientNodeId.isBlank()
        ) return null
        return runCatching {
            DataInputStream(ByteArrayInputStream(payload)).use { data ->
                require(data.readInt() == MAGIC)
                require(data.readUnsignedByte() == VERSION)
                val type = AcousticKeepaliveMessage.Type.values().getOrNull(data.readUnsignedByte())
                    ?: return null
                val sessionId = UUID(data.readLong(), data.readLong()).toString()
                val transferId = data.readUTF()
                val acknowledgedTransferId = data.readUTF().ifEmpty { null }
                val sequence = data.readLong()
                require(transferId.matches(Regex("[A-Za-z0-9._-]{8,128}")))
                when (type) {
                    AcousticKeepaliveMessage.Type.KEEPALIVE -> require(acknowledgedTransferId == null)
                    AcousticKeepaliveMessage.Type.KEEPALIVE_ACK ->
                        require(acknowledgedTransferId?.matches(Regex("[A-Za-z0-9._-]{8,128}")) == true)
                }
                require(sequence > 0L)
                val receiveLevelDbfsX10 = data.readShort().toInt()
                require(receiveLevelDbfsX10 in -1200..0)
                val senderPublicKey = data.readUTF()
                val signature = Base64.getEncoder().encodeToString(ByteArray(SIGNATURE_BYTES).also(data::readFully))
                require(data.available() == 0)
                AcousticKeepaliveMessage(
                    type = type,
                    sessionId = sessionId,
                    senderNodeId = senderNodeId,
                    recipientNodeId = recipientNodeId,
                    transferId = transferId,
                    acknowledgedTransferId = acknowledgedTransferId,
                    sequence = sequence,
                    receiveLevelDbfsX10 = receiveLevelDbfsX10,
                    senderPublicKey = senderPublicKey,
                    signature = signature
                )
            }
        }.getOrNull()
    }
}
