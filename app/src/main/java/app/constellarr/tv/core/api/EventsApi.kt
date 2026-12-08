package app.constellarr.tv.core.api

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request

@Serializable
data class TransferProgress(
    val topic: String = "",
    val id: String = "",
    val state: String = "",
    val percent: Double = 0.0,
    val bytesPerSecond: Long = 0,
    val remainingSeconds: Long = 0,
)

sealed interface ServerEvent {
    data class TopicChanged(val topic: String, val id: String? = null) : ServerEvent
    data class Progress(val transfer: TransferProgress) : ServerEvent
    data object Resync : ServerEvent
    data object AccountChanged : ServerEvent
    data object SignedOut : ServerEvent
}

data class ParsedSseChunk(
    val events: List<ServerEvent>,
    val rest: String,
)

private val CHANGE_TOPICS = setOf(
    "downloads",
    "torrents",
    "movies",
    "tv",
    "music",
    "subtitles",
    "requests",
    "alerts",
)

private val ALL_TOPICS = CHANGE_TOPICS + setOf("progress", "resync", "account", "signed-out")

fun parseSseBuffer(text: String): ParsedSseChunk {
    // A chunk may split between \r and \n of one line break, so hold a trailing \r for the next chunk.
    val held = if (text.endsWith('\r')) "\r" else ""
    val body = text.substring(0, text.length - held.length)
        .replace("\r\n", "\n")
        .replace('\r', '\n')
    val blocks = body.split("\n\n")
    val rest = blocks.last() + held
    val completeCount = blocks.size - 1
    if (completeCount <= 0) return ParsedSseChunk(emptyList(), rest)

    val events = ArrayList<ServerEvent>(completeCount)
    for (idx in 0 until completeCount) {
        val block = blocks[idx]
        var topic = "message"
        val dataBuilder = StringBuilder()
        for (line in block.split('\n')) {
            when {
                line.startsWith("event:") -> topic = line.substring(6).trim()
                line.startsWith("data:") -> dataBuilder.append(line.substring(5).trim())
            }
        }
        if (topic !in ALL_TOPICS) continue
        val rawData = dataBuilder.toString()
        val parsedObj: JsonObject = try {
            if (rawData.isEmpty()) {
                JsonObject(emptyMap())
            } else {
                val elem = ApiJson.parseToJsonElement(rawData)
                elem as? JsonObject ?: continue
            }
        } catch (_: Exception) {
            continue
        }

        when (topic) {
            "progress" -> {
                val transfer = try {
                    ApiJson.decodeFromJsonElement(TransferProgress.serializer(), parsedObj)
                } catch (_: Exception) {
                    continue
                }
                events.add(ServerEvent.Progress(transfer))
            }

            "resync" -> events.add(ServerEvent.Resync)
            "account" -> events.add(ServerEvent.AccountChanged)
            "signed-out" -> events.add(ServerEvent.SignedOut)
            else -> {
                val id = parsedObj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
                events.add(ServerEvent.TopicChanged(topic = topic, id = id))
            }
        }
    }
    return ParsedSseChunk(events = events, rest = rest)
}

suspend fun streamEvents(
    client: ApiClient,
    onOpen: () -> Unit,
    onEvent: suspend (ServerEvent) -> Unit,
    idleTimeoutMs: Long = 50_000L,
) {
    val endpoint = client.authorized("/events")
    val sseClient = client.client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .readTimeout(idleTimeoutMs, TimeUnit.MILLISECONDS)
        .build()

    val reqBuilder = Request.Builder()
        .url(endpoint.uri)
        .header("Accept", "text/event-stream")
    endpoint.headers.forEach { (k, v) -> reqBuilder.header(k, v) }

    val call = sseClient.newCall(reqBuilder.build())

    try {
        coroutineScope {
            // Cancels the OkHttp call immediately when the scope cancels, unblocking stream.read().
            val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                withContext(Dispatchers.IO) {
                    val response = try {
                        call.execute()
                    } catch (_: IOException) {
                        if (!currentCoroutineContext().isActive) return@withContext
                        throw ApiError(ApiErrorKind.Network, "The server could not be reached.")
                    }

                    response.use { res ->
                        if (!currentCoroutineContext().isActive) return@withContext
                        detectRedirect(endpoint.uri, res)?.let { throw it }
                        if (!res.isSuccessful) {
                            val kind = if (res.code == 401) ApiErrorKind.Unauthorized else ApiErrorKind.Server
                            throw ApiError(kind, "The event stream answered ${res.code}.", res.code)
                        }
                        val contentType = res.header("Content-Type").orEmpty()
                        if (!contentType.startsWith("text/event-stream", ignoreCase = true)) {
                            throw ApiError(ApiErrorKind.Server, "The event stream answered with something other than events.", res.code)
                        }

                        val stream = res.body.byteStream()
                        val decoder = StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPLACE)
                            .onUnmappableCharacter(CodingErrorAction.REPLACE)
                        val readBuf = ByteArray(4096)
                        // Extra 4 bytes to carry an incomplete multi-byte UTF-8 sequence across reads.
                        val byteBuffer = ByteBuffer.allocate(readBuf.size + 4)
                        val charBuffer = CharBuffer.allocate(readBuf.size + 4)
                        var opened = false
                        var rest = ""

                        while (currentCoroutineContext().isActive) {
                            val read = try {
                                stream.read(readBuf)
                            } catch (_: IOException) {
                                if (!currentCoroutineContext().isActive) return@withContext
                                throw ApiError(ApiErrorKind.Network, "The event stream was interrupted.")
                            }
                            if (read < 0) return@withContext
                            if (read == 0) continue
                            if (!currentCoroutineContext().isActive) return@withContext

                            if (!opened) {
                                opened = true
                                onOpen()
                            }

                            byteBuffer.put(readBuf, 0, read)
                            byteBuffer.flip()
                            charBuffer.clear()
                            decoder.decode(byteBuffer, charBuffer, false)
                            byteBuffer.compact()
                            charBuffer.flip()

                            val parsed = parseSseBuffer(rest + charBuffer.toString())
                            rest = parsed.rest
                            for (event in parsed.events) {
                                if (!currentCoroutineContext().isActive) return@withContext
                                onEvent(event)
                            }
                        }
                    }
                }
            } finally {
                cancelWatcher.cancel()
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiError) {
        if (!currentCoroutineContext().isActive) return
        throw e
    } catch (_: Throwable) {
        if (!currentCoroutineContext().isActive) return
        throw ApiError(ApiErrorKind.Network, "The event stream was interrupted.")
    } finally {
        call.cancel()
    }
}
