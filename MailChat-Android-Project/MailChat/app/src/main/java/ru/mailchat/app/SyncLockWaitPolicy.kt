package ru.mailchat.app

/** Bounds how long a sync request may wait for another sync operation. */
internal object SyncLockWaitPolicy {
    const val MAX_WAIT_MS = 30_000L
    const val LOG_INTERVAL_MS = 5_000L

    fun hasTimedOut(startedAt: Long, now: Long): Boolean =
        now - startedAt >= MAX_WAIT_MS

    fun shouldLog(lastLogAt: Long, now: Long): Boolean =
        now - lastLogAt >= LOG_INTERVAL_MS
}
