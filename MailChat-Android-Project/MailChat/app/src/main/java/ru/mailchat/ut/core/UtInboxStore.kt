package ru.mailchat.ut.core

import ru.mailchat.ut.api.IncomingTransfer
import ru.mailchat.ut.api.TransferId

enum class InboxPersistResult { INSERTED, ALREADY_EXISTS }

interface UtInboxStore {
    /** Idempotent by (senderNodeId, transferId); conflicting payloads must be rejected. */
    fun persist(transfer: IncomingTransfer): InboxPersistResult
    fun get(senderNodeId: String, transferId: TransferId): IncomingTransfer?
    fun listPending(limit: Int = 100): List<IncomingTransfer>
    fun markDelivered(senderNodeId: String, transferId: TransferId): Boolean
    fun countPending(): Int
}
