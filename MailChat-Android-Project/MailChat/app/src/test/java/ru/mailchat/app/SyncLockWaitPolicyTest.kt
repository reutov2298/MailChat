package ru.mailchat.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncLockWaitPolicyTest {
    @Test
    fun lockWaitTimesOutAtThirtySeconds() {
        assertFalse(SyncLockWaitPolicy.hasTimedOut(1_000L, 30_999L))
        assertTrue(SyncLockWaitPolicy.hasTimedOut(1_000L, 31_000L))
    }

    @Test
    fun lockWaitDiagnosticIsRateLimitedToFiveSeconds() {
        assertFalse(SyncLockWaitPolicy.shouldLog(1_000L, 5_999L))
        assertTrue(SyncLockWaitPolicy.shouldLog(1_000L, 6_000L))
    }
}
