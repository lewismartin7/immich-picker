package app.immichpicker

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
private const val PERMISSION_REQUEST = 301
private const val PICKER_SETTINGS = "android.provider.action.PICK_IMAGES_SETTINGS"
private const val CREATED_OVERRIDE = "created_override"

private enum class ShizukuState(val message: String) {
    NotInstalled("Install Shizuku to change the Photo Picker allowlist."),
    NotRunning("Start Shizuku, then return here."),
    Outdated("Update Shizuku to version 13 or later."),
    PermissionNeeded("Grant Immich Picker access to Shizuku to change the allowlist."),
    PermissionDenied("Shizuku access was denied. Allow Immich Picker in Shizuku’s authorized apps."),
    Ready("Checking the Photo Picker allowlist…"),
}

@Composable
internal fun PhotoPickerSettingsDialog(activity: ComponentActivity, close: () -> Unit) {
    var shizuku by remember { mutableStateOf(activity.shizukuState()) }
    var service by remember { mutableStateOf<IPhotoPickerAllowlist?>(null) }
    var allowlisted by remember { mutableStateOf<Boolean?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val preferences = remember(activity) { activity.getSharedPreferences("photo_picker", Context.MODE_PRIVATE) }

    DisposableEffect(activity) {
        fun checkShizuku() {
            shizuku = activity.shizukuState()
            refresh++
        }
        val resume = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) checkShizuku()
        }
        val received = Shizuku.OnBinderReceivedListener { checkShizuku() }
        val dead = Shizuku.OnBinderDeadListener { checkShizuku() }
        val permission = Shizuku.OnRequestPermissionResultListener { request, result ->
            if (request == PERMISSION_REQUEST) {
                checkShizuku()
                if (result != PackageManager.PERMISSION_GRANTED && shizuku == ShizukuState.PermissionNeeded) {
                    error = "Shizuku access was not granted."
                }
            }
        }
        activity.lifecycle.addObserver(resume)
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(permission)
        onDispose {
            activity.lifecycle.removeObserver(resume)
            Shizuku.removeBinderReceivedListener(received)
            Shizuku.removeBinderDeadListener(dead)
            Shizuku.removeRequestPermissionResultListener(permission)
        }
    }

    DisposableEffect(shizuku, retry) {
        service = null
        allowlisted = null
        if (shizuku != ShizukuState.Ready) return@DisposableEffect onDispose {}
        error = null
        val serviceName = "picker_allowlist_${activity.applicationInfo.uid}"
        val args = Shizuku.UserServiceArgs(ComponentName(activity, PhotoPickerAllowlistService::class.java))
            .daemon(false)
            .tag(serviceName)
            .version(4)
            .processNameSuffix(serviceName)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                error = null
                service = IPhotoPickerAllowlist.Stub.asInterface(binder)
            }

            override fun onServiceDisconnected(name: ComponentName) {
                service = null
                allowlisted = null
            }
        }
        try {
            Shizuku.bindUserService(args, connection)
        } catch (_: RuntimeException) {
            error = "Could not connect to Shizuku."
        }
        onDispose {
            runCatching { Shizuku.unbindUserService(args, connection, false) }
        }
    }

    LaunchedEffect(shizuku, service, retry) {
        if (shizuku == ShizukuState.Ready && service == null) {
            delay(8_000)
            error = "Could not connect to Shizuku."
        }
    }

    LaunchedEffect(service, refresh, busy) {
        val connected = service
        if (connected != null && !busy) {
            try {
                allowlisted = withContext(Dispatchers.IO) { connected.isAllowlisted() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                allowlisted = null
                error = e.allowlistMessage()
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("Photo Picker cloud media") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Allowlist Immich Picker, then select it in Android’s Photo Picker settings. Android may reset the allowlist.")
                Text(when {
                    busy -> "Updating the Photo Picker allowlist…"
                    allowlisted == true -> "Immich Picker is allowlisted."
                    allowlisted == false -> "Immich Picker is not allowlisted."
                    else -> shizuku.message
                })
                error?.let { SelectionContainer { Text(it, color = MaterialTheme.colorScheme.error) } }
                when (shizuku) {
                    ShizukuState.PermissionNeeded -> Button(onClick = {
                        error = null
                        try {
                            Shizuku.requestPermission(PERMISSION_REQUEST)
                        } catch (_: RuntimeException) {
                            shizuku = activity.shizukuState()
                            error = "Could not request Shizuku access."
                        }
                    }) { Text("Grant Shizuku access") }
                    ShizukuState.Ready -> {
                        val connected = service
                        val current = allowlisted
                        if (connected != null && current != null) {
                            Button(enabled = !busy, onClick = {
                                error = null
                                busy = true
                                scope.launch {
                                    try {
                                        allowlisted = withContext(Dispatchers.IO) {
                                            if (current) {
                                                connected.removeFromAllowlist(preferences.getString(CREATED_OVERRIDE, null))
                                                preferences.edit().remove(CREATED_OVERRIDE).apply()
                                            } else {
                                                val createdOverride = connected.allowlist()
                                                preferences.edit().putString(CREATED_OVERRIDE, createdOverride).apply()
                                            }
                                            !current
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        error = e.allowlistMessage()
                                    } finally {
                                        busy = false
                                    }
                                }
                            }) { Text(if (current) "Remove from allowlist" else "Allowlist Immich Picker") }
                        } else if (error != null) {
                            TextButton(onClick = { retry++ }) { Text("Try again") }
                        }
                    }
                    else -> Unit
                }
                TextButton(enabled = !busy, onClick = {
                    try {
                        activity.startActivity(Intent(PICKER_SETTINGS))
                    } catch (_: ActivityNotFoundException) {
                        error = "This device doesn’t expose Photo Picker cloud media settings."
                    } catch (_: SecurityException) {
                        error = "This device doesn’t allow Immich Picker to open Photo Picker settings."
                    }
                }) { Text("Open Photo Picker settings") }
            }
        },
        confirmButton = { TextButton(onClick = close, enabled = !busy) { Text("Close") } },
    )
}

private fun ComponentActivity.shizukuState(): ShizukuState {
    if (!Shizuku.pingBinder()) {
        return try {
            @Suppress("DEPRECATION")
            packageManager.getApplicationInfo(SHIZUKU_PACKAGE, 0)
            ShizukuState.NotRunning
        } catch (_: PackageManager.NameNotFoundException) {
            ShizukuState.NotInstalled
        }
    }
    return try {
        when {
            Shizuku.isPreV11() || Shizuku.getVersion() < 13 -> ShizukuState.Outdated
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ShizukuState.Ready
            Shizuku.shouldShowRequestPermissionRationale() -> ShizukuState.PermissionDenied
            else -> ShizukuState.PermissionNeeded
        }
    } catch (_: RuntimeException) {
        ShizukuState.NotRunning
    }
}

private fun Exception.allowlistMessage(): String =
    (this as? IllegalStateException)?.message ?: "Could not change or read the Photo Picker allowlist through Shizuku."
