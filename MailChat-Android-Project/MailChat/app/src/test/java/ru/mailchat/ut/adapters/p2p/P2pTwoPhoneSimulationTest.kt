package ru.mailchat.ut.adapters.p2p

import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.mailchat.app.McCrypto
import ru.mailchat.app.McMessage
import ru.mailchat.app.McUtApplicationCodec
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.AdapterContext
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.AdapterEvent
import ru.mailchat.ut.api.AdapterSendResult
import ru.mailchat.ut.api.DiscoveryRequest
import ru.mailchat.ut.api.DiscoveryResult
import ru.mailchat.ut.api.UtFrame
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Two independent virtual phones exchange MC-signed opaque application payloads
 * through two real IpP2pAdapter instances and the direct-session bridge contract.
 */
class P2pTwoPhoneSimulationTest {
    private class VirtualDirectLink : IpP2pSessionBridge {
        lateinit var localSession: IpP2pSession
        lateinit var peerLink: VirtualDirectLink
        lateinit var peerSessionId: String
        private var handler: (suspend (String, String, ByteArray) -> Boolean)? = null

        override fun authenticatedSessions(): List<IpP2pSession> =
            if (::localSession.isInitialized) listOf(localSession) else emptyList()

        override fun registerHandler(
            sessionId: String,
            handler: suspend (kind: String, messageId: String, payload: ByteArray) -> Boolean
        ): Boolean {
            if (!::localSession.isInitialized || sessionId != localSession.sessionId) return false
            this.handler = handler
            return true
        }

        override fun unregisterHandler(sessionId: String) {
            if (::localSession.isInitialized && sessionId == localSession.sessionId) handler = null
        }

        override suspend fun send(
            sessionId: String,
            kind: String,
            messageId: String,
            payload: ByteArray
        ): Boolean {
            if (!::localSession.isInitialized || sessionId != localSession.sessionId) return false
            return peerLink.deliver(peerSessionId, kind, messageId, payload)
        }

        private suspend fun deliver(
            sessionId: String,
            kind: String,
            messageId: String,
            payload: ByteArray
        ): Boolean {
            if (!::localSession.isInitialized || sessionId != localSession.sessionId) return false
            return handler?.invoke(kind, messageId, payload) ?: false
        }
    }

    private class VirtualMultiPathBridge : IpP2pSessionBridge {
        val sessions = ConcurrentHashMap<String, IpP2pSession>()
        val peerLinks = ConcurrentHashMap<String, Pair<VirtualMultiPathBridge, String>>()
        val failedPaths = ConcurrentHashMap.newKeySet<String>()
        private val handlers = ConcurrentHashMap<String, suspend (String, String, ByteArray) -> Boolean>()

        override fun authenticatedSessions(): List<IpP2pSession> = sessions.values.toList()

        override fun registerHandler(
            sessionId: String,
            handler: suspend (kind: String, messageId: String, payload: ByteArray) -> Boolean
        ): Boolean {
            if (sessionId !in sessions) return false
            handlers[sessionId] = handler
            return true
        }

        override fun unregisterHandler(sessionId: String) {
            handlers.remove(sessionId)
        }

        override suspend fun send(
            sessionId: String,
            kind: String,
            messageId: String,
            payload: ByteArray
        ): Boolean {
            if (sessionId in failedPaths) return false
            val (peer, peerSessionId) = peerLinks[sessionId] ?: return false
            return peer.handlers[peerSessionId]?.invoke(kind, messageId, payload) ?: false
        }
    }

    private data class VirtualPhone(
        val email: String,
        val keys: KeyPair,
        val publicKey: String,
        val nodeId: String,
        val adapter: IpP2pAdapter,
        val endpoint: AdapterEndpoint
    )

    private fun phone(
        email: String,
        keys: KeyPair,
        nodeId: String,
        peerNodeId: String,
        peerEmail: String,
        localSessionId: String,
        peerSessionId: String,
        link: VirtualDirectLink
    ): VirtualPhone {
        link.localSession = IpP2pSession(localSessionId, peerNodeId, peerEmail)
        link.peerSessionId = peerSessionId
        val publicKey = Base64.getEncoder().encodeToString(keys.public.encoded)
        val adapter = IpP2pAdapter(nodeId, link, sessionScanIntervalMs = 100L)
        return VirtualPhone(
            email, keys, publicKey, nodeId, adapter,
            AdapterEndpoint(IpP2pAdapter.ADAPTER_ID, localSessionId, peerEmail)
        )
    }

