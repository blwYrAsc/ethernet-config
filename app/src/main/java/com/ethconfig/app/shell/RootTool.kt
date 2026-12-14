package com.ethconfig.app.shell

import android.os.IBinder
import java.lang.reflect.InvocationTargetException
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Entry point executed as UID 0:
 *
 *   su -c "app_process -Djava.class.path=<apk> /system/bin com.ethconfig.app.shell.RootTool set ..."
 *
 * It performs the same EthernetManager.setConfiguration call the shell UserService is
 * refused by EthernetManagerService with NETWORK_STACK. UID 0 passes that check, so the
 * system itself applies the address, the default route and DNS servers.
 *
 * Output uses the same KEY=VALUE protocol as NetworkManagementUserService.
 */
object RootTool {

    @JvmStatic
    fun main(args: Array<String>) {
        val output = try {
            when (args.firstOrNull()) {
                "id" -> "RESULT=OK\nSTAGE=id\nUID=${android.os.Process.myUid()}\nCONTEXT=root"
                "set" -> setStatic(args)
                "dhcp" -> setDhcp(args)
                else -> failure("args", IllegalArgumentException("usage: RootTool set|dhcp|id"))
            }
        } catch (t: Throwable) {
            failure("main", unwrap(t))
        }

        println(output)
        System.out.flush()
        System.exit(0)
    }

    private fun setStatic(args: Array<String>): String {
        require(args.size >= 6) { "set <iface> <ip> <prefix> <gateway> <dns1|-> [dns2|-]" }

        val iface = args[1]
        val ip = args[2]
        val prefix = args[3].toIntOrNull() ?: throw IllegalArgumentException("Invalid prefix")
        val gateway = args[4]
        val dns1 = args[5].let { if (it == "-") "" else it }
        val dns2 = args.getOrNull(6).orEmpty().let { if (it == "-") "" else it }

        require(prefix in 1..32) { "Prefix must be 1..32" }

        val address = InetAddress.getByName(ip)
        require(address is Inet4Address) { "Invalid IPv4 address: $ip" }

        val gatewayAddress = InetAddress.getByName(gateway)
        require(gatewayAddress is Inet4Address) { "Invalid IPv4 gateway: $gateway" }

        val config = buildIpConfiguration(
            static = true,
            ip = ip,
            prefix = prefix,
            gateway = gatewayAddress,
            dns1 = dns1,
            dns2 = dns2
        )

        val manager = ethernetManager()

        try {
            ethernetApi()
                .getMethod(
                    "setConfiguration",
                    String::class.java,
                    Class.forName("android.net.IpConfiguration")
                )
                .invoke(manager, iface, config)
        } catch (t: Throwable) {
            return failure("setConfiguration(root)", unwrap(t))
        }

        return ok("setConfiguration(root)", readBack(manager, iface))
    }

    private fun setDhcp(args: Array<String>): String {
        require(args.size >= 2) { "dhcp <iface>" }

        val iface = args[1]

        val config = buildIpConfiguration(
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
                .invoke(manager, iface, config)
        } catch (t: Throwable) {
            return failure("setConfiguration(root, DHCP)", unwrap(t))
        }

        return ok("setConfiguration(root, DHCP)", readBack(manager, iface))
    }

    // ------------------------------------------------------------ Ethernet

    private fun readBack(manager: Any, iface: String): Map<String, String> {
        val value = ethernetApi()
            .getMethod("getConfiguration", String::class.java)
            .invoke(manager, iface)

        return ipConfigurationFields(value)
    }

    private fun ok(stage: String, fields: Map<String, String>): String = buildString {
        appendLine("RESULT=OK")
        appendLine("STAGE=$stage")
        appendLine("UID=${android.os.Process.myUid()}")
        fields.forEach { (key, value) -> appendLine("$key=$value") }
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
        val staticIpConfigurationClass = Class.forName("android.net.StaticIpConfiguration")
        val ipAssignmentClass = Class.forName("android.net.IpConfiguration\$IpAssignment")
        val proxySettingsClass = Class.forName("android.net.IpConfiguration\$ProxySettings")

        val ipAssignment = enumValue(ipAssignmentClass, if (static) "STATIC" else "DHCP")
        val proxySettings = enumValue(proxySettingsClass, "NONE")

        val staticIpConfiguration: Any? = if (static) {
            val config = staticIpConfigurationClass.getConstructor().newInstance()

            val linkAddress = Class.forName("android.net.LinkAddress")
                .getConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
                .newInstance(InetAddress.getByName(ip), prefix)

            staticIpConfigurationClass.getField("ipAddress").set(config, linkAddress)
            staticIpConfigurationClass.getField("gateway").set(config, gateway)

            // dnsServers is a public final ArrayList on Android 16: addDnsServer() is the write path.
            val dnsServers = ArrayList<InetAddress>(2)
            if (dns1.isNotBlank()) dnsServers.add(InetAddress.getByName(dns1))
            if (dns2.isNotBlank()) dnsServers.add(InetAddress.getByName(dns2))

            if (dnsServers.isNotEmpty()) {
                val addDnsServer = staticIpConfigurationClass
                    .getMethod("addDnsServer", InetAddress::class.java)
                dnsServers.forEach { server -> addDnsServer.invoke(config, server) }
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
            .newInstance(ipAssignment, proxySettings, staticIpConfiguration, null)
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

        val staticConfig = ipConfigurationClass.getField("staticIpConfiguration").get(value)

        if (staticConfig == null) {
            result["IP"] = ""
            result["GATEWAY"] = ""
            result["DNS"] = ""
            return result
        }

        val staticClass = Class.forName("android.net.StaticIpConfiguration")
        result["IP"] = staticClass.getField("ipAddress").get(staticConfig)?.toString() ?: ""
        result["GATEWAY"] = staticClass.getField("gateway").get(staticConfig)?.toString() ?: ""

        val dnsServers = staticClass.getField("dnsServers").get(staticConfig) as? List<*>
        result["DNS"] = dnsServers?.mapNotNull { it?.toString() }?.joinToString(",") ?: ""

        return result
    }

    private fun enumValue(enumClass: Class<*>, name: String): Any {
        val constants = enumClass.enumConstants ?: error("${enumClass.name} is not an enum")
        return constants.first { (it as Enum<*>).name == name }
    }

    private fun ethernetManager(): Any {
        val manager = Class.forName("android.os.ServiceManager")
        val binder = manager
            .getMethod("getService", String::class.java)
            .invoke(null, "ethernet") as? IBinder
            ?: error("ethernet service not found")

        val stub = Class.forName("android.net.IEthernetManager\$Stub")
        return stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            ?: error("IEthernetManager unavailable")
    }

    private fun ethernetApi(): Class<*> = Class.forName("android.net.IEthernetManager")

    private fun unwrap(t: Throwable): Throwable =
        if (t is InvocationTargetException && t.targetException != null) t.targetException else t

    private fun failure(stage: String, t: Throwable): String {
        val kind = when (t) {
            is SecurityException -> "SECURITY"
            is IllegalArgumentException -> "INVALID"
            else -> "ERROR"
        }
        return buildString {
            appendLine("RESULT=$kind")
            appendLine("STAGE=$stage")
            appendLine("CLASS=${t.javaClass.name}")
            appendLine("MESSAGE=${(t.message ?: "").replace("\n", " ")}")
        }
    }
}
