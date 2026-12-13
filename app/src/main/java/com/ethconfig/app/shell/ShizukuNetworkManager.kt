package com.ethconfig.app.shell

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ShizukuNetworkManager(context: Context) {

    private val appContext = context.applicationContext

    /**
     * Parsed reply of the shell UserService.
     *
     * Wire format (one `KEY=VALUE` per line):
     * ```
     * RESULT=OK|SECURITY|INVALID|UNSUPPORTED|ERROR|BINDER|UNKNOWN_OP
     * STAGE=<operation stage>
     * CLASS=<exception class, on failure>
     * MESSAGE=<exception message, on failure>
     * ASSIGNMENT=STATIC|DHCP
     * IP=192.168.1.10/24
     * GATEWAY=192.168.1.1
     * DNS=8.8.8.8,1.1.1.1
     * TOSTRING=<IpConfiguration.toString()>
     * ```
     */
    data class ServiceReply(
        val kind: String,
        val stage: String,
        val message: String,
        val fields: Map<String, String>
    ) {
        val ok: Boolean get() = kind == "OK"
        val securityDenied: Boolean get() = kind == "SECURITY"
        val assignment: String get() = fields["ASSIGNMENT"].orEmpty()
        val ip: String get() = fields["IP"].orEmpty()
        val gateway: String get() = fields["GATEWAY"].orEmpty()
        val dns: String get() = fields["DNS"].orEmpty()

        fun describeFailure(): String = buildString {
            append(kind)
            if (stage.isNotBlank()) append(" at ").append(stage)
            if (message.isNotBlank()) append(": ").append(message)
        }
    }

    suspend fun setStaticIpv4(
        iface: String,
        ip: String,
        prefix: Int
    ): ServiceReply = parse(
        transact(OP_SET_IPV4) { data ->
            data.writeString(iface)
            data.writeString(ip)
            data.writeInt(prefix)
        }
    )

    suspend fun clearInterfaceAddresses(iface: String): ServiceReply = parse(
        transact(OP_CLEAR) { data ->
            data.writeString(iface)
        }
    )

    suspend fun ethernetGetConfig(iface: String): ServiceReply = parse(
        transact(OP_ETHERNET_GET_CONFIG) { data ->
            data.writeString(iface)
        }
    )

    suspend fun ethernetSetStaticConfig(
        iface: String,
        ip: String,
        prefix: Int,
        gateway: String,
        dns1: String,
        dns2: String = ""
    ): ServiceReply = parse(
        transact(OP_ETHERNET_SET_CONFIG) { data ->
            data.writeString(iface)
            data.writeString(ip)
            data.writeInt(prefix)
            data.writeString(gateway)
            data.writeString(dns1)
            data.writeString(dns2)
        }
    )

    suspend fun ethernetSetDhcp(iface: String): ServiceReply = parse(
        transact(OP_ETHERNET_SET_DHCP) { data ->
            data.writeString(iface)
        }
    )

    suspend fun ethernetEnable(iface: String): ServiceReply = parse(
        transact(OP_ETHERNET_ENABLE) { data ->
            data.writeString(iface)
        }
    )

    suspend fun systemCheck(iface: String): String =
        transact(OP_SYSTEM_CHECK) { data ->
            data.writeString(iface)
        }

    suspend fun clearLogs(): String =
        transact(OP_CLEAR_LOGS) { }

    suspend fun pingHost(host: String, count: Int = 4): ServiceReply = parse(
        transact(OP_PING) { data ->
            data.writeString(host)
            data.writeInt(count)
        }
    )

    suspend fun inspectEthernetApi(): String =
        transact(OP_DIAGNOSTICS) { }

    private suspend fun transact(
        op: Int,
        args: (Parcel) -> Unit
    ): String = withContext(Dispatchers.IO) {

        Log.e(TAG, "1. Checking Shizuku")

        check(Shizuku.pingBinder()) {
            "Shizuku is not running"
        }

        check(
            Shizuku.checkSelfPermission() ==
                    PackageManager.PERMISSION_GRANTED
        ) {
            "Shizuku permission not granted"
        }

        val userServiceArgs = Shizuku.UserServiceArgs(
            ComponentName(
                appContext,
                NetworkManagementUserService::class.java
            )
        ).daemon(false)
            .processNameSuffix("netcfg")
            .version(SERVICE_VERSION)

        Log.e(TAG, "2. Binding UserService")

        val bound = withTimeout(10_000L) {
            bind(userServiceArgs)
        }

        try {
            Log.e(TAG, "3. UserService connected")

            val data = Parcel.obtain()
            val reply = Parcel.obtain()

            try {
                data.writeInterfaceToken(
                    NetworkManagementUserService.DESCRIPTOR
                )

                data.writeInt(op)

                args(data)

                Log.e(TAG, "4. Binder transact started, op=$op")

                check(
                    bound.binder.transact(
                        IBinder.FIRST_CALL_TRANSACTION,
                        data,
                        reply,
                        0
                    )
                ) {
                    "UserService rejected Binder transaction"
                }

                Log.e(TAG, "5. Binder transact completed")

                reply.readException()

                val result = reply.readString() ?: "RESULT=OK"

                Log.e(TAG, "6. Result: ${result.take(200)}")

                result

            } finally {
                reply.recycle()
                data.recycle()
            }

        } finally {
            Log.e(TAG, "7. Unbinding UserService")
            Shizuku.unbindUserService(userServiceArgs, bound.connection, true)
        }
    }

    private suspend fun bind(
        args: Shizuku.UserServiceArgs
    ): Bound = suspendCancellableCoroutine { continuation ->

        val connection = object : ServiceConnection {

            override fun onServiceConnected(
                name: ComponentName?,
                service: IBinder?
            ) {
                if (service == null) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            IllegalStateException(
                                "UserService returned no Binder"
                            )
                        )
                    }
                } else if (continuation.isActive) {
                    Log.e(TAG, "UserService connected callback")
                    continuation.resume(Bound(service, this))
                } else {
                    Shizuku.unbindUserService(args, this, true)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (continuation.isActive) {
                    continuation.resumeWithException(
                        IllegalStateException(
                            "Shizuku UserService disconnected"
                        )
                    )
                }
            }
        }

        continuation.invokeOnCancellation {
            Shizuku.unbindUserService(args, connection, true)
        }

        try {
            Shizuku.bindUserService(args, connection)
        } catch (t: Throwable) {
            if (continuation.isActive) {
                continuation.resumeWithException(t)
            }
        }
    }

    private data class Bound(
        val binder: IBinder,
        val connection: ServiceConnection
    )

    companion object {
        private const val TAG = "NetCfg"

        /** Bump on every UserService change, Shizuku caches per version. */
        private const val SERVICE_VERSION = 4

        private const val OP_SET_IPV4 =
            NetworkManagementUserService.OP_SET_IPV4

        private const val OP_CLEAR =
            NetworkManagementUserService.OP_CLEAR

        private const val OP_DIAGNOSTICS =
            NetworkManagementUserService.OP_DIAGNOSTICS

        private const val OP_ETHERNET_GET_CONFIG =
            NetworkManagementUserService.OP_ETHERNET_GET_CONFIG

        private const val OP_ETHERNET_SET_CONFIG =
            NetworkManagementUserService.OP_ETHERNET_SET_CONFIG

        private const val OP_ETHERNET_SET_DHCP =
            NetworkManagementUserService.OP_ETHERNET_SET_DHCP

        private const val OP_ETHERNET_ENABLE =
            NetworkManagementUserService.OP_ETHERNET_ENABLE

        private const val OP_SYSTEM_CHECK =
            NetworkManagementUserService.OP_SYSTEM_CHECK

        private const val OP_CLEAR_LOGS =
            NetworkManagementUserService.OP_CLEAR_LOGS

        private const val OP_PING =
            NetworkManagementUserService.OP_PING

        fun parse(raw: String): ServiceReply {
            var kind = "UNKNOWN"
            var stage = ""
            var message = ""
            val fields = LinkedHashMap<String, String>()

            raw.lineSequence().forEach { line ->
                val separator = line.indexOf('=')
                if (separator <= 0) return@forEach

                val key = line.substring(0, separator).trim()
                val value = line.substring(separator + 1).trim()

                when (key) {
                    "RESULT" -> kind = value
                    "STAGE" -> stage = value
                    "MESSAGE" -> message = value
                    else -> fields[key] = value
                }
            }

            return ServiceReply(kind, stage, message, fields)
        }
    }
}
