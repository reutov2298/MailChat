package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticAudioPlaybackPolicyTest {
    @Test
    fun shortControlToneGetsBufferForItsEntirePcmWaveform() {
        val samples = 48_000 * AcousticControlToneCodec.DURATION_MS / 1_000
        assertEquals(
            samples * Short.SIZE_BYTES,
            AcousticAudioPlaybackPolicy.outputBufferBytes(8_200, samples, 24_000)
        )
    }

    @Test
    fun longerRogerBeepUsesBoundedBufferAndHonorsDeviceMinimum() {
        val samples = 48_000 * AcousticRogerBeepSignal.DURATION_MS / 1_000
        assertEquals(24_000, AcousticAudioPlaybackPolicy.outputBufferBytes(8_200, samples, 24_000))
        assertEquals(30_000, AcousticAudioPlaybackPolicy.outputBufferBytes(30_000, samples, 24_000))
    }

    @Test
    fun playbackHeadIsPreferredButStalledCounterHasBoundedElapsedFallback() {
        assertFalse(AcousticAudioPlaybackPolicy.isPlaybackComplete(0, 7_200, 649, 150, true))
        assertTrue(AcousticAudioPlaybackPolicy.isPlaybackComplete(0, 7_200, 650, 150, true))
        assertFalse(AcousticAudioPlaybackPolicy.isPlaybackComplete(0, 7_200, 2_000, 150, false))
        assertTrue(AcousticAudioPlaybackPolicy.isPlaybackComplete(7_200, 7_200, 20, 150, false))
    }

    @Test
    fun controlToneTimeoutOutlivesPlaybackDeadlineAndTrailingQuietGuard() {
        val timeout = AcousticAudioPlaybackPolicy.controlToneTimeoutMs(
            AcousticControlToneCodec.DURATION_MS, 100L
        )
        assertEquals(3_750L, timeout)
        assertTrue(timeout > 150L + AcousticAudioPlaybackPolicy.PLAYBACK_HEAD_TIMEOUT_GRACE_MS + 100L)
    }
}
