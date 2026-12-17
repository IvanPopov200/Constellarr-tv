package app.constellarr.tv.core.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

internal object ArtworkImageLoader {
    private const val MAX_CONCURRENT_ARTWORK_REQUESTS = 64
    private const val MAX_CONCURRENT_REQUESTS_PER_HOST = 16
    private const val MEMORY_CACHE_PERCENT = 0.25
    private const val DISK_CACHE_MAX_BYTES = 128L * 1024L * 1024L

    @Volatile
    private var instance: ImageLoader? = null

    // Artwork requests carry bearer tokens, so redirects are always disabled.
    fun createNoRedirectOkHttpClient(): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = MAX_CONCURRENT_ARTWORK_REQUESTS
            maxRequestsPerHost = MAX_CONCURRENT_REQUESTS_PER_HOST
        }
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                // The upstream artwork proxy can be briefly unavailable. Missing artwork (404) is final.
                if (response.code in 502..504 && response.header("Retry-After") == null) {
                    response.close()
                    chain.proceed(chain.request())
                } else {
                    response
                }
            }
            .build()
    }

    fun get(context: Context): ImageLoader {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: buildLoader(context.applicationContext).also { instance = it }
        }
    }

    private fun buildLoader(appContext: Context): ImageLoader = ImageLoader.Builder(appContext)
        .allowRgb565(true)
        .memoryCache {
            MemoryCache.Builder()
                .maxSizePercent(appContext, MEMORY_CACHE_PERCENT)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(appContext.cacheDir.resolve("artwork_cache"))
                .maxSizeBytes(DISK_CACHE_MAX_BYTES)
                .build()
        }
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory = createNoRedirectOkHttpClient()))
        }
        .build()
}

@Composable
fun ConstellarrImage(
    request: ArtworkRequest?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    alpha: Float = 1f,
    crossfadeMillis: Int = 100,
    placeholder: (@Composable () -> Unit)? = null,
    error: (@Composable () -> Unit)? = null,
) {
    if (request == null) {
        if (error != null) {
            Box(modifier = modifier) { error() }
        } else if (placeholder != null) {
            Box(modifier = modifier) { placeholder() }
        }
        return
    }

    val context = LocalContext.current
    val imageLoader = remember(context) { ArtworkImageLoader.get(context) }
    var failedUri by remember(request.uri) { mutableStateOf<String?>(null) }

    val imageRequest = remember(context, request, crossfadeMillis) {
        ImageRequest.Builder(context)
            .data(request.uri)
            .crossfade(crossfadeMillis)
            .apply {
                if (request.headers.isNotEmpty()) {
                    val networkHeaders = NetworkHeaders.Builder().apply {
                        request.headers.forEach { (key, value) -> set(key, value) }
                    }.build()
                    httpHeaders(networkHeaders)
                }
            }
            .build()
    }

    if (failedUri == request.uri && error != null) {
        Box(modifier = modifier) { error() }
        return
    }

    if (placeholder == null) {
        // Fast path: no extra Box wrapper or onSuccess state flip/recomposition when cached images load.
        AsyncImage(
            model = imageRequest,
            imageLoader = imageLoader,
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = contentScale,
            alignment = alignment,
            alpha = alpha,
            onError = if (error != null) {
                { failedUri = request.uri }
            } else {
                null
            },
        )
        return
    }

    var loadedUri by remember(request.uri) { mutableStateOf<String?>(null) }
    Box(modifier = modifier) {
        if (loadedUri != request.uri) {
            placeholder()
        }
        AsyncImage(
            model = imageRequest,
            imageLoader = imageLoader,
            contentDescription = contentDescription,
            modifier = Modifier.matchParentSize(),
            contentScale = contentScale,
            alignment = alignment,
            alpha = alpha,
            onSuccess = { loadedUri = request.uri },
            onError = if (error != null) {
                { failedUri = request.uri }
            } else {
                null
            },
        )
    }
}
