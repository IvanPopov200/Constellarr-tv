package app.constellarr.tv.core.ui

import androidx.compose.runtime.Immutable
import kotlin.math.min

const val LARGEST_THUMBNAIL_PX = 384

@Immutable
data class ArtworkRequest(
    val uri: String,
    val headers: Map<String, String> = emptyMap(),
)

private class CachedAuthHeaders(
    val token: String,
    val headers: Map<String, String>,
)

@Volatile
private var cachedAuthHeaders: CachedAuthHeaders? = null

private fun authHeadersForToken(token: String): Map<String, String> {
    if (token.isBlank()) return emptyMap()
    val cached = cachedAuthHeaders
    if (cached != null && cached.token == token) return cached.headers
    val fresh = mapOf("Authorization" to "Bearer $token")
    cachedAuthHeaders = CachedAuthHeaders(token, fresh)
    return fresh
}

// Server artwork ("/api/v1/...") carries auth and caps local thumbnails at 384px;
// TMDB proxy paths above 384px request the original TMDB size. External http(s) URLs carry no credentials.
fun resolveArtwork(
    serverUrl: String,
    token: String,
    src: String?,
    pixelWidth: Int,
): ArtworkRequest? {
    val trimmedSrc = src?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (trimmedSrc.startsWith("/api/v1/")) {
        val baseUrl = serverUrl.trim().trimEnd('/')
        if (baseUrl.isEmpty()) return null
        val apiPath = trimmedSrc.removePrefix("/api/v1")
        val targetWidth = pixelWidth.coerceAtLeast(1)
        val uri = if (apiPath.startsWith("/tmdb-image/") && targetWidth > LARGEST_THUMBNAIL_PX) {
            "$baseUrl$trimmedSrc"
        } else {
            val separator = if ('?' in trimmedSrc) '&' else '?'
            "$baseUrl$trimmedSrc${separator}w=${min(LARGEST_THUMBNAIL_PX, targetWidth)}"
        }
        return ArtworkRequest(uri = uri, headers = authHeadersForToken(token))
    }
    if (trimmedSrc.startsWith("http://", ignoreCase = true) ||
        trimmedSrc.startsWith("https://", ignoreCase = true)
    ) {
        return ArtworkRequest(uri = trimmedSrc, headers = emptyMap())
    }
    return null
}
