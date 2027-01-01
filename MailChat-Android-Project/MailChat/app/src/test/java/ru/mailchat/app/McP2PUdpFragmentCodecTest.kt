package ru.mailchat.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McP2PUdpFragmentCodecTest {
    @Test
    fun largeSignedFrameIsSplitBelowConservativeUdpDatagramLimit() {
        val frame = ByteArray(7_200) { (it * 31).toByte() }
        val datagrams = McP2PUdpFragmentCodec.fragment(frame)

        assertTrue(datagrams.size > 1)
        assertTrue(datagrams.all { it.size <= 1_200 })
        assertEquals(frame.size, datagrams.sumOf {
            McP2PUdpFragmentCodec.parse(it)?.payload?.size ?: 0
        })
    }

    @Test
    fun fragmentsAreReassembledOutOfOrderAndDuplicatesAreIgnored() {
        val frame = ByteArray(7_200) { (it * 17).toByte() }
        val fragments = McP2PUdpFragmentCodec.fragment(frame)
            .mapNotNull { McP2PUdpFragmentCodec.parse(it) }
        val reassembler = McP2PUdpReassembler()

        assertNull(reassembler.accept("198.51.100.10:4000", fragments.last()))
        assertNull(reassembler.accept("198.51.100.10:4000", fragments.last()))
        var complete: ByteArray? = null
        fragments.dropLast(1).reversed().forEach {
            complete = reassembler.accept("198.51.100.10:4000", it) ?: complete
        }

        assertNotNull(complete)
        assertArrayEquals(frame, complete!!)
        assertEquals(0, reassembler.pendingCount())
    }

    @Test
    fun corruptedFragmentCannotProduceACompleteFrame() {
        val frame = ByteArray(4_000) { it.toByte() }
        val datagrams = McP2PUdpFragmentCodec.fragment(frame).toMutableList()
        datagrams[0] = datagrams[0].copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 0x7f).toByte() }
        val reassembler = McP2PUdpReassembler()
        val fragments = datagrams.mapNotNull { McP2PUdpFragmentCodec.parse(it) }
        var complete: ByteArray? = null
        fragments.forEach { complete = reassembler.accept("peer", it) ?: complete }

        assertNull(complete)
    }

    @Test
    fun incompleteAssembliesExpireAndAreBounded() {
        val frame = ByteArray(4_000) { it.toByte() }
        val first = McP2PUdpFragmentCodec.parse(McP2PUdpFragmentCodec.fragment(frame).first())!!
        val reassembler = McP2PUdpReassembler(maxAssemblies = 1, ttlMs = 100)

        assertNull(reassembler.accept("peer-a", first, nowMs = 1_000))
        assertEquals(1, reassembler.pendingCount())
        assertNull(reassembler.accept("peer-b", first, nowMs = 1_050))
        assertEquals(1, reassembler.pendingCount())
        assertNull(reassembler.accept("peer-c", first, nowMs = 1_200))
        assertEquals(1, reassembler.pendingCount())
    }

    @Test
    fun malformedHeadersAreRejected() {
        val frame = ByteArray(2_000) { it.toByte() }
        val datagram = McP2PUdpFragmentCodec.fragment(frame).first()
        assertNotNull(McP2PUdpFragmentCodec.parse(datagram))
        assertFalse(McP2PUdpFragmentCodec.hasMagic(datagram.copyOfRange(1, datagram.size)))
        assertNull(McP2PUdpFragmentCodec.parse(datagram.copyOf(datagram.size - 1)))
    }
}
