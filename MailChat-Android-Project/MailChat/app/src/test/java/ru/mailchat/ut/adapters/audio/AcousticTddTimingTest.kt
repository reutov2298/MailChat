package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticTddTimingTest {
    @Test fun lostPollResponseCannotBlockTheLocalTransmitQueueForTensOfSeconds() {
        assertTrue(AcousticTddTiming.RESPONSE_TIMEOUT_MS in 6_500L..8_000L)
        assertTrue(AcousticTddTiming.GRANT_TIMEOUT_MS <= 7_000L)
    }

    @Test fun slaveTurnGuardFitsInsideTheGrantBudget() {
        assertTrue(AcousticTddTiming.GRANT_TIMEOUT_MS > AcousticTddTiming.PEER_TURN_GUARD_MS)
        assertTrue(AcousticTddTiming.POLL_INTERVAL_MS <= 500L)
    }

    @Test fun rogerMarkerUsesRedundantFramesAndAllowsTheCompleteBurstToDrain() {
        assertTrue(AcousticTddTiming.ROGER_MARKER_COPIES >= 2)
        assertTrue(AcousticTddTiming.ROGER_MARKER_INTER_COPY_GAP_MS >= 100L)
        assertTrue(AcousticTddTiming.PEER_TURN_GUARD_MS >= 1_500L)
    }
}
