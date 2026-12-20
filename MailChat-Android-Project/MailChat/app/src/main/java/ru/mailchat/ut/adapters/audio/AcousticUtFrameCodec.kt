package ru.mailchat.ut.adapters.audio

import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtFrame
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * Compact adapter-local frame envelope. The generic UT JSON/Base64 envelope
 * is retained for legacy receive compatibility, but new acoustic sends use
 * this binary form to avoid Base64 expansion and repeated JSON field names.
 */
internal object AcousticUtFrameCodec {
    private const val VERSION = 1
    private const val MAX_NODE_ID_CHARS = 256
    private const val MAX_FRAME_ID_CHARS = 256
    private const val MAX_PAYLOAD_BYTES = 1_024

    fun encode(frame: UtFrame): ByteArray {
        validate(frame)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeByte(VERSION)
            output.writeInt(frame.protocolVersion)
            output.writeUTF(frame.transferId.value)
            output.writeUTF(frame.frameId)
            output.writeUTF(frame.senderNodeId)
            output.writeUTF(frame.recipientNodeId)
            output.writeLong(frame.createdAtMs)
            output.writeLong(frame.expiresAtMs)
            output.writeInt(frame.chunkIndex)
            output.writeInt(frame.chunkCount)
            output.writeShort(frame.payload.size)
            output.write(frame.payload)
        }
        return bytes.toByteArray()
    }

    fun decode(bytes: ByteArray): UtFrame = try {
        decodeValidated(bytes)
    } catch (error: IOException) {
        throw IllegalArgumentException("Malformed or truncated acoustic frame envelope", error)
    }

    private fun decodeValidated(bytes: ByteArray): UtFrame {
        require(bytes.isNotEmpty()) { "Acoustic frame envelope is empty" }
        val input = DataInputStream(ByteArrayInputStream(bytes))
        require(input.readUnsignedByte() == VERSION) { "Unsupported acoustic frame version" }
        val frame = UtFrame(
            protocolVersion = input.readInt(),
            transferId = TransferId(input.readUTF()),
            frameId = input.readUTF(),
            senderNodeId = input.readUTF(),
            recipientNodeId = input.readUTF(),
            createdAtMs = input.readLong(),
            expiresAtMs = input.readLong(),
            chunkIndex = input.readInt(),
            chunkCount = input.readInt(),
            payload = ByteArray(input.readUnsignedShort()).also(input::readFully)
        )
        require(input.available() == 0) { "Trailing bytes in acoustic frame envelope" }
        validate(frame)
        return frame
    }

    private fun validate(frame: UtFrame) {
        require(frame.protocolVersion > 0) { "Invalid UT protocol version" }
        require(frame.frameId.matches(Regex("[A-Za-z0-9._:-]{1,${MAX_FRAME_ID_CHARS}}"))) {
            "Invalid UT frame ID"
        }
        require(frame.senderNodeId.isNotBlank() && frame.senderNodeId.length <= MAX_NODE_ID_CHARS)
        require(frame.recipientNodeId.isNotBlank() && frame.recipientNodeId.length <= MAX_NODE_ID_CHARS)
        require(frame.createdAtMs > 0L && frame.expiresAtMs >= frame.createdAtMs)
        require(frame.chunkCount in 1..4_096 && frame.chunkIndex in 0 until frame.chunkCount)
        require(frame.payload.size <= MAX_PAYLOAD_BYTES) { "Acoustic UT frame exceeds adapter limit" }
    }
}
