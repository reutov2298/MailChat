package ru.mailchat.ut.adapters.audio

import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtFrame
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.UUID

/**
 * Compact adapter-local frame envelope. Version 2 stores UUIDs and Ed25519 node
 * hashes as fixed-size binary values and derives frameId from transferId/index.
 * Version 1 remains receive-only for diagnostics from older test builds.
 */
internal object AcousticUtFrameCodec {
    private const val VERSION = 3
    private const val LEGACY_VERSION = 1
    private const val MAX_PAYLOAD_BYTES = 1_024
    private const val NODE_PREFIX = "ed25519:"
    private const val MAIL_NODE_PREFIX = "mail:"
    private const val NODE_HEX_LENGTH = 64

    fun encode(frame: UtFrame): ByteArray {
        validate(frame)
        val transferUuid = UUID.fromString(frame.transferId.value)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeByte(VERSION)
            output.writeByte(frame.protocolVersion)
            output.writeLong(transferUuid.mostSignificantBits)
            output.writeLong(transferUuid.leastSignificantBits)
            output.writeByte(nodeIdNamespace(frame.senderNodeId))
            output.write(nodeIdBytes(frame.senderNodeId))
            output.writeByte(nodeIdNamespace(frame.recipientNodeId))
            output.write(nodeIdBytes(frame.recipientNodeId))
            output.writeLong(frame.createdAtMs)
            output.writeLong(frame.expiresAtMs)
            output.writeShort(frame.chunkIndex)
            output.writeShort(frame.chunkCount)
            output.writeShort(frame.payload.size)
            output.write(frame.payload)
        }
        return bytes.toByteArray()
    }

    fun decode(bytes: ByteArray): UtFrame = try {
        require(bytes.isNotEmpty()) { "Acoustic frame envelope is empty" }
        when (bytes[0].toInt() and 0xFF) {
            VERSION -> decodeV3(bytes)
            2 -> decodeV2(bytes)
            LEGACY_VERSION -> decodeV1(bytes)
            else -> throw IllegalArgumentException("Unsupported acoustic frame envelope version")
        }
    } catch (error: IOException) {
        throw IllegalArgumentException("Malformed or truncated acoustic frame envelope", error)
    }

    private fun decodeV3(bytes: ByteArray): UtFrame {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        require(input.readUnsignedByte() == VERSION)
        val protocolVersion = input.readUnsignedByte()
        val transferId = TransferId(UUID(input.readLong(), input.readLong()).toString())
        val senderNamespace = input.readUnsignedByte()
        val senderNodeId = nodeIdText(ByteArray(32).also(input::readFully), senderNamespace)
        val recipientNamespace = input.readUnsignedByte()
        val recipientNodeId = nodeIdText(ByteArray(32).also(input::readFully), recipientNamespace)
        val createdAtMs = input.readLong()
        val expiresAtMs = input.readLong()
        val chunkIndex = input.readUnsignedShort()
        val chunkCount = input.readUnsignedShort()
        val payload = ByteArray(input.readUnsignedShort()).also(input::readFully)
        require(input.available() == 0) { "Trailing bytes in acoustic frame envelope" }
        val frame = UtFrame(
            protocolVersion = protocolVersion,
            transferId = transferId,
            frameId = "${transferId.value}-${chunkIndex.toString().padStart(4, '0')}",
            senderNodeId = senderNodeId,
            recipientNodeId = recipientNodeId,
            createdAtMs = createdAtMs,
            expiresAtMs = expiresAtMs,
            chunkIndex = chunkIndex,
            chunkCount = chunkCount,
            payload = payload
        )
        validate(frame)
        return frame
    }

    private fun decodeV2(bytes: ByteArray): UtFrame {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        require(input.readUnsignedByte() == VERSION)
        val protocolVersion = input.readUnsignedByte()
        val transferId = TransferId(UUID(input.readLong(), input.readLong()).toString())
        val senderNodeId = nodeIdText(ByteArray(32).also(input::readFully))
        val recipientNodeId = nodeIdText(ByteArray(32).also(input::readFully))
        val createdAtMs = input.readLong()
        val expiresAtMs = input.readLong()
        val chunkIndex = input.readUnsignedShort()
        val chunkCount = input.readUnsignedShort()
        val payload = ByteArray(input.readUnsignedShort()).also(input::readFully)
        require(input.available() == 0) { "Trailing bytes in acoustic frame envelope" }
        val frame = UtFrame(
            protocolVersion = protocolVersion,
            transferId = transferId,
            frameId = "${transferId.value}-${chunkIndex.toString().padStart(4, '0')}",
            senderNodeId = senderNodeId,
            recipientNodeId = recipientNodeId,
            createdAtMs = createdAtMs,
            expiresAtMs = expiresAtMs,
            chunkIndex = chunkIndex,
            chunkCount = chunkCount,
            payload = payload
        )
        validate(frame)
        return frame
    }

    private fun decodeV1(bytes: ByteArray): UtFrame {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        require(input.readUnsignedByte() == LEGACY_VERSION)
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
        require(input.available() == 0) { "Trailing bytes in legacy acoustic frame envelope" }
        validate(frame, requireCompactIds = false)
        return frame
    }

    private fun validate(frame: UtFrame, requireCompactIds: Boolean = true) {
        require(frame.protocolVersion in 1..255) { "Invalid UT protocol version" }
        require(frame.frameId == "${frame.transferId.value}-${frame.chunkIndex.toString().padStart(4, '0')}") {
            "Invalid acoustic frame ID"
        }
        require(frame.senderNodeId.isNotBlank() && frame.senderNodeId.length <= 256)
        require(frame.recipientNodeId.isNotBlank() && frame.recipientNodeId.length <= 256)
        if (requireCompactIds) {
            require(UUID.fromString(frame.transferId.value).toString() == frame.transferId.value)
            nodeIdBytes(frame.senderNodeId)
            nodeIdBytes(frame.recipientNodeId)
        }
        require(frame.createdAtMs > 0L && frame.expiresAtMs >= frame.createdAtMs)
        require(frame.chunkCount in 1..4_096 && frame.chunkIndex in 0 until frame.chunkCount)
        require(frame.payload.isNotEmpty() && frame.payload.size <= MAX_PAYLOAD_BYTES) {
            "Acoustic UT frame exceeds adapter limit"
        }
    }

    private fun nodeIdNamespace(nodeId: String): Int = when {
        nodeId.startsWith(NODE_PREFIX) -> 0
        nodeId.startsWith(MAIL_NODE_PREFIX) -> 1
        else -> throw IllegalArgumentException("Unsupported acoustic node ID namespace")
    }

    private fun nodeIdBytes(nodeId: String): ByteArray {
        val prefix = if (nodeId.startsWith(NODE_PREFIX)) NODE_PREFIX else MAIL_NODE_PREFIX
        val hex = nodeId.removePrefix(prefix)
        require(hex.length == NODE_HEX_LENGTH && hex.all { it in "0123456789abcdefABCDEF" })
        return ByteArray(32) { index -> hex.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }

    private fun nodeIdText(bytes: ByteArray): String = nodeIdText(bytes, 0)

    private fun nodeIdText(bytes: ByteArray, namespace: Int): String {
        val prefix = when (namespace) {
            0 -> NODE_PREFIX
            1 -> MAIL_NODE_PREFIX
            else -> throw IllegalArgumentException("Unsupported acoustic node ID namespace")
        }
        return prefix + bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }
}
