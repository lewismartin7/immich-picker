package app.immichpicker

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class PhotoPickerAllowlistTest {
    private val packageName = "app.immichpicker"
    private val allowlistKey = "allowed_cloud_providers"
    private val config = mutableMapOf<String, String>()
    private var sticky: String? = null
    private var supportsOverride = false
    private var overrideError: DeviceConfigResult? = null
    private var acceptWrites = true
    private val commands = mutableListOf<List<String>>()
    private var selectionCleared = false
    private val allowlist = PhotoPickerAllowlist(
        packageName,
        waitForReadback = {},
        readBase = { config[allowlistKey] },
        clearImmichSelection = {
            assertFalse((sticky ?: config[allowlistKey]).orEmpty().split(",").contains(packageName))
            selectionCleared = true
        },
    ) { args ->
        commands += args
        val command = args.joinToString(" ")
        val output = when (args[0]) {
            "put" -> {
                if (acceptWrites) config[args[2]] = args[3]
                ""
            }
            "delete" -> {
                if (acceptWrites) config.remove(args[2])
                ""
            }
            "override" -> {
                if (overrideError != null) return@PhotoPickerAllowlist requireNotNull(overrideError)
                if (!supportsOverride) {
                    return@PhotoPickerAllowlist DeviceConfigResult(command, 255, "Invalid command: override")
                }
                if (acceptWrites) sticky = args[3]
                ""
            }
            "clear_override" -> {
                if (acceptWrites) sticky = null
                ""
            }
            "get" -> when {
                args[1] == "device_config_overrides" -> sticky
                args[2] == allowlistKey -> sticky ?: config[allowlistKey]
                else -> config[args[2]]
            } ?: "null"
            "get_sync_disabled_for_tests" -> "none"
            else -> error("Unexpected command: ${args[0]}")
        }
        DeviceConfigResult(command, 0, output)
    }

    @Test
    fun appendsPackageWithoutReplacingExistingEntriesOrDuplicatingIt() {
        config[allowlistKey] = "com.google.android.apps.photos.cloudpicker,another.provider"
        assertFalse(allowlist.isAllowlisted())
        assertTrue(allowlist.setAllowlisted(true))
        assertTrue(allowlist.setAllowlisted(true))
        assertTrue(allowlist.isAllowlisted())
        assertEquals("com.google.android.apps.photos.cloudpicker,another.provider,$packageName", config[allowlistKey])
        assertEquals(1, commands.count { it[0] == "put" })
    }

    @Test
    fun removesOnlyImmichEntriesFromTheLatestList() {
        config[allowlistKey] = "first.provider,$packageName,$packageName.cloud,$packageName.other,latest.provider"
        assertFalse(allowlist.setAllowlisted(false))
        assertFalse(allowlist.isAllowlisted())
        assertEquals("first.provider,$packageName.other,latest.provider", config[allowlistKey])
    }

    @Test
    fun deletesTheOverrideWhenRemovingTheOnlyEntry() {
        assertTrue(allowlist.setAllowlisted(true))
        assertEquals(packageName, config[allowlistKey])
        assertFalse(allowlist.setAllowlisted(false))
        assertNull(config[allowlistKey])
    }

    @Test
    fun rejectsAWriteThatAndroidDoesNotRetain() {
        acceptWrites = false
        val error = assertThrows(IOException::class.java) { allowlist.setAllowlisted(true) }
        assertTrue(error.message.orEmpty().contains("put mediaprovider $allowlistKey $packageName (exit 0)"))
        assertTrue(error.message.orEmpty().contains("Readback: device_config get mediaprovider $allowlistKey (exit 0): null"))
        assertTrue(error.message.orEmpty().contains("Sync mode: device_config get_sync_disabled_for_tests (exit 0): none"))
        assertFalse(allowlist.isAllowlisted())
    }

    @Test
    fun doesNotOverrideTheDevicesCloudMediaFlag() {
        config["cloud_media_feature_enabled"] = "false"
        assertThrows(IOException::class.java) { allowlist.setAllowlisted(true) }
        assertTrue(commands.all { it[0] == "get" || it[0] == "get_sync_disabled_for_tests" })
    }

    @Test
    fun scopedOverrideSurvivesServerUpdateAndUndoRevealsTheLatestList() {
        supportsOverride = true
        config[allowlistKey] = "first.provider"
        assertTrue(allowlist.setAllowlisted(true))
        assertEquals("first.provider,$packageName", sticky)
        config[allowlistKey] = "first.provider,latest.provider"
        assertTrue(allowlist.isAllowlisted())
        assertFalse(allowlist.setAllowlisted(false))
        assertFalse(allowlist.isAllowlisted())
        assertNull(sticky)
        assertEquals("first.provider,latest.provider", config[allowlistKey])
        assertFalse(commands.any { it[0] in listOf("put", "delete", "set_sync_disabled_for_tests") })
    }

    @Test
    fun refusesToReplaceAnExistingLocalOverride() {
        supportsOverride = true
        sticky = "first.provider"
        val error = assertThrows(IOException::class.java) { allowlist.setAllowlisted(true) }
        assertTrue(error.message.orEmpty().contains("already has a local Photo Picker allowlist override"))
        assertEquals("first.provider", sticky)
    }

    @Test
    fun removalPreservesProvidersAddedToTheLocalOverride() {
        supportsOverride = true
        config[allowlistKey] = "first.provider,latest.provider"
        sticky = "first.provider,$packageName,external.provider"
        assertFalse(allowlist.setAllowlisted(false))
        assertEquals("first.provider,external.provider,latest.provider", sticky)
        assertFalse(commands.any { it[0] == "clear_override" })
        assertTrue(selectionCleared)
    }

    @Test
    fun reportsAndroidsExactErrorEvenWithAZeroExitCode() {
        val output = "Error: must be root to write aconfig flag"
        overrideError = DeviceConfigResult("override mediaprovider $allowlistKey $packageName", 0, output)
        val error = assertThrows(IOException::class.java) { allowlist.setAllowlisted(true) }
        assertTrue(error.message.orEmpty().contains("(exit 0): $output"))
        assertFalse(commands.any { it[0] == "put" })
    }
}
