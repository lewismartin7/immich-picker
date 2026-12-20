package app.immichpicker

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.graphics.Point
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.CloudMediaProvider
import android.provider.CloudMediaProviderContract.*
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest

@SuppressLint("NewApi")
class ImmichCloudProvider : CloudMediaProvider() {
    private data class Collection(val id: String, val connectionId: String?, val items: List<Asset>, val loadedAt: Long)

    private var latest: Collection? = null
    private val store by lazy { ConnectionStore(requireNotNull(context)) }

    override fun onCreate() = true

    override fun onGetMediaCollectionInfo(extras: Bundle): Bundle {
        val snapshot = collection(refresh = true)
        val ctx = requireNotNull(context)
        return Bundle().apply {
            putString(MediaCollectionInfo.MEDIA_COLLECTION_ID, snapshot.id)
            putLong(MediaCollectionInfo.LAST_MEDIA_SYNC_GENERATION, GENERATION)
            putString(MediaCollectionInfo.ACCOUNT_NAME, if (snapshot.connectionId == null) "Not connected" else "Immich")
            putParcelable(MediaCollectionInfo.ACCOUNT_CONFIGURATION_INTENT, Intent(ctx, MainActivity::class.java))
        }
    }

    override fun onQueryMedia(extras: Bundle): MatrixCursor {
        val snapshot = collection()
        val album = extras.getString(EXTRA_ALBUM_ID)
        val assets = when {
            extras.containsKey(EXTRA_SYNC_GENERATION) && extras.getLong(EXTRA_SYNC_GENERATION) >= GENERATION -> emptyList()
            album == null -> snapshot.items
            else -> store.load()?.takeIf { it.id == snapshot.connectionId }?.api()?.let { allMedia(it, album) }.orEmpty()
        }
        return page(MEDIA_COLUMNS, extras, snapshot, assets, "${snapshot.id}:${album.orEmpty()}",
            listOf(EXTRA_SYNC_GENERATION, EXTRA_ALBUM_ID)) { asset ->
            val mime = asset.mimeType()
            addRow(arrayOf(asset.id, null, mime, when (mime) {
                "image/gif" -> MediaColumns.STANDARD_MIME_TYPE_EXTENSION_GIF
                else -> MediaColumns.STANDARD_MIME_TYPE_EXTENSION_NONE
            }, asset.taken, GENERATION, asset.sizeBytes ?: 0L, asset.durationMillis ?: 0L, asset.width,
                asset.height, 0, 0))
        }
    }

    override fun onQueryDeletedMedia(extras: Bundle): MatrixCursor =
        MatrixCursor(arrayOf(MediaColumns.ID)).apply {
            setExtras(metadata(extras, collection().id, listOf(EXTRA_SYNC_GENERATION)))
        }

    override fun onQueryAlbums(extras: Bundle): MatrixCursor {
        val snapshot = collection()
        val api = store.load()?.takeIf { it.id == snapshot.connectionId }?.api()
        val dates = snapshot.items.associate { it.id to it.taken }
        val albums = api?.albums().orEmpty().sortedByDescending { dates[it.cover] }
        return page(ALBUM_COLUMNS, extras, snapshot, albums, "${snapshot.id}:albums", emptyList()) { album ->
            addRow(arrayOf(album.id, dates[album.cover] ?: 0L, album.title, album.cover, album.count))
        }
    }

    override fun onOpenMedia(mediaId: String, extras: Bundle?, signal: CancellationSignal?): ParcelFileDescriptor =
        open(mediaId, false, signal)

