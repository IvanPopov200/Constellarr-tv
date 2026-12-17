package app.constellarr.tv.feature.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import app.constellarr.tv.core.api.DiscoveryApi
import app.constellarr.tv.core.api.DownloadsApi
import app.constellarr.tv.core.api.ExploreRow
import app.constellarr.tv.core.api.HomeApi
import app.constellarr.tv.core.api.JellyfinHomeItem
import app.constellarr.tv.core.api.MoviesApi
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.api.TvApi
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrRadius
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.ConstellarrImage
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.TvCallout
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvHeroBanner
import app.constellarr.tv.core.ui.TvLoadingSkeleton
import app.constellarr.tv.core.ui.TvMediaRail
import app.constellarr.tv.core.ui.TvPosterCard
import app.constellarr.tv.core.ui.TvPrimaryButton
import app.constellarr.tv.core.ui.TvProgressBar
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.TvStatusPill
import app.constellarr.tv.core.ui.TvWatchCard
import app.constellarr.tv.core.ui.formatDuration
import app.constellarr.tv.core.ui.formatSpeed
import app.constellarr.tv.core.ui.resolveArtwork
import app.constellarr.tv.feature.library.describeApiError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val POLL_INTERVAL_MS = 15_000L

@Composable
fun HomeScreen(
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    onPlay: (PlaybackTarget) -> Unit,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onOpenExploreTitle: (String, Int) -> Unit,
    onNavigateLibrary: () -> Unit,
    onNavigateExplore: () -> Unit,
    onNavigateDownloads: () -> Unit,
) {
    val permissions = remember(signedIn.user) { HomePermissions.fromUser(signedIn.user) }
    val sseConnected by sessionManager.sseConnected.collectAsState()
    val scope = rememberCoroutineScope()
    var uiState by remember(signedIn.connection) { mutableStateOf(HomeUiState()) }

    suspend fun loadJellyfin(silent: Boolean) {
        if (!permissions.canReadLibrary) return
        if (!silent) uiState = uiState.copy(jellyfinLoading = true, jellyfinError = null)
        try {
            val rows = HomeApi.getJellyfinRows(signedIn.api)
            uiState = uiState.copy(
                jellyfinRows = rows,
                jellyfinLoaded = true,
                jellyfinLoading = false,
                jellyfinError = null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            uiState = uiState.copy(
                jellyfinLoading = false,
                jellyfinError = describeApiError(e),
            )
        }
    }

    suspend fun loadLibrary(silent: Boolean) {
        if (!permissions.canReadLibrary) return
        if (!silent) uiState = uiState.copy(libraryLoading = true, libraryError = null)
        try {
            coroutineScope {
                val moviesDeferred = async { MoviesApi.listMovies(signedIn.api) }
                val seriesDeferred = async { TvApi.listSeries(signedIn.api) }
                val movies = moviesDeferred.await()
                val series = seriesDeferred.await()
                uiState = uiState.copy(
                    movies = movies,
                    series = series,
                    libraryLoaded = true,
                    libraryLoading = false,
                    libraryError = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            uiState = uiState.copy(
                libraryLoading = false,
                libraryError = describeApiError(e),
            )
        }
    }

    suspend fun loadDownloads(silent: Boolean) {
        if (!permissions.canReadDownloads) return
        if (!silent) uiState = uiState.copy(downloadsLoading = true, downloadsError = null)
        try {
            coroutineScope {
                val jobsDeferred = async { DownloadsApi.listDownloads(signedIn.api) }
                val torrentsDeferred = async { DownloadsApi.listTorrents(signedIn.api) }
                val policyDeferred = async { DownloadsApi.getPolicy(signedIn.api) }
                val jobs = jobsDeferred.await()
                val torrents = torrentsDeferred.await()
                val policy = policyDeferred.await()
                uiState = uiState.copy(
                    downloads = jobs,
                    torrents = torrents,
                    policy = policy,
                    downloadsLoaded = true,
                    downloadsLoading = false,
                    downloadsError = null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            uiState = uiState.copy(
                downloadsLoading = false,
                downloadsError = describeApiError(e),
            )
        }
    }

    suspend fun loadExplore(silent: Boolean) {
        if (!permissions.canReadLibrary) return
        if (!silent) uiState = uiState.copy(exploreLoading = true, exploreError = null)
        try {
            val response = DiscoveryApi.getExplore(signedIn.api, DiscoveryApi.deviceRegion())
            val firstRow = response.rows.firstOrNull { it.cards.isNotEmpty() }
            uiState = uiState.copy(
                exploreRow = firstRow,
                exploreLoaded = true,
                exploreLoading = false,
                exploreError = null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (isExploreUnavailableError(e)) {
                uiState = uiState.copy(
                    exploreRow = null,
                    exploreLoaded = true,
                    exploreLoading = false,
                    exploreError = null,
                )
            } else {
                uiState = uiState.copy(
                    exploreLoading = false,
                    exploreError = describeApiError(e),
                )
            }
        }
    }

    suspend fun loadAlerts(silent: Boolean) {
        if (!permissions.canReadMonitoring) return
        if (!silent) uiState = uiState.copy(alertsLoading = true, alertsError = null)
        try {
            val alerts = HomeApi.getFiringAlerts(signedIn.api)
            uiState = uiState.copy(
                firingAlerts = alerts,
                alertsLoaded = true,
                alertsLoading = false,
                alertsError = null,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            uiState = uiState.copy(
                alertsLoading = false,
                alertsError = describeApiError(e),
            )
        }
    }

    suspend fun loadAll(silent: Boolean) {
        coroutineScope {
            if (permissions.canReadLibrary) {
                launch { loadJellyfin(silent) }
                launch { loadLibrary(silent) }
                launch { loadExplore(silent) }
            }
            if (permissions.canReadDownloads) {
                launch { loadDownloads(silent) }
            }
            if (permissions.canReadMonitoring) {
                launch { loadAlerts(silent) }
            }
        }
    }

    LaunchedEffect(signedIn.connection, signedIn.user) {
        if (signedIn.user != null && permissions.hasAnySection) {
            loadAll(silent = false)
        }
    }

    LaunchedEffect(signedIn.connection, signedIn.user, permissions) {
        if (signedIn.user == null || !permissions.hasAnySection) return@LaunchedEffect
        sessionManager.events.collect { event ->
            when (event) {
                is ServerEvent.Progress -> {
                    val patched = applyProgressToHomeState(uiState, event.transfer)
                    uiState = patched.state
                    if (patched.needsDownloadsReload && permissions.canReadDownloads) {
                        launch { loadDownloads(silent = true) }
                    }
                }

                is ServerEvent.TopicChanged -> when (event.topic) {
                    "movies", "tv" -> {
                        launch { loadLibrary(silent = true) }
                        launch { loadJellyfin(silent = true) }
                    }

                    "downloads", "torrents" -> launch { loadDownloads(silent = true) }
                    "alerts" -> launch { loadAlerts(silent = true) }
                    "requests" -> launch { loadExplore(silent = true) }
                }

                ServerEvent.Resync -> launch { loadAll(silent = true) }
                ServerEvent.AccountChanged, ServerEvent.SignedOut -> Unit
            }
        }
    }

    // Fallback polling only when SSE is disconnected.
    LaunchedEffect(sseConnected, signedIn.connection, signedIn.user, permissions) {
        if (sseConnected || signedIn.user == null || !permissions.hasAnySection) return@LaunchedEffect
        while (true) {
            delay(POLL_INTERVAL_MS)
            loadAll(silent = true)
        }
    }

    if (signedIn.user == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background)
                .padding(horizontal = ConstellarrSpace.OverscanHorizontal, vertical = ConstellarrSpace.OverscanVertical),
        ) {
            if (signedIn.unreachable) {
                TvErrorState(
                    title = "Server unreachable",
                    message = "Could not reach ${signedIn.connection.serverUrl}. Check your network and try again.",
                    onRetry = { sessionManager.recheckAuth() },
                )
            } else {
                TvLoadingSkeleton(showHero = true, railCount = 2)
            }
        }
        return
    }

    if (!permissions.hasAnySection) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background)
                .padding(horizontal = ConstellarrSpace.OverscanHorizontal, vertical = ConstellarrSpace.OverscanVertical),
        ) {
            TvEmptyState(
                title = "No Home access",
                message = "Your account does not have permission to view the library, downloads, or system alerts. Ask an administrator to check your role.",
            )
        }
        return
    }

    if (uiState.isInitialLoading(permissions)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background),
        ) {
            TvLoadingSkeleton(showHero = true, railCount = 2)
        }
        return
    }

    val topError = if (!uiState.hasAnyContent()) uiState.firstError(permissions) else null
    if (topError != null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background)
                .padding(horizontal = ConstellarrSpace.OverscanHorizontal, vertical = ConstellarrSpace.OverscanVertical),
        ) {
            TvErrorState(
                title = "Could not load Home",
                message = topError,
                onRetry = { scope.launch { loadAll(silent = false) } },
            )
        }
        return
    }

    if (uiState.isEmpty(permissions)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background)
                .padding(horizontal = ConstellarrSpace.OverscanHorizontal, vertical = ConstellarrSpace.OverscanVertical),
        ) {
            TvEmptyState(
                title = "Nothing here yet",
                message = "Titles you add to your library or start watching in Jellyfin will appear here.",
                actionLabel = if (permissions.canReadLibrary) "Explore titles" else null,
                onAction = if (permissions.canReadLibrary) onNavigateExplore else null,
            )
        }
        return
    }

    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token
    val continueWatching = uiState.continueWatching
    val nextUp = uiState.nextUp
    val activeTransfers = uiState.activeTransfers
    val recentlyAdded = uiState.recentlyAdded
    val exploreRow = uiState.exploreRow
    val spotlight = uiState.spotlight
    val alertBanner = remember(uiState.firingAlerts, permissions.canReadDownloads) {
        buildAlertBanner(uiState.firingAlerts, permissions.canReadDownloads)
    }

    fun openJellyfinItem(item: JellyfinHomeItem) {
        val target = jellyfinPlaybackTarget(item)
        if (target != null) {
            onPlay(target)
            return
        }
        val seriesId = jellyfinSeriesId(item)
        if (seriesId != null) {
            onOpenSeries(seriesId)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ConstellarrColors.Background),
        contentPadding = PaddingValues(bottom = ConstellarrSpace.Xxl),
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Xl),
    ) {
        if (spotlight != null) {
            item(key = "home-hero") {
                HomeHeroSection(
                    spotlight = spotlight,
                    library = uiState,
                    serverUrl = serverUrl,
                    token = token,
                    onPlay = onPlay,
                    onOpenMovie = onOpenMovie,
                    onOpenSeries = onOpenSeries,
                    onOpenExploreTitle = onOpenExploreTitle,
                    onNavigateLibrary = onNavigateLibrary,
                    onNavigateExplore = onNavigateExplore,
                )
            }
        }

        if (alertBanner != null) {
            item(key = "home-alerts") {
                TvCallout(
                    title = alertBanner.title,
                    message = alertBanner.message,
                    tone = alertBanner.tone,
                    actionLabel = if (alertBanner.openDownloads) "Open Downloads" else null,
                    onAction = if (alertBanner.openDownloads) onNavigateDownloads else null,
                    modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                )
            }
        }

        if (permissions.canReadLibrary && (uiState.movies.any { movie -> movie.files.any { !it.missing } } ||
                uiState.series.any { it.downloaded > 0 })) {
            item(key = "watch-tonight") {
                WatchTonight(signedIn, onOpenMovie, onOpenSeries)
            }
        }

        if (continueWatching.isNotEmpty()) {
            item(key = "home-continue-watching") {
                TvMediaRail(title = "Continue watching") {
                    items(continueWatching, key = { "cw:${it.id}" }) { item ->
                        val detail = jellyfinCardDetail(item)
                        val remaining = jellyfinRemainingText(item)
                        val footnote = remaining ?: item.year?.takeIf { it > 0 }?.toString() ?: "In progress"
                        TvWatchCard(
                            title = item.title.ifBlank { "Untitled" },
                            detail = detail,
                            footnote = footnote,
                            artwork = resolveArtwork(serverUrl, token, item.image, 320),
                            kind = if (item.mediaType == "movie") MediaKind.Movie else MediaKind.Tv,
                            progress = jellyfinWatchedPercent(item),
                            onClick = { openJellyfinItem(item) },
                        )
                    }
                }
            }
        }

        if (nextUp.isNotEmpty()) {
            item(key = "home-next-up") {
                TvMediaRail(title = "Next up") {
                    items(nextUp, key = { "next:${it.id}" }) { item ->
                        val target = jellyfinPlaybackTarget(item)
                        val detail = jellyfinCardDetail(item)
                        val footnote = when {
                            target != null -> "Ready to play"
                            jellyfinSeriesId(item) != null -> "Open series"
                            else -> ""
                        }
                        TvWatchCard(
                            title = item.title.ifBlank { "Untitled" },
                            detail = detail,
                            footnote = footnote.takeIf { it.isNotBlank() },
                            artwork = resolveArtwork(serverUrl, token, item.image, 320),
                            kind = if (item.mediaType == "movie") MediaKind.Movie else MediaKind.Tv,
                            progress = null,
                            onClick = { openJellyfinItem(item) },
                        )
                    }
                }
            }
        }

        if (activeTransfers.isNotEmpty()) {
            item(key = "home-downloads") {
                TvMediaRail(
                    title = "Downloading now",
                    actionLabel = "All downloads",
                    onActionClick = onNavigateDownloads,
                ) {
                    items(activeTransfers, key = { it.key }) { transfer ->
                        CompactTransferCard(
                            transfer = transfer,
                            serverUrl = serverUrl,
                            token = token,
                            onClick = onNavigateDownloads,
                        )
                    }
                }
            }
        }

        if (recentlyAdded.isNotEmpty()) {
            item(key = "home-recent") {
                TvMediaRail(
                    title = "Recently added",
                    actionLabel = "Library",
                    onActionClick = onNavigateLibrary,
                ) {
                    items(recentlyAdded, key = { it.key }) { card ->
                        TvPosterCard(
                            title = card.title,
                            subtitle = card.meta,
                            artwork = resolveArtwork(serverUrl, token, card.poster, 320),
                            kind = card.kind,
                            status = card.status,
                            rating = card.rating,
                            progress = card.progress,
                            onClick = {
                                if (card.kind == MediaKind.Movie) onOpenMovie(card.id) else onOpenSeries(card.id)
                            },
                        )
                    }
                }
            }
        }

        if (exploreRow != null && exploreRow.cards.isNotEmpty()) {
            item(key = "home-explore") {
                ExploreRail(
                    row = exploreRow,
                    serverUrl = serverUrl,
                    token = token,
                    onOpenExploreTitle = onOpenExploreTitle,
                    onNavigateExplore = onNavigateExplore,
                )
            }
        }

        val partialError = uiState.firstError(permissions)
        if (partialError != null) {
            item(key = "home-partial-error") {
                TvErrorState(
                    title = "Some sections could not be loaded",
                    message = partialError,
                    onRetry = { scope.launch { loadAll(silent = false) } },
                    modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                )
            }
        }
    }
}

