package app.immichpicker

import java.io.IOException

internal class PhotoPickerAllowlist(
    private val packageName: String,
    private val waitForReadback: () -> Unit = { Thread.sleep(150) },
    private val clearImmichSelection: () -> Unit,
    private val deviceConfig: (List<String>) -> DeviceConfigResult,
) {
    fun isAllowlisted(): Boolean = diagnose { entries(get(ALLOWLIST)).any(::isImmichEntry) }

    fun allowlist(): String? = diagnose {
        if (get(FEATURE_FLAG).equals("false", ignoreCase = true)) {
            throw IOException("This device has disabled Photo Picker cloud media.")
        }
        val existing = getOverride()
        val current = entries(existing ?: get(ALLOWLIST))
        if (current.any(::isImmichEntry)) return@diagnose null

        val updated = (current.distinct() + packageName).joinToString(",")
        val write = run("override", NAMESPACE, ALLOWLIST, updated)
        if (existing == null && write.unsupported) {
            writeBase(updated)
            null
        } else {
            write.value
            verify(write) { it == updated }
            updated.takeIf { existing == null }
        }
    }

    fun removeFromAllowlist(createdOverride: String?) = diagnose {
        val existing = getOverride()
        if (existing != null) {
            val current = entries(existing)
            if (current.any(::isImmichEntry) && existing == createdOverride) {
                val clear = run("clear_override", NAMESPACE, ALLOWLIST)
                clear.value
                verify(clear, namespace = OVERRIDES, key = OVERRIDE_KEY) { it == null }
                removeFromBase(entries(get(ALLOWLIST)))
            } else if (current.any(::isImmichEntry)) {
                val updated = current.filterNot(::isImmichEntry).joinToString(",")
                val write = run("override", NAMESPACE, ALLOWLIST, updated)
                write.value
                verify(write) { it == updated }
            }
        } else {
            removeFromBase(entries(get(ALLOWLIST)))
        }
        clearImmichSelection()
    }

    private fun removeFromBase(current: List<String>) {
        val updated = current.filterNot(::isImmichEntry)
        if (updated != current) writeBase(updated.joinToString(",").ifEmpty { null })
    }

    private fun writeBase(value: String?) {
        val write = if (value == null) run("delete", NAMESPACE, ALLOWLIST)
            else run("put", NAMESPACE, ALLOWLIST, value)
        write.value
        verify(write) { it == value }
    }

    private fun verify(
        write: DeviceConfigResult,
        namespace: String = NAMESPACE,
        key: String = ALLOWLIST,
        matches: (String?) -> Boolean,
    ) {
        repeat(3) { attempt ->
            if (attempt > 0) waitForReadback()
            val read = run("get", namespace, key)
            val value = try {
                read.value
            } catch (e: IOException) {
                throw IOException("${e.message}\nWrite: ${write.details}", e)
            }
            if (matches(value)) return
            if (attempt == 2) {
                throw IOException("Android did not retain the Photo Picker allowlist change.\n${write.details}\nReadback: ${read.details}")
            }
        }
    }

    private inline fun <T> diagnose(action: () -> T): T = try {
        action()
    } catch (e: IOException) {
        val mode = try {
            run("get_sync_disabled_for_tests").details
        } catch (diagnosticError: IOException) {
            diagnosticError.message
        }
        throw IOException("${e.message}\nSync mode: $mode", e)
    }

    private fun get(key: String): String? = run("get", NAMESPACE, key).value

    private fun getOverride(): String? = run("get", OVERRIDES, OVERRIDE_KEY).value

    private fun run(vararg args: String): DeviceConfigResult = deviceConfig(args.toList())

    private fun entries(list: String?): List<String> = list.orEmpty().split(',').filter { it.isNotEmpty() }

    private fun isImmichEntry(entry: String): Boolean = entry == packageName || entry == "$packageName.cloud"

    private companion object {
        const val NAMESPACE = "mediaprovider"
        const val ALLOWLIST = "allowed_cloud_providers"
        const val OVERRIDES = "device_config_overrides"
        const val OVERRIDE_KEY = "$NAMESPACE:$ALLOWLIST"
        const val FEATURE_FLAG = "cloud_media_feature_enabled"
    }
}

internal data class DeviceConfigResult(
    val command: String,
    val exitCode: Int,
    val output: String,
    val executable: String = "device_config",
) {
    val details: String get() = "$executable $command (exit $exitCode): ${output.ifEmpty { "(no output)" }}"

    val unsupported: Boolean get() = output.startsWith("Invalid command", ignoreCase = true) ||
        output.startsWith("Unknown command", ignoreCase = true)

    val value: String?
        get() {
            if (exitCode != 0 || unsupported || output.startsWith("Error:", ignoreCase = true) ||
                output.startsWith("Failed to ", ignoreCase = true) || output.contains("SecurityException")
            ) {
                throw IOException("Android rejected the Photo Picker allowlist request.\n$details")
            }
            return output.takeUnless { it == "null" }
        }
}
