package app.constellarr.tv.player

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class LocalStreamProxyTest {
    private lateinit var server: MockWebServer
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `proxies stream and range requests with ApiKey kept strictly upstream`() {
        val observedPaths = mutableListOf<String>()
        val observedRanges = mutableListOf<String?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                observedPaths.add(request.path.orEmpty())
                observedRanges.add(request.getHeader("Range"))
                return if (request.getHeader("Range") == "bytes=4-7") {
                    MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Type", "video/x-matroska")
                        .setHeader("Accept-Ranges", "bytes")
                        .setHeader("Content-Range", "bytes 4-7/12")
                        .setBody("4567")
                } else {
                    MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "video/x-matroska")
                        .setHeader("Accept-Ranges", "bytes")
                        .setBody("0123456789ab")
                }
            }
        }

        val proxy = LocalStreamProxy()
        try {
            val upstream = server.url("/Videos/item1/stream?static=true&ApiKey=jf_secret_123").toString()
            val localUrl = proxy.register(upstream)

            assertTrue(localUrl.startsWith("http://127.0.0.1:${proxy.port}/"))
            assertFalse("Local URL must not expose Jellyfin ApiKey", localUrl.contains("jf_secret_123"))

            client.newCall(Request.Builder().url(localUrl).header("Range", "bytes=4-7").build()).execute().use { res ->
                assertEquals(206, res.code)
                assertEquals("bytes 4-7/12", res.header("Content-Range"))
                assertEquals("4567", res.body.string())
            }

            assertEquals(1, observedPaths.size)
            assertEquals(4L, proxy.receivedBytes)
            assertTrue(observedPaths[0].contains("ApiKey=jf_secret_123"))
            assertEquals("bytes=4-7", observedRanges[0])
        } finally {
            proxy.close()
        }
    }

    @Test
    fun `blocks upstream redirects on media and subtitle requests without forwarding ApiKey`() {
        val redirectServer = MockWebServer()
        redirectServer.start()
        val redirectTargetUrl = redirectServer.url("/stolen").toString()
        val blockedCount = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "$redirectTargetUrl?ApiKey=jf_secret_123")
            }
        }

        val proxy = LocalStreamProxy(onRedirectBlocked = { blockedCount.incrementAndGet() })
        try {
            val mediaLocal = proxy.register(server.url("/Videos/item1/stream?static=true&ApiKey=jf_secret_123").toString())
            val subLocal = proxy.register(server.url("/Videos/item1/src1/Subtitles/2/Stream.srt?ApiKey=jf_secret_123").toString())

            client.newCall(Request.Builder().url(mediaLocal).build()).execute().use { res ->
                assertEquals(502, res.code)
                assertEquals(null, res.header("Location"))
            }
            client.newCall(Request.Builder().url(subLocal).build()).execute().use { res ->
                assertEquals(502, res.code)
                assertEquals(null, res.header("Location"))
            }

            assertEquals(2, blockedCount.get())
            assertEquals(0L, proxy.receivedBytes)
            assertEquals("Redirect target must never be contacted", 0, redirectServer.requestCount)
        } finally {
            proxy.close()
            redirectServer.shutdown()
        }
    }

    @Test
    fun `rejects requests without the per-session secret`() {
        val proxy = LocalStreamProxy()
        try {
            proxy.register(server.url("/Videos/item1/stream?ApiKey=jf_secret").toString())
            val unauthorizedUrl = "http://127.0.0.1:${proxy.port}/wrongsecret/Videos/item1/stream"
            client.newCall(Request.Builder().url(unauthorizedUrl).build()).execute().use { res ->
                assertEquals(403, res.code)
            }
            assertEquals(0, server.requestCount)
        } finally {
            proxy.close()
        }
    }

    @Test
    fun `rewrites root-relative HLS playlist paths under the session secret`() {
        val playlist = """
            #EXTM3U
            #EXT-X-MAP:URI="/Videos/item1/init.mp4"
            /Videos/item1/hls1/main/0.ts?PlaySessionId=abc
            hls1/main/1.ts?PlaySessionId=abc
        """.trimIndent()

        val rewritten = LocalStreamProxy.rewriteHlsPlaylist(playlist, "deadbeef")
        assertTrue(rewritten.contains("""URI="/deadbeef/Videos/item1/init.mp4""""))
        assertTrue(rewritten.contains("/deadbeef/Videos/item1/hls1/main/0.ts?PlaySessionId=abc"))
        assertTrue(rewritten.contains("hls1/main/1.ts?PlaySessionId=abc"))
    }
}