    private suspend fun exchange(sender: VirtualPhone, receiver: VirtualPhone, text: String, sequence: Long) = kotlinx.coroutines.coroutineScope {
        val nowMs = System.currentTimeMillis()
        val protocolMessageId = UUID.randomUUID().toString()
        val message = McMessage(
            id = "local-$protocolMessageId",
            chatId = receiver.email,
            sender = sender.email,
            recipient = receiver.email,
            text = text,
            timestamp = nowMs / 1000L,
            incoming = false,
            sequence = sequence,
            version = 1L,
            protocolMessageId = protocolMessageId
        )
        val payload = McUtApplicationCodec.encode(
            message = message,
            sender = sender.email,
            recipient = receiver.email,
            senderPublicKey = sender.publicKey,
            senderId = "android-virtual-" + sender.email.substringBefore("@"),
            senderName = sender.email.substringBefore("@"),
            senderAvatarUrl = ""
        ) { bytes -> McCrypto.sign(sender.keys, bytes) }

        val transferId = McUtApplicationCodec.transferIdFor(message)
        val frame = UtFrame(
            protocolVersion = 1,
            transferId = transferId,
            frameId = transferId.value + "-0000",
            senderNodeId = sender.nodeId,
            recipientNodeId = receiver.nodeId,
            createdAtMs = nowMs,
            expiresAtMs = nowMs + 24L * 60L * 60L * 1000L,
            chunkIndex = 0,
            chunkCount = 1,
            payload = payload
        )
        val incoming = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(3_000L) {
                receiver.adapter.observeEvents().first { it is AdapterEvent.IncomingFrame } as AdapterEvent.IncomingFrame
            }
        }
        assertTrue(
            "P2P sender did not accept the UT frame",
            sender.adapter.send(sender.endpoint, frame) is AdapterSendResult.Accepted
        )
        val received = incoming.await()
        assertEquals(transferId, received.frame.transferId)
        assertEquals(sender.nodeId, received.frame.senderNodeId)
        assertEquals(receiver.nodeId, received.frame.recipientNodeId)
        val decoded = McUtApplicationCodec.decode(received.frame.payload, receiver.email, sender.publicKey)
        assertEquals(text, decoded.text)
        assertEquals(sender.email, decoded.sender)
        assertEquals(receiver.email, decoded.recipient)

