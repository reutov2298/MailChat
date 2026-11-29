package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncLockLeasePolicyTest {
    @Test
    fun activeLeaseBlocksAnotherOperation() {
        assertFalse(SyncLockLeasePolicy.canAcquire("owner-a", 20_000L, 10_000L))
    }

    @Test
    fun expiredLeaseCanBeReclaimed() {
        assertTrue(SyncLockLeasePolicy.canAcquire("owner-a", 10_000L, 10_000L))
        assertTrue(SyncLockLeasePolicy.canAcquire("owner-a", 9_999L, 10_000L))
    }

    @Test
    fun ownerlessLegacyLockCanBeMigrated() {
        assertTrue(SyncLockLeasePolicy.canAcquire(null, 99_000L, 10_000L))
        assertTrue(SyncLockLeasePolicy.canAcquire("", 99_000L, 10_000L))
    }

    @Test
    fun onlyCurrentOwnerCanRenewLease() {
        assertTrue(SyncLockLeasePolicy.canRenew("owner-a", "owner-a", 20_000L, 10_000L))
        assertFalse(SyncLockLeasePolicy.canRenew("owner-a", "owner-b", 20_000L, 10_000L))
        assertFalse(SyncLockLeasePolicy.canRenew("owner-a", "owner-a", 10_000L, 10_000L))
    }

    @Test
    fun staleOwnerCannotReleaseSuccessorsLease() {
        assertTrue(SyncLockLeasePolicy.canRelease("owner-a", "owner-a"))
        assertFalse(SyncLockLeasePolicy.canRelease("owner-b", "owner-a"))
        assertFalse(SyncLockLeasePolicy.canRelease(null, "owner-a"))
    }

    @Test
    fun leaseHasTwoMinuteDuration() {
        assertEquals(130_000L, SyncLockLeasePolicy.leaseUntil(10_000L))
    }
}
