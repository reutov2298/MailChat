package ru.mailchat.ut.adapters.gmail

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import ru.mailchat.app.GmailTransport
import ru.mailchat.ut.api.*

class GmailAdapterTest {
    private class Tokens : GmailAccessTokenProvider {
        override suspend fun accessToken(forceRefresh: Boolean): String = "test-token"
    }

    private class Gateway : GmailUtGateway {
        val sentFrames = mutableListOf<Pair<String, UtFrame>>()
        val labeledMessages = mutableListOf<Pair<String, String>>()
        var ensureLabelCalls = 0
        var sendError: Exception? = null
        override fun sendFrame(token: String, to: String, frame: UtFrame): String {
            assertEquals("test-token", token)
            sendError?.let { throw it }
            sentFrames += to to frame
            return "gmail-out-${sentFrames.size}"
        }
        override fun profile(token: String) = GmailTransport.Profile("mc@example.com", "history-1")
        override fun ownProfile(token: String) = GmailTransport.OwnProfile("MC", null)
        override fun ensureMcLabel(token: String): String {
            ensureLabelCalls++
            return "MC_LABEL"
        }
        override fun history(token: String, startHistoryId: String) =
            GmailTransport.HistoryChanges(startHistoryId, emptyList())
        override fun getMessages(token: String, ids: List<String>) = emptyList<GmailTransport.RemoteMessage>()
        override fun getMessageMetadata(
            token: String,
            id: String,
            requestedHeaders: List<String>
        ): GmailTransport.RemoteMetadata = error("not used in this test")
        override fun list(token: String, query: String, max: Int, excludeIds: Set<String>) =
            emptyList<GmailTransport.RemoteMessage>()
        override fun labelIncoming(token: String, messageId: String, labelId: String): String {
            labeledMessages += messageId to labelId
            return labelId
        }
        override fun quotaCooldownRemainingMs() = 0L
        override fun configureDiagnostics(
            onRequestStarted: () -> Unit,
            onServerRequest: (String) -> Unit,
            onDiagnostic: (String) -> Unit
        ) = Unit
    }

    private class Lifecycle : GmailMessageLifecycle {
        val finalized = mutableListOf<String>()
        val finalizedLabelIds = mutableListOf<String>()
        val sent = mutableListOf<String>()
        override suspend fun onPersisted(gmailMessageIds: List<String>, mcLabelId: String) {
            finalized += gmailMessageIds
            finalizedLabelIds += mcLabelId
        }
        override suspend fun onSent(gmailMessageId: String) {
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
        lifecycle: GmailMessageLifecycle = Lifecycle(),
        resolver: GmailPeerIdentityResolver = GmailPeerIdentityResolver { if (it == "peer@example.com") peerNode else null }
    ) = GmailAdapter(localNode, Tokens(), gateway, resolver, lifecycle)

    @Test fun GmailUsesServiceAcceptanceAndDoesNotRequestPeerAcknowledgement() {
        assertEquals(AdapterAcknowledgementLevel.SERVICE_ACCEPTED,
            adapter().descriptor.capabilities.acknowledgementLevel)
    }

