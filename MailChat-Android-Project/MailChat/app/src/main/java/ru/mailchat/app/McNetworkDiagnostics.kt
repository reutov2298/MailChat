package ru.mailchat.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import java.net.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

data class McNetworkSnapshot(
    val deviceModel: String = android.os.Build.MODEL ?: "Неизвестно",
    val androidVersion: String = android.os.Build.VERSION.RELEASE ?: "Неизвестно",
    val appVersion: String = BuildConfig.VERSION_NAME,
    val networkType: String = "Проверяется",
    val interfaceName: String = "—",
    val localIpv4: String = "—",
    val localIpv6: String = "—",
    val publicIpv4: String = "Проверяется",
    val publicIpv6: String = "Проверяется",
    val dnsServers: String = "—",
    val mtu: String = "—",
    val signalStrength: String = "Не определено",
    val downstreamBandwidth: String = "Не предоставлено",
    val upstreamBandwidth: String = "Не предоставлено",
    val metered: String = "Не определено",
    val vpn: String = "Не определено",
    val routes: String = "—",
    val proxy: String = "Не настроен",
    val internet: String = "Проверяется",
    val tcp443: String = "Проверяется",
    val udp: String = "Проверяется",
    val stunEndpoint: String = "Проверяется",
    val rttMs: String = "—",
    val nat: String = "Не определён",
    val p2pCandidates: String = "—",
    val restrictions: String = "Проверяется",
    val updatedAt: Long = 0L,
    val checking: Boolean = true
) {
    fun toReport(): String {
        val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            .format(java.util.Date(if (updatedAt > 0) updatedAt else System.currentTimeMillis()))
        return listOf(
            "MC — Сетевой отчёт",
            "Формат: 1",
            "ID отчёта: " + UUID.randomUUID(),
            "Время: " + time,
            "Устройство: " + deviceModel,
            "Android: " + androidVersion,
            "MC: " + appVersion,
            "Сеть: " + networkType,
            "Интерфейс: " + interfaceName,
            "Локальный IPv4: " + localIpv4,
            "Локальный IPv6: " + localIpv6,
            "Публичный IPv4: " + publicIpv4,
            "Публичный IPv6: " + publicIpv6,
            "DNS: " + dnsServers,
            "MTU: " + mtu,
            "Сигнал: " + signalStrength,
            "Пропускная способность вниз (оценка): " + downstreamBandwidth,
            "Пропускная способность вверх (оценка): " + upstreamBandwidth,
            "Сеть тарифицируется: " + metered,
            "VPN: " + vpn,
            "Маршруты: " + routes,
            "Прокси: " + proxy,
            "Интернет: " + internet,
            "TCP/443: " + tcp443,
            "UDP/STUN: " + udp,
            "STUN endpoint: " + stunEndpoint,
            "RTT: " + rttMs,
            "NAT: " + nat,
            "P2P-кандидаты: " + p2pCandidates,
            "Ограничения: " + restrictions,
            "Примечание: NAT/CGNAT и входящая доступность требуют дополнительных проверок; неизвестные значения не предполагаются."
        ).joinToString("\n")
    }
}

class McNetworkDiagnostics(context: Context) {
    private val appContext = context.applicationContext
    private val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow(McNetworkSnapshot())
    val state: StateFlow<McNetworkSnapshot> = mutableState.asStateFlow()
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var refreshJob: Job? = null
    private var pollingJob: Job? = null

