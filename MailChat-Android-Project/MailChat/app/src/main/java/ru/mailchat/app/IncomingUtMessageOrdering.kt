package ru.mailchat.app

import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.yield

internal data class IncomingUtProcessingResult<T>(
    val imported: T,
    val acknowledged: Boolean
)

/**
 * Makes the user-visible message durable and publishes it before any potentially
 * slow P2P signalling. Signal processing overlaps transport finalization, but
 * the durable Inbox item is acknowledged only after both operations succeed.
 */
internal suspend fun <T> processIncomingUtMessageBeforeSignal(
    importAndPublish: () -> T,
    processSignal: suspend () -> Unit,
    finalize: suspend () -> Boolean,
    acknowledge: suspend () -> Unit
): IncomingUtProcessingResult<T> = supervisorScope {
    val imported = importAndPublish()
    val signalJob = async {
        // Give the main/UI dispatcher a chance to render the published message
        // before entering handshake and network-probe processing.
        yield()
        processSignal()
    }
    val finalized = finalize()
    signalJob.await()
    if (finalized) acknowledge()
    IncomingUtProcessingResult(imported = imported, acknowledged = finalized)
}
