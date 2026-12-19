package app.constellarr.tv.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.PlayStart
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.session.SessionDataStore
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.ui.LocalShellFocus
import app.constellarr.tv.core.ui.ShellContentEntry
import app.constellarr.tv.core.ui.awaitContentTurn
import app.constellarr.tv.core.ui.Marquee
import app.constellarr.tv.core.ui.MarqueeActionSheet
import app.constellarr.tv.core.ui.MarqueeOptionSheet
import app.constellarr.tv.core.ui.MarqueePill
import app.constellarr.tv.core.ui.MarqueePosterCard
import app.constellarr.tv.core.ui.MarqueeTab
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.SheetAction
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvLoadingSkeleton
import app.constellarr.tv.core.ui.resolveArtwork

private sealed interface LibrarySheet {
    data object Genre : LibrarySheet
    data object Sort : LibrarySheet
    data class Item(val item: LibraryGridItem) : LibrarySheet
    data class Release(val item: LibraryGridItem) : LibrarySheet
}

private const val GRID_COLUMNS = 8

@Composable
fun LibraryScreen(
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    dataStore: SessionDataStore,
    kind: String,
    onPlay: (PlaybackTarget, Double?) -> Unit,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
) {
    val canReadLibrary = remember(signedIn.user) {
        signedIn.user?.permissions?.contains(Permissions.LIBRARY_READ) == true
    }
    val canWriteLibrary = remember(signedIn.user) {
        signedIn.user?.permissions?.contains(Permissions.LIBRARY_WRITE) == true
    }
    val tab = if (kind == "tv") LibraryTab.Series else LibraryTab.Movies
    val library by dataStore.library.collectAsState()
    val watchState by dataStore.watch.collectAsState()

    var filter by rememberSaveable(kind) { mutableStateOf(LibraryViewFilter.All) }
    var genre by rememberSaveable(kind) { mutableStateOf<String?>(null) }
    var sort by rememberSaveable(kind) { mutableStateOf(LibrarySort.RecentlyAdded) }
    var returnToKey by rememberSaveable(kind) { mutableStateOf<String?>(null) }
    var initialFocusDone by rememberSaveable(kind) { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<LibrarySheet?>(null) }
    val genrePillFocus = remember { FocusRequester() }
    val sortPillFocus = remember { FocusRequester() }
    var sheetOpener by remember { mutableStateOf<FocusRequester?>(null) }
    // A filter sheet hands focus back to the pill that opened it.
    LaunchedEffect(sheet) {
        val opener = sheetOpener
        if (sheet == null && opener != null) {
            withFrameNanos { }
            try {
                opener.requestFocus()
            } catch (_: IllegalStateException) {
                // The pill left the screen.
            }
            sheetOpener = null
        }
    }
    val firstCardFocus = remember { FocusRequester() }
    var firstCardAttached by remember { mutableStateOf(false) }
    var screenHasFocus by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val criteriaKey = "${filter.name}|${genre.orEmpty()}|${sort.name}"
    var appliedCriteria by rememberSaveable(kind) { mutableStateOf(criteriaKey) }

    LaunchedEffect(dataStore, signedIn.user, canReadLibrary) {
        if (signedIn.user != null && canReadLibrary) {
            dataStore.ensureLibraryLoaded()
            dataStore.ensureWatchLoaded()
        }
    }

    LaunchedEffect(criteriaKey) {
        if (appliedCriteria != criteriaKey) {
            appliedCriteria = criteriaKey
            gridState.scrollToItem(0)
        }
    }

    val stateModifier = Modifier
        .fillMaxSize()
        .background(ConstellarrColors.Background)
        .padding(start = Marquee.Edge, end = Marquee.Edge, top = Marquee.TopBarHeight + 16.dp, bottom = ConstellarrSpace.OverscanVertical)

    if (signedIn.user == null) {
        Box(modifier = stateModifier) {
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
        Box(modifier = stateModifier) {
            TvEmptyState(
                title = "Library access denied",
                message = "Your account does not have permission to view the library. Ask an administrator to grant library access.",
            )
        }
        return
    }

    val index = watchState.index
    val gridItems = remember(library.movies, library.series, library.movieCards, library.seriesCards, index, tab) {
        when (tab) {
            LibraryTab.Movies -> {
                val byId = library.movies.associateBy { it.id }
                library.movieCards.mapNotNull { card ->
                    val movie = byId[card.id] ?: return@mapNotNull null
                    val playable = bestFile(movie.files) != null
                    if (!isViewerVisible(card, playable)) return@mapNotNull null
                    LibraryGridItem(card, movie.metadata.imdbId, movie.metadata.genres, playable, index?.lookup(movie.metadata.imdbId))
                }
            }
            LibraryTab.Series -> {
                val byId = library.series.associateBy { it.id }
                library.seriesCards.mapNotNull { card ->
                    val series = byId[card.id] ?: return@mapNotNull null
                    val playable = series.downloaded > 0 || series.episodes.any { usableFiles(it.files).isNotEmpty() }
                    if (!isViewerVisible(card, playable)) return@mapNotNull null
                    LibraryGridItem(
                        card = card,
                        imdbId = series.metadata.imdbId,
                        genres = series.metadata.genres,
                        playable = playable,
                        watch = index?.lookup(series.metadata.imdbId),
                        episodeCount = series.downloaded.takeIf { it > 0 },
                    )
                }
            }
        }
    }
    val counts = remember(gridItems) {
        LibraryViewFilter.entries.associateWith { f -> gridItems.count { matchesViewFilter(it, f) } }
    }
    val genres = remember(gridItems) { libraryGenres(gridItems) }
    val visible = remember(gridItems, filter, genre, sort) { filterLibraryGrid(gridItems, filter, genre, sort) }
    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token
    val noun = if (tab == LibraryTab.Movies) "movies" else "shows"

    // Back from a title: this composition starts with the key of the poster that was opened.
    // Scroll to it, then focus it, even if something else grabbed focus first.
    val pendingReturn = remember { returnToKey }
    val returnRequester = remember { FocusRequester() }
    LaunchedEffect(pendingReturn, visible) {
        val key = pendingReturn ?: return@LaunchedEffect
        val index = visible.indexOfFirst { "${it.card.kind.name}:${it.card.id}" == key }
        if (index < 0) {
            returnToKey = null
            return@LaunchedEffect
        }
        repeat(30) {
            withFrameNanos { }
            if (gridState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                gridState.scrollToItem(index)
                return@repeat
            }
            val ok = try {
                returnRequester.requestFocus()
            } catch (_: IllegalStateException) {
                false
            }
            if (ok) {
                returnToKey = null
                return@LaunchedEffect
            }
        }
        returnToKey = null
    }

    val shellFocus = LocalShellFocus.current
    ShellContentEntry(if (firstCardAttached) firstCardFocus else null)
    LaunchedEffect(firstCardAttached, initialFocusDone, returnToKey) {
        if (firstCardAttached && !initialFocusDone && returnToKey == null) {
            // Opened from the tab bar: focus stays there until the viewer comes down.
            shellFocus.awaitContentTurn()
            withFrameNanos { }
            initialFocusDone = true
            try {
                firstCardFocus.requestFocus()
            } catch (_: IllegalStateException) {
                // The grid changed before focus could land.
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ConstellarrColors.Background)
            .onFocusChanged { screenHasFocus = it.hasFocus }
            // While a Back return is pending, the restorer must not redirect the return focus to the first card.
            .focusRestorer(if (firstCardAttached && returnToKey == null) firstCardFocus else FocusRequester.Default)
            .focusGroup(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = Marquee.Edge - 12.dp, end = Marquee.Edge, top = 72.dp)
                .focusGroup(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            val filters = if (index == null) listOf(LibraryViewFilter.All) else LibraryViewFilter.entries
            filters.forEach { f ->
                MarqueeTab(
                    label = f.label,
                    selected = filter == f,
                    count = if (library.loaded) counts[f] else null,
                    onClick = {
                        initialFocusDone = true
                        filter = f
                    },
                )
            }
            Spacer(Modifier.weight(1f))
            if (genres.isNotEmpty()) {
                MarqueePill(
                    label = genre ?: "All genres",
                    trailingIcon = Icons.Rounded.ExpandMore,
                    onClick = {
                        sheetOpener = genrePillFocus
                        sheet = LibrarySheet.Genre
                    },
                    modifier = Modifier.focusRequester(genrePillFocus),
                )
            }
            Spacer(Modifier.width(5.dp))
            MarqueePill(
                label = sort.label,
                icon = Icons.AutoMirrored.Rounded.Sort,
                onClick = {
                    sheetOpener = sortPillFocus
                    sheet = LibrarySheet.Sort
                },
                modifier = Modifier.focusRequester(sortPillFocus),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 111.dp),
        ) {
            when {
                library.loading && !library.loaded -> Box(Modifier.padding(horizontal = Marquee.Edge)) {
                    TvLoadingSkeleton(showHero = false, railCount = 2)
                }

                library.error != null && !library.loaded -> Box(Modifier.padding(horizontal = Marquee.Edge)) {
                    TvErrorState(
                        title = "Could not load the library",
                        message = library.error ?: "",
                        onRetry = { dataStore.refreshLibrary(silent = false) },
                    )
                }

                visible.isEmpty() -> Box(Modifier.padding(horizontal = Marquee.Edge, vertical = 12.dp)) {
                    if (gridItems.isEmpty()) {
                        TvEmptyState(
                            title = "No $noun to watch yet",
                            message = "When $noun finish downloading, they appear here.",
                        )
                    } else {
                        TvEmptyState(
                            title = "Nothing matches",
                            message = "No $noun match ${listOfNotNull(filter.label.takeIf { filter != LibraryViewFilter.All }, genre).joinToString(" and ")}.",
                            actionLabel = "Show all $noun",
                            onAction = {
                                filter = LibraryViewFilter.All
                                genre = null
                            },
                        )
                    }
                }

                else -> LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(GRID_COLUMNS),
                    contentPadding = PaddingValues(start = Marquee.Edge, end = Marquee.Edge, top = 12.dp, bottom = 70.dp),
                    horizontalArrangement = Arrangement.spacedBy(13.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(
                        visible,
                        key = { _, it -> "${it.card.kind.name}:${it.card.id}" },
                        contentType = { _, _ -> "poster" },
                    ) { position, item ->
                        val card = item.card
                        val cardKey = "${card.kind.name}:${card.id}"
                        if (position == 0) {
                            DisposableEffect(cardKey) {
                                firstCardAttached = true
                                onDispose { firstCardAttached = false }
                            }
                        }
                        val returnModifier = if (pendingReturn == cardKey) Modifier.focusRequester(returnRequester) else Modifier
                        val downloading = card.state == TitleState.Downloading || card.state == TitleState.Importing || card.state == TitleState.Paused
                        val progress = when {
                            downloading -> card.progress?.toFloat()?.div(100f)
                            item.inProgress -> item.watch?.percent?.toFloat()?.div(100f)
                                ?: item.watch?.let { w -> if (w.runtimeSeconds > 0) (w.positionSeconds / w.runtimeSeconds).toFloat() else null }
                            else -> null
                        }
                        MarqueePosterCard(
                            title = card.title,
                            subtitle = listOfNotNull(
                                card.year.takeIf { it > 0 }?.toString(),
                                if (downloading) card.status.label else null,
                            ).joinToString(" · "),
                            poster = resolveArtwork(serverUrl, token, card.poster, 240),
                            kind = card.kind,
                            width = 94.dp,
                            height = 141.dp,
                            watched = item.watched,
                            progress = progress,
                            status = if (downloading) card.status else null,
                            showCaption = true,
                            onFocused = { if (position == 0) initialFocusDone = true },
                            onMenu = { sheet = LibrarySheet.Item(item) },
                            onClick = {
                                returnToKey = cardKey
                                if (card.kind == MediaKind.Movie) onOpenMovie(card.id) else onOpenSeries(card.id)
                            },
                            modifier = Modifier
                                .then(if (position == 0) Modifier.focusRequester(firstCardFocus) else Modifier)
                                .then(returnModifier),
                        )
                    }
                }
            }
        }
    }

    when (val current = sheet) {
        null -> Unit
        LibrarySheet.Genre -> MarqueeOptionSheet(
            title = "Genre",
            options = listOf<Pair<String?, String>>(null to "All genres") + genres.map { it to it },
            selected = genre,
            onSelect = { genre = it },
            onDismiss = { if (sheet === current) sheet = null },
        )

        LibrarySheet.Sort -> MarqueeOptionSheet(
            title = "Sort by",
            options = LibrarySort.entries.map { it to it.label },
            selected = sort,
            onSelect = { sort = it },
            onDismiss = { if (sheet === current) sheet = null },
        )

        is LibrarySheet.Item -> {
            val item = current.item
            val card = item.card
            val isMovie = card.kind == MediaKind.Movie
            val actions = buildList {
                if (isMovie && item.playable) {
                    if (item.inProgress) {
                        add(SheetAction("Resume", { onPlay(PlaybackTarget.Movie(card.id), PlayStart.RESUME) }, icon = Icons.Rounded.PlayArrow))
                        add(SheetAction("Play from beginning", { onPlay(PlaybackTarget.Movie(card.id), PlayStart.BEGINNING) }, icon = Icons.Rounded.Replay))
                    } else {
                        add(SheetAction("Play", { onPlay(PlaybackTarget.Movie(card.id), PlayStart.BEGINNING) }, icon = Icons.Rounded.PlayArrow))
                    }
                }
                add(
                    SheetAction(
                        if (isMovie) "Go to details" else "Go to episodes",
                        {
                            returnToKey = "${card.kind.name}:${card.id}"
                            if (isMovie) onOpenMovie(card.id) else onOpenSeries(card.id)
                        },
                        icon = Icons.AutoMirrored.Rounded.Article,
                    ),
                )
                if (canWriteLibrary && isMovie) {
                    add(SheetAction("Choose release", { sheet = LibrarySheet.Release(item) }, icon = Icons.Rounded.Search, admin = true))
                }
            }
            MarqueeActionSheet(
                title = card.title,
                subtitle = listOfNotNull(card.year.takeIf { it > 0 }?.toString(), card.status.label.takeIf { !item.playable }).joinToString(" · ").ifBlank { null },
                actions = actions,
                onDismiss = { if (sheet === current) sheet = null },
            )
        }

        is LibrarySheet.Release -> ReleasePicker(
            client = signedIn.api,
            id = current.item.card.id,
            label = current.item.card.title,
            target = null,
            onGrabbed = { dataStore.refreshLibrary(silent = true) },
            close = { sheet = null },
        )
    }
}
