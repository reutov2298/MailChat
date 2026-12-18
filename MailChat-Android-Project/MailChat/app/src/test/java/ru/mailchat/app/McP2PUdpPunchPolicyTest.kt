package ru.mailchat.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McP2PUdpPunchPolicyTest {
    @Test
    fun retriesContinueUntilResponseOrPunchWindowEnds() {
        assertTrue(McP2PUdpPunchPolicy.shouldRetry(false, 0L, 90_000L))
        assertTrue(McP2PUdpPunchPolicy.shouldRetry(false, 89_999L, 90_000L))
        assertFalse(McP2PUdpPunchPolicy.shouldRetry(false, 90_000L, 90_000L))
        assertFalse(McP2PUdpPunchPolicy.shouldRetry(false, 90_001L, 90_000L))
        assertFalse(McP2PUdpPunchPolicy.shouldRetry(true, 100L, 90_000L))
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
        assertTrue(McP2PUdpPunchPolicy.PUNCH_WINDOW_MS in 60_000L..120_000L)
        assertTrue(McP2PUdpPunchPolicy.STUN_KEEPALIVE_INTERVAL_MS in 5_000L..30_000L)
    }
}
