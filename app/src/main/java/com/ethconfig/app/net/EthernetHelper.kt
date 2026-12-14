package com.ethconfig.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.util.Log
import com.ethconfig.app.shell.ShizukuNetworkManager
import com.ethconfig.app.shell.RootChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * Manages network configuration.
 *
 * Static IPv4 is applied through IEthernetManager on the shell (UID 2000) side,
 * so that ConnectivityService registers eth0 as a real Android network instead of
 * only writing an address onto the interface. INetworkManagementService remains as
 * a degraded fallback that changes the interface without network registration.
 */
class EthernetHelper(private val context: Context) {

    enum class InterfaceType { ETHERNET, WIFI, OTHER }

    companion object {
        private const val TAG = "EthernetHelper"
        val COMMON_GATEWAYS = listOf(
            "192.168.1.1", "192.168.0.1", "192.168.2.1",
            "10.0.0.1", "172.16.0.1", "192.168.10.1", "192.168.100.1"
        )
        val COMMON_PORTS = listOf(80, 443, 8080, 8443, 22, 5000, 8123)
    }

    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    fun getInterfaceType(name: String): InterfaceType {
        return when {
            name.startsWith("eth") || name.startsWith("usb") -> InterfaceType.ETHERNET
            name.startsWith("wlan") -> InterfaceType.WIFI
            else -> InterfaceType.OTHER
        }
    }

    fun getAllInterfaces(): List<InterfaceInfo> {
        return try {
            NetworkInterface.getNetworkInterfaces().toList().mapNotNull { ni ->
                val type = getInterfaceType(ni.name)
                if (type == InterfaceType.OTHER) return@mapNotNull null
                val addresses = ni.inetAddresses.toList().filter { it is java.net.Inet4Address }.map { it.hostAddress }
                if (addresses.isEmpty() && !ni.isUp) return@mapNotNull null
                InterfaceInfo(ni.name, ni.displayName, ni.isUp, addresses, type)
            }.sortedBy { it.type != InterfaceType.ETHERNET }
        } catch (e: Exception) { emptyList() }
    }

