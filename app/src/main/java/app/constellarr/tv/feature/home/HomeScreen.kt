package app.constellarr.tv.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.ExploreCard
import app.constellarr.tv.core.api.JellyfinBrowseApi
import app.constellarr.tv.core.api.JellyfinHomeItem
import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.PlayStart
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.api.TvTarget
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
import app.constellarr.tv.core.ui.MarqueeBackdrop
import app.constellarr.tv.core.ui.MarqueeLandscapeCard
import app.constellarr.tv.core.ui.MarqueePosterCard
import app.constellarr.tv.core.ui.MarqueeRow
import app.constellarr.tv.core.ui.MarqueeSeeAllTile
import app.constellarr.tv.core.ui.MarqueeToastHost
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.ProvideTvRowPivotBringIntoViewSpec
import app.constellarr.tv.core.ui.SheetAction
import app.constellarr.tv.core.ui.StatusTone
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvLoadingSkeleton
import app.constellarr.tv.core.ui.color
import app.constellarr.tv.core.ui.formatSpeed
import app.constellarr.tv.core.ui.rememberMarqueeToast
import app.constellarr.tv.core.ui.resolveArtwork
import app.constellarr.tv.core.session.rememberTitleArt
import app.constellarr.tv.feature.common.HeroInfo
import app.constellarr.tv.feature.common.cardBackdropSrc
import app.constellarr.tv.feature.common.HeroSubject
import app.constellarr.tv.feature.common.exploreSubject
import app.constellarr.tv.feature.common.jellyfinSubject
import app.constellarr.tv.feature.common.movieSubject
import app.constellarr.tv.feature.common.rememberHeroPresentation
import app.constellarr.tv.feature.common.seriesSubject
import app.constellarr.tv.feature.explore.ExploreRequestSheet
import app.constellarr.tv.feature.explore.canRequest
import app.constellarr.tv.feature.explore.curateExplore
import app.constellarr.tv.feature.explore.describeApiError
import app.constellarr.tv.feature.explore.exploreCardStatus
import app.constellarr.tv.feature.explore.openExploreCard
import app.constellarr.tv.feature.library.ReleasePicker
import app.constellarr.tv.feature.library.bestFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A Continue watching card: an in-progress title, or the next episode of a show. */
@Immutable
internal data class ContinueEntry(val item: JellyfinHomeItem, val nextUp: Boolean)

/** Merges Next up into Continue watching, so one row answers "what do I watch now?". */
internal fun mergeContinueWatching(
    continueWatching: List<JellyfinHomeItem>,
    nextUp: List<JellyfinHomeItem>,
): List<ContinueEntry> {
    val seen = HashSet<String>()
    val inProgressSeries = continueWatching.mapNotNull { jellyfinSeriesId(it) }.toSet()
    return buildList {
        continueWatching.forEach { if (seen.add(it.id)) add(ContinueEntry(it, nextUp = false)) }
        nextUp.forEach { item ->
            // A show already in progress is represented by its current episode.
            val series = jellyfinSeriesId(item)
            if (series != null && series in inProgressSeries) return@forEach
            if (seen.add(item.id)) add(ContinueEntry(item, nextUp = true))
        }
    }
}

/**
 * The public Jellyfin backdrop for a home item, derived from its poster address: movies carry their
 * own image, episodes carry their series' image. Jellyfin serves item images without a token.
 */
internal fun jellyfinBackdropUrl(image: String, width: Int): String? {
    val marker = "/Images/Primary"
    val index = image.indexOf(marker)
    if (index <= 0 || !(image.startsWith("https://") || image.startsWith("http://"))) return null
    return image.substring(0, index) + "/Images/Backdrop?fillWidth=$width&quality=85"
}

private sealed interface HomeSheet {
    data class Continue(val entry: ContinueEntry) : HomeSheet
    data class Recent(val card: RecentLibraryCard) : HomeSheet
    data class Explore(val card: ExploreCard) : HomeSheet
    data class Request(val card: ExploreCard) : HomeSheet
    data class Release(val id: String, val label: String, val target: TvTarget?) : HomeSheet
}

