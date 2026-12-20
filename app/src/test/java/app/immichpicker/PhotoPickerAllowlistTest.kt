package app.immichpicker

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class PhotoPickerAllowlistTest {
    private val packageName = "app.immichpicker"
    private val allowlistKey = "allowed_cloud_providers"
    private val config = mutableMapOf<String, String>()
    private var acceptWrites = true
    private val commands = mutableListOf<List<String>>()
    private val allowlist = PhotoPickerAllowlist(packageName) { args ->
        commands += args
        assertEquals("mediaprovider", args[1])
        when (args[0]) {
            "put" -> if (acceptWrites) config[args[2]] = args[3]
            "delete" -> if (acceptWrites) config.remove(args[2])
            "get" -> Unit
            else -> error("Unexpected command: ${args[0]}")
        }
        config[args[2]] ?: "null"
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
        assertThrows(IOException::class.java) { allowlist.setAllowlisted(true) }
        assertFalse(allowlist.isAllowlisted())
    }

    @Test
    fun doesNotOverrideTheDevicesCloudMediaFlag() {
        config["cloud_media_feature_enabled"] = "false"
        assertThrows(IOException::class.java) { allowlist.setAllowlisted(true) }
        assertTrue(commands.all { it[0] == "get" })
    }
}
