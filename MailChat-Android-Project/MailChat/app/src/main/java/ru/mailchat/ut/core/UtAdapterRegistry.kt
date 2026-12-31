package ru.mailchat.ut.core

import ru.mailchat.ut.api.UtTransportAdapter

/**
 * Static, trusted adapter registry for UT v1.
 *
 * Dynamic plug-in loading is intentionally out of scope until adapter signing,
 * provenance and isolation are designed.
 */
class UtAdapterRegistry {
    private val lock = Any()
    private val adapters = LinkedHashMap<String, UtTransportAdapter>()

    fun register(adapter: UtTransportAdapter) {
        val descriptor = adapter.descriptor
        validateDescriptor(adapter)

        synchronized(lock) {
            check(!adapters.containsKey(descriptor.adapterId)) {
                "UT adapter is already registered: ${descriptor.adapterId}"
            }
            adapters[descriptor.adapterId] = adapter
        }
    }

    fun get(adapterId: String): UtTransportAdapter? = synchronized(lock) {
        adapters[adapterId]
    }

    fun descriptors() = synchronized(lock) {
        adapters.values.map { it.descriptor }
    }

    fun all(): List<UtTransportAdapter> = synchronized(lock) {
        adapters.values.toList()
    }

    fun unregister(adapterId: String): UtTransportAdapter? = synchronized(lock) {
        adapters.remove(adapterId)
    }

    fun size(): Int = synchronized(lock) {
        adapters.size
    }

    private fun validateDescriptor(adapter: UtTransportAdapter) {
        val descriptor = adapter.descriptor
        require(descriptor.adapterId.matches(Regex("[a-z0-9][a-z0-9._-]{1,63}"))) {
            "Invalid UT adapter ID"
        }
        require(descriptor.adapterVersion > 0) { "Adapter version must be positive" }
        require(descriptor.capabilities.maxFrameBytes > 0) {
            "Adapter maxFrameBytes must be positive"
        }
        descriptor.capabilities.maxTransferBytes?.let { maxTransfer ->
            require(maxTransfer >= descriptor.capabilities.maxFrameBytes.toLong()) {
                "Adapter maxTransferBytes cannot be smaller than maxFrameBytes"
            }
        }
        require(descriptor.capabilities.canSend || descriptor.capabilities.canReceive) {
            "Adapter must support sending or receiving"
        }
        require(
            (descriptor.family == ru.mailchat.ut.api.TransportFamily.SMS) ==
                (adapter is ru.mailchat.ut.api.SmsTransportAdapter)
        ) {
            "SMS family adapters must implement SmsTransportAdapter, and SMS profiles cannot be attached to another family"
        }
    }
}
