package ru.mailchat.ut.adapters.p2p

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import ru.mailchat.ut.adapters.UtFrameWireCodec
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.AdapterAvailability
import ru.mailchat.ut.api.AdapterContext
import ru.mailchat.ut.api.AdapterDescriptor
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.AdapterEvent
import ru.mailchat.ut.api.AdapterSendResult
import ru.mailchat.ut.api.AdapterStatus
import ru.mailchat.ut.api.DiscoveryRequest
import ru.mailchat.ut.api.DiscoveryResult
import ru.mailchat.ut.api.TransportCapabilities
import ru.mailchat.ut.api.TransportError
import ru.mailchat.ut.api.TransportErrorCode
import ru.mailchat.ut.api.TransportFamily
import ru.mailchat.ut.api.UtFrame
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Adapter over the existing authenticated direct UDP data channel.
 * Session establishment, candidate exchange and pinned-key verification remain
 * owned by the legacy MC P2P signalling/handshake layer during this migration step.
 */
class IpP2pAdapter(
    private val localNodeId: String,
    private val bridge: IpP2pSessionBridge,
    private val sessionScanIntervalMs: Long = 500L
) : ru.mailchat.ut.api.UtTransportAdapter {
    override val descriptor = AdapterDescriptor(
        adapterId = ADAPTER_ID,
        adapterVersion = 1,
        family = TransportFamily.IP_P2P,
        capabilities = TransportCapabilities(
            canSend = true,
            canReceive = true,
            supportsDiscovery = true,
            supportsPersistentSession = true,
            requiresInternet = false,
            requiresAccount = false,
            maxFrameBytes = MAX_UT_FRAME_PAYLOAD_BYTES,
            maxTransferBytes = 8L * 1024L * 1024L,
            acknowledgementLevel = AdapterAcknowledgementLevel.PEER_UT_RECEIVED,
            supportsMultiEndpointDiscovery = true
        )
    )

    private val events = MutableSharedFlow<AdapterEvent>(extraBufferCapacity = 256)
    private val registered = ConcurrentHashMap.newKeySet<String>()
    private var scope: CoroutineScope? = null
    private var scanJob: Job? = null

    init {
        require(localNodeId.isNotBlank() && localNodeId.length <= 256)
        require(sessionScanIntervalMs in 100L..5_000L)
    }

    override suspend fun initialize(context: AdapterContext) {
        if (scope == null) scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override suspend fun getStatus(): AdapterStatus {
        val available = bridge.authenticatedSessions().isNotEmpty()
        return AdapterStatus(
            if (available) AdapterAvailability.AVAILABLE else AdapterAvailability.UNAVAILABLE,
            System.currentTimeMillis()
        )
    }

    override suspend fun discover(request: DiscoveryRequest): DiscoveryResult {
        val sessions = bridge.authenticatedSessions()
            .filter { request.targetNodeId == null || it.peerNodeId == request.targetNodeId }
        return if (sessions.isEmpty()) DiscoveryResult.NoEndpoints else DiscoveryResult.Found(
            sessions.sortedWith(compareByDescending<IpP2pSession> { it.isPrimary }.thenBy { it.sessionId })
                .map { session ->
                    AdapterEndpoint(ADAPTER_ID, session.sessionId, session.peerAddress, priority = if (session.isPrimary) 1 else 0)
                }
        )
    }

    override suspend fun startReceiving() {
        val activeScope = checkNotNull(scope) { "IpP2pAdapter is not initialized" }
        if (scanJob?.isActive == true) return
        scanJob = activeScope.launch {
            while (true) {
                val sessions = try {
                    bridge.authenticatedSessions()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    events.emit(AdapterEvent.Diagnostic("p2p_session_scan_failed", mapOf("error" to error.javaClass.simpleName)))
                    delay(sessionScanIntervalMs)
                    continue
                }
                val liveIds = sessions.mapTo(HashSet()) { it.sessionId }
                registered.toList().filterNot(liveIds::contains).forEach { sessionId ->
                    runCatching { bridge.unregisterHandler(sessionId) }
                    registered.remove(sessionId)
                }
                sessions.forEach { session ->
                    // Re-register idempotently: MC may clear/recreate a data channel
                    // with the same session ID after a peer reconnect or handshake retry.
                    val accepted = try {
                        bridge.registerHandler(session.sessionId) { kind, messageId, payload ->
                            receive(session, kind, messageId, payload)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        events.emit(AdapterEvent.Diagnostic("p2p_handler_register_failed", mapOf("error" to error.javaClass.simpleName)))
                        false
                    }
                    if (accepted) registered.add(session.sessionId)
                    else registered.remove(session.sessionId)
                }
                delay(sessionScanIntervalMs)
            }
        }
    }

    override suspend fun stopReceiving() {
        scanJob?.cancelAndJoin()
        scanJob = null
        registered.toList().forEach { sessionId ->
            runCatching { bridge.unregisterHandler(sessionId) }
        }
        registered.clear()
    }

    override suspend fun send(endpoint: AdapterEndpoint, frame: UtFrame): AdapterSendResult {
        if (endpoint.adapterId != ADAPTER_ID || endpoint.endpointId.isBlank() ||
            frame.senderNodeId != localNodeId
        ) return AdapterSendResult.Rejected(
            TransportError(TransportErrorCode.SECURITY_REJECTED, "P2P endpoint/frame mismatch")
        )
        val session = bridge.authenticatedSessions().firstOrNull { it.sessionId == endpoint.endpointId }
            ?: return AdapterSendResult.Rejected(
                TransportError(TransportErrorCode.TARGET_UNREACHABLE, "Authenticated P2P session is unavailable")
            )
        if (session.peerNodeId != frame.recipientNodeId ||
            !session.peerAddress.equals(endpoint.opaqueAddress, true)
        ) return AdapterSendResult.Rejected(
            TransportError(TransportErrorCode.SECURITY_REJECTED, "P2P peer identity does not match endpoint")
        )
        if (frame.payload.size > MAX_UT_FRAME_PAYLOAD_BYTES) return AdapterSendResult.Rejected(
            TransportError(TransportErrorCode.TOO_LARGE, "P2P UT frame exceeds UDP adapter limit")
        )
        val trace = mapOf(
            "transferId" to frame.transferId.value, "frameId" to frame.frameId,
            "sessionId" to session.sessionId, "chunkIndex" to frame.chunkIndex.toString(),
            "chunkCount" to frame.chunkCount.toString(), "bytes" to frame.payload.size.toString()
        )
        events.emit(AdapterEvent.Diagnostic("p2p_ut_frame_send_started", trace))
        return try {
            val sent = bridge.send(
                session.sessionId, KIND_FRAME, stableMessageId(frame.frameId), UtFrameWireCodec.encode(frame)
            )
            events.emit(AdapterEvent.Diagnostic(
                if (sent) "p2p_ut_frame_send_acked" else "p2p_ut_frame_send_rejected",
                trace + ("result" to if (sent) "ACKED" else "NOT_ACKED")
            ))
            if (sent) AdapterSendResult.Accepted(frame.frameId)
            else AdapterSendResult.Rejected(
                TransportError(TransportErrorCode.TEMPORARY, "P2P frame was not acknowledged by peer adapter")
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("p2p_ut_frame_send_failed", trace + ("reason" to error.javaClass.simpleName)))
            AdapterSendResult.Rejected(
                TransportError(TransportErrorCode.TEMPORARY, "P2P direct send failed")
            )
        }
    }

    override suspend fun cancel(frameId: String): Boolean = false

    override suspend fun sendReceipt(
        endpoint: AdapterEndpoint,
        frameId: String,
        level: AdapterAcknowledgementLevel
    ): Boolean {
        if (endpoint.adapterId != ADAPTER_ID || level != AdapterAcknowledgementLevel.PEER_UT_RECEIVED) return false
        val session = bridge.authenticatedSessions().firstOrNull { it.sessionId == endpoint.endpointId }
            ?: return false
        if (!session.peerAddress.equals(endpoint.opaqueAddress, true)) return false
        if (!frameId.matches(Regex("[A-Za-z0-9._:-]{1,256}"))) return false
        val payload = JsonObject().apply {
            addProperty("frameId", frameId)
            addProperty("level", level.name)
            addProperty("senderNodeId", localNodeId)
            addProperty("recipientNodeId", session.peerNodeId)
        }.let(Gson()::toJson).toByteArray(Charsets.UTF_8)
        events.emit(AdapterEvent.Diagnostic(
            "p2p_ut_receipt_send_started",
            mapOf("frameId" to frameId, "sessionId" to session.sessionId, "level" to level.name)
        ))
        return try {
            val sent = bridge.send(
                session.sessionId, KIND_RECEIPT, stableMessageId("receipt:$frameId:$level"), payload
            )
            events.emit(AdapterEvent.Diagnostic(
                if (sent) "p2p_ut_receipt_send_acked" else "p2p_ut_receipt_send_failed",
                mapOf("frameId" to frameId, "sessionId" to session.sessionId, "level" to level.name,
                    "result" to if (sent) "ACKED" else "NOT_ACKED")
            ))
            sent
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic(
                "p2p_ut_receipt_send_failed",
                mapOf("frameId" to frameId, "sessionId" to session.sessionId, "level" to level.name,
                    "reason" to error.javaClass.simpleName)
            ))
            false
        }
    }

    override fun observeEvents(): Flow<AdapterEvent> = events

    override suspend fun shutdown() {
        stopReceiving()
        scope?.cancel()
        scope = null
    }

    private suspend fun receive(
        session: IpP2pSession,
        kind: String,
        messageId: String,
        payload: ByteArray
    ): Boolean {
        return try {
            when (kind) {
            KIND_FRAME -> {
                val frame = UtFrameWireCodec.decode(payload)
                if (messageId != stableMessageId(frame.frameId) ||
                    frame.senderNodeId != session.peerNodeId || frame.recipientNodeId != localNodeId
                ) {
                    return false
                }
                events.emit(AdapterEvent.Diagnostic(
                    "p2p_ut_frame_received",
                    mapOf(
                        "transferId" to frame.transferId.value, "frameId" to frame.frameId,
                        "sessionId" to session.sessionId, "chunkIndex" to frame.chunkIndex.toString(),
                        "chunkCount" to frame.chunkCount.toString(), "bytes" to frame.payload.size.toString(),
                        "result" to "VALIDATED"
                    )
                ))
                events.emit(
                    AdapterEvent.IncomingFrame(
                        AdapterEndpoint(ADAPTER_ID, session.sessionId, session.peerAddress),
                        frame
                    )
                )
                true
            }
            KIND_RECEIPT -> {
                val json = JsonParser.parseString(String(payload, Charsets.UTF_8)).asJsonObject
                if (json.get("senderNodeId")?.asString != session.peerNodeId ||
                    json.get("recipientNodeId")?.asString != localNodeId
                ) return false
                val frameId = json.get("frameId")?.asString.orEmpty()
                val level = runCatching {
                    AdapterAcknowledgementLevel.valueOf(json.get("level")?.asString.orEmpty())
                }.getOrNull() ?: return false
                if (!frameId.matches(Regex("[A-Za-z0-9._:-]{1,256}")) ||
                    level != AdapterAcknowledgementLevel.PEER_UT_RECEIVED ||
                    messageId != stableMessageId("receipt:$frameId:$level")
                ) return false
                events.emit(AdapterEvent.Diagnostic(
                    "p2p_ut_receipt_received",
                    mapOf("frameId" to frameId, "sessionId" to session.sessionId, "level" to level.name)
                ))
                events.emit(AdapterEvent.ReceiptObserved(frameId, level))
                true
            }
            else -> false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("p2p_ut_frame_rejected", mapOf("error" to error.javaClass.simpleName)))
            false
        }
    }

    private fun stableMessageId(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return "ut-" + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    companion object {
        const val ADAPTER_ID = "p2p.ip"
        const val KIND_FRAME = "ut_frame"
        const val KIND_RECEIPT = "ut_receipt"
        const val MAX_UT_FRAME_PAYLOAD_BYTES = 24 * 1024
    }
}
