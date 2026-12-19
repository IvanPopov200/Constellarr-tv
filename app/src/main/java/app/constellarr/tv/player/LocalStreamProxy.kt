package app.constellarr.tv.player

import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

// Loopback proxy so libVLC media and subtitle requests use OkHttp without following redirects or exposing tokens.
internal class LocalStreamProxy(
    httpClient: OkHttpClient = defaultStreamClient(),
    private val onRedirectBlocked: () -> Unit = {},
) : Closeable {

    private val client: OkHttpClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val secret: String = generateSecret()
    private val closed = AtomicBoolean(false)
    private val bytesRead = AtomicLong()
    val receivedBytes: Long get() = bytesRead.get()
    private val activeCalls: MutableSet<Call> = Collections.newSetFromMap(ConcurrentHashMap())

    @Volatile
    private var pinnedOrigin: String? = null

    @Volatile
    private var pinnedApiKey: String? = null

    private val acceptExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "constellarr-stream-proxy-accept").apply { isDaemon = true }
    }
    private val workerExecutor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "constellarr-stream-proxy-io").apply { isDaemon = true }
    }

    val port: Int
        get() = serverSocket.localPort

    init {
        acceptExecutor.execute { acceptLoop() }
    }

    // Registers an HTTP(S) upstream URL on the pinned origin and returns a token-free loopback URL for libVLC.
    fun register(upstreamUrl: String): String {
        val parsed = upstreamUrl.toHttpUrlOrNull() ?: return upstreamUrl
        if (parsed.scheme != "http" && parsed.scheme != "https") return upstreamUrl

        val origin = originOf(parsed)
        val existingOrigin = pinnedOrigin
        if (existingOrigin == null) {
            pinnedOrigin = origin
        } else if (existingOrigin != origin) {
            throw IllegalArgumentException("All media and subtitle URLs for one session must share one server origin.")
        }

        val apiKey = findApiKey(parsed)
        if (!apiKey.isNullOrEmpty()) {
            pinnedApiKey = apiKey
        }

        val strippedQuery = stripApiKeyQuery(parsed)
        val queryPart = if (strippedQuery.isNullOrEmpty()) "" else "?$strippedQuery"
        return "http://127.0.0.1:$port/$secret${parsed.encodedPath}$queryPart"
    }

    private fun acceptLoop() {
        while (!closed.get()) {
            val socket = try {
                serverSocket.accept()
            } catch (_: SocketException) {
                break
            } catch (_: Throwable) {
                if (closed.get()) break
                continue
            }
            if (closed.get()) {
                try {
                    socket.close()
                } catch (_: Throwable) {
                }
                break
            }
            workerExecutor.execute { handleClient(socket) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            try {
                sock.soTimeout = 30_000
                sock.tcpNoDelay = true
            } catch (_: Throwable) {
            }
            val input = BufferedInputStream(sock.getInputStream())
            val output = sock.getOutputStream()

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeSimpleResponse(output, 400, "Bad Request")
                return
            }
            val method = parts[0].uppercase()
            val target = parts[1]
            if (method != "GET" && method != "HEAD") {
                writeSimpleResponse(output, 405, "Method Not Allowed")
                return
            }

            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val name = line.substring(0, colon).trim().lowercase()
                    val value = line.substring(colon + 1).trim()
                    headers[name] = value
                }
            }

            val prefix = "/$secret/"
            if (!target.startsWith(prefix)) {
                writeSimpleResponse(output, 403, "Forbidden")
                return
            }

            val origin = pinnedOrigin
            if (origin == null) {
                writeSimpleResponse(output, 503, "Service Unavailable")
                return
            }

            val strippedTarget = "/" + target.removePrefix(prefix)
            val upstreamUrl = buildUpstreamUrl(origin, strippedTarget, pinnedApiKey)
            if (upstreamUrl == null) {
                writeSimpleResponse(output, 400, "Bad Request")
                return
            }

            val reqBuilder = Request.Builder()
                .url(upstreamUrl)
                .method(method, null)
            headers["range"]?.let { reqBuilder.header("Range", it) }
            headers["if-range"]?.let { reqBuilder.header("If-Range", it) }
            headers["accept"]?.let { reqBuilder.header("Accept", it) }

            val call = client.newCall(reqBuilder.build())
            activeCalls.add(call)
            try {
                call.execute().use { response ->
                    if (response.code in 300..399) {
                        onRedirectBlocked()
                        writeSimpleResponse(output, 502, "Bad Gateway")
                        return
                    }

                    val contentType = response.header("Content-Type")
                    val isPlaylist = isHlsPlaylist(upstreamUrl.encodedPath, contentType)
                    if (isPlaylist && method == "GET" && response.isSuccessful) {
                        val rawPlaylist = response.body.string()
                        val rewritten = rewriteHlsPlaylist(rawPlaylist, secret)
                        val bytes = rewritten.toByteArray(Charsets.UTF_8)
                        writeHeaders(
                            output = output,
                            code = response.code,
                            message = response.message.ifBlank { "OK" },
                            contentType = contentType ?: "application/vnd.apple.mpegurl",
                            contentLength = bytes.size.toLong(),
                            acceptRanges = null,
                            contentRange = null,
                        )
                        output.write(bytes)
                        output.flush()
                        return
                    }

                    val contentLength = response.header("Content-Length")?.toLongOrNull()
                    writeHeaders(
                        output = output,
                        code = response.code,
                        message = response.message.ifBlank { "OK" },
                        contentType = contentType,
                        contentLength = contentLength,
                        acceptRanges = response.header("Accept-Ranges"),
                        contentRange = response.header("Content-Range"),
                    )
                    if (method == "HEAD") {
                        output.flush()
                        return
                    }
                    val bodyStream = response.body.byteStream()
                    val buffer = ByteArray(128 * 1024)
                    while (!closed.get()) {
                        val count = bodyStream.read(buffer)
                        if (count <= 0) break
                        bytesRead.addAndGet(count.toLong())
                        output.write(buffer, 0, count)
                    }
                    output.flush()
                }
            } catch (_: Throwable) {
                if (!closed.get()) {
                    try {
                        writeSimpleResponse(output, 502, "Bad Gateway")
                    } catch (_: Throwable) {
                    }
                }
            } finally {
                activeCalls.remove(call)
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            serverSocket.close()
        } catch (_: Throwable) {
        }
        activeCalls.toList().forEach { call ->
            try {
                call.cancel()
            } catch (_: Throwable) {
            }
        }
        activeCalls.clear()
        acceptExecutor.shutdownNow()
        workerExecutor.shutdownNow()
    }

    companion object {
        private val ROOT_RELATIVE_URI_ATTR = Regex("""URI="/([^"]*)"""")

        private fun defaultStreamClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        private fun generateSecret(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        private fun originOf(url: HttpUrl): String {
            val defaultPort = HttpUrl.defaultPort(url.scheme)
            val hostPart = if (url.host.contains(':')) "[${url.host}]" else url.host
            return if (url.port == defaultPort) {
                "${url.scheme}://$hostPart"
            } else {
                "${url.scheme}://$hostPart:${url.port}"
            }
        }

        private fun findApiKey(url: HttpUrl): String? {
            for (index in 0 until url.querySize) {
                val name = url.queryParameterName(index)
                if (name.equals("ApiKey", ignoreCase = true) || name.equals("api_key", ignoreCase = true)) {
                    return url.queryParameterValue(index)
                }
            }
            return null
        }

        private fun stripApiKeyQuery(url: HttpUrl): String? {
            if (url.querySize == 0) return null
            val builder = url.newBuilder().query(null)
            var kept = 0
            for (index in 0 until url.querySize) {
                val name = url.queryParameterName(index)
                if (name.equals("ApiKey", ignoreCase = true) || name.equals("api_key", ignoreCase = true)) {
                    continue
                }
                builder.addQueryParameter(name, url.queryParameterValue(index))
                kept++
            }
            return if (kept == 0) null else builder.build().encodedQuery
        }

        private fun buildUpstreamUrl(origin: String, target: String, apiKey: String?): HttpUrl? {
            if (!target.startsWith("/") || target.startsWith("//")) return null
            val raw = "$origin$target".toHttpUrlOrNull() ?: return null
            if (originOf(raw) != origin) return null
            if (apiKey.isNullOrEmpty()) return raw
            if (findApiKey(raw) != null) return raw
            return raw.newBuilder().addQueryParameter("ApiKey", apiKey).build()
        }

        private fun isHlsPlaylist(encodedPath: String, contentType: String?): Boolean {
            if (encodedPath.endsWith(".m3u8", ignoreCase = true)) return true
            val ct = contentType?.lowercase().orEmpty()
            return ct.contains("mpegurl")
        }

        // Prefix root-relative HLS paths with the session secret so segment fetches stay inside the proxy.
        internal fun rewriteHlsPlaylist(playlist: String, secret: String): String {
            return playlist.lineSequence().joinToString("\n") { line ->
                val trimmed = line.trim()
                when {
                    trimmed.startsWith("#") -> ROOT_RELATIVE_URI_ATTR.replace(line) { match ->
                        val rest = match.groupValues[1]
                        if (rest.startsWith("$secret/")) match.value else "URI=\"/$secret/$rest\""
                    }

                    trimmed.startsWith("/") && !trimmed.startsWith("//") && !trimmed.startsWith("/$secret/") -> {
                        "/$secret$trimmed"
                    }

                    else -> line
                }
            }
        }

        private fun readAsciiLine(input: BufferedInputStream): String? {
            val out = ByteArrayOutputStream()
            var sawAny = false
            while (true) {
                val b = input.read()
                if (b == -1) return if (sawAny) out.toString("ISO-8859-1") else null
                sawAny = true
                if (b == '\n'.code) break
                if (b != '\r'.code) {
                    out.write(b)
                    if (out.size() > 16 * 1024) return null
                }
            }
            return out.toString("ISO-8859-1")
        }

        private fun writeSimpleResponse(output: OutputStream, code: Int, message: String) {
            val header = "HTTP/1.1 $code $message\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            output.write(header.toByteArray(Charsets.ISO_8859_1))
            output.flush()
        }

        private fun writeHeaders(
            output: OutputStream,
            code: Int,
            message: String,
            contentType: String?,
            contentLength: Long?,
            acceptRanges: String?,
            contentRange: String?,
        ) {
            val sb = StringBuilder()
            sb.append("HTTP/1.1 ").append(code).append(' ').append(message).append("\r\n")
            if (!contentType.isNullOrBlank()) sb.append("Content-Type: ").append(contentType).append("\r\n")
            if (contentLength != null && contentLength >= 0L) sb.append("Content-Length: ").append(contentLength).append("\r\n")
            if (!acceptRanges.isNullOrBlank()) sb.append("Accept-Ranges: ").append(acceptRanges).append("\r\n")
            if (!contentRange.isNullOrBlank()) sb.append("Content-Range: ").append(contentRange).append("\r\n")
            sb.append("Connection: close\r\n\r\n")
            output.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        }
    }
}
