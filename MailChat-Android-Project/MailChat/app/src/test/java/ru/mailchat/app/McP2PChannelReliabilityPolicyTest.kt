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
    fun existingListenerIsRetainedWhenDefaultNetworkChangesButBoundNetworkIsNotLost() {
        assertTrue(McP2PListenerLifecyclePolicy.shouldReuseExistingListener(
            hasCandidates = true, boundNetworkLost = false
        ))
        assertFalse(McP2PListenerLifecyclePolicy.shouldReuseExistingListener(
            hasCandidates = false, boundNetworkLost = false
        ))
    }

    @Test
    fun actualBoundNetworkLossInvalidatesListenerRegardlessOfActiveSessionCount() {
        assertTrue(McP2PListenerLifecyclePolicy.matchesBoundNetwork(101L, 101L))
        assertFalse(McP2PListenerLifecyclePolicy.matchesBoundNetwork(202L, 101L))
        assertFalse(McP2PListenerLifecyclePolicy.matchesBoundNetwork(null, 101L))
        assertFalse(McP2PListenerLifecyclePolicy.shouldReuseExistingListener(
            hasCandidates = true, boundNetworkLost = true
        ))
    }
}
