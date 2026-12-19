package ru.mailchat.ut.adapters.p2p

import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import com.google.gson.Gson
import com.google.gson.JsonObject
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest
import ru.mailchat.ut.adapters.UtFrameWireCodec
import ru.mailchat.ut.api.*

class IpP2pAdapterTest {
    private class Bridge : IpP2pSessionBridge {
        val sessions = mutableListOf<IpP2pSession>()
        val handlers = linkedMapOf<String, suspend (String, String, ByteArray) -> Boolean>()
        val sent = mutableListOf<Triple<String, String, ByteArray>>()
        override fun authenticatedSessions() = sessions.toList()
        override fun registerHandler(
            sessionId: String,
            handler: suspend (kind: String, messageId: String, payload: ByteArray) -> Boolean
        ): Boolean {
            if (sessions.none { it.sessionId == sessionId }) return false
            handlers[sessionId] = handler
            return true
        }
        override fun unregisterHandler(sessionId: String) { handlers.remove(sessionId) }
        override suspend fun send(sessionId: String, kind: String, messageId: String, payload: ByteArray): Boolean {
            if (sessions.none { it.sessionId == sessionId }) return false
            sent += Triple(sessionId, kind, payload)
            return true
        }
        suspend fun deliver(sessionId: String, kind: String, messageId: String, payload: ByteArray): Boolean =
            handlers[sessionId]?.invoke(kind, messageId, payload) ?: false
    }

    private val local = "ed25519:" + "a".repeat(64)
    private val peer1 = "ed25519:" + "b".repeat(64)
    private val peer2 = "ed25519:" + "c".repeat(64)

