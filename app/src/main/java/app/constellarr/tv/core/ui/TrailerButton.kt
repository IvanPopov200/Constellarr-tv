package app.constellarr.tv.core.ui

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalUriHandler
import app.constellarr.tv.core.api.ApiClient
import app.constellarr.tv.core.api.DiscoveryApi
import kotlinx.coroutines.CancellationException

@Composable
fun LibraryTrailer(client: ApiClient, type: String, imdbId: String) {
    if (imdbId.isBlank()) return
    var key by remember(client, type, imdbId) { mutableStateOf<String?>(null) }
    LaunchedEffect(client, type, imdbId) {
        try {
            key = DiscoveryApi.getTitleByImdb(client, type, imdbId).trailers.firstOrNull()?.key
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Optional discovery data must never block local playback.
        }
    }
    TrailerButton(key)
}

@Composable
fun TrailerButton(key: String?) {
    if (key == null || !key.matches(Regex("[a-zA-Z0-9_-]{11}"))) return
    ExternalButton("Trailer", "https://www.youtube.com/watch?v=$key")
}

@Composable
fun ExternalButton(label: String, url: String) {
    val handler = LocalUriHandler.current
    var unavailable by remember(url) { mutableStateOf(false) }
    TvSecondaryButton(if (unavailable) url else label, {
        try {
            handler.openUri(url)
        } catch (_: IllegalArgumentException) {
            unavailable = true
        }
    })
}
