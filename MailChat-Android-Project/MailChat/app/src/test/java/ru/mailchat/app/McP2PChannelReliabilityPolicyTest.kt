package ru.mailchat.app

import android.net.Network
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class McP2PChannelReliabilityPolicyTest {
    @Test
    fun oneOrTwoMissedDataFramesDoNotDestroyAuthenticatedChannel() {
        assertTrue(McP2PChannelReliabilityPolicy.shouldRetainAfterFailure("text", 1))
        assertTrue(McP2PChannelReliabilityPolicy.shouldRetainAfterFailure("text", 2))
        assertFalse(McP2PChannelReliabilityPolicy.shouldRetainAfterFailure("text", 3))
    }

    @Test
    fun heartbeatLossNeverImmediatelyDestroysAuthenticatedChannel() {
        assertTrue(McP2PChannelReliabilityPolicy.shouldRetainAfterFailure("heartbeat", 1))
        assertTrue(McP2PChannelReliabilityPolicy.shouldRetainAfterFailure("heartbeat", 3))
        assertTrue(McP2PChannelReliabilityPolicy.shouldRetainAfterFailure("heartbeat", 10))
    }

    @Test
    fun existingListenerIsRetainedWhenDefaultNetworkChangesButBoundNetworkIsNotLost() {
        assertTrue(McP2PListenerLifecyclePolicy.shouldReuseExistingListener(
            hasCandidates = true, boundNetworkLost = false
        ))
        assertFalse(McP2PListenerLifecyclePolicy.shouldReuseExistingListener(
            hasCandidates = false, boundNetworkLost = false
        ))
    }

    @Test
    fun actualNetworkLossClosesListenerSocketsCancelsJobsAndCompletesUdpWaiters() {
        val diagnostics = McP2PDiagnostics()
        val network = testNetwork(101L)
        val udp = DatagramSocket()
        val tcp = ServerSocket(0)
        val waiter = CompletableDeferred<SocketAddress>()
        val listenerJob = Job()

        privateField<CopyOnWriteArrayList<DatagramSocket>>(diagnostics, "udpServers").add(udp)
        privateField<CopyOnWriteArrayList<ServerSocket>>(diagnostics, "tcpServers").add(tcp)
        privateField<CopyOnWriteArrayList<Job>>(diagnostics, "listenerJobs").add(listenerJob)
        privateField<ConcurrentHashMap<String, CompletableDeferred<SocketAddress>>>(diagnostics, "udpWaiters")["probe"] = waiter
        privateField<ConcurrentHashMap<String, suspend (String, InetSocketAddress) -> Unit>>(
            diagnostics, "candidateSignalHandlers"
        )["session"] = { _, _ -> }
        privateField<ConcurrentHashMap<String, suspend (InetSocketAddress) -> Unit>>(
            diagnostics, "peerProbeHandlers"
        )["session"] = {}
        setPrivateField(diagnostics, "activeNetwork", network)

        assertTrue(diagnostics.invalidateNetwork(network, networkType = "Wi-Fi"))
        assertTrue(udp.isClosed)
        assertTrue(tcp.isClosed)
        assertTrue(listenerJob.isCancelled)
        assertTrue(waiter.isCompleted)
        assertTrue(privateField<ConcurrentHashMap<String, suspend (String, InetSocketAddress) -> Unit>>(
            diagnostics, "candidateSignalHandlers"
        ).isEmpty())
        assertTrue(privateField<ConcurrentHashMap<String, suspend (InetSocketAddress) -> Unit>>(
            diagnostics, "peerProbeHandlers"
        ).isEmpty())
        assertEquals(null, privateField<Network?>(diagnostics, "activeNetwork"))
        assertFalse(diagnostics.invalidateNetwork(network, networkType = "Wi-Fi"))
        diagnostics.shutdown()
    }

    @Test
    fun lateLossForOldNetworkDoesNotCloseNewNetworkListener() {
        val diagnostics = McP2PDiagnostics()
        val oldNetwork = testNetwork(101L)
        val newNetwork = testNetwork(202L)
        val udp = DatagramSocket()
        privateField<CopyOnWriteArrayList<DatagramSocket>>(diagnostics, "udpServers").add(udp)
        setPrivateField(diagnostics, "activeNetwork", newNetwork)

        assertFalse(diagnostics.invalidateNetwork(oldNetwork, networkType = "Wi-Fi"))
        assertFalse(udp.isClosed)
        assertSame(newNetwork, privateField<Network?>(diagnostics, "activeNetwork"))
        diagnostics.shutdown()
    }

    private fun testNetwork(netId: Long): Network =
        Network.fromNetworkHandle((netId shl 32) or 0xcafed00dL)

    @Suppress("UNCHECKED_CAST")
    private fun <T> privateField(instance: Any, name: String): T {
        val field = instance.javaClass.getDeclaredField(name)
        field.isAccessible = true
        return field.get(instance) as T
    }

    private fun setPrivateField(instance: Any, name: String, value: Any?) {
        val field = instance.javaClass.getDeclaredField(name)
        field.isAccessible = true
        field.set(instance, value)
    }
}
