package app.constellarr.tv.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.session.SessionDataStore
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvFilterChip
import app.constellarr.tv.core.ui.TvLoadingSkeleton
import app.constellarr.tv.core.ui.TvPosterCard
import app.constellarr.tv.core.ui.resolveArtwork

@Composable
fun LibraryScreen(
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    dataStore: SessionDataStore,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
) {
    val canReadLibrary = remember(signedIn.user) {
        signedIn.user?.permissions?.contains(Permissions.LIBRARY_READ) == true
    }
    val library by dataStore.library.collectAsState()

    var selectedTab by rememberSaveable { mutableStateOf(LibraryTab.Movies) }
    var selectedFilter by rememberSaveable { mutableStateOf(LibraryStatusFilter.All) }
    var selectedSort by rememberSaveable { mutableStateOf(LibrarySort.RecentlyAdded) }

    LaunchedEffect(dataStore, signedIn.user, canReadLibrary) {
        if (signedIn.user != null && canReadLibrary) {
            dataStore.ensureLibraryLoaded()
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
                TvLoadingSkeleton(showHero = false, railCount = 2)
            }
        }
        return
    }

    if (!canReadLibrary) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background)
                .padding(horizontal = ConstellarrSpace.OverscanHorizontal, vertical = ConstellarrSpace.OverscanVertical),
        ) {
            TvEmptyState(
                title = "Library access denied",
                message = "Your account does not have permission to view the library. Ask an administrator to grant library access.",
            )
        }
        return
    }

    val loaded = library.loaded
    val loading = library.loading
    val error = library.error
    val allTabCards = when (selectedTab) {
        LibraryTab.Movies -> library.movieCards
        LibraryTab.Series -> library.seriesCards
    }
    val filterCounts = when (selectedTab) {
        LibraryTab.Movies -> library.movieFilterCounts
        LibraryTab.Series -> library.seriesFilterCounts
    }
    val visibleCards = remember(allTabCards, selectedFilter, selectedSort) {
        filterAndSortLibrary(allTabCards, selectedFilter, selectedSort)
    }

    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ConstellarrColors.Background)
            .padding(top = ConstellarrSpace.OverscanVertical),
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ConstellarrSpace.OverscanHorizontal),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
            ) {
                Text(
                    text = "Library",
                    style = ConstellarrType.PageTitle,
                )
                TvFilterChip(
                    label = LibraryTab.Movies.label,
                    selected = selectedTab == LibraryTab.Movies,
                    count = if (loaded) library.movies.size else null,
                    onClick = { selectedTab = LibraryTab.Movies },
                )
                TvFilterChip(
                    label = LibraryTab.Series.label,
                    selected = selectedTab == LibraryTab.Series,
                    count = if (loaded) library.series.size else null,
                    onClick = { selectedTab = LibraryTab.Series },
                )
            }

            if (loaded) {
                val itemWord = when (selectedTab) {
                    LibraryTab.Movies -> if (visibleCards.size == 1) "movie" else "movies"
                    LibraryTab.Series -> if (visibleCards.size == 1) "series" else "series"
                }
                Text(
                    text = "${visibleCards.size} $itemWord",
                    style = ConstellarrType.Figures,
                )
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = ConstellarrSpace.OverscanHorizontal),
            horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(LibraryStatusFilter.entries, key = { it.name }, contentType = { "chip" }) { filter ->
                TvFilterChip(
                    label = filter.label,
                    selected = selectedFilter == filter,
                    count = if (loaded) filterCounts[filter] else null,
                    onClick = { selectedFilter = filter },
                )
            }
            item(key = "sort-toggle", contentType = "chip") {
                TvFilterChip(
                    label = "Sort: ${selectedSort.label}",
                    selected = false,
                    onClick = { selectedSort = selectedSort.next() },
                )
            }
        }

        when {
            loading && !loaded -> {
                TvLoadingSkeleton(showHero = false, railCount = 2)
            }

            error != null && !loaded -> {
                Box(modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal)) {
                    TvErrorState(
                        title = "Could not load library",
                        message = error,
                        onRetry = { dataStore.refreshLibrary(silent = false) },
                    )
                }
            }

            visibleCards.isEmpty() -> {
                Box(modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal)) {
                    if (allTabCards.isEmpty()) {
                        TvEmptyState(
                            title = if (selectedTab == LibraryTab.Movies) "No movies in library" else "No TV series in library",
                            message = "Titles added to Constellarr will appear here.",
                        )
                    } else {
                        TvEmptyState(
                            title = "No matching titles",
                            message = "No ${selectedTab.label.lowercase()} match the \"${selectedFilter.label}\" filter.",
                            actionLabel = "Show all",
                            onAction = { selectedFilter = LibraryStatusFilter.All },
                        )
                    }
                }
            }

            else -> {
                if (error != null) {
                    Box(modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal)) {
                        TvErrorState(
                            title = "Could not refresh library",
                            message = error,
                            onRetry = { dataStore.refreshLibrary(silent = false) },
                        )
                    }
                }

                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 152.dp),
                    contentPadding = PaddingValues(
                        start = ConstellarrSpace.OverscanHorizontal,
                        end = ConstellarrSpace.OverscanHorizontal,
                        top = ConstellarrSpace.Sm,
                        bottom = ConstellarrSpace.Xxl,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
                    verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Xl),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(visibleCards, key = { "${it.kind.name}:${it.id}" }, contentType = { "poster-card" }) { card ->
                        val subtitle = if (card.year > 0) {
                            card.year.toString()
                        } else if (card.kind == MediaKind.Movie) {
                            "Movie"
                        } else {
                            "Series"
                        }
                        TvPosterCard(
                            title = card.title,
                            subtitle = subtitle,
                            artwork = resolveArtwork(serverUrl, token, card.poster, 320),
                            kind = card.kind,
                            status = if (card.state == TitleState.Downloaded) null else card.status,
                            inLibrary = card.state == TitleState.Downloaded,
                            rating = card.rating,
                            progress = card.progress?.toFloat(),
                            width = 152.dp,
                            onClick = {
                                if (card.kind == MediaKind.Movie) onOpenMovie(card.id) else onOpenSeries(card.id)
                            },
                        )
                    }
                }
            }
        }
    }
}
