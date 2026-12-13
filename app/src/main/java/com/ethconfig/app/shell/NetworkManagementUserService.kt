package com.ethconfig.app.shell

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import androidx.annotation.Keep
import java.net.InetAddress

/** Shizuku UserService; runs as UID shell. */
@Keep
class NetworkManagementUserService : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != IBinder.FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(DESCRIPTOR)
        val out = reply ?: return false
        try {
            val op = data.readInt()
            val iface = requireNotNull(data.readString())
            val result = when (op) {
                OP_SET_IPV4 -> setIpv4(iface, requireNotNull(data.readString()), data.readInt())
                OP_CLEAR -> clearAddresses(iface)
                else -> error("Unknown operation: $op")
            }
            out.writeNoException()
            out.writeString(result)
        } catch (t: Throwable) {
            out.writeException(if (t is RuntimeException) t else RuntimeException(t))
        }
        return true
    }

    private fun setIpv4(iface: String, ip: String, prefix: Int): String {
        validateInterface(iface)
        require(prefix in 1..32) { "Prefix must be 1..32" }
        val address = InetAddress.getByName(ip)
        require(address.address.size == 4 && address.hostAddress == ip) { "Invalid IPv4 address" }

        val (nmsClass, nms) = networkManagement()
        val configClass = Class.forName("android.net.InterfaceConfiguration")
        val linkAddressClass = Class.forName("android.net.LinkAddress")
        // Read-modify-write preserves MAC address and interface flags.
        val config = nmsClass.getMethod("getInterfaceConfig", String::class.java)
            .invoke(nms, iface) ?: error("No interface configuration for $iface")
        val linkAddress = linkAddressClass
            .getConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
            .newInstance(address, prefix)
        configClass.getMethod("setLinkAddress", linkAddressClass).invoke(config, linkAddress)
        nmsClass.getMethod("setInterfaceConfig", String::class.java, configClass).invoke(nms, iface, config)

        val reread = nmsClass.getMethod("getInterfaceConfig", String::class.java).invoke(nms, iface)
        val actual = configClass.getMethod("getLinkAddress").invoke(reread).toString()
        check(actual == "$ip/$prefix") { "Read-back mismatch: $actual" }
        return actual
    }

    private fun clearAddresses(iface: String): String {
        validateInterface(iface)
        val (nmsClass, nms) = networkManagement()
        nmsClass.getMethod("clearInterfaceAddresses", String::class.java).invoke(nms, iface)
        return "Addresses cleared on $iface (DHCP is not restarted)"
    }

    private fun validateInterface(iface: String) {
        require(iface.matches(Regex("[A-Za-z0-9_.-]{1,32}"))) { "Invalid interface name" }
    }

    private fun networkManagement(): Pair<Class<*>, Any> {
        val manager = Class.forName("android.os.ServiceManager")
        val binder = manager.getMethod("getService", String::class.java)
            .invoke(null, "network_management") as? IBinder
            ?: error("network_management service not found")
        val api = Class.forName("android.os.INetworkManagementService")
        val stub = Class.forName("android.os.INetworkManagementService\$Stub")
        val service = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            ?: error("INetworkManagementService unavailable")
        return api to service
    }

    /** Shizuku calls destroy() when this UserService is removed. */
    fun destroy() { System.exit(0) }

    companion object {
        const val DESCRIPTOR = "com.ethconfig.app.shell.INetworkManagementUserService"
        const val OP_SET_IPV4 = 1
        const val OP_CLEAR = 2
    }
}