    override fun onOpenPreview(mediaId: String, size: Point, extras: Bundle?, signal: CancellationSignal?): AssetFileDescriptor {
        return AssetFileDescriptor(open(mediaId, extras?.getBoolean(EXTRA_PREVIEW_THUMBNAIL) == true, signal),
            0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    private fun open(id: String, thumbnail: Boolean, signal: CancellationSignal?): ParcelFileDescriptor {
        signal?.throwIfCanceled()
        val api = store.load()?.api() ?: throw FileNotFoundException("Immich is not connected.")
        val file = File.createTempFile("cloud-", ".media", requireNotNull(context).cacheDir)
        return try {
            api.download(id, file, thumbnail) { cancel -> signal?.setOnCancelListener { cancel() } }
            signal?.throwIfCanceled()
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (e: IOException) {
            signal?.throwIfCanceled()
            throw FileNotFoundException("Immich could not provide this media.").also { it.initCause(e) }
        } finally {
            signal?.setOnCancelListener(null)
            file.delete()
        }
    }

    @Synchronized
    private fun collection(refresh: Boolean = false): Collection {
        val connection = store.load()
        val now = SystemClock.elapsedRealtime()
        latest?.takeIf { it.connectionId == connection?.id && (!refresh || now - it.loadedAt < 60_000) }?.let { return it }
        val assets = connection?.api()?.let { allMedia(it) }.orEmpty()
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(connection?.id.orEmpty().encodeToByteArray())
        assets.sortedBy { it.id }.forEach { digest.update("${it.id}:${it.updatedAt.orEmpty()}\n".encodeToByteArray()) }
        return Collection(android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP),
            connection?.id, assets, now).also { latest = it }
    }

    private fun allMedia(api: ImmichApi, album: String? = null): List<Asset> {
        val assets = linkedMapOf<String, Asset>()
        val seen = mutableSetOf<String>()
        var next: String? = null
        do {
            val page = api.assets(albumId = album, next = next, includeMetadata = true)
            page.items.filter { it.type == "IMAGE" || it.type == "VIDEO" }.forEach { assets[it.id] = it }
            next = page.next
            if (next != null && !seen.add(next)) throw IOException("Immich returned a repeated page token.")
        } while (next != null)
        return assets.values.sortedByDescending { it.taken }
    }

    private fun <T> page(
        columns: Array<String>, extras: Bundle, snapshot: Collection, items: List<T>, key: String,
        filters: List<String>, row: MatrixCursor.(T) -> Unit,
    ): MatrixCursor {
        val token = extras.getString(EXTRA_PAGE_TOKEN)
        val offset = if (token == null) 0 else token.takeIf { it.startsWith("$key:") }
            ?.substringAfterLast(':')?.toIntOrNull()?.takeIf { it in 0..items.size }
            ?: throw IllegalArgumentException("Invalid media page token.")
        val size = extras.getInt(EXTRA_PAGE_SIZE, 200).coerceIn(1, 500)
        val end = (offset + size).coerceAtMost(items.size)
        return MatrixCursor(columns, end - offset).apply {
            items.subList(offset, end).forEach { row(it) }
            setExtras(metadata(extras, snapshot.id, filters + listOf(EXTRA_PAGE_TOKEN, EXTRA_PAGE_SIZE)).apply {
                if (end < items.size) putString(EXTRA_PAGE_TOKEN, "$key:$end")
            })
        }
    }

    private fun metadata(extras: Bundle, id: String, filters: List<String>) = Bundle().apply {
        putString(EXTRA_MEDIA_COLLECTION_ID, id)
        putStringArray(ContentResolver.EXTRA_HONORED_ARGS, filters.filter { extras.containsKey(it) }.toTypedArray())
    }

    private companion object {
        const val GENERATION = 1L
        val MEDIA_COLUMNS = arrayOf(MediaColumns.ID, MediaColumns.MEDIA_STORE_URI, MediaColumns.MIME_TYPE,
            MediaColumns.STANDARD_MIME_TYPE_EXTENSION, MediaColumns.DATE_TAKEN_MILLIS, MediaColumns.SYNC_GENERATION,
            MediaColumns.SIZE_BYTES, MediaColumns.DURATION_MILLIS, MediaColumns.WIDTH, MediaColumns.HEIGHT,
            MediaColumns.ORIENTATION, MediaColumns.IS_FAVORITE)
        val ALBUM_COLUMNS = arrayOf(AlbumColumns.ID, AlbumColumns.DATE_TAKEN_MILLIS, AlbumColumns.DISPLAY_NAME,
            AlbumColumns.MEDIA_COVER_ID, AlbumColumns.MEDIA_COUNT)
    }
}
