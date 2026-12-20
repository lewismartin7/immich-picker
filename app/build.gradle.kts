plugins {
    id("com.android.application") version "9.3.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
}

fun buildConfigValue(propertyName: String, envName: String): String? =
    providers.gradleProperty(propertyName).orNull?.takeIf { it.isNotBlank() }
        ?: providers.environmentVariable(envName).orNull?.takeIf { it.isNotBlank() }

val resolvedVersionCode = buildConfigValue("versionCode", "VERSION_CODE")?.let { raw ->
    raw.toIntOrNull()?.takeIf { it > 0 }
        ?: error("versionCode/VERSION_CODE must be a positive integer, got '$raw'")
} ?: 1

val resolvedVersionName = buildConfigValue("versionName", "VERSION_NAME")
    ?: providers.gradleProperty("app.versionName").orNull?.takeIf { it.isNotBlank() }
    ?: "0.3.0"

val signingStoreFile = buildConfigValue("signingStoreFile", "SIGNING_STORE_FILE")
val signingStorePassword = buildConfigValue("signingStorePassword", "SIGNING_STORE_PASSWORD")
val signingKeyAlias = buildConfigValue("signingKeyAlias", "SIGNING_KEY_ALIAS")
val signingKeyPassword = buildConfigValue("signingKeyPassword", "SIGNING_KEY_PASSWORD")

val signingValues = listOf(signingStoreFile, signingStorePassword, signingKeyAlias, signingKeyPassword)
val hasReleaseSigning = signingValues.all { it != null }
check(hasReleaseSigning || signingValues.all { it == null }) {
    "Partial release signing configuration: set all of SIGNING_STORE_FILE, SIGNING_STORE_PASSWORD, SIGNING_KEY_ALIAS, and SIGNING_KEY_PASSWORD."
}

android {
    namespace = "app.immichpicker"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.immichpicker"
        minSdk = 30
        targetSdk = 37
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName
    }

    signingConfigs {
        if (hasReleaseSigning) {
            val keystoreFile = rootProject.file(signingStoreFile!!)
            check(keystoreFile.isFile) { "Signing keystore not found at ${keystoreFile.path}" }
            create("release") {
                storeFile = keystoreFile
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        aidl = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250107")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
}
