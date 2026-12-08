package app.constellarr.tv.core.ui

import kotlin.math.min

const val LARGEST_THUMBNAIL_PX = 384

data class ArtworkRequest(
    val uri: String,
    val headers: Map<String, String> = emptyMap(),
)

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
        val headers = if (token.isNotBlank()) {
            mapOf("Authorization" to "Bearer $token")
        } else {
            emptyMap()
        }
        return ArtworkRequest(uri = uri, headers = headers)
    }
    if (trimmedSrc.startsWith("http://", ignoreCase = true) ||
        trimmedSrc.startsWith("https://", ignoreCase = true)
    ) {
        return ArtworkRequest(uri = trimmedSrc, headers = emptyMap())
    }
    return null
}
