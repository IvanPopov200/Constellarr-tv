package app.constellarr.tv.core.session

import app.constellarr.tv.core.api.ApiClient
import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.ApiErrorKind
import app.constellarr.tv.core.api.MoviesApi
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.ServerEvent
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakeCredentialStore(
    @Volatile var current: SavedConnection? = null,
    var loadError: Throwable? = null,
) : CredentialStore {
    @Volatile
    var cleared = CompletableDeferred<Unit>()

    override suspend fun load(): SavedConnection? {
        loadError?.let { throw it }
        return current
    }

    override suspend fun save(connection: SavedConnection) {
        current = connection
        cleared = CompletableDeferred()
    }

    override suspend fun clear() {
        current = null
        cleared.complete(Unit)
    }
}

class SessionManagerTest {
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

    private val idleStreamer: EventStreamer = { _, onOpen, _, _ ->
        onOpen()
        awaitCancellation()
    }

    private fun runWithManager(
        store: CredentialStore = FakeCredentialStore(),
        streamer: EventStreamer = idleStreamer,
        block: suspend (SessionManager) -> Unit,
    ) = runBlocking {
        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = SessionManager(
                store = store,
                scope = managerScope,
                eventStreamer = streamer,
            )
            withTimeout(5_000L) {
                block(manager)
            }
        } finally {
            managerScope.cancel()
        }
    }

    @Test
    fun `connect verifies auth me saves connection and exposes permissions`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"id":"u1","name":"alex","active":true,"roles":["admin"],"permissions":["library.read","library.write"]}""",
                ),
        )
        val store = FakeCredentialStore()
        runWithManager(store) { manager ->
            manager.initialLoadJob.join()
            assertTrue(manager.state.value is SessionState.SignedOut)

            val saved = SavedConnection(serverUrl = baseUrl(), token = "ctlr_minted", minted = true)
            manager.connect(saved)

            val state = manager.state.value as SessionState.SignedIn
            assertEquals(saved, state.connection)
            assertEquals("alex", state.user?.name)
            assertEquals(saved, store.current)
            assertTrue(manager.can(Permissions.LIBRARY_READ))
            assertTrue(manager.can(Permissions.LIBRARY_WRITE))
            assertFalse(manager.can(Permissions.USERS_MANAGE))
        }
    }

    @Test
    fun `signOut revokes minted device tokens but keeps pasted tokens`() {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                paths.add("${request.method} ${request.path}")
                return when (request.path) {
                    "/api/v1/auth/me" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"id":"u1","name":"alex","active":true,"permissions":["library.read"]}""")

                    "/api/v1/auth/devices/current" -> MockResponse().setResponseCode(204)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val store = FakeCredentialStore()
        runWithManager(store) { manager ->
            manager.initialLoadJob.join()

            // Minted device token revokes on sign-out.
            manager.connect(SavedConnection(baseUrl(), "ctlr_device", minted = true))
            val mintedResult = manager.signOut()
            assertEquals(TokenSignOutStatus.Revoked, mintedResult.tokenStatus)
            assertTrue(mintedResult.forgotten)
            assertTrue(manager.state.value is SessionState.SignedOut)
            assertNull(store.current)
            assertTrue(paths.contains("DELETE /api/v1/auth/devices/current"))

            paths.clear()

            // Pasted API token forgets locally without revoking on server.
            manager.connect(SavedConnection(baseUrl(), "ctlr_pasted", minted = false))
            val pastedResult = manager.signOut()
            assertEquals(TokenSignOutStatus.Kept, pastedResult.tokenStatus)
            assertTrue(pastedResult.forgotten)
            assertTrue(manager.state.value is SessionState.SignedOut)
            assertNull(store.current)
            assertFalse(paths.contains("DELETE /api/v1/auth/devices/current"))
        }
    }

    @Test
    fun `401 on API call triggers recheckAuth and signs out when token is revoked`() {
        var revoked = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/v1/auth/me" -> if (!revoked) {
                    MockResponse().setResponseCode(200).setBody("""{"id":"u1","name":"alex","permissions":["library.read"]}""")
                } else {
                    MockResponse().setResponseCode(401).setBody("""{"error":"revoked"}""")
                }

                "/api/v1/movies" -> MockResponse().setResponseCode(401).setBody("""{"error":"revoked"}""")
                else -> MockResponse().setResponseCode(404)
            }
        }

        val store = FakeCredentialStore()
        runWithManager(store) { manager ->
            manager.initialLoadJob.join()
            manager.connect(SavedConnection(baseUrl(), "ctlr_tok", minted = true))

            revoked = true
            val api = (manager.state.value as SessionState.SignedIn).api
            try {
                MoviesApi.listMovies(api)
            } catch (error: ApiError) {
                assertEquals(ApiErrorKind.Unauthorized, error.kind)
            }

            manager.state.first { it is SessionState.SignedOut }
            store.cleared.await()
            assertNull(store.current)
        }
    }

    @Test
    fun `403 on API call triggers recheckAuth and updates narrowed permissions`() {
        var permissions = """["library.read","library.write"]"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/v1/auth/me" -> MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"id":"u1","name":"alex","permissions":$permissions}""")

                "/api/v1/movies/m1/search" -> MockResponse()
                    .setResponseCode(403)
                    .setBody("""{"error":"permission denied","code":"permission_denied","permission":"library.write"}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        runWithManager { manager ->
            manager.initialLoadJob.join()
            manager.connect(SavedConnection(baseUrl(), "ctlr_tok", minted = true))
            assertTrue(manager.can(Permissions.LIBRARY_WRITE))

            permissions = """["library.read"]"""
            val api = (manager.state.value as SessionState.SignedIn).api
            try {
                MoviesApi.searchReleases(api, "m1")
            } catch (error: ApiError) {
                assertEquals(ApiErrorKind.Forbidden, error.kind)
            }

            manager.state.first { state ->
                state is SessionState.SignedIn &&
                    state.user?.permissions == listOf(Permissions.LIBRARY_READ)
            }
            assertTrue(manager.can(Permissions.LIBRARY_READ))
            assertFalse(manager.can(Permissions.LIBRARY_WRITE))
        }
    }

    @Test
    fun `SSE AccountChanged event triggers recheckAuth and updates user permissions`() {
        var permissions = """["library.read"]"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/v1/auth/me" -> MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"id":"u1","name":"alex","permissions":$permissions}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        val emitAccountChanged = CompletableDeferred<Unit>()
        val streamer: EventStreamer = { _: ApiClient, onOpen, onEvent, _ ->
            onOpen()
            emitAccountChanged.await()
            onEvent(ServerEvent.AccountChanged)
            awaitCancellation()
        }

        runWithManager(streamer = streamer) { manager ->
            manager.initialLoadJob.join()
            manager.connect(SavedConnection(baseUrl(), "ctlr_tok", minted = true))
            manager.sseConnected.first { it }
            assertFalse(manager.can(Permissions.DOWNLOADS_READ))

            permissions = """["library.read","downloads.read"]"""
            emitAccountChanged.complete(Unit)

            manager.state.first { state ->
                state is SessionState.SignedIn &&
                    state.user?.permissions?.contains(Permissions.DOWNLOADS_READ) == true
            }
            assertTrue(manager.can(Permissions.DOWNLOADS_READ))
        }
    }

    @Test
    fun `refused saved address at startup transitions to SignedOut with savedProblem`() {
        val store = FakeCredentialStore(
            loadError = SavedAddressRefusedException("http://nas/old/../media"),
        )
        runWithManager(store) { manager ->
            manager.initialLoadJob.join()
            val state = manager.state.value as SessionState.SignedOut
            assertTrue(state.savedProblem.orEmpty().contains("http://nas/old/../media"))
        }
    }

    @Test
    fun `stale SSE stream completion does not clear newer foreground stream connection state`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/v1/auth/me" -> MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"id":"u1","name":"alex","permissions":["library.read"]}""")

                else -> MockResponse().setResponseCode(404)
            }
        }

        val streamNum = AtomicInteger(0)
        val firstOpened = CompletableDeferred<Unit>()
        val releaseFirstFinally = CompletableDeferred<Unit>()
        val firstFinished = CompletableDeferred<Unit>()
        val secondOpened = CompletableDeferred<Unit>()

        val streamer: EventStreamer = { _, onOpen, _, _ ->
            val id = streamNum.incrementAndGet()
            onOpen()
            if (id == 1) {
                firstOpened.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    // Simulate a slow teardown finishing after stream #2 is already open.
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        releaseFirstFinally.await()
                    }
                    firstFinished.complete(Unit)
                }
            } else {
                secondOpened.complete(Unit)
                awaitCancellation()
            }
        }

        runWithManager(streamer = streamer) { manager ->
            manager.initialLoadJob.join()
            manager.connect(SavedConnection(baseUrl(), "ctlr_tok", minted = true))
            firstOpened.await()
            manager.sseConnected.first { it }

            manager.onBackground()
            manager.onForeground()
            secondOpened.await()
            manager.sseConnected.first { it }

            releaseFirstFinally.complete(Unit)
            firstFinished.await()

            assertTrue("Stale SSE stream must not clear newer stream state", manager.sseConnected.value)
        }
    }
}
