package ru.mailchat.ut.adapters.audio

import org.junit.Assert.*
import org.junit.Test

class AcousticIdentityStageWatchdogPolicyTest {
    @Test fun stepDeadlineStartsAfterTheFinalTransmitTurn() {
        val policy = AcousticIdentityStageWatchdogPolicy()
        policy.beginSession("peer", "session", 0L)
        val step = policy.beginStep("peer", "session", "KEY_ACK", 9_000L)!!
        assertFalse(policy.isExpired(step, 38_999L))
        assertTrue(policy.isExpired(step, 39_000L))
    }

    @Test fun wrongPeerSessionOrFrameTypeCannotCompleteOrExtendAStage() {
        val policy = AcousticIdentityStageWatchdogPolicy()
        policy.beginSession("peer", "session", 100L)
        val step = policy.beginStep("peer", "session", "CHANNEL_ACK", 500L)!!
        assertFalse(policy.acceptProgress("other-peer", "session", "CHANNEL_ACK", 600L).accepted)
        assertFalse(policy.acceptProgress("peer", "old-session", "CHANNEL_ACK", 600L).accepted)
        assertTrue(policy.acceptProgress("peer", "session", "KEY_ACK", 600L).accepted)
        assertTrue(policy.isCurrent(step))
        assertTrue(policy.isExpired(step, step.deadlineAtMs))
    }

    @Test fun authenticatedExpectedProgressCompletesOnlyItsCurrentStep() {
        val policy = AcousticIdentityStageWatchdogPolicy()
        policy.beginSession("peer", "session", 0L)
        val first = policy.beginStep("peer", "session", "KEY_ACK", 1_000L)!!
        val completed = policy.acceptProgress("peer", "session", "KEY_ACK", 2_000L)
        assertTrue(completed.accepted)
        assertTrue(completed.matchedExpected)
        assertEquals(first, completed.completedStep)
        assertFalse(policy.isCurrent(first))
        assertFalse(policy.acceptProgress("peer", "session", "KEY_ACK", 2_100L).matchedExpected)
        val second = policy.beginStep("peer", "session", "CHANNEL_ACK", 8_000L)!!
        assertTrue(policy.isCurrent(second))
    }

    @Test fun perStepProgressNeverMovesTheAbsoluteSessionDeadline() {
        val policy = AcousticIdentityStageWatchdogPolicy()
        val session = policy.beginSession("peer", "session", 10_000L)
        policy.beginStep("peer", "session", "KEY_ACK", 20_000L)
        policy.completeStep("peer", "session", "KEY_ACK")
        policy.beginStep("peer", "session", "KEY_CONFIRM_ACK", 70_000L)
        assertFalse(policy.isSessionExpired(session, session.deadlineAtMs - 1L))
        assertTrue(policy.isSessionExpired(session, session.deadlineAtMs))
        assertEquals(250_000L, session.deadlineAtMs)
    }

    @Test fun absoluteDeadlineCoversAllFiveBoundedStepsAndRetryGaps() {
        assertEquals(195_000L, AcousticIdentityStageWatchdogPolicy.REQUIRED_MAX_EXCHANGE_MS)
        assertTrue(
            AcousticIdentityStageWatchdogPolicy.SESSION_TIMEOUT_MS >
                AcousticIdentityStageWatchdogPolicy.REQUIRED_MAX_EXCHANGE_MS
        )
    }

    @Test fun clearInvalidatesBothSessionAndStepTokens() {
        val policy = AcousticIdentityStageWatchdogPolicy()
        val session = policy.beginSession("peer", "session", 0L)
        val step = policy.beginStep("peer", "session", "KEY_OFFER", 0L)!!
        policy.clear()
        assertFalse(policy.isCurrent(step))
        assertFalse(policy.isSessionExpired(session, Long.MAX_VALUE))
        assertNull(policy.sessionDeadline())
    }
 
    @Test fun responseAtOrAfterStepDeadlineCannotCompleteTheStep() {
        val policy = AcousticIdentityStageWatchdogPolicy()
        policy.beginSession("peer", "session", 0L)
        val step = policy.beginStep("peer", "session", "CHANNEL_FINAL_ACK", 1_000L)!!
        val late = policy.acceptProgress("peer", "session", "CHANNEL_FINAL_ACK", step.deadlineAtMs)
        assertFalse(late.accepted)
        assertTrue(policy.isCurrent(step))
    }
}
