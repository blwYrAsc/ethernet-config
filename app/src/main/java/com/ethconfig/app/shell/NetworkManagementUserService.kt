package com.ethconfig.app.shell

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import androidx.annotation.Keep
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.net.Inet4Address
import java.net.InetAddress

@Keep
class NetworkManagementUserService : Binder() {

    override fun onTransact(
        code: Int,
        data: Parcel,
        reply: Parcel?,
        flags: Int
    ): Boolean {

        Log.e(TAG, "onTransact: code=$code")

        if (code != IBinder.FIRST_CALL_TRANSACTION) {
            return super.onTransact(code, data, reply, flags)
        }

        data.enforceInterface(DESCRIPTOR)

        val out = reply ?: return false

        val result = try {
            val op = data.readInt()

            Log.e(TAG, "Operation=$op")

            when (op) {
                OP_SET_IPV4 -> {
                    val iface = requireNotNull(data.readString())
                    val ip = requireNotNull(data.readString())
                    val prefix = data.readInt()

                    setIpv4(iface, ip, prefix)
                }

                OP_CLEAR -> {
                    val iface = requireNotNull(data.readString())
                    clearAddresses(iface)
                }

                OP_DIAGNOSTICS -> inspectEthernetApi()

                OP_ETHERNET_GET_CONFIG -> {
                    val iface = requireNotNull(data.readString())
                    ethernetGetConfig(iface)
                }

                OP_ETHERNET_SET_CONFIG -> {
                    val iface = requireNotNull(data.readString())
                    val ip = requireNotNull(data.readString())
                    val prefix = data.readInt()
                    val gateway = requireNotNull(data.readString())
                    val dns1 = requireNotNull(data.readString())
                    val dns2 = data.readString().orEmpty()

                    ethernetSetStaticConfig(iface, ip, prefix, gateway, dns1, dns2)
                }

                OP_ETHERNET_SET_DHCP -> {
                    val iface = requireNotNull(data.readString())
                    ethernetSetDhcp(iface)
                }

                OP_ETHERNET_ENABLE -> {
                    val iface = requireNotNull(data.readString())
                    ethernetEnable(iface)
                }

                OP_SYSTEM_CHECK -> {
                    val iface = requireNotNull(data.readString())
                    systemCheck(iface)
                }

                OP_CLEAR_LOGS -> clearLogs()

                OP_PING -> {
                    val host = requireNotNull(data.readString())
                    val count = data.readInt()
                    pingHost(host, count)
                }

                else -> replyError("UNKNOWN_OP", "onTransact", "Unknown operation: $op")
            }

        } catch (t: Throwable) {
            Log.e(TAG, "Binder operation failed", t)
            replyError(classify(t), "onTransact", t)
        }

        out.writeNoException()
        out.writeString(result)

        return true
    }

    // ---------------------------------------------------------------- INMS

    private fun setIpv4(
        iface: String,
        ip: String,
        prefix: Int
    ): String {

        Log.e(TAG, "setIpv4: validating")

        validateInterface(iface)

        require(prefix in 1..32) {
            "Prefix must be 1..32"
        }

        val address = InetAddress.getByName(ip)

        require(
            address.address.size == 4 &&
                    address.hostAddress == ip
        ) {
            "Invalid IPv4 address"
        }

        Log.e(TAG, "setIpv4: getting NetworkManagementService")

        val (nmsClass, nms) = networkManagement()

        Log.e(TAG, "setIpv4: service obtained")

        val configClass =
            Class.forName("android.net.InterfaceConfiguration")

        val linkAddressClass =
            Class.forName("android.net.LinkAddress")

        Log.e(TAG, "setIpv4: reading current configuration")

        val config = nmsClass
            .getMethod("getInterfaceConfig", String::class.java)
            .invoke(nms, iface)
            ?: error("No interface configuration for $iface")

        val linkAddress = linkAddressClass
            .getConstructor(
                InetAddress::class.java,
                Int::class.javaPrimitiveType
            )
            .newInstance(address, prefix)

        configClass
            .getMethod("setLinkAddress", linkAddressClass)
            .invoke(config, linkAddress)

        Log.e(TAG, "setIpv4: calling setInterfaceConfig")

        nmsClass
            .getMethod(
                "setInterfaceConfig",
                String::class.java,
                configClass
            )
            .invoke(nms, iface, config)

        Log.e(TAG, "setIpv4: config written")

        val reread = nmsClass
            .getMethod("getInterfaceConfig", String::class.java)
            .invoke(nms, iface)

        val actual = configClass
            .getMethod("getLinkAddress")
            .invoke(reread)
            .toString()

        check(actual == "$ip/$prefix") {
            "Read-back mismatch: $actual"
        }

        Log.e(TAG, "setIpv4: verified $actual")

        return buildString {
            appendLine("RESULT=OK")
            appendLine("STAGE=INMS setInterfaceConfig")
            appendLine("IP=$actual")
            appendLine("INFO=Interface address applied through INetworkManagementService")
        }
    }

