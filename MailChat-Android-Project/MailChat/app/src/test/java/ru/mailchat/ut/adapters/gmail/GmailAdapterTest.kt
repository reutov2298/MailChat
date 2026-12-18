package ru.mailchat.ut.adapters.gmail

import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import ru.mailchat.app.GmailTransport
import ru.mailchat.ut.adapters.UtFrameWireCodec
import ru.mailchat.ut.api.*

class GmailAdapterTest {
    private class Tokens : GmailAccessTokenProvider {
        var refreshes = 0
        override suspend fun accessToken(forceRefresh: Boolean): String {
            if (forceRefresh) refreshes++
            return "test-token"
        }
    }

    private class StateStore : GmailAdapterStateStore {
        var cursor: String? = null
        val pending = linkedMapOf<String, String>()
        override fun historyCursor() = cursor
        override fun saveHistoryCursor(cursor: String): Boolean { this.cursor = cursor; return true }
        override fun pendingMessages() = pending.toMap()
        override fun addPendingMessage(messageId: String, frameId: String): Boolean {
            pending[messageId] = frameId
            return true
        }
        override fun removePendingMessage(messageId: String): Boolean {
            pending.remove(messageId)
            return true
        }
    }

    private class Gateway : GmailUtGateway {
        var listIds = listOf("gmail-in-1")
        var messages = emptyList<GmailTransport.RemoteMessage>()
        val labelled = mutableListOf<String>()
        var sentFrames = 0
        var sentReceipts = 0
        override fun profile(token: String) = GmailTransport.Profile("local@example.com", "history-1")
        override fun history(token: String, cursor: String) =
            GmailTransport.HistoryChanges("history-2", listIds)
        override fun list(token: String, query: String, max: Int) = messages.filter { it.id in listIds }
        override fun getMessages(token: String, ids: List<String>) = messages.filter { it.id in ids }
        override fun ensureUtLabel(token: String) = "label-ut"
        override fun labelIncoming(token: String, messageId: String, labelId: String): String {
            labelled += messageId
            return labelId
        }
        override fun sendFrame(token: String, to: String, frame: UtFrame): String {
            sentFrames++
            assertEquals("peer@example.com", to)
            return "gmail-out-$sentFrames"
        }
        override fun sendReceipt(
            token: String, to: String, senderNodeId: String, recipientNodeId: String,
            frameId: String, level: AdapterAcknowledgementLevel
        ): String {
            sentReceipts++
            assertEquals("peer@example.com", to)
            assertEquals("ed25519:" + "b".repeat(64), recipientNodeId)
            return "gmail-receipt-$sentReceipts"
        }
    }

    private val localNode = "ed25519:" + "a".repeat(64)
    private val peerNode = "ed25519:" + "b".repeat(64)

    private fun frame() = UtFrame(
        1, TransferId("gmail-ut-0001"), "gmail-ut-0001-0000",
        peerNode, localNode, 1_800_000_000_000L, 1_800_000_060_000L,
        0, 1, byteArrayOf(0, -1, 7, 9)
    )

    private fun remoteFrame(frame: UtFrame, id: String = "gmail-in-1") =
        GmailTransport.RemoteMessage(
            id, null, "Peer <peer@example.com>", "local@example.com", "[UT] Frame",
            java.util.Base64.getEncoder().encodeToString(UtFrameWireCodec.encode(frame)),
            1_800_000_000_000L, false,
            mapOf(
                "x-ut-version" to "1", "x-ut-kind" to "frame",
                "x-ut-frame-id" to frame.frameId, "x-ut-transfer-id" to frame.transferId.value,
                "x-ut-sender-node" to frame.senderNodeId, "x-ut-recipient-node" to frame.recipientNodeId
            )
        )

    @Test fun pollsIncomingFrameAndPersistsPendingBeforeRuntimeReceipt() = runBlocking {
        val gateway = Gateway().apply { messages = listOf(remoteFrame(frame())) }
        val state = StateStore()
        val adapter = GmailAdapter(localNode, Tokens(), gateway, injectedStateStore = state)
        adapter.initialize(AdapterContext(ContextWrapper(null)))
        val event = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2_000L) { adapter.observeEvents().first() }
        }

        adapter.pollOnce()

        val incoming = event.await() as AdapterEvent.IncomingFrame
        assertEquals(frame().transferId, incoming.frame.transferId)
        assertArrayEquals(frame().payload, incoming.frame.payload)
        assertEquals("peer@example.com", incoming.endpoint.opaqueAddress)
        assertEquals(mapOf("gmail-in-1" to frame().frameId), state.pending)
        assertTrue(gateway.labelled.isEmpty())
        assertEquals("history-1", state.cursor)
        adapter.shutdown()
    }

    @Test fun sendsOpaqueFrameAndArchivesOnlyAfterDurablePeerReceiptCallback() = runBlocking {
        val gateway = Gateway()
        val state = StateStore().apply { pending["gmail-in-1"] = "gmail-ut-0001-0000" }
        val adapter = GmailAdapter(
            localNode, Tokens(), gateway, injectedStateStore = state,
            peerIdentityResolver = GmailPeerIdentityResolver { peerNode }
        )
        val outbound = frame().copy(senderNodeId = localNode, recipientNodeId = peerNode)
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        val sent = adapter.send(endpoint, outbound)
        assertTrue(sent is AdapterSendResult.Accepted)
        assertEquals(1, gateway.sentFrames)
        assertTrue(gateway.labelled.isEmpty())

        assertTrue(adapter.sendReceipt(endpoint.copy(endpointId = peerNode), "gmail-ut-0001-0000",
            AdapterAcknowledgementLevel.PEER_UT_RECEIVED))
        assertEquals(listOf("gmail-in-1"), gateway.labelled)
        assertTrue(state.pending.isEmpty())
        assertEquals(1, gateway.sentReceipts)
        adapter.shutdown()
    }

    @Test fun rejectsForgedReceiptFromUnpinnedEmail() = runBlocking {
        val state = StateStore()
        val gateway = Gateway().apply {
            listIds = listOf("receipt-1")
            messages = listOf(GmailTransport.RemoteMessage(
                "receipt-1", null, "Peer <peer@example.com>", "local@example.com", "[UT] Receipt",
                "UT receipt", 1_800_000_000_000L, false,
                mapOf(
                    "x-ut-version" to "1", "x-ut-kind" to "receipt",
                    "x-ut-frame-id" to "gmail-ut-0001-0000",
                    "x-ut-sender-node" to peerNode, "x-ut-recipient-node" to localNode,
                    "x-ut-receipt-level" to "PEER_UT_RECEIVED"
                )
            ))
        }
        val adapter = GmailAdapter(localNode, Tokens(), gateway,
            injectedStateStore = state, peerIdentityResolver = GmailPeerIdentityResolver { null })
        adapter.initialize(AdapterContext(ContextWrapper(null)))
        val event = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(250L) { adapter.observeEvents().first() }
        }
        adapter.pollOnce()
        try {
            event.await()
            fail("Forged receipt must not be emitted")
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            // Expected: receipt sender has no pinned identity.
        }
        adapter.shutdown()
    }
}
