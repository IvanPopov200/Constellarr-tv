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
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ImageRequest
import coil3.request.crossfade
import okhttp3.OkHttpClient

internal object ArtworkImageLoader {
    @Volatile
    private var instance: ImageLoader? = null

    // Artwork requests carry bearer tokens, so redirects are always disabled.
    fun createNoRedirectOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor { chain ->
            val response = chain.proceed(chain.request())
            // The upstream artwork proxy can be briefly unavailable. Missing artwork (404) is final.
            if (response.code in 502..504 && response.header("Retry-After") == null) {
                response.close()
                chain.proceed(chain.request())
            } else response
        }
        .build()

    fun get(context: Context): ImageLoader {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: ImageLoader.Builder(context.applicationContext)
                .components {
                    add(OkHttpNetworkFetcherFactory(callFactory = createNoRedirectOkHttpClient()))
                }
                .build()
                .also { instance = it }
        }
    }
}

@Composable
fun ConstellarrImage(
    request: ArtworkRequest?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    crossfadeMillis: Int = 220,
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
    var loadedUri by remember(request.uri) { mutableStateOf<String?>(null) }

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

    Box(modifier = modifier) {
        if (failedUri == request.uri) {
            error?.invoke()
        } else {
            if (loadedUri != request.uri) {
                placeholder?.invoke()
            }
            AsyncImage(
                model = imageRequest,
                imageLoader = imageLoader,
                contentDescription = contentDescription,
                modifier = Modifier.matchParentSize(),
                contentScale = contentScale,
                alignment = alignment,
                onSuccess = { loadedUri = request.uri },
                onError = { failedUri = request.uri },
            )
        }
    }
}
