package ru.mailchat.ut

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.mailchat.ut.api.*
import ru.mailchat.ut.core.*

class UtRuntimeTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private val now = 1_800_000_000_000L

    private class FakeAdapter(
        private val acknowledgementLevel: AdapterAcknowledgementLevel = AdapterAcknowledgementLevel.PEER_UT_RECEIVED,
        private val consumePersisted: Boolean = false,
        private val receiptForConsumed: Boolean = true,
        private val afterReceipt: (String, AdapterAcknowledgementLevel) -> Unit = { _, _ -> }
    ) : UtTransportAdapter {
        val receipts = mutableListOf<Pair<String, AdapterAcknowledgementLevel>>()
        val persistedFrames = mutableListOf<String>()
        var observeSubscriptions = 0
        override val descriptor = AdapterDescriptor(
            "adapter.test", 1, TransportFamily.IP_P2P,
            TransportCapabilities(
                canSend = true, canReceive = true, supportsDiscovery = false,
                supportsPersistentSession = true, requiresInternet = false,
                requiresAccount = false, maxFrameBytes = 1024,
                acknowledgementLevel = acknowledgementLevel
            )
        )
        override suspend fun initialize(context: AdapterContext) = Unit
        override suspend fun getStatus() = AdapterStatus(AdapterAvailability.AVAILABLE, 1L)
        override suspend fun discover(request: DiscoveryRequest) = DiscoveryResult.NoEndpoints
        override suspend fun startReceiving() = Unit
        override suspend fun stopReceiving() = Unit
        override suspend fun send(endpoint: AdapterEndpoint, frame: UtFrame) = AdapterSendResult.Accepted()
        override suspend fun cancel(frameId: String) = false
        override suspend fun onIncomingPersisted(endpoint: AdapterEndpoint, frame: UtFrame): Boolean {
            persistedFrames += frame.frameId
            return consumePersisted
        }
        override suspend fun shouldSendReceiptForConsumedTransfer(
            endpoint: AdapterEndpoint,
            frame: UtFrame
        ): Boolean = receiptForConsumed

        override suspend fun sendReceipt(
            endpoint: AdapterEndpoint,
            frameId: String,
            level: AdapterAcknowledgementLevel
        ): Boolean {
            afterReceipt(frameId, level)
            receipts += frameId to level
            return true
        }
        override fun observeEvents(): Flow<AdapterEvent> = flow {
            observeSubscriptions++
            awaitCancellation()
        }
        override suspend fun shutdown() = Unit
    }

    private data class Fixture(
        val runtime: UtRuntime,
        val adapter: FakeAdapter,
        val inbox: UtInboxStore,
        val endpoint: AdapterEndpoint
    )

    private fun fixture(
        authenticated: Boolean = true,
        dispatchScheduler: UtDispatchScheduler = NoOpUtDispatchScheduler,
        acknowledgementLevel: AdapterAcknowledgementLevel = AdapterAcknowledgementLevel.PEER_UT_RECEIVED,
        consumePersisted: Boolean = false,
        receiptForConsumed: Boolean = true,
        inboxOverride: UtInboxStore? = null
    ): Fixture {
        val root = temporaryFolder.newFolder()
        val outbox = FileUtOutboxStore(java.io.File(root, "outbox"))
        val inbox: UtInboxStore = inboxOverride ?: FileUtInboxStore(java.io.File(root, "inbox"))
        val dedup = FileDeduplicationStore(java.io.File(root, "dedup"))
        val registry = UtAdapterRegistry()
        lateinit var adapter: FakeAdapter
        adapter = FakeAdapter(acknowledgementLevel, consumePersisted, receiptForConsumed) { _, _ -> assertEquals(1, inbox.countPending()) }
        registry.register(adapter)
        val endpoints = InMemoryUtEndpointDirectory()
        val planner = RoutePlanner(registry, endpoints)
        val coordinator = TransferCoordinator(outbox, registry, planner, "node-local-0001")
        val client = DefaultUtClient(outbox)
        val processor = UtInboundProcessor("node-local-0001", FrameReassembler(), inbox, dedup, clock = { now })
        val runtime = UtRuntime(
            client, coordinator, registry, inbox, processor,
            UtInboundAuthenticator { _, _, _, _ -> authenticated },
            dispatchScheduler
        )
        return Fixture(
            runtime, adapter, inbox,
            AdapterEndpoint("adapter.test", "peer-1", "opaque-endpoint")
        )
    }

    private fun frames(): List<UtFrame> {
        val transfer = OutboundTransfer(
            transferId = TransferId("runtime-test-01"),
            recipientNodeId = "node-local-0001",
            payload = ByteArray(1500) { (it % 127).toByte() },
            createdAtMs = now,
            expiresAtMs = now + 60_000
        )
        return FrameFragmenter().fragment(transfer, "node-peer-0001", 700)
    }


    @Test fun runtimeOwnsExactlyOneAdapterEventSubscription() = runBlocking {
        val f = fixture()
        f.runtime.start(AdapterContext(android.content.ContextWrapper(null)))
        try {
            assertEquals(1, f.adapter.observeSubscriptions)
        } finally {
            f.runtime.stop()
        }
    }

    private class FailOnceInboxStore(private val delegate: UtInboxStore) : UtInboxStore {
        private var shouldFail = true
        override fun persist(transfer: IncomingTransfer): InboxPersistResult {
            if (shouldFail) {
                shouldFail = false
                throw java.io.IOException("simulated durable Inbox write failure")
            }
            return delegate.persist(transfer)
        }
        override fun get(senderNodeId: String, transferId: TransferId) =
            delegate.get(senderNodeId, transferId)
        override fun listPending(limit: Int) = delegate.listPending(limit)
        override fun markDelivered(senderNodeId: String, transferId: TransferId) =
            delegate.markDelivered(senderNodeId, transferId)
        override fun countPending() = delegate.countPending()
    }

    @Test fun runtimeDoesNotReceiptUntilInboxWriteRetryCommitsDurably() = runBlocking {
        val root = temporaryFolder.newFolder()
        val durableInbox = FileUtInboxStore(java.io.File(root, "inbox"))
        val failingInbox = FailOnceInboxStore(durableInbox)
        val f = fixture(inboxOverride = failingInbox)
        val parts = frames()

        parts.dropLast(1).forEach { frame ->
            assertEquals(InboundResult.Incomplete, f.runtime.handleIncomingFrame("adapter.test", f.endpoint, frame))
        }
        val failedCommit = f.runtime.handleIncomingFrame("adapter.test", f.endpoint, parts.last())
        assertEquals("failed Inbox write must not be reported as a persisted transfer", InboundResult.Incomplete, failedCommit)
        assertEquals("failed durable write must leave Inbox empty", 0, f.inbox.countPending())
        assertTrue("UT must not send PEER_UT_RECEIVED after failed durable write", f.adapter.receipts.isEmpty())

        var retryResult: InboundResult = InboundResult.Incomplete
        parts.forEach { frame ->
            retryResult = f.runtime.handleIncomingFrame("adapter.test", f.endpoint, frame)
        }
        assertTrue("retry should persist the complete transfer", retryResult is InboundResult.Persisted)
        assertEquals("successful retry must create exactly one Inbox record", 1, f.inbox.countPending())
        assertEquals("receipt must be emitted only after the successful retry", 1, f.adapter.receipts.size)
        assertEquals(
            "${parts.first().transferId.value}-0000",
            f.adapter.receipts.single().first
        )
    }

    @Test fun runtimeSendsPeerReceiptOnlyAfterCompleteInboxCommit() = runBlocking {
        val f = fixture()
        val parts = frames()
        parts.dropLast(1).forEach { frame ->
            assertEquals(InboundResult.Incomplete, f.runtime.handleIncomingFrame("adapter.test", f.endpoint, frame))
        }
        assertTrue(f.adapter.receipts.isEmpty())
        assertEquals(0, f.inbox.countPending())

        val final = f.runtime.handleIncomingFrame("adapter.test", f.endpoint, parts.last())
        assertTrue(final is InboundResult.Persisted)
        assertEquals(1, f.inbox.countPending())
        assertEquals(listOf("${parts.first().transferId.value}-0000"), f.adapter.persistedFrames)
        assertEquals(
            listOf("${parts.first().transferId.value}-0000" to AdapterAcknowledgementLevel.PEER_UT_RECEIVED),
            f.adapter.receipts
        )
    }

    @Test fun adapterConsumedControlTransferIsMarkedDeliveredWithoutGenericReceipt() = runBlocking {
        val f = fixture(consumePersisted = true, receiptForConsumed = false)
        val parts = frames()
        var result: InboundResult = InboundResult.Incomplete
        parts.forEach { frame ->
            result = f.runtime.handleIncomingFrame("adapter.test", f.endpoint, frame)
        }

        assertTrue(result is InboundResult.Persisted)
        assertEquals(0, f.inbox.countPending())
        assertEquals(listOf("${parts.first().transferId.value}-0000"), f.adapter.persistedFrames)
        assertTrue(f.adapter.receipts.isEmpty())
    }

    @Test fun consumedControlTransferCanRequestReceiptWhenItHasNoSignedAckOfItsOwn() = runBlocking {
        val f = fixture(consumePersisted = true, receiptForConsumed = true)
        val parts = frames()
        var result: InboundResult = InboundResult.Incomplete
        parts.forEach { frame ->
            result = f.runtime.handleIncomingFrame("adapter.test", f.endpoint, frame)
        }

        assertTrue(result is InboundResult.Persisted)
        assertEquals(0, f.inbox.countPending())
        assertEquals(1, f.adapter.receipts.size)
    }

    @Test fun runtimeDoesNotSendPeerReceiptForServiceAcceptedAdapter() = runBlocking {
        val f = fixture(acknowledgementLevel = AdapterAcknowledgementLevel.SERVICE_ACCEPTED)
        val frame = UtFrame(
            protocolVersion = 1,
            transferId = TransferId("runtime-service-accepted"),
            frameId = "runtime-service-accepted-0000",
            senderNodeId = "peer-1",
            recipientNodeId = "node-local-0001",
            createdAtMs = now,
            expiresAtMs = now + 60_000L,
            chunkIndex = 0,
            chunkCount = 1,
            payload = byteArrayOf(1, 2, 3)
        )

        val result = f.runtime.handleIncomingFrame("adapter.test", f.endpoint, frame)
        assertTrue(result is InboundResult.Persisted)
        assertEquals(1, f.inbox.countPending())
        assertTrue(f.adapter.receipts.isEmpty())
    }

    @Test fun runtimeRejectsUnauthenticatedSenderWithoutPersistenceOrReceipt() = runBlocking {
        val f = fixture(authenticated = false)
        val parts = frames()
        var result: InboundResult = InboundResult.Incomplete
        parts.forEach { frame ->
            result = f.runtime.handleIncomingFrame("adapter.test", f.endpoint, frame)
        }
        assertEquals(InboundResult.AuthenticationRejected, result)
        assertEquals(0, f.inbox.countPending())
        assertTrue(f.adapter.receipts.isEmpty())
    }

    @Test fun runtimeRejectsEndpointAdapterMismatch() = runBlocking {
        val f = fixture()
        val result = f.runtime.handleIncomingFrame(
            "adapter.test", f.endpoint.copy(adapterId = "adapter.other"), frames().first()
        )
        assertEquals(InboundResult.Incomplete, result)
        assertEquals(0, f.inbox.countPending())
        assertTrue(f.adapter.receipts.isEmpty())
    }

    private class RecordingDispatchScheduler : UtDispatchScheduler {
        val scheduled = mutableListOf<Pair<TransferId, Long>>()
        val cancelled = mutableListOf<TransferId>()
        override fun enqueue(transferId: TransferId, delayMs: Long, replaceExisting: Boolean) {
            scheduled += transferId to delayMs
        }
        override fun cancel(transferId: TransferId) {
            cancelled += transferId
        }
    }

    @Test fun submitSchedulesDurableBackgroundDispatch() = runBlocking {
        val scheduler = RecordingDispatchScheduler()
        val f = fixture(dispatchScheduler = scheduler)
        val transfer = OutboundTransfer(
            transferId = TransferId("runtime-schedule-01"),
            recipientNodeId = "node-peer-0001",
            payload = byteArrayOf(1, 2, 3),
            createdAtMs = now,
            expiresAtMs = now + 60_000L
        )

        assertEquals(transfer.transferId, f.runtime.submit(transfer))
        assertEquals(listOf(transfer.transferId to 0L), scheduler.scheduled)
    }

    @Test fun startupRecoverySchedulesRetryDeadlineFromDurableOutbox() = runBlocking {
        val scheduler = RecordingDispatchScheduler()
        val f = fixture(dispatchScheduler = scheduler)
        val transfer = OutboundTransfer(
            transferId = TransferId("runtime-recovery-01"),
            recipientNodeId = "node-peer-0001",
            payload = byteArrayOf(4, 5, 6),
            createdAtMs = now,
            expiresAtMs = now + 60_000L
        )
        f.runtime.submit(transfer)
        f.runtime.start(AdapterContext(android.content.ContextWrapper(null)))
        try {
            assertEquals(2, scheduler.scheduled.size)
            assertEquals(transfer.transferId, scheduler.scheduled.last().first)
            assertEquals(0L, scheduler.scheduled.last().second)
            f.runtime.dispatchFromWorker(transfer.transferId)
            assertEquals(3, scheduler.scheduled.size)
            assertTrue(scheduler.scheduled.last().second > 0L)
        } finally {
            f.runtime.stop()
        }
    }


    @Test fun userCancellationRemovesScheduledDispatchWork() = runBlocking {
        val scheduler = RecordingDispatchScheduler()
        val f = fixture(dispatchScheduler = scheduler)
        val transfer = OutboundTransfer(
            transferId = TransferId("runtime-cancel-01"),
            recipientNodeId = "node-peer-0001",
            payload = byteArrayOf(7, 8, 9),
            createdAtMs = now,
            expiresAtMs = now + 60_000L
        )
        f.runtime.submit(transfer)

        assertTrue(f.runtime.cancel(transfer.transferId))
        assertEquals(listOf(transfer.transferId), scheduler.cancelled)
    }


    @Test fun incomingFlowReplaysDurableInboxAfterRuntimeWasNotSubscribed() = runBlocking {
        val f = fixture()
        val parts = frames()
        parts.forEach { frame ->
            f.runtime.handleIncomingFrame("adapter.test", f.endpoint, frame)
        }

        val replayed = withTimeout(1_000L) { f.runtime.incomingTransfers().first() }
        assertEquals(parts.first().transferId, replayed.transferId)
        assertEquals(parts.first().senderNodeId, replayed.senderNodeId)
        assertEquals(1500, replayed.payload.size)
    }

    @Test fun incomingFlowReceivesLiveTransferWithoutReplayGap() = runBlocking {
        val f = fixture()
        val incoming = async { f.runtime.incomingTransfers().first() }
        delay(25L)
        val parts = frames()
        parts.forEach { frame ->
            f.runtime.handleIncomingFrame("adapter.test", f.endpoint, frame)
        }

        val received = withTimeout(1_000L) { incoming.await() }
        assertEquals(parts.first().transferId, received.transferId)
        assertEquals(1500, received.payload.size)
    }

    @Test fun retransmittedAuthenticatedTransferDoesNotCreateDuplicateInboxEntry() = runBlocking {
        val f = fixture()
        val parts = frames()

        parts.forEach { frame ->
            f.runtime.handleIncomingFrame("adapter.test", f.endpoint, frame)
        }
        assertEquals(1, f.inbox.countPending())
        assertEquals(1, f.adapter.receipts.size)

        var retryResult: InboundResult = InboundResult.Incomplete
        parts.forEach { frame ->
            retryResult = f.runtime.handleIncomingFrame("adapter.test", f.endpoint, frame)
        }

        assertTrue(retryResult is InboundResult.Persisted)
        assertTrue((retryResult as InboundResult.Persisted).duplicate)
        assertEquals("A retransmission must not create a second Inbox item", 1, f.inbox.countPending())
        assertEquals("A retransmission must receive a fresh durable-delivery receipt", 2, f.adapter.receipts.size)
        assertEquals(
            parts.first().frameId,
            f.adapter.receipts.first().first
        )
        assertEquals(
            f.adapter.receipts.first(),
            f.adapter.receipts.last()
        )
    }

}
