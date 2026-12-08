package app.constellarr.tv.feature.explore

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.DiscoveryApi
import app.constellarr.tv.core.api.ExploreResponse
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvFilterChip
import app.constellarr.tv.core.ui.TvHeroBanner
import app.constellarr.tv.core.ui.TvLoadingSkeleton
import app.constellarr.tv.core.ui.TvMediaRail
import app.constellarr.tv.core.ui.TvPosterCard
import app.constellarr.tv.core.ui.TvPrimaryButton
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.resolveArtwork
import kotlinx.coroutines.CancellationException

@Composable
fun ExploreScreen(
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onOpenExploreTitle: (String, Int) -> Unit,
    onOpenRequests: () -> Unit,
) {
    val allowed = canAccessExplore(signedIn)
    val canReadRequests = signedIn.hasPermission(Permissions.REQUESTS_READ)

    if (!allowed) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background)
                .padding(
                    horizontal = ConstellarrSpace.OverscanHorizontal,
                    vertical = ConstellarrSpace.OverscanVertical,
                ),
        ) {
            TvEmptyState(
                title = "Explore is not available for this account",
                message = "Your account needs library or request permissions to browse Explore.",
            )
        }
        return
    }

    val region = remember { DiscoveryApi.deviceRegion() }
    var data by remember(signedIn.connection) { mutableStateOf<ExploreResponse?>(null) }
    var loading by remember(signedIn.connection) { mutableStateOf(true) }
    var error by remember(signedIn.connection) { mutableStateOf<Throwable?>(null) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf(ExploreKindFilter.All) }
    var heroIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(signedIn.connection, region, reloadTick) {
        val initial = data == null
        if (initial) loading = true
        try {
            data = DiscoveryApi.getExplore(signedIn.api, region)
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (data == null) error = e
        } finally {
            loading = false
        }
    }

    val sseConnected by sessionManager.sseConnected.collectAsState()
    LaunchedEffect(signedIn.connection, sessionManager) {
        sessionManager.events.collect { event ->
            if (shouldRefreshExplore(event)) {
                reloadTick++
            }
        }
    }

    LaunchedEffect(signedIn.connection, sseConnected) {
        if (sseConnected) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(30_000L)
            reloadTick++
        }
    }

    val notSetUp = if (data == null) notSetUpReason(error) else null
    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token

    when {
        loading && data == null -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ConstellarrColors.Background),
            ) {
                TvLoadingSkeleton(showHero = true, railCount = 3)
            }
        }

        notSetUp != null -> {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ConstellarrColors.Background)
                    .padding(
                        horizontal = ConstellarrSpace.OverscanHorizontal,
                        vertical = ConstellarrSpace.OverscanVertical,
                    ),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
            ) {
                if (canReadRequests) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = "Explore", style = ConstellarrType.PageTitle)
                        TvSecondaryButton(
                            label = "Requests",
                            icon = Icons.Rounded.Inbox,
                            onClick = onOpenRequests,
                        )
                    }
                }
                TvEmptyState(
                    title = "Explore is not set up yet",
                    message = notSetUp,
                )
            }
        }

        error != null && data == null -> {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ConstellarrColors.Background)
                    .padding(
                        horizontal = ConstellarrSpace.OverscanHorizontal,
                        vertical = ConstellarrSpace.OverscanVertical,
                    ),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
            ) {
                TvErrorState(
                    title = "Could not load Explore",
                    message = describeApiError(error!!),
                    onRetry = {
                        error = null
                        reloadTick++
                    },
                )
            }
        }

        else -> {
            val allRows = data?.rows.orEmpty()
            val filteredRows = remember(allRows, filter) { filterExploreRows(allRows, filter) }
            val featured = remember(filteredRows) { pickFeaturedCards(filteredRows, maxCount = 5) }
            val activeHeroIndex = if (featured.isEmpty()) 0 else heroIndex.coerceIn(0, featured.lastIndex)

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ConstellarrColors.Background),
                contentPadding = PaddingValues(bottom = ConstellarrSpace.OverscanVertical),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Xl),
            ) {
                if (featured.isNotEmpty()) {
                    val active = featured[activeHeroIndex]
                    item(key = "explore-hero") {
                        val meta = listOfNotNull(
                            active.year?.takeIf { it > 0 }?.toString(),
                            if (active.mediaType == "movie") "Movie" else "Series",
                        ).joinToString(" · ")
                        TvHeroBanner(
                            eyebrow = "#${activeHeroIndex + 1} Trending",
                            title = active.title,
                            meta = meta,
                            summary = active.overview,
                            backdrop = resolveArtwork(serverUrl, token, active.backdrop, 1280),
                            poster = resolveArtwork(serverUrl, token, active.poster, 480),
                            kind = cardMediaKind(active.mediaType),
                            rating = active.rating.takeIf { it > 0.0 },
                            status = exploreCardStatus(active),
                            primaryAction = {
                                val inLib = !active.libraryId.isNullOrBlank()
                                TvPrimaryButton(
                                    label = if (inLib) "Open in library" else "View title",
                                    icon = if (inLib) Icons.Rounded.PlayArrow else Icons.Rounded.AutoAwesome,
                                    onClick = {
                                        openExploreCard(
                                            card = active,
                                            onOpenMovie = onOpenMovie,
                                            onOpenSeries = onOpenSeries,
                                            onOpenExploreTitle = onOpenExploreTitle,
                                        )
                                    },
                                )
                            },
                            secondaryAction = if (featured.size > 1) {
                                {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                                    ) {
                                        TvSecondaryButton(
                                            label = "Previous",
                                            icon = Icons.Rounded.ChevronLeft,
                                            onClick = {
                                                heroIndex = if (activeHeroIndex == 0) {
                                                    featured.lastIndex
                                                } else {
                                                    activeHeroIndex - 1
                                                }
                                            },
                                        )
                                        TvSecondaryButton(
                                            label = "Next",
                                            icon = Icons.Rounded.ChevronRight,
                                            onClick = {
                                                heroIndex = (activeHeroIndex + 1) % featured.size
                                            },
                                        )
                                        Text(
                                            text = "${activeHeroIndex + 1} / ${featured.size}",
                                            style = ConstellarrType.Figures,
                                            modifier = Modifier.padding(start = ConstellarrSpace.Xs),
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                        )
                    }
                }

                item(key = "explore-controls") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = ConstellarrSpace.OverscanHorizontal)
                            .padding(top = if (featured.isEmpty()) ConstellarrSpace.OverscanVertical else 0.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ExploreKindFilter.entries.forEach { kind ->
                                TvFilterChip(
                                    label = kind.label,
                                    selected = filter == kind,
                                    onClick = {
                                        filter = kind
                                        heroIndex = 0
                                    },
                                )
                            }
                        }

                        if (canReadRequests) {
                            TvSecondaryButton(
                                label = "Requests",
                                icon = Icons.Rounded.Inbox,
                                onClick = onOpenRequests,
                            )
                        }
                    }
                }

                if (allRows.isEmpty()) {
                    item(key = "explore-empty") {
                        TvEmptyState(
                            title = "Nothing to explore yet",
                            message = "TMDB lists appear here once the server has loaded them.",
                            modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                        )
                    }
                } else if (filteredRows.isEmpty()) {
                    item(key = "explore-filter-empty") {
                        TvEmptyState(
                            title = "No ${if (filter == ExploreKindFilter.Movie) "movies" else "series"} in these lists",
                            message = "Switch back to All to see every trending list.",
                            actionLabel = "Show all",
                            onAction = {
                                filter = ExploreKindFilter.All
                                heroIndex = 0
                            },
                            modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                        )
                    }
                } else {
                    itemsIndexed(
                        items = filteredRows,
                        key = { _, row -> row.id },
                    ) { rowIndex, row ->
                        val ranked = rowIndex == 0
                        val cards = if (ranked) row.cards.take(10) else row.cards
                        TvMediaRail(title = row.title) {
                            itemsIndexed(
                                items = cards,
                                key = { _, card -> "${row.id}-${card.mediaType}-${card.tmdbId}" },
                            ) { cardIndex, card ->
                                val subtitle = card.year?.takeIf { it > 0 }?.toString()
                                    ?: if (card.mediaType == "movie") "Movie" else "Series"
                                TvPosterCard(
                                    title = card.title,
                                    subtitle = subtitle,
                                    artwork = resolveArtwork(serverUrl, token, card.poster, 320),
                                    kind = cardMediaKind(card.mediaType),
                                    status = exploreCardStatus(card),
                                    inLibrary = card.libraryStatus == "available",
                                    rating = card.rating.takeIf { it > 0.0 },
                                    progress = if (card.libraryStatus == "downloading") card.progress?.toFloat() else null,
                                    rank = if (ranked) cardIndex + 1 else null,
                                    onClick = {
                                        openExploreCard(
                                            card = card,
                                            onOpenMovie = onOpenMovie,
                                            onOpenSeries = onOpenSeries,
                                            onOpenExploreTitle = onOpenExploreTitle,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
