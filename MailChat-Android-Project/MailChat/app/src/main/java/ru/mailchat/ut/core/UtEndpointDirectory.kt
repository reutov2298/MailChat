package ru.mailchat.ut.core

import ru.mailchat.ut.api.AdapterEndpoint

/**
 * Resolves provider-specific endpoints for a logical UT node.
 *
 * The v1 in-memory implementation is a boundary only. A durable encrypted/
 * privacy-reviewed implementation can replace it without changing RoutePlanner.
 */
interface UtEndpointDirectory {
    suspend fun findEndpoints(
        recipientNodeId: String,
        adapterId: String
    ): List<AdapterEndpoint>
}

class InMemoryUtEndpointDirectory(
    private val nowMs: () -> Long = System::currentTimeMillis
) : UtEndpointDirectory {
    private val lock = Any()
    private val entries = LinkedHashMap<Pair<String, String>, MutableList<AdapterEndpoint>>()

    fun put(recipientNodeId: String, endpoint: AdapterEndpoint) {
        require(recipientNodeId.isNotBlank())
        require(endpoint.adapterId.isNotBlank())
        require(endpoint.endpointId.isNotBlank())
        require(endpoint.opaqueAddress.isNotBlank())

        synchronized(lock) {
            val key = recipientNodeId to endpoint.adapterId
            val list = entries.getOrPut(key) { mutableListOf() }
            list.removeAll { it.endpointId == endpoint.endpointId }
            list += endpoint
        }
    }

    fun remove(recipientNodeId: String, adapterId: String, endpointId: String): Boolean =
        synchronized(lock) {
            val key = recipientNodeId to adapterId
            val list = entries[key] ?: return@synchronized false
            val removed = list.removeAll { it.endpointId == endpointId }
            if (list.isEmpty()) entries.remove(key)
            removed
        }

    override suspend fun findEndpoints(
        recipientNodeId: String,
        adapterId: String
    ): List<AdapterEndpoint> = synchronized(lock) {
        val now = nowMs()
        val key = recipientNodeId to adapterId
        val list = entries[key] ?: return@synchronized emptyList()
        list.removeAll { endpoint -> endpoint.expiresAtMs?.let { it <= now } == true }
        if (list.isEmpty()) entries.remove(key)
        list.toList()
    }
}
