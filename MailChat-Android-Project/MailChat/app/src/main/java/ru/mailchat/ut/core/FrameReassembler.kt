package ru.mailchat.ut.core

import ru.mailchat.ut.api.IncomingTransfer
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.api.UtLimits
import java.util.concurrent.ConcurrentHashMap

/** Bounded in-memory assembly. Incomplete frames are deliberately not ACKed and can be retried after process death. */
class FrameReassembler(
    private val maxTransferBytes: Int = UtLimits.MAX_OUTBOUND_PAYLOAD_BYTES,
    private val maxFragments: Int = 4096,
    private val maxConcurrentTransfers: Int = 128
) {
    private data class Assembly(
        val first: UtFrame,
        val adapterId: String,
        val chunks: Array<ByteArray?>,
        var receivedBytes: Int = 0,
        var receivedCount: Int = 0
    )
    private val assemblies = LinkedHashMap<String, Assembly>()

    @Synchronized
    fun accept(frame: UtFrame, adapterId: String, nowMs: Long): IncomingTransfer? {
        validate(frame, adapterId, nowMs)
        val key = "${frame.senderNodeId}\u0000${frame.transferId.value}"
        val assembly = assemblies[key] ?: run {
            pruneExpired(nowMs)
            require(assemblies.size < maxConcurrentTransfers) { "Too many concurrent UT assemblies" }
            Assembly(frame, adapterId, arrayOfNulls(frame.chunkCount)).also { assemblies[key] = it }
        }
        require(consistent(assembly.first, frame)) { "Conflicting UT fragment metadata" }
        require(assembly.adapterId == adapterId) { "Fragments arrived through inconsistent adapter identity" }
        val previous = assembly.chunks[frame.chunkIndex]
        if (previous != null) {
            require(previous.contentEquals(frame.payload)) { "Conflicting duplicate UT fragment" }
            return null
        }
        require(assembly.receivedBytes.toLong() + frame.payload.size <= maxTransferBytes) {
            "Reassembled UT transfer exceeds size limit"
        }
        assembly.chunks[frame.chunkIndex] = frame.payload.copyOf()
        assembly.receivedBytes += frame.payload.size
        assembly.receivedCount++
        if (assembly.receivedCount != frame.chunkCount) return null
        val payload = ByteArray(assembly.receivedBytes)
        var offset = 0
        assembly.chunks.forEach { chunk ->
            val bytes = requireNotNull(chunk)
            bytes.copyInto(payload, offset); offset += bytes.size
        }
        assemblies.remove(key)
        return IncomingTransfer(
            transferId = frame.transferId,
            senderNodeId = frame.senderNodeId,
            payload = payload,
            receivedAtMs = nowMs,
            adapterId = adapterId
        )
    }

    @Synchronized
    fun pruneExpired(nowMs: Long): Int {
        val expired = assemblies.filterValues { it.first.expiresAtMs <= nowMs }.keys
        expired.forEach(assemblies::remove)
        return expired.size
    }

    private fun validate(f: UtFrame, adapterId: String, now: Long) {
        require(f.protocolVersion == 1) { "Unsupported UT frame protocol version" }
        require(adapterId.isNotBlank() && adapterId.length <= 128)
        require(f.senderNodeId.isNotBlank() && f.senderNodeId.length <= 256)
        require(f.recipientNodeId.isNotBlank() && f.recipientNodeId.length <= 256)
        require(f.createdAtMs > 0 && f.expiresAtMs > f.createdAtMs && f.expiresAtMs > now) {
            "Expired or invalid UT frame"
        }
        require(f.chunkCount in 1..maxFragments && f.chunkIndex in 0 until f.chunkCount)
        require(f.frameId == "${f.transferId.value}-${f.chunkIndex.toString().padStart(4, '0')}")
        require(f.payload.isNotEmpty() && f.payload.size <= maxTransferBytes)
    }
    private fun consistent(a: UtFrame, b: UtFrame): Boolean =
        a.protocolVersion == b.protocolVersion && a.transferId == b.transferId &&
            a.senderNodeId == b.senderNodeId && a.recipientNodeId == b.recipientNodeId &&
            a.createdAtMs == b.createdAtMs && a.expiresAtMs == b.expiresAtMs &&
            a.chunkCount == b.chunkCount
}