    private fun clearAddresses(iface: String): String {

        validateInterface(iface)

        val (nmsClass, nms) = networkManagement()

        nmsClass
            .getMethod("clearInterfaceAddresses", String::class.java)
            .invoke(nms, iface)

        return buildString {
            appendLine("RESULT=OK")
            appendLine("STAGE=INMS clearInterfaceAddresses")
            appendLine("INFO=Addresses cleared on $iface (DHCP is not restarted)")
        }
    }

    // ----------------------------------------------------------- Ethernet

    private fun ethernetGetConfig(iface: String): String {
        validateInterface(iface)

        val manager = ethernetManager()

        val value = try {
            ethernetApi()
                .getMethod("getConfiguration", String::class.java)
                .invoke(manager, iface)
        } catch (t: Throwable) {
            return failure("getConfiguration", t)
        }

        return buildString {
            appendLine("RESULT=OK")
            appendLine("STAGE=getConfiguration")
            ipConfigurationFields(value).forEach { (key, value) ->
                appendLine("$key=$value")
            }
        }
    }

    private fun ethernetSetStaticConfig(
        iface: String,
        ip: String,
        prefix: Int,
        gateway: String,
        dns1: String,
        dns2: String
    ): String {
        validateInterface(iface)

        require(prefix in 1..32) {
            "Prefix must be 1..32"
        }

        val address = InetAddress.getByName(ip)
        require(address is Inet4Address) { "Invalid IPv4 address: $ip" }

        val gatewayAddress = InetAddress.getByName(gateway)
        require(gatewayAddress is Inet4Address) { "Invalid IPv4 gateway: $gateway" }

        val ipConfiguration = buildIpConfiguration(
            static = true,
            ip = ip,
            prefix = prefix,
            gateway = gatewayAddress,
            dns1 = dns1,
            dns2 = dns2
        )

        Log.e(TAG, "setConfiguration: iface=$iface ip=$ip/$prefix gw=$gateway")
        Log.e(TAG, "setConfiguration: built config $ipConfiguration")

        val manager = ethernetManager()

        try {
            ethernetApi()
                .getMethod(
                    "setConfiguration",
                    String::class.java,
                    Class.forName("android.net.IpConfiguration")
                )
                .invoke(manager, iface, ipConfiguration)
        } catch (t: Throwable) {
            return failure("setConfiguration", t)
        }

        Log.e(TAG, "setConfiguration: accepted, reading back")

        return readBack(iface, "setConfiguration")
    }

    private fun ethernetSetDhcp(iface: String): String {
        validateInterface(iface)

        val ipConfiguration = buildIpConfiguration(
            static = false,
            ip = "",
            prefix = 0,
            gateway = null,
            dns1 = "",
            dns2 = ""
        )

        val manager = ethernetManager()

        try {
            ethernetApi()
                .getMethod(
                    "setConfiguration",
                    String::class.java,
                    Class.forName("android.net.IpConfiguration")
                )
                .invoke(manager, iface, ipConfiguration)
        } catch (t: Throwable) {
            return failure("setConfiguration(DHCP)", t)
        }

        return readBack(iface, "setConfiguration(DHCP)")
    }

    private fun ethernetEnable(iface: String): String {
        validateInterface(iface)

        val manager = ethernetManager()

        try {
            ethernetApi()
                .getMethod(
                    "enableInterface",
                    String::class.java,
                    Class.forName("android.net.INetworkInterfaceOutcomeReceiver")
                )
                .invoke(manager, iface, null)
        } catch (t: Throwable) {
            return failure("enableInterface", t)
        }

        return buildString {
            appendLine("RESULT=OK")
            appendLine("STAGE=enableInterface")
            appendLine("INFO=enableInterface invoked for $iface")
        }
    }

