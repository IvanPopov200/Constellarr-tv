package app.constellarr.tv.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.JellyfinBrowseApi
import app.constellarr.tv.core.api.JellyfinWatch
import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.MoviesApi
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.PlayStart
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.session.SessionDataStore
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.session.rememberTitleArt
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.ui.HeroArt
import app.constellarr.tv.core.ui.Marquee
import app.constellarr.tv.core.ui.MarqueeActionSheet
import app.constellarr.tv.core.ui.MarqueeButton
import app.constellarr.tv.core.ui.MarqueeHeroInfo
import app.constellarr.tv.core.ui.MarqueeIconButton
import app.constellarr.tv.core.ui.MarqueePosterCard
import app.constellarr.tv.core.ui.MarqueeProgressLine
import app.constellarr.tv.core.ui.MarqueeRow
import app.constellarr.tv.core.ui.MarqueeToastHost
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.SheetAction
import app.constellarr.tv.core.ui.StatusModel
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvLoadingSkeleton
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.UNKNOWN_VALUE
import app.constellarr.tv.core.ui.color
import app.constellarr.tv.core.ui.formatBytes
import app.constellarr.tv.core.ui.formatClock
import app.constellarr.tv.core.ui.formatDate
import app.constellarr.tv.core.ui.formatDuration
import app.constellarr.tv.core.ui.formatFailureReason
import app.constellarr.tv.core.ui.heroBackdropSrc
import app.constellarr.tv.core.ui.rememberMarqueeToast
import app.constellarr.tv.core.ui.resolveArtwork
import app.constellarr.tv.feature.common.TitleButtonGap
import app.constellarr.tv.feature.common.TitlePageLayout
import app.constellarr.tv.feature.common.audioFact
import app.constellarr.tv.feature.common.castShelf
import app.constellarr.tv.feature.common.endsAtText
import app.constellarr.tv.feature.common.factsShelf
import app.constellarr.tv.feature.common.mediaFileName
import app.constellarr.tv.feature.common.movieMeta
import app.constellarr.tv.feature.common.rememberTrailerOpener
import app.constellarr.tv.feature.common.shelfBackground
import app.constellarr.tv.feature.common.specChips
import app.constellarr.tv.feature.common.trailerKey
import app.constellarr.tv.feature.common.videoFact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Movies from the library that share the most genres with [movie], best rated first. */
internal fun similarMovies(movie: Movie, library: List<Movie>, limit: Int = 12): List<Movie> {
    val genres = movie.metadata.genres.toSet()
    if (genres.isEmpty()) return emptyList()
    return library
        .asSequence()
        .filter { it.id != movie.id && bestFile(it.files) != null }
        .map { other -> other to other.metadata.genres.count { it in genres } }
        .filter { it.second > 0 }
        .sortedWith(
            compareByDescending<Pair<Movie, Int>> { it.second + (it.first.metadata.rating ?: 0.0) / 20.0 },
        )
        .take(limit)
        .map { it.first }
        .toList()
}

