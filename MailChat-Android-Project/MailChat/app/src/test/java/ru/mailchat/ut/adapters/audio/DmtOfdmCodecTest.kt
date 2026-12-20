package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class DmtOfdmCodecTest {
    @Test
    fun emptyPayloadRoundTrips() {
        val encoded = DmtOfdmCodec.modulate(byteArrayOf())
        assertArrayEquals(byteArrayOf(), DmtOfdmCodec.demodulate(encoded)!!)
    }

    @Test
    fun arbitraryBinaryPayloadRoundTrips() {
        val payload = ByteArray(257).also { Random(42).nextBytes(it) }
        val encoded = DmtOfdmCodec.modulate(payload)
        assertArrayEquals(payload, DmtOfdmCodec.demodulate(encoded)!!)
    }

    @Test
    fun channelTrainingFindsAllSubcarriersOnCleanLoopback() {
        val encoded = DmtOfdmCodec.modulate("DMT TRAINING".toByteArray())
        val report = DmtOfdmCodec.analyzeChannel(encoded)
        assertNotNull(report)
        assertEquals(DmtOfdmCodec.SUBCARRIER_COUNT, report!!.totalSubcarriers)
        assertEquals(DmtOfdmCodec.SUBCARRIER_COUNT, report.activeSubcarriers)
        assertEquals(DmtOfdmCodec.SUBCARRIER_COUNT, report.gains.size)
    }

    @Test
    fun repeatedBitFecCorrectsOneErrorInEachTriplet() {
        val original = listOf(true, false, true, true, false)
        val damaged = original.flatMap { bit -> listOf(bit, !bit, bit) }
        assertEquals(original, DmtOfdmCodec.decodeRepeatedBits(damaged, original.size))
    }

    @Test
    fun truncatedAndUnframedSignalsAreRejected() {
        val encoded = DmtOfdmCodec.modulate("HELLO".toByteArray())
        assertNull(DmtOfdmCodec.demodulate(encoded.copyOf(encoded.size / 2)))
        assertNull(DmtOfdmCodec.demodulate(ShortArray(4_000)))
    }
}
