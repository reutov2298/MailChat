package ru.mailchat.ut.adapters

import org.json.JSONObject
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtFrame
import java.util.Base64

/** Provider-neutral serialization of a complete UT frame. */
object UtFrameWireCodec {
    private const val VERSION = 1
    private const val MAX_ENCODED_BYTES = 12 * 1024 * 1024
    private const val MAX_NODE_ID = 256

    fun encode(frame: UtFrame): ByteArray {
        validate(frame)
        val json = JSONObject()
            .put("version", VERSION)
            .put("protocolVersion", frame.protocolVersion)
            .put("transferId", frame.transferId.value)
            .put("frameId", frame.frameId)
            .put("senderNodeId", frame.senderNodeId)
            .put("recipientNodeId", frame.recipientNodeId)
            .put("createdAtMs", frame.createdAtMs)
            .put("expiresAtMs", frame.expiresAtMs)
            .put("chunkIndex", frame.chunkIndex)
            .put("chunkCount", frame.chunkCount)
            .put("payload", Base64.getEncoder().encodeToString(frame.payload))
        return json.toString().toByteArray(Charsets.UTF_8).also {
            require(it.size <= MAX_ENCODED_BYTES) { "UT frame wire envelope exceeds maximum size" }
        }
    }

    fun decode(bytes: ByteArray): UtFrame {
        require(bytes.isNotEmpty() && bytes.size <= MAX_ENCODED_BYTES) { "Invalid UT frame envelope size" }
        val json = JSONObject(String(bytes, Charsets.UTF_8))
        require(json.optInt("version", -1) == VERSION) { "Unsupported UT frame envelope version" }
        val payloadEncoded = json.getString("payload")
        require(payloadEncoded.length <= MAX_ENCODED_BYTES * 2) { "UT payload encoding exceeds limit" }
        val payload = Base64.getDecoder().decode(payloadEncoded)
        val frame = UtFrame(
            protocolVersion = json.getInt("protocolVersion"),
            transferId = TransferId(json.getString("transferId")),
            frameId = json.getString("frameId"),
            senderNodeId = json.getString("senderNodeId"),
            recipientNodeId = json.getString("recipientNodeId"),
            createdAtMs = json.getLong("createdAtMs"),
            expiresAtMs = json.getLong("expiresAtMs"),
            chunkIndex = json.getInt("chunkIndex"),
            chunkCount = json.getInt("chunkCount"),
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
