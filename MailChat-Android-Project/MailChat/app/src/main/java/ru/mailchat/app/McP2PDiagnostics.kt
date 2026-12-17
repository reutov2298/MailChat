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
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Conservative filtering for addresses advertised to a remote peer.
 * These checks classify address scope; they do not prove reachability.
 */
internal object McP2PCandidateAddressPolicy {
    fun publicIpv4(value: String): String {
        val parts = value.trim().split('.')
        if (parts.size != 4) return ""
        val octets = parts.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return "" }
        val a = octets[0]; val b = octets[1]; val c = octets[2]; val d = octets[3]
        val rejected = when {
            a == 0 || a == 10 || a == 127 -> true
            a == 100 && b in 64..127 -> true
            a == 169 && b == 254 -> true
            a == 172 && b in 16..31 -> true
            a == 192 && b == 0 && c == 0 -> true
            a == 192 && b == 0 && c == 2 -> true
            a == 192 && b == 88 && c == 99 -> true
            a == 192 && b == 168 -> true
            a == 198 && b in 18..19 -> true
            a == 198 && b == 51 && c == 100 -> true
            a == 203 && b == 0 && c == 113 -> true
            a >= 224 -> true
            else -> false
        }
        if (rejected || (a == 255 && b == 255 && c == 255 && d == 255)) return ""
        return octets.joinToString(".")
    }

    fun publicIpv6(value: String): String {
        val address = value.trim().substringBefore('%')
        if (!address.contains(':') || address.length > 64) return ""
        val parsed = runCatching { InetAddress.getByName(address) }.getOrNull() as? java.net.Inet6Address ?: return ""
        val bytes = parsed.address
        if (parsed.isAnyLocalAddress || parsed.isLoopbackAddress || parsed.isLinkLocalAddress ||
            parsed.isSiteLocalAddress || parsed.isMulticastAddress) return ""
        if ((bytes[0].toInt() and 0xfe) == 0xfc) return ""
        if (bytes.take(10).all { it == 0.toByte() } &&
            bytes[10] == 0xff.toByte() && bytes[11] == 0xff.toByte()) return ""
        if ((bytes[0].toInt() and 0xff) == 0x20 &&
            (bytes[1].toInt() and 0xff) == 0x01 &&
            (bytes[2].toInt() and 0xff) == 0x0d &&
            (bytes[3].toInt() and 0xff) == 0xb8) return ""
        if ((bytes[0].toInt() and 0xff) == 0x20 &&
            (bytes[1].toInt() and 0xff) == 0x01 &&
            (bytes[2].toInt() and 0xff) == 0x00 &&
            (bytes[3].toInt() and 0xf0) == 0x10) return ""
        return parsed.hostAddress.substringBefore('%').lowercase(Locale.ROOT)
    }
}

/**
 * Direct reachability and synthetic throughput diagnostics.
 * Only synthetic 1 KiB test payloads are sent; MC chat content is never passed here.
 */
