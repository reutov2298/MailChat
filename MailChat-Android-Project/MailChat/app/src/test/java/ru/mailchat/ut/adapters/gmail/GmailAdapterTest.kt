package ru.mailchat.ut.adapters.gmail

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import ru.mailchat.ut.api.*

class GmailAdapterTest {
    private class Tokens : GmailAccessTokenProvider {
        override suspend fun accessToken(forceRefresh: Boolean): String = "test-token"
    }

    private class Gateway : GmailUtGateway {
        val sentFrames = mutableListOf<Pair<String, UtFrame>>()
        val sentReceipts = mutableListOf<Triple<String, String, AdapterAcknowledgementLevel>>()
        val receiptTimestamps = mutableListOf<Long>()
        var failReceipt = false
        override fun sendFrame(token: String, to: String, frame: UtFrame): String {
            assertEquals("test-token", token)
            sentFrames += to to frame
            return "gmail-out-${sentFrames.size}"
        }
        override fun sendReceipt(
            token: String, to: String, senderNodeId: String, recipientNodeId: String,
            frameId: String, level: AdapterAcknowledgementLevel, createdAtMs: Long
        ): String {
            assertEquals(1_800_000_000_000L, createdAtMs)
            receiptTimestamps += createdAtMs
            assertEquals("test-token", token)
            sentReceipts += Triple(to, frameId, level)
            if (failReceipt) throw java.io.IOException("offline")
            return "gmail-receipt-${sentReceipts.size}"
        }
    }

    private class Lifecycle : GmailMessageLifecycle {
        val finalized = mutableListOf<String>()
        val sent = mutableListOf<String>()
        override suspend fun onPersisted(accessToken: String, gmailMessageIds: List<String>) {
            assertEquals("test-token", accessToken)
            finalized += gmailMessageIds
        }
        override suspend fun onSent(accessToken: String, gmailMessageId: String) {
            assertEquals("test-token", accessToken)
            sent += gmailMessageId
        }
    }

    private val localNode = "ed25519:" + "a".repeat(64)
    private val peerNode = "ed25519:" + "b".repeat(64)

    private fun frame(sender: String = peerNode, recipient: String = localNode) = UtFrame(
        1, TransferId("gmail-ut-0001"), "gmail-ut-0001-0000",
        sender, recipient, 1_800_000_000_000L, 1_800_000_060_000L,
        0, 1, byteArrayOf(0, -1, 7, 9)
    )

    private fun adapter(
        gateway: Gateway = Gateway(),
        lifecycle: Lifecycle = Lifecycle(),
        resolver: GmailPeerIdentityResolver = GmailPeerIdentityResolver { if (it == "peer@example.com") peerNode else null }
    ) = GmailAdapter(localNode, Tokens(), gateway, resolver, lifecycle)

    @Test fun sendsOpaqueFrameThroughExistingMcGmailEnvelopeGateway() = runBlocking {
        val gateway = Gateway()
        val lifecycle = Lifecycle()
        val adapter = adapter(gateway, lifecycle)
        val outbound = frame(sender = localNode, recipient = peerNode)
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        val result = adapter.send(endpoint, outbound)
        assertTrue(result is AdapterSendResult.Accepted)
        assertEquals("peer@example.com", gateway.sentFrames.single().first)
        assertEquals(outbound.frameId, gateway.sentFrames.single().second.frameId)
        assertEquals(listOf("gmail-out-1"), lifecycle.sent)
        adapter.shutdown()
    }

