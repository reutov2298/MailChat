package ru.mailchat.ut.core

import ru.mailchat.ut.api.TransferId

/**
 * Durable scheduling boundary. Runtime remains independent from WorkManager,
 * while Android composition supplies the persistent scheduler.
 */
interface UtDispatchScheduler {
    fun enqueue(transferId: TransferId, delayMs: Long, replaceExisting: Boolean = true)
    fun cancel(transferId: TransferId)
}

object NoOpUtDispatchScheduler : UtDispatchScheduler {
    override fun enqueue(transferId: TransferId, delayMs: Long, replaceExisting: Boolean) = Unit
    override fun cancel(transferId: TransferId) = Unit
}
