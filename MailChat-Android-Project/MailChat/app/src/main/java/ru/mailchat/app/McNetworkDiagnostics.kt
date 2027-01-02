package ru.mailchat.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import java.net.*
import java.util.concurrent.ConcurrentHashMap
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
    val stunDetails: String = "—",
    val rttMs: String = "—",
    val nat: String = "Не определён",
    /** The exact Android network used for this snapshot; never serialized into reports. */
    val androidNetwork: Network? = null,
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
            "Диагностический UDP/STUN (временный сокет, не P2P listener): " + udp,
            "Диагностический STUN endpoint: " + stunEndpoint,
            "Диагностический STUN попытки: " + stunDetails,
            "RTT: " + rttMs,
            "NAT: " + nat,
            "Предварительные адресные признаки (не P2P candidates): " + p2pCandidates,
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
    private var allNetworksCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var networkLostListener: ((Network, String) -> Unit)? = null
    private val observedNetworkTypes = ConcurrentHashMap<Long, String>()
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
        if (allNetworksCallback == null) {
            val lossCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    observedNetworkTypes[network.networkHandle] =
                        describeNetworkType(connectivity.getNetworkCapabilities(network))
                }
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    observedNetworkTypes[network.networkHandle] = describeNetworkType(capabilities)
                }
                override fun onLost(network: Network) {
                    val type = observedNetworkTypes.remove(network.networkHandle)
                        ?: describeNetworkType(connectivity.getNetworkCapabilities(network))
                    scheduleRefresh()
                    networkLostListener?.invoke(network, type)
                }
            }
            allNetworksCallback = lossCallback
            runCatching {
                connectivity.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities().build(), lossCallback)
            }.onFailure {
                allNetworksCallback = null
                mutableState.value = mutableState.value.copy(
                    restrictions = "Не удалось отслеживать потерю всех сетей: " + it.javaClass.simpleName
                )
            }
        }
        scheduleRefresh()
        pollingJob = scope.launch {
            while (isActive) {
                delay(30_000)
                scheduleRefresh()
            }
        }
    }

    private fun describeNetworkType(capabilities: NetworkCapabilities?): String = when {
        capabilities == null -> "unknown"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Bluetooth"
        else -> "other"
    }

    fun setNetworkLostListener(listener: ((Network, String) -> Unit)?) {
        networkLostListener = listener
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

    @Synchronized
    fun close() {
        stop()
        allNetworksCallback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        allNetworksCallback = null
        networkLostListener = null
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
            val public4 = probe { fetchText("https://api.ipify.org", system.androidNetwork) } ?: "Недоступен"
            val public6 = probe { fetchText("https://api6.ipify.org", system.androidNetwork) } ?: "Недоступен"
            val tcp = probe { testTcp443(system.androidNetwork) }
            val stun = probe { testStun(system.androidNetwork) } ?: StunDiagnosticSummary(emptyList(), "STUN socket setup failed")
            val hasStunMapping = stun.probes.any { it.mapping != null }
            val limitations = mutableListOf<String>()
            if (public4 == "Недоступен" && public6 == "Недоступен") limitations += "публичный IP не получен"
            if (!hasStunMapping) limitations += "UDP/STUN не подтверждён"
            if (tcp == null) limitations += "TCP/443 не подтверждён"
            mutableState.value = system.copy(
                publicIpv4 = public4,
                publicIpv6 = public6,
                tcp443 = tcp?.first ?: "Не проверено",
                udp = if (hasStunMapping) "Доступен (получен STUN Binding Success)" else "Не подтверждён (STUN-ответ не получен или некорректен)",
                stunEndpoint = stun.best?.let { it.endpoint.toString() + " → " + it.mapping } ?: "Ответ не получен",
                stunDetails = stun.details,
                rttMs = stun.best?.elapsedMs?.let { it.toString() + " мс" } ?: "—",
                nat = "Не определён: STUN-наблюдений недостаточно для классификации NAT",
                p2pCandidates = "host: " + (if (system.localIpv4 != "—" || system.localIpv6 != "—") "есть" else "нет") +
                    "; srflx: " + (if (hasStunMapping) "есть" else "нет"),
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
        // Only addresses advertised by the active Android Network are eligible.
        // Do not scan NetworkInterface globally: VPN/tun and stale interfaces can
        // otherwise win the "first address" race and be reported as the active path.
        val activeAddresses = links?.linkAddresses?.map { it.address }.orEmpty()
        val ipv4 = activeAddresses.firstOrNull {
            it is Inet4Address && !it.isAnyLocalAddress && !it.isLoopbackAddress &&
                !it.isLinkLocalAddress && !it.isMulticastAddress
        }?.hostAddress ?: "—"
        val ipv6 = activeAddresses.firstOrNull {
            it is Inet6Address && !it.isAnyLocalAddress && !it.isLoopbackAddress &&
                !it.isLinkLocalAddress && !it.isSiteLocalAddress && !it.isMulticastAddress
        }?.hostAddress?.substringBefore('%') ?: "—"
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
            androidNetwork = network,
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

    private data class StunDiagnosticSummary(
        val probes: List<McStunBinding.Probe>,
        val setupFailure: String = ""
    ) {
        val best: McStunBinding.Probe? get() = probes.firstOrNull { it.mapping != null }
        val details: String get() = probes.joinToString("; ") { probe ->
            probe.endpoint.toString() + " [" + probe.status + "]" +
                (probe.mapping?.let { " mapped=" + it } ?: "") +
                (probe.serverAddress.takeIf { it.isNotBlank() }?.let { " server=" + it } ?: "") +
                (probe.reason.takeIf { it.isNotBlank() }?.let { " reason=" + it } ?: "")
        }.ifBlank { setupFailure.ifBlank { "STUN не выполнялся" } }
    }

    private fun fetchText(address: String, network: Network?): String {
        val url = URL(address)
        val connection = (network?.openConnection(url) ?: url.openConnection()) as HttpsURLConnection
        connection.connectTimeout = 2500
        connection.readTimeout = 2500
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", "MC-Network-Diagnostics/2")
        return try {
            connection.inputStream.bufferedReader().use { it.readText().trim().take(80) }
        } finally {
            connection.disconnect()
        }
    }

    private fun testTcp443(network: Network?): Pair<String, Long> {
        val started = System.nanoTime()
        Socket().use { socket ->
            network?.bindSocket(socket)
            socket.connect(InetSocketAddress("1.1.1.1", 443), 1800)
        }
        return "Доступен" to ((System.nanoTime() - started) / 1_000_000L)
    }

    private fun testStun(network: Network?): StunDiagnosticSummary = try {
        val probes = DatagramSocket(null).use { socket ->
            network?.bindSocket(socket)
            socket.bind(InetSocketAddress(0))
            McStunBinding.probe(socket, network, addressFamily = 4)
        }
        StunDiagnosticSummary(probes)
    } catch (e: Exception) {
        StunDiagnosticSummary(emptyList(), "STUN socket setup failed: " +
            e.javaClass.simpleName + ": " + e.message.orEmpty().take(140))
    }
}
