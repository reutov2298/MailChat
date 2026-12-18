package ru.mailchat.ut.adapters.gmail

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withTimeoutOrNull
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
import ru.mailchat.app.GmailTransport
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Gmail UT adapter over the existing MC Gmail envelope and sync owner.
 * Incoming envelopes are handed in by the existing MC History pipeline after
 * MC signature verification. This adapter does not create a second mailbox
 * cursor, label, full-sync worker or Gmail polling loop.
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
            maxFrameBytes = MAX_FRAME_BYTES,
            maxTransferBytes = MAX_TRANSFER_BYTES,
            acknowledgementLevel = AdapterAcknowledgementLevel.SERVICE_ACCEPTED
        )
    )

    private val events = MutableSharedFlow<AdapterEvent>(replay = 64, extraBufferCapacity = 128)
    private val pendingMessageIds = ConcurrentHashMap<String, MutableSet<String>>()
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
        if (!isTrustedEndpoint(endpoint, frame.recipientNodeId) || frame.senderNodeId != localNodeId) {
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
            try {
                messageLifecycle.onSent(token, id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                events.emit(AdapterEvent.Diagnostic("gmail_outgoing_frame_finalize_failed", mapOf("error" to error.javaClass.simpleName)))
            }
            AdapterSendResult.Accepted(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AdapterSendResult.Rejected(mapError(error))
        }
    }

    override suspend fun cancel(frameId: String): Boolean = false

    override suspend fun sendReceipt(
        endpoint: AdapterEndpoint,
        frameId: String,
        level: AdapterAcknowledgementLevel
    ): Boolean {
        if (level != AdapterAcknowledgementLevel.PEER_UT_RECEIVED ||
            !isTrustedEndpoint(endpoint, endpoint.endpointId) ||
            !frameId.matches(FRAME_ID_PATTERN)
        ) return false

        val token = try {
            tokenProvider.accessToken()
        } catch (cancelled: CancellationException) {
            persistenceWaiters[frameId]?.complete(false)
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("gmail_receipt_auth_failed", mapOf("error" to error.javaClass.simpleName)))
            persistenceWaiters[frameId]?.complete(false)
            return false
        }

        // UtRuntime calls this method only after the complete frame is durable in
        // Inbox. Finalize every matching Gmail History ID before advancing the
        // sender's receipt, but do not let a mailbox-label failure erase the
        // durable UT copy or suppress a valid peer receipt.
        val pendingIds = pendingMessageIds[frameId]
        val messageIds = pendingIds?.toList().orEmpty()
        var finalized = true
        if (messageIds.isNotEmpty()) {
            try {
                messageLifecycle.onPersisted(token, messageIds)
                messageIds.forEach { pendingIds?.remove(it) }
                if (pendingIds?.isEmpty() == true) pendingMessageIds.remove(frameId, pendingIds)
            } catch (cancelled: CancellationException) {
                persistenceWaiters.remove(frameId)?.complete(false)
                throw cancelled
            } catch (error: Exception) {
                finalized = false
                events.emit(AdapterEvent.Diagnostic("gmail_message_finalize_failed", mapOf("error" to error.javaClass.simpleName)))
            }
        }
        persistenceWaiters[frameId]?.complete(finalized)

        return try {
            val id = gateway.sendReceipt(
                token, endpoint.opaqueAddress, localNodeId, endpoint.endpointId, frameId, level
            )
            if (id.isBlank()) {
                false
            } else {
                try {
                    messageLifecycle.onSent(token, id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    events.emit(AdapterEvent.Diagnostic("gmail_outgoing_receipt_finalize_failed", mapOf("error" to error.javaClass.simpleName)))
                }
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("gmail_receipt_send_failed", mapOf("error" to error.javaClass.simpleName)))
            false
        }
    }

    /**
     * Called by the existing MC Gmail History pipeline only after the signed MC
     * envelope has been verified and its UT frame decoded.
     */
    suspend fun acceptIncomingFrame(
        endpoint: AdapterEndpoint,
        frame: UtFrame,
        gmailMessageId: String
    ): Boolean {
        if (gmailMessageId.isBlank() || endpoint.adapterId != ADAPTER_ID ||
            endpoint.endpointId != frame.senderNodeId ||
            frame.recipientNodeId != localNodeId ||
            peerIdentityResolver.nodeIdForAddress(endpoint.opaqueAddress) != frame.senderNodeId
        ) return false
        pendingMessageIds.computeIfAbsent(frame.frameId) { ConcurrentHashMap.newKeySet() }
            .add(gmailMessageId)
        persistenceWaiters.computeIfAbsent(frame.frameId) { CompletableDeferred() }
        events.emit(AdapterEvent.IncomingFrame(endpoint, frame))
        return true
    }

    /**
     * Waits until UtRuntime has committed the complete transfer and invoked the
     * post-persist mailbox callback. History must not advance its cursor before
     * this handoff completes.
     */
    suspend fun awaitDurablePersistence(frameId: String, timeoutMs: Long = 45_000L): Boolean {
        require(frameId.matches(FRAME_ID_PATTERN))
        val waiter = persistenceWaiters[frameId] ?: return false
        return try {
            withTimeoutOrNull(timeoutMs) { waiter.await() } ?: false
        } finally {
            persistenceWaiters.remove(frameId, waiter)
        }
    }

    /** Called by the same MC History pipeline after its signed receipt envelope is verified. */
    suspend fun acceptReceipt(
        endpoint: AdapterEndpoint,
        senderNodeId: String,
        recipientNodeId: String,
        frameId: String,
        level: AdapterAcknowledgementLevel
    ): Boolean {
        if (endpoint.adapterId != ADAPTER_ID || endpoint.endpointId != senderNodeId ||
            recipientNodeId != localNodeId || !frameId.matches(FRAME_ID_PATTERN) ||
            level != AdapterAcknowledgementLevel.PEER_UT_RECEIVED ||
            peerIdentityResolver.nodeIdForAddress(endpoint.opaqueAddress) != senderNodeId
        ) return false
        events.emit(AdapterEvent.ReceiptObserved(frameId, level))
        return true
    }

    override fun observeEvents(): Flow<AdapterEvent> = events

    override suspend fun shutdown() {
        pendingMessageIds.clear()
        persistenceWaiters.values.forEach { it.complete(false) }
        persistenceWaiters.clear()
        tokenProvider.closeIfPossible()
    }

    private fun isTrustedEndpoint(endpoint: AdapterEndpoint, expectedNodeId: String): Boolean =
        endpoint.adapterId == ADAPTER_ID &&
            endpoint.endpointId == expectedNodeId &&
            endpoint.opaqueAddress.isNotBlank() &&
            peerIdentityResolver.nodeIdForAddress(endpoint.opaqueAddress) == expectedNodeId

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
        const val MAX_FRAME_BYTES = 1024 * 1024
        const val MAX_TRANSFER_BYTES = 8L * 1024L * 1024L
        fun expectedMcMessageId(frameId: String): String =
            java.util.UUID.nameUUIDFromBytes(frameId.toByteArray(Charsets.UTF_8)).toString()
        private val FRAME_ID_PATTERN = Regex("[A-Za-z0-9._:-]{1,256}")
    }
}
