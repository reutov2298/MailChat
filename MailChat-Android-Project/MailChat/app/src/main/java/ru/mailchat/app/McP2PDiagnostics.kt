package ru.mailchat.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Bounded, data-free direct reachability probes for an explicitly paired MC peer.
 * Listeners expose only ephemeral ports and echo a short session-bound challenge.
 */
class McP2PDiagnostics {
    data class Candidates(
        val ipv4: String,
        val ipv6: String,
        val tcp4: Int,
        val udp4: Int,
        val tcp6: Int,
        val udp6: Int
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("ipv4", ipv4)
            .put("ipv6", ipv6)
            .put("tcp4", tcp4)
            .put("udp4", udp4)
            .put("tcp6", tcp6)
            .put("udp6", udp6)

        companion object {
            fun fromJson(json: JSONObject): Candidates = Candidates(
                json.optString("ipv4").take(64),
                json.optString("ipv6").take(128),
                json.optInt("tcp4", 0).coerceIn(0, 65535),
                json.optInt("udp4", 0).coerceIn(0, 65535),
                json.optInt("tcp6", 0).coerceIn(0, 65535),
                json.optInt("udp6", 0).coerceIn(0, 65535)
            )
        }
    }

    data class ProbeResult(
        val method: String,
        val endpoint: String,
        val success: Boolean,
        val rttMs: Long?,
        val reason: String
    ) {
        fun asLine(): String = "$method $endpoint: " +
            if (success) "успешно, RTT=${rttMs ?: "—"} мс" else "не удалось: $reason"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tcpServers = CopyOnWriteArrayList<ServerSocket>()
    private val udpServers = CopyOnWriteArrayList<DatagramSocket>()
    private val listenerJobs = CopyOnWriteArrayList<Job>()
    @Volatile private var candidates: Candidates? = null

    @Synchronized
    fun startListeners(snapshot: McNetworkSnapshot): Candidates {
        candidates?.let { return it }
        val tcp4 = runCatching {
            ServerSocket(0, 8, InetAddress.getByName("0.0.0.0")).also { server ->
                server.soTimeout = 1000
                tcpServers += server
                listenerJobs += scope.launch { acceptLoop(server) }
            }
        }.getOrNull()
        val udp4 = runCatching {
            DatagramSocket(null).also { socket ->
                socket.reuseAddress = false
                socket.bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), 0))
                socket.soTimeout = 1000
                udpServers += socket
                listenerJobs += scope.launch { udpLoop(socket) }
            }
        }.getOrNull()
        val tcp6 = runCatching {
            ServerSocket(0, 8, InetAddress.getByName("::")).also { server ->
                server.soTimeout = 1000
                tcpServers += server
                listenerJobs += scope.launch { acceptLoop(server) }
            }
        }.getOrNull()
        val udp6 = runCatching {
            DatagramSocket(null).also { socket ->
                socket.reuseAddress = false
                socket.bind(InetSocketAddress(InetAddress.getByName("::"), 0))
                socket.soTimeout = 1000
                udpServers += socket
                listenerJobs += scope.launch { udpLoop(socket) }
            }
        }.getOrNull()

        return Candidates(
            ipv4 = snapshot.localIpv4.takeIf { it.contains('.') && it != "—" }.orEmpty(),
            ipv6 = snapshot.publicIpv6.takeIf { value ->
                value.contains(':') && value != "—" && value != "Недоступен" &&
                    !value.startsWith("fe80", true) && !value.startsWith("fc", true) &&
                    !value.startsWith("fd", true)
            }.orEmpty(),
            tcp4 = tcp4?.localPort ?: 0,
            udp4 = udp4?.localPort ?: 0,
            tcp6 = tcp6?.localPort ?: 0,
            udp6 = udp6?.localPort ?: 0
        ).also { candidates = it }
    }

    private suspend fun acceptLoop(server: ServerSocket) {
        while (scope.isActive && !server.isClosed) {
            try {
                val client = server.accept()
                scope.launch {
                    client.use { socket ->
                        socket.soTimeout = 2500
                        val input = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                        val line = input.readLine()?.take(240) ?: return@use
                        if (line.startsWith("MC-P2P|")) {
                            socket.getOutputStream().write((line + "\n").toByteArray(Charsets.UTF_8))
                            socket.getOutputStream().flush()
                        }
                    }
                }
            } catch (_: SocketTimeoutException) {
                // Periodically observe cancellation.
            } catch (_: Exception) {
                if (!server.isClosed) delay(100)
            }
        }
    }

    private suspend fun udpLoop(server: DatagramSocket) {
        val buffer = ByteArray(512)
        while (scope.isActive && !server.isClosed) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                server.receive(packet)
                val value = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                if (value.startsWith("MC-P2P|") && value.length <= 240) {
                    val bytes = value.toByteArray(Charsets.UTF_8)
                    server.send(DatagramPacket(bytes, bytes.size, packet.socketAddress))
                }
            } catch (_: SocketTimeoutException) {
                // Periodically observe cancellation.
            } catch (_: Exception) {
                if (!server.isClosed) delay(100)
            }
        }
    }

    suspend fun testPeer(sessionId: String, peer: Candidates): List<ProbeResult> =
        withContext(Dispatchers.IO) {
            val results = mutableListOf<ProbeResult>()
            val endpoints = buildList {
                if (peer.ipv6.isNotBlank()) {
                    if (peer.tcp6 > 0) add(Triple("IPv6/TCP", peer.ipv6, peer.tcp6))
                    if (peer.udp6 > 0) add(Triple("IPv6/UDP", peer.ipv6, peer.udp6))
                }
                if (peer.ipv4.isNotBlank()) {
                    if (peer.tcp4 > 0) add(Triple("IPv4 host/TCP", peer.ipv4, peer.tcp4))
                    if (peer.udp4 > 0) add(Triple("IPv4 host/UDP", peer.ipv4, peer.udp4))
                }
            }
            for ((method, host, port) in endpoints) {
                val result = if (method.endsWith("TCP")) {
                    probeTcp(sessionId, method, host, port)
                } else {
                    probeUdp(sessionId, method, host, port)
                }
                results += result
            }
            results
        }

    private fun challenge(sessionId: String): String =
        "MC-P2P|$sessionId|${UUID.randomUUID()}"

    private fun probeTcp(sessionId: String, method: String, host: String, port: Int): ProbeResult {
        val endpoint = "$host:$port"
        val payload = challenge(sessionId)
        val started = System.nanoTime()
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(InetAddress.getByName(host), port), 2500)
                socket.soTimeout = 2500
                socket.getOutputStream().write((payload + "\n").toByteArray(Charsets.UTF_8))
                socket.getOutputStream().flush()
                val response = socket.getInputStream().bufferedReader(Charsets.UTF_8).readLine()
                if (response != payload) throw IllegalStateException("ответ challenge не совпал")
            }
            ProbeResult(method, endpoint, true, (System.nanoTime() - started) / 1_000_000L, "Прямой обмен подтверждён")
        } catch (e: Exception) {
            ProbeResult(method, endpoint, false, null, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun probeUdp(sessionId: String, method: String, host: String, port: Int): ProbeResult {
        val endpoint = "$host:$port"
        val payload = challenge(sessionId).toByteArray(Charsets.UTF_8)
        val started = System.nanoTime()
        return try {
            DatagramSocket().use { socket ->
                socket.soTimeout = 2500
                val address = InetAddress.getByName(host)
                socket.send(DatagramPacket(payload, payload.size, address, port))
                val response = ByteArray(512)
                val packet = DatagramPacket(response, response.size)
                socket.receive(packet)
                val echoed = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                if (echoed != String(payload, Charsets.UTF_8)) throw IllegalStateException("UDP challenge не совпал")
            }
            ProbeResult(method, endpoint, true, (System.nanoTime() - started) / 1_000_000L, "Прямой UDP-обмен подтверждён")
        } catch (e: Exception) {
            ProbeResult(method, endpoint, false, null, e.message ?: e.javaClass.simpleName)
        }
    }

    fun keepAliveFor(durationMs: Long) {
        scope.launch {
            delay(durationMs.coerceIn(30_000L, 600_000L))
            close()
        }
    }

    @Synchronized
    fun close() {
        tcpServers.forEach { runCatching { it.close() } }
        udpServers.forEach { runCatching { it.close() } }
        listenerJobs.forEach { it.cancel() }
        tcpServers.clear()
        udpServers.clear()
        listenerJobs.clear()
        candidates = null
    }

    fun shutdown() {
        close()
        scope.cancel()
    }
}
