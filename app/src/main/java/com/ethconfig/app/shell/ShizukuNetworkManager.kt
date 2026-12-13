package com.ethconfig.app.shell

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Calls NetworkManagementService from a Shizuku shell-UID process. */
class ShizukuNetworkManager(context: Context) {
    private val appContext = context.applicationContext

    suspend fun setStaticIpv4(iface: String, ip: String, prefix: Int): String =
        transact(OP_SET_IPV4, iface, ip, prefix)

    suspend fun clearInterfaceAddresses(iface: String): String = transact(OP_CLEAR, iface)

    private suspend fun transact(op: Int, iface: String, ip: String? = null, prefix: Int = 0): String =
        withContext(Dispatchers.IO) {
            check(Shizuku.pingBinder()) { "Shizuku is not running" }
            check(Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                "Shizuku permission not granted"
            }
            val args = Shizuku.UserServiceArgs(
                ComponentName(appContext, NetworkManagementUserService::class.java)
            ).daemon(false).processNameSuffix("netcfg").version(1)

            val bound = bind(args)
            try {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(NetworkManagementUserService.DESCRIPTOR)
                    data.writeInt(op)
                    data.writeString(iface)
                    if (op == OP_SET_IPV4) {
                        data.writeString(requireNotNull(ip))
                        data.writeInt(prefix)
                    }
                    check(bound.binder.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0)) {
                        "UserService rejected Binder transaction"
                    }
                    reply.readException()
                    reply.readString() ?: "OK"
                } finally {
                    reply.recycle()
                    data.recycle()
                }
            } finally {
                Shizuku.unbindUserService(args, bound.connection, true)
            }
        }

    private suspend fun bind(args: Shizuku.UserServiceArgs): Bound =
        suspendCancellableCoroutine { continuation ->
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    if (service == null) {
                        if (continuation.isActive) continuation.resumeWithException(
                            IllegalStateException("UserService returned no Binder")
                        )
                    } else if (continuation.isActive) {
                        continuation.resume(Bound(service, this))
                    } else {
                        Shizuku.unbindUserService(args, this, true)
                    }
                }
                override fun onServiceDisconnected(name: ComponentName?) {
                    if (continuation.isActive) continuation.resumeWithException(
                        IllegalStateException("Shizuku UserService disconnected")
                    )
                }
            }
            continuation.invokeOnCancellation { Shizuku.unbindUserService(args, connection, true) }
            try {
                Shizuku.bindUserService(args, connection)
            } catch (t: Throwable) {
                if (continuation.isActive) continuation.resumeWithException(t)
            }
        }

    private data class Bound(val binder: IBinder, val connection: ServiceConnection)

    companion object {
        private const val OP_SET_IPV4 = NetworkManagementUserService.OP_SET_IPV4
        private const val OP_CLEAR = NetworkManagementUserService.OP_CLEAR
    }
}
