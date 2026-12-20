package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class AcousticHandshakeProfileNegotiatorTest {
    @Test
    fun automaticModeChoosesMoreConservativeCommonTimingWithoutChangingSavedSettings() {
        val local = AudioAdapterSettings(
            enabled = true,
            automaticTuning = true,
            frequencyHz = 1_200,
            dotDurationMs = 60,
            interPulseGapUnits = 1,
            interByteGapUnits = 3,
            endOfFrameGapUnits = 8,
            transmitVolumePercent = 65
        )
        val selected = AcousticHandshakeProfileNegotiator.negotiate(
            local,
            remoteAutomaticTuning = true,
            remoteFrequencyHz = 1_500,
            remoteDotDurationMs = 80,
            remoteInterPulseGapUnits = 2,
            remoteInterByteGapUnits = 4,
            remoteEndOfFrameGapUnits = 9
        )
        assertEquals(1_500, selected.frequencyHz)
        assertEquals(80, selected.dotDurationMs)
        assertEquals(2, selected.interPulseGapUnits)
        assertEquals(4, selected.interByteGapUnits)
        assertEquals(9, selected.endOfFrameGapUnits)
        assertEquals(60, local.dotDurationMs)
        assertEquals(1, local.interPulseGapUnits)
        assertEquals(65, selected.transmitVolumePercent)
    }

    @Test
    fun automaticModeKeepsFrameEndGapLongerThanByteGap() {
        val selected = AcousticHandshakeProfileNegotiator.negotiate(
            AudioAdapterSettings(automaticTuning = true, interByteGapUnits = 6, endOfFrameGapUnits = 8),
            remoteAutomaticTuning = true,
            remoteFrequencyHz = 1_200,
            remoteDotDurationMs = 60,
            remoteInterPulseGapUnits = 1,
            remoteInterByteGapUnits = 6,
            remoteEndOfFrameGapUnits = 5
        )
        assertEquals(8, selected.endOfFrameGapUnits)
    }

    @Test
    fun manualModeUsesRemoteProfileWithoutAutomaticExpansion() {
        val selected = AcousticHandshakeProfileNegotiator.negotiate(
            AudioAdapterSettings(automaticTuning = false, dotDurationMs = 100),
            remoteAutomaticTuning = true,
            remoteFrequencyHz = 1_300,
            remoteDotDurationMs = 40,
            remoteInterPulseGapUnits = 2,
            remoteInterByteGapUnits = 4,
            remoteEndOfFrameGapUnits = 8
        )
        assertEquals(40, selected.dotDurationMs)
        assertEquals(2, selected.interPulseGapUnits)
        assertEquals(4, selected.interByteGapUnits)
    }
}
