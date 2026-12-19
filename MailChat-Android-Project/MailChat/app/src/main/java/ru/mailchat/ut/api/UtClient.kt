package ru.mailchat.ut.api

import kotlinx.coroutines.flow.Flow

/**
 * Public boundary between MC and UT.
 *
 * MC submits opaque application envelopes and consumes opaque incoming envelopes.
 * Transport selection and provider-specific APIs remain inside UT.
 */
interface UtClient {
    suspend fun submit(transfer: OutboundTransfer): TransferId

    fun incomingTransfers(): Flow<IncomingTransfer>

    fun transferEvents(): Flow<TransferEvent>

    suspend fun cancel(transferId: TransferId): Boolean
}
