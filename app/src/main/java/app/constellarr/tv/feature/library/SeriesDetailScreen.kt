package app.constellarr.tv.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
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
import app.constellarr.tv.core.ui.StatusTone
import app.constellarr.tv.core.ui.TvCallout
import app.constellarr.tv.core.ui.TvConfirmDialog
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvFilterChip
import app.constellarr.tv.core.ui.TvGlassPill
import app.constellarr.tv.core.ui.TvHeroBanner
import app.constellarr.tv.core.ui.TvLoadingSkeleton
import app.constellarr.tv.core.ui.TvPrimaryButton
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.TvStatusPill
import app.constellarr.tv.core.ui.UNKNOWN_VALUE
import app.constellarr.tv.core.ui.formatBytes
import app.constellarr.tv.core.ui.formatDate
import app.constellarr.tv.core.ui.formatEpisodeCode
import app.constellarr.tv.core.ui.resolveArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface SeriesActionConfirm {
    data class Monitor(val nextMonitored: Boolean) : SeriesActionConfirm
    data object Refresh : SeriesActionConfirm
    data class AutoSearchSeason(val season: Int, val hasFiles: Boolean) : SeriesActionConfirm
    data class AutoSearchSeries(val hasFiles: Boolean) : SeriesActionConfirm
    data class AutoSearchEpisode(val episode: Episode) : SeriesActionConfirm
    data class Remove(val deleteFiles: Boolean) : SeriesActionConfirm
}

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

    var pendingConfirm by remember(seriesId) { mutableStateOf<SeriesActionConfirm?>(null) }
    var confirmBusy by remember(seriesId) { mutableStateOf(false) }
    var confirmError by remember(seriesId) { mutableStateOf<String?>(null) }
    var autoSearchFeedback by remember(seriesId) { mutableStateOf<AutoSearchSummary?>(null) }
    var actionNotice by remember(seriesId) { mutableStateOf<Pair<String, StatusTone>?>(null) }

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
    val allUsableFiles = remember(currentSeries.episodes) {
        currentSeries.episodes.flatMap { usableFiles(it.files) }
    }
    val nextPlayable = remember(currentSeries.episodes) {
        pickNextPlayableEpisode(currentSeries.episodes)
    }
    val regularSeasonCount = remember(seasons) { seasons.count { it.season > 0 } }
    val status = seriesStatus(currentSeries)
    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token

    val heroMeta = listOfNotNull(
        currentSeries.metadata.year.takeIf { it > 0 }?.toString(),
        regularSeasonCount.takeIf { it > 0 }?.let { "$it ${if (it == 1) "season" else "seasons"}" },
        "${currentSeries.downloaded} of ${currentSeries.total} episodes",
        currentSeries.metadata.certification.takeIf { it.isNotBlank() },
    ).joinToString(" · ")

    fun executeConfirm(action: SeriesActionConfirm) {
        scope.launch {
            confirmBusy = true
            confirmError = null
            try {
                when (action) {
                    is SeriesActionConfirm.Monitor -> {
                        val updated = TvApi.setMonitored(signedIn.api, currentSeries.id, action.nextMonitored)
                        series = updated
                        actionNotice = (if (action.nextMonitored) "Monitoring enabled." else "Monitoring disabled.") to StatusTone.Success
                        pendingConfirm = null
                    }

                    SeriesActionConfirm.Refresh -> {
                        val updated = TvApi.refreshSeries(signedIn.api, currentSeries.id)
                        series = updated
                        actionNotice = "Metadata and episodes refreshed." to StatusTone.Success
                        pendingConfirm = null
                    }

                    is SeriesActionConfirm.AutoSearchSeason -> {
                        val result = TvApi.autoSearch(
                            signedIn.api,
                            currentSeries.id,
                            TvTarget(season = action.season, episode = 0),
                        )
                        autoSearchFeedback = describeAutoSearchResult(result)
                        pendingConfirm = null
                        loadSeries(silent = true)
                    }

                    is SeriesActionConfirm.AutoSearchSeries -> {
                        val result = TvApi.autoSearch(
                            signedIn.api,
                            currentSeries.id,
                            TvTarget(season = -1, episode = 0),
                        )
                        autoSearchFeedback = describeAutoSearchResult(result)
                        pendingConfirm = null
                        loadSeries(silent = true)
                    }

                    is SeriesActionConfirm.AutoSearchEpisode -> {
                        val result = TvApi.autoSearch(
                            signedIn.api,
                            currentSeries.id,
                            TvTarget(season = action.episode.season, episode = action.episode.number),
                        )
                        autoSearchFeedback = describeAutoSearchResult(result)
                        pendingConfirm = null
                        loadSeries(silent = true)
                    }

                    is SeriesActionConfirm.Remove -> {
                        TvApi.deleteSeries(signedIn.api, currentSeries.id, action.deleteFiles)
                        pendingConfirm = null
                        onBack()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                confirmError = describeApiError(e)
            } finally {
                confirmBusy = false
            }
        }
    }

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
                summary = currentSeries.metadata.plot.takeIf { it.isNotBlank() },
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
                            label = "Auto-search series",
                            icon = Icons.Rounded.Search,
                            onClick = {
                                confirmError = null
                                pendingConfirm = SeriesActionConfirm.AutoSearchSeries(allUsableFiles.isNotEmpty())
                            },
                        )
                    }
                },
                secondaryAction = {
                    TvSecondaryButton(
                        label = "Back",
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        onClick = onBack,
                    )
                },
            )
        }

        if (canWriteLibrary) {
            item(key = "series-actions") {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                    verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                ) {
                    TvSecondaryButton(
                        label = if (currentSeries.monitored) "Monitored" else "Unmonitored",
                        icon = if (currentSeries.monitored) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                        onClick = {
                            confirmError = null
                            pendingConfirm = SeriesActionConfirm.Monitor(!currentSeries.monitored)
                        },
                    )
                    if (activeSeasonGroup != null) {
                        val seasonHasFiles = activeSeasonGroup.episodes.any { usableFiles(it.files).isNotEmpty() }
                        TvSecondaryButton(
                            label = "Auto-search ${seasonLabel(activeSeasonGroup.season)}",
                            icon = Icons.Rounded.Search,
                            onClick = {
                                confirmError = null
                                pendingConfirm = SeriesActionConfirm.AutoSearchSeason(
                                    season = activeSeasonGroup.season,
                                    hasFiles = seasonHasFiles,
                                )
                            },
                        )
                    }
                    TvSecondaryButton(
                        label = "Refresh metadata",
                        icon = Icons.Rounded.Refresh,
                        onClick = {
                            confirmError = null
                            pendingConfirm = SeriesActionConfirm.Refresh
                        },
                    )
                    TvSecondaryButton(
                        label = "Remove",
                        icon = Icons.Rounded.Delete,
                        destructive = true,
                        onClick = {
                            confirmError = null
                            pendingConfirm = SeriesActionConfirm.Remove(deleteFiles = false)
                        },
                    )
                    if (allUsableFiles.isNotEmpty()) {
                        TvSecondaryButton(
                            label = "Remove & delete files",
                            icon = Icons.Rounded.Delete,
                            destructive = true,
                            onClick = {
                                confirmError = null
                                pendingConfirm = SeriesActionConfirm.Remove(deleteFiles = true)
                            },
                        )
                    }
                }
            }
        }

        autoSearchFeedback?.let { feedback ->
            item(key = "series-autosearch-feedback") {
                Column(
                    modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                    verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                ) {
                    TvCallout(
                        title = feedback.title,
                        message = feedback.message,
                        tone = feedback.tone,
                    )
                    if (!feedback.warning.isNullOrBlank()) {
                        TvCallout(
                            title = "Indexer warning",
                            message = feedback.warning,
                            tone = StatusTone.Signal,
                        )
                    }
                }
            }
        }

        actionNotice?.let { (message, tone) ->
            item(key = "series-action-notice") {
                TvCallout(
                    title = message,
                    tone = tone,
                    modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                )
            }
        }

        if (currentSeries.error.isNotBlank()) {
            item(key = "series-error-callout") {
                TvCallout(
                    title = "Last error",
                    message = currentSeries.error,
                    tone = StatusTone.Destructive,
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
                        items(seasons, key = { "season:${it.season}" }) { group ->
                            TvFilterChip(
                                label = seasonLabel(group.season),
                                selected = group.season == activeSeasonNumber,
                                count = group.episodes.size,
                                onClick = { selectedSeason = group.season },
                            )
                        }
                    }
                }
            }

            if (activeSeasonGroup != null) {
                items(activeSeasonGroup.episodes, key = { "ep:${it.id}" }) { episode ->
                    EpisodeRowItem(
                        episode = episode,
                        canWriteLibrary = canWriteLibrary,
                        onPlay = { onPlay(PlaybackTarget.Episode(currentSeries.id, episode.id)) },
                        onAutoSearch = {
                            confirmError = null
                            pendingConfirm = SeriesActionConfirm.AutoSearchEpisode(episode)
                        },
                        modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                    )
                }
            }
        } else {
            item(key = "series-no-episodes") {
                TvEmptyState(
                    title = "No episodes listed yet",
                    message = "Refresh metadata to fetch the episode list for this series.",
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

    pendingConfirm?.let { action ->
        val dialogSpec = when (action) {
            is SeriesActionConfirm.Monitor -> Triple(
                if (action.nextMonitored) "Monitor $title?" else "Stop monitoring $title?",
                seriesMonitorConfirmMessage(currentSeries, action.nextMonitored),
                if (action.nextMonitored) "Monitor" else "Unmonitor",
            )

            SeriesActionConfirm.Refresh -> Triple(
                "Refresh $title?",
                seriesRefreshConfirmMessage(currentSeries),
                "Refresh",
            )

            is SeriesActionConfirm.AutoSearchSeason -> {
                val label = "$title · ${seasonLabel(action.season)}"
                Triple(
                    "Search automatically for ${seasonLabel(action.season)}?",
                    autoSearchWarning(label, AutoSearchKind.Season, action.hasFiles),
                    "Search & download",
                )
            }

            is SeriesActionConfirm.AutoSearchSeries -> Triple(
                "Search automatically for $title?",
                autoSearchWarning(title, AutoSearchKind.Series, action.hasFiles),
                "Search & download",
            )

            is SeriesActionConfirm.AutoSearchEpisode -> {
                val code = formatEpisodeCode(action.episode.season, action.episode.number)
                val epLabel = "$title $code"
                Triple(
                    "Auto-search $code?",
                    autoSearchWarning(epLabel, AutoSearchKind.Episode, usableFiles(action.episode.files).isNotEmpty()),
                    "Search & download",
                )
            }

            is SeriesActionConfirm.Remove -> Triple(
                "Remove $title?",
                removalMessage(title, allUsableFiles, action.deleteFiles, "their subtitles and .nfo metadata files"),
                if (action.deleteFiles) "Remove & delete" else "Remove",
            )
        }
        val destructive = action is SeriesActionConfirm.Remove
        TvConfirmDialog(
            title = dialogSpec.first,
            message = dialogSpec.second,
            confirmLabel = dialogSpec.third,
            destructive = destructive,
            busy = confirmBusy,
            error = confirmError,
            onConfirm = { executeConfirm(action) },
            onDismiss = {
                pendingConfirm = null
                confirmError = null
            },
        )
    }
}

@Composable
private fun EpisodeRowItem(
    episode: Episode,
    canWriteLibrary: Boolean,
    onPlay: () -> Unit,
    onAutoSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val file = remember(episode.files) { bestFile(episode.files) }
    val status = remember(episode) { episodeStatus(episode) }
    val code = remember(episode.season, episode.number) { formatEpisodeCode(episode.season, episode.number) }
    val airDateText = remember(episode.airDate) {
        episode.airDate.takeIf { it.isNotBlank() }?.let { formatDate(it) }?.takeIf { it != UNKNOWN_VALUE }
    }
    val interactive = file != null || canWriteLibrary
    val rowShape = RoundedCornerShape(ConstellarrRadius.Lg)

    Surface(
        onClick = {
            when {
                file != null -> onPlay()
                canWriteLibrary -> onAutoSearch()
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
            border = Border(border = BorderStroke(1.dp, ConstellarrColors.Border), shape = rowShape),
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
                            contentDescription = if (file != null) "Play episode" else "Auto-search episode",
                            tint = if (file != null) ConstellarrColors.PrimaryForeground else ConstellarrColors.Foreground,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}
