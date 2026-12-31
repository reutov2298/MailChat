package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AcousticControlToneCodecTest {
    @Test
    fun generatesEachAssignedToneAtTheRequiredDuration() {
        val sampleRate = 48_000
        AcousticControlTone.entries.forEach { tone ->
            val samples = AcousticControlToneCodec.generate(tone, sampleRate)
            assertEquals(sampleRate * 150 / 1_000, samples.size)
            assertEquals(0, samples.first().toInt())
            assertEquals(0, samples.last().toInt())
        }
    }

    @Test
    fun detectsAllFourControlFrequencies() {
        AcousticControlTone.entries.forEach { tone ->
            val samples = AcousticControlToneCodec.generate(tone, 48_000)
            assertEquals(tone, AcousticControlToneCodec.detect(samples, 48_000))
        }
    }

    @Test
    fun rejectsSilenceAndInsufficientWindows() {
        assertNull(AcousticControlToneCodec.detect(ShortArray(7_200), 48_000))
        assertNull(AcousticControlToneCodec.detect(ShortArray(100), 48_000))
    }

    @Test
    fun rejectsSignalsBelowTheConfiguredRmsThreshold() {
        val quiet = AcousticControlToneCodec.generate(AcousticControlTone.END, 48_000, 0.001)
        assertNull(AcousticControlToneCodec.detect(quiet, 48_000))
    }
}
