package ru.mailchat.app

import android.net.Network
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import org.json.JSONArray
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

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

    /** Local interface address allowed for binding; it is not automatically public. */
    fun localIpv4(value: String): String {
        val parts = value.trim().split('.')
        if (parts.size != 4) return ""
        val octets = parts.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return "" }
        val a = octets[0]; val b = octets[1]; val c = octets[2]; val d = octets[3]
        if (a == 0 || a == 127 || (a == 169 && b == 254) || a >= 224 ||
            (a == 255 && b == 255 && c == 255 && d == 255)) return ""
        return octets.joinToString(".")
    }

    /** A public HTTPS IP lookup alone cannot validate a TCP listener port. */
    fun directTcpIpv4(localAddress: String, observedPublicAddress: String): String {
        val local = publicIpv4(localAddress)
        val observed = publicIpv4(observedPublicAddress)
        return if (local.isNotBlank() && local == observed) local else ""
    }
}

/**
 * Deterministic timing and mapping checks for the symmetric UDP punch sequence.
 * The actual socket I/O remains inside McP2PDiagnostics.
 */
internal object McP2PUdpPunchPolicy {
    // Gmail report delivery can be delayed; keep both peers sending long enough to overlap.
    const val PUNCH_WINDOW_MS = 15_000L
    const val RETRY_INTERVAL_MS = 200L
    const val DATA_ACK_TIMEOUT_MS = 2_500L
    const val STUN_KEEPALIVE_INTERVAL_MS = 15_000L
    const val STUN_KEEPALIVE_TIMEOUT_MS = 2_500L

    fun shouldRetry(waitingCompleted: Boolean, elapsedMs: Long, windowMs: Long): Boolean =
        !waitingCompleted && elapsedMs < windowMs

    fun mappingUnchanged(initial: McStunBinding.Mapping?, current: McStunBinding.Mapping?): Boolean =
        initial != null && current != null && initial == current
}

internal object McP2PChannelReliabilityPolicy {
    const val MAX_CONSECUTIVE_DATA_FAILURES = 3

    fun shouldRetainAfterFailure(kind: String, consecutiveFailures: Int): Boolean =
        kind == "heartbeat" || consecutiveFailures < MAX_CONSECUTIVE_DATA_FAILURES
}

internal object McP2PListenerLifecyclePolicy {
    fun shouldReuseExistingListener(hasCandidates: Boolean, boundNetworkLost: Boolean): Boolean =
        hasCandidates && !boundNetworkLost

    fun matchesBoundNetwork(boundNetworkHandle: Long?, lostNetworkHandle: Long?): Boolean =
        boundNetworkHandle != null && lostNetworkHandle != null && boundNetworkHandle == lostNetworkHandle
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
        val udp6: Int,
        /** Active-network IPv4 host candidate; separate from STUN/public mapping. */
        val hostIpv4: String = "",
        val hostUdp4: Int = 0
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("ipv4", ipv4).put("ipv6", ipv6)
            .put("tcp4", tcp4).put("udp4", udp4)
            .put("tcp6", tcp6).put("udp6", udp6)
            .put("hostIpv4", hostIpv4).put("hostUdp4", hostUdp4)

