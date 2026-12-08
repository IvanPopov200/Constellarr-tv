package app.constellarr.tv.core.api

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class EventsParserTest {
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
    fun `parseSseBuffer reads changes progress resync account and signed-out and skips comments and unknown topics`() {
        val text = ": connected\n\n" +
            "event: movies\ndata: {\"id\":\"m1\"}\n\n" +
            "event: torrents\ndata: {}\n\n" +
            "event: progress\ndata: {\"topic\":\"torrents\",\"id\":\"t1\",\"state\":\"downloading\",\"percent\":42.5,\"bytesPerSecond\":1048576,\"remainingSeconds\":90}\n\n" +
            "event: weather\ndata: {}\n\n" +
            "event: resync\ndata: {}\n\n" +
            "event: account\ndata:\n\n" +
            "event: signed-out\ndata: {}\n\n"

        val parsed = parseSseBuffer(text)
        assertEquals("", parsed.rest)
        assertEquals(
            listOf(
                ServerEvent.TopicChanged("movies", "m1"),
                ServerEvent.TopicChanged("torrents", null),
                ServerEvent.Progress(
                    TransferProgress(
                        topic = "torrents",
                        id = "t1",
                        state = "downloading",
                        percent = 42.5,
                        bytesPerSecond = 1048576L,
                        remainingSeconds = 90L,
                    ),
                ),
                ServerEvent.Resync,
                ServerEvent.AccountChanged,
                ServerEvent.SignedOut,
            ),
            parsed.events,
        )
    }

    @Test
    fun `parseSseBuffer keeps unfinished chunks and holds split CRLF across chunks`() {
        val first = parseSseBuffer("event: tv\r\ndata: {\"id\":\"s1\"}\r\n\r\nevent: mus")
        assertEquals(listOf(ServerEvent.TopicChanged("tv", "s1")), first.events)
        val second = parseSseBuffer("${first.rest}ic\ndata: {\"id\":\"a1\"}\n\n")
        assertEquals(listOf(ServerEvent.TopicChanged("music", "a1")), second.events)

        val splitCr = parseSseBuffer("event: progress\r")
        assertTrue(splitCr.events.isEmpty())
        val afterCr = parseSseBuffer(
            "${splitCr.rest}\ndata: {\"topic\":\"downloads\",\"id\":\"d1\",\"state\":\"downloading\",\"percent\":5,\"bytesPerSecond\":10,\"remainingSeconds\":60}\r\n\r\n",
        )
        assertEquals(
            listOf(
                ServerEvent.Progress(
                    TransferProgress(
                        topic = "downloads",
                        id = "d1",
                        state = "downloading",
                        percent = 5.0,
                        bytesPerSecond = 10L,
                        remainingSeconds = 60L,
                    ),
                ),
            ),
            afterCr.events,
        )
    }

    @Test
    fun `parseSseBuffer drops events with invalid JSON`() {
        val parsed = parseSseBuffer("event: movies\ndata: {oops\n\n")
        assertTrue(parsed.events.isEmpty())
        assertEquals("", parsed.rest)
    }

    @Test
    fun `streamEvents delivers events over MockWebServer and refuses redirects or non-event responses`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(": connected\n\nevent: downloads\ndata: {\"id\":\"d1\"}\n\n"),
        )
        val client = ApiClient(serverUrl = baseUrl(), token = "ctlr_secret")
        var opened = 0
        val received = mutableListOf<ServerEvent>()

        streamEvents(
            client = client,
            onOpen = { opened++ },
            onEvent = { received.add(it) },
        )

        val req = server.takeRequest()
        assertEquals("/api/v1/events", req.path)
        assertEquals("Bearer ctlr_secret", req.getHeader("Authorization"))
        assertEquals("text/event-stream", req.getHeader("Accept"))
        assertEquals(1, opened)
        assertEquals(listOf(ServerEvent.TopicChanged("downloads", "d1")), received)
    }

    @Test
    fun `streamEvents rejects redirect html proxy page and 401 without calling onOpen`() = runTest {
        val client = ApiClient(serverUrl = baseUrl(), token = "ctlr_secret")

        server.enqueue(
            MockResponse()
                .setResponseCode(308)
                .setHeader("Location", "https://nas.example.com/api/v1/events"),
        )
        var opened = false
        try {
            streamEvents(client, onOpen = { opened = true }, onEvent = {})
            fail("Expected redirect error")
        } catch (error: ApiError) {
            assertEquals(ApiErrorKind.Redirected, error.kind)
            assertTrue(error.message.contains("forwards to https://nas.example.com,"))
        }
        assertFalse(opened)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody("<html>Sign in</html>"),
        )
        try {
            streamEvents(client, onOpen = { opened = true }, onEvent = {})
            fail("Expected server error for non-event-stream")
        } catch (error: ApiError) {
            assertEquals(ApiErrorKind.Server, error.kind)
        }
        assertFalse(opened)

        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"unauthorized"}"""))
        try {
            streamEvents(client, onOpen = { opened = true }, onEvent = {})
            fail("Expected unauthorized error")
        } catch (error: ApiError) {
            assertEquals(ApiErrorKind.Unauthorized, error.kind)
        }
        assertFalse(opened)
    }

    @Test
    fun `streamEvents cancels immediately while blocked on an idle real socket`() = runBlocking {
        // Hold an open HTTP response after sending an initial SSE comment so stream.read() blocks indefinitely.
        val serverSocket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val releaseServer = CountDownLatch(1)
        val serverThread = Thread {
            try {
                serverSocket.accept().use { sock ->
                    val reader = sock.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val out = sock.getOutputStream()
                    out.write(
                        ("HTTP/1.1 200 OK\r\n" +
                            "Content-Type: text/event-stream\r\n" +
                            "Connection: close\r\n\r\n" +
                            ": connected\n\n").toByteArray(),
                    )
                    out.flush()
                    releaseServer.await(15, TimeUnit.SECONDS)
                }
            } catch (_: Throwable) {
            }
        }.apply {
            isDaemon = true
            start()
        }

        try {
            val opened = CompletableDeferred<Unit>()
            val client = ApiClient(
                serverUrl = "http://127.0.0.1:${serverSocket.localPort}",
                token = "ctlr_secret",
            )
            val job = launch(Dispatchers.IO) {
                streamEvents(
                    client = client,
                    onOpen = { opened.complete(Unit) },
                    onEvent = {},
                    idleTimeoutMs = 30_000L,
                )
            }
            withTimeout(5_000L) { opened.await() }

            val startNs = System.nanoTime()
            job.cancel()
            withTimeout(2_000L) { job.join() }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("Expected fast socket cancellation, took ${elapsedMs}ms", elapsedMs < 2_000L)
        } finally {
            releaseServer.countDown()
            try {
                serverSocket.close()
            } catch (_: Throwable) {
            }
            serverThread.join(1_000L)
        }
    }
}
