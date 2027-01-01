package ru.mailchat.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McP2PChannelReliabilityPolicyTest {
    @Test
    fun oneOrTwoMissedDataFramesDoNotDestroyAuthenticatedChannel() {
        assertTrue(McP2PChannelReliabilityPolicy.shouldRetainAfterFailure("text", 1))
        assertTrue(McP2PChannelReliabilityPolicy.shouldRetainAfterFailure("text", 2))
        assertFalse(McP2PChannelReliabilityPolicy.shouldRetainAfterFailure("text", 3))
    }

    @Test
    fun heartbeatLossNeverImmediatelyDestroysAuthenticatedChannel() {
        assertTrue(McP2PChannelReliabilityPolicy.shouldRetainAfterFailure("heartbeat", 1))
        assertTrue(McP2PChannelReliabilityPolicy.shouldRetainAfterFailure("heartbeat", 3))
        assertTrue(McP2PChannelReliabilityPolicy.shouldRetainAfterFailure("heartbeat", 10))
    }

    @Test
    fun networkRebindWaitsUntilAllAuthenticatedSessionsAreReleased() {
        assertTrue(McP2PListenerLifecyclePolicy.shouldDeferNetworkRebind(1))
        assertTrue(McP2PListenerLifecyclePolicy.shouldDeferNetworkRebind(2))
        assertFalse(McP2PListenerLifecyclePolicy.shouldDeferNetworkRebind(0))
    }
}
