package ru.mailchat.ut.adapters.audio

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID

/** MC-signed diagnostic control message carried opaquely by UT; never imported as chat. */
data class AcousticHandshakeMessage(
    val type: Type,
    val sessionId: String,
    val senderNodeId: String,
    val recipientNodeId: String,
    val sequence: Int,
    val automaticTuning: Boolean = true,
    val text: String = "",
    val frequencyHz: Int = AudioAdapterSettings.DEFAULT_FREQUENCY_HZ,
    val dotDurationMs: Int = AudioAdapterSettings.DEFAULT_DOT_DURATION_MS,
    val interPulseGapUnits: Int = AudioAdapterSettings.DEFAULT_INTER_PULSE_GAP_UNITS,
    val interByteGapUnits: Int = AudioAdapterSettings.DEFAULT_INTER_BYTE_GAP_UNITS,
    val endOfFrameGapUnits: Int = AudioAdapterSettings.DEFAULT_END_OF_FRAME_GAP_UNITS,
    /** Signed report of the received peer signal, in tenths of dBFS; -1200 means unavailable. */
    val receiveLevelDbfsX10: Int = -1200,
    val senderPublicKey: String = "",
    val signature: String = ""
) {
    enum class Type { HELLO, HELLO_ACK, KEEPALIVE, KEEPALIVE_ACK }
}

/**
 * Compact signed control envelope. Sender/recipient IDs come from the enclosing
 * UT frame; the signature canonical form still binds both IDs and the MC key.
 */
object AcousticHandshakeMessageCodec {
    private const val MAGIC = 0x4D434155 // MCAU
    private const val VERSION = 2
    private const val SIGNATURE_BYTES = 64
    private const val MAX_BYTES = 512

    fun canonicalBytes(message: AcousticHandshakeMessage): ByteArray {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { data ->
            data.writeInt(MAGIC)
            data.writeByte(VERSION)
            data.writeByte(message.type.ordinal)
            data.writeUTF(message.sessionId)
            data.writeUTF(message.senderNodeId)
            data.writeUTF(message.recipientNodeId)
            data.writeInt(message.sequence)
            data.writeBoolean(message.automaticTuning)
            data.writeUTF(displayText(message.type))
            data.writeInt(message.frequencyHz)
            data.writeInt(message.dotDurationMs)
            data.writeInt(message.interPulseGapUnits)
            data.writeInt(message.interByteGapUnits)
            data.writeInt(message.endOfFrameGapUnits)
            data.writeShort(message.receiveLevelDbfsX10)
            data.writeUTF(message.senderPublicKey)
        }
        return output.toByteArray()
    }

    fun encode(message: AcousticHandshakeMessage): ByteArray {
        require(message.sessionId.matches(Regex("[A-Za-z0-9._-]{8,128}")))
        require(message.senderNodeId.isNotBlank() && message.senderNodeId.length <= 256)
        require(message.recipientNodeId.isNotBlank() && message.recipientNodeId.length <= 256)
        require(message.sequence in 0..255)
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
            data.writeByte(message.sequence)
            data.writeBoolean(message.automaticTuning)
            data.writeInt(message.frequencyHz)
            data.writeInt(message.dotDurationMs)
            data.writeByte(message.interPulseGapUnits)
            data.writeByte(message.interByteGapUnits)
            data.writeByte(message.endOfFrameGapUnits)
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
    ): AcousticHandshakeMessage? {
        if (payload.size !in 4..MAX_BYTES || !isMessage(payload) ||
            senderNodeId.isBlank() || recipientNodeId.isBlank()
        ) return null
        return runCatching {
            DataInputStream(ByteArrayInputStream(payload)).use { data ->
                require(data.readInt() == MAGIC)
                require(data.readUnsignedByte() == VERSION)
                val type = AcousticHandshakeMessage.Type.values().getOrNull(data.readUnsignedByte())
                    ?: return null
                val sessionId = UUID(data.readLong(), data.readLong()).toString()
                val sequence = data.readUnsignedByte()
                val automaticTuning = data.readBoolean()
                val frequencyHz = data.readInt()
                val dotDurationMs = data.readInt()
                val interPulseGapUnits = data.readUnsignedByte()
                val interByteGapUnits = data.readUnsignedByte()
                val endOfFrameGapUnits = data.readUnsignedByte()
                val receiveLevelDbfsX10 = data.readShort().toInt()
                require(receiveLevelDbfsX10 in -1200..0)
                val senderPublicKey = data.readUTF()
                val signature = Base64.getEncoder().encodeToString(ByteArray(SIGNATURE_BYTES).also(data::readFully))
                require(data.available() == 0)
                AcousticHandshakeMessage(
                    type = type,
                    sessionId = sessionId,
                    senderNodeId = senderNodeId,
                    recipientNodeId = recipientNodeId,
                    sequence = sequence,
                    automaticTuning = automaticTuning,
                    text = displayText(type),
                    frequencyHz = frequencyHz,
                    dotDurationMs = dotDurationMs,
                    interPulseGapUnits = interPulseGapUnits,
                    interByteGapUnits = interByteGapUnits,
                    endOfFrameGapUnits = endOfFrameGapUnits,
                    receiveLevelDbfsX10 = receiveLevelDbfsX10,
                    senderPublicKey = senderPublicKey,
                    signature = signature
                )
            }
        }.getOrNull()
    }

    private fun displayText(type: AcousticHandshakeMessage.Type): String = when (type) {
        AcousticHandshakeMessage.Type.HELLO -> "Привет!"
        AcousticHandshakeMessage.Type.HELLO_ACK -> "Привет, принято!"
        AcousticHandshakeMessage.Type.KEEPALIVE -> "Контроль акустического канала"
        AcousticHandshakeMessage.Type.KEEPALIVE_ACK -> "Акустический канал активен"
    }
}
