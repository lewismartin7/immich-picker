package app.immichpicker

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

data class Asset(
    val id: String, val name: String, val type: String, val taken: Long, val width: Int, val height: Int,
    val sizeBytes: Long? = null, val durationMillis: Long? = null, val updatedAt: String? = null,
)
data class Album(val id: String, val title: String, val count: Int, val cover: String?)
data class AssetPage(val items: List<Asset>, val next: String?)

class ImmichApi(server: String, private val apiKey: String, transport: OkHttpClient = http) {
    init {
        require(apiKey.isNotBlank() && apiKey.all { it in '!'..'~' }) { "Enter a valid Immich API key." }
    }

    private val base = requireNotNull(server.trim().toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    }) { "Enter an HTTPS server URL without a query or credentials." }
    private val client = if (transport === http) http else withSafeRedirects(transport)

    fun validate() {
        get("users", "me").use { response -> checkResponse(response) }
    }

    fun assets(
        type: String? = null, query: String = "", albumId: String? = null, next: String? = null,
        includeMetadata: Boolean = false,
    ): AssetPage {
        val body = JSONObject().put("size", 100).put("order", "desc")
        if (type != null) body.put("type", type)
        if (albumId != null) body.put("albumIds", JSONArray().put(albumId))
        else body.put("visibility", "timeline")
        if (query.isNotBlank()) body.put("originalFileName", query.trim())
        if (includeMetadata) body.put("withExif", true)
        if (next?.startsWith("cursor:") == true) body.put("cursor", next.removePrefix("cursor:"))
        else body.put("page", next?.toIntOrNull() ?: 1)
        val request = request(url("search", "metadata")).post(body.toString().toRequestBody(JSON)).build()
        val result = JSONObject(json(client.newCall(request).execute())).getJSONObject("assets")
        val items = result.getJSONArray("items").objects { obj ->
            Asset(
                obj.getString("id"), obj.getString("originalFileName"), obj.getString("type"),
                runCatching { Instant.parse(obj.getString("fileCreatedAt")).toEpochMilli() }.getOrDefault(0),
                obj.optInt("width"), obj.optInt("height"),
                obj.optJSONObject("exifInfo")?.optLong("fileSizeInByte")?.takeIf { it > 0 },
                obj.text("duration")?.split(':')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 3 }
                    ?.fold(0.0) { seconds, part -> seconds * 60 + part }?.let { (it * 1000).toLong() },
                obj.text("updatedAt"),
            )
        }
        return AssetPage(items, result.text("nextCursor")?.let { "cursor:$it" } ?: result.text("nextPage"))
    }

    fun albums(): List<Album> = JSONArray(json(get("albums"))).objects {
        Album(it.getString("id"), it.getString("albumName"), it.getInt("assetCount"), it.text("albumThumbnailAssetId"))
    }

    fun thumbnailRequest(id: String, preview: Boolean = false): Request =
        request(url("assets", id, "thumbnail").newBuilder()
            .addQueryParameter("size", if (preview) "preview" else "thumbnail").build()).build()

    fun download(id: String, destination: File, thumbnail: Boolean = false, onCancel: ((() -> Unit) -> Unit)? = null): String {
        val request = if (thumbnail) thumbnailRequest(id) else request(url("assets", id, "original")).build()
        val call = client.newCall(request)
        onCancel?.invoke { call.cancel() }
        return call.execute().use { response ->
            checkResponse(response)
            val body = response.body ?: throw IOException("Immich returned no media.")
            body.byteStream().use { input -> destination.outputStream().use { input.copyTo(it) } }
            body.contentType()?.let { "${it.type}/${it.subtype}" } ?: "application/octet-stream"
        }
    }

    private fun url(vararg parts: String): HttpUrl = base.newBuilder().apply {
        if (base.pathSegments.last().isEmpty()) removePathSegment(base.pathSize - 1)
        if (base.pathSegments.lastOrNull { it.isNotEmpty() } != "api") addPathSegment("api")
        parts.forEach { addPathSegment(it) }
    }.build()

    private fun request(url: HttpUrl) = Request.Builder().url(url).header("x-api-key", apiKey)

    private fun get(vararg parts: String) = client.newCall(request(url(*parts)).build()).execute()

    private fun json(response: Response): String = response.use {
        checkResponse(it)
        it.body?.string() ?: throw IOException("Immich returned no data.")
    }

    private fun checkResponse(response: Response) {
        if (!response.isSuccessful) throw IOException(
            when (response.code) {
                401, 403 -> "Immich rejected the API key or it lacks the required permissions."
                in 300..399 -> "Immich redirected the request. Use its final HTTPS URL."
                else -> "Immich returned HTTP ${response.code}."
            }
        )
    }

    private fun JSONObject.text(key: String) = if (isNull(key)) null else getString(key).takeIf { it.isNotBlank() }

    private inline fun <T> JSONArray.objects(transform: (JSONObject) -> T) =
        List(length()) { transform(getJSONObject(it)) }

    companion object {
        private val JSON = "application/json".toMediaType()
        val http: OkHttpClient = withSafeRedirects(OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build())

        private fun withSafeRedirects(transport: OkHttpClient): OkHttpClient = transport.newBuilder()
            .followRedirects(false).followSslRedirects(false).addInterceptor(Interceptor { chain ->
                val original = chain.request()
                var response = chain.proceed(original)
                repeat(4) {
                    val current = response.request.url
                    val target = response.header("Location")?.let { current.resolve(it) }
                    if (original.method != "GET" || !current.encodedPath.contains("/assets/") ||
                        !response.isRedirect || target == null || !target.isHttps ||
                        original.url.host != target.host || original.url.port != target.port ||
                        target.username.isNotEmpty() || target.password.isNotEmpty() ||
                        !target.encodedPath.startsWith(original.url.encodedPath.substringBeforeLast('/') + "/")
                    ) return@Interceptor response
                    response.close()
                    response = chain.proceed(original.newBuilder().url(target).build())
                }
                response
            }).build()
    }
}