        companion object {
            fun fromJson(json: JSONObject) = Candidates(
                json.optString("ipv4").take(64),
                json.optString("ipv6").take(128),
                json.optInt("tcp4", 0).coerceIn(0, 65535),
                json.optInt("udp4", 0).coerceIn(0, 65535),
                json.optInt("tcp6", 0).coerceIn(0, 65535),
                json.optInt("udp6", 0).coerceIn(0, 65535),
                McP2PCandidateAddressPolicy.localIpv4(json.optString("hostIpv4").take(64)),
                json.optInt("hostUdp4", 0).coerceIn(0, 65535)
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
        val packetLossPercent: Int?,
        /** Actual source endpoint observed in the successful UDP echo; may differ from the advertised candidate behind NAT. */
        val peerObservedEndpoint: InetSocketAddress? = null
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
    private data class StunWaiter(
        val transactionId: ByteArray,
        val target: InetSocketAddress,
        val completion: CompletableDeferred<McStunBinding.Mapping?>
    )
    private data class UdpExchangeResult(
        val peerSource: SocketAddress?,
        val sendAttempts: Int,
        val durationMs: Long,
        val firstSendDelayMs: Long?
    )

    private val listenerJobs = CopyOnWriteArrayList<Job>()
    private val listenerMutex = Mutex()
    private val udpWaiters = ConcurrentHashMap<String, CompletableDeferred<SocketAddress>>()
    private val candidateSignalHandlers = ConcurrentHashMap<String, suspend (String, InetSocketAddress) -> Unit>()
    private val peerProbeHandlers = ConcurrentHashMap<String, suspend (InetSocketAddress) -> Unit>()
    private val stunWaiters = ConcurrentHashMap<String, StunWaiter>()
    private data class PendingDataAck(
        val sessionId: String,
        val completion: CompletableDeferred<Boolean>
    )
    private data class DirectDataChannel(
        val sessionId: String,
        val ownEmail: String,
        val peerEmail: String,
        val chatId: String,
        val peerPublicKey: String,
        @Volatile var peerEndpoint: InetSocketAddress,
        val backupPeerEndpoints: CopyOnWriteArrayList<InetSocketAddress> = CopyOnWriteArrayList(),
        val identity: java.security.KeyPair,
        val onVerifiedFrame: suspend (McP2PFrameCodec.VerifiedFrame) -> Boolean,
        val sequence: AtomicLong = AtomicLong(0L),
        @Volatile var authenticated: Boolean = false,
        @Volatile var keepAliveJob: Job? = null,
        @Volatile var standbyProbeJob: Job? = null,
        @Volatile var lastKeepAliveAckAtMs: Long = 0L,
        val consecutiveDataFailures: AtomicInteger = AtomicInteger(0),
        val pendingStandbyEndpoints: CopyOnWriteArrayList<InetSocketAddress> = CopyOnWriteArrayList()
    )
    internal data class DirectSessionInfo(
        val sessionId: String,
        val peerNodeId: String,
        val peerEmail: String,
        val peerEndpoint: InetSocketAddress
    )
    private val directDataChannels = ConcurrentHashMap<String, DirectDataChannel>()
    private val pendingDataAcks = ConcurrentHashMap<String, PendingDataAck>()
    private val utFrameHandlers = ConcurrentHashMap<String, suspend (String, String, ByteArray) -> Boolean>()
    private val dataFrameMagic = byteArrayOf(0x4d, 0x43, 0x46, 0x31) // MCF1
    private val fragmentReassembler = McP2PUdpReassembler()

    @Volatile private var candidates: Candidates? = null
    @Volatile private var candidateFingerprint: String? = null
    @Volatile private var activeNetwork: Network? = null
    @Volatile private var listenerBuildNetwork: Network? = null
    private val listenerStateLock = Any()
    @Volatile private var networkInvalidationInProgress = false
    private val listenerGeneration = AtomicLong(0L)
    private val invalidatedNetworkHandles = ConcurrentHashMap.newKeySet<Long>()
    @Volatile private var lastLocalSocketReport: String = "P2P listener не запущен"

    fun localSocketReport(): String = lastLocalSocketReport

    /**
     * Enables signed application frames on the already-bound diagnostic UDP listener.
     * The peer key must come from the authenticated MC identity/signalling path;
     * this method intentionally does not learn or trust keys from UDP packets.
     */
    internal fun configureDirectDataChannel(
        sessionId: String,
        ownEmail: String,
        peerEmail: String,
        chatId: String,
        peerPublicKey: String,
        peerEndpoint: InetSocketAddress,
        identity: java.security.KeyPair,
        backupPeerEndpoints: List<InetSocketAddress> = emptyList(),
        onVerifiedFrame: suspend (McP2PFrameCodec.VerifiedFrame) -> Boolean
    ) {
        require(sessionId.length in 16..64)
        require(peerEndpoint.port in 1..65535 && !peerEndpoint.isUnresolved && !peerEndpoint.address.isAnyLocalAddress)
        require(peerPublicKey.isNotBlank())
        directDataChannels[sessionId] = DirectDataChannel(
            sessionId, ownEmail.trim().lowercase(Locale.ROOT),
            peerEmail.trim().lowercase(Locale.ROOT), chatId.trim().lowercase(Locale.ROOT),
            peerPublicKey, peerEndpoint,
            CopyOnWriteArrayList(backupPeerEndpoints.filterNot { it == peerEndpoint }),
            identity, onVerifiedFrame
        )
        trace("P2P_DATA_CHANNEL_CONFIGURED session=$sessionId peer=$peerEmail endpoint=$peerEndpoint")
    }

    internal fun hasDirectDataChannel(sessionId: String): Boolean =
        directDataChannels[sessionId]?.authenticated == true

    internal fun authenticatedDirectSessions(): List<DirectSessionInfo> =
        directDataChannels.values.filter { it.authenticated }.map { channel ->
            DirectSessionInfo(
                channel.sessionId,
                McUtNodeIdentity.fromPublicKey(channel.peerPublicKey),
                channel.peerEmail,
                channel.peerEndpoint
            )
        }

    internal fun registerUtFrameHandler(
        sessionId: String,
        handler: suspend (kind: String, messageId: String, payload: ByteArray) -> Boolean
    ): Boolean {
        if (directDataChannels[sessionId]?.authenticated != true) return false
        utFrameHandlers[sessionId] = handler
        return true
    }

    internal fun unregisterUtFrameHandler(sessionId: String) {
        utFrameHandlers.remove(sessionId)
    }

    /** Registers the authenticated, session-scoped handler for signed UDP candidate updates. */
    internal fun registerCandidateSignalHandler(
        sessionId: String,
        handler: suspend (wire: String, source: InetSocketAddress) -> Unit
    ) {
        require(sessionId.isNotBlank())
        candidateSignalHandlers[sessionId] = handler
    }

    internal fun unregisterCandidateSignalHandler(sessionId: String) {
        candidateSignalHandlers.remove(sessionId)
    }

    /** Called when the peer's session-scoped UDP punch reaches this listener. */
    internal fun registerPeerProbeHandler(
        sessionId: String,
        handler: suspend (source: InetSocketAddress) -> Unit
    ) {
        require(sessionId.isNotBlank())
        peerProbeHandlers[sessionId] = handler
    }

    internal fun unregisterPeerProbeHandler(sessionId: String) {
        peerProbeHandlers.remove(sessionId)
    }

    internal fun markDirectDataChannelAuthenticated(sessionId: String): Boolean {
        val channel = directDataChannels[sessionId] ?: return false
        channel.authenticated = true
        channel.lastKeepAliveAckAtMs = System.currentTimeMillis()
        channel.keepAliveJob?.cancel()
        channel.keepAliveJob = scope.launch(Dispatchers.IO) {
            var missed = 0
            var standbyProbeCounter = 0
            trace("P2P_PEER_KEEPALIVE_STARTED session=$sessionId peer=${channel.peerEmail} intervalMs=$PEER_KEEPALIVE_INTERVAL_MS")
            while (isActive && directDataChannels[sessionId] === channel && channel.authenticated) {
                delay(PEER_KEEPALIVE_INTERVAL_MS)
                if (!isActive || directDataChannels[sessionId] !== channel || !channel.authenticated) break
                val startedNs = System.nanoTime()
                val sentAtMs = System.currentTimeMillis()
                val payload = JSONObject().put("sessionId", sessionId).put("sentAtMs", sentAtMs)
                    .toString().toByteArray(Charsets.UTF_8)
                val messageId = "hb-" + UUID.randomUUID().toString()
                val acknowledged = runCatching {
                    sendDirectDataFrame(sessionId, "heartbeat", messageId, payload)
                }.getOrElse { error ->
                    trace("P2P_PEER_KEEPALIVE_ERROR session=$sessionId reason=${error.javaClass.simpleName} detail=${error.message?.take(160) ?: "none"}")
                    false
                }
                val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
                if (acknowledged) {
                    missed = 0
                    channel.lastKeepAliveAckAtMs = System.currentTimeMillis()
                    trace("P2P_PEER_KEEPALIVE_ACK session=$sessionId rttMs=$elapsedMs lastAckAtMs=${channel.lastKeepAliveAckAtMs}")
                    standbyProbeCounter++
                    if (standbyProbeCounter % 3 == 0 && channel.standbyProbeJob?.isActive != true) {
                        channel.standbyProbeJob = scope.launch(Dispatchers.IO) {
                            probeStandbyPaths(channel)
                        }
                    }
                } else {
                    missed++
                    trace("P2P_PEER_KEEPALIVE_MISSED session=$sessionId consecutiveMisses=$missed elapsedMs=$elapsedMs lastAckAtMs=${channel.lastKeepAliveAckAtMs}")
                    if (missed == PEER_KEEPALIVE_MISSES_BEFORE_DEGRADED) {
                        trace("P2P_PEER_KEEPALIVE_DEGRADED session=$sessionId action=retain_authenticated_session_and_probe_standby")
                        if (channel.standbyProbeJob?.isActive != true) {
                            channel.standbyProbeJob = scope.launch(Dispatchers.IO) { probeStandbyPaths(channel) }
                        }
                    }
                }
            }
            trace("P2P_PEER_KEEPALIVE_STOPPED session=$sessionId")
        }
        trace("P2P_DATA_CHANNEL_AUTHENTICATED session=$sessionId peer=${channel.peerEmail}")
        return true
    }

    internal fun clearDirectDataChannel(sessionId: String): Boolean {
        val current = directDataChannels.remove(sessionId)
        if (current == null) {
            if (directDataChannels.isEmpty()) closeListeners()
            return false
        }
        current.keepAliveJob?.cancel()
        current.standbyProbeJob?.cancel()
        utFrameHandlers.remove(sessionId)
        candidateSignalHandlers.remove(sessionId)
        peerProbeHandlers.remove(sessionId)
        pendingDataAcks.entries.filter { it.value.sessionId == sessionId }.forEach { (id, pending) ->
            pending.completion.complete(false)
            pendingDataAcks.remove(id, pending)
        }
        trace("P2P_DATA_CHANNEL_CLOSED session=$sessionId")
        if (directDataChannels.isEmpty()) closeListeners()
        return true
    }

    /** Sends one signed frame over the same bound UDP socket used for direct reachability. */
    /**
     * Sends one signed application frame and waits for its signed, session-bound ACK.
     * Retries reuse the stable messageId so the receiver can safely deduplicate them.
     */
    internal suspend fun sendDirectDataFrame(
        kind: String,
        messageId: String,
        payload: ByteArray
    ): Boolean {
        val sessionId = directDataChannels.values.singleOrNull()?.sessionId ?: return false
        return sendDirectDataFrame(sessionId, kind, messageId, payload)
    }

    internal suspend fun sendDirectDataFrame(
        sessionId: String,
        kind: String,
        messageId: String,
        payload: ByteArray
    ): Boolean = withContext(Dispatchers.IO) {
        val channel = directDataChannels[sessionId] ?: return@withContext false
        if (kind == "ack") return@withContext false
        val handshakeKind = kind == "handshake_offer" || kind == "handshake_response"
        if ((!handshakeKind && !channel.authenticated) ||
            (kind == "handshake_offer" && channel.authenticated)
        ) {
            trace("P2P_DATA_SEND_REJECTED reason=frame_kind_not_allowed_for_auth_state kind=$kind authenticated=${channel.authenticated}")
            return@withContext false
        }
        val waiter = PendingDataAck(channel.sessionId, CompletableDeferred())
        val pendingKey = channel.sessionId + ":" + messageId
        if (pendingDataAcks.putIfAbsent(pendingKey, waiter) != null) {
            trace("P2P_DATA_SEND_REJECTED reason=duplicate_pending_ack messageId=$messageId")
            return@withContext false
        }
        try {
            val frame = McP2PFrameCodec.Frame(
                kind = kind,
                sessionId = channel.sessionId,
                messageId = messageId,
                chatId = channel.chatId,
                sender = channel.ownEmail,
                recipient = channel.peerEmail,
                sequence = channel.sequence.incrementAndGet(),
                timestampMs = System.currentTimeMillis(),
                payload = payload
            )
            val encoded = McP2PFrameCodec.encode(frame, channel.identity)
            val packetBytes = dataFrameMagic + encoded
            require(packetBytes.size <= MAX_FRAME_BYTES) { "P2P UDP frame exceeds maximum frame size" }
            val datagrams = McP2PUdpFragmentCodec.fragment(packetBytes)
            // A heartbeat is a liveness hint, not proof that the authenticated session is dead.
            // Retry it once before recording a miss; transient UDP loss must not tear down the channel.
            val maxAttempts = if (kind == "heartbeat") 2 else DIRECT_DATA_RETRY_ATTEMPTS
            for (attempt in 1..maxAttempts) {
                val endpoints = buildList {
                    add(channel.peerEndpoint)
                    addAll(channel.backupPeerEndpoints.filterNot { it == channel.peerEndpoint })
                    addAll(channel.pendingStandbyEndpoints.filterNot { it == channel.peerEndpoint })
                }
                for (endpoint in endpoints) {
                    if (directDataChannels[channel.sessionId] !== channel) return@withContext false
                    var socket = udpSocketFor(endpoint.address)
                    if (socket == null) {
                        delay(100L)
                        socket = udpSocketFor(endpoint.address)
                    }
                    if (socket == null) continue
                    var allFragmentsSent = true
                    for ((index, datagram) in datagrams.withIndex()) {
                        try {
                            socket.send(DatagramPacket(datagram, datagram.size, endpoint))
                        } catch (sendError: Exception) {
                            allFragmentsSent = false
                            trace("P2P_DATA_FRAGMENT_SEND_FAILED messageId=$messageId fragment=${index + 1}/${datagrams.size} endpoint=$endpoint reason=${sendError.javaClass.simpleName} detail=${sendError.message?.take(160)}")
                            break
                        }
                    }
                    if (!allFragmentsSent) continue
                    trace("P2P_DATA_FRAME_SENT kind=$kind messageId=$messageId attempt=$attempt bytes=${packetBytes.size} fragments=${datagrams.size} maxDatagramBytes=${McP2PUdpFragmentCodec.MAX_DATAGRAM_BYTES} endpoint=$endpoint")
                    val acknowledged = withTimeoutOrNull(McP2PUdpPunchPolicy.DATA_ACK_TIMEOUT_MS) {
                        waiter.completion.await()
                    } == true
                    if (acknowledged) {
                        channel.consecutiveDataFailures.set(0)
                        // The receive path promotes the endpoint that actually returned
                        // the signed ACK; do not promote the endpoint we merely tried.
                        trace("P2P_DATA_FRAME_ACKED messageId=$messageId attempt=$attempt active=${channel.peerEndpoint}")
                        return@withContext true
                    }
                    trace("P2P_DATA_FRAME_ACK_TIMEOUT messageId=$messageId attempt=$attempt endpoint=$endpoint")
                }
            }
            if (kind == "heartbeat") {
                trace("P2P_PEER_KEEPALIVE_MISSED session=${channel.sessionId} action=retain_authenticated_session")
            } else {
                val failures = channel.consecutiveDataFailures.incrementAndGet()
                if (McP2PChannelReliabilityPolicy.shouldRetainAfterFailure(kind, failures)) {
                    trace("P2P_DATA_FRAME_FAILED_RETAIN_CHANNEL session=${channel.sessionId} messageId=$messageId consecutiveFailures=$failures")
                } else if (directDataChannels.remove(channel.sessionId, channel)) {
                    channel.authenticated = false
                    channel.keepAliveJob?.cancel()
                    channel.standbyProbeJob?.cancel()
                    utFrameHandlers.remove(channel.sessionId)
                    trace("P2P_DATA_CHANNEL_LOST session=${channel.sessionId} reason=consecutive_data_failures count=$failures")
                    if (directDataChannels.isEmpty()) closeListeners()
                }
            }
            false
        } finally {
            pendingDataAcks.remove(pendingKey, waiter)
        }
    }

    private suspend fun probeStandbyPaths(channel: DirectDataChannel) {
        val verified = channel.backupPeerEndpoints.toList()
        val pending = channel.pendingStandbyEndpoints.toList()
        val candidates = (pending + verified).distinct()
        if (candidates.isEmpty() || directDataChannels[channel.sessionId] !== channel) return
        candidates.forEach { endpoint ->
            if (directDataChannels[channel.sessionId] !== channel) return
            val method = if (endpoint.address is Inet6Address) "IPv6/UDP" else "IPv4/UDP"
            val result = probeUdp(
                channel.sessionId, "standby", "runtime", method,
                endpoint.address.hostAddress.orEmpty(), endpoint.port
            )
            if (result.success) {
                // An echo only proves reachability. Keep this candidate pending until
                // a signed application data frame and matching signed ACK use this path.
                trace("P2P_STANDBY_PATH_ECHO_REACHABLE session=${channel.sessionId} endpoint=$endpoint awaitingSignedAck=true")
            }
            trace(
                "P2P_STANDBY_PATH_PROBE session=${channel.sessionId} endpoint=$endpoint " +
                    "success=${result.success} rttMs=${result.rttMs ?: -1} reason=${result.reason}"
            )
        }
    }

    /** Refreshes the peer's advertised UDP standby candidates without replacing the live session. */
    internal fun updateDirectDataChannelBackups(
        sessionId: String,
        endpoints: List<InetSocketAddress>
    ) {
        val channel = directDataChannels[sessionId] ?: return
        val advertised = endpoints.filterNot { it == channel.peerEndpoint }.distinct()
        val verifiedToKeep = channel.backupPeerEndpoints.filter { it in advertised }
        val pendingToKeep = channel.pendingStandbyEndpoints.filter { it in advertised }
        channel.backupPeerEndpoints.retainAll(verifiedToKeep.toSet())
        channel.pendingStandbyEndpoints.retainAll(pendingToKeep.toSet())
        advertised.filterNot { it in verifiedToKeep || it in pendingToKeep }.forEach {
            channel.pendingStandbyEndpoints.addIfAbsent(it)
        }
        trace("P2P_STANDBY_PATHS_UPDATED session=$sessionId primary=${channel.peerEndpoint} verified=${channel.backupPeerEndpoints.size} pending=${channel.pendingStandbyEndpoints.size}")
        if (channel.pendingStandbyEndpoints.isNotEmpty() && channel.standbyProbeJob?.isActive != true) {
            channel.standbyProbeJob = scope.launch(Dispatchers.IO) { probeStandbyPaths(channel) }
        }
    }

    private fun promoteBackupEndpoint(channel: DirectDataChannel, endpoint: InetSocketAddress) {
        if (endpoint == channel.peerEndpoint) return
        val previous = channel.peerEndpoint
        channel.pendingStandbyEndpoints.remove(endpoint)
        channel.backupPeerEndpoints.remove(endpoint)
        channel.backupPeerEndpoints.add(previous)
        channel.peerEndpoint = endpoint
        trace("P2P_BACKUP_PATH_PROMOTED session=${channel.sessionId} previous=$previous active=$endpoint remaining=${channel.backupPeerEndpoints.size}")
    }

    private fun handleDirectDataPacket(server: DatagramSocket, packet: DatagramPacket) {
        val source = packet.socketAddress as? InetSocketAddress ?: return
        val datagram = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
        val packetBytes = when {
            datagram.size > dataFrameMagic.size &&
                datagram.copyOfRange(0, dataFrameMagic.size).contentEquals(dataFrameMagic) -> datagram
            McP2PUdpFragmentCodec.hasMagic(datagram) -> {
                val fragment = McP2PUdpFragmentCodec.parse(datagram) ?: run {
                    trace("P2P_DATA_FRAGMENT_REJECTED reason=invalid_header source=$source")
                    return
                }
                val assembled = fragmentReassembler.accept(source.toString(), fragment) ?: return
                trace("P2P_DATA_FRAME_REASSEMBLED token=${fragment.token} fragments=${fragment.count} bytes=${assembled.size} source=$source")
                assembled
            }
            else -> return
        }
        if (packetBytes.size <= dataFrameMagic.size ||
            !packetBytes.copyOfRange(0, dataFrameMagic.size).contentEquals(dataFrameMagic)
        ) return
        val payload = packetBytes.copyOfRange(dataFrameMagic.size, packetBytes.size)
        val sessionId = runCatching { JSONObject(String(payload, Charsets.UTF_8)).optString("sessionId") }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: return
        val channel = directDataChannels[sessionId] ?: return
        val knownEndpoint = (listOf(channel.peerEndpoint) + channel.backupPeerEndpoints + channel.pendingStandbyEndpoints).any {
            it.address == source.address && it.port == source.port
        }
        if (!knownEndpoint) {
            trace("P2P_DATA_FRAME_REJECTED reason=unexpected_endpoint source=$source")
            return
        }
        val receivedBytes = packetBytes.size
        scope.launch {
            try {
                val verified = McP2PFrameCodec.verify(
                    payload, channel.sessionId, channel.peerEmail, channel.ownEmail, channel.peerPublicKey
                )
                val frame = verified.frame
                if (frame.chatId != channel.chatId) {
                    trace("P2P_DATA_FRAME_REJECTED reason=chat_mismatch messageId=${frame.messageId}")
                    return@launch
                }
                if (frame.kind == "ack") {
                    val acknowledgedId = String(frame.payload, Charsets.UTF_8)
                    if (acknowledgedId != frame.messageId) {
                        trace("P2P_DATA_ACK_REJECTED reason=message_id_mismatch messageId=${frame.messageId}")
                        return@launch
                    }
                    val pending = pendingDataAcks[channel.sessionId + ":" + frame.messageId]
                    val completed = pending?.takeIf { it.sessionId == channel.sessionId }
                        ?.completion?.complete(true) ?: false
                    if (completed) promoteBackupEndpoint(channel, source)
                    trace("P2P_DATA_ACK_RECEIVED messageId=${frame.messageId} matched=$completed source=$source")
                    return@launch
                }
                val handshakeKind = frame.kind == "handshake_offer" || frame.kind == "handshake_response"
                if (!handshakeKind && !channel.authenticated) {
                    trace("P2P_DATA_FRAME_REJECTED reason=application_frame_before_auth kind=${frame.kind} session=${channel.sessionId}")
                    return@launch
                }
                val accepted = if (frame.kind == "heartbeat") {
                    require(channel.authenticated) { "Heartbeat before authenticated data channel" }
                    val heartbeat = JSONObject(String(frame.payload, Charsets.UTF_8))
                    require(heartbeat.optString("sessionId") == channel.sessionId)
                    trace("P2P_PEER_KEEPALIVE_RECEIVED session=${channel.sessionId} sentAtMs=${heartbeat.optLong("sentAtMs", 0L)} source=$source")
                    true
                } else {
                    when (frame.kind) {
                        "ut_frame", "ut_receipt" -> utFrameHandlers[channel.sessionId]
                            ?.invoke(frame.kind, frame.messageId, frame.payload) ?: false
                        else -> channel.onVerifiedFrame(verified)
                    }
                }
                if (accepted) promoteBackupEndpoint(channel, source)
                trace("P2P_DATA_FRAME_RECEIVED kind=${frame.kind} messageId=${frame.messageId} accepted=$accepted bytes=$receivedBytes source=$source")
                // This is a link-level ACK after the adapter accepted the event.
                // PEER_UT_RECEIVED is sent separately by UtRuntime only after durable Inbox commit.
                if (accepted && frame.kind != "ack" && directDataChannels[channel.sessionId] === channel) {
                    val ack = McP2PFrameCodec.Frame(
                        kind = "ack", sessionId = channel.sessionId,
                        messageId = frame.messageId, chatId = channel.chatId,
                        sender = channel.ownEmail, recipient = channel.peerEmail,
                        sequence = channel.sequence.incrementAndGet(),
                        timestampMs = System.currentTimeMillis(),
                        payload = frame.messageId.toByteArray(Charsets.UTF_8)
                    )
                    val encoded = McP2PFrameCodec.encode(ack, channel.identity)
                    val bytes = dataFrameMagic + encoded
                    if (!server.isClosed) {
                        server.send(DatagramPacket(bytes, bytes.size, source))
                        trace("P2P_DATA_ACK_SENT messageId=${frame.messageId} endpoint=$source")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                trace("P2P_DATA_FRAME_REJECTED reason=${e.javaClass.simpleName} detail=${e.message?.take(240) ?: "no_message"}")
            }
        }
    }


    /**
     * Opens listeners on the active Android network and gathers STUN mappings
     * on the exact UDP/IPv4 listener socket that will subsequently serve P2P.
     */
    internal suspend fun startListeners(
        snapshot: McNetworkSnapshot,
        sessionId: String = "",
        role: String = "unknown",
        installationId: String = "",
        onListenersReady: (() -> Unit)? = null,
        stunEndpoints: List<McStunBinding.Endpoint> = McStunBinding.DEFAULT_ENDPOINTS
    ): Candidates {
        listenerMutex.lock()
        val requestedNetwork = snapshot.androidNetwork
        val generation = listenerGeneration.get()
        try {
            synchronized(listenerStateLock) {
                if (networkInvalidationInProgress || listenerGeneration.get() != generation) {
                    throw java.net.SocketException("P2P network invalidation in progress")
                }
                if (requestedNetwork != null && invalidatedNetworkHandles.contains(requestedNetwork.networkHandle)) {
                    throw java.net.SocketException("P2P network_lost: snapshot refers to an invalidated Android Network")
                }
            }
            return withContext(Dispatchers.IO) {
                val fingerprint = listOf(
                    requestedNetwork?.networkHandle ?: -1L,
                    snapshot.interfaceName, snapshot.localIpv4, snapshot.localIpv6,
                    snapshot.publicIpv4
                ).joinToString("|")
                if (requestedNetwork != null && invalidatedNetworkHandles.contains(requestedNetwork.networkHandle)) {
                    throw java.net.SocketException("P2P network_lost: snapshot refers to an invalidated Android Network")
                }
                val existing = candidates
                if (McP2PListenerLifecyclePolicy.shouldReuseExistingListener(
                        hasCandidates = existing != null,
                        boundNetworkLost = activeNetwork == null
                    )
                ) {
                    if (candidateFingerprint != fingerprint) {
                        emit(sessionId, "P2P_DEFAULT_NETWORK_CHANGED_LISTENER_RETAINED", role, installationId,
                            result = "bound_network_still_active",
                            extras = JSONObject().put("boundNetworkHandle", activeNetwork?.networkHandle ?: -1L)
                                .put("requestedNetworkHandle", requestedNetwork?.networkHandle ?: -1L)
                                .put("listenerFingerprint", candidateFingerprint ?: "unknown")
                                .put("requestedFingerprint", fingerprint))
                    }
                    emit(sessionId, "P2P_CANDIDATES_COLLECTED", role, installationId, result = "reused",
                        extras = JSONObject().put("candidates", existing!!.toJson()))
                    onListenersReady?.invoke()
                    return@withContext existing
                }
                synchronized(listenerStateLock) {
                    if (networkInvalidationInProgress || listenerGeneration.get() != generation ||
                        (requestedNetwork != null && invalidatedNetworkHandles.contains(requestedNetwork.networkHandle))
                    ) throw java.net.SocketException("P2P network_lost before listener creation")
                    listenerBuildNetwork = requestedNetwork
                }
                if (directDataChannels.isEmpty()) closeListeners()
                synchronized(listenerStateLock) {
                    if (networkInvalidationInProgress || listenerGeneration.get() != generation ||
                        (requestedNetwork != null && invalidatedNetworkHandles.contains(requestedNetwork.networkHandle))
                    ) throw java.net.SocketException("P2P network_lost: listener generation changed before bind")
                    activeNetwork = requestedNetwork
                    candidateFingerprint = fingerprint
                }
                ensureListenerGeneration(generation, requestedNetwork)

                val local4 = McP2PCandidateAddressPolicy.localIpv4(snapshot.localIpv4)
                val direct4 = McP2PCandidateAddressPolicy.directTcpIpv4(local4, snapshot.publicIpv4)
                val local6 = McP2PCandidateAddressPolicy.publicIpv6(snapshot.localIpv6)

                // IPv4 TCP is advertised only when the active interface itself owns
                // the observed public address. An HTTPS IP lookup cannot prove a port mapping.
                val tcp4 = if (direct4.isNotBlank()) runCatching {
                    ServerSocket(0, 8, InetAddress.getByName(direct4)).also { it.soTimeout = 1000 }
                }.getOrNull() else null
                // This UDP socket remains open after STUN. Its mapped port is the P2P port.
                val udp4 = if (local4.isNotBlank()) createUdpListener(local4, activeNetwork) else null
                // Global IPv6 addresses are taken only from the active Network's LinkProperties.
                val tcp6 = if (local6.isNotBlank()) runCatching {
                    ServerSocket(0, 8, InetAddress.getByName(local6)).also { it.soTimeout = 1000 }
                }.getOrNull() else null
                val udp6 = if (local6.isNotBlank()) createUdpListener(local6, activeNetwork) else null

                // Register sockets before the first suspend point so network loss can close all of them.
                tcp4?.let { tcpServers += it }
                tcp6?.let { tcpServers += it }
                udp4?.let { it.soTimeout = 1000; udpServers += it; listenerJobs += scope.launch { udpLoop(it) } }
                udp6?.let { it.soTimeout = 1000; udpServers += it; listenerJobs += scope.launch { udpLoop(it) } }
                ensureListenerGeneration(generation, requestedNetwork)
                onListenersReady?.invoke()

                // STUN responses and peer punch packets are demultiplexed by udpLoop.
                val stun4 = udp4?.let { probeStunOnListener(it, requestedNetwork, 4, stunEndpoints) }.orEmpty()
                ensureListenerGeneration(generation, requestedNetwork)
                val mapped4 = stun4.firstNotNullOfOrNull { probe ->
                    val mapping = probe.mapping ?: return@firstNotNullOfOrNull null
                    val publicAddress = McP2PCandidateAddressPolicy.publicIpv4(mapping.address)
                    if (publicAddress.isBlank() || mapping.port !in 1..65535) null
                    else McStunBinding.Mapping(publicAddress, mapping.port)
                }

                val candidateIpv4 = mapped4?.address ?: direct4
                val tcp4Port = if (candidateIpv4.isNotBlank() && candidateIpv4 == direct4) tcp4?.localPort ?: 0 else 0
                val udp4Port = when {
                    mapped4 != null && mapped4.address == candidateIpv4 -> mapped4.port
                    candidateIpv4.isNotBlank() && candidateIpv4 == direct4 -> udp4?.localPort ?: 0
                    else -> 0
                }
                val candidateIpv6 = if (udp6 != null || tcp6 != null) local6 else ""
                val result = Candidates(
                    ipv4 = candidateIpv4,
                    ipv6 = candidateIpv6,
                    tcp4 = tcp4Port,
                    udp4 = udp4Port,
                    tcp6 = tcp6?.localPort ?: 0,
                    udp6 = udp6?.localPort ?: 0,
                    hostIpv4 = local4.takeIf { udp4 != null }.orEmpty(),
                    hostUdp4 = udp4?.localPort ?: 0
                )

                ensureListenerGeneration(generation, requestedNetwork)
                tcp4?.let { listenerJobs += scope.launch { acceptLoop(it) } }
                tcp6?.let { listenerJobs += scope.launch { acceptLoop(it) } }
                val keepAliveProbe = stun4.firstOrNull {
                    it.mapping != null && it.serverAddress.isNotBlank()
                }
                if (udp4 != null && keepAliveProbe != null) {
                    val keepAliveTarget = runCatching {
                        InetSocketAddress(InetAddress.getByName(keepAliveProbe.serverAddress), keepAliveProbe.endpoint.port)
                    }.getOrNull()
                    if (keepAliveTarget != null) {
                        listenerJobs += scope.launch {
                            stunKeepAliveLoop(udp4, keepAliveTarget, mapped4, sessionId, role, installationId)
                        }
                    }
                }

                val successfulMappings = stun4.mapNotNull { it.mapping }
                val mappingConsistency = when {
                    successfulMappings.isEmpty() -> "unavailable"
                    successfulMappings.size == 1 -> "single_server"
                    successfulMappings.map { it.address to it.port }.distinct().size == 1 -> "consistent"
                    else -> "destination_dependent"
                }
                val stunJson = JSONArray()
                stun4.forEach { probe ->
                    stunJson.put(JSONObject()
                        .put("endpoint", probe.endpoint.toString())
                        .put("serverAddress", probe.serverAddress)
                        .put("status", probe.status)
                        .put("mappedAddress", probe.mapping?.address ?: JSONObject.NULL)
                        .put("mappedPort", probe.mapping?.port ?: JSONObject.NULL)
                        .put("elapsedMs", probe.elapsedMs)
                        .put("reason", probe.reason))
                }

                val p2pStunReport = stun4.joinToString("; ") { probe ->
                    probe.endpoint.toString() + " [" + probe.status + "]" +
                        (probe.mapping?.let { " mapped=" + it } ?: "") +
                        (probe.serverAddress.takeIf { it.isNotBlank() }?.let { " server=" + it } ?: "") +
                        (probe.reason.takeIf { it.isNotBlank() }?.let { " reason=" + it } ?: "")
                }.ifBlank { "STUN P2P listener не выполнялся" }
                lastLocalSocketReport = listOf(
                    "MC — Локальные P2P listener-сокеты",
                    "IPv4/UDP: local=" + (udp4?.localSocketAddress?.toString() ?: "недоступен") +
                        "; advertised=" + (if (udp4Port > 0) candidateIpv4 + ":" + udp4Port else "нет кандидата") +
                        "; mapped=" + (mapped4?.toString() ?: "нет подтверждённого mapping"),
                    "IPv6/UDP: local=" + (udp6?.localSocketAddress?.toString() ?: "недоступен") +
                        "; advertised=" + (if (udp6 != null) "[" + local6 + "]:" + udp6.localPort else "нет кандидата"),
                    "IPv4/TCP: local=" + (tcp4?.localSocketAddress?.toString() ?: "недоступен") +
                        "; advertised=" + (if (tcp4Port > 0) candidateIpv4 + ":" + tcp4Port else "нет кандидата"),
                    "IPv6/TCP: local=" + (tcp6?.localSocketAddress?.toString() ?: "недоступен") +
                        "; advertised=" + (if (tcp6 != null) "[" + local6 + "]:" + tcp6.localPort else "нет кандидата"),
                    "STUN P2P UDP listener: " + p2pStunReport,
                    "STUN P2P socket mapping consistency: " + mappingConsistency
                ).joinToString("\n")

                ensureListenerGeneration(generation, requestedNetwork)
                candidates = result
                emit(sessionId, "P2P_CANDIDATES_COLLECTED", role, installationId, result = "ready",
                    extras = JSONObject()
                        .put("candidates", result.toJson())
                        .put("activeInterface", snapshot.interfaceName)
                        .put("networkHandle", snapshot.androidNetwork?.networkHandle ?: JSONObject.NULL)
                        .put("localIpv4", local4)
                        .put("localIpv6", local6)
                        .put("observedPublicIpv4", McP2PCandidateAddressPolicy.publicIpv4(snapshot.publicIpv4))
                        .put("directTcpIpv4", direct4)
                        .put("udp4SocketStatus", if (udp4 != null) "bound" else if (local4.isBlank()) "no_active_ipv4" else "bind_failed")
                        .put("udp4LocalPort", udp4?.localPort ?: 0)
                        .put("udp4MappedEndpoint", mapped4?.toString() ?: "")
                        .put("tcp4SocketStatus", if (tcp4 != null) "bound" else "not_directly_addressable")
                        .put("tcp4LocalPort", tcp4?.localPort ?: 0)
                        .put("tcp6SocketStatus", if (tcp6 != null) "bound" else "no_global_ipv6_or_bind_failed")
                        .put("tcp6LocalPort", tcp6?.localPort ?: 0)
                        .put("udp6SocketStatus", if (udp6 != null) "bound" else "no_global_ipv6_or_bind_failed")
                        .put("udp6LocalPort", udp6?.localPort ?: 0)
                        .put("ipv4Source", when {
                            mapped4 != null -> "stun_same_p2p_udp_socket"
                            direct4.isNotBlank() -> "direct_global_interface_address"
                            else -> "unverified_unavailable"
                        })
                        .put("advertisedIpv6", candidateIpv6)
                        .put("ipv6Source", if (candidateIpv6.isNotBlank()) "active_network_global_interface_address_with_bound_listener" else "no_bound_ipv6_listener")
                        .put("tcp4Source", if (tcp4Port > 0) "direct_global_interface_address" else "not_verified")
                        .put("udp4Source", when {
                            mapped4 != null -> "stun_same_p2p_udp_socket"
                            udp4Port > 0 -> "direct_global_interface_address"
                            else -> "not_verified"
                        })
                        .put("stunAttempts", stunJson)
                        .put("stunMappingConsistency", mappingConsistency)
                        .put("natPortMappingVerified", mapped4 != null)
                        .put("directPublicIpv4Confirmed", direct4.isNotBlank()))
                trace("P2P_STUN_SOCKET_RESULT session=" + sessionId +
                    " interface=" + snapshot.interfaceName +
                    " local4=" + local4 +
                    " localPort=" + (udp4?.localPort ?: 0) +
                    " mapped=" + (mapped4?.toString() ?: "none") +
                    " consistency=" + mappingConsistency +
                    " attempts=" + stun4.joinToString { it.endpoint.toString() + ":" + it.status })
                if (directDataChannels[sessionId]?.authenticated == true) {
                    markDirectDataChannelAuthenticated(sessionId)
                    trace("P2P_DATA_CHANNEL_REBOUND session=$sessionId interface=${snapshot.interfaceName}")
                }
                result
            }
        } finally {
            synchronized(listenerStateLock) {
                if (listenerBuildNetwork == requestedNetwork) listenerBuildNetwork = null
            }
            listenerMutex.unlock()
        }
    }

    private fun ensureListenerGeneration(expectedGeneration: Long, requestedNetwork: Network?) {
        val valid = synchronized(listenerStateLock) {
            !networkInvalidationInProgress && listenerGeneration.get() == expectedGeneration &&
                activeNetwork == requestedNetwork &&
                (requestedNetwork == null || !invalidatedNetworkHandles.contains(requestedNetwork.networkHandle))
        }
        if (!valid) throw java.net.SocketException("P2P network_lost: listener generation changed")
    }

    /** Invalidates only the listener bound to the exact Android Network reported lost by ConnectivityManager. */
    internal fun invalidateNetwork(
        lostNetwork: Network,
        networkType: String = "unknown",
        sessionId: String = "",
        role: String = "system",
        installationId: String = ""
    ): Boolean {
        val invalidatedGeneration: Long
        val matched = synchronized(listenerStateLock) {
            invalidatedNetworkHandles.add(lostNetwork.networkHandle)
            val matchesActive = McP2PListenerLifecyclePolicy.matchesBoundNetwork(
                activeNetwork?.networkHandle, lostNetwork.networkHandle
            )
            val matchesBuild = McP2PListenerLifecyclePolicy.matchesBoundNetwork(
                listenerBuildNetwork?.networkHandle, lostNetwork.networkHandle
            )
            if (matchesActive || matchesBuild) {
                networkInvalidationInProgress = true
                invalidatedGeneration = listenerGeneration.incrementAndGet()
                activeNetwork = null
                true
            } else {
                invalidatedGeneration = listenerGeneration.get()
                false
            }
        }
        if (!matched) {
            emit(sessionId, "P2P_NETWORK_LOST_IGNORED", role, installationId, result = "listener_bound_to_another_network",
                extras = JSONObject().put("lostNetworkHandle", lostNetwork.networkHandle)
                    .put("networkType", networkType)
                    .put("activeNetworkHandle", activeNetwork?.networkHandle ?: -1L)
                    .put("buildingNetworkHandle", listenerBuildNetwork?.networkHandle ?: -1L))
            return false
        }
        val sessions = directDataChannels.keys.toList()
        val closedUdpSockets = udpServers.size
        val closedTcpSockets = tcpServers.size
        val cancelledListenerJobs = listenerJobs.size
        try {
            closeListeners()
        } finally {
            synchronized(listenerStateLock) { networkInvalidationInProgress = false }
        }
        emit(sessionId, "P2P_NETWORK_LOST_LISTENER_INVALIDATED", role, installationId,
            result = "network_lost", extras = JSONObject()
                .put("lostNetworkHandle", lostNetwork.networkHandle)
                .put("networkType", networkType)
                .put("invalidatedGeneration", invalidatedGeneration)
                .put("closedSessions", JSONArray(sessions))
                .put("closedUdpSockets", closedUdpSockets)
                .put("closedTcpSockets", closedTcpSockets)
                .put("cancelledListenerJobs", cancelledListenerJobs))
        return true
    }

    /**
     * Resolve, send and await each STUN provider independently through the shared
     * UDP listener. This leaves its receive loop free for concurrent peer probes.
     */
    private suspend fun probeStunOnListener(
        socket: DatagramSocket,
        network: Network?,
        addressFamily: Int,
        endpoints: List<McStunBinding.Endpoint> = McStunBinding.DEFAULT_ENDPOINTS
    ): List<McStunBinding.Probe> = coroutineScope {
        endpoints.map { endpoint ->
            async(Dispatchers.IO) {
                val started = System.nanoTime()
                var target: InetAddress? = null
                var waiter: StunWaiter? = null
                var key = ""
                try {
                    val addresses = if (network != null) network.getAllByName(endpoint.host)
                        else InetAddress.getAllByName(endpoint.host)
                    val resolved = addresses.firstOrNull {
                        if (addressFamily == 6) it is Inet6Address else it is Inet4Address
                    }
                    if (resolved == null) {
                        return@async McStunBinding.Probe(endpoint, "", "no_address_for_family", null,
                            (System.nanoTime() - started).coerceAtLeast(0L) / 1_000_000L,
                            "DNS не вернул адрес нужного семейства")
                    }
                    target = resolved
                    val transactionId = ByteArray(12).also { SecureRandom().nextBytes(it) }
                    key = transactionId.joinToString("") { "%02x".format(it.toInt() and 0xff) }
                    val completion = CompletableDeferred<McStunBinding.Mapping?>()
                    waiter = StunWaiter(transactionId, InetSocketAddress(resolved, endpoint.port), completion)
                    check(stunWaiters.putIfAbsent(key, waiter!!) == null) { "Duplicate STUN transaction ID" }
                    val request = McStunBinding.createBindingRequest(transactionId)
                    socket.send(DatagramPacket(request, request.size, resolved, endpoint.port))
                    val mapping = withTimeoutOrNull(1800L) { completion.await() }
                    McStunBinding.Probe(endpoint, resolved.hostAddress?.substringBefore('%').orEmpty(),
                        if (mapping == null) "timeout_or_invalid" else "success", mapping,
                        (System.nanoTime() - started).coerceAtLeast(0L) / 1_000_000L,
                        if (mapping == null) "STUN response timeout or invalid response" else "")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    McStunBinding.Probe(endpoint, target?.hostAddress?.substringBefore('%').orEmpty(),
                        "io_error", null, (System.nanoTime() - started).coerceAtLeast(0L) / 1_000_000L,
                        e.javaClass.simpleName + ": " + (e.message ?: "ошибка сокета").take(160))
                } finally {
                    if (key.isNotBlank()) waiter?.let { stunWaiters.remove(key, it) }
                }
            }
        }.awaitAll()
    }

    internal fun udpListenerLocalPort(addressFamily: Int): Int =
        udpServers.firstOrNull { server ->
            !server.isClosed && if (addressFamily == 6) server.localAddress is Inet6Address
            else server.localAddress is Inet4Address
        }?.localPort ?: 0

    private fun createUdpListener(localAddress: String, network: Network?): DatagramSocket? = runCatching {
        DatagramSocket(null).also { socket ->
            socket.reuseAddress = false
            network?.bindSocket(socket)
            socket.bind(InetSocketAddress(InetAddress.getByName(localAddress), 0))
            socket.soTimeout = 1000
        }
    }.getOrNull()

    /** Stops every P2P listener, STUN probe and direct channel for this profile. */
    @Synchronized
    internal fun stopListeners() {
        closeListeners()
    }

    @Synchronized
    private fun closeListeners() {
        directDataChannels.values.forEach { channel ->
            channel.keepAliveJob?.cancel()
            channel.standbyProbeJob?.cancel()
            channel.authenticated = false
        }
        directDataChannels.clear()
        utFrameHandlers.clear()
        candidateSignalHandlers.clear()
        peerProbeHandlers.clear()
        pendingDataAcks.values.forEach { it.completion.complete(false) }
        pendingDataAcks.clear()
        closeListenerSocketsPreservingSessions()
        synchronized(listenerStateLock) { activeNetwork = null }
    }

    /** Rebinds local sockets after a network change without discarding the authenticated peer session. */
    @Synchronized
    private fun closeListenerSocketsPreservingSessions() {
        directDataChannels.values.forEach { channel ->
            channel.keepAliveJob?.cancel()
            channel.keepAliveJob = null
            channel.standbyProbeJob?.cancel()
            channel.standbyProbeJob = null
        }
        tcpServers.forEach { runCatching { it.close() } }
        udpServers.forEach { runCatching { it.close() } }
        listenerJobs.forEach { it.cancel() }
        tcpServers.clear()
        udpServers.clear()
        listenerJobs.clear()
        udpWaiters.values.forEach { it.completeExceptionally(java.net.SocketException("P2P listener closed")) }
        udpWaiters.clear()
        stunWaiters.values.forEach { it.completion.complete(null) }
        stunWaiters.clear()
        candidates = null
        candidateFingerprint = null
        lastLocalSocketReport = "P2P listener не запущен"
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
        // Legacy MC-P2P-DATA diagnostics are single UDP datagrams (about 1.5 KiB).
        // Keep enough room for a full UDP payload; MCF2 fragments are still validated
        // independently against MAX_DATAGRAM_BYTES by McP2PUdpFragmentCodec.parse().
        val buffer = ByteArray(McP2PUdpFragmentCodec.MAX_UDP_RECEIVE_BYTES)
        while (scope.isActive && !server.isClosed) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                server.receive(packet)
                val stunKey = stunTransactionKey(packet.data, packet.offset, packet.length)
                if (stunKey != null) {
                    val pending = stunWaiters[stunKey]
                    if (pending != null &&
                        packet.address == pending.target.address &&
                        packet.port == pending.target.port &&
                        stunWaiters.remove(stunKey, pending)
                    ) {
                        val mapping = McStunBinding.parseBindingSuccess(
                            packet.data, packet.offset, packet.length, pending.transactionId
                        )
                        pending.completion.complete(mapping)
                    }
                    continue
                }

                handleDirectDataPacket(server, packet)

                val value = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                if (value.startsWith("MC-P2P-CANDIDATES|")) {
                    val waiting = udpWaiters.remove(value)
                    if (waiting != null) {
                        waiting.complete(packet.socketAddress)
                    } else {
                        val source = packet.socketAddress as? InetSocketAddress
                        if (source != null) {
                        // The session handler verifies signature, pinned peer, recipient and session.
                        // Echoing the exact datagram confirms reachability to the sender.
                        val sessionId = runCatching {
                            val encoded = value.substringAfter('|')
                            JSONObject(String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)).optString("sessionId")
                        }.getOrDefault("")
                        candidateSignalHandlers[sessionId]?.let { handler ->
                            scope.launch(Dispatchers.IO) {
                                runCatching { handler(value, source) }
                                    .onFailure { failure ->
                                        trace("P2P_CANDIDATE_SIGNAL_REJECTED session=$sessionId reason=${failure.javaClass.simpleName}")
                                    }
                            }
                        }
                        val bytes = value.toByteArray(Charsets.UTF_8)
                        server.send(DatagramPacket(bytes, bytes.size, packet.socketAddress))
                        }
                    }
                } else if (value.startsWith("MC-P2P|") || value.startsWith("MC-P2P-DATA|")) {
                    val waiting = udpWaiters.remove(value)
                    if (waiting != null) {
                        waiting.complete(packet.socketAddress)
                    } else {
                        if (value.startsWith("MC-P2P|")) {
                            val sessionId = value.removePrefix("MC-P2P|").substringBefore('|')
                            val source = packet.socketAddress as? InetSocketAddress
                            if (source != null) {
                                peerProbeHandlers[sessionId]?.let { handler ->
                                    scope.launch(Dispatchers.IO) {
                                        runCatching { handler(source) }
                                            .onFailure { failure ->
                                                trace("P2P_PEER_PROBE_HANDLER_FAILED session=$sessionId reason=${failure.javaClass.simpleName}")
                                            }
                                    }
                                }
                            }
                        }
                        val bytes = value.toByteArray(Charsets.UTF_8)
                        server.send(DatagramPacket(bytes, bytes.size, packet.socketAddress))
                    }
                }
            } catch (_: SocketTimeoutException) {
                // Periodically observe cancellation.
            } catch (_: Exception) {
                if (!server.isClosed) delay(100)
            }
        }
    }

    private fun stunTransactionKey(data: ByteArray, offset: Int, length: Int): String? {
        if (length < 20 || offset < 0 || offset + length > data.size) return null
        val type = ((data[offset].toInt() and 0xff) shl 8) or (data[offset + 1].toInt() and 0xff)
        val cookie = ByteBuffer.wrap(data, offset + 4, 4).order(ByteOrder.BIG_ENDIAN).int
        if (type != 0x0101 || cookie != 0x2112A442) return null
        return data.copyOfRange(offset + 8, offset + 20)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private suspend fun stunKeepAliveLoop(
        server: DatagramSocket,
        target: InetSocketAddress,
        initialMapping: McStunBinding.Mapping?,
        sessionId: String,
        role: String,
        installationId: String
    ) {
        emit(sessionId, "P2P_STUN_KEEPALIVE_STARTED", role, installationId,
            localEndpoint = server.localSocketAddress?.toString(),
            remoteEndpoint = target.toString(),
            result = "started",
            extras = JSONObject().put("intervalMs", STUN_KEEPALIVE_INTERVAL_MS)
                .put("sameP2PSocket", true))
        while (scope.isActive && !server.isClosed) {
            delay(STUN_KEEPALIVE_INTERVAL_MS)
            if (server.isClosed) break
            val transactionId = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val key = transactionId.joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val completion = CompletableDeferred<McStunBinding.Mapping?>()
            val pending = StunWaiter(transactionId, target, completion)
            stunWaiters[key] = pending
            try {
                val request = McStunBinding.createBindingRequest(transactionId)
                server.send(DatagramPacket(request, request.size, target))
                val mapping = withTimeoutOrNull(STUN_KEEPALIVE_TIMEOUT_MS) { completion.await() }
                val same = McP2PUdpPunchPolicy.mappingUnchanged(initialMapping, mapping)
                emit(sessionId, "P2P_STUN_KEEPALIVE_RESULT", role, installationId,
                    localEndpoint = server.localSocketAddress?.toString(),
                    remoteEndpoint = target.toString(),
                    result = if (mapping == null) "timeout_or_invalid" else if (same) "mapping_unchanged" else "mapping_changed",
                    errorReason = if (mapping == null) "No valid STUN Binding Success on the P2P socket" else null,
                    extras = JSONObject()
                        .put("mappedEndpoint", mapping?.toString() ?: JSONObject.NULL)
                        .put("initialMappedEndpoint", initialMapping?.toString() ?: JSONObject.NULL)
                        .put("sameMapping", same)
                        .put("sameP2PSocket", true))
            } catch (e: Exception) {
                emit(sessionId, "P2P_STUN_KEEPALIVE_RESULT", role, installationId,
                    localEndpoint = server.localSocketAddress?.toString(),
                    remoteEndpoint = target.toString(),
                    result = "send_failed",
                    errorClass = e.javaClass.simpleName,
                    errorReason = e.message)
            } finally {
                stunWaiters.remove(key, pending)
            }
        }
    }

    private fun udpSocketFor(address: InetAddress): DatagramSocket? =
        udpServers.firstOrNull { server ->
            !server.isClosed && when (address) {
                is Inet4Address -> server.localAddress is Inet4Address
                is Inet6Address -> server.localAddress is Inet6Address
                else -> false
            }
        }

    /**
     * Sends the signed candidate envelope through the already-advertised listener sockets.
     * The peer echoes the exact envelope; this confirms delivery without introducing
     * another transport or changing the P2P data-channel handshake.
     */
    internal suspend fun sendCandidateSignal(
        sessionId: String,
        peer: Candidates,
        wire: String,
        timeoutMs: Long = 5_000L
    ): Boolean = withContext(Dispatchers.IO) {
        require(wire.startsWith("MC-P2P-CANDIDATES|"))
        val targets = buildList {
            // On a shared LAN, try the peer's active-network host candidate first.
            if (peer.hostIpv4.isNotBlank() && peer.hostUdp4 in 1..65535) {
                runCatching { InetAddress.getByName(peer.hostIpv4) }.getOrNull()?.let {
                    add(InetSocketAddress(it, peer.hostUdp4))
                }
            }
            if (peer.ipv4.isNotBlank() && peer.udp4 in 1..65535) {
                runCatching { InetAddress.getByName(peer.ipv4) }.getOrNull()?.let {
                    add(InetSocketAddress(it, peer.udp4))
                }
            }
            if (peer.ipv6.isNotBlank() && peer.udp6 in 1..65535) {
                runCatching { InetAddress.getByName(peer.ipv6) }.getOrNull()?.let {
                    add(InetSocketAddress(it, peer.udp6))
                }
            }
        }.distinct()
        if (targets.isEmpty()) {
            trace("P2P_CANDIDATE_SIGNAL_NO_TARGETS session=$sessionId")
            return@withContext false
        }
        val sockets = targets.mapNotNull { target -> udpSocketFor(target.address)?.let { it to target } }
        if (sockets.isEmpty()) {
            trace("P2P_CANDIDATE_SIGNAL_NO_LOCAL_SOCKET session=$sessionId targets=${targets.size}")
            return@withContext false
        }
        val waiting = CompletableDeferred<SocketAddress>()
        if (udpWaiters.putIfAbsent(wire, waiting) != null) {
            throw IllegalStateException("Duplicate UDP candidate signal")
        }
        val bytes = wire.toByteArray(Charsets.UTF_8)
        val startedNs = System.nanoTime()
        var attempts = 0
        try {
            while (!waiting.isCompleted && (System.nanoTime() - startedNs) / 1_000_000L < timeoutMs) {
                sockets.forEach { (socket, target) ->
                    runCatching {
                        socket.send(DatagramPacket(bytes, bytes.size, target))
                        attempts++
                    }
                }
                if (!waiting.isCompleted) delay(UDP_PUNCH_RETRY_INTERVAL_MS)
            }
            val source = withTimeoutOrNull(1L) { waiting.await() }
            val acknowledged = source != null
            trace("P2P_CANDIDATE_SIGNAL_SENT session=$sessionId acknowledged=$acknowledged attempts=$attempts durationMs=${(System.nanoTime() - startedNs) / 1_000_000L} peerSource=${source ?: "none"}")
            acknowledged
        } finally {
            udpWaiters.remove(wire, waiting)
        }
    }

    private suspend fun udpExchangeWithPunchBurst(
        server: DatagramSocket,
        target: InetSocketAddress,
        payload: String,
        timeoutMs: Long
    ): UdpExchangeResult? {
        val waiting = CompletableDeferred<SocketAddress>()
        if (udpWaiters.putIfAbsent(payload, waiting) != null) {
            throw IllegalStateException("Duplicate UDP P2P probe token")
        }
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val attempts = AtomicInteger(0)
        val exchangeStartedNs = System.nanoTime()
        val firstSendNs = AtomicLong(0L)
        val sender = scope.launch {
            while (isActive && McP2PUdpPunchPolicy.shouldRetry(
                    waiting.isCompleted,
                    (System.nanoTime() - exchangeStartedNs) / 1_000_000L,
                    timeoutMs
                )
            ) {
                runCatching {
                    server.send(DatagramPacket(bytes, bytes.size, target))
                    attempts.incrementAndGet()
                    firstSendNs.compareAndSet(0L, System.nanoTime())
                }
                delay(UDP_PUNCH_RETRY_INTERVAL_MS)
            }
        }
        return try {
            val source = withTimeoutOrNull(timeoutMs) { waiting.await() }
            val finishedNs = System.nanoTime()
            val first = firstSendNs.get()
            UdpExchangeResult(
                source,
                attempts.get(),
                (finishedNs - exchangeStartedNs) / 1_000_000L,
                if (first == 0L) null else (first - exchangeStartedNs) / 1_000_000L
            )
        } finally {
            sender.cancelAndJoin()
            udpWaiters.remove(payload, waiting)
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
        val localIpv4UdpAvailable = sequenceOf(peer.hostIpv4, peer.ipv4)
            .filter { it.isNotBlank() }
            .mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
            .any { udpSocketFor(it) != null }
        val localIpv6UdpAvailable = peer.ipv6.takeIf { it.isNotBlank() }
            ?.let { runCatching { InetAddress.getByName(it) }.getOrNull() as? Inet6Address }
            ?.let { udpSocketFor(it) != null } == true
        // UDP is attempted only when this phone also has a listener bound for that family.
        val endpoints = buildList {
            if (peer.hostIpv4.isNotBlank() && peer.hostUdp4 > 0 && localIpv4UdpAvailable) {
                add(Triple("IPv4/UDP", peer.hostIpv4, peer.hostUdp4))
            }
            if (peer.ipv4.isNotBlank() && peer.udp4 > 0 && localIpv4UdpAvailable) {
                add(Triple("IPv4/UDP", peer.ipv4, peer.udp4))
            }
            if (peer.ipv6.isNotBlank() && peer.udp6 > 0 && localIpv6UdpAvailable) add(Triple("IPv6/UDP", peer.ipv6, peer.udp6))
            if (peer.ipv4.isNotBlank() && peer.tcp4 > 0) add(Triple("IPv4/TCP", peer.ipv4, peer.tcp4))
            if (peer.ipv6.isNotBlank() && peer.tcp6 > 0) add(Triple("IPv6/TCP", peer.ipv6, peer.tcp6))
        }.distinctBy { Triple(it.first, it.second, it.third) }
        if (endpoints.isEmpty()) {
            emit(sessionId, "P2P_SESSION_FAILED", role, installationId,
                result = "no_candidates", errorReason = "No usable peer endpoints")
            return@withContext results
        }
        val udpEndpoints = McP2PCandidateProbePolicy.order(
            hostCandidate = peer.hostIpv4.takeIf { it.isNotBlank() && peer.hostUdp4 in 1..65535 && localIpv4UdpAvailable }
                ?.let { McP2PCandidateProbePolicy.Candidate("IPv4/UDP", it, peer.hostUdp4, isHost = true) },
            publicCandidates = buildList {
                if (peer.ipv4.isNotBlank() && peer.udp4 in 1..65535 && localIpv4UdpAvailable) {
                    add(McP2PCandidateProbePolicy.Candidate("IPv4/UDP", peer.ipv4, peer.udp4))
                }
                if (peer.ipv6.isNotBlank() && peer.udp6 in 1..65535 && localIpv6UdpAvailable) {
                    add(McP2PCandidateProbePolicy.Candidate("IPv6/UDP", peer.ipv6, peer.udp6))
                }
            }
        )
        val tcpEndpoints = endpoints.filter { it.first.endsWith("TCP") }

        // The signed active-network host candidate gets a short first opportunity.
        // If it is not reachable, public UDP candidates are tried immediately after
        // that bounded window. Stop at the first fully verified diagnostic path.
        for ((index, candidate) in udpEndpoints.withIndex()) {
            val candidateStartedNs = System.nanoTime()
            val timeoutMs = McP2PCandidateProbePolicy.timeoutMs(candidate)
            emit(sessionId, "P2P_CANDIDATE_PROBE_SCHEDULED", role, installationId,
                candidate.method, remoteEndpoint = candidate.endpoint,
                result = if (candidate.isHost) "local_host_first" else "public_fallback",
                extras = JSONObject().put("candidateIndex", index)
                    .put("candidateKind", if (candidate.isHost) "host" else "public")
                    .put("timeoutMs", timeoutMs))
            val completed = probeUdp(
                sessionId, role, installationId, candidate.method,
                candidate.host, candidate.port, timeoutMs
            )
            results += completed
            emit(sessionId, "P2P_CANDIDATE_PROBE_FINISHED", role, installationId,
                candidate.method, remoteEndpoint = candidate.endpoint,
                durationMs = (System.nanoTime() - candidateStartedNs) / 1_000_000L,
                result = if (completed.success) "verified" else "unreachable_or_unstable",
                extras = JSONObject().put("candidateIndex", index)
                    .put("candidateKind", if (candidate.isHost) "host" else "public")
                    .put("packetsSent", completed.packetsSent)
                    .put("packetsAcked", completed.packetsAcked)
                    .put("packetLossPercent", completed.packetLossPercent ?: JSONObject.NULL))
            if (completed.success) {
                emit(sessionId, "P2P_TRANSPORT_CANDIDATE_VERIFIED", role, installationId,
                    completed.method, completed.endpoint, result = "candidate_available")
                break
            }
        }
        // TCP remains diagnostic-only until the data adapter supports it. Avoid
        // delaying a working UDP session; probe TCP only when no UDP candidate works.
        if (results.none { it.success }) {
            for ((method, host, port) in tcpEndpoints) {
                val tcpResult = probeTcp(sessionId, role, installationId, method, host, port)
                results += tcpResult
                if (tcpResult.success) {
                    emit(sessionId, "P2P_TRANSPORT_CANDIDATE_VERIFIED", role, installationId,
                        tcpResult.method, tcpResult.endpoint, result = "probe_available")
                }
            }
        }
        val successful = results.filter { it.success }
        successful.firstOrNull { it.method.endsWith("/UDP") }?.let { primary ->
            emit(sessionId, "P2P_TRANSPORT_SELECTED", role, installationId,
                primary.method, primary.endpoint, result = "primary_candidate")
        }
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
                activeNetwork?.bindSocket(socket)
                socket.connect(InetSocketAddress(InetAddress.getByName(host), port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = READ_TIMEOUT_MS
                localEndpoint = socket.localSocketAddress?.toString()
                emit(sessionId, "P2P_CONNECT_SUCCESS", role, installationId, method, localEndpoint, endpoint,
                    (System.nanoTime() - started) / 1_000_000L, "connected")
                handshakeStarted = true
                val challenge = challenge(sessionId)
                emit(sessionId, "P2P_TCP_ECHO_CHECK_BEGIN", role, installationId, method, localEndpoint, endpoint, result = "started")
                val handshakeStartedAt = System.nanoTime()
                val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                val writer = socket.getOutputStream().bufferedWriter(Charsets.UTF_8)
                writer.write(challenge); writer.newLine(); writer.flush()
                if (reader.readLine() != challenge) throw IllegalStateException("TCP handshake challenge mismatch")
                val rtt = (System.nanoTime() - handshakeStartedAt) / 1_000_000L
                emit(sessionId, "P2P_TCP_ECHO_VERIFIED", role, installationId, method, localEndpoint, endpoint, rtt, "echo_verified")
                emit(sessionId, "P2P_RTT_MEASURED", role, installationId, method, localEndpoint, endpoint, rtt, "measured")
                transferStarted = System.nanoTime()
                repeat(PACKET_COUNT) { index ->
                    val packetId = index + 1
                    val frame = dataFrame(sessionId, role, packetId)
                    writer.write(frame); writer.newLine(); writer.flush()
                    packetsSent++; bytesSent += PACKET_BYTES
                    emit(sessionId, "P2P_DATA_SENT", role, installationId, method, localEndpoint, endpoint,
                        result = "sent", extras = JSONObject().put("packetId", packetId).put("bytes", PACKET_BYTES).put("checksum", dataFrame(sessionId, role, packetId).split("|", limit = 6)[4]))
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
        } catch (e: CancellationException) {
            throw e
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

    private suspend fun probeUdp(
        sessionId: String, role: String, installationId: String,
        method: String, host: String, port: Int,
        punchWindowMs: Long = UDP_PUNCH_WINDOW_MS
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
            val address = InetAddress.getByName(host)
            // Use the exact socket whose local port was advertised. A fresh ephemeral
            // socket would create a different NAT mapping and invalidate the candidate.
            val socket = udpSocketFor(address)
                ?: throw java.net.SocketException("No bound P2P UDP listener for this address family")
            val target = InetSocketAddress(address, port)
            localEndpoint = socket.localSocketAddress?.toString()
            handshakeStarted = true
            emit(sessionId, "P2P_UDP_ECHO_CHECK_BEGIN", role, installationId, method, localEndpoint, endpoint, result = "started")
            emit(sessionId, "P2P_UDP_HOLE_PUNCH_STARTED", role, installationId, method, localEndpoint, endpoint,
                result = "retry_burst",
                extras = JSONObject().put("retryIntervalMs", UDP_PUNCH_RETRY_INTERVAL_MS)
                    .put("windowMs", punchWindowMs)
                    .put("sameAdvertisedListenerSocket", true))
            val handshakeStartedAt = System.nanoTime()
            val challenge = challenge(sessionId)
            val handshakeResult = udpExchangeWithPunchBurst(socket, target, challenge, punchWindowMs)
                ?: throw SocketTimeoutException("UDP hole-punch could not start")
            var observedPeerEndpoint = handshakeResult.peerSource as? InetSocketAddress
            emit(sessionId, if (handshakeResult.peerSource != null) "P2P_UDP_HOLE_PUNCH_SUCCEEDED" else "P2P_UDP_HOLE_PUNCH_FAILED",
                role, installationId, method, localEndpoint, endpoint,
                (System.nanoTime() - handshakeStartedAt) / 1_000_000L,
                if (handshakeResult.peerSource != null) "echo_verified" else "no_peer_echo",
                errorReason = if (handshakeResult.peerSource == null) "No peer echo within " + punchWindowMs + "ms" else null,
                extras = JSONObject().put("peerObservedSource", handshakeResult.peerSource?.toString() ?: JSONObject.NULL)
                    .put("sendAttempts", handshakeResult.sendAttempts)
                    .put("firstProbeDelayMs", handshakeResult.firstSendDelayMs ?: JSONObject.NULL)
                    .put("exchangeDurationMs", handshakeResult.durationMs)
                    .put("windowMs", punchWindowMs)
                    .put("sameAdvertisedListenerSocket", true))
            if (handshakeResult.peerSource == null) {
                throw SocketTimeoutException("UDP hole-punch timed out after " + punchWindowMs + "ms")
            }
            emit(sessionId, "P2P_CONNECT_SUCCESS", role, installationId, method, localEndpoint, endpoint,
                (System.nanoTime() - started) / 1_000_000L, "udp_echo_reached")
            val holePunchDurationMs = (System.nanoTime() - handshakeStartedAt) / 1_000_000L
            val dataRttMs = holePunchDurationMs
            emit(sessionId, "P2P_UDP_ECHO_VERIFIED", role, installationId, method, localEndpoint, endpoint,
                dataRttMs, "echo_verified",
                extras = JSONObject().put("holePunchDurationMs", holePunchDurationMs)
                    .put("rttSource", "initial_hole_punch_exchange"))
            emit(sessionId, "P2P_RTT_MEASURED", role, installationId, method, localEndpoint, endpoint,
                dataRttMs, "measured",
                extras = JSONObject().put("holePunchDurationMs", holePunchDurationMs)
                    .put("rttSource", "initial_hole_punch_exchange"))
            transferStarted = System.nanoTime()
            repeat(PACKET_COUNT) { index ->
                val packetId = index + 1
                val frame = dataFrame(sessionId, role, packetId)
                // Count one logical payload frame even when its repeated UDP sends time out.
                packetsSent++
                bytesSent += PACKET_BYTES
                val ackResult = udpExchangeWithPunchBurst(socket, target, frame, UDP_DATA_ACK_TIMEOUT_MS)
                    ?: throw SocketTimeoutException("UDP ACK probe could not start packet=" + packetId)
                emit(sessionId, "P2P_DATA_SENT", role, installationId, method, localEndpoint, endpoint,
                    result = "sent", extras = JSONObject().put("packetId", packetId).put("bytes", PACKET_BYTES)
                        .put("checksum", frame.split("|", limit = 6)[4])
                        .put("sendAttempts", ackResult.sendAttempts)
                        .put("peerEchoReceived", ackResult.peerSource != null))
                if (ackResult.peerSource == null) {
                    throw SocketTimeoutException("UDP ACK timeout packet=" + packetId +
                        " after " + UDP_DATA_ACK_TIMEOUT_MS + "ms")
                }
                observedPeerEndpoint = ackResult.peerSource as? InetSocketAddress ?: observedPeerEndpoint
                if (!validDataFrame(frame, sessionId, packetId)) {
                    throw IllegalStateException("UDP frame/checksum validation failed packet=" + packetId)
                }
                packetsAcked++; bytesAcked += PACKET_BYTES
                emit(sessionId, "P2P_DATA_RECEIVED", role, installationId, method, localEndpoint, endpoint,
                    result = "ack_verified", extras = JSONObject().put("packetId", packetId)
                        .put("bytes", PACKET_BYTES).put("peerObservedSource", ackResult.peerSource.toString())
                        .put("sendAttempts", ackResult.sendAttempts))
            }
            val elapsed = ((System.nanoTime() - transferStarted).coerceAtLeast(1L)) / 1_000_000L
            val speed = bytesAcked * 8.0 / elapsed
            ProbeResult(method, endpoint, packetsAcked == PACKET_COUNT, dataRttMs,
                "UDP transfer ACK=" + packetsAcked + "/" + PACKET_COUNT,
                packetsSent, packetsAcked, bytesSent, bytesAcked, speed, loss(packetsSent, packetsAcked),
                observedPeerEndpoint)
        } catch (e: CancellationException) {
            throw e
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

    data class StabilitySnapshot(
        val elapsedMs: Long,
        val packetsSent: Int,
        val packetsReceived: Int,
        val lostPackets: Int,
        val lastRttMs: Long?,
        val averageRttMs: Long?,
        val packetLossPercent: Int,
        val connected: Boolean,
        val bytesSent: Long,
        val bytesReceived: Long,
        val sendBytesPerSecond: Long,
        val receiveBytesPerSecond: Long
    )

    private suspend fun udpExchangeOnce(
        server: DatagramSocket,
        target: InetSocketAddress,
        payload: String,
        timeoutMs: Long,
        onSent: () -> Unit = {}
    ): Pair<SocketAddress, Long>? {
        val waiting = CompletableDeferred<SocketAddress>()
        if (udpWaiters.putIfAbsent(payload, waiting) != null) {
            throw IllegalStateException("Duplicate UDP P2P monitor token")
        }
        val startedAt = System.nanoTime()
        return try {
            val bytes = payload.toByteArray(Charsets.UTF_8)
            server.send(DatagramPacket(bytes, bytes.size, target))
            onSent()
            val source = withTimeoutOrNull(timeoutMs) { waiting.await() } ?: return null
            source to ((System.nanoTime() - startedAt) / 1_000_000L)
        } finally {
            udpWaiters.remove(payload, waiting)
        }
    }

    /** Short peer-level liveness test over the already selected advertised UDP listener. */
    suspend fun monitorUdpPeer(
        sessionId: String,
        peer: Candidates,
        method: String,
        role: String,
        installationId: String,
        selectedEndpoint: String? = null,
        durationMs: Long = STABILITY_DURATION_MS,
        onSample: (StabilitySnapshot) -> Unit = {}
    ): StabilitySnapshot = withContext(Dispatchers.IO) {
        require(method == "IPv4/UDP" || method == "IPv6/UDP") { "Unsupported UDP monitor transport: $method" }
        val fallbackHost = if (method == "IPv4/UDP") peer.ipv4 else peer.ipv6
        val fallbackPort = if (method == "IPv4/UDP") peer.udp4 else peer.udp6
        val selected = selectedEndpoint?.let { raw ->
            McP2PCandidateProbePolicy.parseEndpoint(raw)
        }
        val address = selected?.address ?: InetAddress.getByName(fallbackHost)
        val port = selected?.port ?: fallbackPort
        require(port in 1..65535) { "Selected UDP candidate is unavailable" }
        val socket = udpSocketFor(address) ?: throw java.net.SocketException("Selected P2P listener socket is closed")
        val target = InetSocketAddress(address, port)
        val startedAt = System.nanoTime()
        val rtts = mutableListOf<Long>()
        var sent = 0
        var received = 0
        var lost = 0
        var wasConnected = true
        var bytesSent = 0L
        var bytesReceived = 0L
        var lastSampleBytesSent = 0L
        var lastSampleBytesReceived = 0L
        var lastSampleAt = startedAt
        var probeSequence = 0
        var sendErrors = 0
        emit(sessionId, "P2P_STABILITY_TEST_STARTED", role, installationId, method,
            socket.localSocketAddress?.toString(), target.toString(), result = "started",
            extras = JSONObject().put("durationMs", durationMs).put("intervalMs", STABILITY_INTERVAL_MS)
                .put("probeTimeoutMs", STABILITY_PROBE_TIMEOUT_MS)
                .put("selectedEndpoint", target.toString())
                .put("selectedEndpointExplicit", selectedEndpoint != null))
        while (scope.isActive && (System.nanoTime() - startedAt) / 1_000_000L < durationMs) {
            val probeStartedAt = System.nanoTime()
            probeSequence++
            val packetId = probeSequence
            val payload = challenge(sessionId)
            val payloadBytes = payload.toByteArray(Charsets.UTF_8).size.toLong()
            val sentAtMs = System.currentTimeMillis()
            var sentOnWire = false
            val reply = try {
                udpExchangeOnce(socket, target, payload, STABILITY_PROBE_TIMEOUT_MS) {
                    sentOnWire = true
                    sent++
                    bytesSent += payloadBytes
                    emit(sessionId, "P2P_STABILITY_PROBE_SENT", role, installationId, method,
                        socket.localSocketAddress?.toString(), target.toString(),
                        result = "sent",
                        extras = JSONObject().put("packetId", packetId)
                            .put("sentAtMs", sentAtMs)
                            .put("elapsedMs", (System.nanoTime() - startedAt) / 1_000_000L)
                            .put("timeoutMs", STABILITY_PROBE_TIMEOUT_MS)
                            .put("networkHandle", activeNetwork?.networkHandle ?: -1L))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sendErrors++
                emit(sessionId, "P2P_STABILITY_PROBE_SEND_ERROR", role, installationId, method,
                    socket.localSocketAddress?.toString(), target.toString(),
                    result = "send_error", errorClass = e.javaClass.simpleName, errorReason = e.message,
                    extras = JSONObject().put("packetId", packetId).put("sentAtMs", sentAtMs))
                null
            }
            if (reply != null) {
                received++
                bytesReceived += payloadBytes
                rtts += reply.second
                emit(sessionId, "P2P_STABILITY_PROBE_RECEIVED", role, installationId, method,
                    socket.localSocketAddress?.toString(), target.toString(), reply.second, "ack_received",
                    extras = JSONObject().put("packetId", packetId)
                        .put("sentAtMs", sentAtMs).put("receivedAtMs", System.currentTimeMillis())
                        .put("elapsedMs", (System.nanoTime() - startedAt) / 1_000_000L)
                        .put("peerObservedSource", reply.first.toString())
                        .put("packetsSent", sent).put("packetsReceived", received)
                        .put("packetsLost", lost)
                        .put("networkHandle", activeNetwork?.networkHandle ?: -1L))
                if (!wasConnected) {
                    emit(sessionId, "P2P_CONNECTION_RECOVERED", role, installationId, method,
                        socket.localSocketAddress?.toString(), target.toString(), reply.second, "peer_echo_restored")
                }
                wasConnected = true
            } else {
                if (sentOnWire) {
                    lost++
                    emit(sessionId, "P2P_STABILITY_PROBE_TIMEOUT", role, installationId, method,
                        socket.localSocketAddress?.toString(), target.toString(),
                        durationMs = (System.nanoTime() - probeStartedAt) / 1_000_000L,
                        result = "timeout",
                        extras = JSONObject().put("packetId", packetId)
                            .put("sentAtMs", sentAtMs)
                            .put("timeoutMs", STABILITY_PROBE_TIMEOUT_MS)
                            .put("packetsSent", sent).put("packetsReceived", received)
                            .put("packetsLost", lost)
                            .put("networkHandle", activeNetwork?.networkHandle ?: -1L))
                }
                if (wasConnected) {
                    emit(sessionId, "P2P_CONNECTION_LOST", role, installationId, method,
                        socket.localSocketAddress?.toString(), target.toString(), result = "peer_echo_timeout")
                }
                wasConnected = false
            }
            val elapsed = (System.nanoTime() - startedAt) / 1_000_000L
            val sampleWindowNs = (System.nanoTime() - lastSampleAt).coerceAtLeast(1L)
            val sendRate = ((bytesSent - lastSampleBytesSent) * 1_000_000_000L / sampleWindowNs).coerceAtLeast(0L)
            val receiveRate = ((bytesReceived - lastSampleBytesReceived) * 1_000_000_000L / sampleWindowNs).coerceAtLeast(0L)
            lastSampleAt = System.nanoTime()
            lastSampleBytesSent = bytesSent
            lastSampleBytesReceived = bytesReceived
            val sample = StabilitySnapshot(
                elapsed, sent, received, lost, rtts.lastOrNull(),
                if (rtts.isEmpty()) null else rtts.average().toLong(),
                if (sent == 0) 0 else (lost * 100.0 / sent).toInt(),
                wasConnected, bytesSent, bytesReceived, sendRate, receiveRate
            )
            onSample(sample)
            val probeElapsedMs = (System.nanoTime() - probeStartedAt) / 1_000_000L
            delay((STABILITY_INTERVAL_MS - probeElapsedMs).coerceAtLeast(0L))
        }
        val final = StabilitySnapshot(
            (System.nanoTime() - startedAt) / 1_000_000L, sent, received, lost, rtts.lastOrNull(),
            if (rtts.isEmpty()) null else rtts.average().toLong(),
            if (sent == 0) 0 else (lost * 100.0 / sent).toInt(), wasConnected,
            bytesSent, bytesReceived, 0L, 0L
        )
        emit(sessionId, "P2P_STABILITY_TEST_RESULT", role, installationId, method,
            socket.localSocketAddress?.toString(), target.toString(), final.averageRttMs,
            if (final.packetLossPercent == 0) "stable" else "completed_with_loss",
            extras = JSONObject().put("durationMs", final.elapsedMs).put("packetsSent", sent)
                .put("packetsReceived", received).put("lostPackets", lost)
                .put("packetLossPercent", final.packetLossPercent)
                .put("sendErrors", sendErrors)
                .put("diagnosticBytesSent", bytesSent).put("diagnosticBytesReceived", bytesReceived))
        final
    }

    private fun challenge(sessionId: String): String = "MC-P2P|" + sessionId + "|" + UUID.randomUUID()

    private fun dataFrame(sessionId: String, role: String, packetId: Int): String {
        val payload = ByteArray(PACKET_BYTES) { index -> ((packetId * 31 + index) and 0xff).toByte() }
        val checksum = sha256(payload)
        return "MC-P2P-DATA|" + sessionId + "|" + role + "|" + packetId + "|" + checksum + "|" +
            Base64.getEncoder().encodeToString(payload)
    }

    private fun validDataFrame(frame: String, sessionId: String, packetId: Int): Boolean = runCatching {
        val parts = frame.split("|", limit = 6)
        if (parts.size != 6 || parts[0] != "MC-P2P-DATA" || parts[1] != sessionId ||
            parts[2] !in setOf("initiator", "responder") || parts[3].toInt() != packetId) return@runCatching false
        val payload = Base64.getDecoder().decode(parts[5])
        payload.size == PACKET_BYTES && sha256(payload) == parts[4]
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
        directDataChannels.keys.toList().forEach(::clearDirectDataChannel)
        closeListeners()
        activeNetwork = null
    }

    fun shutdown() {
        close()
        scope.cancel()
    }

    companion object {
        private const val DIRECT_DATA_RETRY_ATTEMPTS = 3
        private const val PEER_KEEPALIVE_INTERVAL_MS = 10_000L
        private const val PEER_KEEPALIVE_MISSES_BEFORE_DEGRADED = 3
        const val STABILITY_DURATION_MS = 20_000L
        const val STABILITY_INTERVAL_MS = 1_000L
        const val STABILITY_PROBE_TIMEOUT_MS = 900L
        const val PACKET_COUNT = 10
        const val PACKET_BYTES = 1024
        const val UDP_PUNCH_WINDOW_MS = McP2PUdpPunchPolicy.PUNCH_WINDOW_MS
        const val UDP_PUNCH_RETRY_INTERVAL_MS = McP2PUdpPunchPolicy.RETRY_INTERVAL_MS
        const val UDP_DATA_ACK_TIMEOUT_MS = McP2PUdpPunchPolicy.DATA_ACK_TIMEOUT_MS
        const val STUN_KEEPALIVE_INTERVAL_MS = McP2PUdpPunchPolicy.STUN_KEEPALIVE_INTERVAL_MS
        const val STUN_KEEPALIVE_TIMEOUT_MS = McP2PUdpPunchPolicy.STUN_KEEPALIVE_TIMEOUT_MS
        private const val CONNECT_TIMEOUT_MS = 2500
        private const val READ_TIMEOUT_MS = 5000
        private const val MAX_FRAME_CHARS = 4096
        private const val MAX_FRAME_BYTES = 60 * 1024
    }
}


internal object McP2PCandidateProbePolicy {
    data class Candidate(
        val method: String,
        val host: String,
        val port: Int,
        val isHost: Boolean = false
    ) {
        val endpoint: String get() = "$host:$port"
    }

    const val LOCAL_HOST_PROBE_WINDOW_MS = 2_000L

    fun order(hostCandidate: Candidate?, publicCandidates: List<Candidate>): List<Candidate> =
        (listOfNotNull(hostCandidate) + publicCandidates.filterNot { it.isHost })
            .distinctBy { Triple(it.method, it.host, it.port) }

    fun timeoutMs(candidate: Candidate): Long =
        if (candidate.isHost) LOCAL_HOST_PROBE_WINDOW_MS else McP2PUdpPunchPolicy.PUNCH_WINDOW_MS

    fun parseEndpoint(raw: String): InetSocketAddress {
        val separator = raw.lastIndexOf(':')
        require(separator > 0) { "Invalid selected UDP endpoint" }
        val host = raw.substring(0, separator).removePrefix("[").removeSuffix("]")
        val port = raw.substring(separator + 1).toIntOrNull()
            ?.takeIf { it in 1..65535 } ?: throw IllegalArgumentException("Invalid selected UDP port")
        return InetSocketAddress(InetAddress.getByName(host), port)
    }
}

internal object McP2PTransportSelectionPolicy {
    fun shouldCancelRemaining(candidateVerified: Boolean): Boolean = candidateVerified
}
