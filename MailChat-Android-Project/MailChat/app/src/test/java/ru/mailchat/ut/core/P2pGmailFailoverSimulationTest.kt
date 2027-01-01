package ru.mailchat.ut.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.mailchat.ut.api.*
import java.util.concurrent.atomic.AtomicLong

class P2pGmailFailoverSimulationTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private class VirtualAdapter(
        id: String,
        family: TransportFamily,
        private val result: AdapterSendResult,
        availability: AdapterAvailability = AdapterAvailability.AVAILABLE
    ) : UtTransportAdapter {
        var sends = 0
        val transferIds = mutableListOf<String>()
        override val descriptor = AdapterDescriptor(
            adapterId = id,
            adapterVersion = 1,
            family = family,
            capabilities = TransportCapabilities(
                canSend = true,
                canReceive = true,
                supportsDiscovery = false,
                supportsPersistentSession = family == TransportFamily.IP_P2P,
                requiresInternet = family == TransportFamily.MAIL,
                requiresAccount = family == TransportFamily.MAIL,
                maxFrameBytes = 2_048,
                maxTransferBytes = 64 * 1024L,
                acknowledgementLevel = if (family == TransportFamily.MAIL)
                    AdapterAcknowledgementLevel.SERVICE_ACCEPTED
                else AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        private val status = AdapterStatus(availability, 1L)
        override suspend fun initialize(context: AdapterContext) = Unit
        override suspend fun getStatus() = status
        override suspend fun discover(request: DiscoveryRequest) = DiscoveryResult.NoEndpoints
        override suspend fun startReceiving() = Unit
        override suspend fun stopReceiving() = Unit
        override suspend fun send(endpoint: AdapterEndpoint, frame: UtFrame): AdapterSendResult {
            sends++
            transferIds += frame.transferId.value
            return result
        }
        override suspend fun cancel(frameId: String) = false
        override fun observeEvents(): Flow<AdapterEvent> = emptyFlow()
        override suspend fun shutdown() = Unit
    }

    private data class Run(
        val coordinator: TransferCoordinator,
        val outbox: FileUtOutboxStore,
        val transfer: OutboundTransfer,
        val p2p: VirtualAdapter,
        val gmail: VirtualAdapter,
        val clock: AtomicLong
    )

    private suspend fun createRun(
        p2pAvailability: AdapterAvailability = AdapterAvailability.AVAILABLE,
        p2pResult: AdapterSendResult = AdapterSendResult.Rejected(
            TransportError(TransportErrorCode.TEMPORARY, "simulated direct link loss")
        )
    ): Run {
        val clock = AtomicLong(1_800_000_000_000L)
        val outbox = FileUtOutboxStore(java.io.File(temporaryFolder.newFolder(), "outbox"))
        val registry = UtAdapterRegistry()
        val p2p = VirtualAdapter(
            "p2p.ip", TransportFamily.IP_P2P,
            p2pResult,
            p2pAvailability
        )
        val gmail = VirtualAdapter(
            "gmail", TransportFamily.MAIL,
            AdapterSendResult.Accepted("gmail-message-id")
        )
        // Register Gmail first to simulate the real registry order.
        registry.register(gmail)
        registry.register(p2p)
        val endpoints = InMemoryUtEndpointDirectory { clock.get() }
        endpoints.put("peer-node-0001", AdapterEndpoint("gmail", "peer-node-0001", "peer@example.com"))
        endpoints.put("peer-node-0001", AdapterEndpoint("p2p.ip", "peer-session", "192.0.2.10:5000"))
        val planner = RoutePlanner(registry, endpoints, nowMs = { clock.get() })
        val coordinator = TransferCoordinator(
            outbox = outbox,
            registry = registry,
            routePlanner = planner,
            localNodeId = "local-node-0001",
            nowMs = { clock.get() },
            retryBaseDelayMs = 1L,
            retryMaxDelayMs = 1L,
            acknowledgementTimeoutMs = 10L
        )
        val transfer = OutboundTransfer(
            transferId = TransferId("p2p-fallback-0001"),
            recipientNodeId = "peer-node-0001",
            payload = "same logical message".toByteArray(),
            createdAtMs = clock.get(),
            expiresAtMs = clock.get() + 10_000L,
            policy = DeliveryPolicy.FAILOVER
        )
        DefaultUtClient(outbox).submit(transfer)
        return Run(coordinator, outbox, transfer, p2p, gmail, clock)
    }

    @Test
    fun directLinkFailureImmediatelyFallsBackToGmailWithoutChangingTransferIdentity() = runBlocking {
        val run = createRun()
        val outcome = run.coordinator.dispatch(run.transfer.transferId)

        assertTrue(outcome is DispatchOutcome.Completed)
        assertEquals(1, run.p2p.sends)
        assertEquals(1, run.gmail.sends)
        assertEquals(run.p2p.transferIds.single(), run.gmail.transferIds.single())
        val stored = run.outbox.get(run.transfer.transferId)!!
        assertEquals(TransferState.COMPLETED, stored.state)
        assertEquals("gmail", stored.selectedAdapterId)
        assertEquals(listOf("gmail"), stored.acceptedAdapterIds)
    }

    @Test
    fun healthyDirectLinkCarriesTheMessageWithoutSendingAnExtraGmailCopy() = runBlocking {
        val run = createRun(
            p2pResult = AdapterSendResult.Accepted("peer-ack")
        )
        val outcome = run.coordinator.dispatch(run.transfer.transferId)

        assertTrue(outcome is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(1, run.p2p.sends)
        assertEquals(0, run.gmail.sends)
        assertTrue(
            run.coordinator.handleReceipt(
                "p2p.ip",
                "${run.transfer.transferId.value}-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        assertEquals(TransferState.COMPLETED, run.outbox.get(run.transfer.transferId)!!.state)
    }

    @Test
    fun lostPeerAcknowledgementAfterDirectSendFallsBackToGmailAfterTimeout() = runBlocking {
        val run = createRun(
            p2pResult = AdapterSendResult.Accepted("link-level-ack")
        )
        val first = run.coordinator.dispatch(run.transfer.transferId)
        assertTrue(first is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(1, run.p2p.sends)
        assertEquals(0, run.gmail.sends)

        // The direct data path disappears after its link-level ACK; no durable
        // PEER_UT_RECEIVED arrives. On the ACK deadline, FAILOVER must try Gmail.
        run.clock.addAndGet(11L)
        val second = run.coordinator.dispatch(run.transfer.transferId)

        assertTrue(second is DispatchOutcome.Completed)
        assertEquals(1, run.p2p.sends)
        assertEquals(1, run.gmail.sends)
        assertEquals(run.p2p.transferIds.single(), run.gmail.transferIds.single())
        assertEquals(TransferState.COMPLETED, run.outbox.get(run.transfer.transferId)!!.state)
        assertEquals("gmail", run.outbox.get(run.transfer.transferId)!!.selectedAdapterId)
    }

    @Test
    fun unavailableDirectLinkUsesGmailWithoutAttemptingP2p() = runBlocking {
        val run = createRun(AdapterAvailability.UNAVAILABLE)
        val outcome = run.coordinator.dispatch(run.transfer.transferId)

        assertTrue(outcome is DispatchOutcome.Completed)
        assertEquals(0, run.p2p.sends)
        assertEquals(1, run.gmail.sends)
        assertEquals(TransferState.COMPLETED, run.outbox.get(run.transfer.transferId)!!.state)
    }
}
