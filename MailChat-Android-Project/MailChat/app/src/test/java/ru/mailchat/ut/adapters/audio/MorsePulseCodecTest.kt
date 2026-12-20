package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun playbackDrainWaitsUntilEveryQueuedSampleHasPlayed() {
        assertFalse(AudioPlaybackProgress.hasDrained(48_000L, 47_999))
        assertTrue(AudioPlaybackProgress.hasDrained(48_000L, 48_000))
        assertTrue(AudioPlaybackProgress.hasDrained(48_000L, 60_000))
    }

    @Test
    fun playbackHeadPositionIsComparedAsUnsignedCounter() {
        assertTrue(AudioPlaybackProgress.hasDrained(2_147_483_648L, Int.MIN_VALUE))
        assertFalse(AudioPlaybackProgress.hasDrained(2_147_483_649L, Int.MIN_VALUE))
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
}
