package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AcousticRogerBeepSignalTest {
    @Test
    fun generatesBaofengUv5rRogerBeepWithExactDurationAndAmplitude() {
        val sampleRate = 48_000
        val samples = AcousticRogerBeepSignal.generate(sampleRate)

        val expectedFirstFrames = sampleRate * 136 / 1_000
        val expectedSecondFrames = sampleRate * 202 / 1_000
        assertEquals(expectedFirstFrames + expectedSecondFrames, samples.size)
        assertEquals(sampleRate * 338 / 1_000, samples.size)
        assertTrue(samples.maxOf { abs(it.toInt()) } > 20_000)
        assertEquals(0, samples.first().toInt())
        assertEquals(0, samples.last().toInt())
    }

    @Test
    fun generatedSignalContainsBaofengFirstAndSecondToneInOrder() {
        val sampleRate = 48_000
        val samples = AcousticRogerBeepSignal.generate(sampleRate)
        val firstFrames = sampleRate * AcousticRogerBeepSignal.FIRST_DURATION_MS / 1_000
        val firstMeasured = measureFrequency(
            samples, sampleRate * 10 / 1_000, firstFrames - sampleRate * 10 / 1_000, sampleRate
        )
        val secondMeasured = measureFrequency(
            samples, firstFrames + sampleRate * 10 / 1_000,
            samples.size - sampleRate * 10 / 1_000, sampleRate
        )

        assertTrue("Expected approximately 1123 Hz, got $firstMeasured", firstMeasured in 1_105.0..1_141.0)
        assertTrue("Expected approximately 865 Hz, got $secondMeasured", secondMeasured in 847.0..883.0)
    }

    @Test
    fun detectsEachRogerFrequencyIndependently() {
        val sampleRate = 48_000
        val samples = AcousticRogerBeepSignal.generate(sampleRate)
        val windowFrames = sampleRate * AcousticRogerBeepSignal.DETECTION_WINDOW_MS / 1_000
        val firstStart = sampleRate * 5 / 1_000
        val firstWindow = samples.copyOfRange(firstStart, firstStart + windowFrames)
        val secondStart = sampleRate * AcousticRogerBeepSignal.FIRST_DURATION_MS / 1_000 +
            sampleRate * 5 / 1_000
        val secondWindow = samples.copyOfRange(secondStart, secondStart + windowFrames)

        assertEquals(AcousticRogerBeepSignal.Component.FIRST,
            AcousticRogerBeepSignal.detectComponent(firstWindow, sampleRate))
        assertEquals(AcousticRogerBeepSignal.Component.SECOND,
            AcousticRogerBeepSignal.detectComponent(secondWindow, sampleRate))
    }

    @Test
    fun rejectsSilenceAndRogerComponentsBelowTheNoiseFloor() {
        val sampleRate = 48_000
        assertEquals(null, AcousticRogerBeepSignal.detectComponent(ShortArray(sampleRate / 8), sampleRate))
        val quiet = AcousticRogerBeepSignal.generate(sampleRate, 0.001)
        val window = quiet.copyOfRange(0, sampleRate * AcousticRogerBeepSignal.DETECTION_WINDOW_MS / 1_000)
        assertEquals(null, AcousticRogerBeepSignal.detectComponent(window, sampleRate))
    }

    @Test
    fun amplitudeIsBoundedAndInvalidInputsAreRejected() {
        val quiet = AcousticRogerBeepSignal.generate(48_000, 0.2)
        assertTrue(quiet.maxOf { abs(it.toInt()) } < 8_000)
        assertTrue(runCatching { AcousticRogerBeepSignal.generate(0) }.isFailure)
        assertTrue(runCatching { AcousticRogerBeepSignal.generate(48_000, 1.1) }.isFailure)
    }

    private fun measureFrequency(samples: ShortArray, start: Int, end: Int, sampleRate: Int): Double {
        val crossings = (start + 1 until end).count { index ->
            (samples[index - 1] < 0 && samples[index] >= 0) ||
                (samples[index - 1] >= 0 && samples[index] < 0)
        }
        return crossings / 2.0 / ((end - start).toDouble() / sampleRate)
    }
}
