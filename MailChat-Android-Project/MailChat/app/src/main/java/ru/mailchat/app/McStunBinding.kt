package ru.mailchat.app

import android.net.Network
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

/**
 * Minimal RFC 5389 STUN Binding client used for reachability diagnostics.
 * The caller supplies the UDP socket; P2P candidate gathering reuses its
 * actual listener socket so the observed mapped port belongs to that socket.
 */
internal object McStunBinding {
    data class Endpoint(val host: String, val port: Int) {
        override fun toString(): String = "$host:$port"
    }

    data class Mapping(val address: String, val port: Int) {
        override fun toString(): String = "$address:$port"
    }

    data class Probe(
        val endpoint: Endpoint,
        val serverAddress: String,
        val status: String,
        val mapping: Mapping?,
        val elapsedMs: Long,
        val reason: String = ""
    )

    val DEFAULT_ENDPOINTS = listOf(
        Endpoint("stun.l.google.com", 19302),
        Endpoint("stun.cloudflare.com", 3478)
    )

    private const val MAGIC_COOKIE = 0x2112A442
    private const val BINDING_REQUEST = 0x0001
    private const val BINDING_SUCCESS = 0x0101
    private const val XOR_MAPPED_ADDRESS = 0x0020
    private const val MAPPED_ADDRESS = 0x0001
    private const val PROBE_TIMEOUT_MS = 1800

