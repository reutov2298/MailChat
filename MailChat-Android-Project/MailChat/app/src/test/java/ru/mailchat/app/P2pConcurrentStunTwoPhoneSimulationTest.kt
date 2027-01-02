package ru.mailchat.app

import android.content.ContextWrapper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import ru.mailchat.ut.adapters.p2p.IpP2pAdapter
import ru.mailchat.ut.adapters.p2p.McP2pDiagnosticsBridge
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.AdapterContext
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.AdapterEvent
import ru.mailchat.ut.api.AdapterSendResult
import ru.mailchat.ut.api.UtFrame
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.security.KeyPair
import java.util.Base64
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Two independent P2P engines use real local UDP sockets. Silent loopback STUN
 * endpoints hold candidate gathering open while both peers complete their actual
 * UDP hole-punch/data-probe sequence over the shared listener receive loops.
 */
@RunWith(RobolectricTestRunner::class)
class P2pConcurrentStunTwoPhoneSimulationTest {
    private suspend fun exchangeUtMessage(
        senderAdapter: IpP2pAdapter,
        receiverAdapter: IpP2pAdapter,
        senderEmail: String,
        receiverEmail: String,
        senderKeys: KeyPair,
        senderPublicKey: String,
        senderNodeId: String,
        receiverNodeId: String,
        endpoint: AdapterEndpoint,
        text: String,
        sequence: Long
    ) = coroutineScope {
        val nowMs = System.currentTimeMillis()
        val protocolMessageId = UUID.randomUUID().toString()
        val message = McMessage(
            id = "local-$protocolMessageId",
            chatId = receiverEmail,
            sender = senderEmail,
            recipient = receiverEmail,
            text = text,
            timestamp = nowMs / 1000L,
            incoming = false,
            sequence = sequence,
            version = 1L,
            protocolMessageId = protocolMessageId
        )
        val payload = McUtApplicationCodec.encode(
            message = message,
            sender = senderEmail,
            recipient = receiverEmail,
            senderPublicKey = senderPublicKey,
            senderId = "android-virtual-" + senderEmail.substringBefore("@"),
            senderName = senderEmail.substringBefore("@"),
            senderAvatarUrl = ""
        ) { bytes -> McCrypto.sign(senderKeys, bytes) }
        val transferId = McUtApplicationCodec.transferIdFor(message)
        val frame = UtFrame(
            protocolVersion = 1,
            transferId = transferId,
            frameId = transferId.value + "-0000",
            senderNodeId = senderNodeId,
            recipientNodeId = receiverNodeId,
            createdAtMs = nowMs,
            expiresAtMs = nowMs + 24L * 60L * 60L * 1000L,
            chunkIndex = 0,
            chunkCount = 1,
            payload = payload
        )
        val incoming = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(3_000L) {
                receiverAdapter.observeEvents().first { it is AdapterEvent.IncomingFrame } as AdapterEvent.IncomingFrame
            }
        }
        assertTrue(
            "P2P sender did not accept UT frame $sequence",
            senderAdapter.send(endpoint, frame) is AdapterSendResult.Accepted
        )
        val received = incoming.await()
        assertEquals(transferId, received.frame.transferId)
        assertEquals(senderNodeId, received.frame.senderNodeId)
        assertEquals(receiverNodeId, received.frame.recipientNodeId)
        val decoded = McUtApplicationCodec.decode(received.frame.payload, receiverEmail, senderPublicKey)
        assertEquals(text, decoded.text)
        assertEquals(senderEmail, decoded.sender)
        assertEquals(receiverEmail, decoded.recipient)

