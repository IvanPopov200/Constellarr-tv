package app.constellarr.tv.core.ui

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
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.crossfade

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
