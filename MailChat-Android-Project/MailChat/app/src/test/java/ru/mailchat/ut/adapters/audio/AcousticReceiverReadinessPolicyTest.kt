package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticReceiverReadinessPolicyTest {
    @Test fun readinessRequiresRequestedActiveJobAndRecordingAudioRecord() {
        assertTrue(AcousticReceiverReadinessPolicy.isReady(true, true, true))
        assertFalse(AcousticReceiverReadinessPolicy.isReady(false, true, true))
        assertFalse(AcousticReceiverReadinessPolicy.isReady(true, false, true))
        assertFalse(AcousticReceiverReadinessPolicy.isReady(true, true, false))
    }

    @Test fun restartIsRequestedOnlyWhenReceiverWasRequestedButNotActuallyReady() {
        assertFalse(AcousticReceiverReadinessPolicy.shouldRestart(false, false, false))
        assertFalse(AcousticReceiverReadinessPolicy.shouldRestart(true, true, true))
        assertTrue(AcousticReceiverReadinessPolicy.shouldRestart(true, true, false))
        assertTrue(AcousticReceiverReadinessPolicy.shouldRestart(true, false, false))
    }
}
