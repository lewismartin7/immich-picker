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
        assertNull(allowlist.allowlist())
        assertNull(allowlist.allowlist())
        assertTrue(allowlist.isAllowlisted())
        assertEquals("com.google.android.apps.photos.cloudpicker,another.provider,$packageName", config[allowlistKey])
        assertEquals(1, commands.count { it[0] == "put" })
    }

    @Test
    fun removesOnlyImmichEntriesFromTheLatestList() {
        config[allowlistKey] = "first.provider,$packageName,$packageName.cloud,$packageName.other,latest.provider"
        allowlist.removeFromAllowlist(null)
        assertFalse(allowlist.isAllowlisted())
        assertEquals("first.provider,$packageName.other,latest.provider", config[allowlistKey])
    }

    @Test
    fun deletesTheOverrideWhenRemovingTheOnlyEntry() {
        assertNull(allowlist.allowlist())
        assertEquals(packageName, config[allowlistKey])
        allowlist.removeFromAllowlist(null)
        assertNull(config[allowlistKey])
    }

    @Test
    fun rejectsAWriteThatAndroidDoesNotRetain() {
        acceptWrites = false
        val error = assertThrows(IOException::class.java) { allowlist.allowlist() }
        assertTrue(error.message.orEmpty().contains("put mediaprovider $allowlistKey $packageName (exit 0)"))
        assertTrue(error.message.orEmpty().contains("Readback: device_config get mediaprovider $allowlistKey (exit 0): null"))
        assertTrue(error.message.orEmpty().contains("Sync mode: device_config get_sync_disabled_for_tests (exit 0): none"))
        assertFalse(allowlist.isAllowlisted())
    }

    @Test
    fun doesNotOverrideTheDevicesCloudMediaFlag() {
        config["cloud_media_feature_enabled"] = "false"
        assertThrows(IOException::class.java) { allowlist.allowlist() }
        assertTrue(commands.all { it[0] == "get" || it[0] == "get_sync_disabled_for_tests" })
    }

    @Test
    fun scopedOverrideSurvivesServerUpdateAndUndoRevealsTheLatestList() {
        supportsOverride = true
        config[allowlistKey] = "first.provider"
        val createdOverride = allowlist.allowlist()
        assertEquals("first.provider,$packageName", createdOverride)
        assertEquals("first.provider,$packageName", sticky)
        config[allowlistKey] = "first.provider,latest.provider"
        assertTrue(allowlist.isAllowlisted())
        allowlist.removeFromAllowlist(createdOverride)
        assertFalse(allowlist.isAllowlisted())
        assertNull(sticky)
        assertEquals("first.provider,latest.provider", config[allowlistKey])
        assertFalse(commands.any { it[0] in listOf("put", "delete", "set_sync_disabled_for_tests") })
    }

    @Test
    fun appendsToAnExistingLocalOverrideAndUndoRestoresItsEntriesInOrder() {
        supportsOverride = true
        config[allowlistKey] = "base.only,codes.dreaming.cloudmedia"
        sticky = "codes.dreaming.cloudmedia,first.provider,codes.dreaming.cloudmedia"
        val createdOverride = allowlist.allowlist()
        assertNull(createdOverride)
        assertEquals("codes.dreaming.cloudmedia,first.provider,$packageName", sticky)
        assertNull(allowlist.allowlist())
        assertEquals(1, commands.count { it[0] == "override" })
        allowlist.removeFromAllowlist(createdOverride)
        assertEquals("codes.dreaming.cloudmedia,first.provider", sticky)
        assertEquals("base.only,codes.dreaming.cloudmedia", config[allowlistKey])
    }

    @Test
    fun undoKeepsAPreexistingOverrideEvenWhenAllItsEntriesAreInTheBaseList() {
        supportsOverride = true
        config[allowlistKey] = "first.provider,base.only"
        sticky = "first.provider"
        allowlist.removeFromAllowlist(allowlist.allowlist())
        assertEquals("first.provider", sticky)
        assertFalse(commands.any { it[0] == "clear_override" })
    }

    @Test
    fun removalPreservesProvidersAddedToTheLocalOverride() {
        supportsOverride = true
        config[allowlistKey] = "first.provider,latest.provider"
        val createdOverride = allowlist.allowlist()
        sticky = "first.provider,$packageName,external.provider"
        allowlist.removeFromAllowlist(createdOverride)
        assertEquals("first.provider,external.provider", sticky)
        assertFalse(commands.any { it[0] == "clear_override" })
        assertTrue(selectionCleared)
    }

    @Test
    fun reportsAndroidsExactErrorEvenWithAZeroExitCode() {
        val output = "Error: must be root to write aconfig flag"
        overrideError = DeviceConfigResult("override mediaprovider $allowlistKey $packageName", 0, output)
        val error = assertThrows(IOException::class.java) { allowlist.allowlist() }
        assertTrue(error.message.orEmpty().contains("(exit 0): $output"))
        assertFalse(commands.any { it[0] == "put" })
    }
}
