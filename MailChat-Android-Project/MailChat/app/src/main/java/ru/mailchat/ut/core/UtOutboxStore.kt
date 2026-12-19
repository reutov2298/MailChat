package ru.mailchat.ut.core

import ru.mailchat.ut.api.StoredTransfer
import ru.mailchat.ut.api.TransferId

enum class EnqueueResult {
    INSERTED,
    ALREADY_EXISTS
}

/**
 * Durable storage boundary for outgoing UT transfers.
 * Implementations must make enqueue idempotent by transferId.
 */
interface UtOutboxStore {
    fun enqueue(transfer: StoredTransfer): EnqueueResult

    fun get(transferId: TransferId): StoredTransfer?

    fun update(transfer: StoredTransfer): Boolean

    fun listPending(limit: Int = 100): List<StoredTransfer>

    fun count(): Int

    fun delete(transferId: TransferId): Boolean
}
