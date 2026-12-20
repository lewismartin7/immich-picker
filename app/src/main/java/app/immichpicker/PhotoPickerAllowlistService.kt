package app.immichpicker

import android.content.Context
import android.os.Binder
import android.os.Process
import androidx.annotation.Keep
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

@Keep
class PhotoPickerAllowlistService(context: Context) : IPhotoPickerAllowlist.Stub() {
    private val packageUid = context.applicationInfo.uid
    private val allowlist = PhotoPickerAllowlist(context.packageName, ::deviceConfig)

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

    private fun deviceConfig(args: List<String>): String {
        val process = ProcessBuilder(listOf("/system/bin/device_config") + args)
            .redirectErrorStream(true).start()
        try {
            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                throw IOException("Android did not respond to the Photo Picker allowlist request.")
            }
            if (process.exitValue() != 0) {
                throw IOException("Android rejected the Photo Picker allowlist request.")
            }
            return process.inputStream.bufferedReader().use { it.readText().trimEnd('\r', '\n') }
        } finally {
            process.destroyForcibly()
        }
    }
}
