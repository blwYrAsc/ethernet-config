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

    suspend fun setStaticIpv4(
        iface: String,
        ip: String,
        prefix: Int
    ): String = transact(
        op = OP_SET_IPV4,
        iface = iface,
        ip = ip,
        prefix = prefix
    )

    suspend fun clearInterfaceAddresses(iface: String): String =
        transact(
            op = OP_CLEAR,
            iface = iface
        )

    suspend fun inspectEthernetApi(): String =
        transact(op = OP_DIAGNOSTICS)

    private suspend fun transact(
        op: Int,
        iface: String? = null,
        ip: String? = null,
        prefix: Int = 0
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

        val args = Shizuku.UserServiceArgs(
            ComponentName(
                appContext,
                NetworkManagementUserService::class.java
            )
        ).daemon(false)
            .processNameSuffix("netcfg")
            .version(3)

        Log.e(TAG, "2. Binding UserService")

        val bound = withTimeout(10_000L) {
            bind(args)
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

                if (op != OP_DIAGNOSTICS) {
                    data.writeString(requireNotNull(iface))
                }

                if (op == OP_SET_IPV4) {
                    data.writeString(requireNotNull(ip))
                    data.writeInt(prefix)
                }

                Log.e(TAG, "4. Binder transact started")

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

                val result = reply.readString() ?: "OK"

                Log.e(TAG, "6. Result: $result")

                result

            } finally {
                reply.recycle()
                data.recycle()
            }

        } finally {
            Log.e(TAG, "7. Unbinding UserService")
            Shizuku.unbindUserService(args, bound.connection, true)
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

        private const val OP_SET_IPV4 =
            NetworkManagementUserService.OP_SET_IPV4

        private const val OP_CLEAR =
            NetworkManagementUserService.OP_CLEAR

        private const val OP_DIAGNOSTICS =
            NetworkManagementUserService.OP_DIAGNOSTICS
    }
}