/** What has focus on Home; the hero re-resolves it whenever library data changes. */
private sealed interface HomeFocus {
    data class Continue(val entry: ContinueEntry) : HomeFocus
    data class Recent(val card: RecentLibraryCard) : HomeFocus
    data class Explore(val card: ExploreCard, val why: String?) : HomeFocus
    data class Custom(val subject: HeroSubject) : HomeFocus
}

private val RowKeys = listOf("cw", "recent", "trending", "picks", "downloading", "tonight")
private const val ROW_PIVOT_DP = 38

@Composable
fun HomeScreen(
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    dataStore: SessionDataStore,
    onPlay: (PlaybackTarget, Double?) -> Unit,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onOpenExploreTitle: (String, Int) -> Unit,
    onNavigateLibrary: (String) -> Unit,
    onNavigateExplore: () -> Unit,
    onNavigateDownloads: () -> Unit,
) {
    val permissions = remember(signedIn.user) { HomePermissions.fromUser(signedIn.user) }
    val library by dataStore.library.collectAsState()
    val jellyfin by dataStore.jellyfin.collectAsState()
    val explore by dataStore.explore.collectAsState()
    val downloads by dataStore.downloads.collectAsState()
    val alerts by dataStore.alerts.collectAsState()
    val watchState by dataStore.watch.collectAsState()
    val canWriteLibrary = signedIn.user?.permissions?.contains(Permissions.LIBRARY_WRITE) == true

    LaunchedEffect(dataStore, signedIn.user, permissions) {
        if (signedIn.user != null && permissions.hasAnySection) {
            dataStore.ensureHomeLoaded()
            if (permissions.canReadLibrary) dataStore.ensureTailoredLoaded()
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
                TvLoadingSkeleton(showHero = true, railCount = 2)
            }
        }
        return
    }

    if (!permissions.hasAnySection) {
        Box(modifier = stateModifier) {
            TvEmptyState(
                title = "No Home access",
                message = "Your account does not have permission to view the library, downloads, or system alerts. Ask an administrator to check your role.",
            )
        }
        return
    }

    val curatedRows = remember(explore.response, explore.tailored) {
        curateExplore(explore.response?.rows.orEmpty(), explore.tailored)
    }
    val trending = remember(curatedRows) { curatedRows.firstOrNull { it.id == "trending-week" }?.cards.orEmpty() }
    val picks = remember(curatedRows) { curatedRows.firstOrNull { it.id == "for-you" }?.cards.orEmpty() }
    val exploreError = remember(explore.error) {
        val err = explore.error ?: return@remember null
        if (isExploreUnavailableError(err)) null else describeApiError(err)
    }
    val exploreLoadedForHome = explore.loaded || (explore.error != null && isExploreUnavailableError(explore.error!!))

    val moviesById = remember(library.movies) { library.movies.associateBy { it.id } }
    val seriesById = remember(library.series) { library.series.associateBy { it.id } }
    val continueEntries = remember(jellyfin.rows) {
        mergeContinueWatching(jellyfin.rows.continueWatching, jellyfin.rows.nextUp)
    }
    val recentlyAdded = library.recentlyAdded
    val activeTransfers = downloads.activeTransfers

    val hasAnyContent = continueEntries.isNotEmpty() || recentlyAdded.isNotEmpty() ||
        activeTransfers.isNotEmpty() || trending.isNotEmpty() || picks.isNotEmpty()

    val anyPermittedLoading = (permissions.canReadLibrary && (jellyfin.loading || library.loading || explore.loading)) ||
        (permissions.canReadDownloads && downloads.loading) ||
        (permissions.canReadMonitoring && alerts.loading)
    val anyPermittedLoaded = (permissions.canReadLibrary && (jellyfin.loaded || library.loaded || exploreLoadedForHome)) ||
        (permissions.canReadDownloads && downloads.loaded) ||
        (permissions.canReadMonitoring && alerts.loaded)

    if (!hasAnyContent && anyPermittedLoading && !anyPermittedLoaded) {
        Box(modifier = stateModifier) { TvLoadingSkeleton(showHero = true, railCount = 2) }
        return
    }

    val firstError = listOfNotNull(
        if (permissions.canReadLibrary) library.error else null,
        if (permissions.canReadLibrary) jellyfin.error else null,
        if (permissions.canReadDownloads) downloads.error else null,
        if (permissions.canReadLibrary) exploreError else null,
        if (permissions.canReadMonitoring) alerts.error else null,
    ).firstOrNull()

    if (!hasAnyContent && firstError != null) {
        Box(modifier = stateModifier) {
            TvErrorState(
                title = "Could not load Home",
                message = firstError,
                onRetry = { dataStore.refreshHome(silent = false) },
            )
        }
        return
    }

    if (!hasAnyContent && !anyPermittedLoading) {
        Box(modifier = stateModifier) {
            TvEmptyState(
                title = "Nothing here yet",
                message = "Titles you add to your library or start watching in Jellyfin will appear here.",
                actionLabel = if (permissions.canReadLibrary) "Discover titles" else null,
                onAction = if (permissions.canReadLibrary) onNavigateExplore else null,
            )
        }
        return
    }

    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token
    val scope = rememberCoroutineScope()
    val toast = rememberMarqueeToast()
    var sheet by remember { mutableStateOf<HomeSheet?>(null) }
    var focused by remember { mutableStateOf<HomeFocus?>(null) }
    var focusedRow by rememberSaveable { mutableStateOf("cw") }
    var initialFocusDone by rememberSaveable { mutableStateOf(false) }
    var homeHasFocus by remember { mutableStateOf(false) }
    val rowRequesters = remember { RowKeys.associateWith { FocusRequester() } }
    // After "Mark as watched" or "Remove" the focused card leaves the row; focus moves to its neighbour.
    var refocusRow by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(continueEntries) {
        val row = refocusRow ?: return@LaunchedEffect
        repeat(10) {
            withFrameNanos { }
            val ok = try {
                rowRequesters[row]?.requestFocus() == true
            } catch (_: IllegalStateException) {
                false
            }
            if (ok) {
                refocusRow = null
                return@LaunchedEffect
            }
        }
        refocusRow = null
    }

    fun subjectFor(entry: ContinueEntry): HeroSubject {
        val item = entry.item
        val movie = if (item.mediaType == "movie") item.libraryId?.let { moviesById[it] } else null
        val series = if (item.mediaType != "movie") jellyfinSeriesId(item)?.let { seriesById[it] } else null
        return jellyfinSubject(item, movie, series, entry.nextUp)
            .copy(backdrop = jellyfinBackdropUrl(item.image, 1280))
    }

    fun subjectFor(card: RecentLibraryCard): HeroSubject {
        val movie: Movie? = if (card.kind == MediaKind.Movie) moviesById[card.id] else null
        val series: Series? = if (card.kind != MediaKind.Movie) seriesById[card.id] else null
        return when {
            movie != null -> movieSubject(movie, watchState.index?.lookup(movie.metadata.imdbId))
            series != null -> seriesSubject(series)
            else -> HeroSubject(key = card.key, title = card.title, mediaType = if (card.kind == MediaKind.Movie) "movie" else "tv", poster = card.poster)
        }
    }

    val focusedSubject = remember(focused, moviesById, seriesById, watchState) {
        when (val f = focused) {
            null -> null
            is HomeFocus.Continue -> subjectFor(f.entry)
            is HomeFocus.Recent -> subjectFor(f.card)
            is HomeFocus.Explore -> exploreSubject(f.card, f.why)
            is HomeFocus.Custom -> f.subject
        }
    }
    val defaultSubject = remember(continueEntries, recentlyAdded, trending, moviesById, seriesById, watchState) {
        continueEntries.firstOrNull()?.let { subjectFor(it) }
            ?: recentlyAdded.firstOrNull()?.let { subjectFor(it) }
            ?: trending.firstOrNull()?.let { exploreSubject(it) }
    }
    val presentation = rememberHeroPresentation(signedIn.api, serverUrl, token, focusedSubject ?: defaultSubject)
    val hasRows = hasAnyContent

    // The rows in display order; the focus logic below scrolls to a row before focusing it,
    // because a row that is off-screen in the lazy list cannot take focus.
    val presentRows = buildList {
        if (continueEntries.isNotEmpty()) add("cw")
        if (recentlyAdded.isNotEmpty()) add("recent")
        if (trending.isNotEmpty()) add("trending")
        if (picks.isNotEmpty()) add("picks")
        if (activeTransfers.isNotEmpty()) add("downloading")
        if (permissions.canReadLibrary) add("tonight")
    }
    val listState = rememberLazyListState()

    // First visit: land on the first row once Continue watching and the library have answered.
    // Coming back from a title: land on the row the viewer left.
    val primaryReady = !permissions.canReadLibrary ||
        ((jellyfin.loaded || jellyfin.error != null) && (library.loaded || library.error != null))
    val shellFocus = LocalShellFocus.current
    val entryRow = focusedRow.takeIf { it in presentRows }
        ?: presentRows.firstOrNull { it != "tonight" }
        ?: presentRows.firstOrNull()
    ShellContentEntry(entryRow?.let { rowRequesters.getValue(it) })
    LaunchedEffect(primaryReady, hasRows) {
        if (!primaryReady || !hasRows) return@LaunchedEffect
        // Opened from the tab bar: focus stays there until the viewer comes down.
        shellFocus.awaitContentTurn()
        if (initialFocusDone && homeHasFocus) return@LaunchedEffect
        repeat(20) {
            withFrameNanos { }
            val target = focusedRow.takeIf { it in presentRows }
                ?: presentRows.firstOrNull { it != "tonight" }
                ?: presentRows.firstOrNull()
                ?: return@LaunchedEffect
            val index = presentRows.indexOf(target)
            if (listState.firstVisibleItemIndex != index || listState.firstVisibleItemScrollOffset != 0) {
                listState.scrollToItem(index)
                withFrameNanos { }
            }
            val ok = try {
                rowRequesters.getValue(target).requestFocus()
            } catch (_: IllegalStateException) {
                false
            }
            if (ok) {
                initialFocusDone = true
                return@LaunchedEffect
            }
        }
    }

    fun rowFocused(key: String, target: HomeFocus) {
        focusedRow = key
        focused = target
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { homeHasFocus = it.hasFocus },
    ) {
        MarqueeBackdrop(art = presentation.art)

        HeroInfo(
            presentation = presentation,
            synopsisLines = if (presentation.subject?.context != null) 2 else 3,
            modifier = Modifier
                .padding(start = Marquee.Edge, top = Marquee.HeroTop)
                .width(500.dp),
        )

        val alertBanner = remember(alerts.firingAlerts, permissions.canReadDownloads) {
            buildAlertBanner(alerts.firingAlerts, permissions.canReadDownloads)
        }
        if (alertBanner != null) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = Marquee.TopBarHeight + 6.dp, end = Marquee.Edge)
                    .clip(RoundedCornerShape(6.dp))
                    .background(ConstellarrColors.Raised.copy(alpha = 0.9f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(alertBanner.tone.color()),
                )
                Text(
                    "  ${alertBanner.title}",
                    style = Marquee.SubCaption.copy(color = ConstellarrColors.Foreground, fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(260.dp),
                )
            }
        }

        ProvideTvRowPivotBringIntoViewSpec(pivot = ROW_PIVOT_DP.dp) {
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
                            brush = Brush.verticalGradient(
                                0f to Color.Transparent,
                                (15.dp.toPx() / size.height) to Color.Black,
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                    .focusGroup(),
            ) {
                if (continueEntries.isNotEmpty()) {
                    item(key = "cw", contentType = "landscape-row") {
                        MarqueeRow(
                            title = "Continue watching",
                            hints = listOf("OK" to "Play", "☰" to "More options"),
                            focusRequester = rowRequesters.getValue("cw"),
                        ) {
                            items(continueEntries, key = { "cw:${it.item.id}" }, contentType = { "landscape" }) { entry ->
                                val item = entry.item
                                val target = jellyfinPlaybackTarget(item)
                                val cardSubject = remember(entry, moviesById, seriesById) { subjectFor(entry) }
                                val cardArt by rememberTitleArt(signedIn.api, cardSubject.mediaType, cardSubject.imdbId)
                                val tmdbBackdrop = cardArt?.backdrop?.takeIf { it.isNotBlank() }
                                MarqueeLandscapeCard(
                                    title = item.title,
                                    image = if (tmdbBackdrop != null) {
                                        resolveArtwork(serverUrl, token, cardBackdropSrc(tmdbBackdrop), 640)
                                    } else {
                                        jellyfinBackdropUrl(item.image, 640)?.let { resolveArtwork(serverUrl, token, it, 640) }
                                    },
                                    fallbackPoster = resolveArtwork(serverUrl, token, item.image, 200),
                                    kind = if (item.mediaType == "movie") MediaKind.Movie else MediaKind.Tv,
                                    progress = if (entry.nextUp) null else jellyfinWatchedPercent(item)?.div(100f),
                                    tag = if (entry.nextUp) "Next episode" else null,
                                    onFocused = { rowFocused("cw", HomeFocus.Continue(entry)) },
                                    onMenu = { sheet = HomeSheet.Continue(entry) },
                                    onClick = {
                                        if (target != null) {
                                            onPlay(target, PlayStart.RESUME)
                                        } else {
                                            jellyfinSeriesId(item)?.let(onOpenSeries)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                if (recentlyAdded.isNotEmpty()) {
                    item(key = "recent", contentType = "poster-row") {
                        MarqueeRow(
                            title = "Recently added",
                            focusRequester = rowRequesters.getValue("recent"),
                        ) {
                            items(recentlyAdded, key = { "recent:${it.key}" }, contentType = { "poster" }) { card ->
                                val movie = if (card.kind == MediaKind.Movie) moviesById[card.id] else null
                                val watched = movie?.let { watchState.index?.lookup(it.metadata.imdbId)?.played } == true
                                MarqueePosterCard(
                                    title = card.title,
                                    poster = resolveArtwork(serverUrl, token, card.poster, 240),
                                    kind = card.kind,
                                    watched = watched,
                                    progress = card.progress?.div(100f),
                                    onFocused = { rowFocused("recent", HomeFocus.Recent(card)) },
                                    onMenu = { sheet = HomeSheet.Recent(card) },
                                    onClick = { if (card.kind == MediaKind.Movie) onOpenMovie(card.id) else onOpenSeries(card.id) },
                                )
                            }
                            item(key = "recent:all", contentType = "see-all") {
                                MarqueeSeeAllTile(
                                    label = "See all ${library.movies.size + library.series.size}",
                                    onClick = { onNavigateLibrary("movie") },
                                )
                            }
                        }
                    }
                }

                exploreRowItem(
                    key = "trending",
                    title = "Trending this week",
                    cards = trending,
                    requester = rowRequesters.getValue("trending"),
                    serverUrl = serverUrl,
                    token = token,
                    onFocused = { card -> rowFocused("trending", HomeFocus.Explore(card, null)) },
                    onMenu = { sheet = HomeSheet.Explore(it) },
                    onOpen = { openExploreCard(signedIn, it, onOpenMovie, onOpenSeries, onOpenExploreTitle) },
                )

                exploreRowItem(
                    key = "picks",
                    title = "Picked for you",
                    cards = picks,
                    requester = rowRequesters.getValue("picks"),
                    serverUrl = serverUrl,
                    token = token,
                    onFocused = { card -> rowFocused("picks", HomeFocus.Explore(card, card.overview.takeIf { it.isNotBlank() })) },
                    onMenu = { sheet = HomeSheet.Explore(it) },
                    onOpen = { openExploreCard(signedIn, it, onOpenMovie, onOpenSeries, onOpenExploreTitle) },
                )

                if (activeTransfers.isNotEmpty()) {
                    item(key = "downloading", contentType = "landscape-row") {
                        MarqueeRow(
                            title = "Downloading",
                            focusRequester = rowRequesters.getValue("downloading"),
                        ) {
                            items(activeTransfers, key = { "dl:${it.key}" }, contentType = { "transfer" }) { transfer ->
                                val detail = listOfNotNull(
                                    transfer.status.label,
                                    transfer.bytesPerSecond.takeIf { it > 0 }?.let { formatSpeed(it.toDouble()) },
                                ).joinToString(" · ")
                                MarqueeLandscapeCard(
                                    title = transfer.title,
                                    image = resolveArtwork(serverUrl, token, transfer.poster, 320),
                                    kind = transfer.kind ?: MediaKind.Movie,
                                    dimmed = true,
                                    progress = (transfer.percent / 100f).takeIf { it > 0f },
                                    overlay = {
                                        Column(
                                            modifier = Modifier
                                                .align(Alignment.BottomStart)
                                                .fillMaxWidth()
                                                .padding(start = 10.dp, end = 10.dp, bottom = 16.dp),
                                        ) {
                                            Text(transfer.title, style = Marquee.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                detail,
                                                style = Marquee.SubCaption.copy(color = transfer.status.tone.color().takeIf { transfer.status.tone != StatusTone.Neutral } ?: Marquee.Meta),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    },
                                    onFocused = {
                                        rowFocused(
                                            "downloading",
                                            HomeFocus.Custom(HeroSubject(
                                                key = "dl:${transfer.key}",
                                                title = transfer.title,
                                                mediaType = if (transfer.kind == MediaKind.Tv) "tv" else "movie",
                                                poster = transfer.poster,
                                                meta = listOf(detail),
                                            )),
                                        )
                                    },
                                    onClick = onNavigateDownloads,
                                )
                            }
                        }
                    }
                }

                if (permissions.canReadLibrary) {
                    item(key = "tonight", contentType = "tonight") {
                        Box(Modifier.focusRequester(rowRequesters.getValue("tonight"))) {
                            WatchTonight(
                                signedIn = signedIn,
                                dataStore = dataStore,
                                openMovie = onOpenMovie,
                                openSeries = onOpenSeries,
                                onFocusSubject = { rowFocused("tonight", HomeFocus.Custom(it)) },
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
        is HomeSheet.Continue -> {
            val item = current.entry.item
            val target = jellyfinPlaybackTarget(item)
            val isMovie = item.mediaType == "movie"
            val code = if (!isMovie && item.season != null && item.episode != null) "S${item.season} · E${item.episode}" else null
            val seriesId = jellyfinSeriesId(item)
            val actions = buildList {
                if (target != null) {
                    val resumable = !current.entry.nextUp && (item.progress ?: 0.0) > 0.0
                    add(
                        SheetAction(
                            label = when {
                                resumable -> "Resume"
                                code != null -> "Play $code"
                                else -> "Play"
                            },
                            icon = Icons.Rounded.PlayArrow,
                            onClick = { onPlay(target, PlayStart.RESUME) },
                        ),
                    )
                    if (resumable) {
                        add(SheetAction("Play from beginning", { onPlay(target, PlayStart.BEGINNING) }, icon = Icons.Rounded.Replay))
                    }
                }
                when {
                    isMovie && item.libraryId != null -> add(SheetAction("Go to details", { onOpenMovie(item.libraryId) }, icon = Icons.AutoMirrored.Rounded.Article))
                    seriesId != null -> add(SheetAction("Go to series", { onOpenSeries(seriesId) }, icon = Icons.AutoMirrored.Rounded.Article))
                }
                add(
                    SheetAction("Mark as watched", icon = Icons.Rounded.Check, onClick = {
                        scope.launch {
                            try {
                                JellyfinBrowseApi.markWatched(signedIn.api, item.id)
                                toast.show("Marked ${item.title} as watched.")
                                refocusRow = "cw"
                                dataStore.refreshAfterPlayback()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                toast.show("Could not mark as watched. ${describeApiError(e)}")
                            }
                        }
                    }),
                )
                if (!current.entry.nextUp) {
                    add(
                        SheetAction("Remove from Continue watching", icon = Icons.Rounded.RemoveCircleOutline, onClick = {
                            scope.launch {
                                try {
                                    JellyfinBrowseApi.clearResumePoint(signedIn.api, item.id)
                                    toast.show("Removed ${item.title} from Continue watching.")
                                    refocusRow = "cw"
                                    dataStore.refreshAfterPlayback()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Throwable) {
                                    toast.show("Could not remove it. ${describeApiError(e)}")
                                }
                            }
                        }),
                    )
                }
                if (canWriteLibrary) {
                    if (isMovie && item.libraryId != null) {
                        add(SheetAction("Choose release", { sheet = HomeSheet.Release(item.libraryId, item.title, null) }, icon = Icons.Rounded.Search, admin = true))
                    } else if (seriesId != null && item.season != null && item.episode != null) {
                        add(
                            SheetAction(
                                "Choose release for $code",
                                { sheet = HomeSheet.Release(seriesId, "${item.title} · $code", TvTarget(item.season, item.episode)) },
                                icon = Icons.Rounded.Search,
                                admin = true,
                            ),
                        )
                    }
                }
            }
            MarqueeActionSheet(
                title = item.title,
                subtitle = listOfNotNull(code, item.episodeTitle?.takeIf { it.isNotBlank() }).joinToString(" · ").ifBlank { null },
                actions = actions,
                onDismiss = { if (sheet === current) sheet = null },
            )
        }

        is HomeSheet.Recent -> {
            val card = current.card
            val movie = if (card.kind == MediaKind.Movie) moviesById[card.id] else null
            val playable = movie != null && bestFile(movie.files) != null
            val actions = buildList {
                if (playable) add(SheetAction("Play", { onPlay(PlaybackTarget.Movie(card.id), PlayStart.ASK) }, icon = Icons.Rounded.PlayArrow))
                add(
                    SheetAction(
                        "Go to details",
                        { if (card.kind == MediaKind.Movie) onOpenMovie(card.id) else onOpenSeries(card.id) },
                        icon = Icons.AutoMirrored.Rounded.Article,
                    ),
                )
                if (canWriteLibrary && card.kind == MediaKind.Movie) {
                    add(SheetAction("Choose release", { sheet = HomeSheet.Release(card.id, card.title, null) }, icon = Icons.Rounded.Search, admin = true))
                }
            }
            MarqueeActionSheet(
                title = card.title,
                subtitle = card.meta.takeIf { it.isNotBlank() },
                actions = actions,
                onDismiss = { if (sheet === current) sheet = null },
            )
        }

        is HomeSheet.Explore -> {
            val card = current.card
            val actions = buildList {
                add(
                    SheetAction(
                        "Go to details",
                        { openExploreCard(signedIn, card, onOpenMovie, onOpenSeries, onOpenExploreTitle) },
                        icon = Icons.AutoMirrored.Rounded.Article,
                    ),
                )
                if (card.canRequest(signedIn)) {
                    add(SheetAction("Request", { sheet = HomeSheet.Request(card) }, icon = Icons.Rounded.Add))
                }
            }
            MarqueeActionSheet(
                title = card.title,
                subtitle = exploreCardStatus(card)?.label,
                actions = actions,
                onDismiss = { if (sheet === current) sheet = null },
            )
        }

        is HomeSheet.Request -> ExploreRequestSheet(
            signedIn = signedIn,
            card = current.card,
            onRequested = {
                sheet = null
                toast.show("Requested ${current.card.title}. It shows up in your library when it is ready.")
                dataStore.refreshExplore(silent = true)
            },
            onDismiss = { sheet = null },
        )

        is HomeSheet.Release -> ReleasePicker(
            client = signedIn.api,
            id = current.id,
            label = current.label,
            target = current.target,
            onGrabbed = { dataStore.refreshHome(silent = true) },
            close = { sheet = null },
        )
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.exploreRowItem(
    key: String,
    title: String,
    cards: List<ExploreCard>,
    requester: FocusRequester,
    serverUrl: String,
    token: String,
    onFocused: (ExploreCard) -> Unit,
    onMenu: (ExploreCard) -> Unit,
    onOpen: (ExploreCard) -> Unit,
) {
    if (cards.isEmpty()) return
    item(key = key, contentType = "poster-row") {
        MarqueeRow(title = title, focusRequester = requester) {
            items(cards, key = { "$key:${it.mediaType}:${it.tmdbId}" }, contentType = { "poster" }) { card ->
                val inLibrary = card.libraryStatus == "available"
                MarqueePosterCard(
                    title = card.title,
                    poster = resolveArtwork(serverUrl, token, card.poster, 240),
                    kind = if (card.mediaType == "movie") MediaKind.Movie else MediaKind.Tv,
                    badge = if (inLibrary) "In library" else null,
                    status = if (inLibrary) null else exploreCardStatus(card)?.takeIf { card.requestStatus != null || card.libraryStatus != null },
                    progress = if (card.libraryStatus == "downloading") card.progress?.toFloat()?.div(100f) else null,
                    onFocused = { onFocused(card) },
                    onMenu = { onMenu(card) },
                    onClick = { onOpen(card) },
                )
            }
        }
    }
}