class McP2PDiagnostics(private val trace: (String) -> Unit = {}) {
    data class Candidates(
        val ipv4: String,
        val ipv6: String,
        val tcp4: Int,
        val udp4: Int,
        val tcp6: Int,
        val udp6: Int
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("ipv4", ipv4).put("ipv6", ipv6)
            .put("tcp4", tcp4).put("udp4", udp4)
            .put("tcp6", tcp6).put("udp6", udp6)

        companion object {
            fun fromJson(json: JSONObject) = Candidates(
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
        val reason: String,
        val packetsSent: Int,
        val packetsAcked: Int,
        val bytesSent: Int,
        val bytesAcked: Int,
        val throughputKbps: Double?,
        val packetLossPercent: Int?
    ) {
        fun asLine(): String {
            val speed = throughputKbps?.let { String.format(Locale.US, "%.1f Кбит/с", it) } ?: "—"
            val loss = packetLossPercent?.let { it.toString() + "%" } ?: "—"
            return "$method $endpoint: " +
                if (success) "10/10 пакетов, RTT=" + (rttMs ?: "—") + " мс, потери=" + loss + ", скорость=" + speed
                else "не удалось: " + reason + "; ACK=" + packetsAcked + "/" + packetsSent + ", потери=" + loss
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tcpServers = CopyOnWriteArrayList<ServerSocket>()
    private val udpServers = CopyOnWriteArrayList<DatagramSocket>()
    private val listenerJobs = CopyOnWriteArrayList<Job>()
    @Volatile private var candidates: Candidates? = null

    @Synchronized
    fun startListeners(
        snapshot: McNetworkSnapshot,
        sessionId: String = "",
        role: String = "unknown",
        installationId: String = ""
    ): Candidates {
        candidates?.let { existing ->
            emit(sessionId, "P2P_CANDIDATES_COLLECTED", role, installationId, result = "reused",
                extras = JSONObject().put("candidates", existing.toJson()))
            return existing
        }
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

        // Local interface IPv4 addresses are not remotely routable candidates.
        // Public IP observation does not prove that the local listener port is mapped.
        val ipv4 = McP2PCandidateAddressPolicy.publicIpv4(snapshot.publicIpv4)
        val ipv6 = McP2PCandidateAddressPolicy.publicIpv6(snapshot.publicIpv6)
        val result = Candidates(
            ipv4 = ipv4,
            ipv6 = ipv6,
            tcp4 = (tcp4?.localPort ?: 0).takeIf { ipv4.isNotBlank() } ?: 0,
            udp4 = (udp4?.localPort ?: 0).takeIf { ipv4.isNotBlank() } ?: 0,
            tcp6 = (tcp6?.localPort ?: 0).takeIf { ipv6.isNotBlank() } ?: 0,
            udp6 = (udp6?.localPort ?: 0).takeIf { ipv6.isNotBlank() } ?: 0
        )
        candidates = result
        emit(sessionId, "P2P_CANDIDATES_COLLECTED", role, installationId, result = "ready",
            extras = JSONObject()
                .put("candidates", result.toJson())
                .put("ipv4Source", if (ipv4.isBlank()) "rejected_or_unavailable" else "external_ip_probe_unmapped_port")
                .put("ipv6Source", if (ipv6.isBlank()) "rejected_or_unavailable" else "global_ipv6_interface_address")
                .put("localIpv4Advertised", false)
                .put("natPortMappingVerified", false))
        return result
    }

    private suspend fun acceptLoop(server: ServerSocket) {
        while (scope.isActive && !server.isClosed) {
            try {
                val client = server.accept()
                scope.launch {
                    client.use { socket ->
                        socket.soTimeout = READ_TIMEOUT_MS
                        val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                        val writer = socket.getOutputStream().bufferedWriter(Charsets.UTF_8)
                        var handled = 0
                        while (handled < PACKET_COUNT + 1 && !socket.isClosed) {
                            val line = reader.readLine() ?: break
                            handled++
                            if (line.length <= MAX_FRAME_CHARS &&
                                (line.startsWith("MC-P2P|") || line.startsWith("MC-P2P-DATA|"))
                            ) {
                                writer.write(line)
                                writer.newLine()
                                writer.flush()
                            }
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
        val buffer = ByteArray(MAX_FRAME_BYTES)
        while (scope.isActive && !server.isClosed) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                server.receive(packet)
                val value = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                if (packet.length <= MAX_FRAME_BYTES &&
                    (value.startsWith("MC-P2P|") || value.startsWith("MC-P2P-DATA|"))
                ) {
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

    suspend fun testPeer(
        sessionId: String,
        peer: Candidates,
        role: String = "initiator",
        installationId: String = ""
    ): List<ProbeResult> = withContext(Dispatchers.IO) {
        val startedAt = System.nanoTime()
        val results = mutableListOf<ProbeResult>()
        val endpoints = buildList {
            if (peer.ipv6.isNotBlank()) {
                if (peer.tcp6 > 0) add(Triple("IPv6/TCP", peer.ipv6, peer.tcp6))
                if (peer.udp6 > 0) add(Triple("IPv6/UDP", peer.ipv6, peer.udp6))
            }
            if (peer.ipv4.isNotBlank()) {
                if (peer.tcp4 > 0) add(Triple("IPv4/TCP", peer.ipv4, peer.tcp4))
                if (peer.udp4 > 0) add(Triple("IPv4/UDP", peer.ipv4, peer.udp4))
            }
        }
        if (endpoints.isEmpty()) {
            emit(sessionId, "P2P_SESSION_FAILED", role, installationId,
                result = "no_candidates", errorReason = "No usable peer endpoints")
            return@withContext results
        }
        for ((method, host, port) in endpoints) {
            results += if (method.endsWith("TCP")) {
                probeTcp(sessionId, role, installationId, method, host, port)
            } else {
                probeUdp(sessionId, role, installationId, method, host, port)
            }
        }
        val successful = results.filter { it.success }
        val durationMs = (System.nanoTime() - startedAt) / 1_000_000L
        emit(sessionId, if (successful.isNotEmpty()) "P2P_SESSION_COMPLETED" else "P2P_SESSION_FAILED",
            role, installationId, durationMs = durationMs,
            result = if (successful.isNotEmpty()) "direct_probe_success" else "no_direct_probe_succeeded",
            extras = JSONObject().put("successfulTransports", successful.size).put("attemptedTransports", results.size))
        results
    }

    private fun probeTcp(
        sessionId: String, role: String, installationId: String,
        method: String, host: String, port: Int
    ): ProbeResult {
        val endpoint = host + ":" + port
        val started = System.nanoTime()
        var localEndpoint: String? = null
        var handshakeStarted = false
        var packetsSent = 0
        var packetsAcked = 0
        var bytesSent = 0
        var bytesAcked = 0
        var transferStarted = started
        emit(sessionId, "P2P_CONNECT_ATTEMPT", role, installationId, method, remoteEndpoint = endpoint, result = "started")
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(InetAddress.getByName(host), port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = READ_TIMEOUT_MS
                localEndpoint = socket.localSocketAddress?.toString()
                emit(sessionId, "P2P_CONNECT_SUCCESS", role, installationId, method, localEndpoint, endpoint,
                    (System.nanoTime() - started) / 1_000_000L, "connected")
                handshakeStarted = true
                val challenge = challenge(sessionId)
                emit(sessionId, "P2P_HANDSHAKE_BEGIN", role, installationId, method, localEndpoint, endpoint, result = "started")
                val handshakeStartedAt = System.nanoTime()
                val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                val writer = socket.getOutputStream().bufferedWriter(Charsets.UTF_8)
                writer.write(challenge); writer.newLine(); writer.flush()
                if (reader.readLine() != challenge) throw IllegalStateException("TCP handshake challenge mismatch")
                val rtt = (System.nanoTime() - handshakeStartedAt) / 1_000_000L
                emit(sessionId, "P2P_HANDSHAKE_SUCCESS", role, installationId, method, localEndpoint, endpoint, rtt, "echo_verified")
                emit(sessionId, "P2P_RTT_MEASURED", role, installationId, method, localEndpoint, endpoint, rtt, "measured")
                transferStarted = System.nanoTime()
                repeat(PACKET_COUNT) { index ->
                    val packetId = index + 1
                    val frame = dataFrame(sessionId, packetId)
                    writer.write(frame); writer.newLine(); writer.flush()
                    packetsSent++; bytesSent += PACKET_BYTES
                    emit(sessionId, "P2P_DATA_SENT", role, installationId, method, localEndpoint, endpoint,
                        result = "sent", extras = JSONObject().put("packetId", packetId).put("bytes", PACKET_BYTES).put("checksum", dataFrame(sessionId, packetId).split("|", limit = 5)[3]))
                    val ack = reader.readLine()
                    if (ack != frame || !validDataFrame(ack, sessionId, packetId)) {
                        throw IllegalStateException("TCP ACK/checksum mismatch packet=" + packetId)
                    }
                    packetsAcked++; bytesAcked += PACKET_BYTES
                    emit(sessionId, "P2P_DATA_RECEIVED", role, installationId, method, localEndpoint, endpoint,
                        result = "ack_verified", extras = JSONObject().put("packetId", packetId).put("bytes", PACKET_BYTES))
                }
            }
            val elapsed = ((System.nanoTime() - transferStarted).coerceAtLeast(1L)) / 1_000_000L
            val speed = bytesAcked * 8.0 / elapsed
            ProbeResult(method, endpoint, packetsAcked == PACKET_COUNT, (System.nanoTime() - started) / 1_000_000L,
                "TCP transfer ACK=" + packetsAcked + "/" + PACKET_COUNT,
                packetsSent, packetsAcked, bytesSent, bytesAcked, speed, loss(packetsSent, packetsAcked))
        } catch (e: Exception) {
            if (handshakeStarted) emit(sessionId, "P2P_HANDSHAKE_FAILED", role, installationId, method,
                localEndpoint, endpoint, (System.nanoTime() - started) / 1_000_000L,
                "failed", e.javaClass.simpleName, e.message)
            else emit(sessionId, "P2P_CONNECT_FAILED", role, installationId, method,
                localEndpoint, endpoint, (System.nanoTime() - started) / 1_000_000L,
                "failed", e.javaClass.simpleName, e.message)
            ProbeResult(method, endpoint, false, null, e.message ?: e.javaClass.simpleName,
                packetsSent, packetsAcked, bytesSent, bytesAcked, null, loss(packetsSent, packetsAcked))
        }
    }

    private fun probeUdp(
        sessionId: String, role: String, installationId: String,
        method: String, host: String, port: Int
    ): ProbeResult {
        val endpoint = host + ":" + port
        val started = System.nanoTime()
        var localEndpoint: String? = null
        var handshakeStarted = false
        var packetsSent = 0
        var packetsAcked = 0
        var bytesSent = 0
        var bytesAcked = 0
        var transferStarted = started
        emit(sessionId, "P2P_CONNECT_ATTEMPT", role, installationId, method, remoteEndpoint = endpoint, result = "started")
        return try {
            DatagramSocket().use { socket ->
                socket.soTimeout = READ_TIMEOUT_MS
                val address = InetAddress.getByName(host)
                socket.connect(address, port)
                localEndpoint = socket.localSocketAddress?.toString()
                handshakeStarted = true
                emit(sessionId, "P2P_HANDSHAKE_BEGIN", role, installationId, method, localEndpoint, endpoint, result = "started")
                val handshakeStartedAt = System.nanoTime()
                val challenge = challenge(sessionId).toByteArray(Charsets.UTF_8)
                socket.send(DatagramPacket(challenge, challenge.size))
                val response = ByteArray(512)
                val packet = DatagramPacket(response, response.size)
                socket.receive(packet)
                val echoed = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                if (echoed != String(challenge, Charsets.UTF_8)) throw IllegalStateException("UDP handshake challenge mismatch")
                emit(sessionId, "P2P_CONNECT_SUCCESS", role, installationId, method, localEndpoint, endpoint,
                    (System.nanoTime() - started) / 1_000_000L, "udp_echo_reached")
                val rtt = (System.nanoTime() - handshakeStartedAt) / 1_000_000L
                emit(sessionId, "P2P_HANDSHAKE_SUCCESS", role, installationId, method, localEndpoint, endpoint, rtt, "echo_verified")
                emit(sessionId, "P2P_RTT_MEASURED", role, installationId, method, localEndpoint, endpoint, rtt, "measured")
                transferStarted = System.nanoTime()
                repeat(PACKET_COUNT) { index ->
                    val packetId = index + 1
                    val frame = dataFrame(sessionId, packetId).toByteArray(Charsets.UTF_8)
                    socket.send(DatagramPacket(frame, frame.size))
                    packetsSent++; bytesSent += PACKET_BYTES
                    emit(sessionId, "P2P_DATA_SENT", role, installationId, method, localEndpoint, endpoint,
                        result = "sent", extras = JSONObject().put("packetId", packetId).put("bytes", PACKET_BYTES).put("checksum", dataFrame(sessionId, packetId).split("|", limit = 5)[3]))
                    val ackBytes = ByteArray(MAX_FRAME_BYTES)
                    val ack = DatagramPacket(ackBytes, ackBytes.size)
                    socket.receive(ack)
                    val ackText = String(ack.data, ack.offset, ack.length, Charsets.UTF_8)
                    if (ackText != String(frame, Charsets.UTF_8) || !validDataFrame(ackText, sessionId, packetId)) {
                        throw IllegalStateException("UDP ACK/checksum mismatch packet=" + packetId)
                    }
                    packetsAcked++; bytesAcked += PACKET_BYTES
                    emit(sessionId, "P2P_DATA_RECEIVED", role, installationId, method, localEndpoint, endpoint,
                        result = "ack_verified", extras = JSONObject().put("packetId", packetId).put("bytes", PACKET_BYTES))
                }
            }
            val elapsed = ((System.nanoTime() - transferStarted).coerceAtLeast(1L)) / 1_000_000L
            val speed = bytesAcked * 8.0 / elapsed
            ProbeResult(method, endpoint, packetsAcked == PACKET_COUNT, (System.nanoTime() - started) / 1_000_000L,
                "UDP transfer ACK=" + packetsAcked + "/" + PACKET_COUNT,
                packetsSent, packetsAcked, bytesSent, bytesAcked, speed, loss(packetsSent, packetsAcked))
        } catch (e: Exception) {
            if (handshakeStarted) emit(sessionId, "P2P_HANDSHAKE_FAILED", role, installationId, method,
                localEndpoint, endpoint, (System.nanoTime() - started) / 1_000_000L,
                "failed", e.javaClass.simpleName, e.message)
            else emit(sessionId, "P2P_CONNECT_FAILED", role, installationId, method,
                localEndpoint, endpoint, (System.nanoTime() - started) / 1_000_000L,
                "failed", e.javaClass.simpleName, e.message)
            ProbeResult(method, endpoint, false, null, e.message ?: e.javaClass.simpleName,
                packetsSent, packetsAcked, bytesSent, bytesAcked, null, loss(packetsSent, packetsAcked))
        }
    }

    private fun challenge(sessionId: String): String = "MC-P2P|" + sessionId + "|" + UUID.randomUUID()

    private fun dataFrame(sessionId: String, packetId: Int): String {
        val payload = ByteArray(PACKET_BYTES) { index -> ((packetId * 31 + index) and 0xff).toByte() }
        val checksum = sha256(payload)
        return "MC-P2P-DATA|" + sessionId + "|" + packetId + "|" + checksum + "|" + Base64.getEncoder().encodeToString(payload)
    }

    private fun validDataFrame(frame: String, sessionId: String, packetId: Int): Boolean = runCatching {
        val parts = frame.split("|", limit = 5)
        if (parts.size != 5 || parts[0] != "MC-P2P-DATA" || parts[1] != sessionId || parts[2].toInt() != packetId) return@runCatching false
        val payload = Base64.getDecoder().decode(parts[4])
        payload.size == PACKET_BYTES && sha256(payload) == parts[3]
    }.getOrDefault(false)

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun loss(sent: Int, acked: Int): Int? = if (sent <= 0) null else (((sent - acked).coerceAtLeast(0)) * 100) / sent

    private fun emit(
        sessionId: String,
        event: String,
        role: String,
        installationId: String,
        transport: String? = null,
        localEndpoint: String? = null,
        remoteEndpoint: String? = null,
        durationMs: Long? = null,
        result: String? = null,
        errorClass: String? = null,
        errorReason: String? = null,
        extras: JSONObject = JSONObject()
    ) {
        val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }
        val now = System.currentTimeMillis()
        val item = JSONObject()
            .put("sessionId", sessionId)
            .put("event", event)
            .put("timestamp", formatter.format(Date(now)))
            .put("timestampMs", now)
            .put("installationId", installationId)
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("build", BuildConfig.VERSION_CODE)
            .put("role", role)
            .put("transport", transport ?: JSONObject.NULL)
            .put("localEndpoint", localEndpoint ?: JSONObject.NULL)
            .put("remoteEndpoint", remoteEndpoint ?: JSONObject.NULL)
            .put("durationMs", durationMs ?: JSONObject.NULL)
            .put("result", result ?: JSONObject.NULL)
            .put("errorClass", errorClass ?: JSONObject.NULL)
            .put("errorReason", errorReason?.take(240) ?: JSONObject.NULL)
        val keys = extras.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            item.put(key, extras.get(key))
        }
        trace("P2P_TRACE " + item)
    }

    fun traceLifecycle(
        sessionId: String,
        event: String,
        role: String,
        installationId: String,
        result: String,
        detail: String? = null
    ) {
        emit(sessionId, event, role, installationId, result = result,
            extras = JSONObject().put("detail", detail ?: JSONObject.NULL))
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

    companion object {
        const val PACKET_COUNT = 10
        const val PACKET_BYTES = 1024
        private const val CONNECT_TIMEOUT_MS = 2500
        private const val READ_TIMEOUT_MS = 5000
        private const val MAX_FRAME_CHARS = 4096
        private const val MAX_FRAME_BYTES = 2048
    }
}
