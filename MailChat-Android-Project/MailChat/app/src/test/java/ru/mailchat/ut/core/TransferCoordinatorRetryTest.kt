package ru.mailchat.ut.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.mailchat.ut.api.*

class TransferCoordinatorRetryTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private class AcousticFakeAdapter : UtTransportAdapter {
        val sentFrameIds = mutableListOf<String>()
        override val descriptor = AdapterDescriptor(
            adapterId = "audio.acoustic.dmt.ofdm",
            adapterVersion = 1,
            family = TransportFamily.ACOUSTIC,
            capabilities = TransportCapabilities(
                canSend = true, canReceive = true, supportsDiscovery = false,
                supportsPersistentSession = true, requiresInternet = false,
                requiresAccount = false, maxFrameBytes = 4096,
                acknowledgementLevel = AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        override suspend fun initialize(context: AdapterContext) = Unit
        override suspend fun getStatus() = AdapterStatus(AdapterAvailability.AVAILABLE, 1L)
        override suspend fun discover(request: DiscoveryRequest) = DiscoveryResult.NoEndpoints
        override suspend fun startReceiving() = Unit
        override suspend fun stopReceiving() = Unit
        override suspend fun send(endpoint: AdapterEndpoint, frame: UtFrame): AdapterSendResult {
            sentFrameIds += frame.frameId
            return AdapterSendResult.Accepted()
        }
        override suspend fun cancel(frameId: String) = false
        override fun observeEvents() = kotlinx.coroutines.flow.emptyFlow<AdapterEvent>()
        override suspend fun shutdown() = Unit
    }

    private data class Fixture(
        val coordinator: TransferCoordinator,
        val adapter: AcousticFakeAdapter,
        val outbox: FileUtOutboxStore,
        val transfer: OutboundTransfer,
        val now: () -> Long,
        val advanceTo: (Long) -> Unit
    )

    private suspend fun fixture(): Fixture {
        var clock = 1_800_000_000_000L
        val root = temporaryFolder.newFolder()
        val outbox = FileUtOutboxStore(java.io.File(root, "outbox"))
        val registry = UtAdapterRegistry()
        val adapter = AcousticFakeAdapter()
        registry.register(adapter)
        val endpoints = InMemoryUtEndpointDirectory { clock }
        endpoints.put(
            "peer-node-0001",
            AdapterEndpoint(adapter.descriptor.adapterId, "peer-endpoint", "opaque-peer")
        )
        val planner = RoutePlanner(registry, endpoints, nowMs = { clock })
        val coordinator = TransferCoordinator(
            outbox = outbox,
            registry = registry,
            routePlanner = planner,
            localNodeId = "local-node-0001",
            nowMs = { clock },
            retryBaseDelayMs = 1L,
            retryMaxDelayMs = 1L,
            acknowledgementTimeoutMs = 10L,
            maxAttemptsByAdapter = mapOf(adapter.descriptor.adapterId to 3)
        )
        val transfer = OutboundTransfer(
            transferId = TransferId("acoustic-retry-0001"),
            recipientNodeId = "peer-node-0001",
            payload = byteArrayOf(1, 2, 3, 4),
            createdAtMs = clock,
            expiresAtMs = clock + 10_000L,
            policy = DeliveryPolicy.SINGLE,
            preferredAdapterId = adapter.descriptor.adapterId
        )
        DefaultUtClient(outbox).submit(transfer)
        return Fixture(coordinator, adapter, outbox, transfer, { clock }, { clock = it })
    }

    @Test fun acousticTransferStopsAfterExactlyThreeAttemptsWithStableFrameId() = runBlocking {
        val f = fixture()

        repeat(3) { index ->
            val outcome = f.coordinator.dispatch(f.transfer.transferId)
            assertTrue("attempt ${index + 1} should wait for peer receipt", outcome is DispatchOutcome.WaitingForAcknowledgement)
            assertEquals(index + 1, f.outbox.get(f.transfer.transferId)!!.attemptCount)
            if (index < 2) {
                f.advanceTo(f.outbox.get(f.transfer.transferId)!!.nextAttemptAtMs!!)
            }
        }

        assertEquals(3, f.adapter.sentFrameIds.size)
        assertEquals(1, f.adapter.sentFrameIds.distinct().size)
        assertEquals("${f.transfer.transferId.value}-0000", f.adapter.sentFrameIds.first())

        f.advanceTo(f.outbox.get(f.transfer.transferId)!!.nextAttemptAtMs!!)
        val finalOutcome = f.coordinator.dispatch(f.transfer.transferId)
        assertTrue(finalOutcome is DispatchOutcome.Failed)
        assertEquals(3, f.adapter.sentFrameIds.size)
        assertEquals(3, f.outbox.get(f.transfer.transferId)!!.attemptCount)
        assertEquals(TransferState.FAILED, f.outbox.get(f.transfer.transferId)!!.state)
    }

    @Test fun peerReceiptAfterFirstAttemptCancelsAllFurtherAcousticRetries() = runBlocking {
        val f = fixture()
        val firstOutcome = f.coordinator.dispatch(f.transfer.transferId)
        assertTrue(firstOutcome is DispatchOutcome.WaitingForAcknowledgement)
        assertEquals(1, f.adapter.sentFrameIds.size)

        assertTrue(
            f.coordinator.handleReceipt(
                f.adapter.descriptor.adapterId,
                "${f.transfer.transferId.value}-0000",
                AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        f.advanceTo(f.now() + 60_000L)

        val outcome = f.coordinator.dispatch(f.transfer.transferId)
        assertTrue(outcome is DispatchOutcome.Skipped)
        assertEquals(1, f.adapter.sentFrameIds.size)
        assertEquals(TransferState.COMPLETED, f.outbox.get(f.transfer.transferId)!!.state)
        assertNull(f.outbox.get(f.transfer.transferId)!!.nextAttemptAtMs)
    }
}
