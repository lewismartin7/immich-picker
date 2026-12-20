package app.immichpicker

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException

class ImmichApiTest {
    private val server = MockWebServer()
    private lateinit var transport: OkHttpClient

    @Before
    fun start() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        server.useHttps(serverTls.sslSocketFactory(), false)
        server.start()
        transport = OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build()
    }

    @After
    fun stop() = server.shutdown()

    private fun api(path: String = "/") = ImmichApi(server.url(path).toString(), "test-key", transport)

    @Test
    fun validatesUsingAuthenticatedEndpointAndPreservesBasePath() {
        server.enqueue(MockResponse().setBody("{}"))
        api("/photos/api/").validate()
        val request = server.takeRequest()
        assertEquals("/photos/api/users/me", request.path)
        assertEquals("test-key", request.getHeader("x-api-key"))
    }

    @Test
    fun rejectsPlainHttpAndReportingAuthErrorsDoesNotIncludeResponseBody() {
        assertThrows(IllegalArgumentException::class.java) { ImmichApi("http://localhost", "test-key") }
        server.enqueue(MockResponse().setResponseCode(401).setBody("private response body"))
        val error = assertThrows(IOException::class.java) { api().validate() }
        assertTrue(error.message.orEmpty().contains("API key"))
        assertFalse(error.message.orEmpty().contains("private response body"))
    }

    @Test
    fun doesNotForwardApiKeyOnRedirects() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/elsewhere"))
        server.enqueue(MockResponse().setBody("{}"))
        assertThrows(IOException::class.java) { api().validate() }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun followsThumbnailRedirectOnlyWithinTheSameAssetAndOrigin() {
        val file = File.createTempFile("preview", ".jpg")
        try {
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "original"))
            server.enqueue(MockResponse().setHeader("Content-Type", "image/jpeg").setBody("asset bytes"))
            assertEquals("image/jpeg", api().download("image", file, thumbnail = true))
            assertEquals("/api/assets/image/thumbnail?size=thumbnail", server.takeRequest().path)
            val original = server.takeRequest()
            assertEquals("/api/assets/image/original", original.path)
            assertEquals("test-key", original.getHeader("x-api-key"))

            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://other.example/api/assets/image/original"))
            assertThrows(IOException::class.java) { api().download("image", file, thumbnail = true) }
            assertEquals(3, server.requestCount)
        } finally {
            file.delete()
        }
    }

    @Test
    fun filtersAndPaginatesSearch() {
        server.enqueue(MockResponse().setBody("""
            {"assets":{"items":[{"id":"video-id","originalFileName":"trip.mp4","type":"VIDEO",
            "fileCreatedAt":"2024-05-01T00:00:00Z","width":320,"height":240}],"nextCursor":"more"}}
        """.trimIndent()))
        val page = api().assets(type = "VIDEO", query = "trip", albumId = "holiday", next = "3")
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/search/metadata", request.path)
        val body = JSONObject(request.body.readUtf8())
        assertEquals("VIDEO", body.getString("type"))
        assertEquals("trip", body.getString("originalFileName"))
        assertEquals("holiday", body.getJSONArray("albumIds").getString(0))
        assertEquals(3, body.getInt("page"))
        assertEquals(Asset("video-id", "trip.mp4", "VIDEO", 1714521600000L, 320, 240), page.items.single())
        assertEquals("cursor:more", page.next)

        server.enqueue(MockResponse().setBody("""{"assets":{"items":[],"nextPage":"2"}}"""))
        assertEquals("2", api().assets(next = page.next).next)
        val nextRequest = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("more", nextRequest.getString("cursor"))
        assertEquals("timeline", nextRequest.getString("visibility"))
    }

    @Test
    fun readsAlbumsAndCallsThumbnailAndOriginalEndpoints() {
        server.enqueue(MockResponse().setBody("""
            [{"id":"album","albumName":"Holiday","assetCount":1,"albumThumbnailAssetId":"image"}]
        """.trimIndent()))
        assertEquals(listOf(Album("album", "Holiday", 1, "image")), api().albums())
        assertEquals("/api/albums", server.takeRequest().path)

        val thumbnail = api().thumbnailRequest("image")
        assertEquals("/api/assets/image/thumbnail", thumbnail.url.encodedPath)
        assertEquals("thumbnail", thumbnail.url.queryParameter("size"))
        assertEquals("test-key", thumbnail.header("x-api-key"))

        server.enqueue(MockResponse().setHeader("Content-Type", "image/jpeg").setBody("original bytes"))
        val file = File.createTempFile("original", ".jpg")
        try {
            assertEquals("image/jpeg", api().download("image", file))
            assertEquals("original bytes", file.readText())
            assertEquals("/api/assets/image/original", server.takeRequest().path)
        } finally {
            file.delete()
        }
    }
}