    @Test fun sendsOpaqueFrameThroughExistingMcGmailEnvelopeGateway() = runBlocking {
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

    @Test fun rejectsOutgoingFragmentedTransfers() = runBlocking {
        val gateway = Gateway()
        val adapter = adapter(gateway)
        val fragmented = frame(sender = localNode, recipient = peerNode).copy(chunkCount = 2)
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        val result = adapter.send(endpoint, fragmented)
        assertTrue(result is AdapterSendResult.Rejected)
        assertEquals(TransportErrorCode.SECURITY_REJECTED, (result as AdapterSendResult.Rejected).error.code)
        assertTrue(gateway.sentFrames.isEmpty())
        adapter.shutdown()
    }

    @Test fun ambiguousNetworkSendOutcomeIsNotRetryable() = runBlocking {
        val gateway = Gateway().apply { sendError = java.io.IOException("socket closed after request") }
        val adapter = adapter(gateway)
        val outbound = frame(sender = localNode, recipient = peerNode)
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        val result = adapter.send(endpoint, outbound)
        assertTrue(result is AdapterSendResult.Rejected)
        assertEquals(TransportErrorCode.AMBIGUOUS, (result as AdapterSendResult.Rejected).error.code)
        adapter.shutdown()
    }

    @Test fun serverErrorDuringSendIsTreatedAsAmbiguous() = runBlocking {
        val gateway = Gateway().apply {
            sendError = GmailTransport.GmailApiException(500, "Internal error")
        }
        val adapter = adapter(gateway)
        val outbound = frame(sender = localNode, recipient = peerNode)
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        val result = adapter.send(endpoint, outbound)
        assertTrue(result is AdapterSendResult.Rejected)
        assertEquals(TransportErrorCode.AMBIGUOUS, (result as AdapterSendResult.Rejected).error.code)
        adapter.shutdown()
    }

    @Test fun pendingGmailMessageIdsAreRecoveredAfterProcessRestart() = runBlocking {
        val pending = mutableMapOf<String, MutableList<String>>()
        val finalized = mutableSetOf<String>()
        val lifecycle = object : GmailMessageLifecycle {
            private fun key(sender: String, transfer: String) = "$sender|$transfer"
            override suspend fun onPersisted(gmailMessageIds: List<String>, mcLabelId: String) = Unit
            override suspend fun onTransferPending(
                senderNodeId: String, transferId: String, gmailMessageIds: List<String>
            ) {
                pending.getOrPut(key(senderNodeId, transferId)) { mutableListOf() }.addAll(gmailMessageIds)
            }
            override suspend fun pendingMessageIds(senderNodeId: String, transferId: String): List<String> =
                pending[key(senderNodeId, transferId)].orEmpty().distinct()
            override suspend fun onTransferPersisted(
                senderNodeId: String, transferId: String, gmailMessageIds: List<String>, mcLabelId: String
            ) {
                pending.remove(key(senderNodeId, transferId))
                finalized += key(senderNodeId, transferId)
            }
            override suspend fun isTransferPersisted(senderNodeId: String, transferId: String): Boolean =
                key(senderNodeId, transferId) in finalized
        }
        val gateway = Gateway()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")
        val firstProcess = adapter(gateway, lifecycle)
        assertTrue(firstProcess.acceptIncomingFrame(endpoint, frame(), "gmail-message-123"))
        firstProcess.shutdown()

        val restartedProcess = adapter(gateway, lifecycle)
        assertTrue(restartedProcess.markIncomingPersisted(peerNode, TransferId("gmail-ut-0001")))
        assertEquals(listOf("gmail-message-123" to "MC_LABEL"), gateway.labeledMessages)
        assertTrue(pending.isEmpty())
        assertTrue(peerNode + "|gmail-ut-0001" in finalized)
        restartedProcess.shutdown()
    }

    @Test fun alreadyFinalizedTransferIsIdempotentlyAcceptedAfterProcessRestart() = runBlocking {
        val lifecycle = object : GmailMessageLifecycle {
            override suspend fun onPersisted(gmailMessageIds: List<String>, mcLabelId: String) = Unit
            override suspend fun isTransferPersisted(senderNodeId: String, transferId: String): Boolean =
                senderNodeId == peerNode && transferId == "gmail-ut-0001"
        }
        val adapter = adapter(lifecycle = lifecycle)

        // The adapter's in-memory Gmail message-ID map is empty, as it would be
        // after restart; the profile repository's durable transfer ledger is authoritative.
        assertTrue(adapter.markIncomingPersisted(peerNode, TransferId("gmail-ut-0001")))
        adapter.shutdown()
    }

    @Test fun finalizesIncomingGmailHistoryWithoutSendingPeerReceipt() = runBlocking {
        val gateway = Gateway()
        val lifecycle = Lifecycle()
        val adapter = adapter(gateway, lifecycle)
        val incomingFrame = frame()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")
        val event = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(2_000L) { adapter.observeEvents().first() }
        }

        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-history-id-1"))
        assertTrue(event.await() is AdapterEvent.IncomingFrame)
        assertTrue(lifecycle.finalized.isEmpty())

        assertTrue(adapter.markIncomingPersisted(peerNode, incomingFrame.transferId))
        assertEquals(listOf("gmail-history-id-1"), lifecycle.finalized)
        assertEquals(listOf("MC_LABEL"), lifecycle.finalizedLabelIds)
        assertEquals(listOf("gmail-history-id-1" to "MC_LABEL"), gateway.labeledMessages)
        assertEquals(1, gateway.ensureLabelCalls)
        assertTrue(lifecycle.sent.isEmpty())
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
        assertTrue(adapter.markIncomingPersisted(peerNode, incomingFrame.transferId))
        assertEquals(setOf("gmail-id-a", "gmail-id-b"), lifecycle.finalized.toSet())
        assertEquals(
            setOf("gmail-id-a" to "MC_LABEL", "gmail-id-b" to "MC_LABEL"),
            gateway.labeledMessages.toSet()
        )
        assertEquals(listOf("MC_LABEL"), lifecycle.finalizedLabelIds)
        adapter.shutdown()
    }

