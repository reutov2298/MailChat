package ru.mailchat.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
class McP2PProvisionalHandshakeSimulationTest {

    @Test
    fun firstSignedHandshakeOfferLearnsUdpEndpointAndAllowsBidirectionalReply() = runBlocking {
        val localIpv4 = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces())
                .asSequence()
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .flatMap { Collections.list(it.inetAddresses).asSequence() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                ?.hostAddress
        }.getOrNull()
        assumeTrue("CI runner has no non-loopback IPv4 interface", !localIpv4.isNullOrBlank())
        val host = localIpv4!!
        val snapshot = McNetworkSnapshot(
            deviceModel = "virtual-node",
            androidVersion = "test",
            appVersion = "test",
            networkType = "wifi",
            interfaceName = "virtual0",
            localIpv4 = host,
            localIpv6 = "",
            publicIpv4 = "",
            publicIpv6 = "",
            internet = "available",
            updatedAt = System.currentTimeMillis(),
            checking = false
        )
        val sessionId = "provisional-session-204"
        val chatId = "virtual-chat-204"
        val a = McP2PDiagnostics()
        val b = McP2PDiagnostics()
        try {
            a.startListeners(snapshot, sessionId, "initiator", "virtual-a", performStun = false)
            b.startListeners(snapshot, sessionId, "responder", "virtual-b", performStun = false)
            val endpointA = a.localUdp4EndpointForTest()
                ?: throw AssertionError("A UDP listener was not opened")
            val endpointB = b.localUdp4EndpointForTest()
                ?: throw AssertionError("B UDP listener was not opened")
            assertTrue("A UDP listener port is invalid", endpointA.port in 1..65535)
            assertTrue("B UDP listener port is invalid", endpointB.port in 1..65535)

            val aKeys = ed25519()
            val bKeys = ed25519()
            val aPublic = Base64.getEncoder().encodeToString(aKeys.public.encoded)
            val bPublic = Base64.getEncoder().encodeToString(bKeys.public.encoded)
            val receivedAtA = CompletableDeferred<McP2PFrameCodec.VerifiedFrame>()
            val receivedAtB = CompletableDeferred<McP2PFrameCodec.VerifiedFrame>()

            // A has no peer endpoint yet. Its provisional receiver accepts only a
            // correctly signed handshake_offer from its already-pinned B identity.
            a.configureDirectDataChannel(
                sessionId, "a@example.test", "b@example.test", chatId, bPublic,
                InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 9), aKeys
            ) { verified ->
                receivedAtA.complete(verified)
                true
            }
            b.configureDirectDataChannel(
                sessionId, "b@example.test", "a@example.test", chatId, aPublic,
                endpointA, bKeys
            ) { verified ->
                receivedAtB.complete(verified)
                true
            }

            val offerAccepted = b.sendDirectDataFrame(
                sessionId, "handshake_offer", "offer-204",
                """{"sessionId":"$sessionId","offer":"virtual-offer","candidates":{"ipv4":"$host","udp4":${endpointB.port}}}""".toByteArray()
            )
            assertTrue("A did not ACK the first signed offer", offerAccepted)
            val offer = withTimeout(5_000L) { receivedAtA.await() }
            assertEquals("handshake_offer", offer.frame.kind)
            assertEquals(endpointB, offer.sourceEndpoint)

            val responseAccepted = a.sendDirectDataFrame(
                sessionId, "handshake_response", "response-204",
                """{"sessionId":"$sessionId","response":"virtual-response"}""".toByteArray()
            )
            assertTrue("B did not ACK the direct handshake response", responseAccepted)
            val response = withTimeout(5_000L) { receivedAtB.await() }
            assertEquals("handshake_response", response.frame.kind)
            assertEquals(endpointA, response.sourceEndpoint)
        } finally {
            a.stopListeners()
            b.stopListeners()
        }
    }

    private fun ed25519(): KeyPair =
        KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
}
