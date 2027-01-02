package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
    @Test
    fun fallbackGateAllowsOnlyOneClaimPerSession() {
        val gate = McP2PFallbackSessionGate()
        assertTrue(gate.claim("session-a"))
        assertFalse(gate.claim("session-a"))
        assertTrue(gate.claim("session-b"))
    }

    @Test
    fun concurrentFallbackCallbacksCanClaimSessionOnlyOnce() {
        val gate = McP2PFallbackSessionGate()
        val workers = 12
        val pool = Executors.newFixedThreadPool(workers)
        val ready = CountDownLatch(workers)
        val start = CountDownLatch(1)
        val results = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        repeat(workers) {
            pool.execute {
                ready.countDown()
                start.await()
                results += gate.claim("racing-session")
            }
        }
        ready.await()
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals(1, results.count { it })
    }
}
