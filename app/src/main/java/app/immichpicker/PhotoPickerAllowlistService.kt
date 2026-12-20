package app.immichpicker

import android.content.Context
import android.os.Binder
import android.os.Process
import androidx.annotation.Keep
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

@Keep
class PhotoPickerAllowlistService(context: Context) : IPhotoPickerAllowlist.Stub() {
    private val packageUid = context.applicationInfo.uid
    private val providerAuthority = "${context.packageName}.cloud"
    private val userId = packageUid / PER_USER_RANGE
    private val allowlist = PhotoPickerAllowlist(
        context.packageName,
        readBase = ::readBase,
        clearImmichSelection = ::clearImmichSelection,
        deviceConfig = ::deviceConfig,
    )

    override fun destroy() {
        if (Binder.getCallingUid() != Process.myUid()) throw SecurityException()
        exitProcess(0)
    }

    @Synchronized
    override fun isAllowlisted(): Boolean = forApp { allowlist.isAllowlisted() }

    @Synchronized
    override fun setAllowlisted(enabled: Boolean): Boolean = forApp { allowlist.setAllowlisted(enabled) }

    private fun <T> forApp(action: () -> T): T {
        if (Binder.getCallingUid() != packageUid) throw SecurityException()
        return try {
            action()
        } catch (e: IOException) {
            throw IllegalStateException(e.message)
        }
    }

    private fun readBase(): String? {
        val result = shellCommand("content", listOf(
            "call", "--uri", "content://settings", "--method", "GET_config",
            "--arg", "mediaprovider/allowed_cloud_providers",
        ))
        val output = result.value.orEmpty()
        if (!output.startsWith("Result: Bundle[{value=") || !output.endsWith("}]")) {
            throw IOException("Could not read the base Photo Picker allowlist.\n${result.details}")
        }
        return output.removePrefix("Result: Bundle[{value=").removeSuffix("}]").takeUnless { it == "null" }
    }

    private fun clearImmichSelection() {
        val selected = mediaCall("get_cloud_provider")
        val value = selected.value.orEmpty()
        if (!value.startsWith("Result: Bundle[{get_cloud_provider_result=") || !value.endsWith("}]")) {
            throw IOException("Could not check the selected Photo Picker provider.\n${selected.details}")
        }
        if (value != "Result: Bundle[{get_cloud_provider_result=$providerAuthority}]") return
        val cleared = mediaCall("set_cloud_provider", "--extra", "cloud_provider:n:")
        if (cleared.value != "Result: Bundle[{set_cloud_provider_result=true}]") {
            throw IOException("Could not deselect Immich Picker.\n${cleared.details}")
        }
    }

    private fun mediaCall(method: String, vararg args: String): DeviceConfigResult =
        shellCommand("content", listOf("call", "--user", userId.toString(), "--uri", "content://media", "--method", method) + args)

    private fun deviceConfig(args: List<String>): DeviceConfigResult = shellCommand("device_config", args)

    private fun shellCommand(executable: String, args: List<String>): DeviceConfigResult {
        val command = args.joinToString(" ")
        val process = try {
            ProcessBuilder(listOf("/system/bin/$executable") + args).redirectErrorStream(true).start()
        } catch (e: IOException) {
            throw IOException("Could not start $executable $command: ${e.message}", e)
        }
        val output = StringBuffer()
        val reader = thread(isDaemon = true) {
            runCatching {
                process.inputStream.bufferedReader().use { input ->
                    val buffer = CharArray(1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.append(buffer, 0, minOf(count, 4096 - output.length))
                    }
                }
            }
        }
        try {
            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                throw IOException("$executable $command timed out: $output")
            }
            reader.join(1_000)
            if (reader.isAlive) throw IOException("Could not read $executable $command output: $output")
            return DeviceConfigResult(command, process.exitValue(), output.toString().trimEnd('\r', '\n'), executable)
        } finally {
            process.destroyForcibly()
        }
    }

    private companion object {
        const val PER_USER_RANGE = 100_000
    }
}
