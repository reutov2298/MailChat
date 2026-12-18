package ru.mailchat.ut.adapters.gmail

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import ru.mailchat.app.GmailTransport
import java.io.IOException
import java.util.Locale

/**
 * Gmail frame transport. It uses the existing Google OAuth state and Gmail API
 * client, but a dedicated UT label and cursor so MC's legacy full-sync owner is
 * not duplicated or allowed to consume UT envelopes.
 */
fun interface GmailPeerIdentityResolver {
    fun nodeIdForAddress(emailAddress: String): String?
}

interface GmailAdapterStateStore {
    fun historyCursor(): String?
    fun saveHistoryCursor(cursor: String): Boolean
    fun pendingMessages(): Map<String, String>
    fun addPendingMessage(messageId: String, frameId: String): Boolean
    fun removePendingMessage(messageId: String): Boolean
}

class SharedPreferencesGmailAdapterStateStore(
    context: Context
) : GmailAdapterStateStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        "ut_gmail_adapter_state", Context.MODE_PRIVATE
    )
    override fun historyCursor(): String? = preferences.getString("history_cursor", null)
    override fun saveHistoryCursor(cursor: String): Boolean =
        preferences.edit().putString("history_cursor", cursor).commit()

    override fun pendingMessages(): Map<String, String> = synchronized(preferences) {
        val json = runCatching { org.json.JSONObject(preferences.getString("pending_messages", "{}") ?: "{}") }
            .getOrDefault(org.json.JSONObject())
        buildMap {
            val keys = json.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val frameId = json.optString(id)
                if (id.isNotBlank() && frameId.isNotBlank()) put(id, frameId)
            }
        }
    }

    override fun addPendingMessage(messageId: String, frameId: String): Boolean = synchronized(preferences) {
        val json = runCatching { org.json.JSONObject(preferences.getString("pending_messages", "{}") ?: "{}") }
            .getOrDefault(org.json.JSONObject())
        json.put(messageId, frameId)
        preferences.edit().putString("pending_messages", json.toString()).commit()
    }

    override fun removePendingMessage(messageId: String): Boolean = synchronized(preferences) {
        val json = runCatching { org.json.JSONObject(preferences.getString("pending_messages", "{}") ?: "{}") }
            .getOrDefault(org.json.JSONObject())
        json.remove(messageId)
        preferences.edit().putString("pending_messages", json.toString()).commit()
    }
}

