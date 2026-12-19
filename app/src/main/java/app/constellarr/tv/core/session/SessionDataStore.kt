package app.constellarr.tv.core.session

import app.constellarr.tv.core.api.ApiClient
import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.ApiErrorKind
import app.constellarr.tv.core.api.AuthUser
import app.constellarr.tv.core.api.DiscoveryApi
import app.constellarr.tv.core.api.DownloadJob
import app.constellarr.tv.core.api.DownloadStorage
import app.constellarr.tv.core.api.DownloadsApi
import app.constellarr.tv.core.api.ExploreResponse
import app.constellarr.tv.core.api.HomeApi
import app.constellarr.tv.core.api.JellyfinBrowseApi
import app.constellarr.tv.core.api.JellyfinRows
import app.constellarr.tv.core.api.JellyfinWatchIndex
import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.MoviesApi
import app.constellarr.tv.core.api.OperationalAlert
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.api.SubtitleJob
import app.constellarr.tv.core.api.Tailored
import app.constellarr.tv.core.api.TorrentJob
import app.constellarr.tv.core.api.TransferPolicy
import app.constellarr.tv.core.api.TransferProgress
import app.constellarr.tv.core.api.TvApi
import app.constellarr.tv.core.api.patchDownloadJobs
import app.constellarr.tv.core.api.patchTorrentJobs
import app.constellarr.tv.feature.downloads.TransferQueue
import app.constellarr.tv.feature.downloads.buildQueue
import app.constellarr.tv.feature.explore.shouldRefreshExplore
import app.constellarr.tv.feature.home.ActiveTransferItem
import app.constellarr.tv.feature.home.HOME_RECENT_LIMIT
import app.constellarr.tv.feature.home.RecentLibraryCard
import app.constellarr.tv.feature.home.buildActiveTransfers
import app.constellarr.tv.feature.home.buildRecentlyAdded
import app.constellarr.tv.feature.library.LibraryCardItem
import app.constellarr.tv.feature.library.LibraryStatusFilter
import app.constellarr.tv.feature.library.countByFilter
import app.constellarr.tv.feature.library.describeApiError
import app.constellarr.tv.feature.library.patchMovieProgress
import app.constellarr.tv.feature.library.toLibraryCard
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ACTIVE_DOWNLOAD_STATES = setOf(
    "queued",
    "downloading",
    "verifying",
    "repairing",
    "extracting",
    "metadata",
    "checking",
)

private const val DEFAULT_POLL_INTERVAL_MS = 15_000L
private const val DOWNLOADS_ACTIVE_POLL_INTERVAL_MS = 5_000L
private const val PROGRESS_FLUSH_INTERVAL_MS = 250L
private const val LIBRARY_DOWNLOAD_EVENT_DEBOUNCE_MS = 1_500L

data class LibraryCacheState(
    val movies: List<Movie> = emptyList(),
    val series: List<Series> = emptyList(),
    val liveMoviePercents: Map<String, Double> = emptyMap(),
    val movieCards: List<LibraryCardItem> = emptyList(),
    val seriesCards: List<LibraryCardItem> = emptyList(),
    val movieFilterCounts: Map<LibraryStatusFilter, Int> = emptyMap(),
    val seriesFilterCounts: Map<LibraryStatusFilter, Int> = emptyMap(),
    val recentlyAdded: List<RecentLibraryCard> = emptyList(),
    val hasPlayableContent: Boolean = false,
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
)

data class JellyfinCacheState(
    val rows: JellyfinRows = JellyfinRows(),
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
)

data class WatchCacheState(
    val index: JellyfinWatchIndex? = null,
    val loaded: Boolean = false,
)

data class ExploreCacheState(
    val response: ExploreResponse? = null,
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val error: Throwable? = null,
    val tailored: Tailored? = null,
    val tailoredLoaded: Boolean = false,
)

