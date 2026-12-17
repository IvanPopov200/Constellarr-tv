package app.constellarr.tv.core.api

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ApiClientTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun baseUrl(): String = server.url("").toString().trimEnd('/')

    @Test
    fun `sends bearer token decodes JSON and coerces Go null slices`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""[{"id":"m1","metadata":{"title":"Dune","genres":null,"cast":null},"files":null,"tags":null}]"""),
        )
        val client = ApiClient(serverUrl = baseUrl(), token = "ctlr_secret")
        val movies = MoviesApi.listMovies(client)

        val recorded = server.takeRequest()
        assertEquals("/api/v1/movies", recorded.path)
        assertEquals("Bearer ctlr_secret", recorded.getHeader("Authorization"))
        assertEquals(1, movies.size)
        assertEquals("Dune", movies[0].metadata.title)
        assertTrue(movies[0].metadata.genres.isEmpty())
        assertTrue(movies[0].files.isEmpty())
    }

    @Test
    fun `sends empty JSON object for POST without body`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        val client = ApiClient(serverUrl = baseUrl(), token = "ctlr_secret")
        MoviesApi.searchReleases(client, "m1")

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/api/v1/movies/m1/search", recorded.path)
        assertEquals("{}", recorded.body.readUtf8())
        assertTrue(recorded.getHeader("Content-Type").orEmpty().startsWith("application/json"))
    }

    @Test
    fun `season requests and manual adds never supply library settings`() = runTest {
        val client = ApiClient(serverUrl = baseUrl())
        val show = ExploreCard(mediaType = "tv", tmdbId = 7)
        for (manual in listOf(false, true)) {
            server.enqueue(MockResponse().setBody("{}"))
            DiscoveryApi.acquire(client, show, manual, listOf(3, 1))
            val request = server.takeRequest()
            assertEquals("/api/v1/explore", request.path)
            val expected = if (manual) """{"mediaType":"tv","tmdbId":7,"action":"add","search":"manual"}"""
                else """{"mediaType":"tv","tmdbId":7,"action":"request","seasons":[1,3]}"""
            assertEquals(ApiJson.parseToJsonElement(expected), ApiJson.parseToJsonElement(request.body.readUtf8()))
        }
    }

    @Test
    fun `approval stops if a request expanded while the confirmation was open`() = runTest {
        server.enqueue(MockResponse().setBody("""{"request":{"id":"r","seasons":[1,2]}}"""))
        val client = ApiClient(serverUrl = baseUrl())
        try {
            RequestsApi.approveRequest(client, MediaRequest(id = "r", seasons = listOf(1)), manual = true)
            fail("Should ask for confirmation again")
        } catch (error: ApiError) {
            assertEquals(409, error.status)
        }
        assertEquals(1, server.requestCount)
        assertEquals("GET", server.takeRequest().method)
    }

    @Test
    fun `resuming manual approval does not require permission to change library settings`() = runTest {
        val request = MediaRequest(id = "r", status = "approving", delivery = DeliveryState(approval = ApprovalState(manual = true)))
        server.enqueue(MockResponse().setBody("""{"request":{"id":"r","status":"approving","delivery":{"approval":{"manual":true}}}}"""))
        server.enqueue(MockResponse().setBody("""{"id":"r","status":"approved"}"""))
        RequestsApi.approveRequest(ApiClient(serverUrl = baseUrl()), request, manual = true)
        assertEquals("/api/v1/requests/r", server.takeRequest().path)
        assertEquals("{}", server.takeRequest().body.readUtf8())
    }

    @Test
    fun `manual approval and episode grab preserve selection without changing monitoring`() = runTest {
        val client = ApiClient(serverUrl = baseUrl())
        server.enqueue(MockResponse().setBody("""{"request":{"id":"r","seasons":[2]}}"""))
        server.enqueue(MockResponse().setBody("""{"id":"r","libraryId":"s"}"""))
        server.enqueue(MockResponse().setBody("{}"))
        val approved = RequestsApi.approveRequest(client, MediaRequest(id = "r", seasons = listOf(2)), manual = true)
        TvApi.grabRelease(client, approved.libraryId, TvTarget(2, 4), Release(id = "chosen", overridable = true))
        assertEquals("/api/v1/requests/r", server.takeRequest().path)
        assertEquals("""{"search":"manual"}""", server.takeRequest().body.readUtf8())
        val grab = server.takeRequest()
        assertEquals("/api/v1/tv/s/grab", grab.path)
        assertEquals(
            ApiJson.parseToJsonElement("""{"season":2,"episode":4,"releaseId":"chosen","override":true}"""),
            ApiJson.parseToJsonElement(grab.body.readUtf8()),
        )
    }

    @Test
    fun `refuses redirects without following and suggests canonical base URL when same api path moved`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(307)
                .setHeader("Location", "/constellarr/api/v1/movies"),
        )
        val client = ApiClient(
            serverUrl = baseUrl(),
            token = "ctlr_secret",
            // Intentionally pass a client with redirects enabled to verify ApiClient disables them.
            httpClient = OkHttpClient.Builder().followRedirects(true).followSslRedirects(true).build(),
        )
        try {
            client.get<List<Movie>>("/movies")
            fail("Expected redirect ApiError")
        } catch (error: ApiError) {
            assertEquals(ApiErrorKind.Redirected, error.kind)
            assertEquals(307, error.status)
            assertTrue(error.message.contains("forwards to ${baseUrl()}/constellarr, which"))
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `detectRedirect omits destination suggestion when same base or non-api destination`() {
        val base = "https://nas.example.com/Media%20Archive"
        val req = "$base/api/v1/auth/status"

        val cases = listOf(
            "/Media%20Archive/api/v1/auth/status/",
            "HTTPS://NAS.example.com:443/Media%20Archive/api/v1/auth/status",
            "https://sso.example.com/login?next=/Media%20Archive/api/v1/auth/status",
            "/a%2Fb/api/v1/auth/status",
            "https://user:pw@nas.example.com/other/api/v1/auth/status",
            null,
        )
        for (location in cases) {
            val err = detectRedirect(req, 302, location)!!
            assertEquals(ApiErrorKind.Redirected, err.kind)
            assertFalse("Unexpected suggestion for $location: ${err.message}", err.message.contains("forwards to"))
        }

        val canonicalized = detectRedirect(
            "http://nas:8080/media/api/v1/auth/status",
            308,
            "/media%3barchive/api/v1/auth/status",
        )!!
        assertTrue(canonicalized.message.contains("forwards to http://nas:8080/media%3Barchive, which"))
    }

    @Test
    fun `maps HTTP status codes to ApiErrorKind and triggers onAuthFailure on 401 and 403`() = runTest {
        val authFailures = mutableListOf<Int>()
        val client = ApiClient(
            serverUrl = baseUrl(),
            token = "ctlr_secret",
            onAuthFailure = { authFailures.add(it) },
        )

        val cases = listOf(
            401 to ApiErrorKind.Unauthorized,
            403 to ApiErrorKind.Forbidden,
            404 to ApiErrorKind.NotFound,
            429 to ApiErrorKind.RateLimited,
            400 to ApiErrorKind.Invalid,
            502 to ApiErrorKind.Server,
        )
        for ((status, expectedKind) in cases) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(status)
                    .setBody("""{"error":"the reason","code":"permission_denied","permission":"library.write"}"""),
            )
            try {
                client.get<List<Movie>>("/movies")
                fail("Expected ApiError for $status")
            } catch (error: ApiError) {
                assertEquals(expectedKind, error.kind)
                assertEquals(status, error.status)
                assertEquals("the reason", error.message)
                assertEquals("permission_denied", error.errorCode)
                assertEquals("library.write", error.missingPermission)
            }
        }
        assertEquals(listOf(401, 403), authFailures)
    }

    @Test
    fun `parses X-Indexer-Failures header preserving plus signs`() = runTest {
        val encoded = "%5B%7B%22indexer%22%3A%22NZB%2BGeek%22%2C%22error%22%3A%22timed%20out%22%2C%22until%22%3A%222026-12-08T21%3A00%3A00Z%22%7D%5D"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("X-Indexer-Failures", encoded)
                .setBody("[]"),
        )
        val client = ApiClient(serverUrl = baseUrl(), token = "ctlr_secret")
        val results = MoviesApi.searchReleases(client, "m1")

        assertTrue(results.releases.isEmpty())
        assertEquals(1, results.failures.size)
        assertEquals("NZB+Geek", results.failures[0].indexer)
        assertEquals("timed out", results.failures[0].error)
        assertEquals("2026-12-08T21:00:00Z", results.failures[0].until)
    }

    @Test
    fun `authorized returns api url and bearer header and network errors never leak token`() = runTest {
        val client = ApiClient(
            serverUrl = "http://127.0.0.1:1",
            token = "ctlr_super_secret",
            httpClient = OkHttpClient.Builder()
                .connectTimeout(200, TimeUnit.MILLISECONDS)
                .readTimeout(200, TimeUnit.MILLISECONDS)
                .build(),
        )
        val endpoint = client.authorized("/posters/m1")
        assertEquals("http://127.0.0.1:1/api/v1/posters/m1", endpoint.uri)
        assertEquals("Bearer ctlr_super_secret", endpoint.headers["Authorization"])

        try {
            client.get<AuthUser>("/auth/me")
            fail("Expected network ApiError")
        } catch (error: ApiError) {
            assertEquals(ApiErrorKind.Network, error.kind)
            assertFalse(error.message.contains("ctlr_super_secret"))
        }
    }

    @Test
    fun `decodes schema mismatch errors lazily with bodyJson attached`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"unexpected":"shape"}"""),
        )
        val client = ApiClient(serverUrl = baseUrl(), token = "ctlr_secret")
        try {
            client.get<List<Movie>>("/movies")
            fail("Expected Server ApiError")
        } catch (error: ApiError) {
            assertEquals(ApiErrorKind.Server, error.kind)
            assertEquals(200, error.status)
            assertTrue(error.bodyJson != null)
        }
    }
}
