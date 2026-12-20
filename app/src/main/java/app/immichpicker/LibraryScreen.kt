package app.immichpicker

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LibraryScreen(
    api: ImmichApi,
    pick: PickRequest?,
    settings: () -> Unit,
    onPick: suspend (List<Asset>) -> Unit,
) {
    val context = LocalContext.current
    val loader = remember(api) {
        ImageLoader.Builder(context).okHttpClient(ImmichApi.http).build()
    }
    DisposableEffect(loader) { onDispose { loader.shutdown() } }
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var album by remember { mutableStateOf<Album?>(null) }
    var queryText by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    val selection = remember { mutableStateMapOf<String, Asset>() }
    var preview by remember { mutableStateOf<Asset?>(null) }
    var sending by remember { mutableStateOf(false) }
    var sendError by remember { mutableStateOf<String?>(null) }

    fun send(assets: List<Asset>) {
        sending = true
        sendError = null
        scope.launch {
            try {
                onPick(assets)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sendError = e.userMessage()
            } finally {
                sending = false
            }
        }
    }

    BackHandler(album != null || sending) { if (!sending) album = null }
    Column(Modifier.safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (pick == null) "Immich library" else "Choose from Immich",
                Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(settings, enabled = !sending) { Text("Connection") }
        }
        val tabs = listOf("Recent", "Albums", "Search")
        Row(Modifier.fillMaxWidth()) {
            tabs.forEachIndexed { index, label ->
                Tab(selected = tab == index, onClick = { tab = index; album = null }, enabled = !sending,
                    modifier = Modifier.weight(1f), text = { Text(label) })
            }
        }
        if (tab == 2) {
            val keyboard = LocalSoftwareKeyboardController.current
            fun search() { query = queryText.trim(); keyboard?.hide() }
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(queryText, { queryText = it }, Modifier.weight(1f), label = { Text("Filename") },
                    singleLine = true, enabled = !sending, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { search() }))
                TextButton(onClick = { search() }, enabled = !sending && queryText.isNotBlank()) { Text("Search") }
            }
        }
        sendError?.let { Text(it, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error) }
        if (sending) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Downloading original media…", Modifier.padding(12.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val activeAlbum = album
            when {
                tab == 1 && activeAlbum == null -> Albums(api, loader, !sending) { album = it }
                tab == 2 && query.isBlank() -> Text("Search for a photo or video by filename.", Modifier.padding(16.dp))
                else -> Column {
                    if (activeAlbum != null) TextButton(onClick = { album = null }, enabled = !sending) {
                        Text("‹ Albums / ${activeAlbum.title}")
                    }
                    key(tab, activeAlbum?.id, query) {
                        AssetGrid(api, loader, pick, if (tab == 2) query else "", activeAlbum?.id, selection.keys, !sending) { asset ->
                            when {
                                pick == null -> preview = asset
                                !pick.multiple -> send(listOf(asset))
                                selection.containsKey(asset.id) -> selection.remove(asset.id)
                                else -> selection[asset.id] = asset
                            }
                        }
                    }
                }
            }
        }
        if (pick?.multiple == true) Button(
            onClick = { send(selection.values.toList()) }, enabled = selection.isNotEmpty() && !sending,
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        ) { Text("Use ${selection.size} selected") }
    }
    preview?.let { asset ->
        AlertDialog(onDismissRequest = { preview = null }, title = { Text(asset.name) }, text = {
            RemoteImage(api, loader, asset.id, asset.name, Modifier.fillMaxWidth().aspectRatio(1f),
                contentScale = ContentScale.Fit, preview = true)
        }, confirmButton = { TextButton(onClick = { preview = null }) { Text("Close") } })
    }
}

@Composable
private fun Albums(api: ImmichApi, loader: ImageLoader, enabled: Boolean, open: (Album) -> Unit) {
    var albums by remember { mutableStateOf<List<Album>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        error = null
        try {
            albums = withContext(Dispatchers.IO) { api.albums() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage()
        }
    }
    val current = albums
    when {
        error != null -> Retry(error.orEmpty()) { attempt++ }
        current == null -> CircularProgressIndicator(Modifier.padding(16.dp))
        current.isEmpty() -> Text("No albums", Modifier.padding(16.dp))
        else -> LazyColumn {
            items(current, key = { it.id }) { album ->
                ListItem(headlineContent = { Text(album.title) }, supportingContent = { Text("${album.count} items") },
                    leadingContent = {
                        album.cover?.let { RemoteImage(api, loader, it, null, Modifier.size(56.dp)) }
                    },
                    modifier = Modifier.clickable(enabled = enabled) { open(album) })
            }
        }
    }
}

@Composable
private fun AssetGrid(
    api: ImmichApi, loader: ImageLoader, pick: PickRequest?, query: String, albumId: String?,
    selection: Set<String>, enabled: Boolean, open: (Asset) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf(emptyList<Asset>()) }
    var next by remember { mutableStateOf<String?>(null) }
    var ready by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        loading = true
        error = null
        try {
            val page = withContext(Dispatchers.IO) { api.assets(pick?.type, query, albumId, next) }
            val filtered = page.items.filter { it.type in setOf("IMAGE", "VIDEO") &&
                matchesMime(it.mimeType(), pick?.mime) }
            items = (items + filtered).distinctBy { it.id }
            next = page.next
            ready = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage()
        } finally {
            loading = false
        }
    }

    LaunchedEffect(Unit) { load() }
    Column {
        if (items.isNotEmpty()) {
            LazyVerticalGrid(GridCells.Adaptive(108.dp), Modifier.weight(1f),
                contentPadding = PaddingValues(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                items(items, key = { it.id }) { asset ->
                    Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(enabled = enabled, onClickLabel = asset.name) { open(asset) }) {
                        RemoteImage(api, loader, asset.id, asset.name, Modifier.fillMaxSize())
                        if (asset.type == "VIDEO" || asset.id in selection) {
                            Surface(Modifier.align(Alignment.TopEnd).padding(4.dp), shape = MaterialTheme.shapes.small) {
                                Text(if (asset.id in selection) "Selected" else "Video", Modifier.padding(4.dp),
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Surface(Modifier.align(Alignment.BottomStart).fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)) {
                            Text(asset.name, Modifier.padding(4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        } else if (ready && next == null && error == null) {
            Text("No media found", Modifier.padding(16.dp))
        }
        when {
            loading -> CircularProgressIndicator(Modifier.padding(16.dp))
            error != null -> Retry(error.orEmpty()) { scope.launch { load() } }
            next != null -> TextButton(onClick = { scope.launch { load() } }, enabled = enabled) { Text("Load more") }
        }
    }
}

@Composable
private fun Retry(error: String, retry: () -> Unit) {
    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(error, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
        TextButton(retry) { Text("Retry") }
    }
}

@Composable
private fun RemoteImage(
    api: ImmichApi, loader: ImageLoader, id: String, description: String?, modifier: Modifier,
    contentScale: ContentScale = ContentScale.Crop, preview: Boolean = false,
) {
    val context = LocalContext.current
    val model = remember(api, id, preview) {
        val request = api.thumbnailRequest(id, preview)
        ImageRequest.Builder(context).data(request.url.toString()).headers(request.headers)
            .diskCachePolicy(CachePolicy.DISABLED).build()
    }
    AsyncImage(model, description, loader, modifier, contentScale = contentScale)
}
