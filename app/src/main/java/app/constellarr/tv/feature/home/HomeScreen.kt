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
import androidx.compose.runtime.remember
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
import app.constellarr.tv.core.api.ExploreRow
import app.constellarr.tv.core.api.JellyfinHomeItem
import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.session.SessionDataStore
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

@Composable
fun HomeScreen(
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    dataStore: SessionDataStore,
    onPlay: (PlaybackTarget) -> Unit,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onOpenExploreTitle: (String, Int) -> Unit,
    onNavigateLibrary: () -> Unit,
    onNavigateExplore: () -> Unit,
    onNavigateDownloads: () -> Unit,
) {
    val permissions = remember(signedIn.user) { HomePermissions.fromUser(signedIn.user) }
    val library by dataStore.library.collectAsState()
    val jellyfin by dataStore.jellyfin.collectAsState()
    val explore by dataStore.explore.collectAsState()
    val downloads by dataStore.downloads.collectAsState()
    val alerts by dataStore.alerts.collectAsState()

    LaunchedEffect(dataStore, signedIn.user, permissions) {
        if (signedIn.user != null && permissions.hasAnySection) {
            dataStore.ensureHomeLoaded()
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

    val exploreRow = remember(explore.response) {
        explore.response?.rows?.firstOrNull { it.cards.isNotEmpty() }
    }
    val exploreError = remember(explore.error) {
        val err = explore.error ?: return@remember null
        if (isExploreUnavailableError(err)) null else describeApiError(err)
    }
    val exploreLoadedForHome = explore.loaded || (explore.error != null && isExploreUnavailableError(explore.error!!))

    val hasAnyContent = jellyfin.rows.continueWatching.isNotEmpty() ||
        jellyfin.rows.nextUp.isNotEmpty() ||
        library.recentlyAdded.isNotEmpty() ||
        downloads.activeTransfers.isNotEmpty() ||
        (exploreRow != null && exploreRow.cards.isNotEmpty()) ||
        alerts.firingAlerts.isNotEmpty()

    val anyPermittedLoading = (permissions.canReadLibrary && (jellyfin.loading || library.loading || explore.loading)) ||
        (permissions.canReadDownloads && downloads.loading) ||
        (permissions.canReadMonitoring && alerts.loading)
    val anyPermittedLoaded = (permissions.canReadLibrary && (jellyfin.loaded || library.loaded || exploreLoadedForHome)) ||
        (permissions.canReadDownloads && downloads.loaded) ||
        (permissions.canReadMonitoring && alerts.loaded)

    if (!hasAnyContent && anyPermittedLoading && !anyPermittedLoaded) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background),
        ) {
            TvLoadingSkeleton(showHero = true, railCount = 2)
        }
        return
    }

    val firstError = listOfNotNull(
        if (permissions.canReadLibrary) library.error else null,
        if (permissions.canReadLibrary) jellyfin.error else null,
        if (permissions.canReadDownloads) downloads.error else null,
        if (permissions.canReadLibrary) exploreError else null,
        if (permissions.canReadMonitoring) alerts.error else null,
    ).firstOrNull()

    val topError = if (!hasAnyContent) firstError else null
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
                onRetry = { dataStore.refreshHome(silent = false) },
            )
        }
        return
    }

    if (!hasAnyContent && !anyPermittedLoading && firstError == null) {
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
    val continueWatching = remember(jellyfin.rows.continueWatching, library.movies, library.series) {
        applyPosterFallbacks(jellyfin.rows.continueWatching, library.movies, library.series)
    }
    val nextUp = remember(jellyfin.rows.nextUp, library.movies, library.series) {
        applyPosterFallbacks(jellyfin.rows.nextUp, library.movies, library.series)
    }
    val activeTransfers = downloads.activeTransfers
    val recentlyAdded = library.recentlyAdded
    val spotlight = remember(continueWatching, exploreRow, recentlyAdded, nextUp) {
        pickHomeSpotlight(continueWatching, exploreRow, recentlyAdded, nextUp)
    }
    val alertBanner = remember(alerts.firingAlerts, permissions.canReadDownloads) {
        buildAlertBanner(alerts.firingAlerts, permissions.canReadDownloads)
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
            item(key = "home-hero", contentType = "hero") {
                HomeHeroSection(
                    spotlight = spotlight,
                    movies = library.movies,
                    series = library.series,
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
            item(key = "home-alerts", contentType = "callout") {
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

        if (permissions.canReadLibrary && library.hasPlayableContent) {
            item(key = "watch-tonight", contentType = "watch-tonight") {
                WatchTonight(signedIn, dataStore, onOpenMovie, onOpenSeries)
            }
        }

        if (continueWatching.isNotEmpty()) {
            item(key = "home-continue-watching", contentType = "watch-rail") {
                TvMediaRail(title = "Continue watching") {
                    items(continueWatching, key = { "cw:${it.id}" }, contentType = { "watch-card" }) { item ->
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
            item(key = "home-next-up", contentType = "watch-rail") {
                TvMediaRail(title = "Next up") {
                    items(nextUp, key = { "next:${it.id}" }, contentType = { "watch-card" }) { item ->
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
            item(key = "home-downloads", contentType = "transfer-rail") {
                TvMediaRail(
                    title = "Downloading now",
                    actionLabel = "All downloads",
                    onActionClick = onNavigateDownloads,
                ) {
                    items(activeTransfers, key = { it.key }, contentType = { "transfer-card" }) { transfer ->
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
            item(key = "home-recent", contentType = "poster-rail") {
                TvMediaRail(
                    title = "Recently added",
                    actionLabel = "Library",
                    onActionClick = onNavigateLibrary,
                ) {
                    items(recentlyAdded, key = { it.key }, contentType = { "poster-card" }) { card ->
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
            item(key = "home-explore", contentType = "poster-rail") {
                ExploreRail(
                    row = exploreRow,
                    serverUrl = serverUrl,
                    token = token,
                    onOpenExploreTitle = onOpenExploreTitle,
                    onNavigateExplore = onNavigateExplore,
                )
            }
        }

        if (firstError != null) {
            item(key = "home-partial-error", contentType = "callout") {
                TvErrorState(
                    title = "Some sections could not be loaded",
                    message = firstError,
                    onRetry = { dataStore.refreshHome(silent = false) },
                    modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                )
            }
        }
    }
}

@Composable
private fun HomeHeroSection(
    spotlight: HomeSpotlight,
    movies: List<Movie>,
    series: List<Series>,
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
            val resolved = remember(item, movies, series) {
                val movie = if (item.mediaType == "movie") movies.find { it.id == item.libraryId } else null
                val show = if (item.mediaType == "tv") series.find { it.id == item.libraryId } else null
                val metadata = movie?.metadata ?: show?.metadata
                val files = movie?.files ?: show?.episodes?.find { it.id == item.episodeId }?.files.orEmpty()
                val quality = app.constellarr.tv.feature.library.bestFile(files)?.quality
                metadata to quality
            }
            val metadata = resolved.first
            val quality = resolved.second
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
        items(row.cards, key = { "${it.mediaType}:${it.tmdbId}" }, contentType = { "poster-card" }) { card ->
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
