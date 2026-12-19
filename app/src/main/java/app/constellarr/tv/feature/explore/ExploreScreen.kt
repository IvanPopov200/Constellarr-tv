package app.constellarr.tv.feature.explore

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.ExploreCard
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.session.SessionDataStore
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.ui.LocalShellFocus
import app.constellarr.tv.core.ui.ShellContentEntry
import app.constellarr.tv.core.ui.awaitContentTurn
import app.constellarr.tv.core.ui.Marquee
import app.constellarr.tv.core.ui.MarqueeActionSheet
import app.constellarr.tv.core.ui.MarqueeBackdrop
import app.constellarr.tv.core.ui.MarqueeOptionSheet
import app.constellarr.tv.core.ui.MarqueePill
import app.constellarr.tv.core.ui.MarqueePosterCard
import app.constellarr.tv.core.ui.MarqueeRow
import app.constellarr.tv.core.ui.MarqueeTab
import app.constellarr.tv.core.ui.MarqueeToastHost
import app.constellarr.tv.core.ui.ProvideTvRowPivotBringIntoViewSpec
import app.constellarr.tv.core.ui.SheetAction
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvLoadingSkeleton
import app.constellarr.tv.core.ui.rememberMarqueeToast
import app.constellarr.tv.core.ui.resolveArtwork
import app.constellarr.tv.feature.common.HeroInfo
import app.constellarr.tv.feature.common.exploreSubject
import app.constellarr.tv.feature.common.rememberHeroPresentation

private sealed interface DiscoverSheet {
    data object Genre : DiscoverSheet
    data class Card(val card: ExploreCard) : DiscoverSheet
    data class Request(val card: ExploreCard) : DiscoverSheet
}

