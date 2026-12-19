package app.constellarr.tv.core.ui

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalUriHandler
import app.constellarr.tv.core.api.ApiClient
import app.constellarr.tv.core.api.DiscoveryApi
import kotlinx.coroutines.CancellationException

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
