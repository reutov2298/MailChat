package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticTurnBoundaryPolicyTest {
    @Test
    fun acceptsEndToneWithoutEitherRogerFrequency() {
        assertTrue(AcousticTurnBoundaryPolicy.hasCompletionSignal(1_000L, 1_150L, 0L))
    }

    @Test
    fun acceptsEitherRogerFrequencyWithoutEndTone() {
        assertTrue(AcousticTurnBoundaryPolicy.hasCompletionSignal(1_000L, 0L, 1_200L))
    }

    @Test
    fun rejectsSignalsThatPrecedeTheDecodedPacket() {
        assertFalse(AcousticTurnBoundaryPolicy.hasCompletionSignal(1_000L, 900L, 950L))
    }

    @Test
    fun guardStartsAfterTheLatestDetectedPhysicalComponent() {
        assertEquals(
            300L,
            AcousticTurnBoundaryPolicy.guardRemainingMs(
                packetAtMs = 1_000L,
                endToneAtMs = 1_100L,
                rogerAudioAtMs = 1_300L,
                nowMs = 1_500L,
                guardMs = 500L
            )
        )
        assertEquals(
            0L,
            AcousticTurnBoundaryPolicy.guardRemainingMs(
                packetAtMs = 1_000L,
                endToneAtMs = 1_100L,
                rogerAudioAtMs = 0L,
                nowMs = 1_700L,
                guardMs = 500L
            )
        )
    }

    @Test
    fun digitalRogerMarkerAloneIsNotPassedAsACompletionFrequency() {
        assertFalse(AcousticTurnBoundaryPolicy.hasCompletionSignal(1_000L, 0L, 0L))
    }
}