    /**
     * True when ConnectivityService holds an Ethernet network for this interface.
     * This is the only trustworthy local proof that Android registered the network
     * (NetworkAgent + LinkProperties), as opposed to a bare address on the interface.
     */
    fun isEthernetNetworkRegistered(interfaceName: String? = null): Boolean {
        return try {
            connectivityManager.allNetworks.any { network ->
                val capabilities = connectivityManager.getNetworkCapabilities(network)
                    ?: return@any false
                if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    return@any false
                }
                val linkProperties = connectivityManager.getLinkProperties(network)
                interfaceName == null || linkProperties?.interfaceName == interfaceName
            }
        } catch (e: Exception) {
            Log.e(TAG, "isEthernetNetworkRegistered failed", e)
            false
        }
    }

    /** LinkProperties of the Ethernet network ConnectivityService holds for this interface. */
    fun getEthernetLinkProperties(interfaceName: String? = null): LinkProperties? {
        return try {
            connectivityManager.allNetworks.firstNotNullOfOrNull { network ->
                val capabilities = connectivityManager.getNetworkCapabilities(network)
                    ?: return@firstNotNullOfOrNull null
                if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    return@firstNotNullOfOrNull null
                }
                val linkProperties = connectivityManager.getLinkProperties(network)
                    ?: return@firstNotNullOfOrNull null
                if (interfaceName == null || linkProperties.interfaceName == interfaceName) {
                    linkProperties
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "getEthernetLinkProperties failed", e)
            null
        }
    }

    private suspend fun awaitEthernetRegistration(
        interfaceName: String,
        attempts: Int = 5,
        intervalMs: Long = 800L
    ): Boolean {
        repeat(attempts) { index ->
            if (isEthernetNetworkRegistered(interfaceName)) return true
            if (index < attempts - 1) delay(intervalMs)
        }
        return isEthernetNetworkRegistered(interfaceName)
    }

    private fun isSameSubnet(ip: String, gateway: String, prefixLength: Int): Boolean {
        return try {
            val ipBytes = InetAddress.getByName(ip).address
            val gatewayBytes = InetAddress.getByName(gateway).address

            if (ipBytes.size != 4 || gatewayBytes.size != 4) return false

            val mask = if (prefixLength <= 0) 0 else (-1 shl (32 - prefixLength))
            val ipInt = ipBytes.fold(0) { acc, byte -> (acc shl 8) or (byte.toInt() and 0xFF) }
            val gatewayInt = gatewayBytes.fold(0) { acc, byte -> (acc shl 8) or (byte.toInt() and 0xFF) }

            (ipInt and mask) == (gatewayInt and mask)
        } catch (e: Exception) {
            false
        }
    }

    fun getNetworkStatus(): NetworkStatus {
        val activeNetwork = connectivityManager.activeNetwork
        val activeLinkProps = connectivityManager.getLinkProperties(activeNetwork)

        val allInterfaces = getAllInterfaces()
        val ethIface = allInterfaces.find { it.type == InterfaceType.ETHERNET }

        val isConnected = ethIface?.isUp == true

        // Ethernet values must come from the Ethernet network itself. Taking them from
        // the active network leaks Wi-Fi DHCP gateway/DNS into the eth0 rows.
        val ethLinkProps = ethIface?.name?.let { getEthernetLinkProperties(it) }
        val shownLinkProps = if (ethIface != null) ethLinkProps else activeLinkProps

        return NetworkStatus(
            connected = isConnected,
            interfaceName = ethIface?.name ?: activeLinkProps?.interfaceName,
            ipAddress = ethIface?.addresses?.firstOrNull()
                ?: shownLinkProps?.linkAddresses?.firstOrNull { it.address is java.net.Inet4Address }?.address?.hostAddress,
            gateway = shownLinkProps?.routes
                ?.firstOrNull { it.isDefaultRoute && it.gateway is java.net.Inet4Address }
                ?.gateway?.hostAddress,
            dns = shownLinkProps?.dnsServers
                ?.mapNotNull { if (it is java.net.Inet4Address) it.hostAddress else null }
                ?: emptyList(),
            linkProperties = shownLinkProps,
            allInterfaces = allInterfaces,
            networkRegistered = ethIface?.name?.let { isEthernetNetworkRegistered(it) } ?: false
        )
    }

    /**
     * Applies static IPv4 the system way: IEthernetManager.setConfiguration(STATIC).
     * Falls back to INetworkManagementService.setInterfaceConfig when the service
     * rejects the caller, and reports that degradation explicitly.
     */
    suspend fun setStaticIp(
        ip: String,
        prefixLength: Int = 24,
        gateway: String,
        dns: String = gateway,
        customInterface: String? = null
    ): ConfigResult {
        val iface = customInterface ?: getNetworkStatus().interfaceName
            ?: return ConfigResult(false, "", "No interface")
        if (getInterfaceType(iface) == InterfaceType.WIFI) {
            return ConfigResult(false, "WIFI_REDIRECT", "Please use System Settings for Wi-Fi")
        }

        val manager = ShizukuNetworkManager(context)
        val stages = mutableListOf<Stage>()

        if (gateway.isNotBlank()) {
            stages += Stage(
                "Gateway in subnet",
                isSameSubnet(ip, gateway, prefixLength),
                "gateway $gateway vs $ip/$prefixLength"
            )
        }

        // Root first: UID 0 passes the NETWORK_STACK check inside EthernetManagerService,
        // so the system itself applies address, default route and DNS. Shizuku is optional.
        var rootFailure: ShizukuNetworkManager.ServiceReply? = null

        if (!RootChannel.isAvailable()) {
            stages += Stage("Root shell", false, RootChannel.diagnostics())
        }

        if (RootChannel.isAvailable()) {
            val rootReply = try {
                RootChannel.setStaticConfig(context, iface, ip, prefixLength, gateway, dns, "")
            } catch (e: Exception) {
                Log.e(TAG, "root setConfiguration failed", e)
                ShizukuNetworkManager.parse(
                    "RESULT=ERROR\nSTAGE=root\nMESSAGE=${e.message ?: e.javaClass.simpleName}"
                )
            }

            if (rootReply.ok) {
                val appliedIp = rootReply.ip.ifBlank { "$ip/$prefixLength" }
                stages += Stage(
                    "setConfiguration as UID 0 (root)",
                    true,
                    "accepted by EthernetManagerService"
                )
                stages += Stage("IPv4 applied", true, appliedIp)
                stages += Stage(
                    "Gateway",
                    rootReply.gateway.isNotBlank(),
                    rootReply.gateway.ifBlank { "not reported by service" }
                )
                if (dns.isNotBlank()) {
                    stages += Stage(
                        "DNS",
                        rootReply.dns.isNotBlank(),
                        rootReply.dns.ifBlank { "not reported by service" }
                    )
                }

                val registered = awaitEthernetRegistration(iface, attempts = 8, intervalMs = 700L)
                val linkProperties = getEthernetLinkProperties(iface)
                val hasGatewayRoute = linkProperties?.routes?.any {
                    it.isDefaultRoute && it.gateway is java.net.Inet4Address
                } == true
                val hasSystemDns = !linkProperties?.dnsServers.isNullOrEmpty()

                stages += Stage(
                    "Android network registered",
                    registered,
                    if (registered) "ConnectivityService has Ethernet network on $iface"
                    else "no Ethernet NetworkAgent found"
                )
                stages += Stage(
                    "Default route in LinkProperties",
                    hasGatewayRoute,
                    linkProperties?.routes
                        ?.firstOrNull { it.isDefaultRoute }?.toString()
                        ?: "default route not reported yet"
                )
                if (dns.isNotBlank()) {
                    stages += Stage(
                        "DNS in LinkProperties",
                        hasSystemDns,
                        linkProperties?.dnsServers?.joinToString(",") ?: ""
                    )
                }

                val message = if (registered) {
                    buildString {
                        append("Ethernet network configured via root: $appliedIp, gw ${rootReply.gateway.ifBlank { gateway }}")
                        if (dns.isNotBlank()) append(", DNS ${rootReply.dns.ifBlank { dns }}")
                    }
                } else {
                    "Configuration accepted via root ($appliedIp), but Android did not register the network yet"
                }

                return ConfigResult(
                    success = registered,
                    code = if (registered) "" else "NOT_REGISTERED",
                    message = message,
                    stages = stages
                )
            }

            rootFailure = rootReply
            stages += Stage(
                "setConfiguration as UID 0 (root)",
                false,
                rootReply.describeFailure()
            )
        }

        val reply = try {
            manager.ethernetSetStaticConfig(iface, ip, prefixLength, gateway, dns, "")
        } catch (e: Exception) {
            Log.e(TAG, "setStaticIp: shell call failed", e)
            if (rootFailure != null) {
                return ConfigResult(
                    false, rootFailure.kind,
                    "Root configuration failed: ${rootFailure.describeFailure()}",
                    stages
                )
            }
            return ConfigResult(
                false, "SHIZUKU",
                "Shizuku call failed: ${e.message ?: e.javaClass.simpleName}",
                stages
            )
        }

        if (reply.ok) {
            val appliedIp = reply.ip.ifBlank { "$ip/$prefixLength" }
            stages += Stage("IPv4 applied", true, appliedIp)
            stages += Stage(
                "Gateway",
                reply.gateway.isNotBlank(),
                reply.gateway.ifBlank { "not reported by service" }
            )
            if (dns.isNotBlank()) {
                stages += Stage(
                    "DNS",
                    reply.dns.isNotBlank(),
                    reply.dns.ifBlank { "not reported by service" }
                )
            }

            var registered = awaitEthernetRegistration(iface)

            if (!registered) {
                Log.e(TAG, "network not registered yet, trying enableInterface")
                try {
                    manager.ethernetEnable(iface)
                } catch (e: Exception) {
                    Log.e(TAG, "enableInterface failed", e)
                }
                registered = awaitEthernetRegistration(iface, attempts = 6)
            }

            stages += Stage(
                "Android network registered",
                registered,
                if (registered) "ConnectivityService has Ethernet network on $iface"
                else "no Ethernet NetworkAgent found"
            )

            val message = if (registered) {
                "Ethernet network configured: $appliedIp, gw ${reply.gateway.ifBlank { gateway }}, DNS ${reply.dns.ifBlank { dns }}"
            } else {
                "Interface configured with $appliedIp, but Android did not register the network (no NetworkAgent on $iface)"
            }

            return ConfigResult(
                success = registered,
                code = if (registered) "" else "NOT_REGISTERED",
                message = message,
                stages = stages
            )
        }

        if (reply.securityDenied) {
            stages += Stage(
                "IEthernetManager.setConfiguration",
                false,
                reply.describeFailure()
            )

            val fallback = try {
                manager.setStaticIpv4(iface, ip, prefixLength)
            } catch (e: Exception) {
                Log.e(TAG, "fallback INMS failed", e)
                null
            }

            if (fallback != null && fallback.ok) {
                stages += Stage("IPv4 applied (INMS fallback)", true, fallback.ip)

                // The address alone does not prove the system-side result: read what
                // ConnectivityService actually holds for this interface.
                // The EthernetNetworkFactory creates its agent a moment after the
                // address lands on the interface, so poll instead of sampling once.
                val registered = awaitEthernetRegistration(iface, attempts = 6, intervalMs = 700L)
                val linkProperties = getEthernetLinkProperties(iface)
                val hasGateway = linkProperties?.routes?.any {
                    it.isDefaultRoute && it.gateway is java.net.Inet4Address
                } == true
                val hasDns = !linkProperties?.dnsServers.isNullOrEmpty()

                stages += Stage(
                    "Android network registered",
                    registered,
                    if (registered) "ConnectivityService tracks $iface"
                    else "no Ethernet NetworkAgent for $iface"
                )
                stages += Stage(
                    "Gateway route",
                    hasGateway,
                    if (hasGateway) linkProperties?.routes
                        ?.firstOrNull { it.isDefaultRoute }?.toString().orEmpty()
                    else "not installed: setConfiguration needs NETWORK_STACK"
                )
                stages += Stage(
                    "DNS in LinkProperties",
                    hasDns,
                    if (hasDns) linkProperties?.dnsServers?.joinToString(",").orEmpty()
                    else "empty: setConfiguration needs NETWORK_STACK"
                )

                val message = buildString {
                    append("IP applied to $iface through INetworkManagementService. ")
                    if (registered) {
                        append("Android tracks the network")
                    } else {
                        append("Android does not register the network")
                    }
                    append(", but gateway and DNS were rejected: ")
                    append(reply.describeFailure())
                }

                return ConfigResult(false, "SECURITY_FALLBACK", message, stages)
            }

            stages += Stage(
                "IPv4 applied (INMS fallback)",
                false,
                fallback?.describeFailure() ?: "call failed"
            )

            return ConfigResult(
                false, "SECURITY",
                "EthernetManager denied the request: ${reply.describeFailure()}",
                stages
            )
        }

        stages += Stage("IEthernetManager.setConfiguration", false, reply.describeFailure())

        return ConfigResult(
            false, reply.kind,
            "Ethernet configuration failed: ${reply.describeFailure()}",
            stages
        )
    }

    /**
     * Restores DHCP through IEthernetManager.setConfiguration(DHCP) so the system
     * owns the interface again. Falls back to clearing addresses only when denied.
     */
    suspend fun resetIp(customInterface: String? = null): ConfigResult {
        val iface = customInterface ?: getNetworkStatus().interfaceName
            ?: return ConfigResult(false, "", "No interface")

        val manager = ShizukuNetworkManager(context)
        val stages = mutableListOf<Stage>()

        // Same order as setStaticIp: try UID 0 first when root is available.
        var rootFailure: ShizukuNetworkManager.ServiceReply? = null

        if (!RootChannel.isAvailable()) {
            stages += Stage("Root shell", false, RootChannel.diagnostics())
        }

        if (RootChannel.isAvailable()) {
            val rootReply = try {
                RootChannel.setDhcp(context, iface)
            } catch (e: Exception) {
                Log.e(TAG, "root setDhcp failed", e)
                ShizukuNetworkManager.parse(
                    "RESULT=ERROR\nSTAGE=root\nMESSAGE=${e.message ?: e.javaClass.simpleName}"
                )
            }

            if (rootReply.ok) {
                stages += Stage(
                    "DHCP requested as UID 0 (root)",
                    true,
                    rootReply.assignment.ifBlank { "DHCP" }
                )
                stages += Stage(
                    "IPv4 lease",
                    false,
                    "waiting for DHCP: reconnect the cable or wait a few seconds"
                )
                return ConfigResult(
                    true, "",
                    "DHCP requested on $iface through EthernetManager as root",
                    stages
                )
            }

            rootFailure = rootReply
            stages += Stage(
                "DHCP request as UID 0 (root)",
                false,
                rootReply.describeFailure()
            )
        }

        val reply = try {
            manager.ethernetSetDhcp(iface)
        } catch (e: Exception) {
            Log.e(TAG, "resetIp: shell call failed", e)
            if (rootFailure != null) {
                return ConfigResult(
                    false, rootFailure.kind,
                    "Root DHCP request failed: ${rootFailure.describeFailure()}",
                    stages
                )
            }
            return ConfigResult(
                false, "SHIZUKU",
                "Shizuku call failed: ${e.message ?: e.javaClass.simpleName}",
                stages
            )
        }

        if (reply.ok) {
            stages += Stage(
                "DHCP requested",
                true,
                reply.assignment.ifBlank { "DHCP" }
            )
            stages += Stage(
                "IPv4 lease",
                false,
                "waiting for DHCP: reconnect the cable or wait a few seconds"
            )
            return ConfigResult(
                true, "",
                "DHCP requested on $iface through EthernetManager; the system will lease an address",
                stages
            )
        }

        if (reply.securityDenied) {
            stages += Stage("IEthernetManager.setConfiguration(DHCP)", false, reply.describeFailure())

            val fallback = try {
                manager.clearInterfaceAddresses(iface)
            } catch (e: Exception) {
                null
            }

            if (fallback != null && fallback.ok) {
                stages += Stage("Addresses cleared (INMS fallback)", true, iface)
                return ConfigResult(
                    false, "SECURITY_FALLBACK",
                    "DHCP was not requested (EthernetManager denied), addresses cleared instead; reconnect the cable to trigger DHCP",
                    stages
                )
            }

            return ConfigResult(
                false, "SECURITY",
                "Restore DHCP denied: ${reply.describeFailure()}",
                stages
            )
        }

        stages += Stage("DHCP requested", false, reply.describeFailure())
        return ConfigResult(
            false, reply.kind,
            "Restore DHCP failed: ${reply.describeFailure()}",
            stages
        )
    }

    suspend fun ping(host: String, timeoutMs: Int = 2000): PingResult = withContext(Dispatchers.IO) {
        // Real ICMP through the shell user: InetAddress.isReachable() falls back to
        // TCP echo, which routers usually refuse, so a live gateway would look dead.
        val shellReply = try {
            ShizukuNetworkManager(context).pingHost(host, count = 1)
        } catch (e: Exception) {
            Log.e(TAG, "shell ping failed, falling back to Java", e)
            null
        }

        if (shellReply != null && shellReply.ok) {
            val received = shellReply.fields["RECEIVED"]?.toIntOrNull() ?: 0
            val rtt = shellReply.fields["RTT"]?.toDoubleOrNull()?.toLong() ?: 0L
            return@withContext if (received > 0) {
                PingResult(true, rtt, null)
            } else {
                PingResult(false, 0, "100% packet loss")
            }
        }

        try {
            val addr = InetAddress.getAllByName(host).firstOrNull { it is java.net.Inet4Address }
                ?: return@withContext PingResult(false, 0, "No IPv4")
            val startTime = System.currentTimeMillis()
            val reachable = addr.isReachable(timeoutMs)
            val elapsed = System.currentTimeMillis() - startTime
            PingResult(reachable, elapsed, if (!reachable) "Timeout" else null)
        } catch (e: Exception) { PingResult(false, 0, e.message) }
    }

    /** Multi-packet ICMP summary for the gateway diagnostic card. */
    suspend fun pingDetailed(host: String, count: Int = 4): String {
        val reply = try {
            ShizukuNetworkManager(context).pingHost(host, count)
        } catch (e: Exception) {
            return "failed: ${e.message ?: e.javaClass.simpleName}"
        }

        if (!reply.ok) return "failed: ${reply.describeFailure()}"

        val sent = reply.fields["SENT"] ?: "?"
        val received = reply.fields["RECEIVED"] ?: "0"
        val loss = reply.fields["LOSS"] ?: "?"
        val rtt = reply.fields["RTT"].orEmpty()

        val summary = buildString {
            append("$received/$sent replies, loss $loss%")
            if (rtt.isNotBlank()) append(", RTT $rtt ms")
        }

        val packets = reply.fields["PACKETS"].orEmpty()
            .split(" | ")
            .map { it.trim() }
            .filter { it.isNotBlank() }

        return if (packets.isEmpty()) summary else summary + "\n" + packets.joinToString("\n")
    }

    suspend fun scanPorts(host: String, ports: List<Int> = COMMON_PORTS): List<ServiceInfo> = withContext(Dispatchers.IO) {
        ports.mapNotNull { port ->
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(host, port), 500)
                    val type = detectService(s, port)
                    ServiceInfo(port, type)
                }
            } catch (e: Exception) { null }
        }
    }

    data class NetworkStatus(
        val connected: Boolean,
        val interfaceName: String?,
        val ipAddress: String?,
        val gateway: String?,
        val dns: List<String>,
        val linkProperties: LinkProperties?,
        val allInterfaces: List<InterfaceInfo> = emptyList(),
        val networkRegistered: Boolean = false
    )
    data class InterfaceInfo(val name: String, val displayName: String, val isUp: Boolean, val addresses: List<String>, val type: InterfaceType)

    data class Stage(val name: String, val ok: Boolean, val detail: String = "")

    data class ConfigResult(
        val success: Boolean,
        val code: String = "",
        val message: String = "",
        val stages: List<Stage> = emptyList()
    )

    data class PingResult(val reachable: Boolean, val timeMs: Long, val message: String? = null)

    data class ServiceInfo(val port: Int, val type: String)
    data class HostInfo(val ip: String, val rttMs: Long, val hostname: String? = null, val services: List<ServiceInfo> = emptyList())

    enum class ScanMode { QUICK, CUSTOM }

    /**
     * @param scanMode QUICK = COMMON_PORTS, CUSTOM = user port list
     * @param customPorts user-saved port list (used when scanMode == CUSTOM)
     */
    suspend fun scanSubnet(
        subnet: String,
        onProgress: (Float) -> Unit,
        scanMode: ScanMode = ScanMode.QUICK,
        customPorts: List<Int> = COMMON_PORTS
    ): List<HostInfo> = withContext(Dispatchers.IO) {
        val base = subnet.replace("/24", "").replace("/16", "").trim()
        val parts = base.split(".")
        if (parts.size != 4) return@withContext emptyList()
        val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"

        val portList = when (scanMode) {
            ScanMode.QUICK -> COMMON_PORTS
            ScanMode.CUSTOM -> customPorts
        }

        val results = java.util.concurrent.ConcurrentLinkedQueue<HostInfo>()
        val counter = java.util.concurrent.atomic.AtomicInteger(0)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(32)

        (1..254).forEach { i ->
            pool.submit {
                val ip = "$prefix.$i"
                try {
                    val addr = InetAddress.getByName(ip)
                    val start = System.currentTimeMillis()

                    // 存活判定：isReachable 或连接端口列表任一成功
                    val reachable = addr.isReachable(800) || try {
                        var portOk = false
                        for (port in portList) {
                            try {
                                Socket().use { s ->
                                    s.connect(InetSocketAddress(ip, port), 200)
                                    portOk = true
                                }
                                if (portOk) break
                            } catch (e: Exception) { /* try next port */ }
                        }
                        portOk
                    } catch (e: Exception) { false }

                    val rtt = System.currentTimeMillis() - start

                    if (reachable) {
                        val services = portList.mapNotNull { port ->
                            try {
                                Socket().use { s ->
                                    s.connect(InetSocketAddress(ip, port), 300)
                                    val type = detectService(s, port)
                                    ServiceInfo(port, type)
                                }
                            } catch (e: Exception) { null }
                        }
                        val hostname = try { addr.canonicalHostName.takeIf { it != ip } } catch (e: Exception) { null }
                        results.add(HostInfo(ip, rtt, hostname, services))
                    }
                } catch (e: Exception) { /* skip */ }
                val done = counter.incrementAndGet()
                onProgress(done / 254f)
            }
        }

        pool.shutdown()
        pool.awaitTermination(60, java.util.concurrent.TimeUnit.SECONDS)

        results.sortedBy { it.ip.split(".").last().toIntOrNull() ?: 0 }
    }

    private fun detectService(socket: java.net.Socket, port: Int): String {
        return try {
            socket.soTimeout = 500
            val input = socket.getInputStream()
            // Passive: SSH sends banner immediately
            val banner = ByteArray(128)
            val n = try { input.read(banner) } catch (e: Exception) { -1 }
            if (n > 0) {
                val text = String(banner, 0, n)
                if (text.startsWith("SSH-")) return "SSH"
                if (text.startsWith("HTTP/")) return if (port == 443) "HTTPS" else "HTTP"
            }
            // Active: send HTTP probe
            try {
                socket.outputStream.write("HEAD / HTTP/1.0\r\nHost: $port\r\n\r\n".toByteArray())
                socket.outputStream.flush()
                val resp = ByteArray(128)
                val m = input.read(resp)
                if (m > 0) {
                    val text = String(resp, 0, m)
                    if (text.startsWith("HTTP/")) return if (port == 443) "HTTPS" else "HTTP"
                }
            } catch (e: Exception) { }
            "OPEN"
        } catch (e: Exception) { "OPEN" }
    }
    data class IpPreset(val ip: String, val prefixLength: Int, val gateway: String, val dns: String)
}
