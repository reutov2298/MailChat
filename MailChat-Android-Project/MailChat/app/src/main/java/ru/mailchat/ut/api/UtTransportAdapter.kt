package ru.mailchat.ut.api

import android.content.Context
import kotlinx.coroutines.flow.Flow

enum class TransportFamily {
    MAIL,
    SMS,
    IP_P2P,
    BLUETOOTH_CLASSIC,
    BLUETOOTH_LE,
    WIFI_LOCAL,
    WIFI_DIRECT,
    WIFI_AWARE,
    ACOUSTIC,
    OPTICAL_VLC
}

enum class AdapterAcknowledgementLevel {
    NONE,
    ADAPTER_ACCEPTED,
    SERVICE_ACCEPTED,
    PEER_UT_RECEIVED
}

/**
 * Progress reported after an adapter accepted a frame.
 *
 * These events describe transport/provider progress only. In particular,
 * NETWORK_DELIVERY_REPORTED is not proof that the peer MC/UT application
 * received or processed the frame. Only PEER_UT_RECEIVED is a peer receipt.
 */
enum class AdapterSendProgressStage {
    SUBMITTED_TO_NETWORK,
    NETWORK_DELIVERY_REPORTED,
    FAILED
}

data class TransportCapabilities(
    val canSend: Boolean,
    val canReceive: Boolean,
    val supportsDiscovery: Boolean,
    val supportsPersistentSession: Boolean,
    val requiresInternet: Boolean,
    val requiresAccount: Boolean,
    val maxFrameBytes: Int,
    val maxTransferBytes: Long? = null,
    val requiredPermissions: List<String> = emptyList(),
    val acknowledgementLevel: AdapterAcknowledgementLevel = AdapterAcknowledgementLevel.ADAPTER_ACCEPTED
)

data class AdapterDescriptor(
    val adapterId: String,
    val adapterVersion: Int,
    val family: TransportFamily,
    val capabilities: TransportCapabilities
)

enum class AdapterAvailability {
    AVAILABLE,
    DEGRADED,
    UNAVAILABLE,
    AUTH_REQUIRED,
    PERMISSION_REQUIRED
}

data class AdapterStatus(
    val availability: AdapterAvailability,
    val checkedAtMs: Long,
    val error: TransportError? = null
)

data class AdapterEndpoint(
    val adapterId: String,
    val endpointId: String,
    val opaqueAddress: String,
    val expiresAtMs: Long? = null
)

data class UtFrame(
    val protocolVersion: Int,
    val transferId: TransferId,
    val frameId: String,
    val senderNodeId: String,
    val recipientNodeId: String,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val chunkIndex: Int,
    val chunkCount: Int,
    val payload: ByteArray
)

data class DiscoveryRequest(
    val targetNodeId: String? = null,
    val timeoutMs: Long = 10_000L
)

sealed interface DiscoveryResult {
    data class Found(val endpoints: List<AdapterEndpoint>) : DiscoveryResult
    data object NoEndpoints : DiscoveryResult
    data object Unsupported : DiscoveryResult
    data class Failed(val error: TransportError) : DiscoveryResult
}

sealed interface AdapterSendResult {
    /** The adapter accepted the frame locally; this is not peer delivery. */
    data class Accepted(val localReceiptId: String? = null) : AdapterSendResult
    data class Rejected(val error: TransportError) : AdapterSendResult
}

sealed interface AdapterEvent {
    data class IncomingFrame(
        val endpoint: AdapterEndpoint,
        val frame: UtFrame
    ) : AdapterEvent

    data class AvailabilityChanged(
        val status: AdapterStatus
    ) : AdapterEvent

    /**
     * Asynchronous provider/network progress for a previously accepted frame.
     * This must never be promoted to a peer-application acknowledgement.
     */
    data class SendProgress(
        val frameId: String,
        val stage: AdapterSendProgressStage,
        val timestampMs: Long,
        val error: TransportError? = null
    ) : AdapterEvent {
        init {
            require(frameId.isNotBlank()) { "Send progress frameId is required" }
            require(timestampMs > 0L) { "Send progress timestamp must be positive" }
            require((stage == AdapterSendProgressStage.FAILED) == (error != null)) {
                "FAILED progress requires an error; successful progress must not carry one"
            }
        }
    }

    data class ReceiptObserved(
        val frameId: String,
        val level: AdapterAcknowledgementLevel
    ) : AdapterEvent

    data class Diagnostic(
        val code: String,
        val attributes: Map<String, String> = emptyMap()
    ) : AdapterEvent
}

data class AdapterContext(
    val applicationContext: Context
)

/**
 * Common adapter contract. The first version is frame-oriented and does not
 * require a persistent connection; mail and SMS adapters therefore remain simple.
 */
interface UtTransportAdapter {
    val descriptor: AdapterDescriptor

    suspend fun initialize(context: AdapterContext)

    suspend fun getStatus(): AdapterStatus

    suspend fun discover(request: DiscoveryRequest): DiscoveryResult

    suspend fun startReceiving()

    suspend fun stopReceiving()

    suspend fun send(
        endpoint: AdapterEndpoint,
        frame: UtFrame
    ): AdapterSendResult

    suspend fun cancel(frameId: String): Boolean

    fun observeEvents(): Flow<AdapterEvent>

    suspend fun shutdown()
}
