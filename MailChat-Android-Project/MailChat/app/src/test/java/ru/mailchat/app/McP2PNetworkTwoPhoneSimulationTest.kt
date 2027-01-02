package ru.mailchat.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Exercises the real McP2PDiagnostics UDP listener on two isolated loopback
 * phones. This verifies socket-level echo/hole-punch behavior, not carrier NAT.
 */
class McP2PNetworkTwoPhoneSimulationTest {
    private val loopback = InetAddress.getByName("127.0.0.1")

    @Test
    fun twoVirtualPhonesEstablishUdpPathAndExchangeSyntheticFramesBothWays() = runBlocking {
        val socketA = DatagramSocket(null).apply { reuseAddress = false; bind(InetSocketAddress(loopback, 0)) }
        val socketB = DatagramSocket(null).apply { reuseAddress = false; bind(InetSocketAddress(loopback, 0)) }
        val phoneA = McP2PDiagnostics()
        val phoneB = McP2PDiagnostics()
        phoneA.attachUdpListenerForTesting(socketA)
        phoneB.attachUdpListenerForTesting(socketB)
        val sessionId = "virtual-two-phone-session-212"
        try {
            val candidatesForA = McP2PDiagnostics.Candidates(
                ipv4 = "127.0.0.1", ipv6 = "", tcp4 = 0, udp4 = socketB.localPort, tcp6 = 0, udp6 = 0
            )
            val candidatesForB = McP2PDiagnostics.Candidates(
                ipv4 = "127.0.0.1", ipv6 = "", tcp4 = 0, udp4 = socketA.localPort, tcp6 = 0, udp6 = 0
            )
            val results = coroutineScope {
                val a = async { phoneA.testPeer(sessionId, candidatesForA, "initiator", "virtual-phone-a") }
                val b = async { phoneB.testPeer(sessionId, candidatesForB, "responder", "virtual-phone-b") }
                a.await() to b.await()
            }
            assertEquals(1, results.first.size)
            assertEquals(1, results.second.size)
            assertTrue("Phone A did not verify the direct UDP path", results.first.single().success)
            assertTrue("Phone B did not verify the direct UDP path", results.second.single().success)
            assertEquals(10, results.first.single().packetsAcked)
            assertEquals(10, results.second.single().packetsAcked)
        } finally {
            phoneA.shutdown()
            phoneB.shutdown()
        }
    }

    @Test
    fun independentStunServersAreMultiplexedConcurrentlyOnOneP2pSocket() = runBlocking {
        val listener = DatagramSocket(null).apply { reuseAddress = false; bind(InetSocketAddress(loopback, 0)) }
        val serverA = DatagramSocket(0, loopback).apply { soTimeout = 3_000 }
        val serverB = DatagramSocket(0, loopback).apply { soTimeout = 3_000 }
        val diagnostics = McP2PDiagnostics()
        diagnostics.attachUdpListenerForTesting(listener)

        suspend fun respond(server: DatagramSocket, mappedPort: Int) {
            val request = DatagramPacket(ByteArray(128), 128)
            server.receive(request)
            delay(500L)
            val transactionId = request.data.copyOfRange(request.offset + 8, request.offset + 20)
            val addressBytes = InetAddress.getByName("198.51.100.10").address
            val mask = byteArrayOf(0x21, 0x12, 0xa4.toByte(), 0x42)
            val xorAddress = ByteArray(4) { index ->
                (addressBytes[index].toInt() xor (mask[index].toInt() and 0xff)).toByte()
            }
            val response = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
                .putShort(0x0101.toShort())
                .putShort(12.toShort())
                .putInt(0x2112A442)
                .put(transactionId)
                .putShort(0x0020.toShort())
                .putShort(8.toShort())
                .put(0)
                .put(1)
                .putShort((mappedPort xor 0x2112).toShort())
                .put(xorAddress)
                .array()
            server.send(DatagramPacket(response, response.size, request.socketAddress))
        }

        try {
            val started = System.nanoTime()
            val probes = coroutineScope {
                val serverJobA = async(Dispatchers.IO) { respond(serverA, 42001) }
                val serverJobB = async(Dispatchers.IO) { respond(serverB, 42002) }
                val probeA = async {
                    diagnostics.probeStunOnListener(
                        listener, null, McStunBinding.Endpoint("127.0.0.1", serverA.localPort),
                        4, "virtual-stun-session-212", "initiator", "virtual-phone-a"
                    )
                }
                val probeB = async {
                    diagnostics.probeStunOnListener(
                        listener, null, McStunBinding.Endpoint("127.0.0.1", serverB.localPort),
                        4, "virtual-stun-session-212", "initiator", "virtual-phone-a"
                    )
                }
                serverJobA.await()
                serverJobB.await()
                probeA.await() to probeB.await()
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            assertEquals("success", probes.first.status)
            assertEquals("success", probes.second.status)
            assertEquals(42001, probes.first.mapping?.port)
            assertEquals(42002, probes.second.mapping?.port)
            assertTrue("STUN requests appear serialized: elapsed=${elapsedMs}ms", elapsedMs < 1_000L)
        } finally {
            diagnostics.shutdown()
            serverA.close()
            serverB.close()
        }
    }
}