    @Synchronized
    fun start() {
        if (callback != null) return
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { scheduleRefresh() }
            override fun onLost(network: Network) { scheduleRefresh() }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { scheduleRefresh() }
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) { scheduleRefresh() }
        }
        callback = networkCallback
        runCatching { connectivity.registerDefaultNetworkCallback(networkCallback) }
            .onFailure { mutableState.value = mutableState.value.copy(restrictions = "Не удалось отслеживать сеть: " + it.javaClass.simpleName) }
        scheduleRefresh()
        pollingJob = scope.launch {
            while (isActive) {
                delay(30_000)
                scheduleRefresh()
            }
        }
    }

    @Synchronized
    fun stop() {
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null
        pollingJob?.cancel()
        pollingJob = null
        refreshJob?.cancel()
        refreshJob = null
    }

    fun close() {
        stop()
        scope.cancel()
    }

    suspend fun refreshNow(): McNetworkSnapshot {
        val previousUpdate = mutableState.value.updatedAt
        scheduleRefresh()
        return withTimeout(20_000L) {
            state.first { !it.checking && it.updatedAt > previousUpdate }
        }
    }

    fun report(): String = mutableState.value.toReport()

    @Synchronized
    private fun scheduleRefresh() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            delay(250)
            val system = readSystemSnapshot()
            mutableState.value = system
            val public4 = probe { fetchText("https://api.ipify.org") } ?: "Недоступен"
            val public6 = probe { fetchText("https://api6.ipify.org") } ?: "Недоступен"
            val tcp = probe { testTcp443() }
            val stun = probe { testStun() }
            val limitations = mutableListOf<String>()
            if (public4 == "Недоступен" && public6 == "Недоступен") limitations += "публичный IP не получен"
            if (stun == null) limitations += "UDP/STUN не подтверждён"
            if (tcp == null) limitations += "TCP/443 не подтверждён"
            mutableState.value = system.copy(
                publicIpv4 = public4,
                publicIpv6 = public6,
                tcp443 = tcp?.first ?: "Не проверено",
                udp = if (stun != null) "Доступен (STUN-ответ получен)" else "Не подтверждён (STUN недоступен)",
                stunEndpoint = stun?.second ?: "Ответ не получен",
                rttMs = stun?.third?.let { it.toString() + " мс" } ?: "—",
                nat = "Не определён: одного STUN-теста недостаточно",
                p2pCandidates = "host: " + (if (system.localIpv4 != "—" || system.localIpv6 != "—") "есть" else "нет") +
                    "; srflx: " + (if (stun != null) "есть" else "нет"),
                restrictions = limitations.joinToString("; ").ifBlank { "Явных ограничений по выполненным проверкам нет" },
                updatedAt = System.currentTimeMillis(),
                checking = false
            )
        }
    }

    private suspend fun readSystemSnapshot(): McNetworkSnapshot = withContext(Dispatchers.IO) {
        val network = connectivity.activeNetwork
        val caps = network?.let(connectivity::getNetworkCapabilities)
        val links = network?.let(connectivity::getLinkProperties)
        val type = when {
            caps == null -> "Нет активной сети"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Мобильная сеть"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Bluetooth"
            else -> "Другая сеть"
        }
        val addresses = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { iface -> iface.inetAddresses.toList().filterNot { it.isLoopbackAddress }.map { iface.name to it } }
        }.getOrDefault(emptyList())
        val ipv4 = addresses.firstOrNull { it.second is Inet4Address }?.second?.hostAddress ?: "—"
        val ipv6 = addresses.firstOrNull { it.second is Inet6Address && !it.second.isLinkLocalAddress }?.second?.hostAddress?.substringBefore('%') ?: "—"
        val dns = links?.dnsServers?.joinToString(", ") { it.hostAddress ?: it.toString() } ?: "—"
        val internet = when {
            caps == null -> "Нет активной сети"
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "Сеть без INTERNET capability"
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> "Доступен (Android validated)"
            else -> "Сеть обнаружена, интернет не подтверждён"
        }
        McNetworkSnapshot(
            networkType = type,
            interfaceName = links?.interfaceName ?: "—",
            localIpv4 = ipv4,
            localIpv6 = ipv6,
            dnsServers = dns,
            mtu = links?.mtu?.takeIf { it > 0 }?.let { it.toString() + " байт" } ?: "Не определён",
            signalStrength = if (android.os.Build.VERSION.SDK_INT >= 29) caps?.signalStrength?.takeIf { it != Int.MIN_VALUE }?.let { it.toString() + " dBm" } ?: "Не предоставлен" else "API Android не поддерживает",
            downstreamBandwidth = caps?.linkDownstreamBandwidthKbps?.takeIf { it > 0 }?.let { it.toString() + " kbit/s" } ?: "Не предоставлено",
            upstreamBandwidth = caps?.linkUpstreamBandwidthKbps?.takeIf { it > 0 }?.let { it.toString() + " kbit/s" } ?: "Не предоставлено",
            metered = when { caps == null -> "Не определено"; caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> "Нет"; else -> "Да или не подтверждено как безлимитная" },
            vpn = if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) "Да" else if (caps == null) "Не определено" else "Нет",
            routes = links?.routes?.joinToString("; ") { route -> route.destination.toString() + " via " + (route.gateway?.hostAddress ?: "direct") } ?: "—",
            proxy = links?.httpProxy?.let { it.host + ":" + it.port } ?: "Не настроен",
            internet = internet,
            tcp443 = "Проверяется",
            udp = "Проверяется",
            stunEndpoint = "Проверяется",
            restrictions = "Выполняются проверки",
            updatedAt = System.currentTimeMillis(),
            checking = true
        )
    }

    private suspend fun <T> probe(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun fetchText(address: String): String {
        val connection = URL(address).openConnection() as HttpsURLConnection
        connection.connectTimeout = 2500
        connection.readTimeout = 2500
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", "MC-Network-Diagnostics/1")
        return try {
            connection.inputStream.bufferedReader().use { it.readText().trim().take(80) }
        } finally {
            connection.disconnect()
        }
    }

    private fun testTcp443(): Pair<String, Long> {
        val started = System.nanoTime()
        Socket().use { it.connect(InetSocketAddress("1.1.1.1", 443), 1800) }
        return "Доступен" to ((System.nanoTime() - started) / 1_000_000L)
    }

    private fun testStun(): Triple<String, String, Long>? {
        val host = "stun.l.google.com"
        val tx = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val request = ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN)
            .putShort(0x0001.toShort()).putShort(0x0000.toShort()).putInt(0x2112A442).put(tx).array()
        DatagramSocket().use { socket ->
            socket.soTimeout = 2200
            val started = System.nanoTime()
            socket.send(DatagramPacket(request, request.size, InetAddress.getByName(host), 19302))
            val response = ByteArray(1500)
            val packet = DatagramPacket(response, response.size)
            socket.receive(packet)
            val rtt = (System.nanoTime() - started) / 1_000_000L
            if (packet.length < 20) return null
            val buffer = ByteBuffer.wrap(response, 0, packet.length).order(ByteOrder.BIG_ENDIAN)
            val messageType = buffer.short.toInt() and 0xffff
            val messageLength = buffer.short.toInt() and 0xffff
            val cookie = buffer.int
            if (messageType != 0x0101 || cookie != 0x2112A442 || messageLength + 20 > packet.length) return null
            val responseTx = ByteArray(12)
            buffer.get(responseTx)
            if (!responseTx.contentEquals(tx)) return null
            var mapped = "Адрес не найден"
            while (buffer.position() + 4 <= packet.length) {
                val attrType = buffer.short.toInt() and 0xffff
                val attrLength = buffer.short.toInt() and 0xffff
                if (buffer.position() + attrLength > packet.length) break
                val start = buffer.position()
                if (attrType == 0x0020 || attrType == 0x0001) {
                    val family = response[start + 1].toInt() and 0xff
                    val rawPort = ((response[start + 2].toInt() and 0xff) shl 8) or (response[start + 3].toInt() and 0xff)
                    val xor = attrType == 0x0020
                    val mappedPort = if (xor) rawPort xor 0x2112 else rawPort
                    val bytes = when (family) {
                        0x01 -> response.copyOfRange(start + 4, start + 8)
                        0x02 -> response.copyOfRange(start + 4, start + 20)
                        else -> null
                    }
                    if (bytes != null) {
                        if (xor) {
                            val mask = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).putInt(0x2112A442).put(tx).array()
                            for (i in bytes.indices) bytes[i] = (bytes[i].toInt() xor (mask[i].toInt() and 0xff)).toByte()
                        }
                        mapped = InetAddress.getByAddress(bytes).hostAddress + ":" + mappedPort
                    }
                    break
                }
                buffer.position(start + attrLength + (attrLength % 4))
            }
            return Triple("Доступен", mapped, rtt)
        }
    }
}
