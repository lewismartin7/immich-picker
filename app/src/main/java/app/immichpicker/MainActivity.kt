package app.immichpicker

import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ext.SdkExtensions
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.enableEdgeToEdge(window)
        val systemBars = WindowCompat.getInsetsController(window, window.decorView)
        if (Build.VERSION.SDK_INT < 33 && supportsCloudPicker()) {
            val provider = ComponentName(packageName, "$packageName.ImmichCloudProvider")
            if (packageManager.getComponentEnabledSetting(provider) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                packageManager.setComponentEnabledSetting(provider, PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP)
            }
        }
        val picking = intent.action in setOf(Intent.ACTION_GET_CONTENT, Intent.ACTION_PICK)
        val multiple = picking && intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
        val review = intent.action in setOf(Intent.ACTION_VIEW, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE,
            MEDIA_REVIEW, CAMERA_REVIEW)
        val incoming = if (review) buildList {
            intent.data?.takeIf { it.scheme == "content" }?.let { add(it) }
            intent.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.takeIf { it.scheme == "content" }?.let { add(it) }
            }
            when (intent.action) {
                Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.takeIf { it.scheme == "content" }?.let { add(it) }
                Intent.ACTION_SEND_MULTIPLE ->
                    IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                        ?.filterTo(this) { it.scheme == "content" }
                else -> Unit
            }
        }.distinct() else emptyList()
        val type = when {
            intent.type?.startsWith("image/") == true || intent.data?.pathSegments?.contains("images") == true -> "IMAGE"
            intent.type?.startsWith("video/") == true || intent.data?.pathSegments?.contains("video") == true -> "VIDEO"
            else -> null
        }
        setContent {
            val darkTheme = isSystemInDarkTheme()
            SideEffect {
                systemBars.isAppearanceLightStatusBars = !darkTheme
                systemBars.isAppearanceLightNavigationBars = !darkTheme
            }
            MaterialTheme(colorScheme = if (darkTheme) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    var library by rememberSaveable { mutableStateOf(!review) }
                    if (library) {
                        LibraryRoute(if (picking) PickRequest(type, intent.type, multiple) else null,
                            if (review) ({ library = false }) else null)
                    } else {
                        ReviewScreen(incoming, intent.type, openLibrary = { library = true })
                    }
                }
            }
        }
    }

    @Composable
    private fun LibraryRoute(pick: PickRequest?, backToReview: (() -> Unit)?) {
        val store = remember { ConnectionStore(this) }
        var connection by remember { mutableStateOf<Connection?>(null) }
        var initializing by remember { mutableStateOf(true) }
        var editing by rememberSaveable { mutableStateOf(false) }
        var showPhotoPicker by rememberSaveable { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(store) {
            try {
                connection = withContext(Dispatchers.IO) { store.load() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "The saved connection could not be read. Enter it again."
            } finally {
                initializing = false
            }
        }
        BackHandler(editing && connection != null || backToReview != null) {
            if (editing && connection != null) editing = false else backToReview?.invoke()
        }
        val current = connection
        when {
            initializing -> Column(Modifier.safeDrawingPadding().padding(24.dp)) { CircularProgressIndicator() }
            current == null || editing -> SetupScreen(current?.server.orEmpty(), error,
                openPhotoPicker = if (pick == null && supportsCloudPicker()) ({ showPhotoPicker = true }) else null,
            ) { server, key ->
                val updated = Connection(server, key)
                withContext(Dispatchers.IO) {
                    updated.api().validate()
                    store.save(updated)
                }
                connection = updated
                editing = false
                error = null
            }
            else -> key(current.id) {
                val api = remember { current.api() }
                LibraryScreen(api, pick, settings = { editing = true }, onPick = { assets ->
                    deliverSelection(api, assets, pick?.mime)
                })
            }
        }
        if (showPhotoPicker) PhotoPickerSettingsDialog(this) { showPhotoPicker = false }
    }

    private suspend fun deliverSelection(api: ImmichApi, assets: List<Asset>, requestedMime: String?) {
        val shared = withContext(Dispatchers.IO) {
            val root = File(cacheDir, "picked")
            val cutoff = System.currentTimeMillis() - 7 * 24 * 60 * 60 * 1000L
            root.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
            val folder = File(root, UUID.randomUUID().toString())
            try {
                assets.mapIndexed { index, asset ->
                    val item = File(folder, index.toString()).apply { mkdirs() }
                    val name = asset.name.substringAfterLast('/').substringAfterLast('\\')
                        .filterNot { it.isISOControl() }.takeIf { it.isNotBlank() && it !in setOf(".", "..") }
                        ?: "media"
                    var file = File(item, name)
                    val downloadedMime = api.download(asset.id, file)
                    val mime = if (downloadedMime.startsWith("image/") || downloadedMime.startsWith("video/"))
                        downloadedMime else asset.mimeType()
                    if (!matchesMime(mime, requestedMime)) throw IOException("Immich returned media outside the requested format.")
                    if (MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase(Locale.ROOT)) != mime) {
                        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                        if (extension != null) {
                            val renamed = File(item, "${file.nameWithoutExtension}.$extension")
                            if (file.renameTo(renamed)) file = renamed
                        }
                    }
                    FileProvider.getUriForFile(this@MainActivity, "$packageName.files", file) to mime
                }
            } catch (e: Exception) {
                folder.deleteRecursively()
                throw e
            }
        }
        val clip = ClipData("Immich media", shared.map { it.second }.distinct().toTypedArray(), ClipData.Item(shared.first().first))
        shared.drop(1).forEach { (uri, _) -> clip.addItem(ClipData.Item(uri)) }
        val result = Intent().apply {
            if (shared.size == 1) setDataAndType(shared.first().first, shared.first().second)
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        setResult(RESULT_OK, result)
        finish()
    }

    companion object {
        private const val MEDIA_REVIEW = "android.provider.action.REVIEW"
        private const val CAMERA_REVIEW = "com.android.camera.action.REVIEW"
    }
}

private fun supportsCloudPicker(): Boolean =
    Build.VERSION.SDK_INT >= 33 || SdkExtensions.getExtensionVersion(Build.VERSION_CODES.R) >= 3

internal data class PickRequest(val type: String?, val mime: String?, val multiple: Boolean)

internal fun Asset.mimeType(): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase(Locale.ROOT))
        ?: if (type == "VIDEO") "video/*" else "image/*"

