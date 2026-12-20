package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MorseAudioSignalCodecTest {
    @Test
    fun generatedDashHasThreeTimesTheSamplesOfDot() {
        val dot = MorseAudioSignalCodec.toneSamples(1_200, 60, 65)
        val dash = MorseAudioSignalCodec.toneSamples(1_200, 180, 65)

        assertEquals(dot.size * 3, dash.size)
    }

    @Test
    fun generatedCarrierIsDetectedAtItsConfiguredFrequency() {
        val tone = MorseAudioSignalCodec.toneSamples(1_200, 40, 65)
        val stableBlock = tone.copyOfRange(240, 720)

        assertTrue(
            MorseAudioSignalCodec.detectCarrier(
                stableBlock, stableBlock.size, 1_200, 8
            )
        )
    }

    @Test
    fun silenceAndWrongFrequencyAreRejected() {
        val silence = ShortArray(480)
        val wrongTone = MorseAudioSignalCodec.toneSamples(1_800, 40, 65)
            .copyOfRange(240, 720)

        assertFalse(MorseAudioSignalCodec.detectCarrier(silence, silence.size, 1_200, 8))
        assertFalse(MorseAudioSignalCodec.detectCarrier(wrongTone, wrongTone.size, 1_200, 8))
    }

    @Test
    fun invalidReadWindowIsRejectedWithoutCrashing() {
        assertFalse(MorseAudioSignalCodec.detectCarrier(ShortArray(8), 9, 1_200, 8))
        assertFalse(MorseAudioSignalCodec.detectCarrier(ShortArray(8), 0, 1_200, 8))
    }
}
