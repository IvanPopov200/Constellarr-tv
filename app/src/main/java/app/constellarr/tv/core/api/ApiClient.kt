package app.constellarr.tv.core.api

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

val ApiJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    isLenient = true
    encodeDefaults = true
}

enum class ApiErrorKind {
    Network,
    Unauthorized,
    Forbidden,
    NotFound,
    RateLimited,
    Invalid,
    Server,
    Redirected,
}

class ApiError(
    val kind: ApiErrorKind,
    override val message: String,
    val status: Int = 0,
    val bodyJson: JsonElement? = null,
    val headers: Map<String, String> = emptyMap(),
) : Exception(message) {
    val errorCode: String?
        get() = (bodyJson as? JsonObject)?.get("code")?.jsonPrimitive?.contentOrNull

    val missingPermission: String?
        get() = (bodyJson as? JsonObject)?.get("permission")?.jsonPrimitive?.contentOrNull

    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    fun booleanFlag(name: String): Boolean =
        (bodyJson as? JsonObject)?.get(name)?.jsonPrimitive?.booleanOrNull == true

    fun indexerFailures(): List<IndexerFailure> =
        parseIndexerFailures(header("X-Indexer-Failures"))
}

@Serializable
data class IndexerFailure(
    val indexer: String = "",
    val error: String = "",
    val until: String? = null,
)

data class AuthorizedEndpoint(
    val uri: String,
    val headers: Map<String, String>,
)

fun parseIndexerFailures(headerValue: String?): List<IndexerFailure> {
    if (headerValue.isNullOrBlank()) return emptyList()
    return try {
        val decoded = decodePercentUtf8(headerValue)
        ApiJson.decodeFromString(ListSerializer(IndexerFailure.serializer()), decoded)
    } catch (_: Exception) {
        emptyList()
    }
}

fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false)
    .followSslRedirects(false)
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS)
    .build()

internal fun noRedirectClient(base: OkHttpClient): OkHttpClient =
    if (base.followRedirects || base.followSslRedirects) {
        base.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    } else {
        base
    }

internal fun encodeUriComponent(value: String): String {
    val bytes = value.toByteArray(StandardCharsets.UTF_8)
    val sb = StringBuilder(bytes.size)
    for (b in bytes) {
        val c = b.toInt() and 0xff
        val isUnreserved = (c in 'A'.code..'Z'.code) ||
            (c in 'a'.code..'z'.code) ||
            (c in '0'.code..'9'.code) ||
            c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
        if (isUnreserved) {
            sb.append(c.toChar())
        } else {
            sb.append('%')
            sb.append("0123456789ABCDEF"[c ushr 4])
            sb.append("0123456789ABCDEF"[c and 0x0f])
        }
    }
    return sb.toString()
}

fun buildApiUrl(serverUrl: String, path: String, query: Map<String, Any?> = emptyMap()): String {
    val base = serverUrl.trimEnd('/')
    val queryString = query.entries
        .filter { it.value != null }
        .joinToString("&") { (k, v) -> "${encodeUriComponent(k)}=${encodeUriComponent(v.toString())}" }
    return if (queryString.isEmpty()) "$base/api/v1$path" else "$base/api/v1$path?$queryString"
}

private fun canonicalBaseForApi(url: HttpUrl, apiSuffix: String): String? {
    val plainPath = url.encodedPath.trimEnd('/')
    if (!plainPath.endsWith(apiSuffix)) return null
    val basePath = plainPath.dropLast(apiSuffix.length)
    val hostPart = if (url.host.contains(':')) "[${url.host}]" else url.host
    val portPart = if (url.port != HttpUrl.defaultPort(url.scheme)) ":${url.port}" else ""
    return normalizeServerUrl("${url.scheme}://$hostPart$portPart$basePath").getOrNull()
}

// Suggests a destination base URL only when the same /api/v1/... path moved to a different address.
private fun movedToBase(requestUrl: String, location: String?): String? {
    if (location.isNullOrBlank()) return null
    val from = requestUrl.toHttpUrlOrNull() ?: return null
    val fromPlain = from.encodedPath.trimEnd('/')
    val apiIndex = fromPlain.lastIndexOf("/api/v1/")
    if (apiIndex < 0) return null
    val apiSuffix = fromPlain.substring(apiIndex)

    val to = from.resolve(location) ?: return null
    if (to.username.isNotEmpty() || to.password.isNotEmpty()) return null
    val targetBase = canonicalBaseForApi(to, apiSuffix) ?: return null
    val sourceBase = canonicalBaseForApi(from, apiSuffix)
    return if (targetBase == sourceBase) null else targetBase
}

