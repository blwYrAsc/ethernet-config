package com.ethconfig.app.shell

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import androidx.annotation.Keep
import java.lang.reflect.Modifier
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

        try {
            val op = data.readInt()

            Log.e(TAG, "Operation=$op")

            val result = when (op) {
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

                else -> error("Unknown operation: $op")
            }

            out.writeNoException()
            out.writeString(result)

        } catch (t: Throwable) {
            Log.e(TAG, "Binder operation failed", t)

            out.writeException(
                if (t is RuntimeException) t
                else RuntimeException(t)
            )
        }

        return true
    }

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

        return actual
    }

    private fun clearAddresses(iface: String): String {

        validateInterface(iface)

        val (nmsClass, nms) = networkManagement()

        nmsClass
            .getMethod("clearInterfaceAddresses", String::class.java)
            .invoke(nms, iface)

        return "Addresses cleared on $iface (DHCP is not restarted)"
    }

    private fun inspectEthernetApi(): String {
        val sb = StringBuilder()

        fun line(message: String) {
            Log.e(TAG, message)
            sb.appendLine(message)
        }

        line("=== Ethernet API diagnostics start ===")

        try {
            val serviceManager = Class.forName("android.os.ServiceManager")

            val binder = serviceManager
                .getMethod("getService", String::class.java)
                .invoke(null, "ethernet") as? IBinder

            line("ServiceManager.getService(\"ethernet\") = ${binder != null}")

            if (binder != null) {
                val stub = Class.forName("android.net.IEthernetManager\$Stub")

                val service = stub
                    .getMethod("asInterface", IBinder::class.java)
                    .invoke(null, binder)

                line("IEthernetManager.asInterface = ${service?.javaClass?.name}")
            }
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
    }
}