package ru.mailchat.ut.adapters.gmail

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtHistoryChanges
import ru.mailchat.ut.api.UtIncomingEnvelope
import ru.mailchat.ut.api.UtMailboxProfile
import ru.mailchat.ut.api.UtMessageMetadata
import ru.mailchat.ut.api.UtOwnProfile
import ru.mailchat.ut.api.UtFrame
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Gmail UT adapter over the existing MC Gmail envelope and sync owner.
 * Incoming envelopes are handed in by the existing MC History pipeline after
 * MC signature verification. It owns no second mailbox cursor or polling worker.
 */
class GmailAdapterException(
    val statusCode: Int,
    val responseBody: String,
    val retryAfterSeconds: Long?
) : IllegalStateException("Gmail adapter HTTP $statusCode: ${responseBody.take(300)}")

private class GmailTokenException(cause: Exception) : Exception(cause)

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
    // Duplicate Gmail deliveries are grouped by transferId so one successful
    // MC Inbox commit can finalize all corresponding History IDs together.
    private val pendingMessageIds = ConcurrentHashMap<String, MutableSet<String>>()
    private val pendingCreatedAtMs = ConcurrentHashMap<String, Long>()
    private val persistenceWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    init {
        require(localNodeId.isNotBlank() && localNodeId.length <= 256)
    }

    private suspend fun <T> withGmailToken(block: (String) -> T): T = withContext(Dispatchers.IO) {
        val token = try {
            tokenProvider.accessToken()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw GmailTokenException(error)
        }
        try {
            block(token)
        } catch (error: GmailTransport.GmailApiException) {
            if (error.statusCode != 401) {
                throw GmailAdapterException(error.statusCode, error.responseBody, error.retryAfterSeconds)
            }
            val refreshed = try {
                tokenProvider.accessToken(forceRefresh = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (refreshError: Exception) {
                throw GmailTokenException(refreshError)
            }
            try {
                block(refreshed)
            } catch (retryError: GmailTransport.GmailApiException) {
                throw GmailAdapterException(retryError.statusCode, retryError.responseBody, retryError.retryAfterSeconds)
            }
        }
    }

    suspend fun profile(): UtMailboxProfile =
        withGmailToken(gateway::profile).let { UtMailboxProfile(it.email, it.historyId) }
    suspend fun ownProfile(): UtOwnProfile =
        withGmailToken(gateway::ownProfile).let { UtOwnProfile(it.name, it.photoUrl) }
    suspend fun ensureMcLabel(): String = withGmailToken(gateway::ensureMcLabel)
    suspend fun history(startHistoryId: String): UtHistoryChanges =
        withGmailToken { gateway.history(it, startHistoryId) }.let {
            UtHistoryChanges(it.historyId, it.messageIds, it.deletedMessageIds)
        }
    suspend fun getMessages(ids: List<String>): List<UtIncomingEnvelope> =
        withGmailToken { gateway.getMessages(it, ids) }.map { it.toUtIncomingEnvelope() }
    private fun GmailTransport.RemoteMessage.toUtIncomingEnvelope() = UtIncomingEnvelope(
        id = id,
        threadId = threadId,
        from = from,
        to = to,
        subject = subject,
        body = body,
        internalDate = internalDate,
        spam = spam,
        headers = headers,
        senderName = senderName,
        mimeTypes = mimeTypes,
        trashed = trashed,
        deliveryStatusText = deliveryStatusText,
        embeddedMessageId = embeddedMessageId,
        isDeliveryStatusNotification = isDeliveryStatusNotification
    )

    private fun GmailTransport.RemoteMetadata.toUtMessageMetadata() = UtMessageMetadata(
        id = id,
        threadId = threadId,
        from = from,
        headers = headers,
        trashed = trashed
    )

    suspend fun getMessageMetadata(
        id: String,
        requestedHeaders: List<String> = listOf(
            "From", "To", "Message-ID",
            "X-MC-Protocol", "X-MC-Message-ID", "X-MC-Message-Type", "X-MC-Sender",
            "X-MC-Recipient", "X-MC-Signature", "X-MC-Public-Key"
        )
    ): UtMessageMetadata =
        withGmailToken { gateway.getMessageMetadata(it, id, requestedHeaders) }.toUtMessageMetadata()

    suspend fun list(
        query: String,
        max: Int = 50,
        excludeIds: Set<String> = emptySet()
    ): List<UtIncomingEnvelope> =
        withGmailToken { gateway.list(it, query, max, excludeIds) }.map { it.toUtIncomingEnvelope() }
    suspend fun labelIncoming(messageId: String, labelId: String): String =
        withGmailToken { gateway.labelIncoming(it, messageId, labelId) }

    fun configureDiagnostics(
        onRequestStarted: () -> Unit,
        onServerRequest: (String) -> Unit,
        onDiagnostic: (String) -> Unit
    ) = gateway.configureDiagnostics(onRequestStarted, onServerRequest, onDiagnostic)

    fun quotaCooldownRemainingMs(): Long = gateway.quotaCooldownRemainingMs()

    override suspend fun initialize(context: AdapterContext) = Unit
    override suspend fun startReceiving() = Unit
    override suspend fun stopReceiving() = Unit

    override suspend fun getStatus(): AdapterStatus = withContext(Dispatchers.IO) {
        try {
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
            val id = withGmailToken { gateway.sendFrame(it, endpoint.opaqueAddress, frame) }
            if (id.isBlank()) throw IOException("Gmail returned an empty message ID")
            finalizeSentMessage(id)
            AdapterSendResult.Accepted(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: GmailAdapterException) {
            if (error.statusCode >= 500) {
                AdapterSendResult.Rejected(
                    TransportError(
                        TransportErrorCode.AMBIGUOUS,
                        "Gmail send outcome is unknown; automatic retry is disabled to prevent duplicate email"
                    )
                )
            } else {
                AdapterSendResult.Rejected(mapError(error))
            }
        } catch (error: IOException) {
            AdapterSendResult.Rejected(
                TransportError(
                    TransportErrorCode.AMBIGUOUS,
                    "Gmail send outcome is unknown; automatic retry is disabled to prevent duplicate email"
                )
            )
        } catch (error: Exception) {
            AdapterSendResult.Rejected(mapError(error))
        }
    }

    override suspend fun cancel(frameId: String): Boolean = false

    /**
     * Converts one already signature-verified MC Gmail envelope into the UT
     * frame contract. Gmail owns its one-email/one-transfer framing here.
     */
    suspend fun acceptVerifiedIncomingPayload(
        senderAddress: String,
        senderNodeId: String,
        transferId: TransferId,
        createdAtMs: Long,
        payload: ByteArray,
        gmailMessageId: String
    ): Boolean {
        if (senderAddress.isBlank() || senderNodeId.isBlank() || createdAtMs <= 0L ||
            payload.isEmpty() || payload.size > MAX_SIGNED_PAYLOAD_TEXT_BYTES
        ) return false
        val signedTransportText = String(payload, Charsets.UTF_8)
        if (!signedTransportText.toByteArray(Charsets.UTF_8).contentEquals(payload)) return false
        val framePayload = runCatching {
            GmailTransport.decodeUtFramePayload("ut_payload", signedTransportText)
        }.getOrNull() ?: return false
        if (framePayload.isEmpty() || framePayload.size > MAX_FRAME_BYTES) return false
        val frame = UtFrame(
            protocolVersion = 1,
            transferId = transferId,
            frameId = "${transferId.value}-0000",
            senderNodeId = senderNodeId,
            recipientNodeId = localNodeId,
            createdAtMs = createdAtMs,
            expiresAtMs = maxOf(createdAtMs + 24L * 60L * 60L * 1000L, System.currentTimeMillis() + 60_000L),
            chunkIndex = 0,
            chunkCount = 1,
            payload = framePayload
        )
        val endpoint = AdapterEndpoint(ADAPTER_ID, senderNodeId, senderAddress)
        return acceptIncomingFrame(endpoint, frame, gmailMessageId)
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
            frame.chunkCount != 1 || frame.chunkIndex != 0 ||
            frame.payload.isEmpty() || frame.payload.size > MAX_FRAME_BYTES ||
            trustedNodeForAddress(endpoint.opaqueAddress) != frame.senderNodeId
        ) return false

        val transferKey = transferKey(frame.senderNodeId, frame.transferId.value)
        val existingCreatedAt = pendingCreatedAtMs.putIfAbsent(transferKey, frame.createdAtMs)
        if (existingCreatedAt != null && existingCreatedAt != frame.createdAtMs) return false
        val pending = pendingMessageIds.computeIfAbsent(transferKey) { ConcurrentHashMap.newKeySet() }
        synchronized(pending) { pending.add(gmailMessageId) }
        val pendingIds = synchronized(pending) { pending.toList() }
        withContext(Dispatchers.IO) {
            messageLifecycle.onTransferPending(frame.senderNodeId, frame.transferId.value, pendingIds)
        }
        persistenceWaiters.computeIfAbsent(transferKey) { CompletableDeferred() }
        events.emit(AdapterEvent.IncomingFrame(endpoint, frame))
        return true
    }

    /**
     * Finalizes the Gmail History IDs only after MC has committed the imported
     * transfer. This is local mailbox bookkeeping, not a peer acknowledgement.
     */
    suspend fun markIncomingPersisted(senderNodeId: String, transferId: TransferId): Boolean {
        val key = transferKey(senderNodeId, transferId.value)
        val pending = pendingMessageIds[key]
        val createdAtMs = pendingCreatedAtMs[key]
        val inMemoryIds = pending?.let { synchronized(it) { it.toList() } }.orEmpty()
        val recoveredIds = if (inMemoryIds.isEmpty()) {
            withContext(Dispatchers.IO) {
                messageLifecycle.pendingMessageIds(senderNodeId, transferId.value)
            }
        } else emptyList()
        val messageIds = (inMemoryIds + recoveredIds).distinct()
        val effectiveCreatedAtMs = createdAtMs ?: System.currentTimeMillis()
        if (messageIds.isEmpty()) {
            val alreadyFinalized = withContext(Dispatchers.IO) {
                messageLifecycle.isTransferPersisted(senderNodeId, transferId.value)
            }
            if (alreadyFinalized) {
                persistenceWaiters[key]?.complete(true)
                events.emit(AdapterEvent.Diagnostic("gmail_message_finalize_already_committed"))
                return true
            }
            persistenceWaiters[key]?.complete(false)
            events.emit(AdapterEvent.Diagnostic(
                "gmail_message_finalize_missing_transfer_metadata",
                mapOf("senderNodeId" to senderNodeId, "transferId" to transferId.value)
            ))
            return false
        }
        return try {
            var labelId = ensureMcLabel()
            messageIds.forEach { gmailMessageId ->
                try {
                    labelId = labelIncoming(gmailMessageId, labelId)
                } catch (error: GmailAdapterException) {
                    // A message deleted between History and finalization is already gone;
                    // all other failures keep the History ID pending for a later retry.
                    if (error.statusCode != 404) throw error
                }
            }
            withContext(Dispatchers.IO) {
                messageLifecycle.onTransferPersisted(senderNodeId, transferId.value, messageIds, labelId)
            }
            if (pending != null) {
                synchronized(pending) {
                    messageIds.forEach(pending::remove)
                    if (pending.isEmpty()) pendingMessageIds.remove(key, pending)
                }
            }
            pendingCreatedAtMs.remove(key, effectiveCreatedAtMs)
            persistenceWaiters[key]?.complete(true)
            true
        } catch (cancelled: CancellationException) {
            persistenceWaiters[key]?.complete(false)
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("gmail_message_finalize_failed", mapOf("error" to error.javaClass.simpleName)))
            persistenceWaiters[key]?.complete(false)
            false
        }
    }

    /**
     * Waits for MC's durable import and local Gmail History finalization.
     */
    suspend fun awaitDurablePersistence(
        senderNodeId: String,
        transferId: TransferId,
        timeoutMs: Long = 10_000L
    ): Boolean {
        val transferKey = transferKey(senderNodeId, transferId.value)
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

    private suspend fun finalizeSentMessage(gmailMessageId: String) {
        try {
            withContext(Dispatchers.IO) { messageLifecycle.onSent(gmailMessageId) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("gmail_sent_message_finalize_failed", mapOf("error" to error.javaClass.simpleName)))
        }
    }

    private fun trustedNodeForAddress(address: String): String? =
        runCatching { peerIdentityResolver.nodeIdForAddress(address) }.getOrNull()

    private fun transferKey(senderNodeId: String, transferId: String): String =
        "$senderNodeId\u0000$transferId"

    private fun mapError(error: Exception): TransportError = when (error) {
        is GmailTokenException -> mapError(error.cause as? Exception ?: error)
        is GmailAuthenticationException ->
            TransportError(TransportErrorCode.AUTH_REQUIRED, "Google account authorization required")
        is GmailAdapterException -> mapApiError(error.statusCode, error.responseBody, error.retryAfterSeconds)
        is GmailTransport.GmailApiException ->
            mapApiError(error.statusCode, error.responseBody, error.retryAfterSeconds)
        is IOException -> TransportError(TransportErrorCode.TEMPORARY, "Gmail network request failed")
        else -> TransportError(TransportErrorCode.INTERNAL, "Gmail adapter operation failed")
    }

    private fun mapApiError(statusCode: Int, responseBody: String, retryAfterSeconds: Long?): TransportError = when {
        statusCode == 401 || (statusCode == 403 && responseBody.contains("insufficient", true)) ->
            TransportError(TransportErrorCode.AUTH_REQUIRED, "Gmail authorization required")
        statusCode == 429 || GmailTransport.isQuotaRateLimitResponse(statusCode, responseBody) || retryAfterSeconds != null -> {
            val retryAfterMs = retryAfterSeconds?.times(1000L)
                ?: GmailTransport.quotaCooldownRemainingMs().takeIf { it > 0L }
            TransportError(TransportErrorCode.RATE_LIMITED, "Gmail rate limit", retryAfterMs)
        }
        statusCode >= 500 ->
            TransportError(TransportErrorCode.TEMPORARY, "Gmail service temporarily unavailable")
        statusCode == 404 ->
            TransportError(TransportErrorCode.TARGET_UNREACHABLE, "Gmail endpoint not found")
        else -> TransportError(TransportErrorCode.INTERNAL, "Gmail API request failed")
    }

    private fun GmailAccessTokenProvider.closeIfPossible() {
        (this as? AutoCloseable)?.close()
    }

    companion object {
        const val ADAPTER_ID = "gmail"
        fun globalQuotaCooldownRemainingMs(nowMs: Long = System.currentTimeMillis()): Long =
            GmailTransport.quotaCooldownRemainingMs(nowMs)

        // FrameFragmenter reserves 512 bytes; the resulting maximum payload
        // is exactly 2,100,000 bytes and therefore remains a single Gmail email.
        const val MAX_FRAME_BYTES = 2_100_512
        private const val MAX_SIGNED_PAYLOAD_TEXT_BYTES = ((MAX_FRAME_BYTES + 2) / 3) * 4
        const val MAX_TRANSFER_BYTES = 2_100_512L
        private val EMAIL_PATTERN = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
        fun expectedMcMessageId(frameId: String): String =
            java.util.UUID.nameUUIDFromBytes(frameId.toByteArray(Charsets.UTF_8)).toString()
    }
}