@Composable
fun MovieDetailScreen(
    movieId: String,
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    dataStore: SessionDataStore,
    onPlay: (PlaybackTarget, Double?) -> Unit,
    onOpenMovie: (String) -> Unit,
    onBack: () -> Unit,
) {
    val canReadLibrary = remember(signedIn.user) {
        signedIn.user?.permissions?.contains(Permissions.LIBRARY_READ) == true
    }
    val canWriteLibrary = remember(signedIn.user) {
        signedIn.user?.permissions?.contains(Permissions.LIBRARY_WRITE) == true
    }
    val scope = rememberCoroutineScope()
    val toast = rememberMarqueeToast()
    val library by dataStore.library.collectAsState()
    val watchState by dataStore.watch.collectAsState()

    var movie by remember(movieId, signedIn.connection) { mutableStateOf<Movie?>(null) }
    var livePercents by remember(movieId, signedIn.connection) { mutableStateOf<Map<String, Double>>(emptyMap()) }
    var loading by remember(movieId, signedIn.connection) { mutableStateOf(true) }
    var loadError by remember(movieId, signedIn.connection) { mutableStateOf<String?>(null) }
    var watch by remember(movieId, signedIn.connection) { mutableStateOf<JellyfinWatch?>(null) }
    var choosing by remember(movieId, signedIn.connection) { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }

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
            dataStore.ensureLibraryLoaded()
        }
    }

    val playable = movie?.let { bestFile(it.files) } != null
    LaunchedEffect(movieId, signedIn.connection, playable) {
        if (!playable) return@LaunchedEffect
        watch = try {
            JellyfinBrowseApi.itemWatch(signedIn.api, PlaybackTarget.Movie(movieId))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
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
                message = "Your account does not have permission to view this movie.",
                actionLabel = "Go back",
                onAction = onBack,
            )
        }
        return
    }

    val currentMovie = movie
    if (loading && currentMovie == null) {
        Box(modifier = stateModifier) { TvLoadingSkeleton(showHero = true, railCount = 1) }
        return
    }

    if (currentMovie == null) {
        Box(modifier = stateModifier) {
            Column(verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg)) {
                TvErrorState(
                    title = "Could not load movie",
                    message = loadError ?: "This movie could not be found.",
                    onRetry = { scope.launch { loadMovie(silent = false) } },
                )
                TvSecondaryButton(label = "Back", icon = Icons.AutoMirrored.Rounded.ArrowBack, onClick = onBack)
            }
        }
        return
    }

    val title = currentMovie.metadata.title.ifBlank { "Untitled" }
    val file = remember(currentMovie.files) { bestFile(currentMovie.files) }
    val fileName = mediaFileName(file)
    val livePercent = currentMovie.jobId?.let { livePercents[it] } ?: currentMovie.progress
    val state = movieState(currentMovie)
    val failureReason = remember(currentMovie.error) { formatFailureReason(currentMovie.error) }
    val status: StatusModel = if (state == TitleState.Failed && failureReason.isNotBlank()) {
        StatusModel.failed()
    } else {
        movieStatus(currentMovie, livePercent)
    }
    val effectiveWatch = watch ?: watchState.index?.lookup(currentMovie.metadata.imdbId)
    val resumeAt = effectiveWatch?.takeIf { it.inProgress && file != null }?.positionSeconds
    val runtimeSeconds = effectiveWatch?.runtimeSeconds?.takeIf { it > 0 } ?: (currentMovie.metadata.runtime * 60.0)
    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token

    val view by rememberTitleArt(signedIn.api, "movie", currentMovie.metadata.imdbId)
    val art = HeroArt(
        backdrop = resolveArtwork(serverUrl, token, heroBackdropSrc(view?.backdrop), 1280),
        poster = resolveArtwork(serverUrl, token, currentMovie.metadata.poster, 400),
    )
    val logo = view?.logo?.takeIf { it.isNotBlank() }?.let { resolveArtwork(serverUrl, token, it, 560) }
    val trailer = view?.let { trailerKey(it.trailers) }
    val openTrailer = rememberTrailerOpener { toast.show(it) }
    val similar = remember(currentMovie, library.movies) { similarMovies(currentMovie, library.movies) }
    val firstButton = remember { FocusRequester() }

    LaunchedEffect(currentMovie.id) {
        withFrameNanos { }
        try {
            firstButton.requestFocus()
        } catch (_: IllegalStateException) {
            // The page changed before focus could land.
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        TitlePageLayout(
            art = art,
            heroHeight = 445.dp,
            hero = {
                MarqueeHeroInfo(
                    title = title,
                    logo = logo,
                    meta = movieMeta(currentMovie),
                    rating = currentMovie.metadata.rating?.takeIf { it > 0.0 },
                    chips = specChips(fileName, file?.quality),
                    synopsis = currentMovie.metadata.plot.ifBlank { view?.card?.overview.orEmpty() }.takeIf { it.isNotBlank() },
                    synopsisLines = 4,
                    logoMaxHeight = 95.dp,
                    context = when {
                        file == null || state == TitleState.Failed -> ({
                            Text(
                                text = if (state == TitleState.Failed && failureReason.isNotBlank()) "Download failed · $failureReason" else status.label,
                                style = Marquee.ContextText.copy(color = status.tone.color()),
                                maxLines = 2,
                            )
                        })
                        resumeAt != null && runtimeSeconds > 0 -> ({
                            val remaining = (runtimeSeconds - resumeAt).coerceAtLeast(0.0)
                            MarqueeProgressLine(
                                fraction = (resumeAt / runtimeSeconds).toFloat(),
                                label = "${formatClock(resumeAt)} of ${formatDuration(runtimeSeconds)} · ${formatDuration(remaining)} left · ${endsAtText(remaining)}",
                            )
                        })
                        effectiveWatch?.played == true -> ({
                            Text("Watched", style = Marquee.ContextText.copy(color = Marquee.Meta, fontWeight = FontWeight.Medium))
                        })
                        else -> null
                    },
                    actions = {
                        Row(horizontalArrangement = TitleButtonGap) {
                            when {
                                file != null && resumeAt != null -> {
                                    MarqueeButton(
                                        label = "Resume ${formatClock(resumeAt)}",
                                        icon = Icons.Rounded.PlayArrow,
                                        onClick = { onPlay(PlaybackTarget.Movie(currentMovie.id), resumeAt) },
                                        modifier = Modifier.focusRequester(firstButton),
                                    )
                                    MarqueeButton(
                                        label = "Start over",
                                        icon = Icons.Rounded.Replay,
                                        onClick = { onPlay(PlaybackTarget.Movie(currentMovie.id), PlayStart.BEGINNING) },
                                    )
                                }
                                file != null -> MarqueeButton(
                                    label = "Play",
                                    icon = Icons.Rounded.PlayArrow,
                                    onClick = {
                                        // Without Jellyfin's resume point, the player asks if there is one.
                                        onPlay(PlaybackTarget.Movie(currentMovie.id), if (effectiveWatch != null) PlayStart.BEGINNING else PlayStart.ASK)
                                    },
                                    modifier = Modifier.focusRequester(firstButton),
                                )
                                canWriteLibrary -> MarqueeButton(
                                    label = if (state == TitleState.Failed) "Choose another release" else "Choose release",
                                    icon = Icons.Rounded.Search,
                                    onClick = { choosing = true },
                                    modifier = Modifier.focusRequester(firstButton),
                                )
                            }
                            if (trailer != null) {
                                MarqueeButton(
                                    label = "Trailer",
                                    icon = Icons.Rounded.Movie,
                                    onClick = { openTrailer(trailer) },
                                    modifier = if (file == null && !canWriteLibrary) Modifier.focusRequester(firstButton) else Modifier,
                                )
                            }
                            MarqueeIconButton(
                                icon = Icons.Rounded.MoreHoriz,
                                contentDescription = "More",
                                onClick = { menuOpen = true },
                                modifier = if (file == null && !canWriteLibrary && trailer == null) Modifier.focusRequester(firstButton) else Modifier,
                            )
                        }
                    },
                    modifier = Modifier
                        .padding(start = Marquee.Edge, top = if (resumeAt != null) 108.dp else 128.dp)
                        .width(500.dp),
                )
            },
            shelves = {
                castShelf(view?.people.orEmpty(), serverUrl, token)
                if (similar.isNotEmpty()) {
                    item(key = "shelf-similar", contentType = "posters") {
                        MarqueeRow(title = "More like this", gap = 12.dp, modifier = Modifier.shelfBackground()) {
                            items(similar, key = { "similar:${it.id}" }, contentType = { "poster" }) { other ->
                                MarqueePosterCard(
                                    title = other.metadata.title,
                                    poster = resolveArtwork(serverUrl, token, other.metadata.poster, 240),
                                    kind = MediaKind.Movie,
                                    watched = watchState.index?.lookup(other.metadata.imdbId)?.played == true,
                                    onClick = { onOpenMovie(other.id) },
                                )
                            }
                        }
                    }
                }
                if (file != null) {
                    factsShelf(
                        listOf(
                            "Video" to videoFact(fileName),
                            "Audio" to audioFact(fileName),
                            "File" to listOfNotNull(
                                file.quality.takeIf { it.isNotBlank() },
                                file.size.takeIf { it > 0L }?.let(::formatBytes),
                            ).joinToString(" · "),
                            "Added" to (file.importedAt.takeIf { it.isNotBlank() } ?: currentMovie.addedAt).let { formatDate(it) }.takeIf { it != UNKNOWN_VALUE }.orEmpty(),
                            "Studio" to view?.studio.orEmpty(),
                        ),
                    )
                }
            },
        )
        MarqueeToastHost(toast)
    }

    if (menuOpen) {
        val actions = buildList {
            if (file != null && resumeAt == null) {
                add(SheetAction("Play from beginning", { onPlay(PlaybackTarget.Movie(currentMovie.id), PlayStart.BEGINNING) }, icon = Icons.Rounded.Replay))
            }
            if (file != null && effectiveWatch?.played != true) {
                add(
                    SheetAction("Mark as watched", icon = Icons.Rounded.Check, onClick = {
                        scope.launch {
                            try {
                                val itemId = JellyfinBrowseApi.itemIdFor(signedIn.api, PlaybackTarget.Movie(currentMovie.id))
                                JellyfinBrowseApi.markWatched(signedIn.api, itemId)
                                watch = JellyfinBrowseApi.itemWatch(signedIn.api, PlaybackTarget.Movie(currentMovie.id))
                                toast.show("Marked $title as watched.")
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
            if (canWriteLibrary) {
                add(
                    SheetAction(
                        if (state == TitleState.Failed) "Choose another release" else "Choose release",
                        { choosing = true },
                        icon = Icons.Rounded.Search,
                        admin = true,
                    ),
                )
            }
        }
        MarqueeActionSheet(
            title = title,
            subtitle = listOfNotNull(currentMovie.metadata.year.takeIf { it > 0 }?.toString(), file?.quality?.takeIf { it.isNotBlank() }).joinToString(" · ").ifBlank { null },
            actions = actions.ifEmpty { listOf(SheetAction("Nothing else to do here", {}, enabled = false)) },
            onDismiss = { menuOpen = false },
        )
    }

    if (choosing && canWriteLibrary) {
        ReleasePicker(
            client = signedIn.api,
            id = movieId,
            label = title,
            target = null,
            onGrabbed = { scope.launch { loadMovie(silent = true) } },
            close = { choosing = false },
        )
    }
}
