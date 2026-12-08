package app.constellarr.tv.feature.library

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.MediaFile
import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.MoviesApi
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.api.TitleMetadata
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
import app.constellarr.tv.core.ui.TvConfirmDialog
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvGlassPill
import app.constellarr.tv.core.ui.TvHeroBanner
import app.constellarr.tv.core.ui.TvLoadingSkeleton
import app.constellarr.tv.core.ui.TvPrimaryButton
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.TvStatusPill
import app.constellarr.tv.core.ui.formatBytes
import app.constellarr.tv.core.ui.formatDuration
import app.constellarr.tv.core.ui.resolveArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface MovieActionConfirm {
    data class Monitor(val nextMonitored: Boolean) : MovieActionConfirm
    data object Refresh : MovieActionConfirm
    data object AutoSearch : MovieActionConfirm
    data class Remove(val deleteFiles: Boolean) : MovieActionConfirm
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MovieDetailScreen(
    movieId: String,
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

    var movie by remember(movieId, signedIn.connection) { mutableStateOf<Movie?>(null) }
    var livePercents by remember(movieId, signedIn.connection) { mutableStateOf<Map<String, Double>>(emptyMap()) }
    var loading by remember(movieId, signedIn.connection) { mutableStateOf(true) }
    var loadError by remember(movieId, signedIn.connection) { mutableStateOf<String?>(null) }

    var pendingConfirm by remember(movieId) { mutableStateOf<MovieActionConfirm?>(null) }
    var confirmBusy by remember(movieId) { mutableStateOf(false) }
    var confirmError by remember(movieId) { mutableStateOf<String?>(null) }
    var autoSearchFeedback by remember(movieId) { mutableStateOf<AutoSearchSummary?>(null) }
    var actionNotice by remember(movieId) { mutableStateOf<Pair<String, StatusTone>?>(null) }

    suspend fun loadMovie(silent: Boolean) {
        if (!canReadLibrary) return
        if (!silent) {
            loading = true
            loadError = null
        }
        try {
            movie = MoviesApi.getMovie(signedIn.api, movieId)
            loading = false
            loadError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            loading = false
            loadError = describeApiError(e)
        }
    }

    LaunchedEffect(movieId, signedIn.connection, signedIn.user, canReadLibrary) {
        if (signedIn.user != null && canReadLibrary) {
            loadMovie(silent = false)
        }
    }

    val sseConnected by sessionManager.sseConnected.collectAsState()
    LaunchedEffect(movieId, signedIn.connection, signedIn.user, canReadLibrary) {
        if (signedIn.user == null || !canReadLibrary) return@LaunchedEffect
        sessionManager.events.collect { event ->
            when (event) {
                is ServerEvent.Progress -> {
                    val current = movie
                    if (current != null) {
                        livePercents = patchMovieProgress(livePercents, listOf(current), event.transfer)
                    }
                }

                is ServerEvent.TopicChanged -> when (event.topic) {
                    "movies" -> if (event.id == null || event.id == movieId) {
                        launch { loadMovie(silent = true) }
                    }

                    "downloads", "torrents" -> launch { loadMovie(silent = true) }
                }

                ServerEvent.Resync -> launch { loadMovie(silent = true) }
                ServerEvent.AccountChanged, ServerEvent.SignedOut -> Unit
            }
        }
    }

    LaunchedEffect(movieId, signedIn.connection, signedIn.user, canReadLibrary, sseConnected) {
        if (sseConnected || signedIn.user == null || !canReadLibrary) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(15_000L)
            loadMovie(silent = true)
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
                message = "Your account does not have permission to view this movie.",
                actionLabel = "Go back",
                onAction = onBack,
            )
        }
        return
    }

    val currentMovie = movie
    if (loading && currentMovie == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background),
        ) {
            TvLoadingSkeleton(showHero = true, railCount = 1)
        }
        return
    }

    if (currentMovie == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background)
                .padding(horizontal = ConstellarrSpace.OverscanHorizontal, vertical = ConstellarrSpace.OverscanVertical),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg)) {
                TvErrorState(
                    title = "Could not load movie",
                    message = loadError ?: "This movie could not be found.",
                    onRetry = { scope.launch { loadMovie(silent = false) } },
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

    val title = currentMovie.metadata.title.ifBlank { "Untitled" }
    val usable = remember(currentMovie.files) { usableFiles(currentMovie.files) }
    val playableFile = remember(currentMovie.files) { bestFile(currentMovie.files) }
    val livePercent = currentMovie.jobId?.let { livePercents[it] } ?: currentMovie.progress
    val status = movieStatus(currentMovie, livePercent)
    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token

    val heroMeta = listOfNotNull(
        currentMovie.metadata.year.takeIf { it > 0 }?.toString(),
        currentMovie.metadata.runtime.takeIf { it > 0 }?.let { formatDuration(it * 60.0) },
        currentMovie.metadata.certification.takeIf { it.isNotBlank() },
        playableFile?.quality?.takeIf { it.isNotBlank() },
    ).joinToString(" · ")

    fun executeConfirm(action: MovieActionConfirm) {
        scope.launch {
            confirmBusy = true
            confirmError = null
            try {
                when (action) {
                    is MovieActionConfirm.Monitor -> {
                        val updated = MoviesApi.setMonitored(signedIn.api, currentMovie.id, action.nextMonitored)
                        movie = updated
                        actionNotice = (if (action.nextMonitored) "Monitoring enabled." else "Monitoring disabled.") to StatusTone.Success
                        pendingConfirm = null
                    }

                    MovieActionConfirm.Refresh -> {
                        val updated = MoviesApi.refreshMovie(signedIn.api, currentMovie.id)
                        movie = updated
                        actionNotice = "Metadata refreshed." to StatusTone.Success
                        pendingConfirm = null
                    }

                    MovieActionConfirm.AutoSearch -> {
                        val result = MoviesApi.autoSearch(signedIn.api, currentMovie.id)
                        autoSearchFeedback = describeAutoSearchResult(result)
                        pendingConfirm = null
                        loadMovie(silent = true)
                    }

                    is MovieActionConfirm.Remove -> {
                        MoviesApi.deleteMovie(signedIn.api, currentMovie.id, action.deleteFiles)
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
        item(key = "movie-hero") {
            TvHeroBanner(
                eyebrow = currentMovie.collection.ifBlank { "Movie" },
                title = title,
                meta = heroMeta.takeIf { it.isNotBlank() },
                summary = currentMovie.metadata.plot.takeIf { it.isNotBlank() },
                poster = resolveArtwork(serverUrl, token, currentMovie.metadata.poster, 768),
                kind = MediaKind.Movie,
                rating = currentMovie.metadata.rating?.takeIf { it > 0.0 },
                status = status,
                progress = if (currentMovie.status == "downloading") livePercent?.toFloat() else null,
                primaryAction = {
                    when {
                        playableFile != null -> TvPrimaryButton(
                            label = "Play",
                            icon = Icons.Rounded.PlayArrow,
                            onClick = { onPlay(PlaybackTarget.Movie(currentMovie.id)) },
                        )

                        canWriteLibrary -> TvPrimaryButton(
                            label = "Auto-search",
                            icon = Icons.Rounded.Search,
                            onClick = {
                                confirmError = null
                                pendingConfirm = MovieActionConfirm.AutoSearch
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
            item(key = "movie-actions") {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                    verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                ) {
                    TvSecondaryButton(
                        label = if (currentMovie.monitored) "Monitored" else "Unmonitored",
                        icon = if (currentMovie.monitored) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                        onClick = {
                            confirmError = null
                            pendingConfirm = MovieActionConfirm.Monitor(!currentMovie.monitored)
                        },
                    )
                    TvSecondaryButton(
                        label = if (playableFile != null) "Auto-search upgrade" else "Auto-search",
                        icon = Icons.Rounded.Search,
                        onClick = {
                            confirmError = null
                            pendingConfirm = MovieActionConfirm.AutoSearch
                        },
                    )
                    TvSecondaryButton(
                        label = "Refresh metadata",
                        icon = Icons.Rounded.Refresh,
                        onClick = {
                            confirmError = null
                            pendingConfirm = MovieActionConfirm.Refresh
                        },
                    )
                    TvSecondaryButton(
                        label = "Remove",
                        icon = Icons.Rounded.Delete,
                        destructive = true,
                        onClick = {
                            confirmError = null
                            pendingConfirm = MovieActionConfirm.Remove(deleteFiles = false)
                        },
                    )
                    if (usable.isNotEmpty()) {
                        TvSecondaryButton(
                            label = "Remove & delete files",
                            icon = Icons.Rounded.Delete,
                            destructive = true,
                            onClick = {
                                confirmError = null
                                pendingConfirm = MovieActionConfirm.Remove(deleteFiles = true)
                            },
                        )
                    }
                }
            }
        }

        autoSearchFeedback?.let { feedback ->
            item(key = "movie-autosearch-feedback") {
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
            item(key = "movie-action-notice") {
                TvCallout(
                    title = message,
                    tone = tone,
                    modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                )
            }
        }

        if (currentMovie.error.isNotBlank()) {
            item(key = "movie-error-callout") {
                TvCallout(
                    title = "Last error",
                    message = currentMovie.error,
                    tone = StatusTone.Destructive,
                    modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                )
            }
        }

        item(key = "movie-overview-meta") {
            MetadataDetailBlock(
                metadata = currentMovie.metadata,
                modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
            )
        }

        if (currentMovie.files.isNotEmpty()) {
            item(key = "movie-files") {
                MovieFilesBlock(
                    files = currentMovie.files,
                    modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                )
            }
        }
    }

    pendingConfirm?.let { action ->
        val dialogSpec = when (action) {
            is MovieActionConfirm.Monitor -> Triple(
                if (action.nextMonitored) "Monitor $title?" else "Stop monitoring $title?",
                movieMonitorConfirmMessage(currentMovie, action.nextMonitored),
                if (action.nextMonitored) "Monitor" else "Unmonitor",
            )

            MovieActionConfirm.Refresh -> Triple(
                "Refresh metadata for $title?",
                "Constellarr will reload title details, artwork, and ratings from your metadata provider.",
                "Refresh",
            )

            MovieActionConfirm.AutoSearch -> Triple(
                "Search automatically for $title?",
                autoSearchWarning(title, AutoSearchKind.Movie, usable.isNotEmpty()),
                "Search & download",
            )

            is MovieActionConfirm.Remove -> Triple(
                "Remove $title?",
                removalMessage(title, usable, action.deleteFiles),
                if (action.deleteFiles) "Remove & delete" else "Remove",
            )
        }
        val destructive = action is MovieActionConfirm.Remove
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MetadataDetailBlock(
    metadata: TitleMetadata,
    modifier: Modifier = Modifier,
    showPlot: Boolean = false,
) {
    val hasPlot = showPlot && metadata.plot.isNotBlank()
    val hasGenres = metadata.genres.isNotEmpty()
    val hasDirectors = metadata.directors.isNotEmpty()
    val hasCast = metadata.cast.isNotEmpty()
    val hasRatings = metadata.ratings.isNotEmpty()
    if (!hasPlot && !hasGenres && !hasDirectors && !hasCast && !hasRatings) return

    val cardShape = RoundedCornerShape(ConstellarrRadius.Xl)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(ConstellarrColors.Card)
            .border(1.dp, ConstellarrColors.Border, cardShape)
            .padding(ConstellarrSpace.Xl),
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
    ) {
        Text(
            text = if (hasPlot) "Overview" else "Details",
            style = ConstellarrType.Heading,
        )
        if (hasPlot) {
            Text(
                text = metadata.plot,
                style = ConstellarrType.Body.copy(color = ConstellarrColors.Foreground.copy(alpha = 0.88f)),
            )
        }

        if (hasGenres) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
            ) {
                metadata.genres.forEach { genre ->
                    TvGlassPill {
                        Text(
                            text = genre,
                            style = ConstellarrType.Caption.copy(color = ConstellarrColors.Foreground),
                        )
                    }
                }
            }
        }

        if (hasDirectors) {
            MetadataFactLine(
                label = if (metadata.directors.size == 1) "Director" else "Directors",
                value = metadata.directors.joinToString(", "),
            )
        }

        if (hasCast) {
            MetadataFactLine(
                label = "Cast",
                value = metadata.cast.take(8).joinToString(", "),
            )
        }

        if (hasRatings) {
            MetadataFactLine(
                label = "Ratings",
                value = metadata.ratings.joinToString(" · ") { "${it.source}: ${it.value}" },
            )
        }
    }
}

@Composable
private fun MetadataFactLine(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = ConstellarrType.Label.copy(
                color = ConstellarrColors.MutedForeground,
                fontWeight = FontWeight.SemiBold,
            ),
            modifier = Modifier.padding(top = 1.dp),
        )
        Text(
            text = value,
            style = ConstellarrType.Body.copy(color = ConstellarrColors.Foreground.copy(alpha = 0.9f)),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun MovieFilesBlock(
    files: List<MediaFile>,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(ConstellarrRadius.Xl)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(ConstellarrColors.Card)
            .border(1.dp, ConstellarrColors.Border, cardShape)
            .padding(ConstellarrSpace.Xl),
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
    ) {
        Text(
            text = if (files.size == 1) "File" else "Files (${files.size})",
            style = ConstellarrType.Heading,
        )
        files.forEach { file ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(ConstellarrRadius.Md))
                    .background(ConstellarrColors.Inset)
                    .border(1.dp, ConstellarrColors.Border, RoundedCornerShape(ConstellarrRadius.Md))
                    .padding(horizontal = ConstellarrSpace.Lg, vertical = ConstellarrSpace.Md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = fileName(file.path),
                        style = ConstellarrType.Label.copy(fontWeight = FontWeight.SemiBold),
                    )
                    val facts = listOfNotNull(
                        file.quality.takeIf { it.isNotBlank() },
                        file.size.takeIf { it > 0L }?.let(::formatBytes),
                    ).joinToString(" · ")
                    if (facts.isNotBlank()) {
                        Text(
                            text = facts,
                            style = ConstellarrType.Figures,
                        )
                    }
                }
                if (file.missing) {
                    TvStatusPill(status = StatusModel.failed("Missing on disk"))
                } else if (file.quality.isNotBlank()) {
                    TvGlassPill(highlight = true) {
                        Text(
                            text = file.quality,
                            style = ConstellarrType.Caption.copy(
                                color = ConstellarrColors.Foreground,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                    }
                }
            }
        }
    }
}