@Composable
private fun HomeHeroSection(
    spotlight: HomeSpotlight,
    library: HomeUiState,
    serverUrl: String,
    token: String,
    onPlay: (PlaybackTarget) -> Unit,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onOpenExploreTitle: (String, Int) -> Unit,
    onNavigateLibrary: () -> Unit,
    onNavigateExplore: () -> Unit,
) {
    when (spotlight) {
        is HomeSpotlight.Resume -> {
            val item = spotlight.item
            val movie = if (item.mediaType == "movie") library.movies.find { it.id == item.libraryId } else null
            val series = if (item.mediaType == "tv") library.series.find { it.id == item.libraryId } else null
            val metadata = movie?.metadata ?: series?.metadata
            val files = movie?.files ?: series?.episodes?.find { it.id == item.episodeId }?.files.orEmpty()
            val quality = app.constellarr.tv.feature.library.bestFile(files)?.quality
            val target = jellyfinPlaybackTarget(item)
            val seriesId = jellyfinSeriesId(item)
            val meta = listOfNotNull(
                jellyfinCardDetail(item),
                jellyfinRemainingText(item),
                (item.year ?: metadata?.year)?.takeIf { it > 0 }?.toString(),
                quality?.takeIf(String::isNotBlank),
            ).joinToString(" · ")
            TvHeroBanner(
                eyebrow = if (spotlight.next) "Next up" else "Continue watching",
                title = item.title.ifBlank { "Untitled" },
                meta = meta.takeIf { it.isNotBlank() },
                poster = resolveArtwork(serverUrl, token, item.image, 768),
                kind = if (item.mediaType == "movie") MediaKind.Movie else MediaKind.Tv,
                rating = metadata?.rating?.takeIf { it > 0.0 },
                summary = metadata?.plot,
                progress = jellyfinWatchedPercent(item),
                primaryAction = {
                    val primaryLabel = when {
                        target != null -> if (spotlight.next) "Play next" else "Resume"
                        seriesId != null -> "Open series"
                        else -> "Browse library"
                    }
                    TvPrimaryButton(
                        label = primaryLabel,
                        icon = Icons.Rounded.PlayArrow,
                        onClick = {
                            when {
                                target != null -> onPlay(target)
                                seriesId != null -> onOpenSeries(seriesId)
                                else -> onNavigateLibrary()
                            }
                        },
                    )
                },
                secondaryAction = {
                    TvSecondaryButton(
                        label = "Browse library",
                        icon = Icons.Rounded.VideoLibrary,
                        onClick = onNavigateLibrary,
                    )
                },
            )
        }

        is HomeSpotlight.Explore -> {
            val card = spotlight.card
            val kind = if (card.mediaType == "movie") MediaKind.Movie else MediaKind.Tv
            val meta = listOfNotNull(
                card.year?.takeIf { it > 0 }?.toString(),
                if (card.mediaType == "movie") "Movie" else "Series",
            ).joinToString(" · ")
            TvHeroBanner(
                eyebrow = spotlight.rowTitle.ifBlank { "Trending" },
                title = card.title.ifBlank { "Untitled" },
                meta = meta.takeIf { it.isNotBlank() },
                summary = card.overview.takeIf { it.isNotBlank() },
                backdrop = resolveArtwork(serverUrl, token, card.backdrop, 1280),
                poster = resolveArtwork(serverUrl, token, card.poster, 768),
                kind = kind,
                rating = card.rating.takeIf { it > 0.0 },
                status = exploreCardStatus(card),
                primaryAction = {
                    val inLibraryId = card.libraryId?.takeIf { it.isNotBlank() }
                    TvPrimaryButton(
                        label = if (inLibraryId != null) "Open in library" else "View title",
                        icon = if (inLibraryId != null) Icons.Rounded.PlayArrow else Icons.Rounded.Explore,
                        onClick = {
                            if (inLibraryId != null) {
                                if (card.mediaType == "movie") onOpenMovie(inLibraryId) else onOpenSeries(inLibraryId)
                            } else {
                                onOpenExploreTitle(card.mediaType, card.tmdbId)
                            }
                        },
                    )
                },
                secondaryAction = {
                    TvSecondaryButton(
                        label = "Explore",
                        icon = Icons.Rounded.Explore,
                        onClick = onNavigateExplore,
                    )
                },
            )
        }

        is HomeSpotlight.Recent -> {
            val card = spotlight.card
            val meta = listOfNotNull(
                card.meta.takeIf { it.isNotBlank() },
                if (card.kind == MediaKind.Movie) "Movie" else "Series",
            ).distinct().joinToString(" · ")
            TvHeroBanner(
                eyebrow = "Recently added",
                title = card.title,
                meta = meta.takeIf { it.isNotBlank() },
                poster = resolveArtwork(serverUrl, token, card.poster, 768),
                kind = card.kind,
                rating = card.rating,
                status = card.status,
                progress = card.progress,
                primaryAction = {
                    TvPrimaryButton(
                        label = "Open title",
                        icon = Icons.Rounded.PlayArrow,
                        onClick = {
                            if (card.kind == MediaKind.Movie) onOpenMovie(card.id) else onOpenSeries(card.id)
                        },
                    )
                },
                secondaryAction = {
                    TvSecondaryButton(
                        label = "Browse library",
                        icon = Icons.Rounded.VideoLibrary,
                        onClick = onNavigateLibrary,
                    )
                },
            )
        }
    }
}

