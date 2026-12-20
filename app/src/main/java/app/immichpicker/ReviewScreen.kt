package app.immichpicker

import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.SubcomposeAsyncImage

@Composable
internal fun ReviewScreen(uris: List<Uri>, intentMime: String?, openLibrary: () -> Unit) {
    Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Camera review", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(openLibrary) { Text("Immich library") }
        }
        if (uris.isEmpty()) {
            Text("The sending app didn’t provide a photo or video.", Modifier.padding(24.dp))
        } else {
            val pager = rememberPagerState { uris.size }
            HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth()) { index ->
                val uri = uris[index]
                val context = LocalContext.current
                val type = remember(uri) { runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: intentMime }
                if (type?.startsWith("video/") == true) {
                    ReviewVideo(uri, pager.currentPage == index)
                } else {
                    SubcomposeAsyncImage(uri, "Photo ${index + 1}", Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit, error = {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Could not open this photo.")
                            }
                        })
                }
            }
            if (uris.size > 1) Text("${pager.currentPage + 1} of ${uris.size}", Modifier.padding(12.dp))
        }
    }
}

@Composable
private fun ReviewVideo(uri: Uri, active: Boolean) {
    var error by remember(uri) { mutableStateOf(false) }
    if (error) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("Could not open this video.")
    } else key(uri) {
        AndroidView(factory = { context ->
            VideoView(context).apply {
                setMediaController(MediaController(context).also { it.setAnchorView(this) })
                setOnErrorListener { _, _, _ -> error = true; true }
                setVideoURI(uri)
                setOnPreparedListener { seekTo(1) }
            }
        }, modifier = Modifier.fillMaxSize(), onReset = null, onRelease = { it.stopPlayback() },
            update = { if (!active && it.isPlaying) it.pause() })
    }
}
