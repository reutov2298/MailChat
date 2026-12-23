package ru.mailchat.ut.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.AdapterEvent
import ru.mailchat.ut.api.AdapterSendResult
import ru.mailchat.ut.api.DeliveryPolicy
import ru.mailchat.ut.api.StoredTransfer
import ru.mailchat.ut.api.TransferEvent
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.TransferState
import ru.mailchat.ut.api.TransportError
import ru.mailchat.ut.api.TransportErrorCode
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.api.isTerminal
import java.util.concurrent.ConcurrentHashMap

sealed interface DispatchOutcome {
    data class WaitingForAcknowledgement(
        val transferId: TransferId,
        val acceptedAdapterIds: List<String>
    ) : DispatchOutcome

    data class RetryScheduled(
        val transferId: TransferId,
        val retryAtMs: Long,
        val error: TransportError
    ) : DispatchOutcome

    data class Failed(
        val transferId: TransferId,
        val error: TransportError
    ) : DispatchOutcome

    data class Completed(val transferId: TransferId) : DispatchOutcome
    data class Skipped(val transferId: TransferId, val reason: String) : DispatchOutcome
}

/**
 * Owns the durable outbound transfer lifecycle and performs adapter dispatch.
 *
 * Outbound payloads are fragmented to each selected adapter's frame limit.
 * A transfer is considered adapter-accepted only after every fragment is accepted;
 * the peer receipt is transfer-level and is emitted after complete Inbox commit.
 * No Gmail/P2P adapter is registered by this class itself.
 */
