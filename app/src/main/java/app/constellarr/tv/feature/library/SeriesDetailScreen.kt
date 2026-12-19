package app.constellarr.tv.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.Episode
import app.constellarr.tv.core.api.JellyfinBrowseApi
import app.constellarr.tv.core.api.JellyfinEpisode
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.PlayStart
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.api.TvApi
import app.constellarr.tv.core.api.TvTarget
import app.constellarr.tv.core.session.SessionDataStore
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.session.rememberTitleArt
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.ui.HeroArt
import app.constellarr.tv.core.ui.Marquee
import app.constellarr.tv.core.ui.MarqueeActionSheet
import app.constellarr.tv.core.ui.MarqueeBackdrop
import app.constellarr.tv.core.ui.MarqueeButton
import app.constellarr.tv.core.ui.MarqueeHeroInfo
import app.constellarr.tv.core.ui.MarqueeIconButton
import app.constellarr.tv.core.ui.MarqueeLandscapeCard
import app.constellarr.tv.core.ui.MarqueeTab
import app.constellarr.tv.core.ui.MarqueeToastHost
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.SheetAction
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvFocusLazyRow
import app.constellarr.tv.core.ui.TvLoadingSkeleton
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.UNKNOWN_VALUE
import app.constellarr.tv.core.ui.color
import app.constellarr.tv.core.ui.formatDate
import app.constellarr.tv.core.ui.formatEpisodeCode
import app.constellarr.tv.core.ui.formatFailureReason
import app.constellarr.tv.core.ui.heroBackdropSrc
import app.constellarr.tv.core.ui.rememberMarqueeToast
import app.constellarr.tv.core.ui.resolveArtwork
import app.constellarr.tv.feature.common.TitleButtonGap
import app.constellarr.tv.feature.common.rememberTrailerOpener
import app.constellarr.tv.feature.common.seriesMeta
import app.constellarr.tv.feature.common.trailerKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A Constellarr episode with what Jellyfin knows about it (synopsis, still, watched state). */
@Immutable
data class EpisodeView(
    val episode: Episode,
    val jellyfin: JellyfinEpisode?,
) {
    val playable: Boolean get() = usableFiles(episode.files).isNotEmpty()
    val watched: Boolean get() = jellyfin?.watch?.played == true
    val inProgress: Boolean get() = jellyfin?.watch?.inProgress == true
    val title: String get() = episode.title.ifBlank { jellyfin?.title.orEmpty() }.ifBlank { "Episode ${episode.number}" }
}

fun mergeEpisodes(episodes: List<Episode>, jellyfin: List<JellyfinEpisode>?): List<EpisodeView> {
    val byNumber = jellyfin.orEmpty().associateBy { it.season to it.number }
    return episodes.map { EpisodeView(it, byNumber[it.season to it.number]) }
}

/**
 * The episode Play should start: one in progress, else the first unwatched playable episode after
 * the last one watched, else the first playable one. Regular seasons come before specials.
 */
fun pickNextEpisode(views: List<EpisodeView>): EpisodeView? {
    val ordered = groupSeasons(views.map { it.episode })
        .flatMap { group -> group.episodes }
        .let { order ->
            val byId = views.associateBy { it.episode.id }
            order.mapNotNull { byId[it.id] }
        }
    val regular = ordered.filter { it.episode.season > 0 && it.playable }
    val pool = regular.ifEmpty { ordered.filter { it.playable } }
    if (pool.isEmpty()) return null
    pool.firstOrNull { it.inProgress }?.let { return it }
    val lastWatched = pool.indexOfLast { it.watched }
    if (lastWatched >= 0) {
        pool.drop(lastWatched + 1).firstOrNull { !it.watched }?.let { return it }
    }
    return pool.firstOrNull { !it.watched } ?: pool.first()
}

private sealed interface SeriesSheet {
    data object More : SeriesSheet
    data class EpisodeMenu(val view: EpisodeView) : SeriesSheet
}

