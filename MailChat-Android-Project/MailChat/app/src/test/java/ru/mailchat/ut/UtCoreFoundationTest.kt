package ru.mailchat.ut

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.mailchat.ut.api.AdapterContext
import ru.mailchat.ut.api.AdapterDescriptor
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.AdapterEvent
import ru.mailchat.ut.api.AdapterSendResult
import ru.mailchat.ut.api.AdapterStatus
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.AdapterAvailability
import ru.mailchat.ut.api.DeliveryPolicy
import ru.mailchat.ut.api.DiscoveryRequest
import ru.mailchat.ut.api.DiscoveryResult
import ru.mailchat.ut.api.OutboundTransfer
import ru.mailchat.ut.api.StoredTransfer
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.TransferPriority
import ru.mailchat.ut.api.TransferState
import ru.mailchat.ut.api.TransportCapabilities
import ru.mailchat.ut.api.TransportFamily
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.api.UtTransportAdapter
import ru.mailchat.ut.core.DefaultUtClient
import ru.mailchat.ut.core.EnqueueResult
import ru.mailchat.ut.core.FileUtOutboxStore
import ru.mailchat.ut.core.UtAdapterRegistry
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

class UtCoreFoundationTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val now = 1_800_000_000_000L

    private fun request(
        id: String = "transfer-0001",
        payload: ByteArray = byteArrayOf(1, 2, 3)
    ) = OutboundTransfer(
        transferId = TransferId(id),
        recipientNodeId = "node-peer-0001",
        payload = payload,
        createdAtMs = now,
        expiresAtMs = now + 60_000L,
        priority = TransferPriority.NORMAL,
        policy = DeliveryPolicy.AUTO
    )

    @Test
    fun outboxPersistsOpaquePayloadAcrossStoreInstances() {
        val directory = temporaryFolder.newFolder("outbox-persist")
        val original = StoredTransfer(
            request = request(payload = byteArrayOf(0, 10, -1, 42)),
            state = TransferState.QUEUED,
            updatedAtMs = now
        )

        assertEquals(EnqueueResult.INSERTED, FileUtOutboxStore(directory).enqueue(original))

        val restored = FileUtOutboxStore(directory).get(original.request.transferId)
        assertNotNull(restored)
        assertEquals(original.request.transferId, restored!!.request.transferId)
        assertEquals(original.request.recipientNodeId, restored.request.recipientNodeId)
        assertArrayEquals(original.request.payload, restored.request.payload)
        assertEquals(TransferState.QUEUED, restored.state)
    }

    @Test
    fun enqueueIsIdempotentButRejectsTransferIdCollision() {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("outbox-idempotency"))
        val original = StoredTransfer(request = request(), updatedAtMs = now)

        assertEquals(EnqueueResult.INSERTED, store.enqueue(original))
        assertEquals(EnqueueResult.ALREADY_EXISTS, store.enqueue(original))
        assertEquals(1, store.count())

        val conflicting = original.copy(
            request = original.request.copy(payload = byteArrayOf(9, 9, 9))
        )
        var rejected = false
        try {
            store.enqueue(conflicting)
        } catch (_: IllegalStateException) {
            rejected = true
        }
        assertTrue(rejected)
        assertEquals(1, store.count())
    }

    @Test
    fun terminalTransfersAreExcludedFromPendingQueue() {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("outbox-terminal"))
        val queued = StoredTransfer(request = request(), updatedAtMs = now)
        val cancelled = queued.copy(state = TransferState.CANCELLED)

        store.enqueue(queued)
        assertTrue(store.update(cancelled))

        assertTrue(store.listPending().isEmpty())
        assertEquals(1, store.count())
        assertTrue(store.delete(queued.request.transferId))
        assertEquals(0, store.count())
    }

    @Test
    fun clientPersistsBeforeReturningAndSupportsCancellation() = runBlocking {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("client-outbox"))
        val client = DefaultUtClient(store) { now }
        val outbound = request(payload = byteArrayOf(11, 12, 13))

        val id = client.submit(outbound)
        assertEquals(outbound.transferId, id)

        val persisted = store.get(id)
        assertNotNull(persisted)
        assertEquals(TransferState.QUEUED, persisted!!.state)
        assertArrayEquals(outbound.payload, persisted.request.payload)

        val firstEvent = client.transferEvents().first()
        assertEquals(id, (firstEvent as ru.mailchat.ut.api.TransferEvent.StateChanged).transferId)

        assertTrue(client.cancel(id))
        assertEquals(TransferState.CANCELLED, store.get(id)!!.state)
        assertFalse(client.cancel(id))
        assertTrue(client.pendingTransfers().isEmpty())
    }

    @Test
    fun clientRejectsExpiredAndInvalidSingleRouteRequests() = runBlocking {
        val store = FileUtOutboxStore(temporaryFolder.newFolder("client-validation"))
        val client = DefaultUtClient(store) { now }

        var expiredRejected = false
        try {
            client.submit(request(id = "transfer-expired").copy(expiresAtMs = now))
        } catch (_: IllegalArgumentException) {
            expiredRejected = true
        }
        assertTrue(expiredRejected)

        var singleRejected = false
        try {
            client.submit(request(id = "transfer-single").copy(policy = DeliveryPolicy.SINGLE))
        } catch (_: IllegalArgumentException) {
            singleRejected = true
        }
        assertTrue(singleRejected)
        assertEquals(0, store.count())
    }

    @Test
    fun registryRejectsDuplicateAdapterIdsAndExposesDescriptors() {
        val registry = UtAdapterRegistry()
        val adapter = TestAdapter("test.ip")

        registry.register(adapter)
        assertEquals(1, registry.size())
        assertNotNull(registry.get("test.ip"))
        assertEquals("test.ip", registry.descriptors().single().adapterId)

        var duplicateRejected = false
        try {
            registry.register(TestAdapter("test.ip"))
        } catch (_: IllegalStateException) {
            duplicateRejected = true
        }
        assertTrue(duplicateRejected)
        assertEquals(1, registry.size())
    }

    private class TestAdapter(
        override val descriptor: AdapterDescriptor
    ) : UtTransportAdapter {
        constructor(adapterId: String) : this(
            AdapterDescriptor(
                adapterId = adapterId,
                adapterVersion = 1,
                family = TransportFamily.IP_P2P,
                capabilities = TransportCapabilities(
                    canSend = true,
                    canReceive = true,
                    supportsDiscovery = true,
                    supportsPersistentSession = true,
                    requiresInternet = false,
                    requiresAccount = false,
                    maxFrameBytes = 1024,
                    acknowledgementLevel = AdapterAcknowledgementLevel.PEER_UT_RECEIVED
                )
            )
        )

        override suspend fun initialize(context: AdapterContext) = Unit

        override suspend fun getStatus() = AdapterStatus(
            availability = AdapterAvailability.AVAILABLE,
            checkedAtMs = System.currentTimeMillis()
        )

        override suspend fun discover(request: DiscoveryRequest): DiscoveryResult =
            DiscoveryResult.NoEndpoints

        override suspend fun startReceiving() = Unit

        override suspend fun stopReceiving() = Unit

        override suspend fun send(
            endpoint: AdapterEndpoint,
            frame: UtFrame
        ): AdapterSendResult = AdapterSendResult.Accepted()

        override suspend fun cancel(frameId: String): Boolean = false

        override fun observeEvents(): Flow<AdapterEvent> = emptyFlow()

        override suspend fun shutdown() = Unit
    }
}