        val receipt = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(3_000L) {
                sender.adapter.observeEvents().first {
                    it is AdapterEvent.ReceiptObserved &&
                        it.frameId == frame.frameId &&
                        it.level == AdapterAcknowledgementLevel.PEER_UT_RECEIVED
                } as AdapterEvent.ReceiptObserved
            }
        }
        assertTrue(
            "P2P receiver could not send the UT peer receipt",
            receiver.adapter.sendReceipt(
                received.endpoint, frame.frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        assertEquals(frame.frameId, receipt.await().frameId)
    }

    @Test
    fun twoVirtualPhonesUseAuthenticatedStandbyPathWhenPrimaryPathBreaks() = runBlocking {
        val generator = KeyPairGenerator.getInstance("Ed25519", McCrypto.provider)
        val keysA = generator.generateKeyPair()
        val keysB = generator.generateKeyPair()
        val publicA = Base64.getEncoder().encodeToString(keysA.public.encoded)
        val publicB = Base64.getEncoder().encodeToString(keysB.public.encoded)
        val nodeA = ru.mailchat.app.McUtNodeIdentity.fromPublicKey(publicA)
        val nodeB = ru.mailchat.app.McUtNodeIdentity.fromPublicKey(publicB)
        val bridgeA = VirtualMultiPathBridge()
        val bridgeB = VirtualMultiPathBridge()
        val pathPairs = listOf(
            Triple("a-primary", "b-primary", true),
            Triple("a-standby", "b-standby", false)
        )
        pathPairs.forEach { (aId, bId, primary) ->
            bridgeA.sessions[aId] = IpP2pSession(aId, nodeB, "phone-b.example.com", primary)
            bridgeB.sessions[bId] = IpP2pSession(bId, nodeA, "phone-a.example.com", primary)
            bridgeA.peerLinks[aId] = bridgeB to bId
            bridgeB.peerLinks[bId] = bridgeA to aId
        }
        val adapterA = IpP2pAdapter(nodeA, bridgeA, sessionScanIntervalMs = 100L)
        val adapterB = IpP2pAdapter(nodeB, bridgeB, sessionScanIntervalMs = 100L)
        adapterA.initialize(AdapterContext(ContextWrapper(null)))
        adapterB.initialize(AdapterContext(ContextWrapper(null)))
        adapterA.startReceiving()
        adapterB.startReceiving()
        delay(150L)
        try {
            val discovery = adapterA.discover(DiscoveryRequest(targetNodeId = nodeB))
            assertTrue(discovery is DiscoveryResult.Found)
            val endpoints = (discovery as DiscoveryResult.Found).endpoints
            assertEquals(2, endpoints.size)
            assertEquals(1, endpoints.first().priority)
            assertEquals(0, endpoints.last().priority)

            bridgeA.failedPaths += "a-primary"
            val messageId = UUID.randomUUID().toString()
            val message = McMessage(
                id = "local-$messageId",
                chatId = "phone-b@example.com",
                sender = "phone-a@example.com",
                recipient = "phone-b@example.com",
                text = "Передача через резервный P2P-канал",
                timestamp = System.currentTimeMillis() / 1000L,
                incoming = false,
                sequence = 1L,
                version = 1L,
                protocolMessageId = messageId
            )
            val payload = McUtApplicationCodec.encode(
                message = message,
                sender = "phone-a@example.com",
                recipient = "phone-b@example.com",
                senderPublicKey = publicA,
                senderId = "android-virtual-a",
                senderName = "phone-a",
                senderAvatarUrl = ""
            ) { bytes -> McCrypto.sign(keysA, bytes) }
            val transferId = McUtApplicationCodec.transferIdFor(message)
            val now = System.currentTimeMillis()
            val frame = UtFrame(
                protocolVersion = 1,
                transferId = transferId,
                frameId = transferId.value + "-0000",
                senderNodeId = nodeA,
                recipientNodeId = nodeB,
                createdAtMs = now,
                expiresAtMs = now + 60_000L,
                chunkIndex = 0,
                chunkCount = 1,
                payload = payload
            )
            val incoming = kotlinx.coroutines.async(kotlinx.coroutines.coroutineScope { this }) {
                withTimeout(3_000L) {
                    adapterB.observeEvents().first { it is AdapterEvent.IncomingFrame } as AdapterEvent.IncomingFrame
                }
            }
            assertTrue(adapterA.send(endpoints.first(), frame) is AdapterSendResult.Rejected)
            assertTrue(adapterA.send(endpoints.last(), frame) is AdapterSendResult.Accepted)
            val received = incoming.await()
            assertEquals(transferId, received.frame.transferId)
            val decoded = McUtApplicationCodec.decode(received.frame.payload, "phone-b@example.com", publicA)
            assertEquals(message.text, decoded.text)

            val receipt = kotlinx.coroutines.async(kotlinx.coroutines.coroutineScope { this }) {
                withTimeout(3_000L) {
                    adapterA.observeEvents().first {
                        it is AdapterEvent.ReceiptObserved && it.frameId == frame.frameId
                    } as AdapterEvent.ReceiptObserved
                }
            }
            assertTrue(adapterB.sendReceipt(received.endpoint, frame.frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED))
            assertEquals(frame.frameId, receipt.await().frameId)
        } finally {
            adapterA.shutdown()
            adapterB.shutdown()
        }
    }

    @Test
    fun twoVirtualPhonesExchangeSignedMessagesAndPeerReceiptsInBothDirections() = runBlocking {
        val generator = KeyPairGenerator.getInstance("Ed25519", McCrypto.provider)
        val keysA = generator.generateKeyPair()
        val keysB = generator.generateKeyPair()
        val publicA = Base64.getEncoder().encodeToString(keysA.public.encoded)
        val publicB = Base64.getEncoder().encodeToString(keysB.public.encoded)
        val nodeA = ru.mailchat.app.McUtNodeIdentity.fromPublicKey(publicA)
        val nodeB = ru.mailchat.app.McUtNodeIdentity.fromPublicKey(publicB)

        val linkA = VirtualDirectLink()
        val linkB = VirtualDirectLink()
        linkA.peerLink = linkB
        linkB.peerLink = linkA

        val phoneA = phone(
            "phone-a@example.com", keysA, nodeA, nodeB, "phone-b@example.com",
            "session-a-to-b", "session-b-to-a", linkA
        )
        val phoneB = phone(
            "phone-b@example.com", keysB, nodeB, nodeA, "phone-a@example.com",
            "session-b-to-a", "session-a-to-b", linkB
        )
        phoneA.adapter.initialize(AdapterContext(ContextWrapper(null)))
        phoneB.adapter.initialize(AdapterContext(ContextWrapper(null)))
        phoneA.adapter.startReceiving()
        phoneB.adapter.startReceiving()
        delay(150L)

        try {
            exchange(phoneA, phoneB, "Сообщение A → B", 1L)
            exchange(phoneB, phoneA, "Ответ B → A", 1L)
        } finally {
            phoneA.adapter.shutdown()
            phoneB.adapter.shutdown()
        }
    }
}