@Composable
fun SeriesDetailScreen(
    seriesId: String,
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    dataStore: SessionDataStore,
    onPlay: (PlaybackTarget, Double?) -> Unit,
    onOpenSeries: (String) -> Unit,
    onBack: () -> Unit,
    // The episode the player last played from this page, given once on the way back. After Up Next
    // it is a later episode than the one started here.
    lastPlayedEpisodeId: String? = null,
) {
    val canReadLibrary = remember(signedIn.user) {
        signedIn.user?.permissions?.contains(Permissions.LIBRARY_READ) == true
    }
    val canWriteLibrary = remember(signedIn.user) {
        signedIn.user?.permissions?.contains(Permissions.LIBRARY_WRITE) == true
    }
    val scope = rememberCoroutineScope()
    val toast = rememberMarqueeToast()

    var series by remember(seriesId, signedIn.connection) { mutableStateOf<Series?>(null) }
    var loading by remember(seriesId, signedIn.connection) { mutableStateOf(true) }
    var loadError by remember(seriesId, signedIn.connection) { mutableStateOf<String?>(null) }
    var jellyfinEpisodes by remember(seriesId, signedIn.connection) { mutableStateOf<List<JellyfinEpisode>?>(null) }
    var jellyfinTick by remember { mutableIntStateOf(0) }
    var selectedSeason by rememberSaveable(seriesId) { mutableStateOf<Int?>(null) }
    // The episode last started from the episode row, so Back from the player can return to it.
    var rowEpisodeId by rememberSaveable(seriesId) { mutableStateOf<String?>(null) }
    var focusedEpisodeId by remember(seriesId) { mutableStateOf<String?>(null) }
    var choosing by remember(seriesId, signedIn.connection) { mutableStateOf<TvTarget?>(null) }
    var sheet by remember { mutableStateOf<SeriesSheet?>(null) }

    suspend fun loadSeries(silent: Boolean) {
        if (!canReadLibrary) return
        if (!silent) {
            loading = true
            loadError = null
        }
        try {
            series = TvApi.getSeries(signedIn.api, seriesId)
            loading = false
            loadError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            loading = false
            loadError = describeApiError(e)
        }
    }

    LaunchedEffect(seriesId, signedIn.connection, signedIn.user, canReadLibrary) {
        if (signedIn.user != null && canReadLibrary) {
            loadSeries(silent = false)
        }
    }

    val anyPlayableId = series?.let { s -> pickNextPlayableEpisode(s.episodes)?.id }
    LaunchedEffect(seriesId, signedIn.connection, anyPlayableId, jellyfinTick) {
        val episodeId = anyPlayableId ?: return@LaunchedEffect
        jellyfinEpisodes = try {
            JellyfinBrowseApi.seriesEpisodes(signedIn.api, PlaybackTarget.Episode(seriesId, episodeId))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            jellyfinEpisodes
        }
    }

    val sseConnected by sessionManager.sseConnected.collectAsState()
    LaunchedEffect(seriesId, signedIn.connection, signedIn.user, canReadLibrary) {
        if (signedIn.user == null || !canReadLibrary) return@LaunchedEffect
        sessionManager.events.collect { event ->
            when (event) {
                is ServerEvent.TopicChanged -> when (event.topic) {
                    "tv" -> if (event.id == null || event.id == seriesId) {
                        launch { loadSeries(silent = true) }
                    }

                    "downloads", "torrents" -> launch { loadSeries(silent = true) }
                }

                ServerEvent.Resync -> launch { loadSeries(silent = true) }
                is ServerEvent.Progress, ServerEvent.AccountChanged, ServerEvent.SignedOut -> Unit
            }
        }
    }

    LaunchedEffect(seriesId, signedIn.connection, signedIn.user, canReadLibrary, sseConnected) {
        if (sseConnected || signedIn.user == null || !canReadLibrary) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(15_000L)
            loadSeries(silent = true)
        }
    }

    val stateModifier = Modifier
        .fillMaxSize()
        .background(ConstellarrColors.Background)
        .padding(horizontal = Marquee.Edge, vertical = ConstellarrSpace.OverscanVertical + 16.dp)

    if (signedIn.user == null) {
        Box(modifier = stateModifier) {
            if (signedIn.unreachable) {
                TvErrorState(
                    title = "Server unreachable",
                    message = "Could not reach ${signedIn.connection.serverUrl}.",
                    onRetry = { sessionManager.recheckAuth() },
                )
            } else {
                TvLoadingSkeleton(showHero = true, railCount = 1)
            }
        }
        return
    }

    if (!canReadLibrary) {
        Box(modifier = stateModifier) {
            TvEmptyState(
                title = "Library access denied",
                message = "Your account does not have permission to view this series.",
                actionLabel = "Go back",
                onAction = onBack,
            )
        }
        return
    }

    val currentSeries = series
    if (loading && currentSeries == null) {
        Box(modifier = stateModifier) { TvLoadingSkeleton(showHero = true, railCount = 1) }
        return
    }

    if (currentSeries == null) {
        Box(modifier = stateModifier) {
            Column(verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg)) {
                TvErrorState(
                    title = "Could not load series",
                    message = loadError ?: "This series could not be found.",
                    onRetry = { scope.launch { loadSeries(silent = false) } },
                )
                TvSecondaryButton(label = "Back", icon = Icons.AutoMirrored.Rounded.ArrowBack, onClick = onBack)
            }
        }
        return
    }

    val title = currentSeries.metadata.title.ifBlank { "Untitled" }
    val views = remember(currentSeries.episodes, jellyfinEpisodes) { mergeEpisodes(currentSeries.episodes, jellyfinEpisodes) }
    val seasons = remember(currentSeries.episodes) { groupSeasons(currentSeries.episodes) }
    val next = remember(views) { pickNextEpisode(views) }
    val activeSeason = selectedSeason?.takeIf { s -> seasons.any { it.season == s } }
        ?: next?.episode?.season
        ?: seasons.firstOrNull { it.season > 0 }?.season
        ?: seasons.firstOrNull()?.season
    val seasonViews = remember(views, activeSeason) {
        views.filter { it.episode.season == activeSeason }.sortedBy { it.episode.number }
    }
    val focusedView = views.firstOrNull { it.episode.id == focusedEpisodeId } ?: next
    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token
    val seriesFailureReason = remember(currentSeries.error) { formatFailureReason(currentSeries.error) }

    val view by rememberTitleArt(signedIn.api, "tv", currentSeries.metadata.imdbId)
    val art = HeroArt(
        backdrop = resolveArtwork(serverUrl, token, heroBackdropSrc(view?.backdrop), 1280),
        poster = resolveArtwork(serverUrl, token, currentSeries.metadata.poster, 400),
    )
    val logo = view?.logo?.takeIf { it.isNotBlank() }?.let { resolveArtwork(serverUrl, token, it, 560) }
    val trailer = view?.let { trailerKey(it.trailers) }
    val openTrailer = rememberTrailerOpener { toast.show(it) }
    val firstButton = remember { FocusRequester() }
    val seasonFocus = remember { FocusRequester() }
    val episodeRowState = rememberSaveable(activeSeason, saver = LazyListState.Saver) { LazyListState() }

    // Back from an episode started in the episode row: focus returns to the episode last played,
    // in its season. Started with the Play button, focus returns to the button.
    val pendingReturn = remember { rowEpisodeId?.let { lastPlayedEpisodeId ?: it } }
    val returnRequester = remember { FocusRequester() }
    val latestViews by rememberUpdatedState(views)
    val latestSeasonViews by rememberUpdatedState(seasonViews)
    val latestRowState by rememberUpdatedState(episodeRowState)
    LaunchedEffect(currentSeries.id) {
        val back = pendingReturn
        if (back != null) {
            rowEpisodeId = null
            repeat(40) {
                withFrameNanos { }
                // The row sends focus that comes from outside it to the card it last had, which after
                // Up Next is not this episode. Asked again from inside the row, focus moves.
                if (focusedEpisodeId == back) return@LaunchedEffect
                val season = latestViews.firstOrNull { it.episode.id == back }?.episode?.season ?: return@repeat
                if (selectedSeason != season) {
                    selectedSeason = season
                    return@repeat
                }
                val index = latestSeasonViews.indexOfFirst { it.episode.id == back }
                if (index < 0) return@repeat
                if (latestRowState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                    latestRowState.scrollToItem(index)
                    return@repeat
                }
                try {
                    returnRequester.requestFocus()
                } catch (_: IllegalStateException) {
                    // Not laid out yet; the next frame tries again.
                }
            }
        }
        withFrameNanos { }
        try {
            firstButton.requestFocus()
        } catch (_: IllegalStateException) {
            // The page changed before focus could land.
        }
    }

    fun playEpisode(v: EpisodeView, start: Double, fromRow: Boolean) {
        rowEpisodeId = if (fromRow) v.episode.id else null
        if (fromRow) selectedSeason = v.episode.season
        onPlay(PlaybackTarget.Episode(currentSeries.id, v.episode.id), start)
    }

    fun openEpisode(v: EpisodeView) {
        when {
            v.playable -> playEpisode(v, PlayStart.RESUME, fromRow = true)
            canWriteLibrary -> choosing = TvTarget(v.episode.season, v.episode.number)
            else -> toast.show("${formatEpisodeCode(v.episode.season, v.episode.number)} is not downloaded yet.")
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        MarqueeBackdrop(art = art)

        MarqueeHeroInfo(
            title = title,
            logo = logo,
            logoMaxHeight = 75.dp,
            meta = seriesMeta(currentSeries),
            rating = currentSeries.metadata.rating?.takeIf { it > 0.0 },
            synopsis = focusedView?.jellyfin?.overview?.takeIf { it.isNotBlank() }
                ?: currentSeries.metadata.plot.ifBlank { view?.card?.overview.orEmpty() }.takeIf { it.isNotBlank() },
            synopsisLines = 3,
            context = when {
                focusedView != null -> ({ EpisodeContextLine(focusedView) })
                seriesFailureReason.isNotBlank() -> ({
                    Text("Download failed · $seriesFailureReason", style = Marquee.ContextText.copy(color = ConstellarrColors.Destructive), maxLines = 2)
                })
                else -> null
            },
            actions = {
                Row(horizontalArrangement = TitleButtonGap) {
                    if (next != null) {
                        val code = "S${next.episode.season} · E${next.episode.number}"
                        MarqueeButton(
                            label = if (next.inProgress) "Resume $code" else "Play $code",
                            icon = Icons.Rounded.PlayArrow,
                            onClick = { playEpisode(next, PlayStart.RESUME, fromRow = false) },
                            modifier = Modifier.focusRequester(firstButton),
                        )
                    } else if (canWriteLibrary) {
                        MarqueeButton(
                            label = "Choose release",
                            icon = Icons.Rounded.Search,
                            onClick = { choosing = TvTarget(-1, 0) },
                            modifier = Modifier.focusRequester(firstButton),
                        )
                    }
                    if (trailer != null) {
                        MarqueeButton(
                            label = "Trailer",
                            icon = Icons.Rounded.Movie,
                            onClick = { openTrailer(trailer) },
                            modifier = if (next == null && !canWriteLibrary) Modifier.focusRequester(firstButton) else Modifier,
                        )
                    }
                    MarqueeIconButton(
                        icon = Icons.Rounded.MoreHoriz,
                        contentDescription = "More",
                        onClick = { sheet = SeriesSheet.More },
                        modifier = if (next == null && !canWriteLibrary && trailer == null) Modifier.focusRequester(firstButton) else Modifier,
                    )
                }
            },
            modifier = Modifier
                .padding(start = Marquee.Edge, top = 52.dp)
                .width(500.dp),
        )

        if (seasons.isEmpty()) {
            TvEmptyState(
                title = "No episodes listed yet",
                message = "Episodes appear once the server loads this series.",
                modifier = Modifier.padding(start = Marquee.Edge, top = 330.dp).width(420.dp),
            )
        } else {
            Row(
                modifier = Modifier
                    .padding(start = Marquee.Edge - 12.dp, top = 312.dp)
                    .focusRestorer(seasonFocus)
                    .focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                seasons.forEach { group ->
                    MarqueeTab(
                        label = seasonLabel(group.season),
                        selected = group.season == activeSeason,
                        onClick = { selectedSeason = group.season },
                        modifier = if (group.season == activeSeason) Modifier.focusRequester(seasonFocus) else Modifier,
                    )
                }
            }

            key(activeSeason) {
                TvFocusLazyRow(
                    state = episodeRowState,
                    contentPadding = PaddingValues(start = Marquee.Edge, end = Marquee.Edge, top = 8.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 348.dp),
                ) {
                    items(seasonViews, key = { "ep:${it.episode.id}" }, contentType = { "episode" }) { v ->
                        EpisodeCard(
                            view = v,
                            serverUrl = serverUrl,
                            token = token,
                            onFocused = { focusedEpisodeId = v.episode.id },
                            onClick = { openEpisode(v) },
                            onMenu = { sheet = SeriesSheet.EpisodeMenu(v) },
                            modifier = if (v.episode.id == pendingReturn) Modifier.focusRequester(returnRequester) else Modifier,
                        )
                    }
                }
            }
        }

        MarqueeToastHost(toast)
    }

    when (val current = sheet) {
        null -> Unit
        SeriesSheet.More -> {
            val actions = buildList {
                if (canWriteLibrary) {
                    add(SheetAction("Choose release for the series", { choosing = TvTarget(-1, 0) }, icon = Icons.Rounded.Search, admin = true))
                    if (activeSeason != null) {
                        add(
                            SheetAction(
                                "Choose release for ${seasonLabel(activeSeason)}",
                                { choosing = TvTarget(activeSeason, 0) },
                                icon = Icons.Rounded.Search,
                                admin = true,
                            ),
                        )
                    }
                }
            }
            MarqueeActionSheet(
                title = title,
                subtitle = "${currentSeries.downloaded} of ${currentSeries.total} episodes downloaded",
                actions = actions.ifEmpty { listOf(SheetAction("Nothing else to do here", {}, enabled = false)) },
                onDismiss = { if (sheet === current) sheet = null },
            )
        }

        is SeriesSheet.EpisodeMenu -> {
            val v = current.view
            val code = formatEpisodeCode(v.episode.season, v.episode.number)
            val actions = buildList {
                if (v.playable) {
                    add(SheetAction(if (v.inProgress) "Resume" else "Play", { playEpisode(v, PlayStart.RESUME, fromRow = true) }, icon = Icons.Rounded.PlayArrow))
                    if (v.inProgress) add(SheetAction("Play from beginning", { playEpisode(v, PlayStart.BEGINNING, fromRow = true) }, icon = Icons.Rounded.Replay))
                    val jfId = v.jellyfin?.id
                    if (jfId != null && !v.watched) {
                        add(
                            SheetAction("Mark as watched", icon = Icons.Rounded.Check, onClick = {
                                scope.launch {
                                    try {
                                        JellyfinBrowseApi.markWatched(signedIn.api, jfId)
                                        toast.show("Marked $code as watched.")
                                        jellyfinTick++
                                        dataStore.refreshAfterPlayback()
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Throwable) {
                                        toast.show("Could not mark as watched. ${describeApiError(e)}")
                                    }
                                }
                            }),
                        )
                    }
                }
                if (canWriteLibrary) {
                    add(
                        SheetAction(
                            if (episodeState(v.episode) == TitleState.Failed) "Choose another release" else "Choose release",
                            { choosing = TvTarget(v.episode.season, v.episode.number) },
                            icon = Icons.Rounded.Search,
                            admin = true,
                        ),
                    )
                }
            }
            MarqueeActionSheet(
                title = v.title,
                subtitle = "$title · $code",
                actions = actions.ifEmpty { listOf(SheetAction("Not downloaded yet", {}, enabled = false)) },
                onDismiss = { if (sheet === current) sheet = null },
            )
        }
    }

    if (canWriteLibrary) choosing?.let { target ->
        val label = when {
            target.episode > 0 -> "$title · ${formatEpisodeCode(target.season, target.episode)}"
            target.season >= 0 -> "$title · ${seasonLabel(target.season)}"
            else -> title
        }
        ReleasePicker(
            client = signedIn.api,
            id = seriesId,
            label = label,
            target = target,
            onGrabbed = { scope.launch { loadSeries(silent = true) } },
            close = { choosing = null },
        )
    }
}