@Composable
private fun ExploreRail(
    row: ExploreRow,
    serverUrl: String,
    token: String,
    onOpenExploreTitle: (String, Int) -> Unit,
    onNavigateExplore: () -> Unit,
) {
    TvMediaRail(
        title = row.title.ifBlank { "Trending" },
        actionLabel = "Explore",
        onActionClick = onNavigateExplore,
    ) {
        items(row.cards, key = { "${it.mediaType}:${it.tmdbId}" }) { card ->
            val kind = if (card.mediaType == "movie") MediaKind.Movie else MediaKind.Tv
            val subtitle = card.year?.takeIf { it > 0 }?.toString()
                ?: if (card.mediaType == "movie") "Movie" else "Series"
            TvPosterCard(
                title = card.title.ifBlank { "Untitled" },
                subtitle = subtitle,
                artwork = resolveArtwork(serverUrl, token, card.poster, 320),
                kind = kind,
                status = exploreCardStatus(card),
                inLibrary = card.libraryStatus == "available",
                rating = card.rating.takeIf { it > 0.0 },
                progress = if (card.libraryStatus == "downloading") card.progress?.toFloat() else null,
                onClick = { onOpenExploreTitle(card.mediaType, card.tmdbId) },
            )
        }
    }
}

@Composable
private fun CompactTransferCard(
    transfer: ActiveTransferItem,
    serverUrl: String,
    token: String,
    onClick: () -> Unit,
) {
    val cardShape = RoundedCornerShape(ConstellarrRadius.Xl)
    val thumbShape = RoundedCornerShape(ConstellarrRadius.Md)
    val figures = if (transfer.bytesPerSecond > 0L) {
        listOfNotNull(
            formatSpeed(transfer.bytesPerSecond.toDouble()),
            transfer.remainingSeconds?.let { "${formatDuration(it)} left" },
        ).joinToString(" · ")
    } else {
        ""
    }

    Surface(
        onClick = onClick,
        modifier = Modifier
            .width(340.dp)
            .height(104.dp),
        shape = ClickableSurfaceDefaults.shape(shape = cardShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = ConstellarrColors.Card,
            contentColor = ConstellarrColors.Foreground,
            focusedContainerColor = ConstellarrColors.Raised,
            focusedContentColor = ConstellarrColors.Foreground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f, pressedScale = 0.98f),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, ConstellarrColors.Border), shape = cardShape),
            focusedBorder = Border(
                border = BorderStroke(2.dp, ConstellarrColors.Foreground),
                shape = cardShape,
            ),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = ConstellarrSpace.Md, vertical = ConstellarrSpace.Md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
            ) {
                val artwork = resolveArtwork(serverUrl, token, transfer.poster, 160)
                if (artwork != null) {
                    ConstellarrImage(
                        request = artwork,
                        contentDescription = transfer.title,
                        modifier = Modifier
                            .width(46.dp)
                            .height(68.dp)
                            .clip(thumbShape)
                            .border(1.dp, ConstellarrColors.BorderStrong, thumbShape),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(thumbShape)
                            .background(ConstellarrColors.Raised)
                            .border(1.dp, ConstellarrColors.Border, thumbShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = ConstellarrColors.Signal,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = transfer.title,
                        style = ConstellarrType.Label.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TvStatusPill(status = transfer.status)
                        if (figures.isNotBlank()) {
                            Text(
                                text = figures,
                                style = ConstellarrType.Figures,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = ConstellarrSpace.Sm),
                            )
                        }
                    }
                }
            }

            TvProgressBar(
                percent = transfer.percent,
                active = transfer.status.live,
                flush = true,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}
