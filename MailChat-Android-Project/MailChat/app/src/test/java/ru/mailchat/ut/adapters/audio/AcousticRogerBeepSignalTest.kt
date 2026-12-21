package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticRogerBeepSignalTest {
    @Test
    fun generatesExpectedAudibleToneDurationAndAmplitude() {
        val sampleRate = 48_000
        val samples = AcousticRogerBeepSignal.generate(sampleRate)

        assertEquals(sampleRate * AcousticRogerBeepSignal.DURATION_MS / 1_000, samples.size)
        assertTrue(samples.maxOf { kotlin.math.abs(it.toInt()) } > 20_000)
        assertEquals(0, samples.first().toInt())
        assertEquals(0, samples.last().toInt())
    }

    @Test
    fun generatedToneHasExpectedFrequency() {
        val sampleRate = 48_000
        val samples = AcousticRogerBeepSignal.generate(sampleRate)
        val crossings = (1 until samples.size).count { index ->
            (samples[index - 1] < 0 && samples[index] >= 0) ||
                (samples[index - 1] >= 0 && samples[index] < 0)
        }
        val measuredHz = crossings / 2.0 / (samples.size.toDouble() / sampleRate)
        assertTrue("Expected approximately 880 Hz, got $measuredHz", measuredHz in 860.0..900.0)
    }

    @Test
    fun amplitudeIsBoundedAndInvalidInputsAreRejected() {
        val quiet = AcousticRogerBeepSignal.generate(48_000, 0.2)
        assertTrue(quiet.maxOf { kotlin.math.abs(it.toInt()) } < 8_000)
        assertTrue(runCatching { AcousticRogerBeepSignal.generate(0) }.isFailure)
        assertTrue(runCatching { AcousticRogerBeepSignal.generate(48_000, 1.1) }.isFailure)
    }
}
