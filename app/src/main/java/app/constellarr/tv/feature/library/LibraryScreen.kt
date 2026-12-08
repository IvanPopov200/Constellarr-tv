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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.MoviesApi
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.api.TvApi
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val LIBRARY_POLL_INTERVAL_MS = 15_000L

@Composable
fun LibraryScreen(
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
) {
    val canReadLibrary = remember(signedIn.user) {
        signedIn.user?.permissions?.contains(Permissions.LIBRARY_READ) == true
    }
    val sseConnected by sessionManager.sseConnected.collectAsState()
    val scope = rememberCoroutineScope()

    var selectedTab by rememberSaveable { mutableStateOf(LibraryTab.Movies) }
    var selectedFilter by rememberSaveable { mutableStateOf(LibraryStatusFilter.All) }
    var selectedSort by rememberSaveable { mutableStateOf(LibrarySort.RecentlyAdded) }

    var movies by remember(signedIn.connection) { mutableStateOf<List<Movie>>(emptyList()) }
    var series by remember(signedIn.connection) { mutableStateOf<List<Series>>(emptyList()) }
    var livePercents by remember(signedIn.connection) { mutableStateOf<Map<String, Double>>(emptyMap()) }
    var loaded by remember(signedIn.connection) { mutableStateOf(false) }
    var loading by remember(signedIn.connection) { mutableStateOf(false) }
    var error by remember(signedIn.connection) { mutableStateOf<String?>(null) }

    suspend fun loadLibrary(silent: Boolean) {
        if (!canReadLibrary) return
        if (!silent) {
            loading = true
            error = null
        }
        try {
            coroutineScope {
                val moviesDeferred = async { MoviesApi.listMovies(signedIn.api) }
                val seriesDeferred = async { TvApi.listSeries(signedIn.api) }
                movies = moviesDeferred.await()
                series = seriesDeferred.await()
                loaded = true
                loading = false
                error = null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            loading = false
            error = describeApiError(e)
        }
    }

    suspend fun loadMoviesOnly() {
        if (!canReadLibrary) return
        try {
            movies = MoviesApi.listMovies(signedIn.api)
            loaded = true
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (!loaded) error = describeApiError(e)
        }
    }

    suspend fun loadSeriesOnly() {
        if (!canReadLibrary) return
        try {
            series = TvApi.listSeries(signedIn.api)
            loaded = true
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (!loaded) error = describeApiError(e)
        }
    }

    LaunchedEffect(signedIn.connection, signedIn.user, canReadLibrary) {
        if (signedIn.user != null && canReadLibrary) {
            loadLibrary(silent = false)
        }
    }

    LaunchedEffect(signedIn.connection, signedIn.user, canReadLibrary) {
        if (signedIn.user == null || !canReadLibrary) return@LaunchedEffect
        sessionManager.events.collect { event ->
            when (event) {
                is ServerEvent.Progress -> {
                    livePercents = patchMovieProgress(livePercents, movies, event.transfer)
                }

                is ServerEvent.TopicChanged -> when (event.topic) {
                    "movies" -> launch { loadMoviesOnly() }
                    "tv" -> launch { loadSeriesOnly() }
                    "downloads", "torrents" -> launch { loadLibrary(silent = true) }
                }

                ServerEvent.Resync -> launch { loadLibrary(silent = true) }
                ServerEvent.AccountChanged, ServerEvent.SignedOut -> Unit
            }
        }
    }

    LaunchedEffect(sseConnected, signedIn.connection, signedIn.user, canReadLibrary) {
        if (sseConnected || signedIn.user == null || !canReadLibrary) return@LaunchedEffect
        while (true) {
            delay(LIBRARY_POLL_INTERVAL_MS)
            loadLibrary(silent = true)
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

    val allTabCards = remember(selectedTab, movies, series, livePercents) {
        when (selectedTab) {
            LibraryTab.Movies -> movies.map { movie ->
                movie.toLibraryCard(livePercent = movie.jobId?.let { livePercents[it] })
            }

            LibraryTab.Series -> series.map { it.toLibraryCard() }
        }
    }
    val filterCounts = remember(allTabCards) { countByFilter(allTabCards) }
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
                    count = if (loaded) movies.size else null,
                    onClick = { selectedTab = LibraryTab.Movies },
                )
                TvFilterChip(
                    label = LibraryTab.Series.label,
                    selected = selectedTab == LibraryTab.Series,
                    count = if (loaded) series.size else null,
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
            items(LibraryStatusFilter.entries, key = { it.name }) { filter ->
                TvFilterChip(
                    label = filter.label,
                    selected = selectedFilter == filter,
                    count = if (loaded) filterCounts[filter] else null,
                    onClick = { selectedFilter = filter },
                )
            }
            item(key = "sort-toggle") {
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
                        message = error.orEmpty(),
                        onRetry = { scope.launch { loadLibrary(silent = false) } },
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
                            message = error.orEmpty(),
                            onRetry = { scope.launch { loadLibrary(silent = false) } },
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
                    items(visibleCards, key = { "${it.kind.name}:${it.id}" }) { card ->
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