    /**
     * Compact system-side snapshot for the app UI: address, routes on the interface,
     * the Ethernet tracker state and whether ConnectivityService sees the network.
     * Runs as the shell user, so the app does not need Termux to read dumpsys.
     */
    private fun systemCheck(iface: String): String {
        validateInterface(iface)

        val commands = listOf(
            "ip -4 addr show dev $iface",
            "ip route show dev $iface",
            "dumpsys ethernet | grep -oE 'networkAgent: [^,]{0,60}'",
            "dumpsys ethernet | grep -c 'Tracking interfaces'",
            "dumpsys ethernet | grep -iE 'IP Configurations|Network Capabilities|Tracking interfaces|networkAgent|LinkProperties|up: (true|false)'",
            "dumpsys connectivity | grep -m 6 -iE 'Active default network|Ethernet CONNECTED'",
            "cmd ethernet",
            "dumpsys package com.android.settings | grep -iE 'ethernet' | head -n 6",
            "settings list global | grep -i ethernet | head -n 10",
            "cat /proc/sys/net/ipv4/ip_unprivileged_port_start",
            "grep -E '^(Uid|CapEff|CapPrm)' /proc/self/status",
            "getprop | grep -iE 'dhcp|ethernet' | head -n 8",
            "service list | grep -iE 'miui|network|ethernet|dns|tether' | head -n 25",
            "dumpsys package com.ethconfig.app | grep -E 'granted=true' | head -n 40",
            "cmd connectivity help 2>&1 | head -n 30",
            "cmd tethering help 2>&1 | head -n 20",
            "ls -lZ /data/misc/ethernet 2>&1",
            "device_config list connectivity 2>&1 | head -n 25",
            "logcat -d -s DhcpClient:V | tail -n 15",
            "logcat -d -s NetCfg:E | grep -E 'RESULT=|STAGE=|built config|Operation=|MESSAGE=' | tail -n 30"
        )

        val output = StringBuilder()
        output.appendLine("RESULT=OK")
        output.appendLine("STAGE=systemCheck")

        commands.forEach { command ->
            output.appendLine("### $command")
            output.append(runShell(command))
            output.appendLine()
        }

        output.appendLine("### INetworkManagementService methods")
        output.appendLine(networkManagementApiSummary())

        output.appendLine("### getMiuiNetworkManager")
        output.appendLine(miuiNetworkManagerSummary())

        return output.toString()
    }

