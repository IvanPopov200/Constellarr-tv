package app.constellarr.tv.core.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import app.constellarr.tv.core.api.ApiClient
import app.constellarr.tv.core.api.DiscoveryApi
import app.constellarr.tv.core.api.TitleView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * Process-wide cache of discovery title views (backdrop, logo, tagline, cast) for library and
 * Jellyfin items. Artwork is optional: a failed lookup is remembered briefly and screens fall back
 * to the poster.
 */
object TitleArtCache {
    private const val MAX_ENTRIES = 240
    private const val FAILURE_RETRY_MS = 5 * 60_000L

    private val lock = Any()
    private val entries = object : LinkedHashMap<String, TitleView>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TitleView>?): Boolean = size > MAX_ENTRIES
    }
    private val failures = HashMap<String, Long>()
    private val inflight = HashMap<String, CompletableDeferred<TitleView?>>()
    private val inflightLock = Mutex()
    private val permits = Semaphore(4)

    fun key(client: ApiClient, mediaType: String, imdbId: String?, tmdbId: Int?): String? {
        val type = if (mediaType == "tv" || mediaType == "series" || mediaType == "episode") "tv" else "movie"
        val imdb = imdbId?.trim()?.takeIf { it.isNotEmpty() }
        val tmdb = tmdbId?.takeIf { it > 0 }
        val id = when {
            tmdb != null -> "tmdb:$tmdb"
            imdb != null -> "imdb:$imdb"
            else -> return null
        }
        return "${client.serverUrl}|$type|$id"
    }

    fun peek(key: String?): TitleView? {
        if (key == null) return null
        return synchronized(lock) { entries[key] }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            failures.clear()
        }
    }

    suspend fun load(client: ApiClient, mediaType: String, imdbId: String?, tmdbId: Int?): TitleView? {
        val key = key(client, mediaType, imdbId, tmdbId) ?: return null
        peek(key)?.let { return it }
        synchronized(lock) {
            val failedAt = failures[key]
            if (failedAt != null && System.currentTimeMillis() - failedAt < FAILURE_RETRY_MS) return null
        }
        val (deferred, owner) = inflightLock.withLock {
            val existing = inflight[key]
            if (existing != null) {
                existing to false
            } else {
                CompletableDeferred<TitleView?>().also { inflight[key] = it } to true
            }
        }
        if (!owner) return deferred.await()
        val type = if (mediaType == "tv" || mediaType == "series" || mediaType == "episode") "tv" else "movie"
        val result = try {
            permits.withPermit {
                val tmdb = tmdbId?.takeIf { it > 0 }
                if (tmdb != null) {
                    DiscoveryApi.getTitleByTmdb(client, type, tmdb)
                } else {
                    DiscoveryApi.getTitleByImdb(client, type, imdbId.orEmpty().trim())
                }
            }
        } catch (e: CancellationException) {
            inflightLock.withLock { inflight.remove(key) }
            deferred.complete(null)
            throw e
        } catch (_: Throwable) {
            null
        }
        synchronized(lock) {
            if (result != null) {
                entries[key] = result
                failures.remove(key)
            } else {
                failures[key] = System.currentTimeMillis()
            }
        }
        inflightLock.withLock { inflight.remove(key) }
        deferred.complete(result)
        return result
    }
}

/**
 * The cached title view for a title, loading it after [debounceMs] when it is not cached yet, so
 * fast D-pad movement does not start a request for every card it passes.
 */
@Composable
fun rememberTitleArt(
    client: ApiClient,
    mediaType: String?,
    imdbId: String?,
    tmdbId: Int? = null,
    debounceMs: Long = 0L,
): State<TitleView?> {
    val key = mediaType?.let { TitleArtCache.key(client, it, imdbId, tmdbId) }
    return produceState(initialValue = TitleArtCache.peek(key), key) {
        val type = mediaType
        if (key == null) {
            value = null
            return@produceState
        }
        val cached = TitleArtCache.peek(key)
        if (cached != null) {
            value = cached
            return@produceState
        }
        value = null
        if (debounceMs > 0) delay(debounceMs)
        value = TitleArtCache.load(client, type, imdbId, tmdbId)
    }
}