data class DownloadsCacheState(
    val usenetJobs: List<DownloadJob> = emptyList(),
    val torrentJobs: List<TorrentJob> = emptyList(),
    val policy: TransferPolicy? = null,
    val storage: DownloadStorage? = null,
    val subtitles: List<SubtitleJob> = emptyList(),
    val queue: TransferQueue = TransferQueue(emptyList(), emptyList(), emptyList()),
    val activeTransfers: List<ActiveTransferItem> = emptyList(),
    val totalSpeed: Long = 0L,
    val activeDownloadCount: Int = 0,
    val loaded: Boolean = false,
    val extrasLoaded: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val forbidden: Boolean = false,
    val torrentsWarning: String? = null,
)

data class AlertsCacheState(
    val firingAlerts: List<OperationalAlert> = emptyList(),
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
)

/**
 * Session-scoped in-memory cache shared across top-level TV screens (Home, Library, Search,
 * Explore, Downloads, and the navigation rail badge). Keeps loaded data alive across tab switches,
 * deduplicates overlapping requests, offloads derived card/queue computation to a background
 * dispatcher, and applies live SSE updates from a single collector.
 */
class SessionDataStore(
    private val api: ApiClient,
    private val events: Flow<ServerEvent>,
    private val sseConnected: StateFlow<Boolean>,
    parentScope: CoroutineScope,
    initialUser: AuthUser? = null,
    private val region: String? = DiscoveryApi.deviceRegion(),
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val progressFlushIntervalMs: Long = PROGRESS_FLUSH_INTERVAL_MS,
) {
    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))

    private val _library = MutableStateFlow(LibraryCacheState())
    val library: StateFlow<LibraryCacheState> = _library.asStateFlow()

    private val _jellyfin = MutableStateFlow(JellyfinCacheState())
    val jellyfin: StateFlow<JellyfinCacheState> = _jellyfin.asStateFlow()

    private val _watch = MutableStateFlow(WatchCacheState())

    /** Jellyfin watched state for library titles. Optional: stays empty when Jellyfin cannot be read. */
    val watch: StateFlow<WatchCacheState> = _watch.asStateFlow()
    private var watchJob: Job? = null

    private val _explore = MutableStateFlow(ExploreCacheState())
    val explore: StateFlow<ExploreCacheState> = _explore.asStateFlow()

    private val _downloads = MutableStateFlow(DownloadsCacheState())
    val downloads: StateFlow<DownloadsCacheState> = _downloads.asStateFlow()

    private val _alerts = MutableStateFlow(AlertsCacheState())
    val alerts: StateFlow<AlertsCacheState> = _alerts.asStateFlow()

    private val _watchTonightAvailable = MutableStateFlow<Boolean?>(null)
    val watchTonightAvailable: StateFlow<Boolean?> = _watchTonightAvailable.asStateFlow()

    @Volatile
    private var currentUser: AuthUser? = initialUser

    private val downloadsActiveObservers = AtomicInteger(0)

    private var libraryJob: Job? = null
    private var moviesJob: Job? = null
    private var seriesJob: Job? = null
    private var jellyfinJob: Job? = null
    private var exploreJob: Job? = null
    private var tailoredJob: Job? = null
    private var downloadsJob: Job? = null
    private var downloadsExtrasJob: Job? = null
    private var alertsJob: Job? = null
    private var watchTonightJob: Job? = null
    private var debouncedLibraryRefreshJob: Job? = null
    private var progressFlushJob: Job? = null

    private val progressLock = Any()
    private var pendingUsenetJobs: List<DownloadJob>? = null
    private var pendingTorrentJobs: List<TorrentJob>? = null
    private var pendingMoviePercents: Map<String, Double>? = null
    private var lastProgressFlushMs: Long = 0L

    private fun hasPerm(permission: String): Boolean =
        currentUser?.permissions?.contains(permission) == true

    private val canReadLibrary: Boolean get() = hasPerm(Permissions.LIBRARY_READ)
    private val canReadDownloads: Boolean get() = hasPerm(Permissions.DOWNLOADS_READ)
    private val canReadMonitoring: Boolean get() = hasPerm(Permissions.MONITORING_READ)
    private val canReadSubtitles: Boolean get() = hasPerm(Permissions.SUBTITLES_READ)
    private val canReadSettings: Boolean get() = hasPerm(Permissions.SETTINGS_READ)
    private val canExplore: Boolean
        get() = canReadLibrary || hasPerm(Permissions.REQUESTS_READ) || hasPerm(Permissions.REQUESTS_WRITE)

    init {
        startSseCollector()
        startPollingFallback()
    }

    fun close() {
        scope.cancel()
    }

    fun setUser(user: AuthUser?) {
        currentUser = user
    }

    fun updateUser(user: AuthUser?) {
        val previous = currentUser
        currentUser = user
        if (user == null) {
            return
        }
        if (previous == null || previous.permissions != user.permissions || !_downloads.value.loaded) {
            if (canReadDownloads && !_downloads.value.loaded) {
                ensureDownloadsLoaded(includeExtras = false)
            }
        }
    }

    fun setDownloadsScreenActive(active: Boolean) {
        if (active) {
            downloadsActiveObservers.incrementAndGet()
        } else {
            downloadsActiveObservers.updateAndGet { (it - 1).coerceAtLeast(0) }
        }
    }

    fun ensureLibraryLoaded() {
        if (!canReadLibrary) return
        if (_library.value.loaded || libraryJob?.isActive == true) return
        refreshLibrary(silent = false)
    }

    fun refreshLibrary(silent: Boolean) {
        if (!canReadLibrary) return
        if (libraryJob?.isActive == true && silent) return
        libraryJob?.cancel()
        libraryJob = scope.launch {
            if (!silent && !_library.value.loaded) {
                _library.value = _library.value.copy(loading = true, error = null)
            }
            try {
                val (movies, series) = coroutineScope {
                    val m = async { MoviesApi.listMovies(api) }
                    val s = async { TvApi.listSeries(api) }
                    m.await() to s.await()
                }
                val livePercents = _library.value.liveMoviePercents
                val derived = computeLibraryState(
                    movies = movies,
                    series = series,
                    liveMoviePercents = livePercents,
                    previous = _library.value,
                )
                _library.value = derived
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _library.value = _library.value.copy(
                    loading = false,
                    error = describeApiError(e),
                )
            }
        }
    }

    fun refreshMoviesOnly() {
        if (!canReadLibrary) return
        moviesJob?.cancel()
        moviesJob = scope.launch {
            try {
                val movies = MoviesApi.listMovies(api)
                val current = _library.value
                _library.value = computeLibraryState(
                    movies = movies,
                    series = current.series,
                    liveMoviePercents = current.liveMoviePercents,
                    previous = current,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!_library.value.loaded) {
                    _library.value = _library.value.copy(error = describeApiError(e))
                }
            }
        }
    }

    fun refreshSeriesOnly() {
        if (!canReadLibrary) return
        seriesJob?.cancel()
        seriesJob = scope.launch {
            try {
                val series = TvApi.listSeries(api)
                val current = _library.value
                _library.value = computeLibraryState(
                    movies = current.movies,
                    series = series,
                    liveMoviePercents = current.liveMoviePercents,
                    previous = current,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!_library.value.loaded) {
                    _library.value = _library.value.copy(error = describeApiError(e))
                }
            }
        }
    }

    fun ensureJellyfinLoaded() {
        if (!canReadLibrary) return
        if (_jellyfin.value.loaded || jellyfinJob?.isActive == true) return
        refreshJellyfin(silent = false)
    }

    fun refreshJellyfin(silent: Boolean) {
        if (!canReadLibrary) return
        if (jellyfinJob?.isActive == true && silent) return
        jellyfinJob?.cancel()
        jellyfinJob = scope.launch {
            if (!silent && !_jellyfin.value.loaded) {
                _jellyfin.value = _jellyfin.value.copy(loading = true, error = null)
            }
            try {
                val rows = HomeApi.getJellyfinRows(api)
                _jellyfin.value = JellyfinCacheState(
                    rows = rows,
                    loaded = true,
                    loading = false,
                    error = null,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _jellyfin.value = _jellyfin.value.copy(
                    loading = false,
                    error = describeApiError(e),
                )
            }
        }
    }

    fun ensureWatchLoaded() {
        if (!canReadLibrary) return
        if (_watch.value.loaded || watchJob?.isActive == true) return
        refreshWatch()
    }

    fun refreshWatch() {
        if (!canReadLibrary) return
        if (watchJob?.isActive == true) return
        watchJob = scope.launch {
            val index = try {
                JellyfinBrowseApi.watchIndex(api)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            _watch.value = WatchCacheState(index = index ?: _watch.value.index, loaded = true)
        }
    }

    /** Called when the player closes, so resume points and watched marks catch up. */
    fun refreshAfterPlayback() {
        if (!canReadLibrary) return
        refreshJellyfin(silent = true)
        watchJob?.cancel()
        refreshWatch()
    }

    fun ensureExploreLoaded() {
        if (!canExplore) return
        if (_explore.value.loaded || exploreJob?.isActive == true) return
        refreshExplore(silent = false)
    }

    fun refreshExplore(silent: Boolean) {
        if (!canExplore) return
        if (exploreJob?.isActive == true && silent) return
        exploreJob?.cancel()
        exploreJob = scope.launch {
            if (!silent && _explore.value.response == null) {
                _explore.value = _explore.value.copy(loading = true, error = null)
            }
            try {
                val response = DiscoveryApi.getExplore(api, region)
                _explore.value = _explore.value.copy(
                    response = response,
                    loaded = true,
                    loading = false,
                    error = null,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _explore.value = _explore.value.copy(
                    loading = false,
                    error = if (_explore.value.response == null) e else _explore.value.error,
                )
            }
        }
    }

    fun ensureTailoredLoaded() {
        if (!canReadLibrary) {
            if (_explore.value.tailored != null) {
                _explore.value = _explore.value.copy(tailored = null, tailoredLoaded = true)
            }
            return
        }
        if (_explore.value.tailoredLoaded || tailoredJob?.isActive == true) return
        refreshTailored()
    }

    fun refreshTailored() {
        if (!canReadLibrary) {
            _explore.value = _explore.value.copy(tailored = null, tailoredLoaded = true)
            return
        }
        tailoredJob?.cancel()
        tailoredJob = scope.launch {
            try {
                repeat(20) {
                    val response = DiscoveryApi.tailored(api)
                    _explore.value = _explore.value.copy(tailored = response, tailoredLoaded = true)
                    if (!response.refreshing) return@launch
                    delay(5_000L)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _explore.value = _explore.value.copy(tailored = null, tailoredLoaded = true)
            }
        }
    }

    fun ensureDownloadsLoaded(includeExtras: Boolean = false) {
        if (!canReadDownloads) return
        val current = _downloads.value
        if (current.loaded) {
            if (includeExtras && !current.extrasLoaded) {
                refreshDownloadsExtras()
            }
            return
        }
        if (downloadsJob?.isActive == true) return
        refreshDownloads(silent = false, includeExtras = includeExtras)
    }

    fun refreshDownloads(silent: Boolean, includeExtras: Boolean = downloadsActiveObservers.get() > 0) {
        if (!canReadDownloads) return
        if (downloadsJob?.isActive == true && silent) return
        downloadsJob?.cancel()
        downloadsJob = scope.launch {
            if (!silent && !_downloads.value.loaded) {
                _downloads.value = _downloads.value.copy(loading = true, error = null)
            }
            try {
                val fetchSubtitles = includeExtras && canReadSubtitles
                val fetchStorage = includeExtras && canReadSettings
                coroutineScope {
                    val usenetDeferred = async { runCatching { DownloadsApi.listDownloads(api) } }
                    val torrentsDeferred = async { runCatching { DownloadsApi.listTorrents(api) } }
                    val policyDeferred = async { runCatching { DownloadsApi.getPolicy(api) } }
                    val subtitleDeferred = if (fetchSubtitles) {
                        async { runCatching { DownloadsApi.activeSubtitles(api) }.getOrNull() }
                    } else null
                    val storageDeferred = if (fetchStorage) {
                        async { runCatching { DownloadsApi.getStorage(api) } }
                    } else null

                    val usenetRes = usenetDeferred.await()
                    val torrentsRes = torrentsDeferred.await()
                    val policyRes = policyDeferred.await()
                    val subtitles = subtitleDeferred?.await()
                    val storageRes = storageDeferred?.await()

                    val usenetErr = usenetRes.exceptionOrNull()
                    if (usenetErr is CancellationException) throw usenetErr
                    val torrentsErr = torrentsRes.exceptionOrNull()
                    if (torrentsErr is CancellationException) throw torrentsErr

                    if ((usenetErr as? ApiError)?.kind == ApiErrorKind.Forbidden) {
                        _downloads.value = _downloads.value.copy(
                            forbidden = true,
                            error = null,
                            loading = false,
                            loaded = true,
                        )
                        return@coroutineScope
                    }

                    val current = _downloads.value
                    val nextUsenet = if (usenetRes.isSuccess) usenetRes.getOrThrow() else current.usenetJobs
                    val nextTorrents = if (torrentsRes.isSuccess) torrentsRes.getOrThrow() else current.torrentJobs
                    val nextPolicy = if (policyRes.isSuccess) policyRes.getOrThrow() else current.policy
                    val nextStorage = if (storageRes != null && storageRes.isSuccess) {
                        storageRes.getOrThrow()
                    } else {
                        current.storage
                    }
                    val nextSubtitles = if (fetchSubtitles) subtitles.orEmpty() else current.subtitles
                    val nextError = if (usenetRes.isSuccess) {
                        null
                    } else {
                        usenetErr?.message ?: "Could not load downloads."
                    }
                    val nextTorrentsWarning = when {
                        torrentsRes.isSuccess -> null
                        usenetRes.isSuccess -> torrentsErr?.message ?: "Could not load torrents."
                        else -> current.torrentsWarning
                    }

                    synchronized(progressLock) {
                        pendingUsenetJobs = null
                        pendingTorrentJobs = null
                    }
                    _downloads.value = computeDownloadsState(
                        usenetJobs = nextUsenet,
                        torrentJobs = nextTorrents,
                        policy = nextPolicy,
                        storage = nextStorage,
                        subtitles = nextSubtitles,
                        loaded = true,
                        extrasLoaded = current.extrasLoaded || includeExtras,
                        loading = false,
                        error = nextError,
                        forbidden = false,
                        torrentsWarning = nextTorrentsWarning,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _downloads.value = _downloads.value.copy(
                    loading = false,
                    error = e.message ?: "Could not load downloads.",
                )
            }
        }
    }

    private fun refreshDownloadsExtras() {
        if (!canReadDownloads) return
        if (downloadsExtrasJob?.isActive == true) return
        downloadsExtrasJob = scope.launch {
            try {
                coroutineScope {
                    val subtitleDeferred = if (canReadSubtitles) {
                        async { runCatching { DownloadsApi.activeSubtitles(api) }.getOrNull() }
                    } else null
                    val storageDeferred = if (canReadSettings) {
                        async { runCatching { DownloadsApi.getStorage(api) } }
                    } else null
                    val subtitles = subtitleDeferred?.await()
                    val storageRes = storageDeferred?.await()
                    val current = _downloads.value
                    _downloads.value = current.copy(
                        subtitles = if (canReadSubtitles) subtitles.orEmpty() else current.subtitles,
                        storage = if (storageRes != null && storageRes.isSuccess) storageRes.getOrThrow() else current.storage,
                        extrasLoaded = true,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Advisory extras; leave main transfer list intact.
            }
        }
    }

    fun ensureAlertsLoaded() {
        if (!canReadMonitoring) return
        if (_alerts.value.loaded || alertsJob?.isActive == true) return
        refreshAlerts(silent = false)
    }

    fun refreshAlerts(silent: Boolean) {
        if (!canReadMonitoring) return
        if (alertsJob?.isActive == true && silent) return
        alertsJob?.cancel()
        alertsJob = scope.launch {
            if (!silent && !_alerts.value.loaded) {
                _alerts.value = _alerts.value.copy(loading = true, error = null)
            }
            try {
                val firing = HomeApi.getFiringAlerts(api)
                _alerts.value = AlertsCacheState(
                    firingAlerts = firing,
                    loaded = true,
                    loading = false,
                    error = null,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _alerts.value = _alerts.value.copy(
                    loading = false,
                    error = describeApiError(e),
                )
            }
        }
    }

    fun ensureWatchTonightChecked() {
        if (_watchTonightAvailable.value != null || watchTonightJob?.isActive == true) return
        watchTonightJob = scope.launch {
            _watchTonightAvailable.value = try {
                DiscoveryApi.watchAvailable(api)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
    }

    fun refreshHome(silent: Boolean) {
        if (canReadLibrary) {
            refreshJellyfin(silent)
            refreshWatch()
            refreshLibrary(silent)
            refreshExplore(silent)
        }
        if (canReadDownloads) {
            refreshDownloads(silent, includeExtras = downloadsActiveObservers.get() > 0)
        }
        if (canReadMonitoring) {
            refreshAlerts(silent)
        }
    }

    fun ensureHomeLoaded() {
        if (canReadLibrary) {
            ensureJellyfinLoaded()
            ensureWatchLoaded()
            ensureLibraryLoaded()
            ensureExploreLoaded()
        }
        if (canReadDownloads) {
            ensureDownloadsLoaded(includeExtras = false)
        }
        if (canReadMonitoring) {
            ensureAlertsLoaded()
        }
    }

    private fun startSseCollector() {
        scope.launch {
            events.collect { event ->
                when (event) {
                    is ServerEvent.Progress -> handleProgressEvent(event.transfer)
                    is ServerEvent.TopicChanged -> handleTopicChanged(event)
                    ServerEvent.Resync -> refreshLoadedSlices()
                    ServerEvent.AccountChanged, ServerEvent.SignedOut -> Unit
                }
            }
        }
    }

    private fun handleProgressEvent(transfer: TransferProgress) {
        var needsDownloadsReload = false
        var dirty = false

        synchronized(progressLock) {
            val currentLib = _library.value
            if (currentLib.loaded && currentLib.movies.isNotEmpty()) {
                val basePercents = pendingMoviePercents ?: currentLib.liveMoviePercents
                val nextPercents = patchMovieProgress(basePercents, currentLib.movies, transfer)
                if (nextPercents !== basePercents) {
                    pendingMoviePercents = nextPercents
                    dirty = true
                }
            }

            if (canReadDownloads && _downloads.value.loaded) {
                val baseUsenet = pendingUsenetJobs ?: _downloads.value.usenetJobs
                val baseTorrents = pendingTorrentJobs ?: _downloads.value.torrentJobs
                val topic = transfer.topic.lowercase(Locale.US)
                val patched = when (topic) {
                    "downloads", "usenet" -> {
                        val next = patchDownloadJobs(baseUsenet, transfer)
                        if (next != null) {
                            pendingUsenetJobs = next
                            true
                        } else {
                            false
                        }
                    }

                    "torrents", "torrent" -> {
                        val next = patchTorrentJobs(baseTorrents, transfer)
                        if (next != null) {
                            pendingTorrentJobs = next
                            true
                        } else {
                            false
                        }
                    }

                    else -> {
                        val nextU = patchDownloadJobs(baseUsenet, transfer)
                        if (nextU != null) {
                            pendingUsenetJobs = nextU
                            true
                        } else {
                            val nextT = patchTorrentJobs(baseTorrents, transfer)
                            if (nextT != null) {
                                pendingTorrentJobs = nextT
                                true
                            } else {
                                false
                            }
                        }
                    }
                }
                if (patched) {
                    dirty = true
                } else {
                    needsDownloadsReload = true
                }
            }
        }

        if (needsDownloadsReload && canReadDownloads) {
            refreshDownloads(silent = true)
        }
        if (dirty) {
            scheduleProgressFlush()
        }
    }

    private fun scheduleProgressFlush() {
        if (progressFlushJob?.isActive == true) return
        val elapsed = System.currentTimeMillis() - lastProgressFlushMs
        val waitMs = (progressFlushIntervalMs - elapsed).coerceAtLeast(0L)
        progressFlushJob = scope.launch {
            if (waitMs > 0L) delay(waitMs)
            flushPendingProgress()
        }
    }

    private suspend fun flushPendingProgress() {
        val nextUsenet: List<DownloadJob>?
        val nextTorrents: List<TorrentJob>?
        val nextPercents: Map<String, Double>?
        synchronized(progressLock) {
            nextUsenet = pendingUsenetJobs
            nextTorrents = pendingTorrentJobs
            nextPercents = pendingMoviePercents
            pendingUsenetJobs = null
            pendingTorrentJobs = null
            pendingMoviePercents = null
            lastProgressFlushMs = System.currentTimeMillis()
        }

        if (nextPercents != null) {
            val currentLib = _library.value
            _library.value = computeLibraryState(
                movies = currentLib.movies,
                series = currentLib.series,
                liveMoviePercents = nextPercents,
                previous = currentLib,
            )
        }

        if (nextUsenet != null || nextTorrents != null) {
            val currentDl = _downloads.value
            _downloads.value = computeDownloadsState(
                usenetJobs = nextUsenet ?: currentDl.usenetJobs,
                torrentJobs = nextTorrents ?: currentDl.torrentJobs,
                policy = currentDl.policy,
                storage = currentDl.storage,
                subtitles = currentDl.subtitles,
                loaded = currentDl.loaded,
                extrasLoaded = currentDl.extrasLoaded,
                loading = currentDl.loading,
                error = currentDl.error,
                forbidden = currentDl.forbidden,
                torrentsWarning = currentDl.torrentsWarning,
            )
        }
    }

    private fun handleTopicChanged(event: ServerEvent.TopicChanged) {
        when (event.topic) {
            "movies" -> {
                if (_library.value.loaded) refreshMoviesOnly()
                if (_jellyfin.value.loaded) refreshJellyfin(silent = true)
            }

            "tv" -> {
                if (_library.value.loaded) refreshSeriesOnly()
                if (_jellyfin.value.loaded) refreshJellyfin(silent = true)
            }

            "downloads", "torrents" -> {
                if (canReadDownloads) refreshDownloads(silent = true)
                if (_library.value.loaded && canReadLibrary) {
                    debouncedLibraryRefreshJob?.cancel()
                    debouncedLibraryRefreshJob = scope.launch {
                        delay(LIBRARY_DOWNLOAD_EVENT_DEBOUNCE_MS)
                        refreshLibrary(silent = true)
                    }
                }
            }

            "subtitles" -> {
                if (_downloads.value.extrasLoaded && canReadDownloads && canReadSubtitles) {
                    refreshDownloadsExtras()
                }
            }

            "alerts" -> {
                if (_alerts.value.loaded) refreshAlerts(silent = true)
            }
        }
        if (shouldRefreshExplore(event) && _explore.value.loaded) {
            refreshExplore(silent = true)
            if (_explore.value.tailoredLoaded) {
                refreshTailored()
            }
        }
    }

    private fun refreshLoadedSlices() {
        if (_library.value.loaded) refreshLibrary(silent = true)
        if (_jellyfin.value.loaded) refreshJellyfin(silent = true)
        if (_explore.value.loaded) {
            refreshExplore(silent = true)
            if (_explore.value.tailoredLoaded) refreshTailored()
        }
        if (_downloads.value.loaded || canReadDownloads) refreshDownloads(silent = true)
        if (_alerts.value.loaded) refreshAlerts(silent = true)
    }

    private fun startPollingFallback() {
        scope.launch {
            var ticks = 0
            while (isActive) {
                val interval = if (downloadsActiveObservers.get() > 0) {
                    DOWNLOADS_ACTIVE_POLL_INTERVAL_MS
                } else {
                    DEFAULT_POLL_INTERVAL_MS
                }
                delay(interval)
                if (sseConnected.value || currentUser == null) continue

                if (downloadsActiveObservers.get() > 0) {
                    if (canReadDownloads) refreshDownloads(silent = true, includeExtras = true)
                    ticks++
                    if (ticks % 3 == 0) {
                        if (_library.value.loaded) refreshLibrary(silent = true)
                        if (_jellyfin.value.loaded) refreshJellyfin(silent = true)
                        if (_alerts.value.loaded) refreshAlerts(silent = true)
                    }
                } else {
                    ticks = 0
                    refreshLoadedSlices()
                }
            }
        }
    }

    private suspend fun computeLibraryState(
        movies: List<Movie>,
        series: List<Series>,
        liveMoviePercents: Map<String, Double>,
        previous: LibraryCacheState,
    ): LibraryCacheState = withContext(computeDispatcher) {
        val movieCards = movies.map { movie ->
            movie.toLibraryCard(livePercent = movie.jobId?.let { liveMoviePercents[it] })
        }
        val seriesCards = series.map { it.toLibraryCard() }
        val movieFilterCounts = countByFilter(movieCards)
        val seriesFilterCounts = countByFilter(seriesCards)
        val recentlyAdded = buildRecentlyAdded(movies, series, liveMoviePercents, HOME_RECENT_LIMIT)
        val hasPlayable = movies.any { movie -> movie.files.any { !it.missing } } ||
            series.any { it.downloaded > 0 }
        previous.copy(
            movies = movies,
            series = series,
            liveMoviePercents = liveMoviePercents,
            movieCards = movieCards,
            seriesCards = seriesCards,
            movieFilterCounts = movieFilterCounts,
            seriesFilterCounts = seriesFilterCounts,
            recentlyAdded = recentlyAdded,
            hasPlayableContent = hasPlayable,
            loaded = true,
            loading = false,
            error = null,
        )
    }

    private suspend fun computeDownloadsState(
        usenetJobs: List<DownloadJob>,
        torrentJobs: List<TorrentJob>,
        policy: TransferPolicy?,
        storage: DownloadStorage?,
        subtitles: List<SubtitleJob>,
        loaded: Boolean,
        extrasLoaded: Boolean,
        loading: Boolean,
        error: String?,
        forbidden: Boolean,
        torrentsWarning: String?,
    ): DownloadsCacheState = withContext(computeDispatcher) {
        val paused = policy?.effective?.paused == true
        val queue = buildQueue(jobs = usenetJobs, torrents = torrentJobs, paused = paused)
        val activeTransfers = buildActiveTransfers(usenetJobs, torrentJobs, policyHeld = paused)
        val totalSpeed = queue.active.sumOf { it.bytesPerSecond }
        val badgeCount = usenetJobs.count { it.status in ACTIVE_DOWNLOAD_STATES } +
            torrentJobs.count { it.status in ACTIVE_DOWNLOAD_STATES }
        DownloadsCacheState(
            usenetJobs = usenetJobs,
            torrentJobs = torrentJobs,
            policy = policy,
            storage = storage,
            subtitles = subtitles,
            queue = queue,
            activeTransfers = activeTransfers,
            totalSpeed = totalSpeed,
            activeDownloadCount = badgeCount,
            loaded = loaded,
            extrasLoaded = extrasLoaded,
            loading = loading,
            error = error,
            forbidden = forbidden,
            torrentsWarning = torrentsWarning,
        )
    }
}
