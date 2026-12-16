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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.saveable.rememberSaveable
import app.constellarr.tv.core.api.ExploreRow
import app.constellarr.tv.core.api.Tailored
import kotlinx.coroutines.delay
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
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
import app.constellarr.tv.core.ui.tvDpadTextNavigation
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
    var filter by rememberSaveable { mutableStateOf(ExploreKindFilter.All) }
    var heroIndex by rememberSaveable { mutableIntStateOf(0) }
    var genre by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var returnToPoster by rememberSaveable { mutableStateOf<String?>(null) }
    val term = query.trim()
    var results by remember(signedIn.api, term) { mutableStateOf<ExploreRow?>(null) }
    var searchError by remember(signedIn.api, term) { mutableStateOf<String?>(null) }
    var tailored by remember(signedIn.api) { mutableStateOf<Tailored?>(null) }

    LaunchedEffect(signedIn.api, term) {
        if (term.isEmpty()) return@LaunchedEffect
        delay(350)
        try {
            results = ExploreRow("search", "Search results", DiscoveryApi.search(signedIn.api, term))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            searchError = describeApiError(e)
        }
    }

    val canPersonalize = signedIn.hasPermission(Permissions.LIBRARY_READ)
    LaunchedEffect(signedIn.api, reloadTick, canPersonalize) {
        if (!canPersonalize) {
            tailored = null
            return@LaunchedEffect
        }
        try {
            repeat(20) {
                val response = DiscoveryApi.tailored(signedIn.api)
                tailored = response
                if (!response.refreshing) return@LaunchedEffect
                delay(5_000)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            tailored = null // Optional on older servers and restricted accounts.
        }
    }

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

    if (editing) {
        Dialog(onDismissRequest = { editing = false }) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Column(
                modifier = Modifier.background(ConstellarrColors.Raised).padding(ConstellarrSpace.Lg),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
            ) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it; genre = "" },
                    singleLine = true, placeholder = { Text("Search Explore") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { editing = false }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus)
                        .tvDpadTextNavigation(LocalFocusManager.current),
                )
                TvPrimaryButton("Show results", { editing = false })
            }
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
            val rows = data?.rows.orEmpty()
            val allRows = if (term.isEmpty()) rows else listOfNotNull(results)
            val genres = remember(allRows, genre) {
                (allRows.flatMap { row -> row.cards.flatMap { it.genres } } + genre).filter { it.isNotBlank() }.distinct().sorted()
            }
            val filteredRows = remember(allRows, filter, genre, tailored, term) {
                if (term.isEmpty() && genre.isEmpty() && filter == ExploreKindFilter.All) curateExplore(rows, tailored)
                else filterExploreRows(allRows, filter, genre)
            }
            val featured = remember(rows, term, genre, filter) {
                if (term.isEmpty() && genre.isEmpty() && filter == ExploreKindFilter.All) pickFeaturedCards(rows) else emptyList()
            }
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
                                val inLib = active.libraryShortcut(signedIn) != null
                                TvPrimaryButton(
                                    label = if (inLib) "Open in library" else "View title",
                                    icon = if (inLib) Icons.Rounded.PlayArrow else Icons.Rounded.AutoAwesome,
                                    onClick = {
                                        openExploreCard(
                                            signedIn = signedIn,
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

                item(key = "explore-query") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                        horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                    ) {
                        TvSecondaryButton(
                            label = if (term.isEmpty()) "Search Explore" else "Search · $term",
                            modifier = Modifier.weight(1f),
                            onClick = { editing = true },
                        )
                        if (term.isNotEmpty()) TvSecondaryButton("Clear", { query = ""; genre = "" })
                    }
                }
                if (genres.isNotEmpty()) item(key = "genres") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = ConstellarrSpace.OverscanHorizontal),
                        horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                    ) {
                        items(listOf("") + genres, key = { it }) { name ->
                            TvFilterChip(name.ifBlank { "All genres" }, genre == name, onClick = { genre = name })
                        }
                    }
                }
                if (term.isNotEmpty() && results == null) {
                    item { Text(searchError ?: "Searching…", modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal)) }
                } else if (term.isEmpty() && allRows.isEmpty() && filteredRows.isEmpty()) {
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
                            title = "No matching titles",
                            message = "Try another title or clear your filters.",
                            actionLabel = "Show all",
                            onAction = {
                                filter = ExploreKindFilter.All
                                query = ""
                                genre = ""
                                heroIndex = 0
                            },
                            modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                        )
                    }
                } else {
                    itemsIndexed(
                        items = filteredRows,
                        key = { _, row -> "rail-${row.id}" },
                    ) { _, row ->
                        val ranked = row.id == "trending-week"
                        val cards = if (ranked) row.cards.take(10) else row.cards
                        TvMediaRail(title = row.title) {
                            itemsIndexed(
                                items = cards,
                                key = { _, card -> "${row.id}-${card.mediaType}-${card.tmdbId}" },
                            ) { cardIndex, card ->
                                val subtitle = card.year?.takeIf { it > 0 }?.toString()
                                    ?: if (card.mediaType == "movie") "Movie" else "Series"
                                val key = "${row.id}-${card.mediaType}-${card.tmdbId}"
                                val focus = remember { FocusRequester() }
                                LaunchedEffect(Unit) {
                                    if (returnToPoster == key) {
                                        focus.requestFocus()
                                        returnToPoster = null
                                    }
                                }
                                TvPosterCard(
                                    modifier = Modifier.focusRequester(focus),
                                    title = card.title,
                                    subtitle = if (row.id == "for-you") card.overview else subtitle,
                                    artwork = resolveArtwork(serverUrl, token, card.poster, 320),
                                    kind = cardMediaKind(card.mediaType),
                                    status = exploreCardStatus(card),
                                    inLibrary = card.libraryStatus == "available",
                                    rating = card.rating.takeIf { it > 0.0 },
                                    progress = if (card.libraryStatus == "downloading") card.progress?.toFloat() else null,
                                    rank = if (ranked) cardIndex + 1 else null,
                                    onClick = {
                                        returnToPoster = key
                                        openExploreCard(
                                            signedIn = signedIn,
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