        val receipt = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(3_000L) {
                senderAdapter.observeEvents().first {
                    it is AdapterEvent.ReceiptObserved &&
                        it.frameId == frame.frameId &&
                        it.level == AdapterAcknowledgementLevel.PEER_UT_RECEIVED
                } as AdapterEvent.ReceiptObserved
            }
        }
        assertTrue(
            "P2P receiver could not send PEER_UT_RECEIVED for $sequence",
            receiverAdapter.sendReceipt(
                received.endpoint, frame.frameId, AdapterAcknowledgementLevel.PEER_UT_RECEIVED
            )
        )
        assertEquals(frame.frameId, receipt.await().frameId)
    }

    @Test
    fun bothVirtualPhonesCompleteUdpProbesBeforeStunGatheringFinishes(): Unit = runBlocking {
        // Prefer the IPv4 address selected by the OS routing table. In CI, the first
        // site-local address may be a Docker bridge gateway that rewrites UDP sources.
        val routedIpv4 = runCatching {
            DatagramSocket().use { routeSocket ->
                routeSocket.connect(InetSocketAddress(InetAddress.getByName("1.1.1.1"), 53))
                (routeSocket.localAddress as? Inet4Address)
                    ?.takeIf { !it.isLoopbackAddress && !it.isLinkLocalAddress && it.isSiteLocalAddress }
                    ?.hostAddress
            }
        }.getOrNull()
        val localIpv4 = routedIpv4 ?: Collections.list(NetworkInterface.getNetworkInterfaces())
            .flatMap { Collections.list(it.inetAddresses) }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress && it.isSiteLocalAddress }
            ?.hostAddress
        assertTrue("CI host must expose a private IPv4 interface", !localIpv4.isNullOrBlank())
        val host = requireNotNull(localIpv4)
        val loopback = InetAddress.getByName("127.0.0.1")

        DatagramSocket(0, loopback).use { silentStunA ->
            DatagramSocket(0, loopback).use { silentStunB ->
                val stunEndpoints = listOf(
                    McStunBinding.Endpoint("127.0.0.1", silentStunA.localPort),
                    McStunBinding.Endpoint("127.0.0.1", silentStunB.localPort)
                )
                val traceA = CopyOnWriteArrayList<String>()
                val traceB = CopyOnWriteArrayList<String>()
                val phoneA = McP2PDiagnostics { traceA.add(it) }
                val phoneB = McP2PDiagnostics { traceB.add(it) }
                val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val portA = CompletableDeferred<Int>()
                val portB = CompletableDeferred<Int>()
                val resultA = CompletableDeferred<List<McP2PDiagnostics.ProbeResult>>()
                val resultB = CompletableDeferred<List<McP2PDiagnostics.ProbeResult>>()
                val probeStartedA = AtomicLong(0L)
                val probeStartedB = AtomicLong(0L)
                val snapshot = McNetworkSnapshot(
                    interfaceName = "virtual-two-phone",
                    localIpv4 = host,
                    localIpv6 = "",
                    publicIpv4 = "",
                    androidNetwork = null
                )
                val sessionId = "virtual-p2p-concurrent-stun"

                try {
                    val gatherA = async(Dispatchers.IO) {
                        phoneA.startListeners(
                            snapshot, sessionId, "initiator", "virtual-phone-A",
                            onListenersReady = {
                                portA.complete(phoneA.udpListenerLocalPort(4))
                                ioScope.launch {
                                    try {
                                        val remotePort = withTimeout(2_000L) { portB.await() }
                                        probeStartedA.set(System.nanoTime())
                                        resultA.complete(
                                            phoneA.testPeer(
                                                sessionId,
                                                McP2PDiagnostics.Candidates("", "", 0, 0, 0, 0, host, remotePort),
                                                "initiator", "virtual-phone-A"
                                            )
                                        )
                                    } catch (error: Throwable) {
                                        resultA.completeExceptionally(error)
                                    }
                                }
                            },
                            stunEndpoints = stunEndpoints
                        )
                    }
                    val gatherB = async(Dispatchers.IO) {
                        phoneB.startListeners(
                            snapshot, sessionId, "responder", "virtual-phone-B",
                            onListenersReady = {
                                portB.complete(phoneB.udpListenerLocalPort(4))
                                ioScope.launch {
                                    try {
                                        val remotePort = withTimeout(2_000L) { portA.await() }
                                        probeStartedB.set(System.nanoTime())
                                        resultB.complete(
                                            phoneB.testPeer(
                                                sessionId,
                                                McP2PDiagnostics.Candidates("", "", 0, 0, 0, 0, host, remotePort),
                                                "responder", "virtual-phone-B"
                                            )
                                        )
                                    } catch (error: Throwable) {
                                        resultB.completeExceptionally(error)
                                    }
                                }
                            },
                            stunEndpoints = stunEndpoints
                        )
                    }

                    val probeResults = withTimeout(1_500L) { awaitAll(resultA, resultB) }
                    val probesElapsedMs = (System.nanoTime() -
                        minOf(probeStartedA.get(), probeStartedB.get())) / 1_000_000L
                    assertTrue("Both phones must verify the direct UDP path", probeResults.all { list ->
                        list.any { it.method == "IPv4/UDP" && it.success && it.packetsAcked == McP2PDiagnostics.PACKET_COUNT }
                    })
                    assertTrue("UDP probes should finish while STUN is still pending (${probesElapsedMs}ms)", probesElapsedMs < 1_500L)
                    assertFalse("Phone A STUN gathering unexpectedly finished before peer probes", gatherA.isCompleted)
                    assertFalse("Phone B STUN gathering unexpectedly finished before peer probes", gatherB.isCompleted)

                    withTimeout(4_000L) { awaitAll(gatherA, gatherB) }

                    // Continue over the same UDP sockets: exchange a pinned Ed25519
                    // handshake, then six signed MC UT messages with peer receipts.
                    val emailA = "phone-a@example.com"
                    val emailB = "phone-b@example.com"
                    val identityA = McCrypto.generate()
                    val identityB = McCrypto.generate()
                    val publicA = McCrypto.publicKey(identityA)
                    val publicB = McCrypto.publicKey(identityB)
                    val chatId = listOf(emailA, emailB).sorted().first()
                    val incomingOffer = Channel<McP2PFrameCodec.VerifiedFrame>(Channel.UNLIMITED)
                    val incomingResponse = Channel<McP2PFrameCodec.VerifiedFrame>(Channel.UNLIMITED)
                    val endpointSeenByA = probeResults[0].first { it.method == "IPv4/UDP" && it.success }
                        .peerObservedEndpoint ?: InetSocketAddress(host, portB.await())
                    val endpointSeenByB = probeResults[1].first { it.method == "IPv4/UDP" && it.success }
                        .peerObservedEndpoint ?: InetSocketAddress(host, portA.await())
                    phoneA.configureDirectDataChannel(
                        sessionId, emailA, emailB, chatId, publicB,
                        endpointSeenByA, identityA
                    ) { frame ->
                        if (frame.frame.kind == "handshake_response") {
                            incomingResponse.send(frame)
                            true
                        } else false
                    }
                    phoneB.configureDirectDataChannel(
                        sessionId, emailB, emailA, chatId, publicA,
                        endpointSeenByB, identityB
                    ) { frame ->
                        if (frame.frame.kind == "handshake_offer") {
                            incomingOffer.send(frame)
                            true
                        } else false
                    }
                    val initiator = McP2PHandshake.createOffer(identityA, sessionId, emailA, emailB)
                    val offerSent = phoneA.sendDirectDataFrame(
                        sessionId, "handshake_offer", UUID.randomUUID().toString(),
                        McP2PHandshakeCodec.encodeOffer(initiator.offer).toByteArray(Charsets.UTF_8)
                    )
                    assertTrue(
                        "Initiator handshake offer was not ACKed over UDP. " +
                            "A=${phoneA.localSocketReport()} trace=${traceA.takeLast(16).joinToString(" || ")}; " +
                            "B=${phoneB.localSocketReport()} trace=${traceB.takeLast(16).joinToString(" || ")}",
                        offerSent
                    )
                    val offerFrame = withTimeout(3_000L) { incomingOffer.receive() }
                    assertEquals(publicA, offerFrame.senderPublicKey)
                    val offer = McP2PHandshakeCodec.decodeOffer(String(offerFrame.frame.payload, Charsets.UTF_8))
                    val responder = McP2PHandshake.acceptOffer(offer, publicA, identityB)
                    assertTrue(
                        "Responder handshake response was not ACKed over UDP",
                        phoneB.sendDirectDataFrame(
                            sessionId, "handshake_response", UUID.randomUUID().toString(),
                            McP2PHandshakeCodec.encodeResponse(responder.response).toByteArray(Charsets.UTF_8)
                        )
                    )
                    val responseFrame = withTimeout(3_000L) { incomingResponse.receive() }
                    assertEquals(publicB, responseFrame.senderPublicKey)
                    val response = McP2PHandshakeCodec.decodeResponse(
                        String(responseFrame.frame.payload, Charsets.UTF_8)
                    )
                    McP2PHandshake.finishInitiator(initiator, response, publicB)
                    assertTrue(phoneA.markDirectDataChannelAuthenticated(sessionId))
                    assertTrue(phoneB.markDirectDataChannelAuthenticated(sessionId))

                    val nodeA = McUtNodeIdentity.fromPublicKey(publicA)
                    val nodeB = McUtNodeIdentity.fromPublicKey(publicB)
                    val adapterA = IpP2pAdapter(
                        nodeA, McP2pDiagnosticsBridge(phoneA), sessionScanIntervalMs = 100L
                    )
                    val adapterB = IpP2pAdapter(
                        nodeB, McP2pDiagnosticsBridge(phoneB), sessionScanIntervalMs = 100L
                    )
                    adapterA.initialize(AdapterContext(ContextWrapper(null)))
                    adapterB.initialize(AdapterContext(ContextWrapper(null)))
                    adapterA.startReceiving()
                    adapterB.startReceiving()
                    delay(200L)
                    val endpointA = AdapterEndpoint(IpP2pAdapter.ADAPTER_ID, sessionId, emailB)
                    val endpointB = AdapterEndpoint(IpP2pAdapter.ADAPTER_ID, sessionId, emailA)
                    val schedule = listOf("A", "B", "B", "A", "A", "B")
                    var sequenceA = 0L
                    var sequenceB = 0L
                    try {
                        for (sender in schedule) {
                            if (sender == "A") {
                                sequenceA++
                                exchangeUtMessage(
                                    adapterA, adapterB, emailA, emailB, identityA, publicA,
                                    nodeA, nodeB, endpointA, "A → B / " + sequenceA, sequenceA
                                )
                            } else {
                                sequenceB++
                                exchangeUtMessage(
                                    adapterB, adapterA, emailB, emailA, identityB, publicB,
                                    nodeB, nodeA, endpointB, "B → A / " + sequenceB, sequenceB
                                )
                            }
                        }
                    } finally {
                        adapterA.shutdown()
                        adapterB.shutdown()
                    }
                    assertEquals("Phone A must deliver three UT messages", 3L, sequenceA)
                    assertEquals("Phone B must deliver three UT messages", 3L, sequenceB)
                } finally {
                    ioScope.cancel()
                    phoneA.shutdown()
                    phoneB.shutdown()
                }
            }
        }
    }
}
