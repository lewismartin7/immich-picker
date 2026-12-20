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
    private val allowlist = PhotoPickerAllowlist(context.packageName, deviceConfig = ::deviceConfig)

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

    private fun deviceConfig(args: List<String>): DeviceConfigResult {
        val command = args.joinToString(" ")
        val process = try {
            ProcessBuilder(listOf("/system/bin/device_config") + args).redirectErrorStream(true).start()
        } catch (e: IOException) {
            throw IOException("Could not start device_config $command: ${e.message}", e)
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
                throw IOException("device_config $command timed out: $output")
            }
            reader.join(1_000)
            if (reader.isAlive) throw IOException("Could not read device_config $command output: $output")
            return DeviceConfigResult(command, process.exitValue(), output.toString().trimEnd('\r', '\n'))
        } finally {
            process.destroyForcibly()
        }
    }
}
