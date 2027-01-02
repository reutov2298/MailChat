package ru.mailchat.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McP2PConditionalFallbackPolicyTest {
    @Test
    fun deliveredUdpCandidateSignalWaitsForReversePunchWindow() {
        assertTrue(
            McP2PConditionalFallbackPolicy.shouldWaitForReverseProbe(
                candidateSignalAcknowledged = true,
                directChannelAuthenticated = false,
                punchWindowElapsed = false
            )
        )
        assertFalse(
            McP2PConditionalFallbackPolicy.shouldSendFallback(
                directChannelAuthenticated = false
            ).not()
        )
    }

    @Test
    fun noUdpSignalOrExpiredWindowAllowsFallbackWhenNotConnected() {
        assertFalse(
            McP2PConditionalFallbackPolicy.shouldWaitForReverseProbe(
                candidateSignalAcknowledged = false,
                directChannelAuthenticated = false,
                punchWindowElapsed = false
            )
        )
        assertTrue(McP2PConditionalFallbackPolicy.shouldSendFallback(false))
        assertFalse(
            McP2PConditionalFallbackPolicy.shouldWaitForReverseProbe(
                candidateSignalAcknowledged = true,
                directChannelAuthenticated = false,
                punchWindowElapsed = true
            )
        )
    }

    @Test
    fun authenticatedDirectChannelSuppressesAndIgnoresFallback() {
        assertFalse(
            McP2PConditionalFallbackPolicy.shouldWaitForReverseProbe(
                candidateSignalAcknowledged = true,
                directChannelAuthenticated = true,
                punchWindowElapsed = false
            )
        )
        assertFalse(McP2PConditionalFallbackPolicy.shouldSendFallback(true))
        assertTrue(McP2PConditionalFallbackPolicy.shouldIgnoreLateFallback(true))
    }
}