fun detectRedirect(requestUrl: String, statusCode: Int, location: String?): ApiError? {
    if (statusCode !in 300..399) return null
    val target = movedToBase(requestUrl, location)
    val message = if (target != null) {
        "This server address forwards to $target, which the app does not follow. Connect with that address instead."
    } else {
        "The server redirects requests, and the app does not follow redirects. Check the address and any proxy in front of Constellarr."
    }
    return ApiError(ApiErrorKind.Redirected, message, statusCode)
}

fun detectRedirect(requestUrl: String, response: Response): ApiError? =
    detectRedirect(requestUrl, response.code, response.header("Location"))

private fun kindForStatus(status: Int): ApiErrorKind = when (status) {
    401 -> ApiErrorKind.Unauthorized
    403 -> ApiErrorKind.Forbidden
    404 -> ApiErrorKind.NotFound
    429 -> ApiErrorKind.RateLimited
    in 500..599 -> ApiErrorKind.Server
    else -> ApiErrorKind.Invalid
}

private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

class ApiClient(
    val serverUrl: String,
    private val token: String = "",
    httpClient: OkHttpClient = defaultOkHttpClient(),
    val json: Json = ApiJson,
    private val onAuthFailure: ((Int) -> Unit)? = null,
) {
    internal val client: OkHttpClient = noRedirectClient(httpClient)

    private val authHeaders: Map<String, String> =
        if (token.isNotBlank()) mapOf("Authorization" to "Bearer $token") else emptyMap()

    fun authorized(path: String): AuthorizedEndpoint =
        AuthorizedEndpoint(uri = buildApiUrl(serverUrl, path), headers = authHeaders)

    internal fun withoutAuthCallback(): ApiClient =
        ApiClient(serverUrl = serverUrl, token = token, httpClient = client, json = json, onAuthFailure = null)

    suspend inline fun <reified T> get(
        path: String,
        query: Map<String, Any?> = emptyMap(),
        noinline onHeaders: ((Map<String, String>) -> Unit)? = null,
    ): T = execute(
        method = "GET",
        path = path,
        query = query,
        bodyJson = null,
        deserializer = json.serializersModule.serializer<T>(),
        onHeaders = onHeaders,
    )

    suspend inline fun <reified B, reified T> post(
        path: String,
        body: B,
        query: Map<String, Any?> = emptyMap(),
        noinline onHeaders: ((Map<String, String>) -> Unit)? = null,
    ): T = execute(
        method = "POST",
        path = path,
        query = query,
        bodyJson = json.encodeToString(json.serializersModule.serializer<B>(), body),
        deserializer = json.serializersModule.serializer<T>(),
        onHeaders = onHeaders,
    )

    suspend inline fun <reified T> post(
        path: String,
        query: Map<String, Any?> = emptyMap(),
        noinline onHeaders: ((Map<String, String>) -> Unit)? = null,
    ): T = execute(
        method = "POST",
        path = path,
        query = query,
        bodyJson = "{}",
        deserializer = json.serializersModule.serializer<T>(),
        onHeaders = onHeaders,
    )

    suspend inline fun <reified B, reified T> put(
        path: String,
        body: B,
        query: Map<String, Any?> = emptyMap(),
        noinline onHeaders: ((Map<String, String>) -> Unit)? = null,
    ): T = execute(
        method = "PUT",
        path = path,
        query = query,
        bodyJson = json.encodeToString(json.serializersModule.serializer<B>(), body),
        deserializer = json.serializersModule.serializer<T>(),
        onHeaders = onHeaders,
    )

    suspend inline fun <reified T> delete(
        path: String,
        query: Map<String, Any?> = emptyMap(),
        noinline onHeaders: ((Map<String, String>) -> Unit)? = null,
    ): T = execute(
        method = "DELETE",
        path = path,
        query = query,
        bodyJson = null,
        deserializer = json.serializersModule.serializer<T>(),
        onHeaders = onHeaders,
    )

    suspend fun <B, T> request(
        method: String,
        path: String,
        body: B?,
        bodySerializer: SerializationStrategy<B>?,
        deserializer: DeserializationStrategy<T>,
        query: Map<String, Any?> = emptyMap(),
        onHeaders: ((Map<String, String>) -> Unit)? = null,
    ): T {
        val serialized = when {
            method == "GET" || method == "DELETE" -> null
            body != null && bodySerializer != null -> json.encodeToString(bodySerializer, body)
            else -> "{}"
        }
        return execute(method, path, query, serialized, deserializer, onHeaders)
    }

    @PublishedApi
    internal suspend fun <T> execute(
        method: String,
        path: String,
        query: Map<String, Any?>,
        bodyJson: String?,
        deserializer: DeserializationStrategy<T>,
        onHeaders: ((Map<String, String>) -> Unit)?,
    ): T {
        val url = buildApiUrl(serverUrl, path, query)
        val reqBuilder = Request.Builder().url(url)
        authHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

        when (method) {
            "GET" -> reqBuilder.get()
            "DELETE" -> reqBuilder.delete()
            else -> {
                // Server refuses non-JSON writes, including empty ones.
                val payload = bodyJson ?: "{}"
                reqBuilder.method(method, payload.toRequestBody(JSON_MEDIA_TYPE))
            }
        }

        val call = client.newCall(reqBuilder.build())
        val raw = awaitCall(call)

        detectRedirect(url, raw.statusCode, raw.header("Location"))?.let { throw it }

        if (raw.statusCode !in 200..299) {
            val parsedJson = withContext(Dispatchers.Default) { parseJsonElementOrNull(raw.body) }
            val serverMessage = (parsedJson as? JsonObject)
                ?.get("error")
                ?.jsonPrimitive
                ?.contentOrNull
                ?: "The server answered ${raw.statusCode}."
            if (raw.statusCode == 401 || raw.statusCode == 403) {
                onAuthFailure?.invoke(raw.statusCode)
            }
            throw ApiError(
                kind = kindForStatus(raw.statusCode),
                message = serverMessage,
                status = raw.statusCode,
                bodyJson = parsedJson,
                headers = raw.headers,
            )
        }

        onHeaders?.invoke(raw.headers)

        @Suppress("UNCHECKED_CAST")
        if (deserializer.descriptor == Unit.serializer().descriptor) {
            return Unit as T
        }
        if (raw.body.isBlank() && deserializer.descriptor.isNullable) {
            @Suppress("UNCHECKED_CAST")
            return null as T
        }
        return withContext(Dispatchers.Default) {
            try {
                json.decodeFromString(deserializer, raw.body)
            } catch (_: Exception) {
                throw ApiError(
                    kind = ApiErrorKind.Server,
                    message = "The server sent a response the app could not read.",
                    status = raw.statusCode,
                    bodyJson = parseJsonElementOrNull(raw.body),
                    headers = raw.headers,
                )
            }
        }
    }

    private fun parseJsonElementOrNull(rawBody: String): JsonElement? {
        if (rawBody.isBlank()) return null
        return try {
            json.parseToJsonElement(rawBody)
        } catch (_: Exception) {
            null
        }
    }
}

internal data class RawHttpResponse(
    val statusCode: Int,
    val headers: Map<String, String>,
    val body: String,
) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

internal suspend fun awaitCall(
    call: Call,
    networkErrorMessage: String = "The server could not be reached.",
): RawHttpResponse = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { call.cancel() }
    call.enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isCancelled) return
                cont.resumeWithException(ApiError(ApiErrorKind.Network, networkErrorMessage))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use { res ->
                        val headerMap = LinkedHashMap<String, String>()
                        for (i in 0 until res.headers.size) {
                            headerMap[res.headers.name(i)] = res.headers.value(i)
                        }
                        val bodyText = res.body.string()
                        if (!cont.isCancelled) {
                            cont.resume(RawHttpResponse(res.code, headerMap, bodyText))
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IOException) {
                    if (!cont.isCancelled) {
                        cont.resumeWithException(ApiError(ApiErrorKind.Network, networkErrorMessage))
                    }
                }
            }
        },
    )
}
