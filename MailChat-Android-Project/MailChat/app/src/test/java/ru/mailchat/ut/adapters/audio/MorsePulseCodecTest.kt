package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MorsePulseCodecTest {
    @Test
    fun binaryPayloadRoundTripsThroughDotDashPulses() {
        val payload = byteArrayOf(0, 1, 2, 0x55, 0x7F, 0x80.toByte(), 0xFF.toByte())
        val decoded = MorsePulseCodec.decode(MorsePulseCodec.encode(payload).toList())
        assertArrayEquals(payload, decoded)
    }

    @Test
    fun emptyPayloadRoundTrips() {
        val decoded = MorsePulseCodec.decode(MorsePulseCodec.encode(byteArrayOf()).toList())
        assertArrayEquals(byteArrayOf(), decoded)
    }

    @Test
    fun corruptedPulseIsRejectedByCrc() {
        val pulses = MorsePulseCodec.encode(byteArrayOf(1, 2, 3)).toMutableList()
        pulses[pulses.lastIndex] = !pulses.last()
        assertNull(MorsePulseCodec.decode(pulses))
    }

    @Test
    fun maximumUtFramePayloadRoundTripsAndUsesExpectedPulseCount() {
        val payload = ByteArray(1_024) { index ->
            ((index * 31) xor (index ushr 2)).toByte()
        }
        val pulses = MorsePulseCodec.encode(payload)
        assertEquals((4 + 2 + payload.size + 4) * 8, pulses.size)
        assertArrayEquals(payload, MorsePulseCodec.decode(pulses.toList()))
    }

    @Test
    fun truncatedPulsePacketIsRejected() {
        val pulses = MorsePulseCodec.encode(byteArrayOf(1, 2, 3))
            .dropLast(9)
        assertNull(MorsePulseCodec.decode(pulses))
    }

    @Test(expected = IllegalArgumentException::class)
    fun payloadLengthCannotOverflowUnsignedShortHeader() {
        MorsePulseCodec.encode(ByteArray(65_536))
    }

    @Test
    fun settingsClampValuesToSupportedHardwareRanges() {
        val settings = AudioAdapterSettings(
            frequencyHz = 10,
            dotDurationMs = 900,
            transmitVolumePercent = 0,
            receiveThreshold = 100
        ).normalized()
        assertEquals(AudioAdapterSettings.MIN_FREQUENCY_HZ, settings.frequencyHz)
        assertEquals(AudioAdapterSettings.MAX_DOT_DURATION_MS, settings.dotDurationMs)
        assertEquals(AudioAdapterSettings.MIN_VOLUME_PERCENT, settings.transmitVolumePercent)
        assertEquals(AudioAdapterSettings.MAX_RECEIVE_THRESHOLD, settings.receiveThreshold)
    }

    @Test
    fun pulseByteAndFrameGapsAreClampedAndFrameGapStaysLonger() {
        val settings = AudioAdapterSettings(
            interPulseGapUnits = 20,
            interByteGapUnits = 1,
            endOfFrameGapUnits = 1
        ).normalized()
        assertEquals(AudioAdapterSettings.MAX_INTER_PULSE_GAP_UNITS, settings.interPulseGapUnits)
        assertEquals(AudioAdapterSettings.MIN_INTER_BYTE_GAP_UNITS, settings.interByteGapUnits)
        assertEquals(AudioAdapterSettings.MIN_END_OF_FRAME_GAP_UNITS, settings.endOfFrameGapUnits)
        assertTrue(settings.endOfFrameGapUnits >= settings.interByteGapUnits + 2)
    }
}
