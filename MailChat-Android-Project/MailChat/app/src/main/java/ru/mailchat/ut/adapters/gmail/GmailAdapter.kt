package ru.mailchat.ut.adapters.gmail

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withTimeoutOrNull
import ru.mailchat.app.GmailTransport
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
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Gmail UT adapter over the existing MC Gmail envelope and sync owner.
 * Incoming envelopes are handed in by the existing MC History pipeline after
 * MC signature verification. It owns no second mailbox cursor or polling worker.
 */
class GmailAdapter(
    private val localNodeId: String,
    private val tokenProvider: GmailAccessTokenProvider,
    private val gateway: GmailUtGateway,
    private val peerIdentityResolver: GmailPeerIdentityResolver,
    private val messageLifecycle: GmailMessageLifecycle = GmailMessageLifecycle { _, _ -> }
) : ru.mailchat.ut.api.UtTransportAdapter {
    override val descriptor = AdapterDescriptor(
        adapterId = ADAPTER_ID,
        adapterVersion = 1,
        family = TransportFamily.MAIL,
        capabilities = TransportCapabilities(
            canSend = true,
            canReceive = true,
            supportsDiscovery = false,
            supportsPersistentSession = false,
            requiresInternet = true,
            requiresAccount = true,
            // 512 bytes are reserved by FrameFragmenter for the UT envelope.
            // This makes the complete Gmail payload fit into exactly one email.
            maxFrameBytes = MAX_FRAME_BYTES,
            maxTransferBytes = MAX_TRANSFER_BYTES,
            acknowledgementLevel = AdapterAcknowledgementLevel.SERVICE_ACCEPTED
        )
    )

    private val events = MutableSharedFlow<AdapterEvent>(replay = 64, extraBufferCapacity = 128)
    // New Gmail transfers are single-frame/single-email. Keep transfer-level
    // grouping only to safely consume legacy multi-frame deliveries already in History.
    private val pendingMessageIds = ConcurrentHashMap<String, MutableSet<String>>()
    private val pendingCreatedAtMs = ConcurrentHashMap<String, Long>()
    private val persistenceWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    init {
        require(localNodeId.isNotBlank() && localNodeId.length <= 256)
    }

    override suspend fun initialize(context: AdapterContext) = Unit
    override suspend fun startReceiving() = Unit
    override suspend fun stopReceiving() = Unit

    override suspend fun getStatus(): AdapterStatus = try {
        tokenProvider.accessToken()
        AdapterStatus(AdapterAvailability.AVAILABLE, System.currentTimeMillis())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        val mapped = mapError(error)
        AdapterStatus(
            if (mapped.code == TransportErrorCode.AUTH_REQUIRED)
                AdapterAvailability.AUTH_REQUIRED else AdapterAvailability.DEGRADED,
            System.currentTimeMillis(),
            mapped
        )
    }

    override suspend fun discover(request: DiscoveryRequest): DiscoveryResult = DiscoveryResult.Unsupported

    override suspend fun send(endpoint: AdapterEndpoint, frame: UtFrame): AdapterSendResult {
        if (endpoint.adapterId != ADAPTER_ID ||
            endpoint.endpointId != frame.recipientNodeId ||
            !endpoint.opaqueAddress.matches(EMAIL_PATTERN) ||
            frame.senderNodeId != localNodeId ||
            frame.chunkCount != 1 || frame.chunkIndex != 0
        ) {
            return AdapterSendResult.Rejected(
                TransportError(TransportErrorCode.SECURITY_REJECTED, "Gmail endpoint/frame identity mismatch")
            )
        }
        if (frame.payload.size > MAX_FRAME_BYTES) {
            return AdapterSendResult.Rejected(
                TransportError(TransportErrorCode.TOO_LARGE, "Gmail UT frame exceeds adapter limit")
            )
        }
        return try {
            val token = tokenProvider.accessToken()
            val id = gateway.sendFrame(token, endpoint.opaqueAddress, frame)
            if (id.isBlank()) throw IOException("Gmail returned an empty message ID")
            finalizeSentMessage(token, id)
            AdapterSendResult.Accepted(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AdapterSendResult.Rejected(mapError(error))
        }
    }

    override suspend fun cancel(frameId: String): Boolean = false

    override suspend fun onIncomingPersisted(endpoint: AdapterEndpoint, frame: UtFrame) {
        if (endpoint.adapterId != ADAPTER_ID || endpoint.endpointId != frame.senderNodeId ||
            frame.recipientNodeId != localNodeId ||
            trustedNodeForAddress(endpoint.opaqueAddress) != frame.senderNodeId
        ) return

        val key = transferKey(frame.senderNodeId, frame.transferId.value)
        val createdAtMs = pendingCreatedAtMs[key]
        if (createdAtMs == null || createdAtMs != frame.createdAtMs) {
            persistenceWaiters[key]?.complete(false)
            events.emit(AdapterEvent.Diagnostic("gmail_incoming_finalize_missing_transfer"))
            return
        }
        val pendingIds = pendingMessageIds[key]
        if (pendingIds == null) {
            persistenceWaiters[key]?.complete(false)
            events.emit(AdapterEvent.Diagnostic("gmail_incoming_finalize_missing_message_ids"))
            return
        }
        val messageIds = synchronized(pendingIds) { pendingIds.toList() }
        if (messageIds.isEmpty()) {
            persistenceWaiters[key]?.complete(false)
            events.emit(AdapterEvent.Diagnostic("gmail_incoming_finalize_missing_message_ids"))
            return
        }
        val token = try {
            tokenProvider.accessToken()
        } catch (cancelled: CancellationException) {
            persistenceWaiters[key]?.complete(false)
            throw cancelled
        } catch (error: Exception) {
            persistenceWaiters[key]?.complete(false)
            events.emit(AdapterEvent.Diagnostic("gmail_incoming_finalize_auth_failed", mapOf("error" to error.javaClass.simpleName)))
            return
        }
        try {
            // Local mailbox bookkeeping follows durable UT Inbox commit; it is not a peer ACK.
            messageLifecycle.onPersisted(token, messageIds)
            synchronized(pendingIds) {
                messageIds.forEach(pendingIds::remove)
                if (pendingIds.isEmpty()) {
                    pendingMessageIds.remove(key, pendingIds)
                    pendingCreatedAtMs.remove(key, createdAtMs)
                }
            }
            persistenceWaiters[key]?.complete(true)
        } catch (cancelled: CancellationException) {
            persistenceWaiters[key]?.complete(false)
            throw cancelled
        } catch (error: Exception) {
            persistenceWaiters[key]?.complete(false)
            events.emit(AdapterEvent.Diagnostic("gmail_message_finalize_failed", mapOf("error" to error.javaClass.simpleName)))
        }
    }

    /** Called by MC History only after the signed MC envelope has been verified and decoded. */
    suspend fun acceptIncomingFrame(
        endpoint: AdapterEndpoint,
        frame: UtFrame,
        gmailMessageId: String
    ): Boolean {
        if (gmailMessageId.isBlank() || endpoint.adapterId != ADAPTER_ID ||
            endpoint.endpointId != frame.senderNodeId ||
            frame.recipientNodeId != localNodeId ||
            trustedNodeForAddress(endpoint.opaqueAddress) != frame.senderNodeId
        ) return false

        val transferKey = transferKey(frame.senderNodeId, frame.transferId.value)
        val existingCreatedAt = pendingCreatedAtMs.putIfAbsent(transferKey, frame.createdAtMs)
        if (existingCreatedAt != null && existingCreatedAt != frame.createdAtMs) return false
        val pending = pendingMessageIds.computeIfAbsent(transferKey) { ConcurrentHashMap.newKeySet() }
        synchronized(pending) { pending.add(gmailMessageId) }
        persistenceWaiters.computeIfAbsent(transferKey) { CompletableDeferred() }
        events.emit(AdapterEvent.IncomingFrame(endpoint, frame))
        return true
    }

    /**
     * Waits for the complete transfer's Inbox commit and MC mailbox handoff.
     * Call once per transfer after all UT fragments in the current History batch
     * have been submitted to the adapter.
     */
    suspend fun awaitDurablePersistence(
        senderNodeId: String,
        frameId: String,
        timeoutMs: Long = 10_000L
    ): Boolean {
        val transferId = transferIdFromFrameId(frameId) ?: return false
        val transferKey = transferKey(senderNodeId, transferId)
        val waiter = persistenceWaiters[transferKey] ?: return false
        return try {
            withTimeoutOrNull(timeoutMs) { waiter.await() } ?: false
        } finally {
            if (waiter.isCompleted) persistenceWaiters.remove(transferKey, waiter)
        }
    }

    override fun observeEvents(): Flow<AdapterEvent> = events

    override suspend fun shutdown() {
        pendingMessageIds.clear()
        pendingCreatedAtMs.clear()
        persistenceWaiters.values.forEach { it.complete(false) }
        persistenceWaiters.clear()
        tokenProvider.closeIfPossible()
    }

    private suspend fun finalizeSentMessage(token: String, gmailMessageId: String) {
        try {
            messageLifecycle.onSent(token, gmailMessageId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("gmail_sent_message_finalize_failed", mapOf("error" to error.javaClass.simpleName)))
        }
    }

    private fun trustedNodeForAddress(address: String): String? =
        runCatching { peerIdentityResolver.nodeIdForAddress(address) }.getOrNull()

    private fun transferIdFromFrameId(frameId: String): String? {
        val match = TRANSFER_FRAME_PATTERN.matchEntire(frameId) ?: return null
        return match.groupValues[1].takeIf { it.isNotBlank() }
    }

    private fun transferKey(senderNodeId: String, transferId: String): String =
        "$senderNodeId\u0000$transferId"

    private fun mapError(error: Exception): TransportError = when (error) {
        is GmailAuthenticationException ->
            TransportError(TransportErrorCode.AUTH_REQUIRED, "Google account authorization required")
        is GmailTransport.GmailApiException -> when {
            error.statusCode == 401 || (error.statusCode == 403 && error.responseBody.contains("insufficient", true)) ->
                TransportError(TransportErrorCode.AUTH_REQUIRED, "Gmail authorization required")
            error.statusCode == 429 || error.retryAfterSeconds != null ->
                TransportError(TransportErrorCode.RATE_LIMITED, "Gmail rate limit", error.retryAfterSeconds?.times(1000L))
            error.statusCode >= 500 ->
                TransportError(TransportErrorCode.TEMPORARY, "Gmail service temporarily unavailable")
            error.statusCode == 404 ->
                TransportError(TransportErrorCode.TARGET_UNREACHABLE, "Gmail endpoint not found")
            else -> TransportError(TransportErrorCode.INTERNAL, "Gmail API request failed")
        }
        is IOException -> TransportError(TransportErrorCode.TEMPORARY, "Gmail network request failed")
        else -> TransportError(TransportErrorCode.INTERNAL, "Gmail adapter operation failed")
    }

    private fun GmailAccessTokenProvider.closeIfPossible() {
        (this as? AutoCloseable)?.close()
    }

    companion object {
        const val ADAPTER_ID = "gmail"
        // FrameFragmenter reserves 512 bytes; the resulting maximum payload
        // is exactly 2,100,000 bytes and therefore remains a single Gmail email.
        const val MAX_FRAME_BYTES = 2_100_512
        const val MAX_TRANSFER_BYTES = 2_100_512L
        private val EMAIL_PATTERN = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
        fun expectedMcMessageId(frameId: String): String =
            java.util.UUID.nameUUIDFromBytes(frameId.toByteArray(Charsets.UTF_8)).toString()
        private val TRANSFER_FRAME_PATTERN = Regex("^(.+)-[0-9]{4}$")
    }
}
