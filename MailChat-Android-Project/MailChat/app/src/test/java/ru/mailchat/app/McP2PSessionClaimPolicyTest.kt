package ru.mailchat.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McP2PSessionClaimPolicyTest {
    @Test
    fun newAndFailedSessionsCanBeClaimed() {
        assertTrue(McP2PSessionClaimPolicy.shouldClaim(null, 0L, 10_000L))
        assertTrue(McP2PSessionClaimPolicy.shouldClaim("FAILED", 9_000L, 10_000L))
    }

    @Test
    fun activeClaimCannotBeStolenBeforeLeaseExpires() {
        assertFalse(
            McP2PSessionClaimPolicy.shouldClaim(
                "IN_PROGRESS",
                10_000L,
                10_000L + McP2PSessionClaimPolicy.IN_PROGRESS_LEASE_MS - 1L
            )
        )
    }

    @Test
    fun abandonedClaimCanBeRecoveredAfterLeaseExpires() {
        assertTrue(
            McP2PSessionClaimPolicy.shouldClaim(
                "IN_PROGRESS",
                10_000L,
                10_000L + McP2PSessionClaimPolicy.IN_PROGRESS_LEASE_MS + 1L
            )
        )
    }

    @Test
    fun completedSessionCannotBeClaimedAgain() {
        assertFalse(McP2PSessionClaimPolicy.shouldClaim("DONE", 10_000L, Long.MAX_VALUE))
    }

    @Test
    fun activeRequestLeaseCoversMaximumValidRequestAge() {
        assertTrue(McP2PSessionClaimPolicy.IN_PROGRESS_LEASE_MS >= 300_000L)
    }
    @Test
    fun simultaneousInitiationHasOneDeterministicWinner() {
        assertTrue(McP2PSessionCollisionPolicy.shouldKeepLocalInitiator("a@example.com", "b@example.com"))
        assertFalse(McP2PSessionCollisionPolicy.shouldKeepLocalInitiator("b@example.com", "a@example.com"))
    }

    @Test
    fun collisionPolicyNormalizesAddressesAndRejectsBlankIdentity() {
        assertTrue(McP2PSessionCollisionPolicy.shouldKeepLocalInitiator(" A@EXAMPLE.COM ", "b@example.com"))
        assertFalse(McP2PSessionCollisionPolicy.shouldKeepLocalInitiator("", "b@example.com"))
    }

}
