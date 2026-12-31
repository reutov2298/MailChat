package ru.mailchat.ut.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.AdapterContext
import ru.mailchat.ut.api.AdapterEvent
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.IncomingTransfer
import ru.mailchat.ut.api.TransferEvent
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtClient
import ru.mailchat.ut.api.UtFrame

/**
 * Authentication must bind the transport peer to frame.senderNodeId before the
 * inbound processor is allowed to persist or acknowledge the transfer.
 */
private data class IncomingTransferKey(val senderNodeId: String, val transferId: TransferId)

fun interface UtInboundAuthenticator {
    /** Called exactly once with the fully reassembled payload and consistent frame metadata. */
    fun authenticate(
        adapterId: String,
        endpoint: AdapterEndpoint,
        transfer: IncomingTransfer,
        frame: UtFrame
    ): Boolean
}

data class UtRuntimeDiagnostic(
    val code: String,
    val adapterId: String? = null,
    val transferId: TransferId? = null,
    val detail: String? = null,
    val attributes: Map<String, String> = emptyMap()
)

/**
 * Lifecycle owner for the first integrated UT core.
 *
 * It composes the existing durable submission client and transfer coordinator,
 * starts registered adapters, persists authenticated inbound frames and emits
 * PEER_UT_RECEIVED only after a complete transfer has been committed to Inbox.
 * No provider-specific transport or MC payload parsing belongs here.
 */
