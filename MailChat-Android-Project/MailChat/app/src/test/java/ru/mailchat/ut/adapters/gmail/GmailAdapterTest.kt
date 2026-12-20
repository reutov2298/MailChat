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
        override fun sendFrame(token: String, to: String, frame: UtFrame): String {
            assertEquals("test-token", token)
            sentFrames += to to frame
            return "gmail-out-${sentFrames.size}"
        }
    }

    private class Lifecycle : GmailMessageLifecycle {
        val finalized = mutableListOf<String>()
        val sent = mutableListOf<String>()
        var failPersist = false
        override suspend fun onPersisted(accessToken: String, gmailMessageIds: List<String>) {
            assertEquals("test-token", accessToken)
            if (failPersist) throw java.io.IOException("local mailbox update failed")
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

    @Test fun advertisesProviderAcceptanceAndSendsFrameThroughUtGateway() = runBlocking {
        val gateway = Gateway()
        val lifecycle = Lifecycle()
        val adapter = adapter(gateway, lifecycle)
        val outbound = frame(sender = localNode, recipient = peerNode)
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        assertEquals(AdapterAcknowledgementLevel.SERVICE_ACCEPTED, adapter.descriptor.capabilities.acknowledgementLevel)
        assertTrue(adapter.send(endpoint, outbound) is AdapterSendResult.Accepted)
        assertEquals("peer@example.com", gateway.sentFrames.single().first)
        assertEquals(outbound.frameId, gateway.sentFrames.single().second.frameId)
        assertEquals(listOf("gmail-out-1"), lifecycle.sent)
        adapter.shutdown()
    }

    @Test fun finalizesIncomingHistoryOnlyAfterUtInboxCommitCallback() = runBlocking {
        val lifecycle = Lifecycle()
        val adapter = adapter(lifecycle = lifecycle)
        val incomingFrame = frame()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")
        val event = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2_000L) { adapter.observeEvents().first() }
        }

        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-history-id-1"))
        assertTrue(event.await() is AdapterEvent.IncomingFrame)
        assertTrue(lifecycle.finalized.isEmpty())

        adapter.onIncomingPersisted(endpoint, incomingFrame)
        assertEquals(listOf("gmail-history-id-1"), lifecycle.finalized)
        assertTrue(adapter.awaitDurablePersistence(peerNode, incomingFrame.frameId))
        adapter.shutdown()
    }

    @Test fun duplicateGmailDeliveriesAreFinalizedTogetherAfterDurableInboxCommit() = runBlocking {
        val lifecycle = Lifecycle()
        val adapter = adapter(lifecycle = lifecycle)
        val incomingFrame = frame()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-id-a"))
        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-id-b"))
        adapter.onIncomingPersisted(endpoint, incomingFrame)
        assertEquals(setOf("gmail-id-a", "gmail-id-b"), lifecycle.finalized.toSet())
        assertTrue(adapter.awaitDurablePersistence(peerNode, incomingFrame.frameId))
        adapter.shutdown()
    }

    @Test fun failedLocalMailboxFinalizationKeepsHistoryPending() = runBlocking {
        val lifecycle = Lifecycle().apply { failPersist = true }
        val adapter = adapter(lifecycle = lifecycle)
        val incomingFrame = frame()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-history-fail"))
        adapter.onIncomingPersisted(endpoint, incomingFrame)
        assertFalse(adapter.awaitDurablePersistence(peerNode, incomingFrame.frameId))
        assertTrue(lifecycle.finalized.isEmpty())
        adapter.shutdown()
    }

    @Test fun rejectsUnpinnedIncomingFrames() = runBlocking {
        val adapter = adapter(resolver = GmailPeerIdentityResolver { null })
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")
        assertFalse(adapter.acceptIncomingFrame(endpoint, frame(), "gmail-id"))
        adapter.shutdown()
    }

    @Test fun legacyFragmentsShareOneTransferLevelMailboxCommit() = runBlocking {
        val lifecycle = Lifecycle()
        val adapter = adapter(lifecycle = lifecycle)
        val first = frame().copy(chunkCount = 2)
        val second = first.copy(frameId = "gmail-ut-0001-0001", chunkIndex = 1, payload = byteArrayOf(4, 5, 6))
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        assertTrue(adapter.acceptIncomingFrame(endpoint, first, "gmail-fragment-0"))
        assertTrue(adapter.acceptIncomingFrame(endpoint, second, "gmail-fragment-1"))
        adapter.onIncomingPersisted(endpoint, second)
        assertTrue(adapter.awaitDurablePersistence(peerNode, second.frameId))
        assertEquals(setOf("gmail-fragment-0", "gmail-fragment-1"), lifecycle.finalized.toSet())
        adapter.shutdown()
    }

    @Test fun sameTransferIdFromDifferentPeersHasIndependentMailboxWaiters() = runBlocking {
        val secondPeer = "ed25519:" + "c".repeat(64)
        val lifecycle = Lifecycle()
        val adapter = adapter(
            lifecycle = lifecycle,
            resolver = GmailPeerIdentityResolver {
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
        adapter.onIncomingPersisted(firstEndpoint, firstFrame)
        adapter.onIncomingPersisted(secondEndpoint, secondFrame)
        assertTrue(adapter.awaitDurablePersistence(peerNode, firstFrame.frameId))
        assertTrue(adapter.awaitDurablePersistence(secondPeer, secondFrame.frameId))
        assertEquals(setOf("gmail-peer-one", "gmail-peer-two"), lifecycle.finalized.toSet())
        adapter.shutdown()
    }
}
