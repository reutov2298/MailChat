package ru.mailchat.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

/**
 * Two independent P2P engines use real local UDP sockets. Silent loopback STUN
 * endpoints hold candidate gathering open while both peers complete their actual
 * UDP hole-punch/data-probe sequence over the shared listener receive loops.
 */
@RunWith(RobolectricTestRunner::class)
class P2pConcurrentStunTwoPhoneSimulationTest {
    @Test
    fun bothVirtualPhonesCompleteUdpProbesBeforeStunGatheringFinishes(): Unit = runBlocking {
        val localIpv4 = Collections.list(NetworkInterface.getNetworkInterfaces())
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
                val phoneA = McP2PDiagnostics()
                val phoneB = McP2PDiagnostics()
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
                                                McP2PDiagnostics.Candidates(host, "", 0, remotePort, 0, 0),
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
                                                McP2PDiagnostics.Candidates(host, "", 0, remotePort, 0, 0),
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
                } finally {
                    ioScope.cancel()
                    phoneA.shutdown()
                    phoneB.shutdown()
                }
            }
        }
    }
}
