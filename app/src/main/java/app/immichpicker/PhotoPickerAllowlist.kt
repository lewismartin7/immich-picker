package app.immichpicker

import java.io.IOException

internal class PhotoPickerAllowlist(
    private val packageName: String,
    private val deviceConfig: (List<String>) -> String,
) {
    fun isAllowlisted(): Boolean = get(ALLOWLIST).orEmpty().split(',').contains(packageName)

    fun setAllowlisted(enabled: Boolean): Boolean {
        val current = get(ALLOWLIST)
        val entries = current.orEmpty().split(',').filter { it.isNotEmpty() }
        val updated = if (enabled) {
            if (get(FEATURE_FLAG).equals("false", ignoreCase = true)) {
                throw IOException("This device has disabled Photo Picker cloud media.")
            }
            if (packageName in entries) entries else entries + packageName
        } else {
            entries.filterNot { it == packageName || it == "$packageName.cloud" }
        }
        if (updated != entries) {
            val value = updated.joinToString(",").ifEmpty { null }
            if (value == null) {
                deviceConfig(listOf("delete", NAMESPACE, ALLOWLIST))
            } else {
                deviceConfig(listOf("put", NAMESPACE, ALLOWLIST, value))
            }
            if (get(ALLOWLIST) != value) {
                throw IOException("Android did not retain the Photo Picker allowlist change.")
            }
        }
        return enabled
    }

    private fun get(key: String): String? =
        deviceConfig(listOf("get", NAMESPACE, key)).takeUnless { it == "null" }

    private companion object {
        const val NAMESPACE = "mediaprovider"
        const val ALLOWLIST = "allowed_cloud_providers"
        const val FEATURE_FLAG = "cloud_media_feature_enabled"
    }
}