    /**
     * MIUI adds getMiuiNetworkManager() on top of AOSP INetworkManagementService.
     * If that object exposes a config surface of its own, it is the last place a
     * default route could come from without root.
     */
    private fun miuiNetworkManagerSummary(): String {
        return try {
            val (nmsClass, nms) = networkManagement()

            val manager = nmsClass
                .getMethod("getMiuiNetworkManager")
                .invoke(nms)
                ?: return "null"

            val interfaces = manager.javaClass.interfaces.joinToString(",") { it.name }
            val methods = manager.javaClass.methods
                .map { it.name }
                .distinct()
                .sorted()
                .joinToString(",")

            val binder = manager as? IBinder

            val descriptor = try {
                binder?.interfaceDescriptor
            } catch (t: Throwable) {
                "error: ${t.javaClass.simpleName}: ${t.message}"
            }

            val api = if (descriptor.isNullOrBlank()) {
                "apiClass=unknown"
            } else {
                try {
                    val apiClass = Class.forName(descriptor)
                    "apiClass=${apiClass.name}\napiMethods=" + apiClass.declaredMethods
                        .map { it.name }
                        .distinct()
                        .sorted()
                        .joinToString(",")
                } catch (t: Throwable) {
                    "apiClass=absent ($descriptor): ${t.javaClass.simpleName}"
                }
            }

            "class=${manager.javaClass.name}\n" +
                "interfaces=$interfaces\n" +
                "descriptor=$descriptor\n" +
                "methods=$methods\n" +
                api
        } catch (t: Throwable) {
            "failed: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    /**
     * The legacy INMS accepted our setInterfaceConfig without NETWORK_STACK, so its
     * remaining surface decides whether a default route can be installed at all.
     */
    private fun networkManagementApiSummary(): String {
        return try {
            val api = Class.forName("android.os.INetworkManagementService")
            api.declaredMethods
                .map { it.name }
                .distinct()
                .sorted()
                .joinToString(",")
        } catch (t: Throwable) {
            "unavailable: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    private fun clearLogs(): String {
        val output = runShell("logcat -b all -c")

        return buildString {
            appendLine("RESULT=OK")
            appendLine("STAGE=clearLogs")
            appendLine("INFO=${if (output.isBlank()) "logcat cleared" else output}")
        }
    }

    /**
     * ICMP ping executed by the shell user. Java's InetAddress.isReachable() is
     * unreliable for this: it falls back to TCP echo, which a router usually refuses,
     * so a reachable gateway would look dead.
     */
    private fun pingHost(host: String, count: Int): String {
        require(host.matches(Regex("[A-Za-z0-9.:_-]{1,64}"))) {
            "Invalid host"
        }

        val packets = count.coerceIn(1, 10)
        val output = runShell("ping -c $packets -W 2 $host")

        val sent = Regex("(\\d+) packets transmitted").find(output)
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: packets

        val received = Regex("(\\d+) received").find(output)
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: 0

        val loss = Regex("([0-9.]+)% packet loss").find(output)
            ?.groupValues?.get(1)
            ?.toDoubleOrNull()
            ?.toInt()
            ?: if (sent > 0) (100 * (sent - received) / sent) else 100

        val rtt = Regex("time=([0-9.]+) ms").findAll(output)
            .mapNotNull { it.groupValues[1].toDoubleOrNull() }
            .minOrNull()

        val replyLines = output.lineSequence()
            .filter { it.contains("time=") || it.contains("Destination Host Unreachable") || it.contains("100% packet loss") }
            .map { it.trim().take(160) }
            .toList()

        return buildString {
            appendLine("RESULT=OK")
            appendLine("STAGE=ping")
            appendLine("HOST=$host")
            appendLine("SENT=$sent")
            appendLine("RECEIVED=$received")
            appendLine("LOSS=$loss")
            appendLine("RTT=${rtt ?: ""}")
            appendLine("PACKETS=${replyLines.joinToString(" | ")}")
            append("RAW=")
            append(output.lineSequence().take(8).joinToString(" | "))
        }
    }

    private fun runShell(command: String): String {
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()

            val text = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()

            text.lineSequence()
                .filter { it.isNotBlank() }
                .take(24)
                .joinToString("\n") { it.take(400) }
        } catch (t: Throwable) {
            Log.e(TAG, "shell failed: $command", t)
            "failed: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    private fun readBack(iface: String, stage: String): String {
        val manager = ethernetManager()

        val value = try {
            ethernetApi()
                .getMethod("getConfiguration", String::class.java)
                .invoke(manager, iface)
        } catch (t: Throwable) {
            return failure("$stage read-back", t)
        }

        return buildString {
            appendLine("RESULT=OK")
            appendLine("STAGE=$stage")
            ipConfigurationFields(value).forEach { (key, value) ->
                appendLine("$key=$value")
            }
        }
    }

    private fun buildIpConfiguration(
        static: Boolean,
        ip: String,
        prefix: Int,
        gateway: InetAddress?,
        dns1: String,
        dns2: String
    ): Any {

        val ipConfigurationClass = Class.forName("android.net.IpConfiguration")
        val staticIpConfigurationClass =
            Class.forName("android.net.StaticIpConfiguration")
        val ipAssignmentClass =
            Class.forName("android.net.IpConfiguration\$IpAssignment")
        val proxySettingsClass =
            Class.forName("android.net.IpConfiguration\$ProxySettings")

        val ipAssignment = enumValue(ipAssignmentClass, if (static) "STATIC" else "DHCP")
        val proxySettings = enumValue(proxySettingsClass, "NONE")

        val staticIpConfiguration: Any? = if (static) {
            val config = staticIpConfigurationClass
                .getConstructor()
                .newInstance()

            val linkAddress = Class.forName("android.net.LinkAddress")
                .getConstructor(
                    InetAddress::class.java,
                    Int::class.javaPrimitiveType
                )
                .newInstance(InetAddress.getByName(ip), prefix)

            staticIpConfigurationClass
                .getField("ipAddress")
                .set(config, linkAddress)

            staticIpConfigurationClass
                .getField("gateway")
                .set(config, gateway)

            val dnsServers = ArrayList<InetAddress>(2)
            if (dns1.isNotBlank()) {
                dnsServers.add(InetAddress.getByName(dns1))
            }
            if (dns2.isNotBlank()) {
                dnsServers.add(InetAddress.getByName(dns2))
            }

            // dnsServers is a public final ArrayList on Android 16, so it cannot be
            // assigned by reflection; addDnsServer() is the supported write path.
            val addDnsServer = try {
                staticIpConfigurationClass
                    .getMethod("addDnsServer", InetAddress::class.java)
            } catch (e: NoSuchMethodException) {
                null
            }

            if (addDnsServer != null) {
                dnsServers.forEach { server ->
                    addDnsServer.invoke(config, server)
                }
            } else {
                val dnsField = staticIpConfigurationClass.getField("dnsServers")
                dnsField.isAccessible = true
                dnsField.set(config, dnsServers)
            }

            config
        } else {
            null
        }

        return ipConfigurationClass
            .getConstructor(
                ipAssignmentClass,
                proxySettingsClass,
                staticIpConfigurationClass,
                Class.forName("android.net.ProxyInfo")
            )
            .newInstance(
                ipAssignment,
                proxySettings,
                staticIpConfiguration,
                null
            )
    }

    private fun ipConfigurationFields(value: Any?): Map<String, String> {
        val result = LinkedHashMap<String, String>()

        result["TOSTRING"] = value?.toString() ?: "null"

        if (value == null) {
            result["ASSIGNMENT"] = "UNKNOWN"
            return result
        }

        val ipConfigurationClass = Class.forName("android.net.IpConfiguration")

        result["ASSIGNMENT"] =
            ipConfigurationClass.getField("ipAssignment").get(value)?.toString() ?: "null"

        val staticConfig =
            ipConfigurationClass.getField("staticIpConfiguration").get(value)

        if (staticConfig == null) {
            result["IP"] = ""
            result["GATEWAY"] = ""
            result["DNS"] = ""
            return result
        }

        val staticClass = Class.forName("android.net.StaticIpConfiguration")

        result["IP"] =
            staticClass.getField("ipAddress").get(staticConfig)?.toString() ?: ""

        result["GATEWAY"] =
            staticClass.getField("gateway").get(staticConfig)?.toString() ?: ""

        val dnsServers = staticClass.getField("dnsServers").get(staticConfig) as? List<*>

        result["DNS"] = dnsServers
            ?.mapNotNull { it?.toString() }
            ?.joinToString(",")
            ?: ""

        return result
    }

    private fun enumValue(enumClass: Class<*>, name: String): Any {
        val constants = enumClass.enumConstants
            ?: error("${enumClass.name} is not an enum")

        return constants.first {
            (it as Enum<*>).name == name
        }
    }

    private fun ethernetManager(): Any {
        val manager = Class.forName("android.os.ServiceManager")

        val binder = manager
            .getMethod("getService", String::class.java)
            .invoke(null, "ethernet") as? IBinder
            ?: error("ethernet service not found")

        val stub = Class.forName("android.net.IEthernetManager\$Stub")

        return stub
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder)
            ?: error("IEthernetManager unavailable")
    }

    private fun ethernetApi(): Class<*> = Class.forName("android.net.IEthernetManager")

    // --------------------------------------------------------- diagnostics

    private fun inspectEthernetApi(): String {
        val sb = StringBuilder()

        fun line(message: String) {
            Log.e(TAG, message)
            sb.appendLine(message)
        }

        line("RESULT=OK")
        line("STAGE=diagnostics")

        try {
            val manager = ethernetManager()

            line("ethernetManager=${manager.javaClass.name}")
            line(
                "getConfiguration=" +
                        ethernetApi().getMethod("getConfiguration", String::class.java)
                            .toGenericString()
            )
            line(
                "setConfiguration=" +
                        ethernetApi().getMethod(
                            "setConfiguration",
                            String::class.java,
                            Class.forName("android.net.IpConfiguration")
                        ).toGenericString()
            )
        } catch (t: Throwable) {
            line("ethernet service lookup failed: ${t.javaClass.name}: ${t.message}")
        }

        val classes = listOf(
            "android.net.IEthernetManager",
            "android.net.IEthernetManager\$Stub",
            "android.net.EthernetManager",
            "android.net.IpConfiguration",
            "android.net.StaticIpConfiguration",
            "android.net.LinkProperties",
            "android.net.LinkAddress",
            "android.net.RouteInfo",
            "android.net.ProxyInfo",
            "android.net.IpConfiguration\$IpAssignment",
            "android.net.IpConfiguration\$ProxySettings"
        )

        for (className in classes) {
            line("--- $className ---")

            try {
                val clazz = Class.forName(className)

                line("modifiers=${Modifier.toString(clazz.modifiers)}")
                line("super=${clazz.superclass?.name}")
                line("interfaces=${clazz.interfaces.joinToString { it.name }}")

                clazz.constructors.forEach { ctor ->
                    line(
                        "ctor: ${ctor.toGenericString()} | " +
                                "annotations=${ctor.annotations.joinToString()}"
                    )
                }

                clazz.declaredMethods
                    .sortedBy { it.name }
                    .forEach { method ->
                        line(
                            "method: ${method.toGenericString()} | " +
                                    "annotations=${method.annotations.joinToString()}"
                        )
                    }

                clazz.declaredFields
                    .sortedBy { it.name }
                    .forEach { field ->
                        line(
                            "field: ${field.toGenericString()} | " +
                                    "annotations=${field.annotations.joinToString()}"
                        )
                    }

            } catch (t: Throwable) {
                line("FAILED: ${t.javaClass.name}: ${t.message}")
            }
        }

        line("=== Ethernet API diagnostics end ===")

        return sb.toString()
    }

    // -------------------------------------------------------------- errors

    private fun failure(stage: String, throwable: Throwable): String {
        val cause = if (throwable is InvocationTargetException &&
            throwable.targetException != null
        ) {
            throwable.targetException
        } else {
            throwable
        }

        Log.e(TAG, "stage=$stage failed", cause)

        return replyError(classify(cause), stage, cause)
    }

    private fun classify(throwable: Throwable): String {
        val cause = if (throwable is InvocationTargetException &&
            throwable.targetException != null
        ) {
            throwable.targetException
        } else {
            throwable
        }

        return when (cause) {
            is SecurityException -> "SECURITY"
            is IllegalArgumentException -> "INVALID"
            is UnsupportedOperationException -> "UNSUPPORTED"
            is ClassNotFoundException, is NoSuchMethodException, is NoSuchFieldException -> "UNSUPPORTED"
            else -> "ERROR"
        }
    }

    private fun replyError(kind: String, stage: String, throwable: Throwable): String {
        val cause = if (throwable is InvocationTargetException &&
            throwable.targetException != null
        ) {
            throwable.targetException
        } else {
            throwable
        }

        return buildString {
            appendLine("RESULT=$kind")
            appendLine("STAGE=$stage")
            appendLine("CLASS=${cause.javaClass.name}")
            appendLine("MESSAGE=${(cause.message ?: "").replace("\n", " ")}")
        }
    }

    private fun replyError(kind: String, stage: String, message: String): String = buildString {
        appendLine("RESULT=$kind")
        appendLine("STAGE=$stage")
        appendLine("CLASS=")
        appendLine("MESSAGE=$message")
    }

    // ------------------------------------------------------------- common

    private fun validateInterface(iface: String) {
        require(
            iface.matches(Regex("[A-Za-z0-9_.-]{1,32}"))
        ) {
            "Invalid interface name"
        }
    }

    private fun networkManagement(): Pair<Class<*>, Any> {

        val manager = Class.forName("android.os.ServiceManager")

        val binder = manager
            .getMethod("getService", String::class.java)
            .invoke(null, "network_management") as? IBinder
            ?: error("network_management service not found")

        val api = Class.forName(
            "android.os.INetworkManagementService"
        )

        val stub = Class.forName(
            "android.os.INetworkManagementService\$Stub"
        )

        val service = stub
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder)
            ?: error("INetworkManagementService unavailable")

        return api to service
    }

    fun destroy() {
        System.exit(0)
    }

    companion object {
        private const val TAG = "NetCfg"

        const val DESCRIPTOR =
            "com.ethconfig.app.shell.INetworkManagementUserService"

        const val OP_SET_IPV4 = 1
        const val OP_CLEAR = 2
        const val OP_DIAGNOSTICS = 3
        const val OP_ETHERNET_GET_CONFIG = 4
        const val OP_ETHERNET_SET_CONFIG = 5
        const val OP_ETHERNET_SET_DHCP = 6
        const val OP_ETHERNET_ENABLE = 7
        const val OP_SYSTEM_CHECK = 8
        const val OP_CLEAR_LOGS = 9
        const val OP_PING = 10
    }
}