    @Test fun finalizesPersistedInboxWithoutPeerReceiptSoDuplicateCanBeDeduplicated() = runBlocking {
        val gateway = Gateway()
        val lifecycle = Lifecycle()
        val adapter = adapter(gateway, lifecycle)
        val incomingFrame = frame()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-history-id-2"))
        assertTrue(adapter.markIncomingPersisted(peerNode, incomingFrame.transferId))
        assertEquals(listOf("gmail-history-id-2"), lifecycle.finalized)
        adapter.shutdown()
    }

    @Test fun rejectsUnpinnedIncomingFrames() = runBlocking {
        val adapter = adapter(resolver = GmailPeerIdentityResolver { null })
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")
        assertFalse(adapter.acceptIncomingFrame(endpoint, frame(), "gmail-id"))
        adapter.shutdown()
    }

    @Test fun historyCanObserveDurableCommitAfterLocalMailboxFinalize() = runBlocking {
        val gateway = Gateway()
        val adapter = adapter(gateway)
        val incomingFrame = frame()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-history-race"))
        assertTrue(adapter.markIncomingPersisted(peerNode, incomingFrame.transferId))
        assertTrue(adapter.awaitDurablePersistence(peerNode, incomingFrame.transferId))
        adapter.shutdown()
    }

    @Test fun historyWaiterFailsWhenMailboxCommitCallbackFails() = runBlocking {
        val gateway = Gateway()
        val failingLifecycle = object : GmailMessageLifecycle {
            override suspend fun onPersisted(gmailMessageIds: List<String>, mcLabelId: String) {
                throw java.io.IOException("local mailbox update failed")
            }
        }
        val adapter = GmailAdapter(localNode, Tokens(), gateway,
            GmailPeerIdentityResolver { if (it == "peer@example.com") peerNode else null },
            failingLifecycle)
        val incomingFrame = frame()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")

        assertTrue(adapter.acceptIncomingFrame(endpoint, incomingFrame, "gmail-history-fail"))
        assertFalse(adapter.markIncomingPersisted(peerNode, incomingFrame.transferId))
        assertFalse(adapter.awaitDurablePersistence(peerNode, incomingFrame.transferId))
        adapter.shutdown()
    }


    @Test fun rejectsFragmentedIncomingFrames() = runBlocking {
        val adapter = adapter()
        val endpoint = AdapterEndpoint(GmailAdapter.ADAPTER_ID, peerNode, "peer@example.com")
        assertFalse(adapter.acceptIncomingFrame(endpoint, frame().copy(chunkCount = 2), "gmail-fragment"))
        adapter.shutdown()
    }



    @Test fun sameTransferIdFromDifferentPeersHasIndependentHistoryWaiters() = runBlocking {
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
        assertTrue(adapter.markIncomingPersisted(peerNode, firstFrame.transferId))
        assertTrue(adapter.markIncomingPersisted(secondPeer, secondFrame.transferId))
        assertTrue(adapter.awaitDurablePersistence(peerNode, firstFrame.transferId))
        assertTrue(adapter.awaitDurablePersistence(secondPeer, secondFrame.transferId))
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
        assertTrue(adapter.markIncomingPersisted(peerNode, first.transferId))
        assertTrue(adapter.markIncomingPersisted(secondPeer, second.transferId))
        assertTrue(adapter.awaitDurablePersistence(peerNode, first.transferId))
        assertTrue(adapter.awaitDurablePersistence(secondPeer, second.transferId))
        assertEquals(setOf("gmail-peer1-frame", "gmail-peer2-frame"), lifecycle.finalized.toSet())
        adapter.shutdown()
    }

}
