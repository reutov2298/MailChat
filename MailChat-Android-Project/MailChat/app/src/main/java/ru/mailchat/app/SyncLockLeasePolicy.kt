package ru.mailchat.app

/**
 * Lease policy for the foreground full sync and WorkManager notification probe.
 * Both execute in the app's single process and share the same SharedPreferences lock.
 */
internal object SyncLockLeasePolicy {
    const val LEASE_DURATION_MS = 120_000L
    const val HEARTBEAT_INTERVAL_MS = 30_000L

    fun canAcquire(currentOwner: String?, leaseUntil: Long, now: Long): Boolean =
        currentOwner.isNullOrBlank() || leaseUntil <= now

    fun canRenew(currentOwner: String?, requestedOwner: String, leaseUntil: Long, now: Long): Boolean =
        currentOwner == requestedOwner && requestedOwner.isNotBlank() && leaseUntil > now

    fun canRelease(currentOwner: String?, requestedOwner: String): Boolean =
        currentOwner == requestedOwner && requestedOwner.isNotBlank()

    fun leaseUntil(now: Long): Long = now + LEASE_DURATION_MS
}