internal fun matchesMime(actual: String, expected: String?): Boolean =
    expected == null || expected == "*/*" || actual.equals(expected, ignoreCase = true) ||
        (expected.endsWith("/*") && actual.startsWith(expected.substringBefore('/') + "/", ignoreCase = true))

internal fun Exception.userMessage(): String = when (this) {
    is javax.net.ssl.SSLException -> "Could not verify the Immich server’s HTTPS certificate."
    is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException ->
        "Could not reach the Immich server. Check the URL and your connection."
    is IOException, is IllegalArgumentException -> message ?: "Could not complete the request."
    else -> "Could not complete the request."
}

@Composable
private fun SetupScreen(
    initialServer: String,
    initialError: String?,
    openPhotoPicker: (() -> Unit)?,
    save: suspend (String, String) -> Unit,
) {
    var server by rememberSaveable { mutableStateOf(initialServer) }
    var apiKey by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember(initialError) { mutableStateOf(initialError) }
    val scope = rememberCoroutineScope()
    Column(
        Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Connect to Immich", style = MaterialTheme.typography.headlineSmall)
        Text("Enter your server’s HTTPS URL and a read-only API key.")
        OutlinedTextField(server, { server = it }, Modifier.fillMaxWidth(), label = { Text("Server URL") },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), enabled = !busy)
        OutlinedTextField(apiKey, { apiKey = it }, Modifier.fillMaxWidth(), label = { Text("API key") },
            visualTransformation = PasswordVisualTransformation(), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), enabled = !busy)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(enabled = server.isNotBlank() && apiKey.isNotBlank() && !busy, onClick = {
            busy = true
            error = null
            scope.launch {
                try {
                    save(server.trim(), apiKey.trim())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = e.userMessage()
                } finally {
                    busy = false
                }
            }
        }) { Text(if (busy) "Connecting…" else "Connect") }
        openPhotoPicker?.let {
            TextButton(onClick = it, enabled = !busy) { Text("Photo Picker cloud media") }
        }
    }
}
