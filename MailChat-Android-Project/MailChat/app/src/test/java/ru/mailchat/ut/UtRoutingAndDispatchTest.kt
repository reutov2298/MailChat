package ru.mailchat.ut

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.AdapterAvailability
import ru.mailchat.ut.api.AdapterContext
import ru.mailchat.ut.api.AdapterDescriptor
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.AdapterEvent
import ru.mailchat.ut.api.AdapterSendResult
import ru.mailchat.ut.api.AdapterStatus
import ru.mailchat.ut.api.DeliveryPolicy
import ru.mailchat.ut.api.DiscoveryRequest
import ru.mailchat.ut.api.DiscoveryResult
import ru.mailchat.ut.api.OutboundTransfer
import ru.mailchat.ut.api.StoredTransfer
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.TransferState
import ru.mailchat.ut.api.TransportCapabilities
import ru.mailchat.ut.api.TransportError
import ru.mailchat.ut.api.TransportErrorCode
import ru.mailchat.ut.api.TransportFamily
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.api.UtTransportAdapter
import ru.mailchat.ut.core.DispatchOutcome
import ru.mailchat.ut.core.FileUtOutboxStore
import ru.mailchat.ut.core.InMemoryUtEndpointDirectory
import ru.mailchat.ut.core.RoutePlanner
import ru.mailchat.ut.core.TransferCoordinator
import ru.mailchat.ut.core.UtAdapterRegistry
import ru.mailchat.ut.core.UtRouteMetrics
import ru.mailchat.ut.core.UtRouteMetricsProvider

class UtRoutingAndDispatchTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val now = 1_800_000_000_000L

    private fun request(
        id: String = "route-transfer-01",
        policy: DeliveryPolicy = DeliveryPolicy.AUTO,
        preferredAdapterId: String? = null,
        expiresAtMs: Long = now + 60_000L,
        payload: ByteArray = byteArrayOf(1, 2, 3)
    ) = OutboundTransfer(
        transferId = TransferId(id),
        recipientNodeId = "node-recipient-01",
        payload = payload,
        createdAtMs = now - 1_000L,
        expiresAtMs = expiresAtMs,
        policy = policy,
        preferredAdapterId = preferredAdapterId
    )

    private fun adapter(
        id: String,
        maxFrameBytes: Int = 1024,
        availability: AdapterAvailability = AdapterAvailability.AVAILABLE,
        sendHandler: suspend (AdapterEndpoint, UtFrame) -> AdapterSendResult =
            { _, _ -> AdapterSendResult.Accepted() },
        discovery: DiscoveryResult = DiscoveryResult.NoEndpoints
    ) = FakeAdapter(
        descriptor = AdapterDescriptor(
            adapterId = id,
            adapterVersion = 1,
            family = TransportFamily.IP_P2P,
            capabilities = TransportCapabilities(
                canSend = true,
                canReceive = true,
                supportsDiscovery = true,
                supportsPersistentSession = true,
                requiresInternet = false,
                requiresAccount = false,
                maxFrameBytes = maxFrameBytes,
                acknowledgementLevel = AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        ),
        status = AdapterStatus(availability, now),
        sendHandler = sendHandler,
        discovery = discovery
    )

    private fun endpoint(adapterId: String, endpointId: String = "peer") =
        AdapterEndpoint(adapterId, endpointId, "opaque:$adapterId:$endpointId")

    private class FakeAdapter(
        override val descriptor: AdapterDescriptor,
        var status: AdapterStatus,
        private val sendHandler: suspend (AdapterEndpoint, UtFrame) -> AdapterSendResult,
        private val discovery: DiscoveryResult = DiscoveryResult.NoEndpoints
    ) : UtTransportAdapter {
        val sentFrames = mutableListOf<UtFrame>()
        val sentEndpoints = mutableListOf<AdapterEndpoint>()
        val events = MutableSharedFlow<AdapterEvent>(extraBufferCapacity = 16)
        var cancelCalls = 0
        var lastGetStatusThreadName: String? = null
        var lastSendThreadName: String? = null

        override suspend fun initialize(context: AdapterContext) = Unit
        override suspend fun getStatus(): AdapterStatus {
            lastGetStatusThreadName = Thread.currentThread().name
            return status
        }
        override suspend fun discover(request: DiscoveryRequest): DiscoveryResult = discovery
        override suspend fun startReceiving() = Unit
        override suspend fun stopReceiving() = Unit

        override suspend fun send(
            endpoint: AdapterEndpoint,
            frame: UtFrame
        ): AdapterSendResult {
            lastSendThreadName = Thread.currentThread().name
            sentEndpoints += endpoint
            sentFrames += frame
            return sendHandler(endpoint, frame)
        }

        override suspend fun cancel(frameId: String): Boolean {
            cancelCalls++
            return true
        }

        override fun observeEvents(): Flow<AdapterEvent> = events
        override suspend fun shutdown() = Unit
    }

    @Test
    fun plannerRanksFreshMeasuredRouteAboveUnmeasuredRoute() = runBlocking {
        val registry = UtAdapterRegistry()
        val fast = adapter("test.fast")
        val slow = adapter("test.slow")
        registry.register(slow)
        registry.register(fast)

        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put("node-recipient-01", endpoint("test.fast"))
        endpoints.put("node-recipient-01", endpoint("test.slow"))

        val metrics = mapOf(
            "test.fast" to UtRouteMetrics(
                successRate = 0.99,
                medianLatencyMs = 120,
                throughputBytesPerSecond = 500_000,
                measuredAtMs = now
            ),
            "test.slow" to UtRouteMetrics(
                successRate = 0.60,
                medianLatencyMs = 3_000,
                throughputBytesPerSecond = 50_000,
                measuredAtMs = now
            )
        )
        val planner = RoutePlanner(
            registry,
            endpoints,
            UtRouteMetricsProvider { adapterId, _ -> metrics[adapterId] },
            nowMs = { now }
        )

        val plan = planner.plan(request())
        assertEquals(2, plan.candidates.size)
        assertEquals("test.fast", plan.candidates.first().adapter.descriptor.adapterId)
        assertTrue(plan.candidates.first().score!! > plan.candidates.last().score!!)
        assertNotEquals(Thread.currentThread().name, fast.lastGetStatusThreadName)
    }

    @Test
    fun plannerExcludesUnavailableAndOversizedAdapters() = runBlocking {
        val registry = UtAdapterRegistry()
        registry.register(adapter("test.offline", availability = AdapterAvailability.UNAVAILABLE))
        registry.register(adapter("test.small", maxFrameBytes = 2))
        registry.register(adapter("test.good"))

        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put("node-recipient-01", endpoint("test.offline"))
        endpoints.put("node-recipient-01", endpoint("test.small"))
        endpoints.put("node-recipient-01", endpoint("test.good"))

        val plan = RoutePlanner(registry, endpoints, nowMs = { now }).plan(request())
        assertEquals(listOf("test.good"), plan.candidates.map { it.adapter.descriptor.adapterId })
        assertTrue(plan.rejections.any { it.error.code == TransportErrorCode.TOO_LARGE })
        assertTrue(plan.rejections.any { it.error.code == TransportErrorCode.TARGET_UNREACHABLE })
    }

    @Test
    fun plannerUsesDiscoveryWhenNoCachedEndpointExists() = runBlocking {
        val registry = UtAdapterRegistry()
        val discovered = adapter(
            "test.discover",
            discovery = DiscoveryResult.Found(listOf(endpoint("test.discover", "fresh-peer")))
        )
        registry.register(discovered)

        val planner = RoutePlanner(
            registry,
            InMemoryUtEndpointDirectory { now },
            nowMs = { now }
        )
        val plan = planner.plan(request())

        assertEquals(1, plan.candidates.size)
        assertEquals("fresh-peer", plan.candidates.single().endpoint.endpointId)
    }

    @Test
    fun singlePolicyNeverSelectsAnotherAdapter() = runBlocking {
        val registry = UtAdapterRegistry()
        registry.register(adapter("test.a"))
        registry.register(adapter("test.b"))
        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put("node-recipient-01", endpoint("test.a"))
        endpoints.put("node-recipient-01", endpoint("test.b"))

        val plan = RoutePlanner(registry, endpoints, nowMs = { now })
            .plan(request(policy = DeliveryPolicy.SINGLE, preferredAdapterId = "test.b"))

        assertEquals(listOf("test.b"), plan.candidates.map { it.adapter.descriptor.adapterId })
    }

    @Test
    fun failoverTriesNextAdapterAndCompletesOnlyAfterPeerReceipt() = runBlocking {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("failover-outbox"))
        val registry = UtAdapterRegistry()
        val first = adapter("test.a", sendHandler = { _, _ ->
            AdapterSendResult.Rejected(
                TransportError(TransportErrorCode.TEMPORARY, "simulated first-path failure")
            )
        })
        val second = adapter("test.b")
        registry.register(first)
        registry.register(second)

        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put("node-recipient-01", endpoint("test.a"))
        endpoints.put("node-recipient-01", endpoint("test.b"))
        val planner = RoutePlanner(registry, endpoints, nowMs = { now })
        val coordinator = TransferCoordinator(
            store,
            registry,
            planner,
            localNodeId = "node-local-01",
            nowMs = { now }
        )
        val outbound = request(policy = DeliveryPolicy.FAILOVER)
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = now))

        val outcome = coordinator.dispatch(outbound.transferId)
        assertTrue(outcome is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(1, first.sentFrames.size)
        assertEquals(1, second.sentFrames.size)
        assertNotEquals(Thread.currentThread().name, second.lastSendThreadName)

        val waiting = store.get(outbound.transferId)!!
        assertEquals(TransferState.WAITING_FOR_ACK, waiting.state)
        assertEquals(2, waiting.attemptCount)
        assertEquals(listOf("test.b"), waiting.acceptedAdapterIds)
        assertEquals("node-local-01", second.sentFrames.single().senderNodeId)
        assertEquals(outbound.payload.toList(), second.sentFrames.single().payload.toList())

        assertFalse(
            coordinator.handleReceipt(
                "test.a",
                outbound.transferId.value + "-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        assertTrue(
            coordinator.handleReceipt(
                "test.b",
                outbound.transferId.value + "-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        assertEquals(TransferState.COMPLETED, store.get(outbound.transferId)!!.state)
        assertFalse(
            coordinator.handleReceipt(
                "test.b",
                outbound.transferId.value + "-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
    }

    @Test
    fun connectedP2pIsTriedBeforeGmailAndBrokenLinkFallsBackWithoutChangingTransferId() = runBlocking {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("p2p-gmail-failover-outbox"))
        val registry = UtAdapterRegistry()
        val gmail = adapter("gmail")
        val p2p = adapter("p2p.ip", sendHandler = { _, _ ->
            AdapterSendResult.Rejected(
                TransportError(TransportErrorCode.TEMPORARY, "simulated P2P link loss")
            )
        })
        registry.register(gmail)
        registry.register(p2p)

        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put("node-recipient-01", endpoint("gmail"))
        endpoints.put("node-recipient-01", endpoint("p2p.ip"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { now }),
            localNodeId = "node-local-01",
            nowMs = { now }
        )
        val outbound = request(
            id = "p2p-gmail-failover-01",
            policy = DeliveryPolicy.FAILOVER,
            preferredAdapterId = "p2p.ip",
            payload = "same-message-payload".toByteArray()
        )
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = now))

        val outcome = coordinator.dispatch(outbound.transferId)
        assertTrue(outcome is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(1, p2p.sentFrames.size)
        assertEquals(1, gmail.sentFrames.size)
        assertEquals(outbound.transferId, p2p.sentFrames.single().transferId)
        assertEquals(outbound.transferId, gmail.sentFrames.single().transferId)
        assertEquals(p2p.sentFrames.single().frameId, gmail.sentFrames.single().frameId)
        assertEquals(outbound.payload.toList(), gmail.sentFrames.single().payload.toList())
        assertEquals(listOf("gmail"), store.get(outbound.transferId)!!.acceptedAdapterIds)

        assertTrue(
            coordinator.handleReceipt(
                "gmail",
                outbound.transferId.value + "-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        assertEquals(TransferState.COMPLETED, store.get(outbound.transferId)!!.state)
    }

    @Test
    fun routePlannerKeepsPrimaryP2pPathAheadOfAuthenticatedStandbyPath() = runBlocking {
        val registry = UtAdapterRegistry()
        registry.register(adapter("p2p.ip"))
        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put(
            "node-recipient-01",
            AdapterEndpoint("p2p.ip", "standby-path", "standby.example:41001", priority = 0)
        )
        endpoints.put(
            "node-recipient-01",
            AdapterEndpoint("p2p.ip", "primary-path", "primary.example:41000", priority = 1)
        )
        val plan = RoutePlanner(registry, endpoints, nowMs = { now }).plan(
            request(policy = DeliveryPolicy.FAILOVER, preferredAdapterId = "p2p.ip")
        )
        assertEquals(listOf("primary-path", "standby-path"), plan.candidates.map { it.endpoint.endpointId })
    }

    @Test
    fun acknowledgementTimeoutPrefersAnUnconfirmedAdapter() = runBlocking {
        var clock = now
        val store = FileUtOutboxStore(temporaryFolder.newFolder("ack-failover-outbox"))
        val registry = UtAdapterRegistry()
        val first = adapter("test.a")
        val second = adapter("test.b")
        registry.register(first)
        registry.register(second)
        val endpoints = InMemoryUtEndpointDirectory { clock }
        endpoints.put("node-recipient-01", endpoint("test.a"))
        endpoints.put("node-recipient-01", endpoint("test.b"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { clock }),
            localNodeId = "node-local-01",
            nowMs = { clock },
            acknowledgementTimeoutMs = 1_000L
        )
        val outbound = request(policy = DeliveryPolicy.AUTO)
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = clock))

        coordinator.dispatch(outbound.transferId)
        assertEquals(1, first.sentFrames.size)
        assertEquals(0, second.sentFrames.size)
        assertEquals(listOf("test.a"), store.get(outbound.transferId)!!.acceptedAdapterIds)

        clock += 1_001L
        val retry = coordinator.dispatchPending()
        assertTrue(retry.single() is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(1, first.sentFrames.size)
        assertEquals(1, second.sentFrames.size)
        assertEquals(
            setOf("test.a", "test.b"),
            store.get(outbound.transferId)!!.acceptedAdapterIds.toSet()
        )
        assertEquals(first.sentFrames.single().frameId, second.sentFrames.single().frameId)

        // A late ACK from the initial path remains valid after failover.
        assertTrue(
            coordinator.handleReceipt(
                "test.a",
                outbound.transferId.value + "-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        assertEquals(TransferState.COMPLETED, store.get(outbound.transferId)!!.state)
    }

    @Test
    fun acousticDeliveryStopsAfterThreeTotalAttemptsWhenPeerReceiptNeverArrives() = runBlocking {
        var clock = now
        val store = FileUtOutboxStore(temporaryFolder.newFolder("acoustic-three-attempt-outbox"))
        val registry = UtAdapterRegistry()
        val acoustic = adapter("audio.acoustic.dmt.ofdm")
        registry.register(acoustic)
        val endpoints = InMemoryUtEndpointDirectory { clock }
        endpoints.put("node-recipient-01", endpoint("audio.acoustic.dmt.ofdm"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { clock }),
            localNodeId = "node-local-01",
            nowMs = { clock },
            acknowledgementTimeoutMs = 1_000L,
            maxAttemptsByAdapter = mapOf("audio.acoustic.dmt.ofdm" to 3)
        )
        val outbound = request(
            id = "acoustic-three-attempt-01",
            policy = DeliveryPolicy.SINGLE,
            preferredAdapterId = "audio.acoustic.dmt.ofdm"
        )
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = clock))

        val first = coordinator.dispatch(outbound.transferId)
        assertTrue(first is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(1, store.get(outbound.transferId)!!.attemptCount)

        clock += 1_001L
        val second = coordinator.dispatchPending().single()
        assertTrue(second is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(2, store.get(outbound.transferId)!!.attemptCount)

        clock += 1_001L
        val third = coordinator.dispatchPending().single()
        assertTrue(third is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(3, store.get(outbound.transferId)!!.attemptCount)
        assertEquals(3, acoustic.sentFrames.size)
        assertEquals(1, acoustic.sentFrames.map { it.frameId }.distinct().size)

        // The third send still gets its full receipt window. Once that timeout
        // expires, the transfer becomes terminal instead of being rescheduled
        // forever or silently creating a fourth transmission.
        clock += 1_001L
        val exhausted = coordinator.dispatchPending().single()
        assertTrue(exhausted is DispatchOutcome.Failed)
        assertEquals(TransferState.FAILED, store.get(outbound.transferId)!!.state)
        assertEquals(3, store.get(outbound.transferId)!!.attemptCount)
        assertEquals(3, acoustic.sentFrames.size)
        assertFalse(
            coordinator.handleReceipt(
                "audio.acoustic.dmt.ofdm",
                outbound.transferId.value + "-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
    }

    @Test
    fun acousticPeerReceiptCancelsAllScheduledRetries() = runBlocking {
        var clock = now
        val store = FileUtOutboxStore(temporaryFolder.newFolder("acoustic-receipt-cancels-retry-outbox"))
        val registry = UtAdapterRegistry()
        val acoustic = adapter("audio.acoustic.dmt.ofdm")
        registry.register(acoustic)
        val endpoints = InMemoryUtEndpointDirectory { clock }
        endpoints.put("node-recipient-01", endpoint("audio.acoustic.dmt.ofdm"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { clock }),
            localNodeId = "node-local-01",
            nowMs = { clock },
            acknowledgementTimeoutMs = 1_000L,
            maxAttemptsByAdapter = mapOf("audio.acoustic.dmt.ofdm" to 3)
        )
        val outbound = request(
            id = "acoustic-receipt-cancels-retry-01",
            policy = DeliveryPolicy.SINGLE,
            preferredAdapterId = "audio.acoustic.dmt.ofdm"
        )
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = clock))

        assertTrue(coordinator.dispatch(outbound.transferId) is DispatchOutcome.WaitingForAcknowledgement)
        assertTrue(
            coordinator.handleReceipt(
                "audio.acoustic.dmt.ofdm",
                outbound.transferId.value + "-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        assertEquals(TransferState.COMPLETED, store.get(outbound.transferId)!!.state)

        clock += 10_000L
        assertTrue(coordinator.dispatchPending().isEmpty())
        assertEquals(1, acoustic.sentFrames.size)
    }

    @Test
    fun dispatchPendingRecoversRecordsLeftInDispatchingState() = runBlocking {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("dispatch-recovery-outbox"))
        val registry = UtAdapterRegistry()
        val sending = adapter("test.recover")
        registry.register(sending)
        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put("node-recipient-01", endpoint("test.recover"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { now }),
            localNodeId = "node-local-01",
            nowMs = { now }
        )
        val outbound = request(id = "transfer-recovery-01")
        store.enqueue(
            StoredTransfer(
                request = outbound,
                state = TransferState.DISPATCHING,
                attemptCount = 1,
                updatedAtMs = now
            )
        )

        val outcomes = coordinator.dispatchPending()
        assertEquals(1, outcomes.size)
        assertTrue(outcomes.single() is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(1, sending.sentFrames.size)
        assertEquals(TransferState.WAITING_FOR_ACK, store.get(outbound.transferId)!!.state)
    }

    @Test
    fun dispatchingRecoveryPreservesPreviouslyAcceptedAdapters() = runBlocking {
        var clock = now
        val store = FileUtOutboxStore(temporaryFolder.newFolder("dispatching-preserve-routes-outbox"))
        val registry = UtAdapterRegistry()
        val first = adapter("test.a")
        val second = adapter("test.b")
        registry.register(first)
        registry.register(second)
        val endpoints = InMemoryUtEndpointDirectory { clock }
        endpoints.put("node-recipient-01", endpoint("test.a"))
        endpoints.put("node-recipient-01", endpoint("test.b"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { clock }),
            localNodeId = "node-local-01",
            nowMs = { clock },
            acknowledgementTimeoutMs = 1_000L
        )
        val outbound = request(id = "transfer-crash-retry-01")
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = clock))

        coordinator.dispatch(outbound.transferId)
        val accepted = store.get(outbound.transferId)!!
        assertEquals(listOf("test.a"), accepted.acceptedAdapterIds)

        // Simulate process death after the retry state was written but before
        // the alternate adapter finished. The accepted path must remain known.
        store.update(
            accepted.copy(
                state = TransferState.DISPATCHING,
                updatedAtMs = clock + 1_001L,
                nextAttemptAtMs = null
            )
        )
        clock += 1_001L

        val recovered = coordinator.dispatchPending()
        assertTrue(recovered.single() is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(1, first.sentFrames.size)
        assertEquals(1, second.sentFrames.size)
        assertEquals(
            setOf("test.a", "test.b"),
            store.get(outbound.transferId)!!.acceptedAdapterIds.toSet()
        )

        assertTrue(
            coordinator.handleReceipt(
                "test.a",
                outbound.transferId.value + "-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        assertEquals(TransferState.COMPLETED, store.get(outbound.transferId)!!.state)
    }

    @Test
    fun retryableFailurePersistsRetryTimeAndDoesNotDispatchEarly() = runBlocking {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("retry-outbox"))
        val registry = UtAdapterRegistry()
        val failing = adapter("test.retry", sendHandler = { _, _ ->
            AdapterSendResult.Rejected(
                TransportError(
                    TransportErrorCode.RATE_LIMITED,
                    "simulated rate limit",
                    retryAfterMs = 5_000L
                )
            )
        })
        registry.register(failing)

        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put("node-recipient-01", endpoint("test.retry"))
        val planner = RoutePlanner(registry, endpoints, nowMs = { now })
        val coordinator = TransferCoordinator(
            store,
            registry,
            planner,
            localNodeId = "node-local-01",
            nowMs = { now },
            retryBaseDelayMs = 1_000L,
            retryMaxDelayMs = 10_000L
        )
        val outbound = request()
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = now))

        val outcome = coordinator.dispatch(outbound.transferId)
        assertTrue(outcome is DispatchOutcome.RetryScheduled)
        val saved = store.get(outbound.transferId)!!
        assertEquals(TransferState.RETRY_WAIT, saved.state)
        assertNotNull(saved.nextAttemptAtMs)
        assertEquals(now + 5_000L, saved.nextAttemptAtMs)

        assertTrue(coordinator.dispatchPending().isEmpty())
        assertEquals(1, failing.sentFrames.size)
    }

    @Test
    fun ambiguousProviderOutcomeStopsFailoverAndAutomaticRetry() = runBlocking {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("ambiguous-send-outbox"))
        val registry = UtAdapterRegistry()
        val first = adapter("test.gmail", sendHandler = { _, _ ->
            AdapterSendResult.Rejected(
                TransportError(TransportErrorCode.AMBIGUOUS, "provider may have accepted the email")
            )
        })
        val second = adapter("test.p2p")
        registry.register(first)
        registry.register(second)
        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put("node-recipient-01", endpoint("test.gmail"))
        endpoints.put("node-recipient-01", endpoint("test.p2p"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { now }),
            localNodeId = "node-local-01",
            nowMs = { now }
        )
        val outbound = request(policy = DeliveryPolicy.FAILOVER)
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = now))

        val outcome = coordinator.dispatch(outbound.transferId)
        assertTrue(outcome is DispatchOutcome.Failed)
        assertEquals(1, first.sentFrames.size)
        assertTrue(second.sentFrames.isEmpty())
        val saved = store.get(outbound.transferId)!!
        assertEquals(TransferState.FAILED, saved.state)
        assertEquals(TransportErrorCode.AMBIGUOUS, saved.lastError?.code)
        assertTrue(coordinator.dispatchPending().isEmpty())
    }

    @Test
    fun lateReceiptFromEarlierAdapterCompletesAfterFailoverRetry() = runBlocking {
        var clock = now
        val store = FileUtOutboxStore(temporaryFolder.newFolder("late-receipt-outbox"))
        val registry = UtAdapterRegistry()
        val first = adapter("test.first")
        val second = adapter(
            "test.second",
            sendHandler = { _, _ ->
                AdapterSendResult.Rejected(
                    TransportError(TransportErrorCode.TEMPORARY, "second path temporarily failed")
                )
            }
        )
        registry.register(first)
        registry.register(second)
        val endpoints = InMemoryUtEndpointDirectory { clock }
        endpoints.put("node-recipient-01", endpoint("test.first"))
        endpoints.put("node-recipient-01", endpoint("test.second"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { clock }),
            localNodeId = "node-local-01",
            nowMs = { clock },
            acknowledgementTimeoutMs = 1_000L
        )
        val outbound = request(policy = DeliveryPolicy.FAILOVER)
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = clock))

        coordinator.dispatch(outbound.transferId)
        assertEquals(listOf("test.first"), store.get(outbound.transferId)!!.acceptedAdapterIds)

        clock += 1_001L
        first.status = AdapterStatus(AdapterAvailability.UNAVAILABLE, clock)
        val retry = coordinator.dispatchPending()
        assertTrue(retry.single() is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(1, second.sentFrames.size)
        assertEquals(listOf("test.first"), store.get(outbound.transferId)!!.acceptedAdapterIds)

        assertTrue(
            coordinator.handleReceipt(
                "test.first",
                outbound.transferId.value + "-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        assertEquals(TransferState.COMPLETED, store.get(outbound.transferId)!!.state)
    }

    @Test
    fun redundantPolicySendsToAllSuitableAdaptersAndAcceptsReceiptFromEither() = runBlocking {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("redundant-outbox"))
        val registry = UtAdapterRegistry()
        val first = adapter("test.a")
        val second = adapter("test.b")
        registry.register(first)
        registry.register(second)
        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put("node-recipient-01", endpoint("test.a"))
        endpoints.put("node-recipient-01", endpoint("test.b"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { now }),
            localNodeId = "node-local-01",
            nowMs = { now }
        )
        val outbound = request(policy = DeliveryPolicy.REDUNDANT)
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = now))

        val outcome = coordinator.dispatch(outbound.transferId)
        assertTrue(outcome is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(1, first.sentFrames.size)
        assertEquals(1, second.sentFrames.size)
        assertEquals(setOf("test.a", "test.b"), store.get(outbound.transferId)!!.acceptedAdapterIds.toSet())

        assertTrue(
            coordinator.handleReceipt(
                "test.a",
                outbound.transferId.value + "-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        assertEquals(TransferState.COMPLETED, store.get(outbound.transferId)!!.state)
    }

    @Test
    fun cancellationCallsAcceptedAdapterAndIsDurablyRecorded() = runBlocking {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("cancel-outbox"))
        val registry = UtAdapterRegistry()
        val sending = adapter("test.cancel")
        registry.register(sending)
        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put("node-recipient-01", endpoint("test.cancel"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { now }),
            localNodeId = "node-local-01",
            nowMs = { now }
        )
        val outbound = request()
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = now))
        coordinator.dispatch(outbound.transferId)

        assertTrue(coordinator.cancel(outbound.transferId))
        assertEquals(1, sending.cancelCalls)
        assertEquals(TransferState.CANCELLED, store.get(outbound.transferId)!!.state)
        assertFalse(coordinator.cancel(outbound.transferId))
    }

    @Test
    fun expiredTransferNeverReachesAdapter() = runBlocking {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("expired-outbox"))
        val registry = UtAdapterRegistry()
        val sending = adapter("test.expired")
        registry.register(sending)
        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put("node-recipient-01", endpoint("test.expired"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { now }),
            localNodeId = "node-local-01",
            nowMs = { now }
        )
        val outbound = request(expiresAtMs = now - 1L)
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = now))

        val result = coordinator.dispatch(outbound.transferId)
        assertTrue(result is DispatchOutcome.Failed)
        assertEquals(TransferState.EXPIRED, store.get(outbound.transferId)!!.state)
        assertTrue(sending.sentFrames.isEmpty())
    }

    @Test
    fun outboxPersistsRetryDeadlineAndAcceptedAdapterIds() {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("outbox-retry-metadata"))
        val outbound = request()
        val record = StoredTransfer(
            request = outbound,
            state = TransferState.WAITING_FOR_ACK,
            attemptCount = 2,
            updatedAtMs = now,
            selectedAdapterId = "test.adapter",
            nextAttemptAtMs = now + 15_000L,
            acceptedAdapterIds = listOf("test.adapter", "test.backup")
        )

        store.enqueue(record)
        val restored = store.get(outbound.transferId)!!
        assertEquals(now + 15_000L, restored.nextAttemptAtMs)
        assertEquals(listOf("test.adapter", "test.backup"), restored.acceptedAdapterIds)
        assertEquals(2, restored.attemptCount)
    }

    @Test
    fun acknowledgementTimeoutRetriesSameIdempotentFrame() = runBlocking {
        var clock = now
        val store = FileUtOutboxStore(temporaryFolder.newFolder("ack-timeout-outbox"))
        val registry = UtAdapterRegistry()
        val sending = adapter("test.ack-timeout")
        registry.register(sending)
        val endpoints = InMemoryUtEndpointDirectory { clock }
        endpoints.put("node-recipient-01", endpoint("test.ack-timeout"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { clock }),
            localNodeId = "node-local-01",
            nowMs = { clock },
            acknowledgementTimeoutMs = 1_000L
        )
        val outbound = request()
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = clock))

        coordinator.dispatch(outbound.transferId)
        val first = store.get(outbound.transferId)!!
        assertEquals(TransferState.WAITING_FOR_ACK, first.state)
        assertEquals(clock + 1_000L, first.nextAttemptAtMs)

        clock += 1_001L
        val retried = coordinator.dispatchPending()
        assertEquals(1, retried.size)
        assertTrue(retried.single() is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(2, sending.sentFrames.size)
        assertEquals(sending.sentFrames[0].frameId, sending.sentFrames[1].frameId)
        assertEquals(2, store.get(outbound.transferId)!!.attemptCount)

        assertTrue(
            coordinator.handleReceipt(
                "test.ack-timeout",
                outbound.transferId.value + "-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        assertEquals(TransferState.COMPLETED, store.get(outbound.transferId)!!.state)
    }

    @Test
    fun adapterEventStreamCanCompleteWaitingTransfer() = runBlocking {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("event-receipt-outbox"))
        val registry = UtAdapterRegistry()
        val sending = adapter("test.events")
        registry.register(sending)
        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put("node-recipient-01", endpoint("test.events"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { now }),
            localNodeId = "node-local-01",
            nowMs = { now }
        )
        val outbound = request()
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = now))

        coordinator.start(this)
        coordinator.dispatch(outbound.transferId)
        sending.events.emit(
            AdapterEvent.ReceiptObserved(
                frameId = outbound.transferId.value + "-0000",
                level = AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        delay(50L)

        assertEquals(TransferState.COMPLETED, store.get(outbound.transferId)!!.state)
        coordinator.stop()
    }

    @Test
    fun coordinatorFragmentsLargePayloadAndCountsOneAdapterAttempt() = runBlocking {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("fragmented-outbox"))
        val registry = UtAdapterRegistry()
        val sending = adapter("test.fragmented", maxFrameBytes = 1024)
        registry.register(sending)
        val endpoints = InMemoryUtEndpointDirectory { now }
        endpoints.put("node-recipient-01", endpoint("test.fragmented"))
        val coordinator = TransferCoordinator(
            store,
            registry,
            RoutePlanner(registry, endpoints, nowMs = { now }),
            localNodeId = "node-local-01",
            nowMs = { now }
        )
        val payload = ByteArray(1500) { (it % 251).toByte() }
        val outbound = request(id = "fragmented-transfer-01", payload = payload)
        store.enqueue(StoredTransfer(request = outbound, updatedAtMs = now))

        val outcome = coordinator.dispatch(outbound.transferId)
        assertTrue(outcome is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(3, sending.sentFrames.size)
        assertEquals(listOf(0, 1, 2), sending.sentFrames.map { it.chunkIndex })
        assertTrue(sending.sentFrames.all { it.chunkCount == 3 && it.payload.size <= 512 })
        assertEquals(
            payload.toList(),
            sending.sentFrames.sortedBy { it.chunkIndex }.flatMap { it.payload.toList() }
        )
        assertEquals(1, store.get(outbound.transferId)!!.attemptCount)
        assertEquals(listOf("test.fragmented"), store.get(outbound.transferId)!!.acceptedAdapterIds)

        assertTrue(
            coordinator.handleReceipt(
                "test.fragmented",
                outbound.transferId.value + "-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        assertEquals(TransferState.COMPLETED, store.get(outbound.transferId)!!.state)
    }

}