class UtRuntime(
    private val submissionClient: UtClient,
    private val coordinator: TransferCoordinator,
    private val registry: UtAdapterRegistry,
    private val inbox: UtInboxStore,
    private val inboundProcessor: UtInboundProcessor,
    private val authenticator: UtInboundAuthenticator,
    private val dispatchScheduler: UtDispatchScheduler = NoOpUtDispatchScheduler
) : UtClient {
    private val lifecycleMutex = Mutex()
    private val incoming = MutableSharedFlow<IncomingTransfer>(extraBufferCapacity = 64)
    private val runtimeDiagnostics = MutableSharedFlow<UtRuntimeDiagnostic>(extraBufferCapacity = 128)
    private val adapterJobs = LinkedHashMap<String, Job>()
    private val activeAdapters = LinkedHashMap<String, ru.mailchat.ut.api.UtTransportAdapter>()
    @Volatile private var runtimeScope: CoroutineScope? = null

    fun diagnostics(): Flow<UtRuntimeDiagnostic> = runtimeDiagnostics

    /** Durable Outbox snapshot used by MC to reconcile message status after process restart. */
    fun transferSnapshot(transferId: TransferId): ru.mailchat.ut.api.StoredTransfer? =
        coordinator.transferSnapshot(transferId)

    /** Adapter lookup for the owning application composition/history bridge only. */
    fun adapter(adapterId: String): ru.mailchat.ut.api.UtTransportAdapter? = registry.get(adapterId)

    /**
     * Starts each adapter independently. A broken provider does not prevent
     * other registered adapters from starting.
     */
    suspend fun start(context: AdapterContext, schedulePendingWork: Boolean = true) = lifecycleMutex.withLock {
        if (runtimeScope != null) {
            if (schedulePendingWork) schedulePendingTransfers()
            return@withLock
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        runtimeScope = scope

        try {
            val initialized = mutableListOf<ru.mailchat.ut.api.UtTransportAdapter>()
            registry.all().forEach { adapter ->
                val adapterId = adapter.descriptor.adapterId
                try {
                    adapter.initialize(context)
                    val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            adapter.observeEvents().collect { event ->
                                when (event) {
                                    is AdapterEvent.IncomingFrame ->
                                        handleIncomingFrame(adapterId, event.endpoint, event.frame)
                                    is AdapterEvent.ReceiptObserved -> {
                                        val accepted = coordinator.handleReceipt(adapterId, event.frameId, event.level)
                                        runtimeDiagnostics.emit(
                                            UtRuntimeDiagnostic(
                                                "peer_receipt_observed", adapterId,
                                                transferIdFromReceiptFrame(event.frameId),
                                                attributes = mapOf("frameId" to event.frameId, "level" to event.level.name, "accepted" to accepted.toString())
                                            )
                                        )
                                        if (accepted) transferIdFromReceiptFrame(event.frameId)?.let { cancelScheduledTransfer(it) }
                                    }
                                    is AdapterEvent.AvailabilityChanged ->
                                        runtimeDiagnostics.emit(
                                            UtRuntimeDiagnostic("adapter_availability_changed", adapterId)
                                        )
                                    is AdapterEvent.SendProgress ->
                                        runtimeDiagnostics.emit(
                                            UtRuntimeDiagnostic(
                                                code = "adapter_send_progress",
                                                adapterId = adapterId,
                                                transferId = transferIdFromReceiptFrame(event.frameId),
                                                detail = event.error?.code?.name,
                                                attributes = mapOf(
                                                    "frameId" to event.frameId,
                                                    "stage" to event.stage.name,
                                                    "timestampMs" to event.timestampMs.toString()
                                                )
                                            )
                                        )
                                    is AdapterEvent.Diagnostic -> {
                                        // Only non-secret correlation fields are allowed into diagnostics.
                                        val safeKeys = setOf("transferId", "frameId", "sessionId", "chunkIndex", "chunkCount", "bytes", "result", "reason", "level", "frequencyHz", "sampleRate", "blockSamples", "bufferBytes", "recordingState", "state", "pulses", "totalPulses", "packetBytes", "dotMs", "minBufferBytes", "durationMs", "pulseKind", "dotMs", "dotEstimateMs", "endSilenceMs", "interPulseGapUnits", "interByteGapUnits", "endOfFrameGapUnits", "direction", "stage", "text", "sequence", "peerNodeId", "gapMs", "gapKind", "activeSubcarriers", "totalSubcarriers", "estimatedSnrDb", "medianGain", "connectionState", "expiresAtMs", "attempt", "turnDelayMs", "senderNodeId", "captureSamples", "captureDurationMs", "profileCandidates", "selectedSubcarriers", "decodedPayloadBytes", "frameRmsDbfs", "protocolState", "activeSessionId", "activePeerNodeId", "localNodeId", "messageType", "messageSessionId", "messageSenderNodeId", "messageRecipientNodeId", "failedChecks", "sessionMatches", "senderMatchesExpectedPeer", "recipientMatchesLocal", "stateAllowed", "receivedSessionId", "expectedSessionId", "receivedSenderNodeId", "expectedPeerNodeId", "receivedRecipientNodeId", "expectedLocalNodeId", "allowedStates", "payloadLength", "availableSymbols", "bufferOverflowCount", "bufferedSamples", "bufferedDurationMs", "maxBufferedMs", "preambleOffsetSamples", "requiredSymbols", "preambleCorrelation", "estimatedCfoHz", "pilotPhaseDeltaRadians", "pilotPhaseSpreadRadians", "pilotGainDeltaDb", "firstDataPhaseErrorRadians", "lastDataPhaseErrorRadians", "maxDataPhaseErrorRadians", "clippedSamples", "testId", "window", "firstBin", "firstFrequencyHz", "lastFrequencyHz", "subcarrierGains", "receiveGain", "transmitAmplitude", "decodedFirstBin", "failureReason", "cryptography", "symbolIndex", "symbolOffsetSamples", "carrierMetrics", "channelGain", "normalizedGain", "receivedMagnitude", "phaseErrorRadians", "fftBin", "frameIndex", "frameStartedAtMs", "frameCompletedAtMs", "elapsedSessionMs", "usedSubcarriers", "skippedSubcarriers", "candidateSubcarriers", "symbolCount", "totalSubcarriers", "role", "peerToken", "localToken", "windows")
                                        runtimeDiagnostics.emit(
                                            UtRuntimeDiagnostic(
                                                event.code, adapterId,
                                                event.attributes["transferId"]?.let { runCatching { TransferId(it) }.getOrNull() },
                                                attributes = event.attributes.filterKeys { it in safeKeys }
                                            )
                                        )
                                    }
                                }
                            }
                            runtimeDiagnostics.emit(UtRuntimeDiagnostic("adapter_event_stream_completed", adapterId))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            runtimeDiagnostics.emit(
                                UtRuntimeDiagnostic("adapter_event_stream_failed", adapterId, detail = error.javaClass.simpleName)
                            )
                        }
                    }
                    adapterJobs[adapterId] = collector
                    activeAdapters[adapterId] = adapter
                    initialized += adapter
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    adapterJobs.remove(adapterId)?.cancel()
                    runCatching { adapter.shutdown() }
                    runtimeDiagnostics.emit(
                        UtRuntimeDiagnostic(
                            "adapter_initialize_failed",
                            adapterId,
                            detail = error.javaClass.simpleName
                        )
                    )
                }
            }
    
            // Subscribe to outbound receipts before adapters begin receiving/sending.
            // Runtime owns the single adapter event collector; the coordinator receives receipts from it.
            coordinator.start(scope, collectAdapterEvents = false)
            initialized.forEach { adapter ->
                val adapterId = adapter.descriptor.adapterId
                try {
                    adapter.startReceiving()
                    runtimeDiagnostics.emit(UtRuntimeDiagnostic("adapter_started", adapterId))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    adapterJobs.remove(adapterId)?.cancel()
                    activeAdapters.remove(adapterId)
                    runCatching { adapter.stopReceiving() }
                    runCatching { adapter.shutdown() }
                    runtimeDiagnostics.emit(
                        UtRuntimeDiagnostic(
                            "adapter_start_failed",
                            adapterId,
                            detail = error.javaClass.simpleName
                        )
                    )
                }
            }
            if (schedulePendingWork) schedulePendingTransfers()
    
        } catch (cancelled: CancellationException) {
            adapterJobs.values.forEach(Job::cancel)
            adapterJobs.clear()
            scope.cancel()
            runtimeScope = null
            val adaptersToStop = activeAdapters.values.toList()
            activeAdapters.clear()
            adaptersToStop.forEach { adapter ->
                runCatching { adapter.stopReceiving() }
                runCatching { adapter.shutdown() }
            }
            throw cancelled
        }
    }

    suspend fun stop() = lifecycleMutex.withLock {
        val scope = runtimeScope ?: return@withLock
        coordinator.stop()
        adapterJobs.values.forEach(Job::cancel)
        adapterJobs.clear()
        scope.cancel()
        runtimeScope = null

        val adaptersToStop = activeAdapters.values.toList()
        activeAdapters.clear()
        adaptersToStop.forEach { adapter ->
            val adapterId = adapter.descriptor.adapterId
            try {
                adapter.stopReceiving()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                runtimeDiagnostics.emit(
                    UtRuntimeDiagnostic("adapter_stop_receiving_failed", adapterId, detail = error.javaClass.simpleName)
                )
            }
            try {
                adapter.shutdown()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                runtimeDiagnostics.emit(
                    UtRuntimeDiagnostic("adapter_shutdown_failed", adapterId, detail = error.javaClass.simpleName)
                )
            }
        }
    }

    override suspend fun submit(transfer: ru.mailchat.ut.api.OutboundTransfer): TransferId {
        val id = submissionClient.submit(transfer)
        if (runtimeScope != null) {
            try {
                coordinator.dispatch(id)
            } finally {
                scheduleTransfer(id, replaceExisting = true)
            }
        } else {
            scheduleTransfer(id, replaceExisting = true)
        }
        return id
    }

    /** Entry point used by the unique WorkManager worker. */
    suspend fun dispatchFromWorker(transferId: TransferId) {
        // If dispatch throws, let WorkManager retry this same request. Only
        // append a new deadline after the coordinator persisted its outcome.
        coordinator.dispatch(transferId)
        scheduleTransfer(transferId, replaceExisting = false)
    }

    /** Rebuilds durable one-time work from the Outbox after app/process startup. */
    suspend fun schedulePendingTransfers() {
        coordinator.pendingTransfers().forEach { record ->
            scheduleTransfer(record.request.transferId, replaceExisting = true)
        }
    }

    private suspend fun scheduleTransfer(transferId: TransferId, replaceExisting: Boolean) {
        val delayMs = coordinator.nextDispatchDelayMs(transferId) ?: return
        try {
            dispatchScheduler.enqueue(transferId, delayMs, replaceExisting)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            runtimeDiagnostics.emit(
                UtRuntimeDiagnostic("dispatch_schedule_failed", transferId = transferId, detail = error.javaClass.simpleName)
            )
        }
    }

    private suspend fun cancelScheduledTransfer(transferId: TransferId) {
        try {
            dispatchScheduler.cancel(transferId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            runtimeDiagnostics.emit(
                UtRuntimeDiagnostic("dispatch_schedule_cancel_failed", transferId = transferId, detail = error.javaClass.simpleName)
            )
        }
    }

    override fun incomingTransfers(): Flow<IncomingTransfer> = channelFlow {
        // Subscribe before taking the durable snapshot so an Inbox commit cannot
        // land in the gap between replay and live collection.
        val emittedKeys = ConcurrentHashMap.newKeySet<IncomingTransferKey>()
        val liveCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            incoming.collect { transfer ->
                val key = IncomingTransferKey(transfer.senderNodeId, transfer.transferId)
                if (emittedKeys.add(key)) {
                    send(transfer.copy(payload = transfer.payload.copyOf()))
                }
            }
        }
        try {
            val pending = withContext(Dispatchers.IO) { inbox.listPending(10_000) }
            pending.forEach { transfer ->
                val key = IncomingTransferKey(transfer.senderNodeId, transfer.transferId)
                if (emittedKeys.add(key)) {
                    send(transfer.copy(payload = transfer.payload.copyOf()))
                }
            }
            liveCollector.join()
        } finally {
            liveCollector.cancel()
        }
    }

    override fun transferEvents(): Flow<TransferEvent> =
        merge(submissionClient.transferEvents(), coordinator.events())

    override suspend fun cancel(transferId: TransferId): Boolean {
        val cancelled = coordinator.cancel(transferId)
        if (cancelled) cancelScheduledTransfer(transferId)
        return cancelled
    }

    /** Called by MC only after its existing ingestion transaction has committed. */
    suspend fun markIncomingDelivered(senderNodeId: String, transferId: TransferId): Boolean =
        withContext(Dispatchers.IO) { inbox.markDelivered(senderNodeId, transferId) }

    internal suspend fun handleIncomingFrame(
        adapterId: String,
        endpoint: AdapterEndpoint,
        frame: UtFrame
    ): InboundResult {
        runtimeDiagnostics.emit(
            UtRuntimeDiagnostic(
                "inbound_frame_received", adapterId, frame.transferId,
                attributes = mapOf(
                    "frameId" to frame.frameId,
                    "chunkIndex" to frame.chunkIndex.toString(),
                    "chunkCount" to frame.chunkCount.toString(),
                    "bytes" to frame.payload.size.toString()
                )
            )
        )
        val adapter = registry.get(adapterId)
            ?: return reject("unknown_adapter", adapterId, frame.transferId)
        if (endpoint.adapterId != adapterId || !adapter.descriptor.capabilities.canReceive) {
            return reject("adapter_endpoint_mismatch", adapterId, frame.transferId)
        }

        var authenticationError: String? = null
        val result = try {
            withContext(Dispatchers.IO) {
                inboundProcessor.accept(
                    frame,
                    adapterId,
                    adapter.acceptedRecipientNodeIds()
                ) { completeTransfer, completeFrame ->
                    try {
                        authenticator.authenticate(adapterId, endpoint, completeTransfer, completeFrame)
                    } catch (error: Exception) {
                        authenticationError = error.javaClass.simpleName
                        false
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            runtimeDiagnostics.emit(
                UtRuntimeDiagnostic("inbound_frame_rejected", adapterId, frame.transferId, error.javaClass.simpleName)
            )
            return InboundResult.Incomplete
        }

        when (result) {
            InboundResult.Incomplete -> {
                runtimeDiagnostics.emit(UtRuntimeDiagnostic(
                    "auth_waiting_for_reassembly", adapterId, frame.transferId,
                    attributes = mapOf("chunkIndex" to frame.chunkIndex.toString(), "chunkCount" to frame.chunkCount.toString())
                ))
                return result
            }
            InboundResult.AuthenticationRejected -> {
                runtimeDiagnostics.emit(UtRuntimeDiagnostic(
                    if (authenticationError == null) "auth_rejected" else "sender_authentication_error",
                    adapterId, frame.transferId, authenticationError
                ))
                return result
            }
            InboundResult.DuplicateWithoutInboxRecord -> return result
            is InboundResult.Persisted -> runtimeDiagnostics.emit(
                UtRuntimeDiagnostic("auth_success", adapterId, frame.transferId)
            )
        }

        if (result is InboundResult.Persisted) {
            runtimeDiagnostics.emit(
                UtRuntimeDiagnostic("inbox_committed", adapterId, frame.transferId, attributes = mapOf("durable" to "true"))
            )
            // Notify the adapter only after the durable UT Inbox commit. Gmail's
            // adapter uses SERVICE_ACCEPTED and deliberately does not send a peer receipt.
            val adapterConsumedTransfer = try {
                adapter.onIncomingPersisted(
                    endpoint,
                    frame.copy(
                        frameId = "${result.transfer.transferId.value}-0000",
                        chunkIndex = 0,
                        chunkCount = 1,
                        payload = result.transfer.payload
                    )
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                runtimeDiagnostics.emit(
                    UtRuntimeDiagnostic("adapter_incoming_persisted_callback_failed", adapterId, frame.transferId, error.javaClass.simpleName)
                )
                false
            }
            if (adapterConsumedTransfer) {
                val canonicalControlFrame = frame.copy(
                    frameId = "${result.transfer.transferId.value}-0000",
                    chunkIndex = 0,
                    chunkCount = 1,
                    payload = result.transfer.payload
                )
                val shouldSendReceipt = try {
                    adapter.shouldSendReceiptForConsumedTransfer(endpoint, canonicalControlFrame)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    runtimeDiagnostics.emit(UtRuntimeDiagnostic(
                        "adapter_control_receipt_policy_failed", adapterId, frame.transferId,
                        error.javaClass.simpleName
                    ))
                    false
                }
                if (shouldSendReceipt &&
                    adapter.descriptor.capabilities.acknowledgementLevel == AdapterAcknowledgementLevel.PEER_UT_RECEIVED
                ) {
                    val canonicalFrameId = canonicalControlFrame.frameId
                    val receiptSent = try {
                        adapter.sendReceipt(endpoint, canonicalFrameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        runtimeDiagnostics.emit(UtRuntimeDiagnostic(
                            "peer_receipt_send_failed", adapterId, frame.transferId, error.javaClass.simpleName
                        ))
                        false
                    }
                    runtimeDiagnostics.emit(UtRuntimeDiagnostic(
                        if (receiptSent) "peer_receipt_sent" else "peer_receipt_unsupported_or_failed",
                        adapterId, frame.transferId,
                        attributes = mapOf("consumedControlTransfer" to "true")
                    ))
                }
                markIncomingDelivered(result.transfer.senderNodeId, result.transfer.transferId)
                runtimeDiagnostics.emit(UtRuntimeDiagnostic(
                    "adapter_control_transfer_consumed", adapterId, frame.transferId,
                    attributes = mapOf(
                        "genericPeerReceiptSuppressed" to (!shouldSendReceipt).toString()
                    )
                ))
                return result
            }
            // Re-emission is intentional: MC ingestion must be idempotent and can
            // recover after a process death between Inbox commit and MC commit.
            incoming.emit(result.transfer.copy(payload = result.transfer.payload.copyOf()))
            if (adapter.descriptor.capabilities.acknowledgementLevel == AdapterAcknowledgementLevel.PEER_UT_RECEIVED) {
                val canonicalFrameId = "${frame.transferId.value}-0000"
                val receiptSent = try {
                    adapter.sendReceipt(endpoint, canonicalFrameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    runtimeDiagnostics.emit(
                        UtRuntimeDiagnostic("peer_receipt_send_failed", adapterId, frame.transferId, error.javaClass.simpleName)
                    )
                    false
                }
                runtimeDiagnostics.emit(
                    UtRuntimeDiagnostic(
                        if (receiptSent) "peer_receipt_sent" else "peer_receipt_unsupported_or_failed",
                        adapterId,
                        frame.transferId
                    )
                )
            } else {
                runtimeDiagnostics.emit(
                    UtRuntimeDiagnostic(
                        "peer_receipt_not_required",
                        adapterId,
                        frame.transferId,
                        attributes = mapOf("acknowledgementLevel" to adapter.descriptor.capabilities.acknowledgementLevel.name)
                    )
                )
            }
        }
        return result
    }

    private fun transferIdFromReceiptFrame(frameId: String): TransferId? {
        val suffix = "-0000"
        if (!frameId.endsWith(suffix)) return null
        return runCatching { TransferId(frameId.removeSuffix(suffix)) }.getOrNull()
    }

    private suspend fun reject(code: String, adapterId: String, transferId: TransferId): InboundResult {
        runtimeDiagnostics.emit(UtRuntimeDiagnostic(code, adapterId, transferId))
        return InboundResult.Incomplete
    }

}
