package ru.mailchat.ut.work

import android.content.Context
import ru.mailchat.app.ProfileContext
import ru.mailchat.app.UtProfileStoragePolicy
import ru.mailchat.ut.api.UtTransportAdapter
import ru.mailchat.ut.core.DefaultUtClient
import ru.mailchat.ut.core.FileDeduplicationStore
import ru.mailchat.ut.core.FileUtInboxStore
import ru.mailchat.ut.core.FileUtOutboxStore
import ru.mailchat.ut.core.FrameReassembler
import ru.mailchat.ut.core.NoUtRouteMetrics
import ru.mailchat.ut.core.RoutePlanner
import ru.mailchat.ut.core.UtAdapterRegistry
import ru.mailchat.ut.core.UtDispatchScheduler
import ru.mailchat.ut.core.UtEndpointDirectory
import ru.mailchat.ut.core.UtInboundAuthenticator
import ru.mailchat.ut.core.UtInboundProcessor
import ru.mailchat.ut.core.UtRouteMetricsProvider
import ru.mailchat.ut.core.UtRuntime
import ru.mailchat.ut.core.TransferCoordinator
import java.io.File

/** Creates one real adapter instance for each runtime composition. */
fun interface UtTransportAdapterFactory {
    fun create(applicationContext: Context): UtTransportAdapter
}

/**
 * Concrete application composition. Identity and sender authentication are
 * mandatory inputs; no permissive authentication or synthetic node ID exists.
 * At least one real adapter factory must be supplied.
 */
class DefaultUtRuntimeFactory(
    private val localNodeId: String,
    private val authenticator: UtInboundAuthenticator,
    private val adapterFactories: List<UtTransportAdapterFactory>,
    private val endpointDirectoryFactory: (Context) -> UtEndpointDirectory,
    private val metricsProvider: UtRouteMetricsProvider = NoUtRouteMetrics,
    private val profileContext: ProfileContext? = null
) : UtRuntimeFactory {
    init {
        require(localNodeId.isNotBlank() && localNodeId.length <= 256)
        require(adapterFactories.isNotEmpty()) { "UT runtime requires at least one real adapter factory" }
    }

    override fun create(applicationContext: Context, profileContext: ProfileContext): UtRuntime {
        val appContext = applicationContext.applicationContext
        val root = UtProfileStoragePolicy.rootDirectory(appContext.filesDir, profileContext)
        val outbox = FileUtOutboxStore(File(root, "outbox"))
        val inbox = FileUtInboxStore(File(root, "inbox"))
        val deduplication = FileDeduplicationStore(File(root, "dedup"))
        val registry = UtAdapterRegistry()
        adapterFactories.forEach { factory ->
            registry.register(factory.create(appContext))
        }
        val endpoints = endpointDirectoryFactory(appContext)
        val routePlanner = RoutePlanner(registry, endpoints, metricsProvider)
        val coordinator = TransferCoordinator(
            outbox = outbox,
            registry = registry,
            routePlanner = routePlanner,
            localNodeId = localNodeId
        )
        val submissionClient = DefaultUtClient(outbox)
        val inboundProcessor = UtInboundProcessor(
            localNodeId = localNodeId,
            reassembler = FrameReassembler(),
            inbox = inbox,
            dedup = deduplication
        )
        val scheduler: UtDispatchScheduler = WorkManagerUtDispatchScheduler(appContext, profileContext)
        return UtRuntime(
            submissionClient = submissionClient,
            coordinator = coordinator,
            registry = registry,
            inbox = inbox,
            inboundProcessor = inboundProcessor,
            authenticator = authenticator,
            dispatchScheduler = scheduler
        )
    }
}
