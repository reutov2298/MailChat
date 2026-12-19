package ru.mailchat.ut.adapters

import com.google.gson.Gson
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtFrame
import java.util.Base64

/** Provider-neutral serialization of a complete UT frame. */
object UtFrameWireCodec {
    private const val VERSION = 1
    private const val MAX_ENCODED_BYTES = 12 * 1024 * 1024
    private const val MAX_NODE_ID = 256
    private val gson = Gson()

    private data class WireFrame(
        val version: Int? = null,
        val protocolVersion: Int? = null,
        val transferId: String? = null,
        val frameId: String? = null,
        val senderNodeId: String? = null,
        val recipientNodeId: String? = null,
        val createdAtMs: Long? = null,
        val expiresAtMs: Long? = null,
        val chunkIndex: Int? = null,
        val chunkCount: Int? = null,
        val payload: String? = null
    )

    fun encode(frame: UtFrame): ByteArray {
        validate(frame)
        val wire = WireFrame(
            version = VERSION,
            protocolVersion = frame.protocolVersion,
            transferId = frame.transferId.value,
            frameId = frame.frameId,
            senderNodeId = frame.senderNodeId,
            recipientNodeId = frame.recipientNodeId,
            createdAtMs = frame.createdAtMs,
            expiresAtMs = frame.expiresAtMs,
            chunkIndex = frame.chunkIndex,
            chunkCount = frame.chunkCount,
            payload = Base64.getEncoder().encodeToString(frame.payload)
        )
        return gson.toJson(wire).toByteArray(Charsets.UTF_8).also {
            require(it.size <= MAX_ENCODED_BYTES) { "UT frame wire envelope exceeds maximum size" }
        }
    }

    fun decode(bytes: ByteArray): UtFrame {
        require(bytes.isNotEmpty() && bytes.size <= MAX_ENCODED_BYTES) { "Invalid UT frame envelope size" }
        val wire = gson.fromJson(String(bytes, Charsets.UTF_8), WireFrame::class.java)
            ?: throw IllegalArgumentException("UT frame envelope is empty")
        require(wire.version == VERSION) { "Unsupported UT frame envelope version" }
        val payloadEncoded = requireNotNull(wire.payload)
        require(payloadEncoded.length <= MAX_ENCODED_BYTES) { "UT payload encoding exceeds limit" }
        val payload = Base64.getDecoder().decode(payloadEncoded)
        val frame = UtFrame(
            protocolVersion = requireNotNull(wire.protocolVersion),
            transferId = TransferId(requireNotNull(wire.transferId)),
            frameId = requireNotNull(wire.frameId),
            senderNodeId = requireNotNull(wire.senderNodeId),
            recipientNodeId = requireNotNull(wire.recipientNodeId),
            createdAtMs = requireNotNull(wire.createdAtMs),
            expiresAtMs = requireNotNull(wire.expiresAtMs),
            chunkIndex = requireNotNull(wire.chunkIndex),
            chunkCount = requireNotNull(wire.chunkCount),
            payload = payload
        )
        validate(frame)
        return frame
    }

    private fun validate(frame: UtFrame) {
        require(frame.protocolVersion > 0)
        require(frame.frameId.matches(Regex("[A-Za-z0-9._:-]{1,256}")))
        require(frame.senderNodeId.isNotBlank() && frame.senderNodeId.length <= MAX_NODE_ID)
        require(frame.recipientNodeId.isNotBlank() && frame.recipientNodeId.length <= MAX_NODE_ID)
        require(frame.createdAtMs > 0L && frame.expiresAtMs >= frame.createdAtMs)
        require(frame.chunkCount in 1..4096 && frame.chunkIndex in 0 until frame.chunkCount)
        require(frame.payload.size <= 8 * 1024 * 1024)
    }
}
