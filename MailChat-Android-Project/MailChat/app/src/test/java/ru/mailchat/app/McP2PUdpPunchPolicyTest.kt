package ru.mailchat.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McP2PUdpPunchPolicyTest {
    @Test
    fun retriesContinueUntilResponseOrPunchWindowEnds() {
        assertTrue(McP2PUdpPunchPolicy.shouldRetry(false, 0L, 15_000L))
        assertTrue(McP2PUdpPunchPolicy.shouldRetry(false, 14_999L, 15_000L))
        assertFalse(McP2PUdpPunchPolicy.shouldRetry(false, 15_000L, 15_000L))
        assertFalse(McP2PUdpPunchPolicy.shouldRetry(false, 15_001L, 15_000L))
        assertFalse(McP2PUdpPunchPolicy.shouldRetry(true, 100L, 15_000L))
    }

    @Test
    fun initialPunchBurstUsesFasterRetryThenReturnsToSteadyInterval() {
        assertTrue(McP2PUdpPunchPolicy.retryIntervalMs(0L) == 100L)
        assertTrue(McP2PUdpPunchPolicy.retryIntervalMs(1_999L) == 100L)
        assertTrue(McP2PUdpPunchPolicy.retryIntervalMs(2_000L) == 200L)
        assertTrue(McP2PUdpPunchPolicy.retryIntervalMs(14_999L) == 200L)
    }

    @Test
    fun detectsUnchangedAndChangedStunMappings() {
        val original = McStunBinding.Mapping("198.51.100.10", 42000)
        assertTrue(McP2PUdpPunchPolicy.mappingUnchanged(original, original))
        assertFalse(McP2PUdpPunchPolicy.mappingUnchanged(original, McStunBinding.Mapping("198.51.100.10", 42001)))
        assertFalse(McP2PUdpPunchPolicy.mappingUnchanged(original, McStunBinding.Mapping("198.51.100.11", 42000)))
        assertFalse(McP2PUdpPunchPolicy.mappingUnchanged(original, null))
        assertFalse(McP2PUdpPunchPolicy.mappingUnchanged(null, null))
    }

    @Test
    fun verifiedCandidateCancelsOtherTransportAttempts() {
        assertTrue(McP2PTransportSelectionPolicy.shouldCancelRemaining(true))
        assertFalse(McP2PTransportSelectionPolicy.shouldCancelRemaining(false))
    }

    @Test
    fun punchAndKeepaliveIntervalsAreBoundedForMobileNatRefresh() {
        assertTrue(McP2PUdpPunchPolicy.RETRY_INTERVAL_MS in 100L..500L)
        assertTrue(McP2PUdpPunchPolicy.PUNCH_WINDOW_MS in 10_000L..20_000L)
        assertTrue(McP2PUdpPunchPolicy.STUN_KEEPALIVE_INTERVAL_MS in 5_000L..30_000L)
    }
}