    private fun stableMessageId(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return "ut-" + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun frame(sender: String = local, recipient: String = peer1) = UtFrame(
        1, TransferId("p2p-ut-0001"), "p2p-ut-0001-0000",
        sender, recipient, 1_800_000_000_000L, 1_800_000_060_000L,
        0, 1, byteArrayOf(0, -1, 12, 33)
    )

    @Test fun discoversAndKeepsTwoIndependentAuthenticatedSessions() = runBlocking {
        val bridge = Bridge().apply {
            sessions += IpP2pSession("session-peer-0001", peer1, "peer1@example.com")
            sessions += IpP2pSession("session-peer-0002", peer2, "peer2@example.com")
        }
        val adapter = IpP2pAdapter(local, bridge, sessionScanIntervalMs = 100L)
        adapter.initialize(AdapterContext(ContextWrapper(null)))
        adapter.startReceiving()
        delay(150L)

        val discovered1 = adapter.discover(DiscoveryRequest(peer1)) as DiscoveryResult.Found
        val discovered2 = adapter.discover(DiscoveryRequest(peer2)) as DiscoveryResult.Found
        assertEquals("session-peer-0001", discovered1.endpoints.single().endpointId)
        assertEquals("session-peer-0002", discovered2.endpoints.single().endpointId)
        assertEquals(setOf("session-peer-0001", "session-peer-0002"), bridge.handlers.keys)

        bridge.unregisterHandler("session-peer-0002")
        delay(150L)
        assertTrue("Adapter must restore a handler after the same session is reconfigured",
            bridge.handlers.containsKey("session-peer-0002"))

        bridge.sessions.removeAt(0)
        delay(150L)
        assertFalse(bridge.handlers.containsKey("session-peer-0001"))
        assertTrue(bridge.handlers.containsKey("session-peer-0002"))
        adapter.shutdown()
    }

    @Test fun sendsFrameAndReceivesPeerFrameAndReceipt() = runBlocking {
        val bridge = Bridge().apply {
            sessions += IpP2pSession("session-peer-0001", peer1, "peer1@example.com")
        }
        val adapter = IpP2pAdapter(local, bridge, sessionScanIntervalMs = 100L)
        adapter.initialize(AdapterContext(ContextWrapper(null)))
        adapter.startReceiving()
        delay(120L)
        val endpoint = AdapterEndpoint(IpP2pAdapter.ADAPTER_ID, "session-peer-0001", "peer1@example.com")
        val outbound = frame()
        assertTrue(adapter.send(endpoint, outbound) is AdapterSendResult.Accepted)
        assertEquals(IpP2pAdapter.KIND_FRAME, bridge.sent.single().second)
        assertTrue(adapter.sendReceipt(endpoint, outbound.frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED))
        assertEquals(IpP2pAdapter.KIND_RECEIPT, bridge.sent.last().second)

        val incoming = frame(sender = peer1, recipient = local)
        val incomingWire = UtFrameWireCodec.encode(incoming)
        assertFalse(bridge.deliver(
            "session-peer-0001", IpP2pAdapter.KIND_FRAME, "wrong-link-id", incomingWire
        ))
        val receiveDiagnostic = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2_000L) {
                adapter.observeEvents().first {
                    it is AdapterEvent.Diagnostic && it.code == "p2p_ut_frame_received"
                } as AdapterEvent.Diagnostic
            }
        }
        val received = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2_000L) { adapter.observeEvents().first { it is AdapterEvent.IncomingFrame } as AdapterEvent.IncomingFrame }
        }
        assertTrue(bridge.deliver(
            "session-peer-0001", IpP2pAdapter.KIND_FRAME,
            stableMessageId(incoming.frameId), incomingWire
        ))
        val diagnostic = receiveDiagnostic.await()
        assertEquals(incoming.transferId.value, diagnostic.attributes["transferId"])
        val event = received.await()
        assertEquals(incoming.transferId, event.frame.transferId)
        assertEquals("session-peer-0001", event.endpoint.endpointId)

        val receiptPayload = Gson().toJson(JsonObject().apply {
            addProperty("frameId", outbound.frameId)
            addProperty("level", AdapterAcknowledgementLevel.PEER_UT_RECEIVED.name)
            addProperty("senderNodeId", peer1)
            addProperty("recipientNodeId", local)
        }).toByteArray()
        assertFalse(bridge.deliver(
            "session-peer-0001", IpP2pAdapter.KIND_RECEIPT, "wrong-receipt-id", receiptPayload
        ))
        val receiptDiagnostic = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2_000L) {
                adapter.observeEvents().first {
                    it is AdapterEvent.Diagnostic && it.code == "p2p_ut_receipt_received"
                } as AdapterEvent.Diagnostic
            }
        }
        val receipt = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2_000L) { adapter.observeEvents().first { it is AdapterEvent.ReceiptObserved } as AdapterEvent.ReceiptObserved }
        }
        assertTrue(bridge.deliver(
            "session-peer-0001", IpP2pAdapter.KIND_RECEIPT,
            stableMessageId("receipt:${outbound.frameId}:${AdapterAcknowledgementLevel.PEER_UT_RECEIVED}"),
            receiptPayload
        ))
        assertEquals(outbound.frameId, receiptDiagnostic.await().attributes["frameId"])
        assertEquals(outbound.frameId, receipt.await().frameId)
        adapter.shutdown()
    }

    @Test fun rejectsFramesForAnotherNodeOrAnotherSession() = runBlocking {
        val bridge = Bridge().apply {
            sessions += IpP2pSession("session-peer-0001", peer1, "peer1@example.com")
        }
        val adapter = IpP2pAdapter(local, bridge)
        adapter.initialize(AdapterContext(ContextWrapper(null)))
        val endpoint = AdapterEndpoint(IpP2pAdapter.ADAPTER_ID, "session-peer-0001", "peer1@example.com")
        assertTrue(adapter.send(endpoint, frame(recipient = peer2)) is AdapterSendResult.Rejected)
        assertTrue(adapter.send(endpoint.copy(endpointId = "missing-session"), frame()) is AdapterSendResult.Rejected)
        adapter.shutdown()
    }

    @Test fun rejectsPayloadAboveSafeUdpBudgetBeforeWritingToBridge() = runBlocking {
        val bridge = Bridge().apply {
            sessions += IpP2pSession("session-peer-0001", peer1, "peer1@example.com")
        }
        val adapter = IpP2pAdapter(local, bridge)
        adapter.initialize(AdapterContext(ContextWrapper(null)))
        val endpoint = AdapterEndpoint(IpP2pAdapter.ADAPTER_ID, "session-peer-0001", "peer1@example.com")
        val oversized = frame().copy(payload = ByteArray(IpP2pAdapter.MAX_UT_FRAME_PAYLOAD_BYTES + 1))

        val result = adapter.send(endpoint, oversized)
        assertTrue(result is AdapterSendResult.Rejected)
        assertEquals(TransportErrorCode.TOO_LARGE, (result as AdapterSendResult.Rejected).error.code)
        assertTrue(bridge.sent.isEmpty())
        adapter.shutdown()
    }

}