@Composable
fun ExploreScreen(
    signedIn: SessionState.SignedIn,
    dataStore: SessionDataStore,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onOpenExploreTitle: (String, Int) -> Unit,
    onOpenRequests: () -> Unit,
) {
    val allowed = canAccessExplore(signedIn)
    val canReadRequests = signedIn.hasPermission(Permissions.REQUESTS_READ)
    val stateModifier = Modifier
        .fillMaxSize()
        .background(ConstellarrColors.Background)
        .padding(start = Marquee.Edge, end = Marquee.Edge, top = Marquee.TopBarHeight + 16.dp, bottom = ConstellarrSpace.OverscanVertical)

    if (!allowed) {
        Box(modifier = stateModifier) {
            TvEmptyState(
                title = "Discover is not available for this account",
                message = "Your account needs library or request permissions to browse Discover.",
            )
        }
        return
    }

    val exploreState by dataStore.explore.collectAsState()
    val data = exploreState.response
    val loading = exploreState.loading || (!exploreState.loaded && exploreState.error == null)
    val error = exploreState.error

    var filter by rememberSaveable { mutableStateOf(ExploreKindFilter.All) }
    var genre by rememberSaveable { mutableStateOf<String?>(null) }
    var focusedRowId by rememberSaveable { mutableStateOf<String?>(null) }
    var focusedCard by remember { mutableStateOf<ExploreCard?>(null) }
    var initialFocusDone by rememberSaveable { mutableStateOf(false) }
    var screenHasFocus by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<DiscoverSheet?>(null) }
    val genrePillFocus = remember { FocusRequester() }
    var genreSheetOpen by remember { mutableStateOf(false) }
    // The genre sheet hands focus back to its pill.
    LaunchedEffect(sheet) {
        if (sheet == null && genreSheetOpen) {
            withFrameNanos { }
            try {
                genrePillFocus.requestFocus()
            } catch (_: IllegalStateException) {
                // The pill scrolled away.
            }
            genreSheetOpen = false
        }
    }
    val toast = rememberMarqueeToast()

    LaunchedEffect(dataStore, signedIn.user) {
        dataStore.ensureExploreLoaded()
        dataStore.ensureTailoredLoaded()
    }

    val notSetUp = if (data == null) notSetUpReason(error) else null
    when {
        loading && data == null -> {
            Box(modifier = stateModifier) { TvLoadingSkeleton(showHero = true, railCount = 3) }
            return
        }

        notSetUp != null -> {
            Box(modifier = stateModifier) {
                TvEmptyState(
                    title = "Discover is not set up yet",
                    message = notSetUp,
                    actionLabel = if (canReadRequests) "Your requests" else null,
                    onAction = if (canReadRequests) onOpenRequests else null,
                )
            }
            return
        }

        error != null && data == null -> {
            Box(modifier = stateModifier) {
                TvErrorState(
                    title = "Could not load Discover",
                    message = describeApiError(error),
                    onRetry = { dataStore.refreshExplore(silent = false) },
                )
            }
            return
        }
    }

    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token
    val curated = remember(data, exploreState.tailored) { curateExplore(data?.rows.orEmpty(), exploreState.tailored) }
    val genres = remember(curated) { discoverGenres(curated) }
    val rows = remember(curated, filter, genre) { filterDiscoverRows(curated, filter, genre) }
    val defaultCard = rows.firstOrNull()?.cards?.firstOrNull()
    val subject = (focusedCard ?: defaultCard)?.let { card ->
        exploreSubject(card, why = if (focusedRowId == "for-you") card.overview.takeIf { it.isNotBlank() } else null)
    }
    val presentation = rememberHeroPresentation(signedIn.api, serverUrl, token, subject)
    val listState = rememberLazyListState()
    val rowRequesters = remember { HashMap<String, FocusRequester>() }
    fun requesterFor(id: String) = rowRequesters.getOrPut(id) { FocusRequester() }

    // Land on the first row (or the row the viewer came back to), never on the filter pills.
    val shellFocus = LocalShellFocus.current
    ShellContentEntry(
        rows.firstOrNull { it.id == focusedRowId }?.let { requesterFor(it.id) }
            ?: rows.firstOrNull()?.let { requesterFor(it.id) },
    )
    LaunchedEffect(rows.isNotEmpty()) {
        if (rows.isEmpty()) return@LaunchedEffect
        // Opened from the tab bar: focus stays there until the viewer comes down.
        shellFocus.awaitContentTurn()
        if (initialFocusDone && screenHasFocus) return@LaunchedEffect
        repeat(20) {
            withFrameNanos { }
            val target = rows.indexOfFirst { it.id == focusedRowId }.takeIf { it >= 0 } ?: 0
            val listIndex = target + 1
            if (listState.firstVisibleItemIndex != listIndex) {
                listState.scrollToItem(listIndex)
                withFrameNanos { }
            }
            val ok = try {
                requesterFor(rows[target].id).requestFocus()
            } catch (_: IllegalStateException) {
                false
            }
            if (ok) {
                initialFocusDone = true
                return@LaunchedEffect
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { screenHasFocus = it.hasFocus },
    ) {
        MarqueeBackdrop(art = presentation.art)
        HeroInfo(
            presentation = presentation,
            synopsisLines = if (presentation.subject?.context != null) 2 else 3,
            modifier = Modifier
                .padding(start = Marquee.Edge, top = Marquee.HeroTop)
                .width(500.dp),
        )

        ProvideTvRowPivotBringIntoViewSpec(pivot = 38.dp) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = 260.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = Marquee.RowsTop)
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(0f to Color.Transparent, (15.dp.toPx() / size.height) to Color.Black),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                    .focusGroup(),
            ) {
                item(key = "discover-controls", contentType = "controls") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = Marquee.Edge - 12.dp, end = Marquee.Edge, top = 14.dp, bottom = 14.dp)
                            .focusGroup(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        ExploreKindFilter.entries.forEach { kind ->
                            MarqueeTab(
                                label = if (kind == ExploreKindFilter.Tv) "Shows" else kind.label,
                                selected = filter == kind,
                                onClick = { filter = kind },
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        if (genres.isNotEmpty()) {
                            MarqueePill(
                                label = genre ?: "All genres",
                                trailingIcon = Icons.Rounded.ExpandMore,
                                onClick = {
                                    genreSheetOpen = true
                                    sheet = DiscoverSheet.Genre
                                },
                                modifier = Modifier.focusRequester(genrePillFocus),
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        if (canReadRequests) {
                            MarqueePill(label = "Requests", icon = Icons.Rounded.Inbox, onClick = onOpenRequests)
                        }
                    }
                }

                if (rows.isEmpty()) {
                    item(key = "discover-empty") {
                        TvEmptyState(
                            title = "Nothing matches",
                            message = "No titles match ${listOfNotNull(filter.label.takeIf { filter != ExploreKindFilter.All }, genre).joinToString(" and ")}.",
                            actionLabel = "Show everything",
                            onAction = {
                                filter = ExploreKindFilter.All
                                genre = null
                            },
                            modifier = Modifier.padding(horizontal = Marquee.Edge, vertical = 12.dp),
                        )
                    }
                }

                items(rows, key = { "row:${it.id}" }, contentType = { "poster-row" }) { row ->
                    MarqueeRow(title = row.title, focusRequester = requesterFor(row.id)) {
                        items(row.cards, key = { "${row.id}:${it.mediaType}:${it.tmdbId}" }, contentType = { "poster" }) { card ->
                            val inLibrary = card.libraryStatus == "available"
                            MarqueePosterCard(
                                title = card.title,
                                poster = resolveArtwork(serverUrl, token, card.poster, 240),
                                kind = cardMediaKind(card.mediaType),
                                badge = if (inLibrary) "In library" else null,
                                status = if (inLibrary) null else exploreCardStatus(card)?.takeIf { card.requestStatus != null || card.libraryStatus != null },
                                progress = if (card.libraryStatus == "downloading") card.progress?.toFloat()?.div(100f) else null,
                                onFocused = {
                                    focusedRowId = row.id
                                    focusedCard = card
                                },
                                onMenu = { sheet = DiscoverSheet.Card(card) },
                                onClick = { openExploreCard(signedIn, card, onOpenMovie, onOpenSeries, onOpenExploreTitle) },
                            )
                        }
                    }
                }
            }
        }
        MarqueeToastHost(toast)
    }

    when (val current = sheet) {
        null -> Unit
        DiscoverSheet.Genre -> MarqueeOptionSheet(
            title = "Genre",
            options = listOf<Pair<String?, String>>(null to "All genres") + genres.map { it to it },
            selected = genre,
            onSelect = { genre = it },
            onDismiss = { if (sheet === current) sheet = null },
        )

        is DiscoverSheet.Card -> {
            val card = current.card
            MarqueeActionSheet(
                title = card.title,
                subtitle = exploreCardStatus(card)?.label,
                actions = buildList {
                    add(
                        SheetAction(
                            "Go to details",
                            { openExploreCard(signedIn, card, onOpenMovie, onOpenSeries, onOpenExploreTitle) },
                            icon = Icons.AutoMirrored.Rounded.Article,
                        ),
                    )
                    if (card.canRequest(signedIn)) add(SheetAction("Request", { sheet = DiscoverSheet.Request(card) }, icon = Icons.Rounded.Add))
                },
                onDismiss = { if (sheet === current) sheet = null },
            )
        }

        is DiscoverSheet.Request -> ExploreRequestSheet(
            signedIn = signedIn,
            card = current.card,
            onRequested = {
                sheet = null
                toast.show("Requested ${current.card.title}. It shows up in your library when it is ready.")
                dataStore.refreshExplore(silent = true)
            },
            onDismiss = { sheet = null },
        )
    }
}