@Composable
private fun EpisodeContextLine(view: EpisodeView) {
    val minutes = view.jellyfin?.runtimeMinutes
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(
            if (view.watched) Icons.Rounded.Check else Icons.Rounded.PlayArrow,
            contentDescription = if (view.watched) "Watched" else null,
            tint = ConstellarrColors.Foreground,
            modifier = Modifier.size(13.dp),
        )
        Text(
            "S${view.episode.season} · E${view.episode.number} · ${view.title}",
            style = Marquee.ContextText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (minutes != null) {
            Text("· $minutes min", style = Marquee.ContextText.copy(color = Marquee.Muted, fontWeight = FontWeight.Medium))
        }
    }
}

@Composable
private fun EpisodeCard(
    view: EpisodeView,
    serverUrl: String,
    token: String,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onMenu: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val episode = view.episode
    val status = remember(episode) {
        val failed = episodeState(episode) == TitleState.Failed
        if (failed) app.constellarr.tv.core.ui.StatusModel.failed() else episodeStatus(episode)
    }
    val watch = view.jellyfin?.watch
    val progress = watch?.takeIf { it.inProgress && it.runtimeSeconds > 0 }?.let { (it.positionSeconds / it.runtimeSeconds).toFloat() }
    val airDate = episode.airDate.takeIf { it.isNotBlank() }?.let { formatDate(it) }?.takeIf { it != UNKNOWN_VALUE }
    Column(modifier = Modifier.width(Marquee.EpisodeWidth)) {
        MarqueeLandscapeCard(
            title = view.title,
            image = view.jellyfin?.still?.let { resolveArtwork(serverUrl, token, it, 480) },
            kind = MediaKind.Tv,
            width = Marquee.EpisodeWidth,
            height = Marquee.EpisodeHeight,
            watched = view.watched,
            progress = progress,
            dimmed = !view.playable,
            overlay = if (!view.playable) {
                {
                    Text(
                        status.label,
                        style = Marquee.SubCaption.copy(color = status.tone.color(), fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(8.dp),
                    )
                }
            } else {
                null
            },
            onFocused = onFocused,
            onClick = onClick,
            onMenu = onMenu,
            modifier = modifier,
        )
        Row(modifier = Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${episode.number}  ",
                style = Marquee.Caption.copy(color = Marquee.Muted, fontWeight = FontWeight.Medium),
            )
            Text(view.title, style = Marquee.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val facts = listOfNotNull(view.jellyfin?.runtimeMinutes?.let { "$it min" }, airDate).joinToString(" · ")
        if (facts.isNotBlank()) {
            Text(facts, style = Marquee.SubCaption, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
        }
    }
}
