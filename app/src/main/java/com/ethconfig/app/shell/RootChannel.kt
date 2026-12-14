package com.ethconfig.app.shell

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Root transport for EthernetManager configuration.
 *
 * The shell UserService (UID 2000) is refused by EthernetManagerService with
 * "Requires NETWORK_STACK". When a root manager (KernelSU / Magisk) is active, the
 * same call is made by [RootTool] in a separate app_process started through `su`,
 * i.e. with UID 0, which the service accepts.
 *
 * The helper is optional: without root every method simply reports why it is
 * unavailable and the caller keeps its existing behaviour.
 */
object RootChannel {
    private const val TAG = "NetCfg"
    private const val ENTRY = "com.ethconfig.app.shell.RootTool"
    private const val TIMEOUT_SECONDS = 45L

    private val SU_CANDIDATES = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/debug_ramdisk/su",
        "/debug_ramdisk/ksu/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
        "/data/adb/magisk/su"
    )

    private val APP_PROCESS_CANDIDATES = listOf(
        "/system/bin/app_process",
        "/system/bin/app_process64",
        "/system/bin/app_process32"
    )

    private val SAFE_ARG = Regex("[A-Za-z0-9_.:-]{1,64}")

    private fun candidatePaths(): List<String> {
        val paths = LinkedHashSet<String>()
        paths += SU_CANDIDATES
        // Also honour PATH of this process, skipping the Android virtualization su
        // (/apex/com.android.virt/bin/su) which belongs to a closed socket.
        System.getenv("PATH").orEmpty().split(":").forEach { dir ->
            if (dir.isNotBlank() && !dir.contains("virt")) paths += "$dir/su"
        }
        return paths.toList()
    }

    fun suBinary(): String? = candidatePaths().firstOrNull { path ->
        try {
            File(path).let { it.exists() && it.canExecute() }
        } catch (e: Exception) {
            false
        }
    }

    /** Short description of where su was looked for; shown in the result card when absent. */
    fun diagnostics(): String {
        val checked = SU_CANDIDATES.joinToString(", ") { path ->
            val file = File(path)
            "$path=${if (file.exists()) (if (file.canExecute()) "exec" else "noexec") else "absent"}"
        }
        return "su not found. $checked. PATH=${System.getenv("PATH")}"
    }

    private fun appProcess(): String = APP_PROCESS_CANDIDATES.firstOrNull { File(it).exists() }
        ?: APP_PROCESS_CANDIDATES.first()

    fun isAvailable(): Boolean = suBinary() != null

    suspend fun setStaticConfig(
        context: Context,
        iface: String,
        ip: String,
        prefix: Int,
        gateway: String,
        dns1: String,
        dns2: String = ""
    ): ShizukuNetworkManager.ServiceReply = withContext(Dispatchers.IO) {
        val args = listOf(
            "set",
            iface,
            ip,
            prefix.toString(),
            gateway,
            dns1.ifBlank { "-" },
            dns2.ifBlank { "-" }
        )
        ShizukuNetworkManager.parse(runTool(context, args))
    }

    suspend fun setDhcp(context: Context, iface: String): ShizukuNetworkManager.ServiceReply =
        withContext(Dispatchers.IO) {
            ShizukuNetworkManager.parse(runTool(context, listOf("dhcp", iface)))
        }

    /** Runs `su -c id` and returns the raw output; used for diagnostics only. */
    suspend fun whoAmI(context: Context): String = withContext(Dispatchers.IO) {
        val su = suBinary() ?: return@withContext "su not found"
        runSu(su, "id")
    }

    private fun runTool(context: Context, args: List<String>): String {
        if (args.any { !SAFE_ARG.matches(it) }) {
            return "RESULT=INVALID\nSTAGE=root\nMESSAGE=unsafe argument"
        }

        val su = suBinary()
            ?: return "RESULT=UNAVAILABLE\nSTAGE=root\nMESSAGE=su binary not found"

        val apk = context.applicationInfo.sourceDir
        val quotedApk = "'" + apk.replace("'", "'\\''") + "'"

        val command = buildString {
            append("CLASSPATH=").append(quotedApk)
            append(" ANDROID_ROOT=/system ANDROID_DATA=/data")
            append(" ").append(appProcess())
            append(" -Djava.class.path=").append(quotedApk)
            append(" /system/bin ").append(ENTRY)
            append(" ").append(args.joinToString(" "))
        }

        Log.e(TAG, "root tool: ${args.joinToString(" ")}")

        val output = runSu(su, command)
        Log.e(TAG, "root tool output: ${output.take(400)}")
        return output
    }

    private fun runSu(su: String, command: String): String {
        return try {
            val process = ProcessBuilder(su, "-c", command)
                .redirectErrorStream(true)
                .start()

            val finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)

            if (!finished) {
                process.destroyForcibly()
                return "RESULT=TIMEOUT\nSTAGE=su\nMESSAGE=root request was not confirmed within ${TIMEOUT_SECONDS}s (allow it in KernelSU)"
            }

            process.inputStream.bufferedReader().use { it.readText() }
        } catch (t: Throwable) {
            Log.e(TAG, "su execution failed", t)
            "RESULT=ERROR\nSTAGE=su\nCLASS=${t.javaClass.name}\nMESSAGE=${(t.message ?: "").replace("\n", " ")}"
        }
    }
}