class TransferCoordinator(
    private val outbox: UtOutboxStore,
    private val registry: UtAdapterRegistry,
    private val routePlanner: RoutePlanner,
    private val localNodeId: String,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val maxAttempts: Int = 6,
    private val retryBaseDelayMs: Long = 1_000L,
    private val retryMaxDelayMs: Long = 60_000L,
    private val acknowledgementTimeoutMs: Long = 15_000L,
    private val fragmenter: FrameFragmenter = FrameFragmenter(),
    /** Adapter-specific total send-attempt limits; unspecified adapters use maxAttempts. */
    private val maxAttemptsByAdapter: Map<String, Int> = emptyMap()
) {
    companion object {
    private const val PROTOCOL_VERSION = 1
        private const val MAX_REDUNDANT_ADAPTERS = 16
    }

    private val transferLocks = ConcurrentHashMap<TransferId, Mutex>()
    private val eventFlow = MutableSharedFlow<TransferEvent>(replay = 32, extraBufferCapacity = 64)
    private val adapterCollectors = ConcurrentHashMap<String, Job>()

    init {
        require(localNodeId.isNotBlank() && localNodeId.length <= 256)
        require(maxAttempts > 0)
        require(retryBaseDelayMs > 0L)
        require(retryMaxDelayMs >= retryBaseDelayMs)
        require(acknowledgementTimeoutMs > 0L)
        require(maxAttemptsByAdapter.all { (adapterId, attempts) ->
            adapterId.isNotBlank() && attempts > 0
        })
    }

    private fun maxAttemptsFor(record: StoredTransfer): Int {
        val adapterId = record.selectedAdapterId ?: record.acceptedAdapterIds.lastOrNull()
        return adapterId?.let(maxAttemptsByAdapter::get) ?: maxAttempts
    }

    fun events(): Flow<TransferEvent> = eventFlow

    /** Durable snapshot for MC-level status reconciliation after process restart. */
    fun transferSnapshot(transferId: TransferId): StoredTransfer? = outbox.get(transferId)

    /**
     * Starts adapter receipt observers. Call once from the UT application scope
     * after the static adapter registry has been populated.
     */
    fun start(scope: CoroutineScope, collectAdapterEvents: Boolean = true) {
        if (!collectAdapterEvents) return
        registry.all().forEach { adapter ->
            val adapterId = adapter.descriptor.adapterId
            adapterCollectors.computeIfAbsent(adapterId) {
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        adapter.observeEvents().collect { event ->
                            if (event is AdapterEvent.ReceiptObserved) {
                                handleReceipt(adapterId, event.frameId, event.level)
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Adapter event-stream failure is isolated. The transfer
                        // remains durable and may be resumed by dispatchPending().
                    }
                }
            }
        }
    }

    fun stop() {
        adapterCollectors.values.forEach(Job::cancel)
        adapterCollectors.clear()
    }

    /** Durable queue snapshot used by WorkManager to restore per-transfer dispatch work. */
    suspend fun pendingTransfers(limit: Int = 10_000): List<StoredTransfer> =
        withContext(Dispatchers.IO) { outbox.listPending(limit) }

    /** Returns the delay until a pending transfer should next be dispatched. */
    suspend fun nextDispatchDelayMs(transferId: TransferId): Long? = withContext(Dispatchers.IO) {
        val record = outbox.get(transferId) ?: return@withContext null
        if (record.state.isTerminal()) return@withContext null
        when (record.state) {
            TransferState.QUEUED, TransferState.DISPATCHING -> 0L
            TransferState.RETRY_WAIT, TransferState.WAITING_FOR_ACK ->
                ((record.nextAttemptAtMs ?: nowMs()) - nowMs()).coerceAtLeast(0L)
            else -> null
        }
    }

    suspend fun dispatchPending(limit: Int = 100): List<DispatchOutcome> =
        withContext(Dispatchers.IO) {
            require(limit >= 0)
            if (limit == 0) return@withContext emptyList()
            val now = nowMs()
            outbox.listPending(limit)
                .filter { record ->
                    record.request.expiresAtMs <= now ||
                        record.state == TransferState.QUEUED ||
                        record.state == TransferState.DISPATCHING ||
                        ((record.state == TransferState.RETRY_WAIT ||
                            record.state == TransferState.WAITING_FOR_ACK) &&
                            (record.nextAttemptAtMs == null || record.nextAttemptAtMs <= now))
                }
                .map { dispatch(it.request.transferId) }
        }

    suspend fun dispatch(transferId: TransferId): DispatchOutcome =
        withContext(Dispatchers.IO) {
            lockFor(transferId).withLock {
            var record = outbox.get(transferId)
                ?: return@withLock DispatchOutcome.Skipped(transferId, "Transfer not found")

            if (record.state.isTerminal()) {
                return@withLock DispatchOutcome.Skipped(transferId, "Transfer is terminal")
            }
            val now = nowMs()
            if (record.state == TransferState.WAITING_FOR_ACK &&
                (record.nextAttemptAtMs == null || record.nextAttemptAtMs > now)
            ) {
                return@withLock DispatchOutcome.Skipped(transferId, "Transfer is waiting for peer acknowledgement")
            }
            if (record.request.expiresAtMs <= now) {
                record = persistState(record, TransferState.EXPIRED, now, "Transfer TTL expired")
                return@withLock DispatchOutcome.Failed(
                    transferId,
                    TransportError(TransportErrorCode.EXPIRED, "Transfer TTL expired")
                )
            }
            if (record.nextAttemptAtMs != null && record.nextAttemptAtMs > now) {
                return@withLock DispatchOutcome.RetryScheduled(
                    transferId,
                    record.nextAttemptAtMs,
                    record.lastError ?: TransportError(
                        TransportErrorCode.TEMPORARY,
                        "Retry is not due yet"
                    )
                )
            }
            val attemptLimit = maxAttemptsFor(record)
            if (record.attemptCount >= attemptLimit) {
                val error = record.lastError ?: TransportError(
                    TransportErrorCode.TEMPORARY,
                    "Maximum UT attempts reached"
                )
                if (record.selectedAdapterId?.let(maxAttemptsByAdapter::containsKey) == true) {
                    val failed = record.copy(
                        state = TransferState.FAILED,
                        updatedAtMs = now,
                        nextAttemptAtMs = null,
                        lastError = TransportError(
                            TransportErrorCode.TEMPORARY,
                            "Peer receipt was not received after $attemptLimit attempts"
                        )
                    )
                    check(outbox.update(failed)) { "UT Outbox transfer disappeared after final adapter acknowledgement timeout" }
                    emitState(failed, "No peer receipt after $attemptLimit total attempts")
                    return@withLock DispatchOutcome.Failed(transferId, failed.lastError!!)
                }
                if (record.acceptedAdapterIds.isNotEmpty()) {
                    val retryAt = minOf(record.request.expiresAtMs, now + acknowledgementTimeoutMs)
                    if (retryAt <= now) {
                        record = persistState(record, TransferState.EXPIRED, now, "Transfer TTL expired", error)
                        return@withLock DispatchOutcome.Failed(
                            transferId,
                            TransportError(TransportErrorCode.EXPIRED, "Transfer TTL expired")
                        )
                    }
                    val waiting = record.copy(
                        state = TransferState.WAITING_FOR_ACK,
                        updatedAtMs = now,
                        nextAttemptAtMs = retryAt,
                        lastError = error
                    )
                    check(outbox.update(waiting)) { "UT Outbox transfer disappeared while awaiting final receipt" }
                    emitState(waiting, "Maximum send attempts reached; awaiting delayed peer receipt")
                    return@withLock DispatchOutcome.WaitingForAcknowledgement(
                        transferId,
                        waiting.acceptedAdapterIds
                    )
                }
                record = persistState(record, TransferState.FAILED, now, error.message, error)
                return@withLock DispatchOutcome.Failed(transferId, error)
            }

            // Preserve accepted routes even when the process crashed during a retry
            // and the durable state was left as DISPATCHING.
            val previouslyAcceptedAdapterIds = record.acceptedAdapterIds
            record = persistState(record, TransferState.DISPATCHING, now, "Planning transport route")
                .copy(nextAttemptAtMs = null, acceptedAdapterIds = previouslyAcceptedAdapterIds)
                .also { check(outbox.update(it)) { "UT Outbox transfer disappeared during dispatch" } }

            val routePlan = try {
                val excludedAdapterIds = if (
                    previouslyAcceptedAdapterIds.isNotEmpty() &&
                    record.request.policy != DeliveryPolicy.SINGLE
                ) {
                    previouslyAcceptedAdapterIds.toSet()
                } else {
                    emptySet()
                }
                val alternativePlan = routePlanner.plan(
                    record.request,
                    excludedAdapterIds = excludedAdapterIds
                )
                // Prefer a new adapter after an ACK timeout. If every other
                // route is unavailable, retry the previously accepted path
                // with the same frameId so a late ACK can still complete it.
                if (alternativePlan.isEmpty && excludedAdapterIds.isNotEmpty()) {
                    routePlanner.plan(record.request)
                } else {
                    alternativePlan
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val transportError = TransportError(
                    TransportErrorCode.INTERNAL,
                    "Route planning failed: ${error.javaClass.simpleName}"
                )
                return@withLock scheduleFailure(record, transportError)
            }

            if (routePlan.isEmpty) {
                val selectedError = routePlan.rejections.firstOrNull()?.error
                    ?: TransportError(
                        TransportErrorCode.TARGET_UNREACHABLE,
                        "No route is currently available"
                    )
                return@withLock scheduleFailure(record, selectedError)
            }

            val candidates = when (record.request.policy) {
                DeliveryPolicy.AUTO,
                DeliveryPolicy.SINGLE -> routePlan.candidates.take(1)
                DeliveryPolicy.FAILOVER -> routePlan.candidates
                DeliveryPolicy.REDUNDANT -> routePlan.candidates
                    .distinctBy { it.adapter.descriptor.adapterId }
                    .take(MAX_REDUNDANT_ADAPTERS)
            }

            var latestError: TransportError? = null
            val acceptedAdapterIds = linkedSetOf<String>().apply {
                addAll(previouslyAcceptedAdapterIds)
            }

            for (candidate in candidates) {
                if (record.request.expiresAtMs <= nowMs()) break
                val adapter = candidate.adapter
                val adapterId = adapter.descriptor.adapterId
                val candidateAttemptLimit = maxAttemptsByAdapter[adapterId] ?: maxAttempts
                if (record.attemptCount >= candidateAttemptLimit) break
                val frames = try {
                    fragmenter.fragment(
                        record.request,
                        localNodeId,
                        adapter.descriptor.capabilities.maxFrameBytes
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    latestError = TransportError(
                        TransportErrorCode.TOO_LARGE,
                        "UT fragmentation failed: ${error.message ?: error.javaClass.simpleName}"
                    )
                    record = record.copy(updatedAtMs = nowMs(), lastError = latestError)
                    check(outbox.update(record)) { "UT Outbox transfer disappeared after fragmentation rejection" }
                    when (record.request.policy) {
                        DeliveryPolicy.FAILOVER, DeliveryPolicy.REDUNDANT -> continue
                        else -> break
                    }
                }

                // One attempt is one complete adapter transfer, not one fragment.
                record = record.copy(
                    attemptCount = record.attemptCount + 1,
                    updatedAtMs = nowMs(),
                    selectedAdapterId = adapterId
                )
                check(outbox.update(record)) { "UT Outbox transfer disappeared before adapter send" }

                var adapterAcceptedAllFrames = true
                for (frame in frames) {
                    if (record.request.expiresAtMs <= nowMs()) {
                        adapterAcceptedAllFrames = false
                        latestError = TransportError(
                            TransportErrorCode.EXPIRED,
                            "Transfer expired while sending fragments"
                        )
                        break
                    }
                    val result = try {
                        adapter.send(candidate.endpoint, frame)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        AdapterSendResult.Rejected(
                            TransportError(
                                TransportErrorCode.TEMPORARY,
                                "Adapter send failed: ${error.javaClass.simpleName}"
                            )
                        )
                    }
                    if (result is AdapterSendResult.Rejected) {
                        if (result.error.code == TransportErrorCode.AMBIGUOUS) {
                            // The provider may have accepted the send even though its response
                            // was lost. Stop route fallback/retry to avoid a duplicate delivery.
                            record = record.copy(updatedAtMs = nowMs(), lastError = result.error)
                            check(outbox.update(record)) { "UT Outbox transfer disappeared after ambiguous adapter result" }
                            return@withLock scheduleFailure(record, result.error)
                        }
                        latestError = result.error
                        adapterAcceptedAllFrames = false
                        break
                    }
                }

                if (adapterAcceptedAllFrames) {
                    acceptedAdapterIds += adapterId
                    val acknowledgementLevel = adapter.descriptor.capabilities.acknowledgementLevel
                    if (acknowledgementLevel == AdapterAcknowledgementLevel.SERVICE_ACCEPTED) {
                        // A provider acceptance (for example Gmail messages.send) is the
                        // strongest guarantee this adapter can provide. Do not wait for a
                        // fictional peer receipt and do not retry an already accepted email.
                        record = record.copy(
                            state = TransferState.COMPLETED,
                            updatedAtMs = nowMs(),
                            selectedAdapterId = adapterId,
                            acceptedAdapterIds = acceptedAdapterIds.toList(),
                            lastError = null,
                            nextAttemptAtMs = null
                        )
                        check(outbox.update(record)) { "UT Outbox transfer disappeared after service acceptance" }
                        emitState(record, "Transfer accepted by provider service")
                        break
                    } else {
                        record = record.copy(
                            state = TransferState.WAITING_FOR_ACK,
                            updatedAtMs = nowMs(),
                            selectedAdapterId = acceptedAdapterIds.first(),
                            acceptedAdapterIds = acceptedAdapterIds.toList(),
                            lastError = null,
                            nextAttemptAtMs = minOf(
                                record.request.expiresAtMs,
                                nowMs() + acknowledgementTimeoutMs
                            )
                        )
                        check(outbox.update(record)) { "UT Outbox transfer disappeared after adapter acceptance" }
                        emitState(record, "All ${frames.size} frame(s) accepted by adapter; waiting for peer receipt")
                        when (record.request.policy) {
                            DeliveryPolicy.REDUNDANT -> continue
                            else -> break
                        }
                    }
                } else {
                    val error = latestError ?: TransportError(
                        TransportErrorCode.TEMPORARY,
                        "Adapter did not accept every UT fragment"
                    )
                    record = record.copy(updatedAtMs = nowMs(), lastError = error)
                    check(outbox.update(record)) { "UT Outbox transfer disappeared after adapter rejection" }
                    when (record.request.policy) {
                        DeliveryPolicy.FAILOVER, DeliveryPolicy.REDUNDANT -> continue
                        else -> break
                    }
                }
            }

            if (record.state == TransferState.COMPLETED) {
                DispatchOutcome.Completed(transferId)
            } else if (acceptedAdapterIds.isNotEmpty()) {
                if (record.state != TransferState.WAITING_FOR_ACK || record.nextAttemptAtMs == null) {
                    record = record.copy(
                        state = TransferState.WAITING_FOR_ACK,
                        updatedAtMs = nowMs(),
                        selectedAdapterId = acceptedAdapterIds.first(),
                        acceptedAdapterIds = acceptedAdapterIds.toList(),
                        nextAttemptAtMs = minOf(
                            record.request.expiresAtMs,
                            nowMs() + acknowledgementTimeoutMs
                        )
                    )
                    check(outbox.update(record)) {
                        "UT Outbox transfer disappeared while preserving an accepted route"
                    }
                    emitState(record, "A previously accepted path may still deliver; waiting for its peer receipt")
                }
                DispatchOutcome.WaitingForAcknowledgement(
                    transferId,
                    acceptedAdapterIds.toList()
                )
            } else {
                val error = latestError
                    ?: routePlan.rejections.firstOrNull()?.error
                    ?: TransportError(
                        TransportErrorCode.TARGET_UNREACHABLE,
                        "No adapter accepted the transfer"
                    )
                scheduleFailure(record, error)
            }
            }
        }

    suspend fun cancel(transferId: TransferId): Boolean =
        withContext(Dispatchers.IO) {
            // dispatch() holds this transfer lock while waiting for adapter.send().
            // Interrupt the adapter first, otherwise cancellation deadlocks behind TX.
            val snapshot = outbox.get(transferId) ?: return@withContext false
            if (snapshot.state.isTerminal()) return@withContext false
            val frameId = frameIdFor(transferId)
            val adapterIds = (snapshot.acceptedAdapterIds + listOfNotNull(snapshot.selectedAdapterId)).distinct()
            adapterIds.forEach { adapterId ->
                try {
                    registry.get(adapterId)?.cancel(frameId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Adapter cancellation is best-effort; durable state is still cancelled below.
                }
            }
            lockFor(transferId).withLock {
                val record = outbox.get(transferId) ?: return@withLock false
                if (record.state.isTerminal()) return@withLock record.state == TransferState.CANCELLED
                val updated = record.copy(
                    state = TransferState.CANCELLED,
                    updatedAtMs = nowMs(),
                    nextAttemptAtMs = null
                )
                if (!outbox.update(updated)) return@withLock false
                emitState(updated, "Cancelled")
                true
            }
        }

    /**
     * Also public for deterministic tests and adapters whose event streams
     * deliver receipts through a shared UT event bus.
     */
    suspend fun handleReceipt(
        adapterId: String,
        frameId: String,
        level: AdapterAcknowledgementLevel
    ): Boolean = withContext(Dispatchers.IO) {
        val transferId = transferIdFromFrameId(frameId) ?: return@withContext false
        lockFor(transferId).withLock {
            val record = outbox.get(transferId) ?: return@withLock false
            if (record.state != TransferState.WAITING_FOR_ACK) return@withLock false
            if (adapterId !in record.acceptedAdapterIds) return@withLock false
            if (level != AdapterAcknowledgementLevel.PEER_UT_RECEIVED) return@withLock false

            val completed = record.copy(
                state = TransferState.COMPLETED,
                selectedAdapterId = adapterId,
                updatedAtMs = nowMs(),
                nextAttemptAtMs = null,
                lastError = null
            )
            if (!outbox.update(completed)) return@withLock false
            emitState(completed, "Peer UT durably acknowledged the transfer")
            true
        }
    }

    private suspend fun scheduleFailure(
        record: StoredTransfer,
        error: TransportError
    ): DispatchOutcome {
        val transferId = record.request.transferId
        if (record.acceptedAdapterIds.isNotEmpty()) {
            val retryAt = minOf(record.request.expiresAtMs, nowMs() + acknowledgementTimeoutMs)
            if (retryAt <= nowMs()) {
                val expired = record.copy(
                    state = TransferState.EXPIRED,
                    updatedAtMs = nowMs(),
                    nextAttemptAtMs = null,
                    lastError = error
                )
                outbox.update(expired)
                emitState(expired, "Transfer expired while waiting for a delayed peer receipt")
                return DispatchOutcome.Failed(
                    transferId,
                    TransportError(TransportErrorCode.EXPIRED, "Transfer expired while waiting for peer receipt")
                )
            }
            val waiting = record.copy(
                state = TransferState.WAITING_FOR_ACK,
                updatedAtMs = nowMs(),
                nextAttemptAtMs = retryAt,
                lastError = error
            )
            outbox.update(waiting)
            emitState(waiting, "A previously accepted path may still deliver; waiting for its peer receipt")
            return DispatchOutcome.WaitingForAcknowledgement(
                transferId,
                waiting.acceptedAdapterIds
            )
        }

        if (!isRetryable(error.code) || record.attemptCount >= maxAttemptsFor(record)) {
            val failed = record.copy(
                state = TransferState.FAILED,
                updatedAtMs = nowMs(),
                nextAttemptAtMs = null,
                lastError = error
            )
            outbox.update(failed)
            emitState(failed, error.message)
            return DispatchOutcome.Failed(transferId, error)
        }

        val delayMs = retryDelay(record.attemptCount, error.retryAfterMs)
        val retryAt = minOf(record.request.expiresAtMs, nowMs() + delayMs)
        if (retryAt >= record.request.expiresAtMs) {
            val expired = record.copy(
                state = TransferState.EXPIRED,
                updatedAtMs = nowMs(),
                nextAttemptAtMs = null,
                lastError = error
            )
            outbox.update(expired)
            emitState(expired, "Transfer expires before the next retry")
            return DispatchOutcome.Failed(
                transferId,
                TransportError(TransportErrorCode.EXPIRED, "Transfer expires before the next retry")
            )
        }

        val retry = record.copy(
            state = TransferState.RETRY_WAIT,
            updatedAtMs = nowMs(),
            nextAttemptAtMs = retryAt,
            lastError = error,
            acceptedAdapterIds = emptyList()
        )
        outbox.update(retry)
        emitState(retry, "Retry scheduled for $retryAt")
        return DispatchOutcome.RetryScheduled(transferId, retryAt, error)
    }

    private suspend fun persistState(
        current: StoredTransfer,
        state: TransferState,
        timestampMs: Long,
        detail: String,
        error: TransportError? = current.lastError
    ): StoredTransfer {
        val updated = current.copy(
            state = state,
            updatedAtMs = timestampMs,
            lastError = error,
            nextAttemptAtMs = if (state == TransferState.RETRY_WAIT) current.nextAttemptAtMs else null
        )
        check(outbox.update(updated)) { "UT Outbox transfer disappeared during dispatch" }
        emitState(updated, detail)
        return updated
    }

    private suspend fun emitState(record: StoredTransfer, detail: String) {
        eventFlow.emit(
            TransferEvent.StateChanged(
                transferId = record.request.transferId,
                state = record.state,
                timestampMs = record.updatedAtMs,
                detail = detail,
                adapterId = record.selectedAdapterId ?: record.acceptedAdapterIds.firstOrNull()
            )
        )
    }

    private fun retryDelay(attemptCount: Int, retryAfterMs: Long?): Long {
        val exponent = (attemptCount - 1).coerceAtLeast(0).coerceAtMost(20)
        val exponential = (retryBaseDelayMs * (1L shl exponent)).coerceAtMost(retryMaxDelayMs)
        return maxOf(exponential, retryAfterMs ?: 0L)
    }

    private fun isRetryable(code: TransportErrorCode): Boolean = when (code) {
        TransportErrorCode.TOO_LARGE,
        TransportErrorCode.UNSUPPORTED,
        TransportErrorCode.EXPIRED,
        TransportErrorCode.CANCELLED,
        TransportErrorCode.SECURITY_REJECTED,
        TransportErrorCode.AMBIGUOUS -> false

        TransportErrorCode.TEMPORARY,
        TransportErrorCode.RATE_LIMITED,
        TransportErrorCode.AUTH_REQUIRED,
        TransportErrorCode.PERMISSION_REQUIRED,
        TransportErrorCode.TARGET_UNREACHABLE,
        TransportErrorCode.INTERNAL -> true
    }

    private fun lockFor(transferId: TransferId): Mutex =
        transferLocks.computeIfAbsent(transferId) { Mutex() }

    private fun frameIdFor(transferId: TransferId): String = "${transferId.value}-0000"

    private fun transferIdFromFrameId(frameId: String): TransferId? {
        val suffix = "-0000"
        if (!frameId.endsWith(suffix)) return null
        val value = frameId.removeSuffix(suffix)
        return runCatching { TransferId(value) }.getOrNull()
    }
}
