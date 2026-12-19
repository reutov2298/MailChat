package ru.mailchat.ut.core

import ru.mailchat.ut.api.OutboundTransfer
import ru.mailchat.ut.api.UtLimits
import ru.mailchat.ut.api.UtFrame

/** Splits opaque MC bytes into bounded UT frames. The overhead reserve is conservative. */
class FrameFragmenter(
    private val overheadReserveBytes: Int = 512,
    private val maxFragments: Int = 4096
) {
    fun fragment(transfer: OutboundTransfer, senderNodeId: String, maxFrameBytes: Int): List<UtFrame> {
        require(senderNodeId.isNotBlank() && senderNodeId.length <= 256)
        require(maxFrameBytes > overheadReserveBytes) { "Adapter frame limit is too small" }
        require(transfer.payload.isNotEmpty() && transfer.payload.size <= UtLimits.MAX_OUTBOUND_PAYLOAD_BYTES)
        transfer.presentationText?.let {
            require(it.toByteArray(Charsets.UTF_8).size <= 1_500_000) {
                "UT presentation text exceeds MC message limit"
            }
        }
        val chunkSize = maxFrameBytes - overheadReserveBytes
        val count = (transfer.payload.size + chunkSize - 1) / chunkSize
        require(count in 1..maxFragments) { "Transfer requires too many fragments" }
        return (0 until count).map { index ->
            val start = index * chunkSize
            val end = minOf(start + chunkSize, transfer.payload.size)
            UtFrame(
                protocolVersion = 1,
                transferId = transfer.transferId,
                frameId = "${transfer.transferId.value}-${index.toString().padStart(4, '0')}",
                senderNodeId = senderNodeId,
                recipientNodeId = transfer.recipientNodeId,
                createdAtMs = transfer.createdAtMs,
                expiresAtMs = transfer.expiresAtMs,
                chunkIndex = index,
                chunkCount = count,
                payload = transfer.payload.copyOfRange(start, end),
                presentationText = if (index == 0) transfer.presentationText else null
            )
        }
    }
}
