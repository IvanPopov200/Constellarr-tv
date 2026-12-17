package app.constellarr.tv.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import app.constellarr.tv.core.api.Episode
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.api.TvApi
import app.constellarr.tv.core.api.TvTarget
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrRadius
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.StatusModel
import app.constellarr.tv.core.ui.StatusTone
import app.constellarr.tv.core.ui.TvCallout
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvFilterChip
import app.constellarr.tv.core.ui.TvGlassPill
import app.constellarr.tv.core.ui.TvHeroBanner
import app.constellarr.tv.core.ui.TvLoadingSkeleton
import app.constellarr.tv.core.ui.TvPrimaryButton
import app.constellarr.tv.core.ui.LibraryTrailer
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.TvStatusPill
import app.constellarr.tv.core.ui.UNKNOWN_VALUE
import app.constellarr.tv.core.ui.formatBytes
import app.constellarr.tv.core.ui.formatDate
import app.constellarr.tv.core.ui.formatEpisodeCode
import app.constellarr.tv.core.ui.formatFailureReason
import app.constellarr.tv.core.ui.resolveArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SeriesDetailScreen(
    seriesId: String,
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    onPlay: (PlaybackTarget) -> Unit,
    onBack: () -> Unit,
) {
    val canReadLibrary = remember(signedIn.user) {
        signedIn.user?.permissions?.contains(Permissions.LIBRARY_READ) == true
    }
    val canWriteLibrary = remember(signedIn.user) {
        signedIn.user?.permissions?.contains(Permissions.LIBRARY_WRITE) == true
    }
    val scope = rememberCoroutineScope()

    var series by remember(seriesId, signedIn.connection) { mutableStateOf<Series?>(null) }
    var loading by remember(seriesId, signedIn.connection) { mutableStateOf(true) }
    var loadError by remember(seriesId, signedIn.connection) { mutableStateOf<String?>(null) }
    var selectedSeason by rememberSaveable(seriesId) { mutableStateOf<Int?>(null) }

    var choosing by remember(seriesId, signedIn.connection) { mutableStateOf<TvTarget?>(null) }

    suspend fun loadSeries(silent: Boolean) {
        if (!canReadLibrary) return
        if (!silent) {
            loading = true
            loadError = null
        }
        try {
            val loaded = TvApi.getSeries(signedIn.api, seriesId)
            series = loaded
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background)
                .padding(horizontal = ConstellarrSpace.OverscanHorizontal, vertical = ConstellarrSpace.OverscanVertical),
        ) {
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background),
        ) {
            TvLoadingSkeleton(showHero = true, railCount = 1)
        }
        return
    }

    if (currentSeries == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background)
                .padding(horizontal = ConstellarrSpace.OverscanHorizontal, vertical = ConstellarrSpace.OverscanVertical),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg)) {
                TvErrorState(
                    title = "Could not load series",
                    message = loadError ?: "This series could not be found.",
                    onRetry = { scope.launch { loadSeries(silent = false) } },
                )
                TvSecondaryButton(
                    label = "Back",
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    onClick = onBack,
                )
            }
        }
        return
    }

    val title = currentSeries.metadata.title.ifBlank { "Untitled" }
    val seasons = remember(currentSeries.episodes) { groupSeasons(currentSeries.episodes) }
    val activeSeasonNumber = remember(seasons, selectedSeason) {
        if (selectedSeason != null && seasons.any { it.season == selectedSeason }) {
            selectedSeason
        } else {
            seasons.firstOrNull()?.season
        }
    }
    val activeSeasonGroup = remember(seasons, activeSeasonNumber) {
        seasons.firstOrNull { it.season == activeSeasonNumber }
    }
    val nextPlayable = remember(currentSeries.episodes) {
        pickNextPlayableEpisode(currentSeries.episodes)
    }
    val regularSeasonCount = remember(seasons) { seasons.count { it.season > 0 } }
    val seriesFailed = seriesState(currentSeries) == TitleState.Failed
    val anyEpisodeFailed = remember(currentSeries.episodes) {
        currentSeries.episodes.any { episodeState(it) == TitleState.Failed }
    }
    val seriesFailureReason = remember(currentSeries.error) { formatFailureReason(currentSeries.error) }
    val status = if (seriesFailed && seriesFailureReason.isNotBlank()) {
        StatusModel.failed()
    } else {
        seriesStatus(currentSeries)
    }
    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token

    val heroMeta = listOfNotNull(
        currentSeries.metadata.year.takeIf { it > 0 }?.toString(),
        regularSeasonCount.takeIf { it > 0 }?.let { "$it ${if (it == 1) "season" else "seasons"}" },
        "${currentSeries.downloaded} of ${currentSeries.total} episodes",
        currentSeries.metadata.certification.takeIf { it.isNotBlank() },
    ).joinToString(" · ")

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ConstellarrColors.Background),
        contentPadding = PaddingValues(bottom = ConstellarrSpace.Xxl),
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Xl),
    ) {
        item(key = "series-hero") {
            TvHeroBanner(
                eyebrow = "TV Series",
                title = title,
                meta = heroMeta.takeIf { it.isNotBlank() },
                summary = null,
                poster = resolveArtwork(serverUrl, token, currentSeries.metadata.poster, 768),
                kind = MediaKind.Tv,
                rating = currentSeries.metadata.rating?.takeIf { it > 0.0 },
                status = status,
                primaryAction = {
                    when {
                        nextPlayable != null -> {
                            val epCode = formatEpisodeCode(nextPlayable.season, nextPlayable.number)
                            TvPrimaryButton(
                                label = "Play Next Episode · $epCode",
                                icon = Icons.Rounded.PlayArrow,
                                onClick = {
                                    onPlay(PlaybackTarget.Episode(currentSeries.id, nextPlayable.id))
                                },
                            )
                        }

                        canWriteLibrary -> TvPrimaryButton(
                            label = if (seriesFailed || anyEpisodeFailed) "Choose another release" else "Choose series release",
                            icon = Icons.Rounded.Search,
                            onClick = {
                                choosing = if (seriesFailed || anyEpisodeFailed) {
                                    failedTvTarget(currentSeries)
                                } else {
                                    TvTarget(-1, 0)
                                }
                            },
                        )
                    }
                },
                secondaryAction = {
                    Row(horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm)) {
                        TvSecondaryButton("Back", onBack, icon = Icons.AutoMirrored.Rounded.ArrowBack)
                        LibraryTrailer(signedIn.api, "tv", currentSeries.metadata.imdbId)
                    }
                },
            )
        }

        if (seriesFailureReason.isNotBlank()) {
            item(key = "series-error-callout") {
                TvCallout(
                    title = if (seriesFailed) "Download failed" else "Last error",
                    message = seriesFailureReason,
                    tone = StatusTone.Destructive,
                    actionLabel = if (canWriteLibrary) {
                        if (seriesFailed || anyEpisodeFailed) "Choose another release" else "Choose release"
                    } else null,
                    onAction = if (canWriteLibrary) ({ choosing = failedTvTarget(currentSeries) }) else null,
                    modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                )
            }
        }

        if (seasons.isNotEmpty()) {
            item(key = "series-season-selector") {
                Column(
                    verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                ) {
                    Text(
                        text = "Episodes",
                        style = ConstellarrType.Heading,
                        modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = ConstellarrSpace.OverscanHorizontal),
                        horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        items(seasons, key = { "season:${it.season}" }, contentType = { "chip" }) { group ->
                            TvFilterChip(
                                label = seasonLabel(group.season),
                                selected = group.season == activeSeasonNumber,
                                count = group.episodes.size,
                                onClick = { selectedSeason = group.season },
                            )
                        }
                        if (canWriteLibrary) {
                            item {
                                TvSecondaryButton("Series releases", { choosing = TvTarget(-1, 0) })
                            }
                        }
                    }
                }
            }

            if (activeSeasonGroup != null) {
                val activeSeasonFailed = activeSeasonGroup.episodes.any { episodeState(it) == TitleState.Failed }
                if (canWriteLibrary) {
                    item(key = "season-releases:${activeSeasonGroup.season}") {
                        TvSecondaryButton(
                            label = if (activeSeasonFailed) {
                                "Choose another release for ${seasonLabel(activeSeasonGroup.season)}"
                            } else {
                                "Choose release for ${seasonLabel(activeSeasonGroup.season)}"
                            },
                            icon = Icons.Rounded.Search,
                            onClick = { choosing = TvTarget(activeSeasonGroup.season, 0) },
                            modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                        )
                    }
                }
                items(activeSeasonGroup.episodes, key = { "ep:${it.id}" }, contentType = { "episode" }) { episode ->
                    val epFailed = episodeState(episode) == TitleState.Failed
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                        modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                    ) {
                        EpisodeRowItem(
                            episode = episode,
                            canWriteLibrary = canWriteLibrary,
                            onPlay = { onPlay(PlaybackTarget.Episode(currentSeries.id, episode.id)) },
                            onChoose = { choosing = TvTarget(episode.season, episode.number) },
                            modifier = Modifier.weight(1f),
                        )
                        if (canWriteLibrary && usableFiles(episode.files).isNotEmpty()) {
                            TvSecondaryButton(
                                label = if (epFailed) "Choose another release" else "Releases",
                                onClick = { choosing = TvTarget(episode.season, episode.number) },
                            )
                        }
                    }
                }
            }
        } else {
            item(key = "series-no-episodes") {
                TvEmptyState(
                    title = "No episodes listed yet",
                    message = "Episodes appear once the server loads this series.",
                    modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                )
            }
        }

        item(key = "series-overview-meta") {
            MetadataDetailBlock(
                metadata = currentSeries.metadata,
                modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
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
private fun EpisodeRowItem(
    episode: Episode,
    canWriteLibrary: Boolean,
    onPlay: () -> Unit,
    onChoose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val file = remember(episode.files) { bestFile(episode.files) }
    val epFailed = remember(episode) { episodeState(episode) == TitleState.Failed }
    val failureReason = remember(episode.error) { formatFailureReason(episode.error) }
    val status = remember(episode, epFailed, failureReason) {
        if (epFailed && failureReason.isNotBlank()) StatusModel.failed() else episodeStatus(episode)
    }
    val code = remember(episode.season, episode.number) { formatEpisodeCode(episode.season, episode.number) }
    val airDateText = remember(episode.airDate) {
        episode.airDate.takeIf { it.isNotBlank() }?.let { formatDate(it) }?.takeIf { it != UNKNOWN_VALUE }
    }
    val interactive = file != null || canWriteLibrary
    val rowShape = RoundedCornerShape(ConstellarrRadius.Lg)
    val restBorderColor = if (epFailed) {
        ConstellarrColors.Destructive.copy(alpha = 0.45f)
    } else {
        ConstellarrColors.Border
    }

    Surface(
        onClick = {
            when {
                file != null -> onPlay()
                canWriteLibrary -> onChoose()
            }
        },
        enabled = interactive,
        modifier = modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(shape = rowShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = ConstellarrColors.Card,
            contentColor = ConstellarrColors.Foreground,
            focusedContainerColor = ConstellarrColors.Raised,
            focusedContentColor = ConstellarrColors.Foreground,
            disabledContainerColor = ConstellarrColors.Card.copy(alpha = 0.7f),
            disabledContentColor = ConstellarrColors.MutedForeground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.015f, pressedScale = 0.99f),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, restBorderColor), shape = rowShape),
            focusedBorder = Border(
                border = BorderStroke(2.dp, ConstellarrColors.Foreground),
                shape = rowShape,
            ),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ConstellarrSpace.Lg, vertical = ConstellarrSpace.Md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
        ) {
            Text(
                text = code.ifBlank { "E${episode.number}" },
                style = ConstellarrType.Figures.copy(
                    color = ConstellarrColors.Foreground,
                    fontWeight = FontWeight.SemiBold,
                ),
                modifier = Modifier.width(68.dp),
                maxLines = 1,
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = episode.title.ifBlank { "Episode ${episode.number}" },
                    style = ConstellarrType.Section,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subFacts = listOfNotNull(
                    airDateText,
                    file?.size?.takeIf { it > 0L }?.let(::formatBytes),
                ).joinToString(" · ")
                if (subFacts.isNotBlank()) {
                    Text(
                        text = subFacts,
                        style = ConstellarrType.Figures,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (failureReason.isNotBlank()) {
                    Text(
                        text = failureReason,
                        style = ConstellarrType.Caption.copy(color = ConstellarrColors.Destructive),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
            ) {
                if (file != null && file.quality.isNotBlank()) {
                    TvGlassPill(highlight = true) {
                        Text(
                            text = file.quality,
                            style = ConstellarrType.Caption.copy(
                                color = ConstellarrColors.Foreground,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            maxLines = 1,
                        )
                    }
                }
                TvStatusPill(status = status)
                if (epFailed && file == null && canWriteLibrary) {
                    TvGlassPill(highlight = true) {
                        Text(
                            text = "Choose another release",
                            style = ConstellarrType.Caption.copy(
                                color = ConstellarrColors.Foreground,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            maxLines = 1,
                        )
                    }
                }
                if (interactive) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(
                                if (file != null) ConstellarrColors.Primary else ConstellarrColors.Raised,
                            )
                            .border(1.dp, ConstellarrColors.BorderStrong, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (file != null) Icons.Rounded.PlayArrow else Icons.Rounded.Search,
                            contentDescription = if (file != null) {
                                "Play episode"
                            } else if (epFailed) {
                                "Choose another release"
                            } else {
                                "Choose episode release"
                            },
                            tint = if (file != null) ConstellarrColors.PrimaryForeground else ConstellarrColors.Foreground,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}