    @Test fun deliversIncomingFrameAndFinalizesGmailHistoryOnlyAfterPeerReceipt() = runBlocking {
        val gateway = Gateway()
        val lifecycle = Lifecycle()
        val adapter = adapter(gateway, lifecycle)
        val incomingFrame = frame()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")
        val incoming = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2_000L) { adapter.observeEvents().first() }
        }

        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-history-id-1"))
        val event = incoming.await() as AdapterEvent.IncomingFrame
        assertEquals(incomingFrame.frameId, event.frame.frameId)
        assertTrue(lifecycle.finalized.isEmpty())

        assertTrue(adapter.sendReceipt(endpoint, incomingFrame.frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED))
        assertEquals(listOf("gmail-history-id-1"), lifecycle.finalized)
        assertEquals(incomingFrame.frameId, gateway.sentReceipts.single().second)
        assertEquals(listOf(incomingFrame.createdAtMs), gateway.receiptTimestamps)
        assertEquals(listOf("gmail-receipt-1"), lifecycle.sent)
        adapter.shutdown()
    }

    @Test fun duplicateGmailDeliveriesAreFinalizedTogetherAfterDurableInboxCommit() = runBlocking {
        val gateway = Gateway()
        val lifecycle = Lifecycle()
        val adapter = adapter(gateway, lifecycle)
        val incomingFrame = frame()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-id-a"))
        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-id-b"))
        assertTrue(adapter.sendReceipt(endpoint, incomingFrame.frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED))
        assertEquals(setOf("gmail-id-a", "gmail-id-b"), lifecycle.finalized.toSet())
        adapter.shutdown()
    }

    @Test fun finalizesPersistedInboxEvenWhenReceiptSendFailsSoPeerRetryCanBeDeduplicated() = runBlocking {
        val gateway = Gateway().apply { failReceipt = true }
        val lifecycle = Lifecycle()
        val adapter = adapter(gateway, lifecycle)
        val incomingFrame = frame()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-history-id-2"))
        assertFalse(adapter.sendReceipt(endpoint, incomingFrame.frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED))
        assertEquals(listOf("gmail-history-id-2"), lifecycle.finalized)
        adapter.shutdown()
    }

    @Test fun rejectsUnpinnedIncomingFramesAndForgedReceipts() = runBlocking {
        val adapter = adapter(resolver = GmailPeerIdentityResolver { null })
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")
        assertFalse(adapter.acceptIncomingFrame(endpoint, frame(), "gmail-id"))
        assertFalse(adapter.acceptReceipt(
            endpoint, peerNode, localNode, frame().frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED
        ))
        adapter.shutdown()
    }

    @Test fun historyCanObserveDurableCommitEvenWhenReceiptFinishesBeforeAwaitStarts() = runBlocking {
        val gateway = Gateway()
        val adapter = adapter(gateway)
        val incomingFrame = frame()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-history-race"))
        assertTrue(adapter.sendReceipt(endpoint, incomingFrame.frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED))
        assertTrue(adapter.awaitDurablePersistence(peerNode, incomingFrame.frameId))
        adapter.shutdown()
    }

    @Test fun historyWaiterFailsWhenMailboxCommitCallbackFails() = runBlocking {
        val gateway = Gateway()
        val failingLifecycle = object : GmailMessageLifecycle {
            override suspend fun onPersisted(accessToken: String, gmailMessageIds: List<String>) {
                throw java.io.IOException("local mailbox update failed")
            }
        }
        val adapter = GmailAdapter(localNode, Tokens(), gateway,
            GmailPeerIdentityResolver { if (it == "peer@example.com") peerNode else null },
            failingLifecycle)
        val incomingFrame = frame()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-history-fail"))
        assertTrue(adapter.sendReceipt(endpoint, incomingFrame.frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED))
        assertFalse(adapter.awaitDurablePersistence(peerNode, incomingFrame.frameId))
        adapter.shutdown()
    }


    @Test fun allGmailFragmentsShareOneTransferLevelPersistenceWaiter() = runBlocking {
        val gateway = Gateway()
        val lifecycle = Lifecycle()
        val adapter = adapter(gateway, lifecycle)
        val first = frame().copy(chunkCount = 2)
        val second = first.copy(frameId = "gmail-ut-0001-0001", chunkIndex = 1, payload = byteArrayOf(4, 5, 6))
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        assertTrue(adapter.acceptIncomingFrame(endpoint, first, "gmail-fragment-0"))
        assertTrue(adapter.acceptIncomingFrame(endpoint, second, "gmail-fragment-1"))
        assertTrue(adapter.sendReceipt(endpoint, "gmail-ut-0001-0000", AdapterAcknowledgementLevel.PEER_UT_RECEIVED))
        assertTrue(adapter.awaitDurablePersistence(peerNode, second.frameId))
        assertEquals(setOf("gmail-fragment-0", "gmail-fragment-1"), lifecycle.finalized.toSet())
        adapter.shutdown()
    }


    @Test fun receiptEnvelopeMessageIdIsStableAcrossRetries() {
        val first = GmailTransportUtGateway.expectedReceiptMessageId(
            peerNode, localNode, "gmail-ut-0001-0000", AdapterAcknowledgementLevel.PEER_UT_RECEIVED
        )
        val second = GmailTransportUtGateway.expectedReceiptMessageId(
            peerNode, localNode, "gmail-ut-0001-0000", AdapterAcknowledgementLevel.PEER_UT_RECEIVED
        )
        assertEquals(first, second)
    }

    @Test fun acceptsOnlyPinnedPeerReceiptForLocalNode() = runBlocking {
        val adapter = adapter()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")
        val receipt = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2_000L) {
                adapter.observeEvents().first { it is AdapterEvent.ReceiptObserved }
            }
        }
        assertTrue(adapter.acceptReceipt(
            endpoint, peerNode, localNode, "gmail-ut-0001-0000", AdapterAcknowledgementLevel.PEER_UT_RECEIVED
        ))
        val event = receipt.await() as AdapterEvent.ReceiptObserved
        assertEquals("gmail-ut-0001-0000", event.frameId)
        adapter.shutdown()
    }


    @Test fun sameTransferIdFromDifferentPeersHasIndependentHistoryWaiters() = runBlocking {
        val secondPeer = "ed25519:" + "c".repeat(64)
        val gateway = Gateway()
        val lifecycle = Lifecycle()
        val adapter = adapter(
            gateway, lifecycle,
            GmailPeerIdentityResolver {
                when (it) {
                    "peer@example.com" -> peerNode
                    "second@example.com" -> secondPeer
                    else -> null
                }
            }
        )
        val firstFrame = frame()
        val secondFrame = firstFrame.copy(senderNodeId = secondPeer)
        val firstEndpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")
        val secondEndpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, secondPeer, "second@example.com")

        assertTrue(adapter.acceptIncomingFrame(firstEndpoint, firstFrame, "gmail-peer-one"))
        assertTrue(adapter.acceptIncomingFrame(secondEndpoint, secondFrame, "gmail-peer-two"))
        assertTrue(adapter.sendReceipt(firstEndpoint, firstFrame.frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED))
        assertTrue(adapter.sendReceipt(secondEndpoint, secondFrame.frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED))
        assertTrue(adapter.awaitDurablePersistence(peerNode, firstFrame.frameId))
        assertTrue(adapter.awaitDurablePersistence(secondPeer, secondFrame.frameId))
        assertEquals(setOf("gmail-peer-one", "gmail-peer-two"), lifecycle.finalized.toSet())
        adapter.shutdown()
    }


    @Test fun sameTransferIdFromDifferentPinnedSendersKeepsIndependentHandoffState() = runBlocking {
        val secondPeer = "ed25519:" + "c".repeat(64)
        val gateway = Gateway()
        val lifecycle = Lifecycle()
        val adapter = GmailAdapter(
            localNode, Tokens(), gateway,
            GmailPeerIdentityResolver {
                when (it) {
                    "peer@example.com" -> peerNode
                    "peer2@example.com" -> secondPeer
                    else -> null
                }
            },
            lifecycle
        )
        val first = frame()
        val second = first.copy(senderNodeId = secondPeer)
        val firstEndpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")
        val secondEndpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, secondPeer, "peer2@example.com")

        assertTrue(adapter.acceptIncomingFrame(firstEndpoint, first, "gmail-peer1-frame"))
        assertTrue(adapter.acceptIncomingFrame(secondEndpoint, second, "gmail-peer2-frame"))
        assertTrue(adapter.sendReceipt(firstEndpoint, first.frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED))
        assertTrue(adapter.sendReceipt(secondEndpoint, second.frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED))
        assertTrue(adapter.awaitDurablePersistence(peerNode, first.frameId))
        assertTrue(adapter.awaitDurablePersistence(secondPeer, second.frameId))
        assertEquals(setOf("gmail-peer1-frame", "gmail-peer2-frame"), lifecycle.finalized.toSet())
        adapter.shutdown()
    }

}
