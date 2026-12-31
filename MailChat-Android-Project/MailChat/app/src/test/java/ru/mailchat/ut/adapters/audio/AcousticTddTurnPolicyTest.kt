package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticTddTurnPolicyTest {
    @Test fun onlyCoordinatedMasterPollsAfterOrdinaryAddressedFrames() {
        assertTrue(AcousticTddTurnPolicy.shouldMasterPollAfterFrame(true, false, false))
        assertFalse(AcousticTddTurnPolicy.shouldMasterPollAfterFrame(true, true, false))
        assertFalse(AcousticTddTurnPolicy.shouldMasterPollAfterFrame(false, false, false))
        assertFalse(AcousticTddTurnPolicy.shouldMasterPollAfterFrame(true, false, true))
    }
}