class GmailAdapter(
    private val localNodeId: String,
    private val tokenProvider: GmailAccessTokenProvider,
    private val gateway: GmailUtGateway = GmailTransportUtGateway(),
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val injectedStateStore: GmailAdapterStateStore? = null,
    private val peerIdentityResolver: GmailPeerIdentityResolver = GmailPeerIdentityResolver { null }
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
            maxTransferBytes = MAX_FRAME_BYTES.toLong(),
            acknowledgementLevel = AdapterAcknowledgementLevel.SERVICE_ACCEPTED
        )
    )

    private val events = MutableSharedFlow<AdapterEvent>(extraBufferCapacity = 128)
    private var scope: CoroutineScope? = null
    private var pollJob: Job? = null
    private var stateStore: GmailAdapterStateStore? = injectedStateStore
    @Volatile private var labelId: String? = null
    @Volatile private var ownEmail: String = ""

    init {
        require(localNodeId.isNotBlank() && localNodeId.length <= 256)
        require(pollIntervalMs in 10_000L..15 * 60_000L)
    }

    override suspend fun initialize(context: AdapterContext) {
        if (scope != null) return
        if (stateStore == null) {
            val app = context.applicationContext.applicationContext
            stateStore = SharedPreferencesGmailAdapterStateStore(app)
        }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override suspend fun getStatus(): AdapterStatus = try {
        val profile = gmailCall { token -> io { gateway.profile(token) } }
        ownEmail = profile.email.trim().lowercase(Locale.ROOT)
        AdapterStatus(AdapterAvailability.AVAILABLE, System.currentTimeMillis())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        AdapterStatus(
            if (mapError(error).code == TransportErrorCode.AUTH_REQUIRED)
                AdapterAvailability.AUTH_REQUIRED else AdapterAvailability.DEGRADED,
            System.currentTimeMillis(),
            mapError(error)
        )
    }

    override suspend fun discover(request: DiscoveryRequest): DiscoveryResult = DiscoveryResult.Unsupported

    override suspend fun startReceiving() {
        checkNotNull(scope) { "GmailAdapter is not initialized" }
        if (pollJob?.isActive == true) return
        pollJob = scope!!.launch {
            while (true) {
                try {
                    pollOnce()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    events.emit(AdapterEvent.Diagnostic("gmail_poll_failed", mapOf("error" to error.javaClass.simpleName)))
                    events.emit(AdapterEvent.AvailabilityChanged(
                        AdapterStatus(AdapterAvailability.DEGRADED, System.currentTimeMillis(), mapError(error))
                    ))
                }
                delay(pollIntervalMs)
            }
        }
    }

    override suspend fun stopReceiving() {
        pollJob?.cancel()
        pollJob = null
    }

    override suspend fun send(endpoint: AdapterEndpoint, frame: UtFrame): AdapterSendResult {
        if (endpoint.adapterId != ADAPTER_ID ||
            endpoint.endpointId != frame.recipientNodeId ||
            peerIdentityResolver.nodeIdForAddress(endpoint.opaqueAddress) != frame.recipientNodeId ||
            frame.senderNodeId != localNodeId
        ) return AdapterSendResult.Rejected(TransportError(TransportErrorCode.SECURITY_REJECTED, "Gmail endpoint/frame mismatch"))
        if (frame.payload.size > MAX_FRAME_BYTES) {
            return AdapterSendResult.Rejected(TransportError(TransportErrorCode.TOO_LARGE, "Gmail frame exceeds adapter limit"))
        }
        return try {
            val id = gmailCall { token -> io { gateway.sendFrame(token, endpoint.opaqueAddress, frame) } }
            events.emit(AdapterEvent.ReceiptObserved(frame.frameId, AdapterAcknowledgementLevel.SERVICE_ACCEPTED))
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
        if (endpoint.adapterId != ADAPTER_ID || level != AdapterAcknowledgementLevel.PEER_UT_RECEIVED ||
            peerIdentityResolver.nodeIdForAddress(endpoint.opaqueAddress) != endpoint.endpointId
        ) return false
        var sent = false
        try {
            val id = gmailCall { token ->
                io {
                    gateway.sendReceipt(
                        token, endpoint.opaqueAddress, localNodeId, endpoint.endpointId, frameId, level
                    )
                }
            }
            sent = id.isNotBlank()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("gmail_receipt_send_failed", mapOf("error" to error.javaClass.simpleName)))
        }

        // Runtime calls sendReceipt only after durable Inbox persistence. Archive
        // the original Gmail object at this point, never before that commit.
        val store = stateStore
        val activeLabel = labelId ?: gmailCall { token -> io { gateway.ensureUtLabel(token) } }
            .also { labelId = it }
        val pendingIds = store?.pendingMessages()?.filterValues { it == frameId }?.keys.orEmpty()
        pendingIds.forEach { messageId ->
            try {
                labelId = gmailCall { token -> io { gateway.labelIncoming(token, messageId, activeLabel) } }
                store?.removePendingMessage(messageId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                events.emit(AdapterEvent.Diagnostic("gmail_incoming_archive_failed", mapOf("error" to error.javaClass.simpleName)))
            }
        }
        return sent
    }

    override fun observeEvents(): Flow<AdapterEvent> = events

    override suspend fun shutdown() {
        stopReceiving()
        scope?.cancel()
        scope = null
        if (injectedStateStore == null) stateStore = null
        tokenProvider.closeIfPossible()
    }

    internal suspend fun pollOnce() {
        val profile = gmailCall { token -> io { gateway.profile(token) } }
        ownEmail = profile.email.trim().lowercase(Locale.ROOT)
        val activeLabel = labelId ?: gmailCall { token -> io { gateway.ensureUtLabel(token) } }.also { labelId = it }
        val store = checkNotNull(stateStore)
        val pending = store.pendingMessages()
        if (pending.isNotEmpty()) {
            val replay = gmailCall { token -> io { gateway.getMessages(token, pending.keys.toList()) } }
            processMessages(activeLabel, replay)
        }
        val cursor = store.historyCursor().orEmpty()
        val messageIds: List<String>
        val nextCursor: String
        if (cursor.isBlank()) {
            messageIds = gmailCall { token ->
                io {
                    gateway.list(token, "in:inbox {subject:\"[UT] Frame\" subject:\"[UT] Receipt\"}", 100)
                        .map { it.id }.distinct().filterNot(pending.keys::contains)
                }
            }
            nextCursor = profile.historyId
        } else {
            val changes = try {
                gmailCall { fresh -> io { gateway.history(fresh, cursor) } }
            } catch (error: GmailTransport.GmailApiException) {
                if (error.statusCode != 404) throw error
                val reset = gmailCall { fresh -> io { gateway.profile(fresh) } }
                events.emit(AdapterEvent.Diagnostic("gmail_history_cursor_reset"))
                val fallback = gmailCall { fresh ->
                    io {
                        gateway.list(fresh, "in:inbox {subject:\"[UT] Frame\" subject:\"[UT] Receipt\"}", 100)
                            .map { it.id }.distinct()
                    }
                }
                val fallbackMessages = gmailCall { fresh -> io { gateway.getMessages(fresh, fallback) } }
                processMessages(activeLabel, fallbackMessages)
                check(store.saveHistoryCursor(reset.historyId))
                return
            }
            messageIds = changes.messageIds
            nextCursor = changes.historyId
        }
        if (messageIds.isNotEmpty()) {
            val messages = gmailCall { fresh -> io { gateway.getMessages(fresh, messageIds) } }
            processMessages(activeLabel, messages)
        }
        check(store.saveHistoryCursor(nextCursor)) {
            "Unable to persist Gmail UT history cursor"
        }
    }

    private suspend fun processMessages(
        activeLabel: String,
        messages: List<GmailTransport.RemoteMessage>
    ) {
        messages.forEach { message ->
            if (message.spam || message.trashed) return@forEach
            val headers = message.headers
            if (!message.subject.equals("[UT] Frame", true) &&
                !message.subject.equals("[UT] Receipt", true)
            ) return@forEach
            if (headers["x-ut-version"] != "1") return@forEach
            val from = extractEmail(message.from) ?: return@forEach
            when (headers["x-ut-kind"]) {
                "frame" -> {
                    val wire = runCatching {
                        val encoded = message.body.filterNot(Char::isWhitespace)
                        require(encoded.length <= MAX_WIRE_BASE64_CHARS)
                        java.util.Base64.getDecoder().decode(encoded)
                    }.getOrNull() ?: return@forEach
                    val frame = runCatching { UtFrameWireCodec.decode(wire) }.getOrNull() ?: return@forEach
                    if (frame.recipientNodeId != localNodeId ||
                        headers["x-ut-frame-id"] != frame.frameId ||
                        headers["x-ut-transfer-id"] != frame.transferId.value ||
                        headers["x-ut-sender-node"] != frame.senderNodeId ||
                        headers["x-ut-recipient-node"] != frame.recipientNodeId
                    ) return@forEach
                    check(checkNotNull(stateStore).addPendingMessage(message.id, frame.frameId)) {
                        "Unable to persist pending Gmail UT message before event delivery"
                    }
                    events.emit(AdapterEvent.IncomingFrame(
                        AdapterEndpoint(ADAPTER_ID, frame.senderNodeId, from),
                        frame
                    ))
                }
                "receipt" -> {
                    val frameId = headers["x-ut-frame-id"].orEmpty()
                    val level = runCatching {
                        AdapterAcknowledgementLevel.valueOf(headers["x-ut-receipt-level"].orEmpty())
                    }.getOrNull() ?: return@forEach
                    val senderNodeId = headers["x-ut-sender-node"].orEmpty()
                    if (headers["x-ut-recipient-node"] != localNodeId || frameId.isBlank() ||
                        senderNodeId.isBlank() || peerIdentityResolver.nodeIdForAddress(from) != senderNodeId
                    ) return@forEach
                    events.emit(AdapterEvent.ReceiptObserved(frameId, level))
                }
                else -> return@forEach
            }
            if (headers["x-ut-kind"] == "receipt") {
                labelId = gmailCall { fresh -> io { gateway.labelIncoming(fresh, message.id, activeLabel) } }
            }
        }
    }

    private suspend fun <T> gmailCall(block: suspend (String) -> T): T {
        val token = tokenProvider.accessToken()
        return try {
            block(token)
        } catch (error: GmailTransport.GmailApiException) {
            if (error.statusCode != 401) throw error
            val refreshed = tokenProvider.accessToken(forceRefresh = true)
            block(refreshed)
        }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun mapError(error: Exception): TransportError = when (error) {
        is GmailTransport.GmailApiException -> when {
            error.statusCode == 401 || (error.statusCode == 403 && error.responseBody.contains("insufficient", true)) ->
                TransportError(TransportErrorCode.AUTH_REQUIRED, "Gmail authorization required")
            error.statusCode == 429 || error.retryAfterSeconds != null ->
                TransportError(TransportErrorCode.RATE_LIMITED, "Gmail rate limit", error.retryAfterSeconds?.times(1000L))
            error.statusCode >= 500 -> TransportError(TransportErrorCode.TEMPORARY, "Gmail service temporarily unavailable")
            error.statusCode == 404 -> TransportError(TransportErrorCode.TARGET_UNREACHABLE, "Gmail message or endpoint not found")
            else -> TransportError(TransportErrorCode.INTERNAL, "Gmail API request failed")
        }
        is GmailAuthenticationException ->
            TransportError(TransportErrorCode.AUTH_REQUIRED, "Google account authorization required")
        is IOException -> TransportError(TransportErrorCode.TEMPORARY, "Gmail network request failed")
        else -> TransportError(TransportErrorCode.INTERNAL, "Gmail adapter operation failed")
    }

    private fun extractEmail(value: String): String? =
        Regex("[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}", RegexOption.IGNORE_CASE)
            .find(value)?.value?.lowercase(Locale.ROOT)

    private fun GmailAccessTokenProvider.closeIfPossible() {
        (this as? AutoCloseable)?.close()
    }

    companion object {
        const val ADAPTER_ID = "gmail"
        const val DEFAULT_POLL_INTERVAL_MS = 30_000L
        const val MAX_FRAME_BYTES = 8 * 1024 * 1024
        private const val MAX_WIRE_BASE64_CHARS = 12 * 1024 * 1024
    }
}
