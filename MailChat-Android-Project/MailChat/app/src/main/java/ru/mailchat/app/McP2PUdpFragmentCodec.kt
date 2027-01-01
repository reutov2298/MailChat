package ru.mailchat.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Application-level fragmentation for signed P2P frames. Every UDP datagram stays
 * below a conservative 1200-byte payload to avoid IP fragmentation across mobile NATs.
 */
internal object McP2PUdpFragmentCodec {
    const val MAX_DATAGRAM_BYTES = 1200
    // Maximum UDP payload accepted by the IPv4/IPv6 UDP socket API.
    // This receive capacity is separate from the per-datagram MCF2 fragment limit above.
    const val MAX_UDP_RECEIVE_BYTES = 65_507
    const val MAX_FRAME_BYTES = 60 * 1024
    const val HEADER_BYTES = 20
    const val MAX_FRAGMENT_PAYLOAD_BYTES = MAX_DATAGRAM_BYTES - HEADER_BYTES
    const val MAX_FRAGMENTS = 64

    private val magic = byteArrayOf(0x4d, 0x43, 0x46, 0x32) // MCF2

    data class Fragment(
        val token: String,
        val index: Int,
        val count: Int,
        val totalLength: Int,
        val payload: ByteArray
    )

    fun fragment(frame: ByteArray): List<ByteArray> {
        require(frame.isNotEmpty() && frame.size <= MAX_FRAME_BYTES) { "Invalid P2P frame length" }
        val count = (frame.size + MAX_FRAGMENT_PAYLOAD_BYTES - 1) / MAX_FRAGMENT_PAYLOAD_BYTES
        require(count in 1..MAX_FRAGMENTS) { "P2P frame requires too many UDP fragments" }
        val digest = MessageDigest.getInstance("SHA-256").digest(frame)
        val tokenBytes = digest.copyOf(8)
        return (0 until count).map { index ->
            val start = index * MAX_FRAGMENT_PAYLOAD_BYTES
            val end = minOf(frame.size, start + MAX_FRAGMENT_PAYLOAD_BYTES)
            val chunk = frame.copyOfRange(start, end)
            ByteBuffer.allocate(HEADER_BYTES + chunk.size).order(ByteOrder.BIG_ENDIAN).apply {
                put(magic)
                put(tokenBytes)
                putShort(index.toShort())
                putShort(count.toShort())
                putInt(frame.size)
                put(chunk)
            }.array()
        }
    }

    fun hasMagic(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Boolean =
        length >= magic.size && offset >= 0 && offset + length <= data.size &&
            data.copyOfRange(offset, offset + magic.size).contentEquals(magic)

    fun parse(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Fragment? {
        if (!hasMagic(data, offset, length) || length > MAX_DATAGRAM_BYTES || length < HEADER_BYTES + 1) return null
        return runCatching {
            val buffer = ByteBuffer.wrap(data, offset, length).order(ByteOrder.BIG_ENDIAN)
            val packetMagic = ByteArray(magic.size).also { buffer.get(it) }
            require(packetMagic.contentEquals(magic))
            val tokenBytes = ByteArray(8).also { buffer.get(it) }
            val index = buffer.short.toInt() and 0xffff
            val count = buffer.short.toInt() and 0xffff
            val totalLength = buffer.int
            require(totalLength in 1..MAX_FRAME_BYTES)
            val expectedCount = (totalLength + MAX_FRAGMENT_PAYLOAD_BYTES - 1) / MAX_FRAGMENT_PAYLOAD_BYTES
            require(count == expectedCount && count in 1..MAX_FRAGMENTS && index in 0 until count)
            val expectedChunkLength = if (index == count - 1) {
                totalLength - index * MAX_FRAGMENT_PAYLOAD_BYTES
            } else MAX_FRAGMENT_PAYLOAD_BYTES
            require(buffer.remaining() == expectedChunkLength && expectedChunkLength > 0)
            val payload = ByteArray(expectedChunkLength).also { buffer.get(it) }
            Fragment(tokenBytes.toHex(), index, count, totalLength, payload)
        }.getOrNull()
    }

    fun tokenMatches(frame: ByteArray, token: String): Boolean =
        MessageDigest.getInstance("SHA-256").digest(frame).copyOf(8).toHex() == token

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

/** Bounded, time-limited out-of-order fragment reassembly keyed by peer endpoint + frame hash. */
internal class McP2PUdpReassembler(
    private val maxAssemblies: Int = 128,
    private val ttlMs: Long = 15_000L
) {
    private data class Assembly(
        val count: Int,
        val totalLength: Int,
        val createdAtMs: Long,
        val chunks: Array<ByteArray?>,
        var receivedBytes: Int = 0,
        var receivedCount: Int = 0
    )

    private val assemblies = LinkedHashMap<String, Assembly>()

    @Synchronized
    fun accept(source: String, fragment: McP2PUdpFragmentCodec.Fragment, nowMs: Long = System.currentTimeMillis()): ByteArray? {
        require(source.isNotBlank())
        prune(nowMs)
        val key = "$source:${fragment.token}"
        var assembly = assemblies[key]
        if (assembly == null) {
            if (assemblies.size >= maxAssemblies) {
                val oldest = assemblies.minByOrNull { it.value.createdAtMs }?.key
                if (oldest != null) assemblies.remove(oldest)
            }
            assembly = Assembly(fragment.count, fragment.totalLength, nowMs, arrayOfNulls(fragment.count))
            assemblies[key] = assembly
        }
        if (assembly.count != fragment.count || assembly.totalLength != fragment.totalLength) {
            assemblies.remove(key)
            return null
        }
        val existing = assembly.chunks[fragment.index]
        if (existing != null) {
            if (!existing.contentEquals(fragment.payload)) assemblies.remove(key)
            return null
        }
        assembly.chunks[fragment.index] = fragment.payload.copyOf()
        assembly.receivedCount++
        assembly.receivedBytes += fragment.payload.size
        if (assembly.receivedCount != assembly.count) return null
        assemblies.remove(key)
        if (assembly.receivedBytes != assembly.totalLength) return null
        val complete = ByteArray(assembly.totalLength)
        var offset = 0
        assembly.chunks.forEach { chunk ->
            val bytes = chunk ?: return null
            bytes.copyInto(complete, offset)
            offset += bytes.size
        }
        return complete.takeIf { McP2PUdpFragmentCodec.tokenMatches(it, fragment.token) }
    }

    @Synchronized
    fun clear() = assemblies.clear()

    @Synchronized
    fun pendingCount(): Int = assemblies.size

    private fun prune(nowMs: Long) {
        assemblies.entries.removeAll { nowMs - it.value.createdAtMs > ttlMs }
    }
}
