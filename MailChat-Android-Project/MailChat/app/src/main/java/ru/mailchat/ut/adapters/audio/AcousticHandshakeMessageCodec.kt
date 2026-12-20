package ru.mailchat.ut.adapters.audio

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

/** MC-signed diagnostic control message carried opaquely by UT; never imported as chat. */
data class AcousticHandshakeMessage(
    val type: Type,
    val sessionId: String,
    val senderNodeId: String,
    val recipientNodeId: String,
    val sequence: Int,
    val text: String = "",
    val frequencyHz: Int = AudioAdapterSettings.DEFAULT_FREQUENCY_HZ,
    val dotDurationMs: Int = AudioAdapterSettings.DEFAULT_DOT_DURATION_MS,
    val interPulseGapUnits: Int = AudioAdapterSettings.DEFAULT_INTER_PULSE_GAP_UNITS,
    val interByteGapUnits: Int = AudioAdapterSettings.DEFAULT_INTER_BYTE_GAP_UNITS,
    val endOfFrameGapUnits: Int = AudioAdapterSettings.DEFAULT_END_OF_FRAME_GAP_UNITS,
    val senderPublicKey: String = "",
    val signature: String = ""
) {
    enum class Type { HELLO, HELLO_ACK, GREETING, GREETING_REPLY, COMPLETE }
}

/** Small versioned control envelope for the acoustic handshake. */
object AcousticHandshakeMessageCodec {
    private const val MAGIC = 0x4D434155 // MCAU
    private const val VERSION = 1
    private const val MAX_BYTES = 2_048

    fun canonicalBytes(message: AcousticHandshakeMessage): ByteArray {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { data -> writeCanonical(data, message) }
        return output.toByteArray()
    }

    fun encode(message: AcousticHandshakeMessage): ByteArray {
        require(message.sessionId.matches(Regex("[A-Za-z0-9._-]{8,128}")))
        require(message.senderNodeId.isNotBlank() && message.senderNodeId.length <= 256)
        require(message.recipientNodeId.isNotBlank() && message.recipientNodeId.length <= 256)
        require(message.sequence >= 0)
        require(message.text.length <= 256)
        require(message.senderPublicKey.length <= 1_024 && message.signature.length <= 256)
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { data ->
            writeCanonical(data, message)
            data.writeUTF(message.signature)
        }
        return output.toByteArray().also { require(it.size <= MAX_BYTES) }
    }

    private fun writeCanonical(data: DataOutputStream, message: AcousticHandshakeMessage) {
        data.writeInt(MAGIC)
        data.writeByte(VERSION)
        data.writeByte(message.type.ordinal)
        data.writeUTF(message.sessionId)
        data.writeUTF(message.senderNodeId)
        data.writeUTF(message.recipientNodeId)
        data.writeInt(message.sequence)
        data.writeUTF(message.text)
        data.writeInt(message.frequencyHz)
        data.writeInt(message.dotDurationMs)
        data.writeInt(message.interPulseGapUnits)
        data.writeInt(message.interByteGapUnits)
        data.writeInt(message.endOfFrameGapUnits)
        data.writeUTF(message.senderPublicKey)
    }

    fun isMessage(payload: ByteArray): Boolean =
        payload.size >= 4 && ByteBuffer.wrap(payload, 0, 4).int == MAGIC

    fun decode(payload: ByteArray): AcousticHandshakeMessage? {
        if (payload.size !in 4..MAX_BYTES || !isMessage(payload)) return null
        return runCatching {
            DataInputStream(ByteArrayInputStream(payload)).use { data ->
                require(data.readInt() == MAGIC)
                require(data.readUnsignedByte() == VERSION)
                val type = AcousticHandshakeMessage.Type.values().getOrNull(data.readUnsignedByte())
                    ?: return null
                val message = AcousticHandshakeMessage(
                    type = type,
                    sessionId = data.readUTF(),
                    senderNodeId = data.readUTF(),
                    recipientNodeId = data.readUTF(),
                    sequence = data.readInt(),
                    text = data.readUTF(),
                    frequencyHz = data.readInt(),
                    dotDurationMs = data.readInt(),
                    interPulseGapUnits = data.readInt(),
                    interByteGapUnits = data.readInt(),
                    endOfFrameGapUnits = data.readInt(),
                    senderPublicKey = data.readUTF(),
                    signature = data.readUTF()
                )
                require(data.available() == 0)
                require(message.sessionId.matches(Regex("[A-Za-z0-9._-]{8,128}")))
                require(message.senderNodeId.isNotBlank() && message.recipientNodeId.isNotBlank())
                require(message.sequence >= 0 && message.text.length <= 256)
                require(message.senderPublicKey.length <= 1_024 && message.signature.length <= 256)
                message
            }
        }.getOrNull()
    }
}
