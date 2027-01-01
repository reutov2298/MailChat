package ru.mailchat.ut.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.mailchat.ut.api.AdapterAvailability
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.AdapterStatus
import ru.mailchat.ut.api.DeliveryPolicy
import ru.mailchat.ut.api.DiscoveryRequest
import ru.mailchat.ut.api.DiscoveryResult
import ru.mailchat.ut.api.OutboundTransfer
import ru.mailchat.ut.api.TransportError
import ru.mailchat.ut.api.TransportErrorCode
import ru.mailchat.ut.api.UtTransportAdapter

data class UtRouteMetrics(
    val successRate: Double? = null,
    val medianLatencyMs: Long? = null,
    val throughputBytesPerSecond: Long? = null,
    val measuredAtMs: Long
)

fun interface UtRouteMetricsProvider {
    fun getMetrics(adapterId: String, recipientNodeId: String): UtRouteMetrics?
}

object NoUtRouteMetrics : UtRouteMetricsProvider {
    override fun getMetrics(adapterId: String, recipientNodeId: String): UtRouteMetrics? = null
}

data class RouteCandidate(
    val adapter: UtTransportAdapter,
    val endpoint: AdapterEndpoint,
    val status: AdapterStatus,
    val metrics: UtRouteMetrics?,
    val score: Double?
)

data class RouteRejection(
    val adapterId: String?,
    val error: TransportError
)

data class RoutePlan(
    val policy: DeliveryPolicy,
    val candidates: List<RouteCandidate>,
    val rejections: List<RouteRejection>
) {
    val isEmpty: Boolean get() = candidates.isEmpty()
}

/**
 * Selects technically suitable adapters and concrete endpoints.
 *
 * This planner does not perform send operations. It filters by adapter
 * capabilities and runtime availability, optionally discovers an endpoint,
 * then ranks eligible candidates using fresh measured metrics.
 */
