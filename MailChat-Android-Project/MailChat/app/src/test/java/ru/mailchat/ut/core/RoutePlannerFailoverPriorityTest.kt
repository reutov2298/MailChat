package ru.mailchat.ut.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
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
import ru.mailchat.ut.api.TransportCapabilities
import ru.mailchat.ut.api.TransportFamily
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.api.UtTransportAdapter

class RoutePlannerFailoverPriorityTest {
    private class AvailableAdapter(
        override val descriptor: AdapterDescriptor
    ) : UtTransportAdapter {
        override suspend fun initialize(context: AdapterContext) = Unit
        override suspend fun getStatus() = AdapterStatus(AdapterAvailability.AVAILABLE, 1L)
        override suspend fun discover(request: DiscoveryRequest) = DiscoveryResult.NoEndpoints
        override suspend fun startReceiving() = Unit
        override suspend fun stopReceiving() = Unit
        override suspend fun send(endpoint: AdapterEndpoint, frame: UtFrame) =
            AdapterSendResult.Accepted(frame.frameId)
        override suspend fun cancel(frameId: String) = false
        override fun observeEvents(): Flow<AdapterEvent> = emptyFlow()
        override suspend fun shutdown() = Unit
    }

    private fun adapter(id: String, family: TransportFamily) = AvailableAdapter(
        AdapterDescriptor(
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
    )

    @Test
    fun failoverPlanAlwaysAttemptsP2pBeforeGmail() = runBlocking {
        val registry = UtAdapterRegistry()
        val gmail = adapter("gmail", TransportFamily.MAIL)
        val p2p = adapter("p2p.ip", TransportFamily.IP_P2P)
        // Register Gmail first to prove that insertion order and alphabetical IDs
        // cannot cause a mail to be sent before an available direct path.
        registry.register(gmail)
        registry.register(p2p)
        val endpoints = InMemoryUtEndpointDirectory()
        endpoints.put("peer-node", AdapterEndpoint("gmail", "peer-node", "peer@example.com"))
        endpoints.put("peer-node", AdapterEndpoint("p2p.ip", "p2p-session", "192.0.2.10:5000"))
        val planner = RoutePlanner(registry, endpoints)
        val plan = planner.plan(
            OutboundTransfer(
                recipientNodeId = "peer-node",
                payload = byteArrayOf(1, 2, 3),
                policy = DeliveryPolicy.FAILOVER
            )
        )

        assertEquals(listOf("p2p.ip", "gmail"), plan.candidates.map { it.adapter.descriptor.adapterId })
    }
}
