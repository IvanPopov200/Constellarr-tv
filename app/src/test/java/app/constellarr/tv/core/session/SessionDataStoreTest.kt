package app.constellarr.tv.core.session

import app.constellarr.tv.core.api.ApiClient
import app.constellarr.tv.core.api.AuthUser
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.api.TransferProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SessionDataStoreTest {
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

    private fun adminUser(): AuthUser = AuthUser(
        id = "u1",
        name = "Viewer",
        permissions = listOf(
            Permissions.LIBRARY_READ,
            Permissions.DOWNLOADS_READ,
            Permissions.REQUESTS_READ,
            Permissions.MONITORING_READ,
        ),
    )

    @Test
    fun cachesLibraryAcrossRepeatedEnsuresAndPatchesProgress() = runBlocking {
        val moviesHits = AtomicInteger(0)
        val seriesHits = AtomicInteger(0)
        val downloadsHits = AtomicInteger(0)
        val torrentsHits = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path?.substringBefore('?')) {
                "/api/v1/movies" -> {
                    moviesHits.incrementAndGet()
                    MockResponse().setBody(
                        """[{"id":"m1","metadata":{"title":"Heat","year":1995},"monitored":true,"status":"available","addedAt":"2026-01-05T10:00:00Z"}]""",
                    )
                }

                "/api/v1/tv" -> {
                    seriesHits.incrementAndGet()
                    MockResponse().setBody(
                        """[{"id":"s1","metadata":{"title":"Andor","year":2022},"monitored":true,"downloaded":12,"total":12,"status":"available","addedAt":"2026-01-06T10:00:00Z"}]""",
                    )
                }

                "/api/v1/downloads" -> {
                    downloadsHits.incrementAndGet()
                    if (request.path?.contains("protocol=torrent") == true) {
                        MockResponse().setBody("[]")
                    } else {
                        MockResponse().setBody(
                            """[{"id":"u1","title":"Heat.2160p","status":"downloading","bytesDone":100,"bytesTotal":1000,"bytesPerSecond":50,"createdAt":"2026-02-01T10:00:00Z"}]""",
                        )
                    }
                }

                "/api/v1/torrents" -> {
                    torrentsHits.incrementAndGet()
                    MockResponse().setBody("""{"jobs":[]}""")
                }

                "/api/v1/downloads/policy" -> MockResponse().setBody("""{"config":{"paused":false},"effective":{"paused":false}}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        val events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 16)
        val sseConnected = MutableStateFlow(true)
        val testScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val store = SessionDataStore(
            api = ApiClient(serverUrl = baseUrl(), token = "tok"),
            events = events,
            sseConnected = sseConnected,
            parentScope = testScope,
            initialUser = adminUser(),
            computeDispatcher = Dispatchers.Default,
            progressFlushIntervalMs = 0L,
        )

        try {
            // Repeated ensureLibraryLoaded calls (e.g., Home -> Library -> Search) share one fetch.
            store.ensureLibraryLoaded()
            store.ensureLibraryLoaded()
            val lib = withTimeout(5_000L) { store.library.first { it.loaded } }
            store.ensureLibraryLoaded()

            assertEquals(1, moviesHits.get())
            assertEquals(1, seriesHits.get())
            assertEquals(1, lib.movieCards.size)
            assertEquals(1, lib.seriesCards.size)
            assertEquals(2, lib.recentlyAdded.size)
            assertEquals("tv:s1", lib.recentlyAdded.first().key)

            store.ensureDownloadsLoaded(includeExtras = false)
            val dl = withTimeout(5_000L) { store.downloads.first { it.loaded } }
            assertEquals(1, dl.activeDownloadCount)
            assertEquals(1, dl.queue.active.size)
            assertEquals(1, torrentsHits.get())

            // Live SSE progress patches the active transfer in place without refetching.
            events.emit(
                ServerEvent.Progress(
                    TransferProgress(
                        topic = "downloads",
                        id = "u1",
                        state = "downloading",
                        percent = 80.0,
                        bytesPerSecond = 400L,
                    ),
                ),
            )
            val patched = withTimeout(5_000L) {
                store.downloads.first { it.usenetJobs.firstOrNull()?.bytesDone == 800L }
            }
            assertEquals(400L, patched.totalSpeed)
            assertEquals(80f, patched.queue.active.first().percent)
            assertEquals(1, torrentsHits.get())

            // TopicChanged("movies") refreshes movies only.
            events.emit(ServerEvent.TopicChanged("movies"))
            withTimeout(5_000L) {
                while (moviesHits.get() < 2) {
                    kotlinx.coroutines.delay(10L)
                }
            }
            assertTrue(moviesHits.get() >= 2)
            assertEquals(1, seriesHits.get())
        } finally {
            store.close()
            testScope.cancel()
        }
    }
}