class RoutePlanner(
    private val registry: UtAdapterRegistry,
    private val endpointDirectory: UtEndpointDirectory,
    private val metricsProvider: UtRouteMetricsProvider = NoUtRouteMetrics,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val maxMetricsAgeMs: Long = 24 * 60 * 60 * 1000L
) {
    init {
        require(maxMetricsAgeMs > 0L)
    }

    suspend fun plan(
        transfer: OutboundTransfer,
        excludedAdapterIds: Set<String> = emptySet()
    ): RoutePlan = withContext(Dispatchers.IO) {
        planOnIo(transfer, excludedAdapterIds)
    }

    private suspend fun planOnIo(
        transfer: OutboundTransfer,
        excludedAdapterIds: Set<String>
    ): RoutePlan {
        val rejections = mutableListOf<RouteRejection>()
        val candidates = mutableListOf<RouteCandidate>()
        val requestedAdapterId = if (transfer.policy == DeliveryPolicy.SINGLE) {
            transfer.preferredAdapterId
        } else {
            null
        }

        if (transfer.policy == DeliveryPolicy.SINGLE && requestedAdapterId.isNullOrBlank()) {
            return RoutePlan(
                transfer.policy,
                emptyList(),
                listOf(
                    RouteRejection(
                        null,
                        TransportError(
                            TransportErrorCode.UNSUPPORTED,
                            "SINGLE policy requires a preferred adapter ID"
                        )
                    )
                )
            )
        }

        val adapters = registry.all().filter { adapter ->
            (requestedAdapterId == null || adapter.descriptor.adapterId == requestedAdapterId) &&
                adapter.descriptor.adapterId !in excludedAdapterIds
        }

        if (adapters.isEmpty()) {
            return RoutePlan(
                transfer.policy,
                emptyList(),
                listOf(
                    RouteRejection(
                        requestedAdapterId,
                        TransportError(
                            TransportErrorCode.UNSUPPORTED,
                            if (requestedAdapterId == null && excludedAdapterIds.isNotEmpty()) {
                                "No unexcluded UT adapters are registered"
                            } else if (requestedAdapterId == null) {
                                "No UT adapters are registered"
                            } else {
                                "Requested UT adapter is not registered"
                            }
                        )
                    )
                )
            )
        }

        for (adapter in adapters) {
            val descriptor = adapter.descriptor
            val capabilities = descriptor.capabilities
            val adapterId = descriptor.adapterId

            if (!capabilities.canSend) {
                rejections += rejection(adapterId, TransportErrorCode.UNSUPPORTED, "Adapter cannot send")
                continue
            }
            // Large transfers are fragmented by TransferCoordinator. Reject only
            // adapters whose frame limit cannot hold the conservative UT envelope.
            if (capabilities.maxFrameBytes <= 512) {
                rejections += rejection(
                    adapterId,
                    TransportErrorCode.TOO_LARGE,
                    "Adapter frame limit is too small for the UT frame envelope"
                )
                continue
            }
            val maxTransferBytes = capabilities.maxTransferBytes
            if (maxTransferBytes != null && transfer.payload.size.toLong() > maxTransferBytes) {
                rejections += rejection(
                    adapterId,
                    TransportErrorCode.TOO_LARGE,
                    "Payload exceeds adapter transfer limit"
                )
                continue
            }

            val status = try {
                adapter.getStatus()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                rejections += rejection(
                    adapterId,
                    TransportErrorCode.TEMPORARY,
                    "Adapter status check failed: ${error.javaClass.simpleName}"
                )
                continue
            }

            when (status.availability) {
                AdapterAvailability.AVAILABLE,
                AdapterAvailability.DEGRADED -> Unit

                AdapterAvailability.AUTH_REQUIRED -> {
                    rejections += RouteRejection(
                        adapterId,
                        status.error ?: TransportError(
                            TransportErrorCode.AUTH_REQUIRED,
                            "Adapter requires authentication"
                        )
                    )
                    continue
                }

                AdapterAvailability.PERMISSION_REQUIRED -> {
                    rejections += RouteRejection(
                        adapterId,
                        status.error ?: TransportError(
                            TransportErrorCode.PERMISSION_REQUIRED,
                            "Adapter requires Android permissions"
                        )
                    )
                    continue
                }

                AdapterAvailability.UNAVAILABLE -> {
                    rejections += RouteRejection(
                        adapterId,
                        status.error ?: TransportError(
                            TransportErrorCode.TARGET_UNREACHABLE,
                            "Adapter is unavailable"
                        )
                    )
                    continue
                }
            }

            val endpoints = try {
                val known = endpointDirectory.findEndpoints(
                    transfer.recipientNodeId,
                    adapterId
                ).filter { isValidEndpoint(it, adapterId) }

                if (!capabilities.supportsDiscovery ||
                    (known.isNotEmpty() && !capabilities.supportsMultiEndpointDiscovery)
                ) {
                    known
                } else {
                    when (val discovered = adapter.discover(
                        DiscoveryRequest(targetNodeId = transfer.recipientNodeId)
                    )) {
                        is DiscoveryResult.Found -> discovered.endpoints
                            .filter { isValidEndpoint(it, adapterId) }
                        DiscoveryResult.NoEndpoints -> known
                        DiscoveryResult.Unsupported -> known
                        is DiscoveryResult.Failed -> {
                            rejections += RouteRejection(adapterId, discovered.error)
                            known
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                rejections += rejection(
                    adapterId,
                    TransportErrorCode.TEMPORARY,
                    "Endpoint discovery failed: ${error.javaClass.simpleName}"
                )
                emptyList()
            }

            if (endpoints.isEmpty()) {
                if (rejections.none { it.adapterId == adapterId }) {
                    rejections += rejection(
                        adapterId,
                        TransportErrorCode.TARGET_UNREACHABLE,
                        "No valid endpoint is known for recipient"
                    )
                }
                continue
            }

            val metrics = try {
                metricsProvider.getMetrics(adapterId, transfer.recipientNodeId)
                    ?.takeIf { isFresh(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Metrics are advisory. A metrics-provider failure must not
                // make an otherwise healthy transport unusable.
                null
            }

            endpoints.forEach { endpoint ->
                candidates += RouteCandidate(
                    adapter = adapter,
                    endpoint = endpoint,
                    status = status,
                    metrics = metrics,
                    score = score(metrics)
                )
            }
        }

        val ordered = candidates.sortedWith(
            compareByDescending<RouteCandidate> {
                !transfer.preferredAdapterId.isNullOrBlank() &&
                    it.adapter.descriptor.adapterId == transfer.preferredAdapterId
            }
                .thenByDescending { it.endpoint.priority }
                .thenByDescending { it.status.availability == AdapterAvailability.AVAILABLE }
                .thenByDescending { it.score != null }
                .thenByDescending { it.score ?: 0.0 }
                .thenBy { it.adapter.descriptor.adapterId }
                .thenBy { it.endpoint.endpointId }
        )

        return RoutePlan(
            policy = transfer.policy,
            candidates = ordered,
            rejections = rejections
        )
    }

    private fun isValidEndpoint(endpoint: AdapterEndpoint, expectedAdapterId: String): Boolean =
        endpoint.adapterId == expectedAdapterId &&
            endpoint.endpointId.isNotBlank() &&
            endpoint.opaqueAddress.isNotBlank() &&
            (endpoint.expiresAtMs == null || endpoint.expiresAtMs > nowMs())

    private fun isFresh(metrics: UtRouteMetrics): Boolean {
        if (metrics.measuredAtMs <= 0L) return false
        val age = nowMs() - metrics.measuredAtMs
        if (age < 0L || age > maxMetricsAgeMs) return false
        metrics.successRate?.let { if (it !in 0.0..1.0) return false }
        metrics.medianLatencyMs?.let { if (it < 0L) return false }
        metrics.throughputBytesPerSecond?.let { if (it < 0L) return false }
        return true
    }

    private fun score(metrics: UtRouteMetrics?): Double? {
        metrics ?: return null
        val reliability = metrics.successRate ?: 0.5
        val latency = metrics.medianLatencyMs?.let { 1.0 / (1.0 + it / 1_000.0) } ?: 0.5
        val throughput = metrics.throughputBytesPerSecond
            ?.let { (it.toDouble() / 1_000_000.0).coerceIn(0.0, 1.0) } ?: 0.5
        return reliability * 0.60 + latency * 0.25 + throughput * 0.15
    }

    private fun rejection(
        adapterId: String,
        code: TransportErrorCode,
        message: String
    ) = RouteRejection(adapterId, TransportError(code, message))
}