    /**
     * Sends all STUN requests before receiving any response, then multiplexes replies
     * by Transaction ID on the single P2P listener socket. A single shared deadline
     * prevents two unavailable providers from adding two consecutive timeout windows.
     */
    fun probe(
        socket: DatagramSocket,
        network: Network?,
        addressFamily: Int,
        endpoints: List<Endpoint> = DEFAULT_ENDPOINTS
    ): List<Probe> {
        if (endpoints.isEmpty()) return emptyList()
        val startedAt = System.nanoTime()
        val originalTimeout = socket.soTimeout
        data class Pending(
            val endpoint: Endpoint,
            val target: InetAddress,
            val transactionId: ByteArray,
            val startedNs: Long
        )
        val results = linkedMapOf<Endpoint, Probe>()
        val pending = linkedMapOf<String, Pending>()
        try {
            endpoints.forEach { endpoint ->
                val endpointStarted = System.nanoTime()
                try {
                    val addresses = if (network != null) network.getAllByName(endpoint.host)
                        else InetAddress.getAllByName(endpoint.host)
                    val target = addresses.firstOrNull {
                        if (addressFamily == 6) it is Inet6Address else it is Inet4Address
                    }
                    if (target == null) {
                        results[endpoint] = result(endpoint, "", "no_address_for_family", null,
                            endpointStarted, "DNS не вернул адрес нужного семейства")
                    } else {
                        val transactionId = ByteArray(12).also { SecureRandom().nextBytes(it) }
                        val key = transactionId.joinToString("") { "%02x".format(it.toInt() and 0xff) }
                        val request = createBindingRequest(transactionId)
                        socket.send(DatagramPacket(request, request.size, target, endpoint.port))
                        pending[key] = Pending(endpoint, target, transactionId, endpointStarted)
                    }
                } catch (e: java.net.UnknownHostException) {
                    results[endpoint] = result(endpoint, "", "dns_failed", null, endpointStarted,
                        e.message ?: "DNS resolution failed")
                } catch (e: Exception) {
                    results[endpoint] = result(endpoint, "", "io_error", null, endpointStarted,
                        e.javaClass.simpleName + ": " + (e.message ?: "ошибка сокета").take(160))
                }
            }

            // DNS and request transmission are measured per endpoint, but do not
            // consume the shared response window before the last request is sent.
            val deadline = System.nanoTime() + PROBE_TIMEOUT_MS * 1_000_000L
            val buffer = ByteArray(1024)
            while (pending.isNotEmpty()) {
                val remainingMs = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
                if (remainingMs <= 0) break
                socket.soTimeout = remainingMs.coerceAtLeast(1)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    break
                }
                val match = pending.entries.firstOrNull { (_, item) ->
                    packet.port == item.endpoint.port && packet.address == item.target &&
                        packet.length >= 20 &&
                        item.transactionId.indices.all { i ->
                            packet.data[packet.offset + 8 + i] == item.transactionId[i]
                        }
                } ?: continue
                val (key, item) = match
                val mapping = parseBindingSuccess(packet.data, packet.offset, packet.length, item.transactionId)
                results[item.endpoint] = if (mapping == null) {
                    result(item.endpoint, item.target.hostAddress?.substringBefore('%').orEmpty(),
                        "invalid_response", null, item.startedNs,
                        "STUN-ответ не прошёл проверку типа, длины, Transaction ID или адресного атрибута")
                } else {
                    result(item.endpoint, item.target.hostAddress?.substringBefore('%').orEmpty(),
                        "success", mapping, item.startedNs)
                }
                pending.remove(key)
            }
            pending.values.forEach { item ->
                results[item.endpoint] = result(item.endpoint,
                    item.target.hostAddress?.substringBefore('%').orEmpty(),
                    "timeout", null, item.startedNs, "STUN response timeout")
            }
            endpoints.mapNotNull(results::get)
        } finally {
            runCatching { socket.soTimeout = originalTimeout }
        }
    }

    private fun result(
        endpoint: Endpoint,
        serverAddress: String,
        status: String,
        mapping: Mapping?,
        started: Long,
        reason: String = ""
    ) = Probe(endpoint, serverAddress, status, mapping,
        ((System.nanoTime() - started).coerceAtLeast(0L)) / 1_000_000L, reason)

    fun createBindingRequest(transactionId: ByteArray): ByteArray {
        require(transactionId.size == 12) { "STUN Transaction ID must contain 12 bytes" }
        return ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN)
            .putShort(BINDING_REQUEST.toShort())
            .putShort(0)
            .putInt(MAGIC_COOKIE)
            .put(transactionId)
            .array()
    }

    /** Returns XOR-MAPPED-ADDRESS (preferred) or MAPPED-ADDRESS after validating the response. */
    fun parseBindingSuccess(
        packet: ByteArray,
        offset: Int,
        length: Int,
        expectedTransactionId: ByteArray
    ): Mapping? {
        if (expectedTransactionId.size != 12 || offset < 0 || length < 20 ||
            offset + length > packet.size) return null
        return runCatching {
            val buffer = ByteBuffer.wrap(packet, offset, length).slice().order(ByteOrder.BIG_ENDIAN)
            val messageType = buffer.short.toInt() and 0xffff
            val messageLength = buffer.short.toInt() and 0xffff
            val cookie = buffer.int
            val transactionId = ByteArray(12).also(buffer::get)
            if (messageType != BINDING_SUCCESS || cookie != MAGIC_COOKIE ||
                !transactionId.contentEquals(expectedTransactionId) ||
                messageLength % 4 != 0 || messageLength > length - 20) return@runCatching null

            val bodyEnd = 20 + messageLength
            var xorMapping: Mapping? = null
            var plainMapping: Mapping? = null
            while (buffer.position() + 4 <= bodyEnd) {
                val attributeType = buffer.short.toInt() and 0xffff
                val attributeLength = buffer.short.toInt() and 0xffff
                val valueStart = buffer.position()
                val paddedLength = (attributeLength + 3) and 3.inv()
                if (valueStart + attributeLength > bodyEnd ||
                    valueStart + paddedLength > bodyEnd) return@runCatching null
                if (attributeType == XOR_MAPPED_ADDRESS || attributeType == MAPPED_ADDRESS) {
                    if (attributeLength < 4) return@runCatching null
                    val family = packet[offset + valueStart + 1].toInt() and 0xff
                    val rawPort = ((packet[offset + valueStart + 2].toInt() and 0xff) shl 8) or
                        (packet[offset + valueStart + 3].toInt() and 0xff)
                    val xor = attributeType == XOR_MAPPED_ADDRESS
                    val mappedPort = if (xor) rawPort xor (MAGIC_COOKIE ushr 16) else rawPort
                    val byteCount = when (family) { 0x01 -> 4; 0x02 -> 16; else -> 0 }
                    if (byteCount == 0 || attributeLength != byteCount + 4) return@runCatching null
                    val addressBytes = packet.copyOfRange(
                        offset + valueStart + 4,
                        offset + valueStart + 4 + byteCount
                    )
                    if (xor) {
                        val mask = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
                            .putInt(MAGIC_COOKIE).put(expectedTransactionId).array()
                        for (i in addressBytes.indices) {
                            addressBytes[i] = (addressBytes[i].toInt() xor (mask[i].toInt() and 0xff)).toByte()
                        }
                    }
                    val address = InetAddress.getByAddress(addressBytes).hostAddress.substringBefore('%')
                    val mapping = Mapping(address, mappedPort)
                    if (mappedPort !in 1..65535) return@runCatching null
                    if (xor) xorMapping = mapping else plainMapping = mapping
                }
                buffer.position(valueStart + paddedLength)
            }
            xorMapping ?: plainMapping
        }.getOrNull()
    }
}
